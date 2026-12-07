package com.stremio.mobile.player

import android.net.Uri
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser

/**
 * ExoPlayer'in varsayilan okuyucu listesi; tek fark MKV icin [LenientMatroskaExtractor]
 * kullanilmasi (taninmayan sikistirmali altyazi izi yuzunden butun dosyayi reddetmez).
 */
class LenientExtractorsFactory(
    private val matroskaFlags: Int = 0,
) : ExtractorsFactory {

    private val base = DefaultExtractorsFactory().setMatroskaExtractorFlags(matroskaFlags)
    private var subtitleParserFactory: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var textTrackTranscodingEnabled = true

    @Synchronized
    override fun setSubtitleParserFactory(
        subtitleParserFactory: SubtitleParser.Factory,
    ): ExtractorsFactory {
        this.subtitleParserFactory = subtitleParserFactory
        base.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    @Synchronized
    override fun experimentalSetTextTrackTranscodingEnabled(
        textTrackTranscodingEnabled: Boolean,
    ): ExtractorsFactory {
        this.textTrackTranscodingEnabled = textTrackTranscodingEnabled
        base.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> = createExtractors(Uri.EMPTY, emptyMap())

    @Synchronized
    override fun createExtractors(
        uri: Uri,
        responseHeaders: Map<String, List<String>>,
    ): Array<Extractor> =
        base.createExtractors(uri, responseHeaders)
            .map { extractor ->
                if (extractor is MatroskaExtractor) {
                    LenientMatroskaExtractor(
                        subtitleParserFactory,
                        matroskaFlags or
                            if (textTrackTranscodingEnabled) 0 else MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                    )
                } else {
                    extractor
                }
            }
            .toTypedArray()
}
