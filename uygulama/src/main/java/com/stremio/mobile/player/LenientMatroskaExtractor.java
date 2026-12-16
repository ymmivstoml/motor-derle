package com.stremio.mobile.player;

import android.util.Log;
import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.SubtitleParser;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * ExoPlayer'in MKV okuyucusu, sadece "header stripping" (ContentCompAlgo 3) sikistirmasini
 * taniyor. Dosyada zlib (0) gibi baska bir sikistirmayla kaydedilmis tek bir iz bile varsa
 * butun dosyayi "ContentCompAlgo 0 not supported" diye reddediyordu. mkvmerge altyazi izlerini
 * cogu zaman zlib ile sikistirdigi icin bu, bircok dizi dosyasinin hic acilmamasina yol aciyordu.
 *
 * <p>Ayrica algoritma hic yazilmamissa Matroska kurali geregi zlib sayilir (eski okuyucu bunu
 * sikistirmasiz sanip bozuk veri veriyordu).
 *
 * <p>Bu surum boyle bir izi:
 *
 * <ul>
 *   <li>altyazi (ya da goruntu/ses disi baska bir iz) ise ATLAR: goruntu ve ses normal oynar,
 *       sadece o gomulu altyazi listede cikmaz. Stremio'dan gelen altyazilar etkilenmez.
 *   <li>goruntu ya da ses iziyse eskisi gibi hata verir. Uygulama bu durumda MPV'ye gecer;
 *       boylece sessiz ya da goruntusuz oynatma olmaz.
 * </ul>
 */
@UnstableApi
public final class LenientMatroskaExtractor extends MatroskaExtractor {

  private static final String TAG = "StremioPerf";
  private static final int ID_TRACK_ENTRY = 0xAE;
  private static final int ID_CONTENT_COMPRESSION = 0x5034;
  private static final int ID_CONTENT_COMPRESSION_ALGORITHM = 0x4254;
  private static final int SUPPORTED_COMPRESSION_HEADER_STRIPPING = 3;
  /** Matroska kurali: ContentCompAlgo yazilmamissa varsayilan 0 (zlib). */
  private static final long DEFAULT_COMPRESSION_ZLIB = 0;
  /** Desteklenmeyen kodek kimligi: ust sinif bu izi kaydetmeden gecer. */
  private static final String SKIPPED_CODEC_ID = "S_STREMIO_SKIPPED_COMPRESSED";

  /** Bu iz girisinde gorulen sikistirma algoritmasi (sikistirma yoksa kayit yok). */
  private final Map<Track, Long> compressionAlgorithm = new IdentityHashMap<>();

  public LenientMatroskaExtractor(
      SubtitleParser.Factory subtitleParserFactory, @MatroskaExtractor.Flags int flags) {
    super(subtitleParserFactory, flags);
  }

  @Override
  protected void startMasterElement(int id, long contentPosition, long contentSize)
      throws ParserException {
    if (id == ID_CONTENT_COMPRESSION) {
      // Algoritma yazilmamis olabilir; o zaman kurala gore zlib'dir. Eski okuyucu bu durumda
      // sikistirilmis veriyi oldugu gibi kullaniyordu (bozuk altyazi / ses).
      compressionAlgorithm.put(getCurrentTrack(id), DEFAULT_COMPRESSION_ZLIB);
    }
    super.startMasterElement(id, contentPosition, contentSize);
  }

  @Override
  protected void integerElement(int id, long value) throws ParserException {
    if (id == ID_CONTENT_COMPRESSION_ALGORITHM) {
      compressionAlgorithm.put(getCurrentTrack(id), value);
      if (value != SUPPORTED_COMPRESSION_HEADER_STRIPPING) {
        // Hemen hata verme; izin turu belli olunca (iz girisi bitince) karar ver.
        return;
      }
    }
    super.integerElement(id, value);
  }

  @Override
  protected void endMasterElement(int id) throws ParserException {
    if (id == ID_TRACK_ENTRY) {
      Track track = getCurrentTrack(id);
      Long algorithm = compressionAlgorithm.remove(track);
      if (algorithm != null && algorithm != SUPPORTED_COMPRESSION_HEADER_STRIPPING) {
        boolean playbackCritical =
            track.type == C.TRACK_TYPE_VIDEO || track.type == C.TRACK_TYPE_AUDIO;
        if (playbackCritical) {
          throw ParserException.createForMalformedContainer(
              "ContentCompAlgo " + algorithm + " not supported", /* cause= */ null);
        }
        Log.w(
            TAG,
            "MKV: sikistirilmis iz atlandi (iz="
                + track.number
                + ", tur="
                + track.type
                + ", kodek="
                + track.codecId
                + ", ContentCompAlgo="
                + algorithm
                + ")");
        track.codecId = SKIPPED_CODEC_ID;
      }
    }
    super.endMasterElement(id);
  }
}
