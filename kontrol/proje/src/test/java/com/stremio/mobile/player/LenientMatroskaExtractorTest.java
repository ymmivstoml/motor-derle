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

  /** Dexter'daki gibi "ContentCompAlgo 0" acikca yazilmis dosya: eski okuyucu reddeder. */
  @Test
  public void eskiOkuyucuAcikAlgo0DosyayiReddeder() throws Exception {
    byte[] data = file("algo0_altyazi.mkv");
    try {
      TestUtil.extractAllSamplesFromByteArray(
          new MatroskaExtractor(new DefaultSubtitleParserFactory()), data);
      fail("eski okuyucu hata vermeliydi");
    } catch (ParserException e) {
      System.out.println("eski okuyucu: " + e.getMessage());
      assertTrue(e.getMessage().contains("ContentCompAlgo"));
    }
  }

  /** Yeni okuyucu, Dexter tipi dosya: goruntu ve ses tamam, altyazi izi atlanir. */
  @Test
  public void yeniOkuyucuAcikAlgo0DosyadaGoruntuVeSesiOkur() throws Exception {
    assertVideoAudioOnly(file("algo0_altyazi.mkv"));
  }

  /** Algoritma yazilmamis zlib altyazi (mkvmerge varsayilani): yine atlanir. */
  @Test
  public void yeniOkuyucuZlibAltyaziliDosyadaGoruntuVeSesiOkur() throws Exception {
    assertVideoAudioOnly(file("zlib_altyazi.mkv"));
  }

  private static void assertVideoAudioOnly(byte[] data) throws Exception {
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
