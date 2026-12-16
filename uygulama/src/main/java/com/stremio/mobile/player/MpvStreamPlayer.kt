package com.stremio.mobile.player

import android.content.Context
import android.net.Uri
import android.view.SurfaceHolder
import android.view.View
import `is`.xyz.mpv.BaseMPVView
import `is`.xyz.mpv.MPVLib
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class MpvStreamPlayer(
    context: Context,
    private val settings: com.stremio.core.types.profile.Profile.Settings? = null
) : Player {
    override val engine: PlayerEngine = PlayerEngine.MPV

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutableRuntimeState = MutableStateFlow(PlayerRuntimeState())

    override val runtimeState: StateFlow<PlayerRuntimeState> = mutableRuntimeState

    private var view: StremioMpvView? = null
    private var initialized = false
    private var surfaceReady = false
    private var released = false
    private var fileLoaded = false
    private var eofReached = false
    private val addedSubtitleIds = mutableSetOf<String>()
    @Volatile private var subtitleGeneration = 0
    private var resizeMode = PlayerResizeMode.FIT

    private var currentUri: Uri? = null
    private var currentStartPositionMs: Long = 0L
    private var currentSubtitles: List<ExternalSubtitle> = emptyList()
    private var currentPreferredSubtitleLang: String? = null
    private var currentSubtitleStyle = PlayerSubtitleStyle()

    private val propertyReader = object : MpvTrackPropertyReader {
        override fun getInt(property: String): Int? = runCatching { MPVLib.getPropertyInt(property) }.getOrNull()
        override fun getString(property: String): String? = runCatching { MPVLib.getPropertyString(property) }.getOrNull()
        override fun getBoolean(property: String): Boolean? = runCatching { MPVLib.getPropertyBoolean(property) }.getOrNull()
    }

    // Ses/altyazi listesi ve goruntu bilgisi: sadece degisince yeniden okunuyor. Onceden her
    // video karesinde (saniyede ~25 kez) hepsi bastan okunuyordu; altyazi basina ~6 ayri soru
    // demek. Bu, oynatici ekraninin surekli yeniden cizilmesine ve dokunma gecikmesine yol aciyordu.
    @Volatile private var tracksDirty = true
    @Volatile private var cachedAudioTracks: List<PlayerTrackOption> = emptyList()
    @Volatile private var cachedSubtitleTracks: List<PlayerTrackOption> = emptyList()
    @Volatile private var cachedSubtitlesDisabled = true
    @Volatile private var cachedWidth = 0
    @Volatile private var cachedHeight = 0
    @Volatile private var cachedFps = 0f

    private val observer = object : MPVLib.EventObserver {
        override fun eventProperty(property: String) {
            if (property == "track-list") publishState(refreshTracks = true)
        }

        override fun eventProperty(property: String, value: Long) {
            publishState()
        }

        override fun eventProperty(property: String, value: Boolean) {
            if (property == "eof-reached") eofReached = value
            publishState()
        }

        override fun eventProperty(property: String, value: String) {
            // aid / sid: secili ses ya da altyazi degisti.
            publishState(refreshTracks = true)
        }

        override fun eventProperty(property: String, value: Double) {
            // Konum her karede degisiyor; o zaten asagidaki dongude yarim saniyede bir okunuyor.
            if (property == "time-pos/full") return
            publishState()
        }

        override fun event(eventId: Int) {
            when (eventId) {
                MPVLib.MpvEvent.MPV_EVENT_FILE_LOADED -> {
                    fileLoaded = true
                    // Once kaldigi yere atla, altyazilari sonra ekle: her altyazi tek tek
                    // indiriliyor; bu uzun surerse video sonradan geri sariliyordu.
                    if (currentStartPositionMs > 0) seekTo(currentStartPositionMs)
                    publishState(error = null, ended = false, refreshTracks = true)
                    addMissingExternalSubtitles()
                }
                MPVLib.MpvEvent.MPV_EVENT_END_FILE -> {
                    if (released) return
                    val duration = mutableRuntimeState.value.durationMs
                    val position = mutableRuntimeState.value.positionMs
                    val reachedEnd = eofReached || (duration > 0 && duration - position <= 1_500)
                    if (reachedEnd) {
                        publishState(error = null, ended = true)
                    } else {
                        publishState(error = "Playback failed", ended = false)
                    }
                }
                MPVLib.MpvEvent.MPV_EVENT_PLAYBACK_RESTART -> publishState(error = null, ended = false, refreshTracks = true)
            }
        }
    }

    init {
        MPVLib.addObserver(observer)
        scope.launch {
            while (isActive) {
                publishState()
                delay(500)
            }
        }
    }

    override fun createView(context: Context): View {
        view?.destroy()
        copyMpvAssets(appContext)
        return StremioMpvView(
            context = context,
            settings = settings,
            onSurfaceReady = {
                surfaceReady = true
                applyResizeMode()
                loadIfReady()
            },
            onSurfaceDestroyed = {
                surfaceReady = false
            },
        ).also { mpvView ->
            view = mpvView
            mpvView.initialize(
                configDir = appContext.filesDir.absolutePath,
                cacheDir = appContext.cacheDir.absolutePath,
            )
            initialized = true
            applyVolumeBoost()
            pendingSpeed?.let { speed ->
                pendingSpeed = null
                runCatching { MPVLib.setPropertyDouble("speed", speed.toDouble()) }
            }
            applyResizeMode()
            applySubtitleStyle()
            loadIfReady()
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
        fileLoaded = false
        eofReached = false
        synchronized(addedSubtitleIds) { addedSubtitleIds.clear() }
        subtitleGeneration++
        resetTrackCache()
        mutableRuntimeState.value = PlayerRuntimeState(isBuffering = true)
        loadIfReady()
    }

    override fun retry() {
        currentStartPositionMs = mutableRuntimeState.value.positionMs
        fileLoaded = false
        eofReached = false
        synchronized(addedSubtitleIds) { addedSubtitleIds.clear() }
        subtitleGeneration++
        resetTrackCache()
        mutableRuntimeState.value = mutableRuntimeState.value.copy(error = null, ended = false, isBuffering = true)
        loadIfReady(force = true)
    }

    override fun play() {
        if (!initialized) return
        MPVLib.setPropertyBoolean("pause", false)
        publishState()
    }

    override fun pause() {
        if (!initialized) return
        MPVLib.setPropertyBoolean("pause", true)
        publishState()
    }

    override fun seekTo(positionMs: Long) {
        if (!initialized) return
        MPVLib.setPropertyDouble("time-pos", positionMs / 1000.0)
        publishState()
    }

    private var volumeBoost = 1f

    override fun setVolumeBoost(boost: Float) {
        volumeBoost = boost.coerceIn(1f, MAX_VOLUME_BOOST)
        applyVolumeBoost()
    }

    private fun applyVolumeBoost() {
        if (!initialized) return
        runCatching { MPVLib.setPropertyDouble("volume", volumeBoost * 100.0) }
    }

    /** Oynatici hazir olmadan istenen hiz (bolumden bolume tasinan hiz); hazir olunca uygulanir. */
    private var pendingSpeed: Float? = null

    override fun setPlaybackSpeed(speed: Float) {
        if (!initialized) {
            pendingSpeed = speed
            return
        }
        MPVLib.setPropertyDouble("speed", speed.toDouble())
        publishState()
    }

    override fun setResizeMode(mode: PlayerResizeMode) {
        resizeMode = mode
        applyResizeMode()
    }

    override fun selectAudioTrack(id: String) {
        val parsed = MpvTrackId.parse(id) ?: return
        if (parsed.kind != "audio" || !initialized) return
        MPVLib.setPropertyInt("aid", parsed.mpvId)
        publishState(refreshTracks = true)
    }

    override fun selectSubtitleTrack(id: String) {
        val parsed = MpvTrackId.parse(id) ?: return
        if (parsed.kind != "sub" || !initialized) return
        MPVLib.setPropertyInt("sid", parsed.mpvId)
        publishState(refreshTracks = true)
    }

    override fun disableSubtitles() {
        if (!initialized) return
        MPVLib.setPropertyString("sid", "no")
        publishState(refreshTracks = true)
    }

    override fun setSubtitleStyle(style: PlayerSubtitleStyle) {
        currentSubtitleStyle = style
        applySubtitleStyle()
    }

    override fun addExternalSubtitleTracks(tracks: List<ExternalSubtitle>) {
        val unique = (currentSubtitles + tracks)
            .distinctBy { it.id }
        if (unique.size == currentSubtitles.size) return
        currentSubtitles = unique
        tracksDirty = true
        if (fileLoaded) addMissingExternalSubtitles()
    }

    override fun addLocalSubtitle(track: ExternalSubtitle) {
        val localTrack = track.copy(
            lang = track.lang.ifBlank { LanguageCatalog.LOCAL_SUBTITLES_LANGUAGE },
            origin = "LOCAL",
            embedded = false,
            local = true,
        )
        addExternalSubtitleTracks(listOf(localTrack))
    }

    override fun release() {
        released = true
        subtitleGeneration++
        scope.cancel()
        runCatching { MPVLib.removeObserver(observer) }
        view?.destroy()
        view = null
        initialized = false
        mutableRuntimeState.value = PlayerRuntimeState()
    }

    private fun loadIfReady(force: Boolean = false) {
        val uri = currentUri ?: return
        if (!initialized || !surfaceReady) return
        if (!force && fileLoaded) return

        val startSeconds = currentStartPositionMs / 1000.0
        val command = if (startSeconds > 0.0) {
            arrayOf("loadfile", uri.toString(), "replace", "-1", "start=$startSeconds")
        } else {
            arrayOf("loadfile", uri.toString(), "replace")
        }
        MPVLib.command(command)
        MPVLib.setPropertyBoolean("pause", false)
        publishState(error = null, ended = false)
    }

    /**
     * MPV "sub-add" internetteki dosyayi indirene kadar cagrildigi yeri bekletiyor. Eklenti
     * altyazilari (onlarca tane) ana is parcaciginda tek tek indiriliyor, uygulama donup
     * "Stremio isn't responding" hatasi veriyordu. Artik internetteki altyazilar once arka
     * planda indiriliyor, MPV'ye hazir dosya veriliyor. Her dilden en fazla 10 altyazi.
     */
    private fun addMissingExternalSubtitles() {
        if (!initialized) return
        val generation = subtitleGeneration
        val preferred = currentPreferredSubtitleLang
        val perLang = mutableMapOf<String, Int>()
        currentSubtitles.forEach { subtitle ->
            val isLocal = subtitle.local || subtitle.url.startsWith("file:") || subtitle.url.startsWith("/")
            if (!isLocal) {
                val key = subtitle.lang.lowercase()
                val n = (perLang[key] ?: 0) + 1
                perLang[key] = n
                if (n > MAX_REMOTE_SUBTITLES_PER_LANG) return@forEach
            }
            val isNew = synchronized(addedSubtitleIds) { addedSubtitleIds.add(subtitle.id) }
            if (!isNew) return@forEach
            val baseLabel = subtitle.label ?: subtitle.lang
            val label = if (subtitle.source != null) "$baseLabel (${subtitle.source})" else baseLabel
            val select = preferred != null && LanguageCatalog.matches(subtitle.lang, preferred)
            val flag = if (select || subtitle.local) "select" else "auto"
            if (isLocal) {
                MPVLib.command(arrayOf("sub-add", subtitle.url, flag, label, subtitle.lang))
            } else {
                scope.launch(Dispatchers.IO) {
                    val file = downloadSubtitle(subtitle.url) ?: return@launch
                    kotlinx.coroutines.withContext(Dispatchers.Main) {
                        if (initialized && !released && fileLoaded && generation == subtitleGeneration) {
                            runCatching {
                                MPVLib.command(arrayOf("sub-add", file.absolutePath, flag, label, subtitle.lang))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun downloadSubtitle(url: String): java.io.File? = runCatching {
        val dir = java.io.File(appContext.cacheDir, "mpv-subs").apply { mkdirs() }
        val file = java.io.File(dir, "s" + Integer.toHexString(url.hashCode()) + ".srt")
        if (file.length() > 0L) return@runCatching file
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 15_000
            instanceFollowRedirects = true
        }
        try {
            if (connection.responseCode !in 200..299) return@runCatching null
            val tmp = java.io.File(dir, file.name + ".tmp")
            connection.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                return@runCatching null
            }
            file
        } finally {
            connection.disconnect()
        }
    }.getOrNull()

    private fun applyResizeMode() {
        if (!initialized) return
        val properties = MpvResizeMapper.properties(resizeMode)
        MPVLib.setPropertyBoolean("keepaspect", properties.keepAspect)
        MPVLib.setPropertyDouble("panscan", properties.panscan)
    }

    private fun applySubtitleStyle() {
        if (!initialized) return
        val style = currentSubtitleStyle
        MPVLib.setPropertyDouble("sub-scale", style.sizePercent / 100.0)
        MPVLib.setPropertyDouble("sub-pos", 100.0 - ((style.offsetPercent / 100.0) * 30.0))
        MPVLib.setPropertyDouble("sub-delay", style.delayMs / 1000.0)
        runCatching { MPVLib.setPropertyString("sub-color", style.textColor) }
        runCatching { MPVLib.setPropertyString("sub-back-color", style.backgroundColor) }
        runCatching { MPVLib.setPropertyString("sub-border-color", style.outlineColor) }
        runCatching {
            MPVLib.setPropertyString("sub-ass-override", if (style.assStyling) "no" else "force")
        }
    }

    private fun resetTrackCache() {
        tracksDirty = true
        cachedAudioTracks = emptyList()
        cachedSubtitleTracks = emptyList()
        cachedSubtitlesDisabled = true
        cachedWidth = 0
        cachedHeight = 0
        cachedFps = 0f
    }

    private fun publishState(
        error: String? = mutableRuntimeState.value.error,
        ended: Boolean = mutableRuntimeState.value.ended,
        refreshTracks: Boolean = false,
    ) {
        if (!initialized) return

        val durationMs = (runCatching { MPVLib.getPropertyDouble("duration/full") }.getOrNull() ?: 0.0)
            .coerceAtLeast(0.0)
            .times(1000.0)
            .toLong()
        val positionMs = (runCatching { MPVLib.getPropertyDouble("time-pos/full") }.getOrNull() ?: 0.0)
            .coerceAtLeast(0.0)
            .times(1000.0)
            .toLong()
        val paused = runCatching { MPVLib.getPropertyBoolean("pause") }.getOrNull() ?: true
        val buffering = runCatching { MPVLib.getPropertyBoolean("paused-for-cache") }.getOrNull() ?: false
        val speed = (runCatching { MPVLib.getPropertyDouble("speed") }.getOrNull() ?: 1.0).toFloat()

        if (refreshTracks || tracksDirty) {
            tracksDirty = false
            val (audioTracks, parsedSubtitleTracks) = MpvTrackParser.parse(propertyReader)
            val subtitleTracks = parsedSubtitleTracks.map { enrichSubtitleTrack(it) }
            val sid = runCatching { MPVLib.getPropertyString("sid") }.getOrNull()
            cachedAudioTracks = audioTracks
            cachedSubtitleTracks = subtitleTracks
            cachedSubtitlesDisabled = sid == "no" || subtitleTracks.none { it.selected }
        }
        // Goruntu boyutu ilk karelerden sonra belli oluyor; bilinene kadar her seferinde soruluyor.
        if (refreshTracks || cachedWidth <= 0 || cachedHeight <= 0) {
            cachedWidth = runCatching { MPVLib.getPropertyInt("width") }.getOrNull() ?: 0
            cachedHeight = runCatching { MPVLib.getPropertyInt("height") }.getOrNull() ?: 0
            cachedFps = runCatching { MPVLib.getPropertyDouble("container-fps") }.getOrNull()?.toFloat() ?: 0f
        }

        mutableRuntimeState.value = PlayerRuntimeState(
            isPlaying = !paused && !buffering && error == null && !ended,
            isBuffering = buffering || (!fileLoaded && error == null && !ended),
            positionMs = positionMs,
            durationMs = durationMs,
            bufferedPositionMs = durationMs,
            speed = speed,
            audioTracks = cachedAudioTracks,
            subtitleTracks = cachedSubtitleTracks,
            subtitlesDisabled = cachedSubtitlesDisabled,
            error = error,
            ended = ended,
            videoWidth = cachedWidth,
            videoHeight = cachedHeight,
            videoFrameRate = cachedFps,
        )
    }

    private fun enrichSubtitleTrack(track: PlayerTrackOption): PlayerTrackOption {
        if (track.embedded) return track
        val external = currentSubtitles.firstOrNull { subtitle ->
            LanguageCatalog.matches(subtitle.lang, track.language) &&
                (subtitle.label == null || track.label.contains(subtitle.label, ignoreCase = true))
        } ?: currentSubtitles.firstOrNull { subtitle ->
            LanguageCatalog.matches(subtitle.lang, track.language)
        } ?: return track

        return track.copy(
            origin = external.origin,
            url = external.url,
            fallbackUrl = external.fallbackUrl,
            addonSubtitleId = external.addonSubtitleId,
            local = external.local,
            exclusive = external.exclusive,
        )
    }
    private class StremioMpvView(
        context: Context,
        private val settings: com.stremio.core.types.profile.Profile.Settings?,
        private val onSurfaceReady: () -> Unit,
        private val onSurfaceDestroyed: () -> Unit,
    ) : BaseMPVView(context, null) {
        override fun initOptions() {
            setVo("gpu")
            MPVLib.setOptionString("profile", "fast")
            MPVLib.setOptionString("gpu-context", "android")
            MPVLib.setOptionString("opengl-es", "yes")

            val hardwareDecoding = settings?.hardwareDecoding ?: true
            if (hardwareDecoding) {
                MPVLib.setOptionString("hwdec", "mediacodec,mediacodec-copy")
                MPVLib.setOptionString("hwdec-codecs", "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1")
            } else {
                MPVLib.setOptionString("hwdec", "no")
            }

            val audioPassthrough = settings?.audioPassthrough ?: false
            if (audioPassthrough) {
                MPVLib.setOptionString("audio-spdif", "ac3,dts,eac3,truehd,dts-hd")
            } else {
                MPVLib.setOptionString("audio-spdif", "")
            }

            val surroundSound = settings?.surroundSound ?: false
            if (surroundSound) {
                MPVLib.setOptionString("audio-channels", "auto-safe")
            } else {
                MPVLib.setOptionString("audio-channels", "stereo")
            }

            MPVLib.setOptionString("ao", "audiotrack,opensles")
            // Ses yukseltme icin %200'e kadar izin ver (setVolumeBoost).
            MPVLib.setOptionString("volume-max", "200")
            MPVLib.setOptionString("audio-set-media-role", "yes")
            MPVLib.setOptionString("tls-verify", "yes")
            MPVLib.setOptionString("tls-ca-file", "${context.filesDir.absolutePath}/cacert.pem")
            MPVLib.setOptionString("input-default-bindings", "yes")
            MPVLib.setOptionString("demuxer-max-bytes", "${64 * 1024 * 1024}")
            MPVLib.setOptionString("demuxer-max-back-bytes", "${64 * 1024 * 1024}")
        }

        override fun postInitOptions() {
            MPVLib.setOptionString("save-position-on-quit", "no")
        }

        override fun observeProperties() {
            MPVLib.observeProperty("time-pos/full", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("duration/full", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("pause", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("paused-for-cache", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("eof-reached", MPVLib.MpvFormat.MPV_FORMAT_FLAG)
            MPVLib.observeProperty("speed", MPVLib.MpvFormat.MPV_FORMAT_DOUBLE)
            MPVLib.observeProperty("sid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            MPVLib.observeProperty("aid", MPVLib.MpvFormat.MPV_FORMAT_STRING)
            MPVLib.observeProperty("track-list", MPVLib.MpvFormat.MPV_FORMAT_NONE)
        }

        override fun surfaceCreated(holder: SurfaceHolder) {
            super.surfaceCreated(holder)
            onSurfaceReady()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            onSurfaceDestroyed()
            super.surfaceDestroyed(holder)
        }
    }
}

private fun copyMpvAssets(context: Context) {
    val outFile = File(context.filesDir, "cacert.pem")
    val assetManager = context.assets
    assetManager.open("cacert.pem").use { input ->
        if (outFile.exists() && outFile.length() == input.available().toLong()) {
            return
        }
        outFile.outputStream().use { output -> input.copyTo(output) }
    }
}

private const val MAX_REMOTE_SUBTITLES_PER_LANG = 10
