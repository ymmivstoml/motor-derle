package com.stremio.mobile.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import androidx.media3.common.C;
import androidx.media3.common.ParserException;
import androidx.media3.extractor.Extractor;
import androidx.media3.extractor.mkv.MatroskaExtractor;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.test.utils.FakeExtractorOutput;
import androidx.media3.test.utils.FakeTrackOutput;
import androidx.media3.test.utils.TestUtil;
import java.io.File;
import java.nio.file.Files;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class LenientMatroskaExtractorTest {

  private static byte[] file(String name) throws Exception {
    return Files.readAllBytes(new File(System.getenv("TEST_MKV_DIR"), name).toPath());
  }

  /** Bu dosya hatayi gercekten uretiyor mu: eski okuyucu reddetmeli. */
  @Test
  public void eskiOkuyucuZlibAltyaziliDosyayiReddeder() throws Exception {
    byte[] data = file("zlib_altyazi.mkv");
    try {
      TestUtil.extractAllSamplesFromByteArray(
          new MatroskaExtractor(new DefaultSubtitleParserFactory()), data);
      fail("eski okuyucu hata vermeliydi");
    } catch (ParserException e) {
      System.out.println("eski okuyucu: " + e.getMessage());
      assertTrue(e.getMessage().contains("ContentCompAlgo"));
    }
  }

  /** Yeni okuyucu: goruntu ve ses tamam, sadece sikistirilmis altyazi atlanir. */
  @Test
  public void yeniOkuyucuGoruntuVeSesiOkur() throws Exception {
    byte[] data = file("zlib_altyazi.mkv");
    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new LenientMatroskaExtractor(new DefaultSubtitleParserFactory(), 0), data);
    int video = 0;
    int audio = 0;
    int text = 0;
    for (int i = 0; i < output.numberOfTracks; i++) {
      FakeTrackOutput track = output.trackOutputs.valueAt(i);
      String mime = track.lastFormat.sampleMimeType;
      System.out.println("iz: " + mime + " ornek=" + track.getSampleCount());
      if (mime.startsWith("video/")) {
        video++;
        assertTrue(track.getSampleCount() > 10);
      } else if (mime.startsWith("audio/")) {
        audio++;
        assertTrue(track.getSampleCount() > 10);
      } else {
        text++;
      }
    }
    assertEquals(1, video);
    assertEquals(1, audio);
    assertEquals(0, text);
  }

  /** Normal (sikistirmasiz) dosyada hicbir sey degismez: altyazi da okunur. */
  @Test
  public void normalDosyadaAltyaziDaOkunur() throws Exception {
    byte[] data = file("normal.mkv");
    FakeExtractorOutput output =
        TestUtil.extractAllSamplesFromByteArray(
            new LenientMatroskaExtractor(new DefaultSubtitleParserFactory(), 0), data);
    assertEquals(3, output.numberOfTracks);
  }

  /** Ses izi zlib ile sikistirilmissa eskisi gibi hata verir (uygulama MPV'ye gecer). */
  @Test
  public void sesIziSikistirilmissaHataVerir() throws Exception {
    byte[] data = file("zlib_ses.mkv");
    try {
      TestUtil.extractAllSamplesFromByteArray(
          new LenientMatroskaExtractor(new DefaultSubtitleParserFactory(), 0), data);
      fail("hata vermeliydi");
    } catch (ParserException e) {
      assertTrue(e.getMessage().contains("ContentCompAlgo"));
    }
  }

  /** Fabrika MKV icin yeni okuyucuyu veriyor mu. */
  @Test
  public void fabrikaYeniOkuyucuyuVerir() {
    int found = 0;
    for (Extractor e : new LenientExtractorsFactory(0).createExtractors()) {
      if (e instanceof MatroskaExtractor) {
        assertTrue(e instanceof LenientMatroskaExtractor);
        found++;
      }
    }
    assertEquals(1, found);
  }
}
