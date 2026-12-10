package com.stremio.mobile.player;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.SubtitleParser;
import androidx.media3.extractor.text.subrip.SubripParser;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class SubtitleTest {

  @Before
  public void setUp() {
    ShadowLog.stream = System.out;
  }

  private static List<CuesWithTiming> parseWith(SubtitleParser parser, byte[] data) {
    List<CuesWithTiming> out = new ArrayList<>();
    parser.parse(data, SubtitleParser.OutputOptions.allCues(), out::add);
    return out;
  }

  private static List<CuesWithTiming> lenient(byte[] data, String lang) {
    Format format =
        new Format.Builder().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).setLanguage(lang).build();
    return parseWith(new LenientSubtitleParserFactory().create(format), data);
  }

  private static String text(CuesWithTiming c) {
    return c.cues.isEmpty() ? "" : String.valueOf(c.cues.get(0).text);
  }

  /** ExoPlayer'in eski okuyucusunun atladigi tipik bozukluklar. */
  @Test
  public void bozukSrtKonusmalariAtlanmaz() {
    String srt =
        "1\r\n00:00:01,000 --> 00:00:02,000\r\nBir\r\n\r\n"
            + "2 \r\n00:00:03.000 --> 00:00:04.000\r\nIki (nokta ve bosluklu numara)\r\n\r\n"
            + "3\r\n00:00:05,000 --> 00:00:06,000\r\nUc\r\n" // bos satir yok
            + "4\r\n00:00:07,000 --> 00:00:08,000\r\nDort\r\n\r\n"
            + "﻿5\n00:00:09,00 --> 00:00:10,5\nBes\n";
    byte[] data = srt.getBytes(StandardCharsets.UTF_8);
    int old = parseWith(new SubripParser(), data).size();
    List<CuesWithTiming> fixed = lenient(data, "en");
    System.out.println("eski okuyucu: " + old + " konusma, yeni: " + fixed.size());
    // Cikti: her konusma icin bir baslangic (ve bitis) olayi; metinleri kontrol et.
    StringBuilder all = new StringBuilder();
    for (CuesWithTiming c : fixed) all.append(text(c)).append('|');
    String joined = all.toString();
    for (String w : new String[] {"Bir", "Iki", "Uc", "Dort", "Bes"}) {
      assertTrue(w + " eksik: " + joined, joined.contains(w));
    }
    assertTrue("eski okuyucu da ayni sayida okudu, test bozuklugu yakalamiyor", old < 5);
  }

  @Test
  public void turkceWindows1254Okunur() {
    String srt = "1\r\n00:00:01,000 --> 00:00:02,000\r\nŞişli'de güzel bir gün, ığdır.\r\n";
    byte[] data = srt.getBytes(Charset.forName("windows-1254"));
    List<CuesWithTiming> fixed = lenient(data, "tr");
    assertEquals(1, fixed.stream().filter(c -> !c.cues.isEmpty()).count());
    String t = fixed.stream().filter(c -> !c.cues.isEmpty()).findFirst().map(SubtitleTest::text).orElse("");
    System.out.println("turkce: " + t);
    assertTrue(t, t.contains("Şişli") && t.contains("ığdır"));
  }

  @Test
  public void webvttUzantisizGelseDeOkunur() {
    String vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\nMerhaba\n";
    List<CuesWithTiming> fixed = lenient(vtt.getBytes(StandardCharsets.UTF_8), "tr");
    assertTrue(fixed.stream().anyMatch(c -> text(c).contains("Merhaba")));
  }

  // ---- Gercek dosyalar: Dexter S02E11 icin OpenSubtitles v3 eklentisinin verdigi altyazilar.

  private static byte[] download(String url) throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
    c.setConnectTimeout(15000);
    c.setReadTimeout(30000);
    c.setInstanceFollowRedirects(true);
    try (InputStream in = c.getInputStream()) {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      byte[] buf = new byte[8192];
      int n;
      while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
      return out.toByteArray();
    }
  }

  private static int countStarts(List<CuesWithTiming> list) {
    int n = 0;
    for (CuesWithTiming c : list) if (!c.cues.isEmpty()) n++;
    return n;
  }

  /** Indirirken kullanilan istek bicimi: dosya adi ve boyutu ile. */
  @Test
  public void dosyaBilgisiyleAltyaziListesi() throws Exception {
    String plain = "https://opensubtitles-v3.strem.io/subtitles/series/tt0773262:2:11.json";
    String withFile =
        "https://opensubtitles-v3.strem.io/subtitles/series/tt0773262:2:11/"
            + "videoSize=1895824832&filename="
            + java.net.URLEncoder.encode(
                    "Dexter (2006) - S02E11 - Left Turn Ahead (1080p BluRay x265 HEVC 10bit AAC 5.1 Silence).mkv",
                    "UTF-8")
                .replace("+", "%20")
            + ".json";
    for (String u : new String[] {plain, withFile}) {
      try {
        String json = new String(download(u), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("\"lang\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        StringBuilder langs = new StringBuilder();
        int n = 0;
        while (m.find() && n < 8) { langs.append(m.group(1)).append(','); n++; }
        int total = json.split("\"url\"").length - 1;
        System.out.println("LISTE " + (u == plain ? "duz" : "dosyali") + " toplam=" + total + " ilk diller=" + langs);
        assertTrue("liste bos: " + u, total > 0);
      } catch (Exception e) {
        System.out.println("LISTE hata " + u + ": " + e);
        throw e;
      }
    }
  }

  @Test
  public void gercekAltyazilar() throws Exception {
    String listUrl = "https://opensubtitles-v3.strem.io/subtitles/series/tt0773262:2:11.json";
    String json;
    try {
      json = new String(download(listUrl), StandardCharsets.UTF_8);
    } catch (Exception e) {
      System.out.println("liste indirilemedi: " + e);
      return;
    }
    Matcher m =
        Pattern.compile("\"url\"\\s*:\\s*\"([^\"]+)\"[^}]*?\"lang\"\\s*:\\s*\"([^\"]+)\"")
            .matcher(json);
    int checked = 0;
    Pattern timing = Pattern.compile("-->");
    while (m.find() && checked < 12) {
      String url = m.group(1).replace("\\/", "/");
      String lang = m.group(2);
      if (!(lang.startsWith("tur") || lang.startsWith("eng"))) continue;
      byte[] data;
      try {
        data = download(url);
      } catch (Exception e) {
        System.out.println("indirilemedi " + url + ": " + e);
        continue;
      }
      String asText = new String(data, StandardCharsets.ISO_8859_1);
      Matcher t = timing.matcher(asText);
      int raw = 0;
      while (t.find()) raw++;
      int old = countStarts(parseWith(new SubripParser(), data));
      int fixed = countStarts(lenient(data, lang));
      System.out.println(
          "GERCEK " + lang + " zaman_satiri=" + raw + " eski=" + old + " yeni=" + fixed + " " + url);
      assertTrue("yeni okuyucu daha az okudu: " + url, fixed >= old);
      checked++;
    }
    System.out.println("kontrol edilen gercek altyazi: " + checked);
  }
}
