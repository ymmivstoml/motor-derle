package com.stremio.mobile.player

import android.content.Context
import android.graphics.Color
import android.net.Uri
import android.view.View
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale

class ExoStreamPlayer(
    context: Context,
    private val settings: com.stremio.core.types.profile.Profile.Settings? = null
) : Player {
    override val engine: PlayerEngine = PlayerEngine.EXO

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableRuntimeState = MutableStateFlow(PlayerRuntimeState())

    override val runtimeState: StateFlow<PlayerRuntimeState> = mutableRuntimeState

    private val dataSourceFactory: androidx.media3.datasource.DataSource.Factory = run {
        // parti5: veri bekleme suresi 10 sn -> 30 sn (eski degeri). 10 sn'de istek kesilip
        // yeniden aciliyordu; her yeniden acilis ~2.3 sn kaybettiriyor ve videonun ilk parcasinin
        // tam ne zaman indigi kayitta gorunmuyordu. 30 sn ile "istek#N ilk veri" satiri ilk
        // parcanin gercek gelis zamanini gosterir.
        val httpDataSourceFactory = DefaultHttpDataSource.Factory()
            .setConnectTimeoutMs(30_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
        TracingDataSource.Factory(DefaultDataSource.Factory(appContext, httpDataSourceFactory))
    }

    // Normal: MKV'nin sonundaki "icindekiler tablosu" (Cues) okunur, ileri-geri sarma calisir.
    // MKV okuyucusu LenientExtractorsFactory: taninmayan sikistirmali altyazi izi yuzunden
    // butun dosyayi "ContentCompAlgo not supported" diye reddetmez, o izi atlar.
    private val normalSourceFactory = DefaultMediaSourceFactory(
        dataSourceFactory,
        LenientExtractorsFactory(),
    ).setLoadErrorHandlingPolicy(RETRY_POLICY)
        // Eklenti altyazilari: bozuk/karisik SRT'leri duzeltip okur (konusma atlamasin).
        .setSubtitleParserFactory(LenientSubtitleParserFactory())

    // Hizli baslangic: tablo beklenmez, video bastan hemen oynar. Bizim torrent motoru
    // dosyanin sonunu cok gec (bazen hic) getirdigi icin video 1-2 dk aciliyordu.
    private val fastStartSourceFactory = DefaultMediaSourceFactory(
        dataSourceFactory,
        LenientExtractorsFactory(androidx.media3.extractor.mkv.MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES),
    ).setLoadErrorHandlingPolicy(RETRY_POLICY)
        .setSubtitleParserFactory(LenientSubtitleParserFactory())

    /** Ilk goruntu geldi mi (gelmeden altyazi icin yeniden hazirlama yapilmiyor). */
    private var firstFrameRendered = false

    /** Hizli baslangic modunda mi (sarma icin once normal moda gecmek gerekiyor). */
    private var fastStartActive = false
    /** Hizli modda ertelenmis altyazi ekleme var mi. */
    private var pendingRebuild = false
    @Volatile private var tailReady = false
    @Volatile private var loadGeneration = 0

    private val exoPlayer = run {
        val mediaSourceFactory = normalSourceFactory

        val hardwareDecoding = settings?.hardwareDecoding ?: true
        val renderersFactory = object : DefaultRenderersFactory(appContext) {
            // Telefonun kendi cozuculeri calamazsa (EAC3 / DD+, AC3, DTS, TrueHD) ses FFmpeg ile
            // calinir. FFmpeg dosyalari uygulamada zaten MPV icin var; ExoPlayer da onlari kullaniyor.
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: androidx.media3.exoplayer.mediacodec.MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: androidx.media3.exoplayer.audio.AudioSink,
                eventHandler: android.os.Handler,
                eventListener: androidx.media3.exoplayer.audio.AudioRendererEventListener,
                out: java.util.ArrayList<androidx.media3.exoplayer.Renderer>,
            ) {
                super.buildAudioRenderers(
                    context,
                    extensionRendererMode,
                    mediaCodecSelector,
                    enableDecoderFallback,
                    audioSink,
                    eventHandler,
                    eventListener,
                    out,
                )
                runCatching {
                    if (androidx.media3.decoder.ffmpeg.FfmpegLibrary.isAvailable()) {
                        out.add(
                            androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer(
                                eventHandler,
                                eventListener,
                                audioSink,
                            )
                        )
                    }
                }
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): androidx.media3.exoplayer.audio.AudioSink {
                val audioPassthrough = settings?.audioPassthrough ?: false
                val surroundSound = settings?.surroundSound ?: false
                val audioCapabilities = if (!audioPassthrough || !surroundSound) {
                    val encodings = if (audioPassthrough) {
                        intArrayOf(
                            android.media.AudioFormat.ENCODING_PCM_16BIT,
                            android.media.AudioFormat.ENCODING_AC3,
                            android.media.AudioFormat.ENCODING_E_AC3,
                            android.media.AudioFormat.ENCODING_DTS,
                            android.media.AudioFormat.ENCODING_DTS_HD
                        )
                    } else {
                        intArrayOf(android.media.AudioFormat.ENCODING_PCM_16BIT)
                    }
                    val maxChannels = if (surroundSound) 8 else 2
                    androidx.media3.exoplayer.audio.AudioCapabilities(encodings, maxChannels)
                } else {
                    androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(context)
                }
                return androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                    .setAudioCapabilities(audioCapabilities)
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .build()
            }
        }.setEnableDecoderFallback(true)

        if (!hardwareDecoding) {
            renderersFactory.setMediaCodecSelector { mimeType, requiresSecure, requiresTunneling ->
                val decoders = androidx.media3.exoplayer.mediacodec.MediaCodecSelector.DEFAULT
                    .getDecoderInfos(mimeType, requiresSecure, requiresTunneling)
                decoders.filter { info ->
                    val name = info.name.lowercase()
                    name.startsWith("omx.google.") || name.startsWith("c2.android.") || name.contains(".sw.") || name.endsWith(".sw")
                }
            }
        }

        ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .setRenderersFactory(renderersFactory)
            .setLoadControl(
                // Varsayilan: oynatmadan once 2.5 sn veri bekler. Torrentte bu uzun
                // suruyor; 1 sn ile baslatip arka planda doldurmaya devam ediyoruz.
                androidx.media3.exoplayer.DefaultLoadControl.Builder()
                    .setBufferDurationsMs(
                        30_000,  // minBuffer
                        60_000,  // maxBuffer
                        1_000,   // oynatmaya baslamak icin
                        2_500,   // takilmadan sonra devam etmek icin
                    )
                    .build()
            )
            .build()
    }

    private var playerView: PlayerView? = null
    private var currentUri: Uri? = null
    private var currentStartPositionMs: Long = 0L
    private var currentSubtitles: List<ExternalSubtitle> = emptyList()
    private var currentPreferredSubtitleLang: String? = null
    private var currentSubtitleStyle = PlayerSubtitleStyle()

    private val listener = object : androidx.media3.common.Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            // Yukseltici ses oturumuna bagli: oturum degisince yeniden kur.
            releaseLoudnessEnhancer()
            applyVolumeBoost()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            publishState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            StartupTrace.log("oynatici durumu: " + when (playbackState) {
                androidx.media3.common.Player.STATE_BUFFERING -> "yukleniyor"
                androidx.media3.common.Player.STATE_READY -> "hazir"
                androidx.media3.common.Player.STATE_ENDED -> "bitti"
                else -> "bos"
            })
            publishState(ended = playbackState == androidx.media3.common.Player.STATE_ENDED)
        }

        override fun onRenderedFirstFrame() {
            StartupTrace.end("ilk goruntu ekranda")
            if (!firstFrameRendered) {
                firstFrameRendered = true
                // Dosya sonu (MKV Cues) ancak goruntu geldikten sonra isteniyor; acilistan once
                // istenince motorun dikkatini dagitip ilk parcayi geciktiriyordu.
                val uri = currentUri
                if (fastStartActive && uri != null) scheduleTailPrefetch(uri, loadGeneration)
                if (pendingRebuild) rebuildMediaItemPreservingPlayback()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // parti8 (sadece kayit): "Source error" tek basina sebebi soylemiyor. Hata kodunu ve
            // alttaki sebepleri de yaz; tam ayrinti (stack trace) da ayni etiketle Logcat'e gider.
            val causes = generateSequence(error.cause) { it.cause }
                .take(4)
                .joinToString(" <- ") { "${it.javaClass.name}: ${it.message?.take(300)}" }
            StartupTrace.log("hata kodu: ${error.errorCodeName} | sebep: $causes")
            android.util.Log.w(StartupTrace.TAG, "oynatici hatasi ayrintisi", error)
            StartupTrace.end("hata: ${error.message}")
            // parti9: hatanin asil sebebini de bildir. Ornek: bazi MKV'ler bir parcayi (genelde
            // altyaziyi) zlib ile sikistiriyor ("ContentCompAlgo 0"); ExoPlayer bunu acamiyor.
            // MainViewModel bu metne bakip MPV'ye geciyor.
            // Olu kaynak: motor 30 sn icinde torrentin bilgisini kimseden alamazsa 404 doner.
            // Ham "Response code: 404" yerine ne oldugunu soyle.
            val httpError = generateSequence(error.cause) { it.cause }
                .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                .firstOrNull()
            if (httpError != null && httpError.responseCode == 404 &&
                httpError.dataSpec.uri.host == "127.0.0.1"
            ) {
                publishState(
                    error = "Bu kaynağa bağlanılamadı: 30 saniye içinde torrenti paylaşan kimseye " +
                        "ulaşılamadı. Başka bir kaynak dene.",
                )
                return
            }
            val rootCause = generateSequence(error.cause) { it.cause }.lastOrNull()?.message
            val message = error.message ?: "Playback failed"
            publishState(error = if (rootCause.isNullOrBlank()) message else "$message: $rootCause")
        }

        override fun onTracksChanged(tracks: Tracks) {
            publishState()
        }

        override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
            publishState()
        }
    }

    init {
        exoPlayer.addListener(listener)
        scope.launch {
            while (isActive) {
                publishState()
                delay(500)
            }
        }
    }

    override fun createView(context: Context): View {
        return PlayerView(context).apply {
            useController = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
            keepScreenOn = true
            resizeMode = playerView?.resizeMode ?: AspectRatioFrameLayout.RESIZE_MODE_FIT
            player = exoPlayer
            playerView = this
            applySubtitleStyleToView()
        }
    }

    override fun load(
        uri: Uri,
        startPositionMs: Long,
        subtitles: List<ExternalSubtitle>,
        preferredSubtitleLang: String?,
        settings: com.stremio.core.types.profile.Profile.Settings?,
    ) {
        currentUri = uri
        currentStartPositionMs = startPositionMs
        currentSubtitles = subtitles
        currentPreferredSubtitleLang = preferredSubtitleLang

        loadGeneration++
        tailReady = false
        pendingRebuild = false
        firstFrameRendered = false
        val torrent = isLocalTorrent(uri)
        // Hizli mod: dosya sonundaki MKV dizini beklenmez. Kaldigin yerden acarken de
        // kullanilir; ileri konuma tahmini atlanir (ApproximateSeekMatroskaExtractor).
        fastStartActive = torrent
        StartupTrace.begin(uri)
        StartupTrace.log("baslangic konumu=${startPositionMs / 1000}sn, altyazi sayisi=${subtitles.size}, hizliBaslangic=$fastStartActive")
        setSource(uri, startPositionMs)
        exoPlayer.prepare()
        publishState(error = null, ended = false)
    }

    override fun retry() {
        mutableRuntimeState.value = mutableRuntimeState.value.copy(error = null, ended = false)
        currentUri?.let { uri ->
            val resumePosition = exoPlayer.currentPosition.coerceAtLeast(currentStartPositionMs)
            pendingRebuild = false
            setSource(uri, resumePosition)
        }
        exoPlayer.prepare()
        exoPlayer.play()
    }

    fun reportNonFatalError(message: String?) {
        if (message == null) return
        publishState(error = message, ended = false)
    }

    override fun play() {
        exoPlayer.play()
        publishState()
    }

    override fun pause() {
        exoPlayer.pause()
        publishState()
    }

    override fun seekTo(positionMs: Long) {
        val uri = currentUri
        if (fastStartActive && uri != null && !tailReady) {
            // Dosya sonundaki dizin daha inmedi: beklemeden tahmini atla.
            StartupTrace.log("sarma istendi: tahmini atlama (dosya sonu henuz yok)")
            exoPlayer.seekTo(positionMs)
            publishState()
            return
        }
        if (fastStartActive && uri != null) {
            // Dizin indi: normal moda gecip tam istenen yerden baslat.
            StartupTrace.log("sarma istendi: normal moda geciliyor (son kisim hazir=$tailReady)")
            fastStartActive = false
            pendingRebuild = false
            val wasPlaying = exoPlayer.isPlaying || exoPlayer.playWhenReady
            setSource(uri, positionMs.coerceAtLeast(0L))
            exoPlayer.prepare()
            if (wasPlaying) exoPlayer.play()
            publishState(error = null, ended = false)
            return
        }
        exoPlayer.seekTo(positionMs)
        publishState()
    }

    private var volumeBoost = 1f
    private var loudnessEnhancer: android.media.audiofx.LoudnessEnhancer? = null

    override fun setVolumeBoost(boost: Float) {
        volumeBoost = boost.coerceIn(1f, MAX_VOLUME_BOOST)
        applyVolumeBoost()
    }

    private fun applyVolumeBoost() {
        if (volumeBoost <= 1.001f) {
            loudnessEnhancer?.enabled = false
            return
        }
        val sessionId = exoPlayer.audioSessionId
        if (sessionId == androidx.media3.common.C.AUDIO_SESSION_ID_UNSET) return
        runCatching {
            val enhancer = loudnessEnhancer
                ?: android.media.audiofx.LoudnessEnhancer(sessionId).also { loudnessEnhancer = it }
            // Kubik olcek (mpv ile ayni): gain_dB = 60 * log10(boost).
            val gainMb = (6000.0 * kotlin.math.log10(volumeBoost.toDouble())).toInt()
            enhancer.setTargetGain(gainMb)
            enhancer.enabled = true
        }.onFailure { android.util.Log.w("ExoStreamPlayer", "Ses yukseltme acilamadi", it) }
    }

    private fun releaseLoudnessEnhancer() {
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
    }

    override fun setPlaybackSpeed(speed: Float) {
        exoPlayer.setPlaybackSpeed(speed)
        publishState()
    }

    override fun setResizeMode(mode: PlayerResizeMode) {
        playerView?.resizeMode = when (mode) {
            PlayerResizeMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            PlayerResizeMode.STRETCH -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            PlayerResizeMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
    }

    override fun selectAudioTrack(id: String) {
        val parsed = ExoTrackId.parse(id) ?: return
        if (parsed.type != PlayerTrackType.AUDIO) return
        selectTrack(parsed, C.TRACK_TYPE_AUDIO)
    }

    override fun selectSubtitleTrack(id: String) {
        val parsed = ExoTrackId.parse(id) ?: return
        if (parsed.type != PlayerTrackType.SUBTITLE) return
        enableTextTracks()
        selectTrack(parsed, C.TRACK_TYPE_TEXT)
    }

    override fun disableSubtitles() {
        val disabledTypes = exoPlayer.trackSelectionParameters.disabledTrackTypes.toMutableSet()
        disabledTypes.add(C.TRACK_TYPE_TEXT)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setDisabledTrackTypes(disabledTypes)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .build()
        publishState()
    }

    override fun setSubtitleStyle(style: PlayerSubtitleStyle) {
        currentSubtitleStyle = style
        applySubtitleStyleToView()
    }

    override fun addExternalSubtitleTracks(tracks: List<ExternalSubtitle>) {
        val unique = (currentSubtitles + tracks)
            .distinctBy { it.id }
        if (unique.size == currentSubtitles.size) return
        currentSubtitles = unique
        rebuildMediaItemPreservingPlayback()
    }

    override fun addLocalSubtitle(track: ExternalSubtitle) {
        currentPreferredSubtitleLang = LanguageCatalog.LOCAL_SUBTITLES_LANGUAGE
        addExternalSubtitleTracks(
            listOf(
                track.copy(
                    lang = track.lang.ifBlank { LanguageCatalog.LOCAL_SUBTITLES_LANGUAGE },
                    origin = "LOCAL",
                    embedded = false,
                    local = true,
                )
            )
        )
        enableTextTracks()
    }

    override fun release() {
        loadGeneration++
        scope.cancel()
        playerView?.player = null
        playerView = null
        exoPlayer.removeListener(listener)
        releaseLoudnessEnhancer()
        exoPlayer.release()
        mutableRuntimeState.value = PlayerRuntimeState()
    }

    private fun applySubtitleStyleToView() {
        playerView?.subtitleView?.let { subView ->
            val style = currentSubtitleStyle
            subView.setApplyEmbeddedFontSizes(false)
            subView.setApplyEmbeddedStyles(false)
            subView.setFractionalTextSize(0.0533f * (style.sizePercent / 100f))

            val textColor = parseSubtitleColor(style.textColor, Color.WHITE)
            val backgroundColor = parseSubtitleColor(style.backgroundColor, Color.TRANSPARENT)
            val outlineColor = parseSubtitleColor(style.outlineColor, Color.BLACK)
            subView.setStyle(
                CaptionStyleCompat(
                    textColor,
                    backgroundColor,
                    Color.TRANSPARENT,
                    if (Color.alpha(outlineColor) == 0) {
                        CaptionStyleCompat.EDGE_TYPE_NONE
                    } else {
                        CaptionStyleCompat.EDGE_TYPE_OUTLINE
                    },
                    outlineColor,
                    null,
                )
            )

            val maxPaddingPx = with(subView.resources.displayMetrics) { 150 * density }
            val bottomPadding = ((style.offsetPercent / 100f) * maxPaddingPx).toInt()
            subView.setPadding(subView.paddingLeft, subView.paddingTop, subView.paddingRight, bottomPadding)
        }
    }

    private fun setSource(uri: Uri, positionMs: Long) {
        val item = buildMediaItem(uri, currentSubtitles, currentPreferredSubtitleLang)
        val factory = if (fastStartActive) fastStartSourceFactory else normalSourceFactory
        exoPlayer.setMediaSource(factory.createMediaSource(item), positionMs)
    }

    private fun isLocalTorrent(uri: Uri): Boolean =
        uri.host == "127.0.0.1" && Regex("^/[0-9a-fA-F]{40}/").containsMatchIn(uri.path ?: "")

    /**
     * Dosyanin sonundaki kismi (MKV icindekiler tablosu) arka planda motora indirtir.
     * Inince sarma ve ertelenmis altyazi ekleme hizli calisir.
     */
    /**
     * Dosya sonu sadece ileri-geri sarma (ve altyazi ekleme) icin lazim; izlenen kisim icin
     * hemen gerekmiyor. Oynaticinin onunde yeterli tampon olusmadan istenirse motor ikisini
     * birden acil indirmeye calisir ve video takilir. Bu yuzden once tampon beklenir
     * (en fazla [TAIL_PREFETCH_MAX_WAIT_MS]).
     */
    private fun scheduleTailPrefetch(uri: Uri, generation: Int) {
        scope.launch {
            val started = android.os.SystemClock.elapsedRealtime()
            while (isActive && generation == loadGeneration) {
                val ahead = exoPlayer.bufferedPosition - exoPlayer.currentPosition
                val waited = android.os.SystemClock.elapsedRealtime() - started
                if (ahead >= TAIL_PREFETCH_MIN_BUFFER_MS || waited >= TAIL_PREFETCH_MAX_WAIT_MS) {
                    StartupTrace.log(
                        "dosya sonu isteniyor (onde tampon=${ahead / 1000}sn, bekleme=${waited / 1000}sn)",
                    )
                    prefetchTail(uri, generation)
                    return@launch
                }
                delay(1_000)
            }
        }
    }

    private fun prefetchTail(uri: Uri, generation: Int) {
        val base = uri.toString()
        // "download=1" KULLANMA: motor bunu "dosyayi indir" sayip 4 GB'lik dosyanin tamamini
        // en yuksek oncelige aliyordu; bant genisligi dosyaya dagilip videonun basi/devami
        // gecikiyordu (acilis 40-100 sn, 20. saniyede takilma). Duz Range istegi motorda
        // "dosya sonu bilgisi" olarak isleniyor ve sadece o bolumu one aliyor.
        val downloadUrl = base
        Thread {
            try {
                val size = runCatching {
                    val c = java.net.URL(base).openConnection() as java.net.HttpURLConnection
                    c.requestMethod = "HEAD"
                    c.connectTimeout = 10_000
                    c.readTimeout = 60_000
                    try { c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L } finally { c.disconnect() }
                }.getOrDefault(-1L)
                if (size <= 0L) return@Thread
                val start = (size - TAIL_PREFETCH_BYTES).coerceAtLeast(0L)
                repeat(4) { attempt ->
                    if (generation != loadGeneration) return@Thread
                    val ok = runCatching {
                        val c = java.net.URL(downloadUrl).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 10_000
                        c.readTimeout = 60_000
                        c.setRequestProperty("Range", "bytes=$start-${size - 1}")
                        try {
                            var total = 0L
                            val buf = ByteArray(64 * 1024)
                            c.inputStream.use { input ->
                                while (true) {
                                    if (generation != loadGeneration) return@runCatching false
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                }
                            }
                            total >= size - start
                        } finally {
                            c.disconnect()
                        }
                    }.getOrDefault(false)
                    StartupTrace.log("dosya sonu indirme denemesi ${attempt + 1}: ${if (ok) "tamam" else "olmadi"}")
                    if (ok) {
                        tailReady = true
                        scope.launch { onTailReady(generation) }
                        return@Thread
                    }
                }
            } catch (_: Exception) {
            }
        }.apply { isDaemon = true; start() }
    }

    private fun onTailReady(generation: Int) {
        if (generation != loadGeneration) return
        if (fastStartActive && pendingRebuild) rebuildMediaItemPreservingPlayback()
    }

    private fun rebuildMediaItemPreservingPlayback() {
        val uri = currentUri ?: return
        StartupTrace.log("oynatici yeniden hazirlaniyor (altyazi eklendi: ${currentSubtitles.size})")
        if (!firstFrameRendered) {
            // Video daha acilmadan oynaticiyi yeniden hazirlamak motorda istegin takilmasina
            // yol aciyordu (30 sn veri gelmiyordu). Ilk goruntu gelince ekleniyor.
            pendingRebuild = true
            StartupTrace.log("altyazi ekleme ilk goruntuye ertelendi")
            return
        }
        val position = exoPlayer.currentPosition.coerceAtLeast(0L)
        if (fastStartActive && position > 2_000L) {
            if (!tailReady) {
                // Hizli modda video basa donmesin diye bekletiliyor; dosyanin sonu inince
                // (ya da kullanici sarinca) altyazilarla birlikte normal moda gecilecek.
                pendingRebuild = true
                StartupTrace.log("altyazi ekleme ertelendi (dosya sonu bekleniyor)")
                return
            }
            fastStartActive = false
        }
        pendingRebuild = false
        val wasPlaying = exoPlayer.isPlaying || exoPlayer.playWhenReady
        val speed = exoPlayer.playbackParameters.speed
        setSource(uri, position)
        exoPlayer.prepare()
        exoPlayer.setPlaybackSpeed(speed)
        if (wasPlaying) {
            exoPlayer.play()
        } else {
            exoPlayer.pause()
        }
        publishState(error = null, ended = false)
    }

    private fun buildMediaItem(
        uri: Uri,
        subtitles: List<ExternalSubtitle>,
        preferredSubtitleLang: String?,
    ): MediaItem {
        val subtitleConfigs = subtitles.map { sub ->
            val isDefault = preferredSubtitleLang != null &&
                LanguageCatalog.matches(sub.lang, preferredSubtitleLang)
            val label = configLabel(sub)
            MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                .setId(sub.id)
                .setMimeType(inferSubtitleMime(sub.url))
                .setLanguage(sub.lang)
                .setLabel(label)
                .setSelectionFlags(if (isDefault) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
        return MediaItem.Builder()
            .setUri(uri)
            .setSubtitleConfigurations(subtitleConfigs)
            .build()
    }

    private fun selectTrack(parsed: ExoTrackId, media3Type: Int) {
        val group = exoPlayer.currentTracks.groups.getOrNull(parsed.groupIndex) ?: return
        if (group.type != media3Type || parsed.trackIndex !in 0 until group.length) return
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, parsed.trackIndex))
            .build()
        publishState()
    }

    private fun enableTextTracks() {
        val disabledTypes = exoPlayer.trackSelectionParameters.disabledTrackTypes.toMutableSet()
        disabledTypes.remove(C.TRACK_TYPE_TEXT)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
            .buildUpon()
            .setDisabledTrackTypes(disabledTypes)
            .build()
    }

    // Ses/altyazi listesi sadece parcalar ya da altyazilar degisince yeniden hesaplaniyor.
    // Onceden her yarim saniyede (her altyazi icin tum listeyi tarayarak) bastan kuruluyordu.
    private var cachedTracks: androidx.media3.common.Tracks? = null
    private var cachedSubtitlesRef: List<ExternalSubtitle>? = null
    private var cachedAudioOptions: List<PlayerTrackOption> = emptyList()
    private var cachedTextOptions: List<PlayerTrackOption> = emptyList()

    private fun publishState(
        error: String? = mutableRuntimeState.value.error,
        ended: Boolean = exoPlayer.playbackState == androidx.media3.common.Player.STATE_ENDED,
    ) {
        val tracks = exoPlayer.currentTracks
        if (tracks !== cachedTracks || currentSubtitles !== cachedSubtitlesRef) {
            cachedTracks = tracks
            cachedSubtitlesRef = currentSubtitles
            cachedAudioOptions = getTrackOptions(C.TRACK_TYPE_AUDIO)
            cachedTextOptions = getTrackOptions(C.TRACK_TYPE_TEXT)
        }
        val videoFormat = exoPlayer.videoFormat
        val videoWidth = videoFormat?.width ?: 0
        val videoHeight = videoFormat?.height ?: 0
        val videoFrameRate = videoFormat?.frameRate ?: 0f

        mutableRuntimeState.value = PlayerRuntimeState(
            isPlaying = exoPlayer.isPlaying,
            isBuffering = exoPlayer.playbackState == androidx.media3.common.Player.STATE_BUFFERING,
            positionMs = exoPlayer.currentPosition.coerceAtLeast(0L),
            durationMs = if (exoPlayer.duration == C.TIME_UNSET) 0L else exoPlayer.duration.coerceAtLeast(0L),
            bufferedPositionMs = exoPlayer.bufferedPosition.coerceAtLeast(0L),
            speed = exoPlayer.playbackParameters.speed,
            audioTracks = cachedAudioOptions,
            subtitleTracks = cachedTextOptions,
            subtitlesDisabled = exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT),
            error = error,
            ended = ended,
            videoWidth = videoWidth,
            videoHeight = videoHeight,
            videoFrameRate = videoFrameRate,
        )
    }

    private fun getTrackOptions(trackType: Int): List<PlayerTrackOption> {
        val options = mutableListOf<PlayerTrackOption>()
        for ((groupIndex, group) in exoPlayer.currentTracks.groups.withIndex()) {
            if (group.type != trackType) continue
            for (trackIndex in 0 until group.length) {
                val format = group.getTrackFormat(trackIndex)
                val externalSubtitle = if (trackType == C.TRACK_TYPE_TEXT) {
                    findExternalSubtitle(format.id, group.mediaTrackGroup.id, format.label, format.language)
                } else {
                    null
                }
                val lang = LanguageCatalog.toCode(format.language)
                    ?: LanguageCatalog.toCode(externalSubtitle?.lang)
                val label = externalSubtitle?.let { buildExternalSubtitleLabel(it) }
                    ?: format.label
                    ?: lang?.uppercase(Locale.ROOT)
                    ?: if (trackType == C.TRACK_TYPE_AUDIO) {
                        "Track ${options.size + 1}"
                    } else {
                        "Subtitles ${options.size + 1}"
                    }
                val optionType = if (trackType == C.TRACK_TYPE_AUDIO) PlayerTrackType.AUDIO else PlayerTrackType.SUBTITLE
                options.add(
                    PlayerTrackOption(
                        id = ExoTrackId(
                            type = optionType,
                            groupIndex = groupIndex,
                            trackIndex = trackIndex,
                        ).encode(),
                        type = optionType,
                        label = label,
                        language = format.language ?: externalSubtitle?.lang,
                        selected = group.isTrackSelected(trackIndex),
                        languageCode = lang,
                        origin = externalSubtitle?.origin ?: if (trackType == C.TRACK_TYPE_TEXT) "EMBEDDED" else "AUDIO",
                        url = externalSubtitle?.url,
                        fallbackUrl = externalSubtitle?.fallbackUrl,
                        addonSubtitleId = externalSubtitle?.addonSubtitleId,
                        embedded = trackType == C.TRACK_TYPE_TEXT && externalSubtitle == null,
                        local = externalSubtitle?.local == true,
                        exclusive = externalSubtitle?.exclusive == true,
                    )
                )
            }
        }
        return options
    }

    private fun findExternalSubtitle(
        formatId: String?,
        groupId: String?,
        label: String?,
        language: String?,
    ): ExternalSubtitle? {
        // ExoPlayer, disaridan eklenen altyazilarin kimligine kaynak sirasina gore
        // "1:" gibi bir onek ekliyor (MergingMediaSource). Onek yuzunden eslesme bulunamayinca
        // eklenti altyazisi "EMBEDDED" (dosyanin icinde) diye gorunuyordu.
        fun stripPrefix(value: String?): String? = value?.let { v ->
            val idx = v.indexOf(':')
            if (idx in 1..3 && v.substring(0, idx).all { it.isDigit() }) v.substring(idx + 1) else v
        }
        val candidates = listOfNotNull(formatId, groupId, stripPrefix(formatId), stripPrefix(groupId)).toSet()
        return currentSubtitles.firstOrNull { subtitle -> subtitle.id in candidates }
            ?: currentSubtitles.firstOrNull { subtitle ->
                // Altyaziyi eklerken verdigimiz etiketin aynisi geri geliyor.
                label != null &&
                    (configLabel(subtitle) == label || subtitle.label == label) &&
                    LanguageCatalog.matches(subtitle.lang, language)
            }
    }

    /** Altyazi listesinde gorunen ad; eklerken ve geri eslestirirken ayni olmali. */
    private fun configLabel(subtitle: ExternalSubtitle): String {
        val base = subtitle.label?.takeIf { it.isNotBlank() } ?: subtitle.lang
        return if (subtitle.source != null && subtitle.source != base) "$base (${subtitle.source})" else base
    }

    private fun buildExternalSubtitleLabel(subtitle: ExternalSubtitle): String {
        val base = subtitle.label?.takeIf { it.isNotBlank() } ?: subtitle.lang.uppercase(Locale.ROOT)
        // "OpenSubtitles v3 (OpenSubtitles v3)" gibi tekrarlari onle
        return if (subtitle.source != null && !subtitle.source.equals(base, ignoreCase = true)) {
            "$base (${subtitle.source})"
        } else {
            base
        }
    }
}

/** Addon subtitle URLs rarely carry a useful Content-Type; guess from the file extension. */
private fun inferSubtitleMime(url: String): String {
    val path = url.substringBefore('?').substringBefore('#')
    return when {
        path.endsWith(".vtt", ignoreCase = true) -> MimeTypes.TEXT_VTT
        path.endsWith(".ass", ignoreCase = true) || path.endsWith(".ssa", ignoreCase = true) -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }
}

private fun parseSubtitleColor(value: String?, fallback: Int): Int {
    val raw = value?.trim()?.takeIf { it.isNotBlank() } ?: return fallback
    return runCatching {
        when {
            raw.length == 9 && raw.startsWith("#") -> {
                val alpha = raw.substring(1, 3)
                val rgb = raw.substring(3)
                Color.parseColor("#$alpha$rgb")
            }
            raw.length == 7 && raw.startsWith("#") -> Color.parseColor(raw)
            else -> Color.parseColor(raw)
        }
    }.getOrDefault(fallback)
}

private const val TAIL_PREFETCH_BYTES = 8L * 1024 * 1024
/** Dosya sonunu istemeden once oynaticinin onunde olmasi gereken tampon. */
private const val TAIL_PREFETCH_MIN_BUFFER_MS = 15_000L
/** Tampon hic olusmazsa dosya sonu en gec bu kadar sonra istenir (altyazilar icin). */
private const val TAIL_PREFETCH_MAX_WAIT_MS = 45_000L

/**
 * Motor eslere ulasana kadar istekler zaman asimina dusebiliyor: hemen hata verme, uzun sure
 * (yaklasik 5 dk) tekrar dene ve denemeler arasinda bekleme (normalde 1-5 sn artarak bekliyordu).
 */
private val RETRY_POLICY = object : androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(40) {
    override fun getRetryDelayMsFor(
        loadErrorInfo: androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy.LoadErrorInfo,
    ): Long {
        val base = super.getRetryDelayMsFor(loadErrorInfo)
        return if (base == C.TIME_UNSET) base else 300L
    }
}
