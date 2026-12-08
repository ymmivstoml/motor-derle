package com.stremio.mobile.player;

import android.util.Log;
import androidx.annotation.Nullable;
import androidx.media3.common.Format;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.util.Consumer;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.extractor.text.CuesWithTiming;
import androidx.media3.extractor.text.DefaultSubtitleParserFactory;
import androidx.media3.extractor.text.SubtitleParser;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Eklentilerden (OpenSubtitles vb.) gelen altyazilari ExoPlayer'a vermeden once duzelten
 * ayristirici fabrikasi.
 *
 * <p>ExoPlayer'in SRT okuyucusu kati: sira numarasi satiri bozuksa, zaman satirinda milisaniye
 * virgul yerine noktayla yazilmissa, satir sonlari karisiksa ya da iki kayit arasinda bos satir
 * yoksa o konusmayi sessizce ATLIYOR. Ayrica UTF-8 olmayan (ornegin Turkce windows-1254)
 * dosyalarda harfler bozuluyor. Bu sinif dosyayi once dogru karakter kumesiyle okur, tum zaman
 * satirlarini esnek bir kalipla bulur ve temiz bir SRT yeniden yazar. Dosya aslinda WebVTT ya da
 * ASS/SSA ise (adres uzantisiz geldigi icin SRT sanilmis) dogru okuyucuya yonlendirir.
 */
@UnstableApi
public final class LenientSubtitleParserFactory implements SubtitleParser.Factory {

  private static final String TAG = "StremioPerf";
  private final SubtitleParser.Factory delegate;

  public LenientSubtitleParserFactory() {
    this(new DefaultSubtitleParserFactory());
  }

  public LenientSubtitleParserFactory(SubtitleParser.Factory delegate) {
    this.delegate = delegate;
  }

  @Override
  public boolean supportsFormat(Format format) {
    return delegate.supportsFormat(format);
  }

  @Override
  public int getCueReplacementBehavior(Format format) {
    return delegate.getCueReplacementBehavior(format);
  }

  @Override
  public SubtitleParser create(Format format) {
    if (MimeTypes.APPLICATION_SUBRIP.equals(format.sampleMimeType)) {
      return new NormalizingSubripParser(delegate, format);
    }
    return delegate.create(format);
  }

  /** SRT sanilan dosyayi duzeltip okuyan ayristirici. */
  static final class NormalizingSubripParser implements SubtitleParser {

    // 0:01:02,345 / 00:01:02.345 / 00:01:02:345 / 01:02,34 (saat ve milisaniye istege bagli)
    private static final String TIME =
        "(?:(\\d{1,2})\\s*:\\s*)?(\\d{1,2})\\s*:\\s*(\\d{1,2})(?:\\s*[,.:]\\s*(\\d{1,3}))?";
    private static final Pattern TIMING =
        Pattern.compile("^\\s*" + TIME + "\\s*-+>\\s*" + TIME + ".*$");
    private static final Pattern INDEX = Pattern.compile("^\\s*\\d+\\s*$");

    private final SubtitleParser.Factory delegate;
    private final Format format;

    NormalizingSubripParser(SubtitleParser.Factory delegate, Format format) {
      this.delegate = delegate;
      this.format = format;
    }

    @Override
    public int getCueReplacementBehavior() {
      return delegate.getCueReplacementBehavior(format);
    }

    @Override
    public void parse(
        byte[] data,
        int offset,
        int length,
        OutputOptions outputOptions,
        Consumer<CuesWithTiming> output) {
      String text = decode(data, offset, length, format.language);
      String head = text.substring(0, Math.min(text.length(), 4096));
      String trimmedHead = head.trim();

      if (trimmedHead.startsWith("WEBVTT")) {
        parseAs(MimeTypes.TEXT_VTT, text, outputOptions, output);
        return;
      }
      if (head.contains("[Script Info]") || head.contains("[V4+ Styles]")
          || head.contains("[V4 Styles]")) {
        parseAs(MimeTypes.TEXT_SSA, text, outputOptions, output);
        return;
      }

      NormalizeResult result = normalizeSrt(text);
      if (result.cueCount == 0) {
        Log.w(TAG, "Altyazi: tanınan zaman satiri yok, olduğu gibi deneniyor");
        parseAs(MimeTypes.APPLICATION_SUBRIP, text, outputOptions, output);
        return;
      }
      byte[] clean = result.srt.getBytes(StandardCharsets.UTF_8);
      delegate
          .create(format.buildUpon().setSampleMimeType(MimeTypes.APPLICATION_SUBRIP).build())
          .parse(clean, 0, clean.length, outputOptions, output);
    }

    private void parseAs(
        String mimeType, String text, OutputOptions outputOptions, Consumer<CuesWithTiming> output) {
      byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
      delegate
          .create(format.buildUpon().setSampleMimeType(mimeType).build())
          .parse(bytes, 0, bytes.length, outputOptions, output);
    }

    static final class NormalizeResult {
      final String srt;
      final int cueCount;

      NormalizeResult(String srt, int cueCount) {
        this.srt = srt;
        this.cueCount = cueCount;
      }
    }

    /** Her zaman satirini bulur, aradaki metni toplar, temiz SRT yazar. */
    static NormalizeResult normalizeSrt(String text) {
      String[] lines = text.replace("\r\n", "\n").replace('\r', '\n').split("\n", -1);
      StringBuilder out = new StringBuilder(text.length() + 256);
      int count = 0;
      int i = 0;
      while (i < lines.length) {
        Matcher m = TIMING.matcher(lines[i]);
        if (!m.matches()) {
          i++;
          continue;
        }
        long start = millis(m, 1);
        long end = millis(m, 5);
        i++;
        StringBuilder body = new StringBuilder();
        while (i < lines.length && !TIMING.matcher(lines[i]).matches()) {
          String line = lines[i];
          // Bir sonraki kaydin sira numarasi (hemen ardindan zaman satiri geliyorsa) metin degil.
          boolean nextIsTiming =
              i + 1 < lines.length && TIMING.matcher(lines[i + 1]).matches();
          if (nextIsTiming && INDEX.matcher(line).matches()) {
            i++;
            continue;
          }
          String trimmed = line.trim();
          if (!trimmed.isEmpty()) {
            if (body.length() > 0) {
              body.append('\n');
            }
            body.append(trimmed);
          }
          i++;
        }
        if (body.length() == 0 || end < start) {
          continue;
        }
        count++;
        out.append(count).append('\n');
        out.append(format(start)).append(" --> ").append(format(end)).append('\n');
        out.append(body).append("\n\n");
      }
      return new NormalizeResult(out.toString(), count);
    }

    private static long millis(Matcher m, int group) {
      String h = m.group(group);
      String min = m.group(group + 1);
      String s = m.group(group + 2);
      String frac = m.group(group + 3);
      long ms = 0;
      if (frac != null) {
        // ",5" = 500 ms, ",50" = 500 ms, ",500" = 500 ms
        String padded = (frac + "00").substring(0, 3);
        ms = Long.parseLong(padded);
      }
      return (h == null ? 0 : Long.parseLong(h)) * 3_600_000L
          + Long.parseLong(min) * 60_000L
          + Long.parseLong(s) * 1_000L
          + ms;
    }

    private static String format(long totalMs) {
      long h = totalMs / 3_600_000L;
      long m = (totalMs / 60_000L) % 60;
      long s = (totalMs / 1_000L) % 60;
      long ms = totalMs % 1_000L;
      return String.format(Locale.US, "%02d:%02d:%02d,%03d", h, m, s, ms);
    }

    /** BOM > gecerli UTF-8 > dile gore eski Windows kodlamasi. */
    static String decode(byte[] data, int offset, int length, @Nullable String language) {
      if (length >= 3
          && (data[offset] & 0xFF) == 0xEF
          && (data[offset + 1] & 0xFF) == 0xBB
          && (data[offset + 2] & 0xFF) == 0xBF) {
        return new String(data, offset + 3, length - 3, StandardCharsets.UTF_8);
      }
      if (length >= 2 && (data[offset] & 0xFF) == 0xFF && (data[offset + 1] & 0xFF) == 0xFE) {
        return new String(data, offset + 2, length - 2, StandardCharsets.UTF_16LE);
      }
      if (length >= 2 && (data[offset] & 0xFF) == 0xFE && (data[offset + 1] & 0xFF) == 0xFF) {
        return new String(data, offset + 2, length - 2, StandardCharsets.UTF_16BE);
      }
      try {
        return StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data, offset, length))
            .toString();
      } catch (CharacterCodingException e) {
        Charset legacy = legacyCharset(language);
        Log.i(TAG, "Altyazi UTF-8 degil, " + legacy.name() + " ile okunuyor (dil=" + language + ")");
        return new String(data, offset, length, legacy);
      }
    }

    private static Charset legacyCharset(@Nullable String language) {
      String lang = language == null ? "" : language.toLowerCase(Locale.ROOT);
      String name;
      if (lang.startsWith("tr") || lang.startsWith("tur")) {
        name = "windows-1254";
      } else if (lang.startsWith("ru") || lang.startsWith("uk") || lang.startsWith("bg")
          || lang.startsWith("sr") || lang.startsWith("mk") || lang.startsWith("be")) {
        name = "windows-1251";
      } else if (lang.startsWith("ar") || lang.startsWith("fa")) {
        name = "windows-1256";
      } else if (lang.startsWith("el") || lang.startsWith("gre")) {
        name = "windows-1253";
      } else if (lang.startsWith("he") || lang.startsWith("heb")) {
        name = "windows-1255";
      } else if (lang.startsWith("pl") || lang.startsWith("cs") || lang.startsWith("cz")
          || lang.startsWith("sk") || lang.startsWith("hu") || lang.startsWith("ro")
          || lang.startsWith("hr") || lang.startsWith("sl") || lang.startsWith("bs")) {
        name = "windows-1250";
      } else {
        name = "windows-1252";
      }
      try {
        return Charset.forName(name);
      } catch (RuntimeException e) {
        return StandardCharsets.ISO_8859_1;
      }
    }
  }
}
