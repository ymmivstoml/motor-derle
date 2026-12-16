package com.stremio.mobile.player;

import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.ExtractorInput;
import androidx.media3.extractor.ExtractorOutput;
import androidx.media3.extractor.ForwardingExtractor;
import androidx.media3.extractor.ForwardingExtractorOutput;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.SeekPoint;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * MKV'de dosya sonundaki dizini (Cues) beklemeden ileri bir yere atlama.
 *
 * <p>Hizli baslangicta MKV okuyucusu dizini okumaz ve normalde "atlanamaz" der. Bu sinif onun
 * yerine tahmini bir harita verir: istenen zaman dosya icinde orantili bir konuma cevrilir
 * (9:39 / 50:00 -> dosyanin yaklasik %19'u). Oraya atlandiktan sonra ilk "Cluster" (sahne
 * blogu) basi aranir, o blogun zamani okunur. Hedefe uzak dustuyse ogrenilen noktalarla tahmin
 * duzeltilip (en fazla {@link #MAX_CORRECTIONS} kez) yeniden atlanir. Boylece kaldigin yerden
 * acarken dosyanin sonunun inmesi beklenmez.
 */
@UnstableApi
public final class ApproximateSeekMatroskaExtractor extends ForwardingExtractor {

  private static final String TAG = "StremioPerf";
  private static final int CLUSTER_ID_0 = 0x1F;
  private static final int CLUSTER_ID_1 = 0x43;
  private static final int CLUSTER_ID_2 = 0xB6;
  private static final int CLUSTER_ID_3 = 0x75;
  private static final int TIMECODE_ID = 0xE7;
  private static final int CRC32_ID = 0xBF;
  /** Atlanan yerden sonra Cluster basi en fazla bu kadar ileride aranir. */
  private static final int MAX_RESYNC_BYTES = 16 * 1024 * 1024;
  private static final int SCAN_CHUNK = 64 * 1024;
  /** Hedeften bu kadar once baslanir (tahmin sapmasina karsi). */
  static final long SEEK_BACKOFF_US = 4_000_000L;
  /** Dusulen yer hedefe bundan uzaksa tahmin duzeltilir. */
  static final long CORRECTION_THRESHOLD_US = 20_000_000L;
  static final int MAX_CORRECTIONS = 3;
  /** Duzeltme bundan kucuk bir konum degisikligi getiriyorsa yeniden atlanmaz. */
  private static final long MIN_CORRECTION_BYTES = 256 * 1024;
  /** Cluster zamani milisaniye kabul edilir (MKV varsayilani TimecodeScale = 1 ms). */
  private static final long TIMECODE_UNIT_US = 1000;

  private long inputLength = C.LENGTH_UNSET;
  private long dataStart = C.INDEX_UNSET;
  private long durationUs = C.TIME_UNSET;
  private boolean approximateMapSent;
  private ExtractorInput currentInput;

  private boolean resyncPending;
  private long seekTargetUs;
  private int corrections;
  private byte[] scanBuffer = new byte[0];
  /** Dosyada zamani bilinen noktalar (konum, zaman); tahmini duzeltmek icin. */
  private final List<long[]> knownPoints = new CopyOnWriteArrayList<>();

  public ApproximateSeekMatroskaExtractor(Extractor delegate) {
    super(delegate);
  }

  @Override
  public void init(ExtractorOutput output) {
    super.init(
        new ForwardingExtractorOutput(output) {
          @Override
          public void seekMap(SeekMap seekMap) {
            super.seekMap(maybeApproximate(seekMap));
          }
        });
  }

  /** Dizinsiz modda harita ilk Cluster basinda gelir; o anki konum veri baslangicidir. */
  private SeekMap maybeApproximate(SeekMap seekMap) {
    long duration = seekMap.getDurationUs();
    ExtractorInput input = currentInput;
    if (seekMap.isSeekable()
        || duration == C.TIME_UNSET
        || duration <= 0
        || input == null
        || inputLength == C.LENGTH_UNSET) {
      return seekMap;
    }
    // Okuyucu Cluster kimligini ve boyutunu okumus durumda; biraz geriden basla,
    // Cluster aramasi zaten ileriye dogru bulur.
    long start = Math.max(0, input.getPosition() - 16);
    if (start >= inputLength) {
      return seekMap;
    }
    dataStart = start;
    durationUs = duration;
    approximateMapSent = true;
    knownPoints.clear();
    knownPoints.add(new long[] {dataStart, 0});
    knownPoints.add(new long[] {inputLength, durationUs});
    Log.i(
        TAG,
        "MKV: dizinsiz tahmini atlama acik (sure="
            + durationUs / 1_000_000
            + "sn, boyut="
            + inputLength / (1024 * 1024)
            + "MB, veri baslangici="
            + dataStart
            + ")");
    return new EstimatingSeekMap();
  }

  @Override
  public int read(ExtractorInput input, PositionHolder seekPosition) throws IOException {
    if (inputLength == C.LENGTH_UNSET) {
      inputLength = input.getLength();
    }
    currentInput = input;
    try {
      if (resyncPending) {
        long redirect = resyncToCluster(input);
        if (redirect != C.INDEX_UNSET) {
          seekPosition.position = redirect;
          return RESULT_SEEK;
        }
      }
      return super.read(input, seekPosition);
    } finally {
      currentInput = null;
    }
  }

  @Override
  public void seek(long position, long timeUs) {
    super.seek(position, timeUs);
    resyncPending = approximateMapSent && position > 0;
    seekTargetUs = timeUs;
    corrections = 0;
  }

  /**
   * Girdiyi ilk Cluster basina getirir. Dusulen yer hedefe uzaksa duzeltilmis konumu doner
   * (cagiran oraya atlatir); degilse {@link C#INDEX_UNSET}.
   */
  private long resyncToCluster(ExtractorInput input) throws IOException {
    input.resetPeekPosition();
    int filled = 0;
    while (filled < MAX_RESYNC_BYTES) {
      int want = Math.min(SCAN_CHUNK, MAX_RESYNC_BYTES - filled);
      long length = input.getLength();
      if (length != C.LENGTH_UNSET) {
        // Dosya sonunu gecen bir istek EOF hatasi verir; kalan kadar iste.
        long remaining = length - input.getPosition() - filled;
        if (remaining <= 0) {
          break;
        }
        want = (int) Math.min(want, remaining);
      }
      ensureCapacity(filled + want, filled);
      if (!input.peekFully(scanBuffer, filled, want, /* allowEndOfInput= */ true)) {
        break;
      }
      int searchFrom = Math.max(0, filled - 32);
      filled += want;
      long[] found = findCluster(scanBuffer, searchFrom, filled);
      if (found == null) {
        continue;
      }
      int offset = (int) found[0];
      long clusterPosition = input.getPosition() + offset;
      long clusterTimeUs = found[1] * TIMECODE_UNIT_US;
      input.resetPeekPosition();

      boolean plausible = clusterTimeUs >= 0 && clusterTimeUs <= durationUs + 60_000_000L;
      long errorUs = clusterTimeUs - seekTargetUs;
      if (plausible
          && seekTargetUs > 0
          && corrections < MAX_CORRECTIONS
          && Math.abs(errorUs) > CORRECTION_THRESHOLD_US) {
        knownPoints.add(new long[] {clusterPosition, clusterTimeUs});
        long corrected = interpolate(seekTargetUs);
        if (Math.abs(corrected - clusterPosition) >= MIN_CORRECTION_BYTES) {
          corrections++;
          Log.i(
              TAG,
              "MKV: tahmini atlama "
                  + errorUs / 1_000_000
                  + "sn sapti, duzeltiliyor ("
                  + corrections
                  + ". deneme)");
          return corrected;
        }
      }
      input.skipFully(offset);
      resyncPending = false;
      Log.i(
          TAG,
          "MKV: tahmini atlama tamam (hedef="
              + seekTargetUs / 1_000_000
              + "sn, dusulen="
              + clusterTimeUs / 1_000_000
              + "sn, "
              + offset / 1024
              + " KB ileride)");
      return C.INDEX_UNSET;
    }
    resyncPending = false;
    throw ParserException.createForMalformedContainer(
        "No Matroska cluster found after approximate seek", /* cause= */ null);
  }

  private void ensureCapacity(int needed, int keep) {
    if (scanBuffer.length >= needed) {
      return;
    }
    byte[] bigger = new byte[Math.min(MAX_RESYNC_BYTES, Math.max(needed, scanBuffer.length * 2))];
    System.arraycopy(scanBuffer, 0, bigger, 0, keep);
    scanBuffer = bigger;
  }

  /** Bilinen noktalar arasinda dogrusal ara deger: hedef zamanin tahmini konumu. */
  private long interpolate(long targetUs) {
    long[] before = null;
    long[] after = null;
    for (long[] point : knownPoints) {
      if (point[1] <= targetUs && (before == null || point[1] > before[1])) {
        before = point;
      }
      if (point[1] >= targetUs && (after == null || point[1] < after[1])) {
        after = point;
      }
    }
    if (before == null || after == null || after[1] == before[1]) {
      return before != null ? before[0] : dataStart;
    }
    double fraction = (double) (targetUs - before[1]) / (after[1] - before[1]);
    long position = before[0] + (long) (fraction * (after[0] - before[0]));
    return Math.max(dataStart, Math.min(position, inputLength - 1));
  }

  /**
   * Cluster kimligi (1F 43 B6 75), gecerli bir boyut ve ilk cocuk olarak Timecode (E7) gelen
   * ilk konum ile o Cluster'in zaman degeri: {offset, timecode}. Veri yetmezse null.
   */
  static long[] findCluster(byte[] data, int from, int limit) {
    for (int i = from; i + 4 <= limit; i++) {
      if ((data[i] & 0xFF) != CLUSTER_ID_0
          || (data[i + 1] & 0xFF) != CLUSTER_ID_1
          || (data[i + 2] & 0xFF) != CLUSTER_ID_2
          || (data[i + 3] & 0xFF) != CLUSTER_ID_3) {
        continue;
      }
      int sizePos = i + 4;
      if (sizePos >= limit) {
        return null;
      }
      int sizeLength = varintLength(data[sizePos] & 0xFF);
      if (sizeLength == 0) {
        continue;
      }
      int childPos = sizePos + sizeLength;
      if (childPos + 1 >= limit) {
        return null;
      }
      // Bazi programlar (ffmpeg) Cluster'in ilk cocugu olarak CRC-32 (BF 84 + 4 bayt) yazar.
      if ((data[childPos] & 0xFF) == CRC32_ID && (data[childPos + 1] & 0xFF) == 0x84) {
        childPos += 6;
        if (childPos >= limit) {
          return null;
        }
      }
      if ((data[childPos] & 0xFF) != TIMECODE_ID) {
        continue;
      }
      int valueSizePos = childPos + 1;
      if (valueSizePos >= limit) {
        return null;
      }
      int valueSizeLength = varintLength(data[valueSizePos] & 0xFF);
      if (valueSizeLength == 0) {
        continue;
      }
      if (valueSizePos + valueSizeLength > limit) {
        return null;
      }
      long valueSize = data[valueSizePos] & (0xFF >> valueSizeLength);
      for (int k = 1; k < valueSizeLength; k++) {
        valueSize = (valueSize << 8) | (data[valueSizePos + k] & 0xFF);
      }
      if (valueSize < 1 || valueSize > 8) {
        continue;
      }
      int valuePos = valueSizePos + valueSizeLength;
      if (valuePos + valueSize > limit) {
        return null;
      }
      long timecode = 0;
      for (int k = 0; k < valueSize; k++) {
        timecode = (timecode << 8) | (data[valuePos + k] & 0xFF);
      }
      return new long[] {i, timecode};
    }
    return null;
  }

  private static int varintLength(int firstByte) {
    for (int length = 1; length <= 8; length++) {
      if ((firstByte & (0x80 >> (length - 1))) != 0) {
        return length;
      }
    }
    return 0;
  }

  /** Zamani dosya icinde orantili konuma ceviren tahmini harita. */
  private final class EstimatingSeekMap implements SeekMap {
    @Override
    public boolean isSeekable() {
      return true;
    }

    @Override
    public long getDurationUs() {
      return durationUs;
    }

    @Override
    public SeekPoints getSeekPoints(long timeUs) {
      long targetUs = Math.max(0, Math.min(timeUs, durationUs) - SEEK_BACKOFF_US);
      if (targetUs == 0) {
        return new SeekPoints(new SeekPoint(0, dataStart));
      }
      return new SeekPoints(new SeekPoint(targetUs, interpolate(targetUs)));
    }
  }
}
