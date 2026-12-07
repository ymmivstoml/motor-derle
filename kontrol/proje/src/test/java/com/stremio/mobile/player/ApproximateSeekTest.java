package com.stremio.mobile.player;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.media3.common.C;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.PositionHolder;
import androidx.media3.extractor.SeekMap;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.test.utils.FakeExtractorInput;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import java.io.File;
import java.nio.file.Files;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ApproximateSeekTest {

  @Before
  public void setUp() {
    ShadowLog.stream = System.out;
  }

  private static byte[] file(String name) throws Exception {
    return Files.readAllBytes(new File(System.getenv("TEST_MKV_DIR"), name).toPath());
  }

  private static Extractor fastExtractor() {
    for (Extractor e :
        new LenientExtractorsFactory(MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES)
            .createExtractors()) {
      if (e instanceof ApproximateSeekMatroskaExtractor) {
        return e;
      }
    }
    fail("hizli modda tahmini atlama okuyucusu yok");
    return null;
  }

  /** Atla, ilk goruntu orneginin zamanini don (sn). */
  private static double seekAndFirstVideoSec(String name, long targetSec) throws Exception {
    byte[] data = file(name);
    Extractor extractor = fastExtractor();
    FakeExtractorOutput output = new FakeExtractorOutput();
    extractor.init(output);
    FakeExtractorInput input = new FakeExtractorInput.Builder().setData(data).build();
    PositionHolder holder = new PositionHolder();
    int guard = 0;
    while (output.seekMap == null) {
      int r = extractor.read(input, holder);
      if (r == Extractor.RESULT_SEEK) input.setPosition((int) holder.position);
      if (r == Extractor.RESULT_END_OF_INPUT || ++guard > 100_000) fail("harita gelmedi");
    }
    SeekMap map = output.seekMap;
    assertTrue("atlanabilir olmali", map.isSeekable());
    System.out.println(name + ": sure=" + map.getDurationUs() / 1_000_000 + "sn");
    SeekMap.SeekPoints points = map.getSeekPoints(targetSec * 1_000_000L);
    long pos = points.first.position;
    input.setPosition((int) pos);
    extractor.seek(pos, points.first.timeUs);
    output.clearTrackOutputs();
    int seeks = 0;
    guard = 0;
    while (true) {
      int r = extractor.read(input, holder);
      if (r == Extractor.RESULT_SEEK) {
        seeks++;
        input.setPosition((int) holder.position);
      }
      if (r == Extractor.RESULT_END_OF_INPUT || ++guard > 1_000_000) fail("ornek gelmedi");
      for (int i = 0; i < output.trackOutputs.size(); i++) {
        FakeTrackOutput t = output.trackOutputs.valueAt(i);
        if (t.lastFormat != null
            && t.lastFormat.sampleMimeType != null
            && t.lastFormat.sampleMimeType.startsWith("video/")
            && t.getSampleCount() > 0) {
          double sec = t.getSampleTimeUs(0) / 1_000_000.0;
          System.out.println(
              name + ": hedef=" + targetSec + "sn, ilk goruntu=" + sec + "sn, duzeltme=" + seeks);
          return sec;
        }
      }
    }
  }

  @Test
  public void duzgunDosyadaHedefeYakinDuser() throws Exception {
    double sec = seekAndFirstVideoSec("uzun.mkv", 70);
    assertTrue("hedefe yakin olmali: " + sec, Math.abs(sec - 70) <= 12);
  }

  @Test
  public void degiskenBitHizindaDuzeltmeYapar() throws Exception {
    double sec = seekAndFirstVideoSec("degisken.mkv", 90);
    assertTrue("hedeften cok uzak: " + sec, Math.abs(sec - 90) <= 40);
  }

  @Test
  public void basaAtlamaCalisir() throws Exception {
    double sec = seekAndFirstVideoSec("uzun.mkv", 0);
    assertTrue(sec <= 2);
  }

  @Test
  public void normalModdaSarilmaz() {
    for (Extractor e : new LenientExtractorsFactory(0).createExtractors()) {
      assertTrue(!(e instanceof ApproximateSeekMatroskaExtractor));
    }
  }
}
