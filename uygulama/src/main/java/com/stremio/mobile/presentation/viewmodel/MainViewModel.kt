package com.stremio.mobile.presentation.viewmodel

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.stremio.core.runtime.RuntimeEvent
import com.stremio.core.runtime.msg.Event
import com.stremio.mobile.core.CoreStream
import com.stremio.mobile.core.StremioCore
import com.stremio.mobile.core.utils.parseStreamDescription
import com.stremio.mobile.data.model.*
import com.stremio.mobile.data.repository.*
import com.stremio.mobile.player.PlaybackState
import com.stremio.mobile.player.ExternalSubtitle
import com.stremio.mobile.player.LanguageCatalog
import com.stremio.mobile.player.PlayerEngine
import com.stremio.mobile.player.PlayerSubtitleStyle
import com.stremio.mobile.player.PlayerTrackOption
import com.stremio.mobile.core.theme.AppFont
import timber.log.Timber
import com.stremio.mobile.presentation.state.*
import com.stremio.mobile.server.StreamingServerController
import com.stremio.mobile.server.StreamingServerState
import com.stremio.mobile.server.formatServerErrorMessage
import com.stremio.mobile.update.ApkInstaller
import com.stremio.mobile.update.UpdateInfo
import com.stremio.mobile.update.UpdateRepository
import com.stremio.mobile.update.UpdateState

import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

class MainViewModel(
    private val authRepository: AuthRepository,
    private val boardRepository: BoardRepository,
    private val catalogRepository: CatalogRepository,
    private val addonRepository: AddonRepository,
    private val playbackRepository: PlaybackRepository,
    private val updateRepository: UpdateRepository,
    private val apkInstaller: ApkInstaller,
    private val serverController: StreamingServerController,
    private val core: StremioCore,
    appContext: Context,
) : ViewModel() {
    private val appContext = appContext.applicationContext
    private val latestIntentUri = MutableStateFlow<String?>(null)
    private val account = MutableStateFlow(authRepository.accountFromCore())
    private var authInFlight = false
    private val selectedSection = MutableStateFlow(MainSection.Home)
    private val searchQuery = MutableStateFlow("")
    private val searchResults = MutableStateFlow(CatalogShelf(title = "Search", isLoading = false))
    private val searchShelves = MutableStateFlow<List<CatalogShelf>>(emptyList())
    private val isSearchOpen = MutableStateFlow(false)
    private val library = MutableStateFlow(CatalogShelf(title = "Library", isLoading = false))
    private val addons = MutableStateFlow(AddonsUiState())
    private val selectedAddonDetails = MutableStateFlow<AddonDetailsUiState?>(null)
    private val nextVideo = MutableStateFlow<com.stremio.core.types.resource.Video?>(null)
    private val showNextVideoPopup = MutableStateFlow(false)
    private val showNoSeedsBanner = MutableStateFlow(false)
    private val noSeedsReason = MutableStateFlow<String?>(null)
    /** Uyari kapatildiysa ayni kaynakta tekrar gosterilmez (kaynak anahtari). */
    private var noSeedsDismissedKey: String? = null
    /** Video ilerliyor mu: son konum ve en son ilerledigi an. */
    @Volatile private var lastTickPositionMs = -1L
    @Volatile private var lastPositionAdvanceAtMs = 0L
    @Volatile private var playerPaused = false
    private val selectedDetails = MutableStateFlow<MetaDetails?>(null)
    /** Detay / kisi sayfasi icin ek bilgiler (oyuncu fotograflari, puanlar, filmografi). */
    private val enrichment = EnrichmentRepository(appContext.applicationContext)
    private val selectedPerson = MutableStateFlow<PersonUiState?>(null)
    val selectedPersonState: StateFlow<PersonUiState?> = selectedPerson
    /** Kitaplik "Izlenenler": tur ("movie" / "series") -> bitmis yapimlar. */
    private val watchedLibrary = MutableStateFlow<Map<String, List<CatalogItem>>>(emptyMap())
    val watchedLibraryState: StateFlow<Map<String, List<CatalogItem>>> = watchedLibrary
    private val isWatchedLibraryLoading = MutableStateFlow(false)
    /** "Izlediklerinin kadrosu": en cok gecen oyuncu / yonetmenler ve kac yapimda gectikleri. */
    private val frequentPeople = MutableStateFlow<List<Pair<Person, Int>>>(emptyList())
    val frequentPeopleState: StateFlow<List<Pair<Person, Int>>> = frequentPeople
    private var enrichJob: Job? = null
    private var enrichingId: String? = null
    private var personJob: Job? = null
    private var watchedLibraryJob: Job? = null
    /** Izlenenler son yuklendigi an; izlendi bilgisi degismediyse 60 sn icinde tekrar yukleme. */
    @Volatile private var watchedLibraryLoadedAt = 0L
    @Volatile private var watchedLibraryDirty = true
    /** Izlenenler yuklenirken kullanici kitaplik filtresi secerse, sonda bu geri yuklenir. */
    @Volatile private var userLibraryRequestDuringWatched: com.stremio.core.models.LibraryWithFilters.LibraryRequest? = null
    /** Izlenenler yuklenirken core kitaplik alani gecici olarak baska secimde; ekrana yansitma. */
    @Volatile private var suppressLibraryUpdates = false
    private val continueWatching = MutableStateFlow(CatalogShelf(title = "Continue Watching"))
    private val boardShelves = MutableStateFlow<List<CatalogShelf>>(emptyList())
    private val requestedRequests = mutableSetOf<String>()

    @Volatile
    private var cachedBoard: com.stremio.core.models.CatalogsWithExtra? = null

    private val discoverCatalogRequest = MutableStateFlow<com.stremio.core.types.addon.ResourceRequest?>(null)
    private val discoverCatalogTitle = MutableStateFlow<String?>(null)
    private val discoverCatalog = MutableStateFlow(CatalogShelf(title = "Discover", isLoading = false))
    private val discoverCatalogWithFilters = MutableStateFlow<com.stremio.core.models.CatalogWithFilters?>(null)
    private val libraryWithFilters = MutableStateFlow<com.stremio.core.models.LibraryWithFilters?>(null)
    private val isDiscoverSeeAll = MutableStateFlow(false)
    /** Detaydaki ture dokununca: kesfet ilgili turun katalogu gelince o ture gecsin (tur, tur adi). */
    @Volatile private var pendingDiscoverGenre: Pair<String, String>? = null
    private val _installedAddonUrls = MutableStateFlow<Set<String>>(emptySet())
    /** Kurulu eklentilerin transport adresleri (Onerilen eklentiler "Kurulu" isareti icin). */
    val installedAddonUrls: StateFlow<Set<String>> = _installedAddonUrls
    private val profileSettings = MutableStateFlow<com.stremio.core.types.profile.Profile.Settings?>(null)
    private val serverSettings = MutableStateFlow<com.stremio.core.models.StreamingServer.Settings?>(null)
    private val isAutoStartOnBoot = MutableStateFlow(authRepository.isAutoStartOnBoot())
    private val isServerInForeground = MutableStateFlow(authRepository.isServerInForeground())
    private val isMobileDataWarning = MutableStateFlow(authRepository.isMobileDataWarning())
    private val isKeepScreenOn = MutableStateFlow(authRepository.isKeepScreenOn())
    private val isAnalyticsEnabled = MutableStateFlow(authRepository.isAnalyticsEnabled())
    private val showAnalyticsDisclosure = MutableStateFlow(false)
    private val _updateState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val updateState: StateFlow<UpdateState> = _updateState
    private val isAutoUpdateEnabled = MutableStateFlow(authRepository.isAutoUpdateEnabled())
    private val isTraktAuthenticated = MutableStateFlow(false)
    private val isSeedingEnabled = MutableStateFlow(true)
    private val minSeedsThreshold = MutableStateFlow(authRepository.getMinSeedsThreshold())
    private val minDownloadSpeedBps = MutableStateFlow(authRepository.getMinDownloadSpeedBps())
    private val preferredQuality = MutableStateFlow(authRepository.getPreferredQuality())
    private val globalUiStyle = MutableStateFlow(authRepository.getGlobalUiStyle())
    private val playerUiStyle = MutableStateFlow(authRepository.getPlayerUiStyle())
    private val glassEffectsMode = MutableStateFlow(authRepository.getGlassEffectsMode())
    private val isAutoSwitchOnDeadStream = MutableStateFlow(authRepository.isAutoSwitchOnDeadStream())
    private val globalGlassAlpha = MutableStateFlow(authRepository.getGlobalGlassAlpha())
    private val adaptiveGlassContrast = MutableStateFlow(authRepository.isAdaptiveGlassContrastEnabled())
    private val glassHapticsEnabled = MutableStateFlow(authRepository.getGlassHapticsEnabled())
    private val hapticsIntensity = MutableStateFlow(authRepository.getHapticsIntensity())
    private val liquidGlassTuning = MutableStateFlow(authRepository.getLiquidGlassTuning())
    private val selectedFont = MutableStateFlow(authRepository.getSelectedFont())
    private val pendingMobileDataStream = MutableStateFlow<StreamOption?>(null)

    private var lastServerActivityMs: Long = System.currentTimeMillis()
    private val IDLE_TIMEOUT_MS = 5 * 60 * 1000L // 5 minutes
    private val UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L

    private val serverPingStatus = MutableStateFlow("Not checked")
    private val isPingLoading = MutableStateFlow(false)

    private val configPath = File(this.appContext.filesDir, "stream-server").absolutePath
    private val cachePath = File(this.appContext.cacheDir, "stream-server").absolutePath

    private val streams = MutableStateFlow(StreamsUiState())
    val streamsState: StateFlow<StreamsUiState> = streams

    private val isRestoringSession = MutableStateFlow(
        run {
            val authKey = authRepository.getSavedAuthKey()
            !authKey.isNullOrBlank() && authKey != "mock_auth_key" && !authRepository.isAuthenticated()
        }
    )
    val sessionRestoring: StateFlow<Boolean> = isRestoringSession

    val playbackState: StateFlow<PlaybackState> = playbackRepository.state

    private val playerOpen = MutableStateFlow(false)
    val isPlayerOpen: StateFlow<Boolean> = playerOpen

    private var streamsJob: Job? = null
    private var playJob: Job? = null
    private var searchJob: Job? = null
    private var detailsJob: Job? = null
    private var addonDetailsJob: Job? = null
    private var nextVideoJob: Job? = null
    private var subtitleObserverJob: Job? = null
    private var lastPlayedOption: StreamOption? = null
    private var dismissedNextVideoId: String? = null
    private var lastTimeReportMs = 0L
    private var noSeedsPollJob: Job? = null
    private var unhealthySinceMs: Long? = null

    @Suppress("UNCHECKED_CAST")
    val uiState: StateFlow<MainUiState> = combine(
        listOf(
            serverController.state,
            serverPingStatus,
            isPingLoading,
            latestIntentUri,
            account,
            selectedSection,
            searchQuery,
            searchResults,
            library,
            addons,
            selectedDetails,
            continueWatching,
            boardShelves,
            discoverCatalogRequest,
            discoverCatalogTitle,
            discoverCatalog,
            discoverCatalogWithFilters,
            libraryWithFilters,
            isDiscoverSeeAll,
            searchShelves,
            profileSettings,
            serverSettings,
            isAutoStartOnBoot,
            isServerInForeground,
            isMobileDataWarning,
            isKeepScreenOn,
            isTraktAuthenticated,
            isSeedingEnabled,
            isSearchOpen,
            selectedAddonDetails,
            nextVideo,
            showNextVideoPopup,
            minSeedsThreshold,
            minDownloadSpeedBps,
            preferredQuality,
            globalUiStyle,
            glassEffectsMode,
            isAutoSwitchOnDeadStream,
            showNoSeedsBanner,
            noSeedsReason,
            globalGlassAlpha,
            adaptiveGlassContrast,
            glassHapticsEnabled,
            hapticsIntensity,
            liquidGlassTuning,
            selectedFont,
            pendingMobileDataStream,
            isAnalyticsEnabled,
            showAnalyticsDisclosure,
            _updateState,
            isAutoUpdateEnabled,
            playerUiStyle,
            selectedPerson,
            watchedLibrary,
            isWatchedLibraryLoading,
            frequentPeople,
        )
    ) { values ->
        MainUiState(
            server = values[0] as StreamingServerState,
            selectedFont = values[45] as AppFont,
            showMobileDataWarning = values[46] != null,
            isAnalyticsEnabled = values[47] as Boolean,
            showAnalyticsDisclosure = values[48] as Boolean,
            updateState = values[49] as UpdateState,
            isAutoUpdateEnabled = values[50] as Boolean,
            serverPingStatus = values[1] as String,
            isPingLoading = values[2] as Boolean,
            serverVersion = "0.1.8",
            serverConfigPath = configPath,
            serverCachePath = cachePath,
            latestIntentUri = values[3] as String?,
            account = values[4] as AccountUiState,
            selectedSection = values[5] as MainSection,
            searchQuery = values[6] as String,
            searchResults = values[7] as CatalogShelf,
            searchShelves = values[19] as List<CatalogShelf>,
            library = values[8] as CatalogShelf,
            addons = values[9] as AddonsUiState,
            selectedDetails = values[10] as MetaDetails?,
            continueWatching = values[11] as CatalogShelf,
            boardShelves = values[12] as List<CatalogShelf>,
            discoverCatalogRequest = values[13] as com.stremio.core.types.addon.ResourceRequest?,
            discoverCatalogTitle = values[14] as String?,
            discoverCatalog = values[15] as CatalogShelf,
            discoverCatalogWithFilters = values[16] as com.stremio.core.models.CatalogWithFilters?,
            libraryWithFilters = values[17] as com.stremio.core.models.LibraryWithFilters?,
            isDiscoverSeeAll = values[18] as Boolean,
            profileSettings = values[20] as com.stremio.core.types.profile.Profile.Settings?,
            serverSettings = values[21] as com.stremio.core.models.StreamingServer.Settings?,
            isAutoStartOnBoot = values[22] as Boolean,
            isServerInForeground = values[23] as Boolean,
            isMobileDataWarning = values[24] as Boolean,
            isKeepScreenOn = values[25] as Boolean,
            isTraktAuthenticated = values[26] as Boolean,
            isSeedingEnabled = values[27] as Boolean,
            isSearchOpen = values[28] as Boolean,
            selectedAddonDetails = values[29] as AddonDetailsUiState?,
            nextVideo = values[30] as com.stremio.core.types.resource.Video?,
            showNextVideoPopup = values[31] as Boolean,
            minSeedsThreshold = values[32] as Int,
            minDownloadSpeedBps = values[33] as Long,
            preferredQuality = values[34] as String,
            globalUiStyle = values[35] as String,
            playerUiStyle = values[51] as String,
            glassEffectsMode = values[36] as String,
            isAutoSwitchOnDeadStream = values[37] as Boolean,
            showNoSeedsBanner = values[38] as Boolean,
            noSeedsReason = values[39] as String?,
            globalGlassAlpha = values[40] as Float,
            adaptiveGlassContrast = values[41] as Boolean,
            glassHapticsEnabled = values[42] as Boolean,
            hapticsIntensity = values[43] as String,
            liquidGlassTuning = values[44] as LiquidGlassTuning,
            selectedPerson = values[52] as PersonUiState?,
            watchedLibrary = values[53] as Map<String, List<CatalogItem>>,
            isWatchedLibraryLoading = values[54] as Boolean,
            frequentPeople = values[55] as List<Pair<Person, Int>>,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MainUiState(),
    )

    init {
        observeBoard()
        observeContinueWatching()
        observeDiscover()
        observeLibrary()
        observeAddons()
        refreshLibrary()
        observeCoreAuth()
        observeStreamingServer()
        restoreCoreSession()
        // Acilista guncelleme kontrolu kapali (kendi derlemimiz). Elle kontrol Settings'te.

        startServer() // Always start the streaming server on app startup

        viewModelScope.launch {
            while (true) {
                delay(60_000L)
                stopServerIfIdle()
            }
        }
    }

    private fun observeCoreAuth() {
        viewModelScope.launch {
            authRepository.getAccountStateFlow().collect { accountState ->
                account.value = accountState
                isRestoringSession.value = false
                if (accountState.isAuthenticated && accountState.authKey != null) {
                    authInFlight = false
                    authRepository.saveAuthKeyAndEmail(accountState.authKey, accountState.email ?: "")
                    refreshLibrary()
                    val email = accountState.email
                    if (!email.isNullOrBlank()) {
                        val hashedEmail = sha256(email)
                        com.posthog.PostHog.identify(hashedEmail)
                        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setUserId(hashedEmail)
                    }
                }
            }
        }
        viewModelScope.launch {
            authRepository.getProfileSettingsFlow().collect { settings ->
                profileSettings.value = settings
            }
        }
        viewModelScope.launch {
            authRepository.getTraktAuthFlow().collect { traktAuth ->
                if (traktAuth && !isTraktAuthenticated.value) {
                    com.posthog.PostHog.capture(event = "Trakt Authenticated")
                }
                isTraktAuthenticated.value = traktAuth
            }
        }
        viewModelScope.launch {
            core.events.collect { runtimeEvent ->
                val inner = runtimeEvent.event
                if (inner is RuntimeEvent.Event.CoreEvent && inner.value.type is Event.Type.Error && authInFlight) {
                    authInFlight = false
                    val message = (inner.value.type as Event.Type.Error).value.error
                    account.value = account.value.copy(isLoading = false, error = message)
                }
            }
        }
    }

    private fun observeStreamingServer() {
        viewModelScope.launch {
            core.streamingServerFlow().collect { server ->
                val content = server.settings.content
                if (content is com.stremio.core.models.LoadableSettings.Content.Ready) {
                    serverSettings.value = content.value
                }
            }
        }
        viewModelScope.launch {
            serverController.state.collect { state ->
                val stateName = when (state) {
                    is StreamingServerState.Ready -> "Ready"
                    is StreamingServerState.Failed -> "Failed"
                    StreamingServerState.Starting -> "Starting"
                    StreamingServerState.Stopped -> "Stopped"
                }
                com.posthog.PostHog.capture(
                    event = "Streaming Server State Changed",
                    properties = mapOf("new_state" to stateName)
                )
                com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setCustomKey("server_state", stateName)
                if (state is StreamingServerState.Failed) {
                    com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setCustomKey("server_error", formatServerErrorMessage(state.message))
                }

                if (state is StreamingServerState.Ready) {
                    fetchStreamingServerSettingsDirectly()
                }
            }
        }
    }

    private suspend fun startServerInternal() {
        lastServerActivityMs = System.currentTimeMillis()
        serverController.start()
        when (val state = serverController.state.value) {
            is StreamingServerState.Ready -> Unit
            is StreamingServerState.Failed -> error(state.message)
            StreamingServerState.Starting -> error("Streaming server is still starting")
            StreamingServerState.Stopped -> error("Streaming server did not start")
        }
    }

    private suspend fun stopServerIfIdle() {
        // No-op: Server should run continuously as long as the app is running
    }

    fun fetchStreamingServerSettingsDirectly() {
        viewModelScope.launch {
            val currentState = serverController.state.value
            if (currentState is StreamingServerState.Ready) {
                val url = "${currentState.baseUrl}/settings"
                val settingsObj = withContext(Dispatchers.IO) {
                    try {
                        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 3000
                        connection.readTimeout = 3000
                        connection.setRequestProperty("Accept", "application/json")
                        if (connection.responseCode == 200) {
                            val body = connection.inputStream.bufferedReader().use { it.readText() }
                            JSONObject(body).optJSONObject("values")
                        } else {
                            null
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "Failed to fetch settings directly from server")
                        null
                    }
                }
                if (settingsObj != null) {
                    val current = serverSettings.value
                    val newSettings = com.stremio.core.models.StreamingServer.Settings(
                        appPath = settingsObj.optString("appPath", current?.appPath ?: ""),
                        cacheRoot = settingsObj.optString("cacheRoot", current?.cacheRoot ?: ""),
                        serverVersion = settingsObj.optString("serverVersion", current?.serverVersion ?: ""),
                        remoteHttps = if (settingsObj.has("remoteHttps") && !settingsObj.isNull("remoteHttps")) settingsObj.optString("remoteHttps") else null,
                        transcodeProfile = if (settingsObj.has("transcodeProfile") && !settingsObj.isNull("transcodeProfile")) settingsObj.optString("transcodeProfile") else null,
                        cacheSize = if (settingsObj.has("cacheSize") && !settingsObj.isNull("cacheSize")) settingsObj.optDouble("cacheSize") else null,
                        proxyStreamsEnabled = settingsObj.optBoolean("proxyStreamsEnabled", current?.proxyStreamsEnabled ?: true),
                        btMaxConnections = settingsObj.optLong("btMaxConnections", current?.btMaxConnections ?: 200L),
                        btHandshakeTimeout = settingsObj.optLong("btHandshakeTimeout", current?.btHandshakeTimeout ?: 200L),
                        btRequestTimeout = settingsObj.optLong("btRequestTimeout", current?.btRequestTimeout ?: 10L),
                        btDownloadSpeedSoftLimit = settingsObj.optDouble("btDownloadSpeedSoftLimit", current?.btDownloadSpeedSoftLimit ?: 1.0),
                        btDownloadSpeedHardLimit = settingsObj.optDouble("btDownloadSpeedHardLimit", current?.btDownloadSpeedHardLimit ?: 2.0),
                        btMinPeersForStable = settingsObj.optLong("btMinPeersForStable", current?.btMinPeersForStable ?: 10L)
                    )
                    serverSettings.value = newSettings
                    isSeedingEnabled.value = settingsObj.optBoolean("seedingEnabled", true)
                    core.updateStreamingServerSettings(newSettings)
                }
            }
        }
    }

    fun updateProfileSettings(newSettings: com.stremio.core.types.profile.Profile.Settings) {
        val oldSettings = profileSettings.value
        if (oldSettings != null) {
            val changes = mutableMapOf<String, Any>()
            if (oldSettings.playerType != newSettings.playerType) {
                changes["playerType"] = newSettings.playerType ?: ""
            }
            if (oldSettings.subtitlesAutoSelect != newSettings.subtitlesAutoSelect) {
                changes["subtitlesAutoSelect"] = newSettings.subtitlesAutoSelect
            }
            if (oldSettings.subtitlesLanguage != newSettings.subtitlesLanguage) {
                changes["subtitlesLanguage"] = newSettings.subtitlesLanguage ?: ""
            }
            if (oldSettings.subtitlesSize != newSettings.subtitlesSize) {
                changes["subtitlesSize"] = newSettings.subtitlesSize
            }
            if (oldSettings.subtitlesTextColor != newSettings.subtitlesTextColor) {
                changes["subtitlesTextColor"] = newSettings.subtitlesTextColor
            }
            if (oldSettings.subtitlesBackgroundColor != newSettings.subtitlesBackgroundColor) {
                changes["subtitlesBackgroundColor"] = newSettings.subtitlesBackgroundColor
            }
            if (oldSettings.subtitlesOutlineColor != newSettings.subtitlesOutlineColor) {
                changes["subtitlesOutlineColor"] = newSettings.subtitlesOutlineColor
            }
            if (oldSettings.assSubtitlesStyling != newSettings.assSubtitlesStyling) {
                changes["assSubtitlesStyling"] = newSettings.assSubtitlesStyling
            }
            if (oldSettings.audioLanguage != newSettings.audioLanguage) {
                changes["audioLanguage"] = newSettings.audioLanguage ?: ""
            }
            if (oldSettings.audioPassthrough != newSettings.audioPassthrough) {
                changes["audioPassthrough"] = newSettings.audioPassthrough
            }
            if (oldSettings.surroundSound != newSettings.surroundSound) {
                changes["surroundSound"] = newSettings.surroundSound
            }
            if (oldSettings.playInBackground != newSettings.playInBackground) {
                changes["playInBackground"] = newSettings.playInBackground
            }
            if (oldSettings.hardwareDecoding != newSettings.hardwareDecoding) {
                changes["hardwareDecoding"] = newSettings.hardwareDecoding
            }
            if (oldSettings.frameRateMatchingStrategy != newSettings.frameRateMatchingStrategy) {
                changes["frameRateMatchingStrategy"] = newSettings.frameRateMatchingStrategy.name ?: ""
            }
            if (oldSettings.seekTimeDuration != newSettings.seekTimeDuration) {
                changes["seekTimeDuration"] = newSettings.seekTimeDuration
            }
            if (oldSettings.bingeWatching != newSettings.bingeWatching) {
                changes["bingeWatching"] = newSettings.bingeWatching
            }
            if (oldSettings.nextVideoNotificationDuration != newSettings.nextVideoNotificationDuration) {
                changes["nextVideoNotificationDuration"] = newSettings.nextVideoNotificationDuration
            }

            for ((key, value) in changes) {
                com.posthog.PostHog.capture(
                    event = "Setting Changed",
                    properties = mapOf(
                        "setting_name" to key,
                        "new_value" to value
                    )
                )
            }
        }
        viewModelScope.launch {
            authRepository.updateSettings(newSettings)
        }
    }

    fun updateStreamingServerSettings(newSettings: com.stremio.core.models.StreamingServer.Settings) {
        viewModelScope.launch {
            serverSettings.value = newSettings
            core.updateStreamingServerSettings(newSettings)

            val currentState = serverController.state.value
            if (currentState is StreamingServerState.Ready) {
                val url = "${currentState.baseUrl}/settings"
                withContext(Dispatchers.IO) {
                    try {
                        val payloadObj = JSONObject().apply {
                            put("appPath", newSettings.appPath)
                            put("cacheRoot", newSettings.cacheRoot)
                            put("serverVersion", newSettings.serverVersion)
                            put("remoteHttps", newSettings.remoteHttps ?: JSONObject.NULL)
                            put("transcodeProfile", newSettings.transcodeProfile ?: JSONObject.NULL)
                            put("cacheSize", newSettings.cacheSize ?: JSONObject.NULL)
                            put("proxyStreamsEnabled", newSettings.proxyStreamsEnabled)
                            put("btMaxConnections", newSettings.btMaxConnections)
                            put("btHandshakeTimeout", newSettings.btHandshakeTimeout)
                            put("btRequestTimeout", newSettings.btRequestTimeout)
                            put("btDownloadSpeedSoftLimit", newSettings.btDownloadSpeedSoftLimit)
                            put("btDownloadSpeedHardLimit", newSettings.btDownloadSpeedHardLimit)
                            put("btMinPeersForStable", newSettings.btMinPeersForStable)
                            put("seedingEnabled", isSeedingEnabled.value)
                        }

                        val connection = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        connection.requestMethod = "POST"
                        connection.connectTimeout = 3000
                        connection.readTimeout = 3000
                        connection.doOutput = true
                        connection.setRequestProperty("Content-Type", "application/json")
                        connection.setRequestProperty("Accept", "application/json")

                        connection.outputStream.use { os ->
                            os.write(payloadObj.toString().toByteArray(Charsets.UTF_8))
                        }

                        val responseCode = connection.responseCode
                        if (responseCode == 200) {
                            Timber.d("Successfully updated settings directly on server")
                        } else {
                            Timber.e("Failed to update settings directly on server: response code %d", responseCode)
                        }
                    } catch (e: Exception) {
                        Timber.e(e, "Error posting settings to server")
                    }
                }
            }
        }
    }

    fun setSeedingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            isSeedingEnabled.value = enabled
            val currentSettings = serverSettings.value
            if (currentSettings != null) {
                updateStreamingServerSettings(currentSettings)
            }
        }
    }

    fun isAutoStartOnBoot(): Boolean = authRepository.isAutoStartOnBoot()
    fun setAutoStartOnBoot(enabled: Boolean) {
        authRepository.setAutoStartOnBoot(enabled)
        isAutoStartOnBoot.value = enabled
    }

    fun isServerInForeground(): Boolean = authRepository.isServerInForeground()
    fun setServerInForeground(enabled: Boolean) {
        val current = authRepository.isServerInForeground()
        if (current != enabled) {
            authRepository.setServerInForeground(enabled)
            isServerInForeground.value = enabled
            
            val packageManager = appContext.packageManager
            val intent = packageManager.getLaunchIntentForPackage(appContext.packageName)
            if (intent != null) {
                val componentName = intent.component
                val mainIntent = Intent.makeRestartActivityTask(componentName)
                appContext.startActivity(mainIntent)
                Runtime.getRuntime().exit(0)
            }
        }
    }

    fun isMobileDataWarning(): Boolean = authRepository.isMobileDataWarning()
    fun setMobileDataWarning(enabled: Boolean) {
        authRepository.setMobileDataWarning(enabled)
        isMobileDataWarning.value = enabled
    }

    fun getSelectedFont(): AppFont = authRepository.getSelectedFont()
    fun setSelectedFont(font: AppFont) {
        authRepository.setSelectedFont(font)
        selectedFont.value = font
    }

    fun isKeepScreenOn(): Boolean = authRepository.isKeepScreenOn()
    fun setKeepScreenOn(enabled: Boolean) {
        authRepository.setKeepScreenOn(enabled)
        isKeepScreenOn.value = enabled
    }

    fun isAnalyticsEnabled(): Boolean = authRepository.isAnalyticsEnabled()
    fun setAnalyticsEnabled(enabled: Boolean) {
        authRepository.setAnalyticsEnabled(enabled)
        isAnalyticsEnabled.value = enabled
        
        if (enabled) {
            com.posthog.PostHog.optIn()
        } else {
            com.posthog.PostHog.optOut()
        }
        
        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
            .setCrashlyticsCollectionEnabled(enabled)
    }

    fun setAutoUpdateEnabled(enabled: Boolean) {
        authRepository.setAutoUpdateEnabled(enabled)
        isAutoUpdateEnabled.value = enabled
        if (enabled) {
            maybeAutoCheckForUpdates()
        }
    }

    private fun maybeAutoCheckForUpdates() {
        if (!isAutoUpdateEnabled.value) return
        val lastCheckMs = authRepository.getLastUpdateCheckMs()
        if (System.currentTimeMillis() - lastCheckMs < UPDATE_CHECK_INTERVAL_MS) return
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        viewModelScope.launch {
            if (!manual) {
                if (!isAutoUpdateEnabled.value) return@launch
                val lastCheckMs = authRepository.getLastUpdateCheckMs()
                if (System.currentTimeMillis() - lastCheckMs < UPDATE_CHECK_INTERVAL_MS) return@launch
            }

            com.posthog.PostHog.capture(
                event = "Update Check Started",
                properties = mapOf("manual" to manual)
            )

            _updateState.value = UpdateState.Checking
            when (val result = runCatching { updateRepository.check() }.getOrElse { error ->
                UpdateState.Error(error.message ?: "Update check failed.")
            }) {
                is UpdateState.Available -> {
                    authRepository.setLastUpdateCheckMs(System.currentTimeMillis())
                    com.posthog.PostHog.capture(
                        event = "Update Check Finished",
                        properties = mapOf(
                            "status" to "Available",
                            "version" to result.info.tagName,
                            "manual" to manual
                        )
                    )
                    if (!manual && authRepository.getIgnoredUpdateVersion() == result.info.tagName) {
                        _updateState.value = UpdateState.Idle
                    } else {
                        _updateState.value = result
                    }
                }
                is UpdateState.UpToDate -> {
                    authRepository.setLastUpdateCheckMs(System.currentTimeMillis())
                    com.posthog.PostHog.capture(
                        event = "Update Check Finished",
                        properties = mapOf(
                            "status" to "UpToDate",
                            "manual" to manual
                        )
                    )
                    _updateState.value = result
                }
                is UpdateState.Error -> {
                    com.posthog.PostHog.capture(
                        event = "Update Check Finished",
                        properties = mapOf(
                            "status" to "Error",
                            "error_message" to result.message,
                            "manual" to manual
                        )
                    )
                    if (manual) {
                        _updateState.value = result
                    } else {
                        Timber.e("Auto update check failed: ${result.message}")
                        _updateState.value = UpdateState.Idle
                    }
                }
                else -> {
                    _updateState.value = result
                }
            }
        }
    }

    fun downloadAndInstallUpdate(info: UpdateInfo) {
        viewModelScope.launch {
            runCatching {
                val file = updateRepository.download(info) { bytesRead, totalBytes ->
                    _updateState.value = UpdateState.Downloading(
                        bytesRead = bytesRead,
                        totalBytes = totalBytes,
                        progress = totalBytes?.takeIf { it > 0L }?.let { bytesRead.toFloat() / it.toFloat() },
                    )
                }
                installDownloadedUpdate(file)
            }.onFailure { error ->
                Timber.e(error, "Failed to download update")
                _updateState.value = UpdateState.Error(error.message ?: "Update download failed.")
            }
        }
    }

    fun installDownloadedUpdate(file: File) {
        runCatching {
            val needsPermission = apkInstaller.install(file)
            _updateState.value = UpdateState.ReadyToInstall(
                file = file,
                needsUnknownSourcesPermission = needsPermission,
            )
        }.onFailure { error ->
            Timber.e(error, "Failed to launch APK installer")
            _updateState.value = UpdateState.Error(error.message ?: "Could not open the system installer.")
        }
    }

    fun ignoreUpdate(tagName: String) {
        authRepository.setIgnoredUpdateVersion(tagName)
        _updateState.value = UpdateState.Idle
    }

    fun dismissUpdateDialog() {
        _updateState.value = UpdateState.Idle
    }

    fun acknowledgeAnalyticsDisclosure(enableAnalytics: Boolean) {
        authRepository.setAnalyticsDisclosureAcknowledged(true)
        showAnalyticsDisclosure.value = false
        setAnalyticsEnabled(enableAnalytics)
    }

    fun showAnalyticsDisclosure() {
        showAnalyticsDisclosure.value = true
    }

    fun setMinSeedsThreshold(value: Int) {
        authRepository.setMinSeedsThreshold(value)
        minSeedsThreshold.value = value
    }

    fun setMinDownloadSpeedBps(value: Long) {
        authRepository.setMinDownloadSpeedBps(value)
        minDownloadSpeedBps.value = value
    }

    fun setPreferredQuality(value: String) {
        authRepository.setPreferredQuality(value)
        preferredQuality.value = value
    }

    fun setGlobalUiStyle(value: String) {
        authRepository.setGlobalUiStyle(value)
        globalUiStyle.value = if (value == "modern") "modern" else "classic"
    }

    fun setPlayerUiStyle(value: String) {
        authRepository.setPlayerUiStyle(value)
        playerUiStyle.value = when (value) {
            "classic" -> "classic"
            "modern" -> "modern"
            else -> "global"
        }
    }

    fun setGlassEffectsMode(value: String) {
        val resolved = when (value) {
            "full" -> "full"
            "static" -> "static"
            else -> "balanced"
        }
        authRepository.setGlassEffectsMode(resolved)
        glassEffectsMode.value = resolved
    }

    fun setGlobalGlassAlpha(value: Float) {
        authRepository.setGlobalGlassAlpha(value)
        globalGlassAlpha.value = value
    }

    fun setAdaptiveGlassContrastEnabled(enabled: Boolean) {
        authRepository.setAdaptiveGlassContrastEnabled(enabled)
        adaptiveGlassContrast.value = enabled
    }

    fun setGlassHapticsEnabled(enabled: Boolean) {
        authRepository.setGlassHapticsEnabled(enabled)
        glassHapticsEnabled.value = enabled
    }

    fun setHapticsIntensity(value: String) {
        authRepository.setHapticsIntensity(value)
        hapticsIntensity.value = value
    }

    fun setLiquidGlassTuning(value: LiquidGlassTuning) {
        val tuning = value.clamped()
        authRepository.setLiquidGlassTuning(tuning)
        liquidGlassTuning.value = tuning
    }

    fun resetLiquidGlassTuning() {
        setLiquidGlassTuning(LiquidGlassTuning())
    }

    fun setAutoSwitchOnDeadStream(enabled: Boolean) {
        authRepository.setAutoSwitchOnDeadStream(enabled)
        isAutoSwitchOnDeadStream.value = enabled
    }

    fun isTraktAuthenticated(): Boolean = authRepository.isTraktAuthenticated()

    fun authenticateTrakt(context: Context) {
        authRepository.authenticateTrakt(context)
    }

    fun logoutTrakt() {
        viewModelScope.launch {
            authRepository.logoutTrakt()
        }
        com.posthog.PostHog.capture(event = "Trakt Logged Out")
    }

    fun installTraktAddon() {
        viewModelScope.launch {
            authRepository.installTraktAddon()
        }
        com.posthog.PostHog.capture(event = "Trakt Addon Installed")
    }

    private fun restoreCoreSession() {
        if (authRepository.isAuthenticated()) {
            isRestoringSession.value = false
            return
        }
        val authKey = authRepository.getSavedAuthKey()
        if (!authKey.isNullOrBlank() && authKey != "mock_auth_key") {
            isRestoringSession.value = true
            viewModelScope.launch {
                val result = withTimeoutOrNull(5000) {
                    runCatching { authRepository.loginWithToken(authKey) }
                }
                if (result == null || result.isFailure) {
                    isRestoringSession.value = false
                }
            }
        } else {
            isRestoringSession.value = false
        }
    }

    private fun observeBoard() {
        viewModelScope.launch {
            boardRepository.getBoardFlow()
                .map { board -> board to boardRepository.extractBoardShelves(board) }
                .flowOn(Dispatchers.Default)
                .collect { (board, shelves) ->
                    cachedBoard = board
                    boardShelves.value = shelves
                    if (board.catalogs.isNotEmpty()) {
                        val toPreload = board.catalogs.take(5)
                            .flatMap { catalog -> catalog.pages.filter { it.content == null } }
                            .map { it.request.toString() }
                            .filter { it !in requestedRequests }
                        if (toPreload.isNotEmpty()) {
                            requestedRequests.addAll(toPreload)
                            boardRepository.loadBoardRange(0, minOf(board.catalogs.size - 1, 4))
                        }
                    }
                }
        }
    }

    fun onShelfVisible(shelfIndex: Int) {
        val board = cachedBoard ?: return
        var currentShelfIdx = 0
        var foundCatalogIdx = -1
        for (cIdx in board.catalogs.indices) {
            val catalog = board.catalogs[cIdx]
            val pageCount = catalog.pages.size
            if (shelfIndex >= currentShelfIdx && shelfIndex < currentShelfIdx + pageCount) {
                foundCatalogIdx = cIdx
                break
            }
            currentShelfIdx += pageCount
        }
        if (foundCatalogIdx != -1) {
            val start = foundCatalogIdx
            val end = minOf(foundCatalogIdx + 2, board.catalogs.size - 1)
            var needLoad = false
            for (i in start..end) {
                if (i in board.catalogs.indices) {
                    val catalog = board.catalogs[i]
                    for (page in catalog.pages) {
                        if (page.content == null) {
                            val reqStr = page.request.toString()
                            if (!requestedRequests.contains(reqStr)) {
                                requestedRequests.add(reqStr)
                                needLoad = true
                            }
                        }
                    }
                }
            }
            if (needLoad) {
                Timber.d("onShelfVisible(%d): catalogIndex=%d. Loading range %d..%d", shelfIndex, foundCatalogIdx, start, end)
                boardRepository.loadBoardRange(start, end)
            }
        }
    }

    private fun observeContinueWatching() {
        viewModelScope.launch {
            boardRepository.getContinueWatchingFlow().collect { cwShelf ->
                continueWatching.value = cwShelf
            }
        }
    }

    private fun observeDiscover() {
        viewModelScope.launch {
            catalogRepository.getDiscoverFlow().collect { discover ->
                discoverCatalogWithFilters.value = discover
                pendingDiscoverGenre?.let { pending -> resolvePendingGenre(discover, pending) }
                var req = discoverCatalogRequest.value
                if (req == null) {
                    val movieType = discover.selectable.types.find { it.type.lowercase() == "movie" }
                    if (movieType != null) {
                        req = movieType.request
                    } else {
                        req = discover.selected?.request
                    }
                    if (req == null && discover.selectable.types.isNotEmpty()) {
                        req = discover.selectable.types.first().request
                    }
                    if (req != null) {
                        discoverCatalogRequest.value = req
                        discoverCatalogTitle.value = "Discover"
                        catalogRepository.loadDiscover(req)
                    }
                }

                val currentReq = discoverCatalogRequest.value
                if (currentReq != null && (discover.selected?.request == currentReq)) {
                    val items = catalogRepository.extractDiscoverItems(discover)
                    val isLoading = discover.catalog.pages.any { it.content is com.stremio.core.models.LoadablePage.Content.Loading || it.content == null }
                    discoverCatalog.value = CatalogShelf(
                        title = discoverCatalogTitle.value ?: "Discover",
                        items = items,
                        isLoading = isLoading,
                        seeAllRequest = currentReq
                    )
                }
            }
        }
    }

    private fun observeLibrary() {
        viewModelScope.launch {
            catalogRepository.getLibraryFlow().collect { libraryWithFiltersVal ->
                if (suppressLibraryUpdates) return@collect
                libraryWithFilters.value = libraryWithFiltersVal
            }
        }
        viewModelScope.launch {
            catalogRepository.getLibraryShelfFlow().collect { shelf ->
                if (suppressLibraryUpdates) return@collect
                library.value = shelf
            }
        }
    }

    fun openDiscoverCatalog(request: com.stremio.core.types.addon.ResourceRequest, title: String) {
        pendingDiscoverGenre = null
        isDiscoverSeeAll.value = true
        discoverCatalogRequest.value = request
        discoverCatalogTitle.value = title
        discoverCatalog.value = CatalogShelf(title = title, isLoading = true, seeAllRequest = request)
        selectedSection.value = MainSection.Discover
        catalogRepository.loadDiscover(request)
    }

    fun closeDiscoverCatalog() {
        isDiscoverSeeAll.value = false
        discoverCatalogRequest.value = null
        discoverCatalogTitle.value = null
        discoverCatalog.value = CatalogShelf(title = "Discover", isLoading = false)
        selectedSection.value = MainSection.Home
    }

    fun openStreams(item: CatalogItem) {
        streamsJob?.cancel()
        val finishedEpisode = item.isContinueWatching && item.type == "series" &&
            (item.progress ?: 0f) >= CONTINUE_FINISHED_PROGRESS
        if (finishedEpisode) {
            // Bolum bitmis: "devam et" bir sonraki izlenmemis bolumu acsin.
            openContinueEpisode(item, next = true)
            return
        }
        // Bolum bitince core sureyi sifirlayabiliyor: o zaman izlendi mi diye listeden bak.
        val mayBeFinished = item.isContinueWatching && item.type == "series" &&
            (item.progress ?: 0f) < 0.02f
        val rememberedSelection = if (mayBeFinished) null else localContinueWatchingStreamSelection(item)
        // mayBeFinished ise karar bolum listesi gelince verilir (openContinueEpisode).
        if (rememberedSelection != null) {
            openRememberedContinueWatchingStream(item, rememberedSelection)
            return
        }
        if (item.isContinueWatching && item.type == "series" && item.continueWatchingVideoId != null) {
            // Yarim kalan bolumun kaynaklari dogrudan acilsin (bolum listesinde aramak yok).
            openContinueEpisode(item, next = false)
            return
        }

        streamsJob = launchStreamsMenuJob(item)
    }

    /**
     * Dizinin bolum listesini acar, sonra kalinan bolumu ([next] = false) ya da ondan sonraki
     * ilk izlenmemis bolumu ([next] = true) secip kaynaklarini getirir.
     */
    private fun openContinueEpisode(item: CatalogItem, next: Boolean) {
        // Bolum listesini ekranda gostermeden sessizce yukle; karar verince ya dogrudan
        // oynat ya da hedef bolumun kaynak listesini ac (liste ekranda bir an gorunmesin).
        streams.value = StreamsUiState(forItem = item, isOpen = false, isLoading = true, isSeries = true)
        android.widget.Toast.makeText(appContext, "${item.name} açılıyor…", android.widget.Toast.LENGTH_SHORT).show()
        streamsJob = viewModelScope.launch {
            warmUpServerInBackground()
            val videos = runCatching {
                withTimeoutOrNull(EPISODES_TIMEOUT_MS) {
                    catalogRepository.getMetaDetailsFlowWithRetry(
                        type = item.type,
                        id = item.id,
                        videoId = null,
                        guessStreamPath = false,
                        retryOn = CatalogRepository.RetryOn.META,
                    ).map { catalogRepository.extractVideos(it) }.first { it.isNotEmpty() }
                }
            }.getOrNull().orEmpty()
            if (streams.value.forItem?.id != item.id) return@launch
            val episodes = videos.map { video ->
                EpisodeOption(
                    videoId = video.id,
                    season = video.seriesInfo?.season?.toInt() ?: 0,
                    episode = video.seriesInfo?.episode?.toInt() ?: 0,
                    title = video.title,
                    thumbnail = video.thumbnail,
                    releaseDate = formatReleaseDate(video.released),
                    watched = video.watched,
                    progress = video.progress?.let { p -> (if (p > 1.0) p / 100.0 else p).toFloat() },
                    isCurrent = video.currentVideo,
                )
            }
            val ordered = episodes.filter { it.season > 0 }
                .sortedWith(compareBy({ it.season }, { it.episode }))
                .ifEmpty { episodes }
            val index = ordered.indexOfFirst { it.videoId == item.continueWatchingVideoId }
            if (index < 0) {
                streams.value = StreamsUiState()
                streamsJob = launchStreamsMenuJob(item)
                return@launch
            }
            val finishedHere = next || (ordered[index].watched && (item.progress ?: 0f) < 0.02f)
            val target = if (finishedHere) {
                ordered.drop(index + 1).firstOrNull { !it.watched } ?: ordered.getOrNull(index + 1)
            } else {
                ordered[index]
            }
            if (target == null) {
                streams.value = StreamsUiState()
                streamsJob = launchStreamsMenuJob(item)
                return@launch
            }
            if (target == ordered[index]) {
                // Ayni bolume devam: onceden secilen kaynak varsa listeyi hic acmadan oynat.
                localContinueWatchingStreamSelection(item)?.let { remembered ->
                    openRememberedContinueWatchingStream(item, remembered)
                    return@launch
                }
            }
            val seasons = videos.mapNotNull { it.seriesInfo?.season?.toInt() }.distinct().sorted()
            streams.value = StreamsUiState(
                forItem = item,
                isOpen = true,
                isLoading = true,
                isSeries = true,
                episodes = episodes,
                seasons = seasons,
                selectedSeason = target.season,
                sortCriterion = com.stremio.mobile.data.StreamSortPrefs.get(appContext),
            )
            selectEpisode(target)
        }
    }

    private fun openRememberedContinueWatchingStream(item: CatalogItem, rememberedSelection: LocalStreamSelection) {
        val isSeries = item.type == "series"
        streams.value = StreamsUiState(
            forItem = item,
            isOpen = false,
            isLoading = true,
            isSeries = isSeries,
            selectedVideoId = if (isSeries) item.continueWatchingVideoId else null,
        )

        streamsJob = viewModelScope.launch {
            // Motoru bekleme; oynatma basladiginda zaten hazir olur.
            warmUpServerInBackground()

            val videoId = if (isSeries) item.continueWatchingVideoId else null
            val matchedOption = runCatching {
                withTimeoutOrNull(30_000) {
                    catalogRepository.getMetaDetailsFlowWithRetry(
                        type = item.type,
                        id = item.id,
                        videoId = videoId,
                        guessStreamPath = !isSeries,
                        retryOn = CatalogRepository.RetryOn.STREAMS,
                    )
                        .map { details ->
                            if (isSeries && videoId != null) {
                                episodeDisplayInfo(details, videoId)?.let { episode ->
                                    streams.value = streams.value.copy(
                                        selectedEpisodeLabel = episode.label,
                                        releaseDateLabel = episode.releaseDate,
                                    )
                                }
                            }
                            catalogRepository.extractStreams(details)
                                .mapIndexed { index, coreStream -> buildStreamOption(index, coreStream) }
                                .firstOrNull { rememberedSelection.matches(it) }
                        }
                        .first { it != null }
                }
            }.getOrNull()

            if (matchedOption != null) {
                playStream(matchedOption)
            } else {
                streams.value = StreamsUiState()
                streamsJob = launchStreamsMenuJob(item)
            }
        }
    }

    private fun localContinueWatchingStreamSelection(item: CatalogItem): LocalStreamSelection? {
        if (!item.isContinueWatching) return null
        val videoId = continueWatchingVideoKey(item)
        return authRepository.getLocalStreamSelection(item.type, item.id, videoId)
    }

    private fun continueWatchingVideoKey(item: CatalogItem): String {
        return item.continueWatchingVideoId?.takeIf { it.isNotBlank() } ?: item.id
    }

    private fun launchStreamsMenuJob(item: CatalogItem): Job {
        val isSeries = item.type == "series"
        streams.value = StreamsUiState(
            forItem = item,
            isOpen = true,
            isLoading = true,
            isSeries = isSeries,
            sortCriterion = com.stremio.mobile.data.StreamSortPrefs.get(appContext),
        )

        return viewModelScope.launch {
            // Kaynak listesi icin torrent motoru gerekmiyor (kaynaklar eklentilerden geliyor).
            // Onceden once motor bekleniyordu; motor mesgul/takiliysa liste hic baslamiyordu.
            warmUpServerInBackground()

            if (isSeries) {
                loadEpisodeList(item)
            } else {
                loadStreamsInto(item = item, videoId = null, guessStreamPath = true)
            }
        }
    }

    /** Dizinin bolum listesi (dizi bilgisi gelince). */
    private suspend fun loadEpisodeList(item: CatalogItem) {
        var lastDetails: com.stremio.core.models.MetaDetails? = null
        val finished = guardLoad { withTimeoutOrNull(EPISODES_TIMEOUT_MS) {
            catalogRepository.getMetaDetailsFlowWithRetry(
                type = item.type,
                id = item.id,
                videoId = null,
                guessStreamPath = false,
                retryOn = CatalogRepository.RetryOn.META,
            ).first { details ->
                lastDetails = details
                val videos = catalogRepository.extractVideos(details)
                if (videos.isNotEmpty()) {
                    val seasons = videos.mapNotNull { it.seriesInfo?.season?.toInt() }.distinct().sorted()
                    val defaultSeason = defaultSeasonForVideos(videos) ?: seasons.firstOrNull()
                    val episodes = videos.map { video ->
                        EpisodeOption(
                            videoId = video.id,
                            season = video.seriesInfo?.season?.toInt() ?: 0,
                            episode = video.seriesInfo?.episode?.toInt() ?: 0,
                            title = video.title,
                            thumbnail = video.thumbnail,
                            releaseDate = formatReleaseDate(video.released),
                            watched = video.watched,
                    progress = video.progress?.let { p -> (if (p > 1.0) p / 100.0 else p).toFloat() },
                            isCurrent = video.currentVideo,
                        )
                    }
                    if (streams.value.isOpen) {
                        streams.value = streams.value.copy(
                            isLoading = false,
                            error = null,
                            episodes = episodes,
                            seasons = seasons,
                            selectedSeason = defaultSeason,
                        )
                    }
                    true
                } else {
                    // Dizi bilgisi hata verdiyse beklemeye gerek yok.
                    details.metaItem?.content is com.stremio.core.models.LoadableMetaItem.Content.Error
                }
            }
        } }
        if (streams.value.isOpen && streams.value.episodes.isEmpty()) {
            val metaError = (lastDetails?.metaItem?.content as? com.stremio.core.models.LoadableMetaItem.Content.Error)
                ?.value?.message
            streams.value = streams.value.copy(
                isLoading = false,
                error = when {
                    finished == null -> "Bölümler zamanında yüklenemedi. İnternet bağlantını kontrol edip tekrar dene."
                    metaError != null -> "Bölümler yüklenemedi: $metaError"
                    else -> "Bu dizi için bölüm bulunamadı."
                },
            )
        }
    }

    /**
     * Bir film ya da bolum icin kaynaklari toplar.
     *
     * - Kaynaklar geldikce listeye eklenir (ilk eklenti cevap verince liste gorunur).
     * - Butun eklentiler cevap verince (ya da hata verince) beklemeyi birakir; onceden hic
     *   kaynak yoksa bile 30 sn bekleniyordu.
     * - Sure dolar ya da hic kaynak gelmezse sebebini yazar; ekranda "Tekrar dene" cikar.
     */
    private suspend fun loadStreamsInto(item: CatalogItem, videoId: String?, guessStreamPath: Boolean) {
        var lastDetails: com.stremio.core.models.MetaDetails? = null
        val finished = guardLoad { withTimeoutOrNull(STREAMS_TIMEOUT_MS) {
            catalogRepository.getMetaDetailsFlowWithRetry(
                type = item.type,
                id = item.id,
                videoId = videoId,
                guessStreamPath = guessStreamPath,
                retryOn = CatalogRepository.RetryOn.STREAMS,
            ).first { details ->
                lastDetails = details
                val options = catalogRepository.extractStreams(details).mapIndexed { index, coreStream ->
                    buildStreamOption(index, coreStream)
                }
                val current = streams.value
                val stillOurs = current.isOpen && current.forItem?.id == item.id &&
                    (videoId == null || current.selectedVideoId == videoId)
                if (stillOurs) {
                    val pending = details.streams
                        .filter { it.content is com.stremio.core.models.LoadableStreams.Content.Loading }
                        .map { it.title }
                    streams.value = current.copy(
                        streams = options,
                        isLoading = options.isEmpty(),
                        pendingAddons = pending,
                        error = null,
                        releaseDateLabel = if (videoId == null) movieReleaseDate(details) else current.releaseDateLabel,
                    )
                }
                allStreamRequestsDone(details, guessStreamPath)
            }
        } }

        val current = streams.value
        val stillOurs = current.isOpen && current.forItem?.id == item.id &&
            (videoId == null || current.selectedVideoId == videoId)
        if (!stillOurs) return
        if (current.streams.isNotEmpty()) {
            streams.value = current.copy(isLoading = false, pendingAddons = emptyList())
            // Onceden isitma kapali: ayni anda 4 torrent acmak motoru kilitliyor olabilir
            // (22:30 kaydinda motor hicbir istege cevap vermedi). Faydasi da kanitlanmadi.
            // prewarmTopStreams(current.streams, current.sortCriterion)
            return
        }
        val loadables = lastDetails?.streams.orEmpty()
        // "EmptyContent" hatasi = eklenti cevap verdi ama kaynak yok; baglanti sorunu degil.
        val allErrored = loadables.isNotEmpty() &&
            loadables.all { catalogRepository.isRealStreamError(it) }
        streams.value = current.copy(
            isLoading = false,
            pendingAddons = emptyList(),
            error = when {
                finished == null && loadables.isEmpty() ->
                    "Kaynaklar zamanında yüklenemedi. İnternet bağlantını kontrol edip tekrar dene."
                finished == null ->
                    "Eklentiler zamanında cevap vermedi. Tekrar dene."
                allErrored ->
                    "Eklentilere ulaşılamadı. İnternet bağlantını kontrol edip tekrar dene."
                else ->
                    "Bu içerik için kaynak bulunamadı."
            },
        )
    }

    /** Butun eklentiler cevap verdi mi (hazir ya da hata)? */
    private fun allStreamRequestsDone(details: com.stremio.core.models.MetaDetails, guessStreamPath: Boolean): Boolean {
        if (guessStreamPath &&
            details.metaItem?.content is com.stremio.core.models.LoadableMetaItem.Content.Error
        ) {
            // Film bilgisi gelmeden kaynak istenemiyor; beklemenin anlami yok.
            return true
        }
        val loadables = details.streams
        return loadables.isNotEmpty() &&
            loadables.none { it.content is com.stremio.core.models.LoadableStreams.Content.Loading }
    }

    /** Kaynak listesindeki "Tekrar dene". */
    fun retryStreams() {
        val current = streams.value
        val item = current.forItem ?: return
        // Ayni secimle tekrar yukleyince core basarisiz istekleri yinelemiyor; once bosalt.
        catalogRepository.unloadMetaDetails()
        val videoId = current.selectedVideoId
        if (current.isSeries && videoId != null) {
            val episode = current.episodes.firstOrNull { it.videoId == videoId }
            if (episode != null) {
                selectEpisode(episode)
                return
            }
        }
        streamsJob?.cancel()
        streamsJob = launchStreamsMenuJob(item)
    }

    /**
     * Yukleme sirasinda beklenmedik bir hata uygulamayi cokertmesin; sonuc "gelmedi" sayilir
     * ve ekranda "Tekrar dene" cikar. Iptal (baska bolum secildi vs.) normal sekilde iletilir.
     */
    private suspend fun <T> guardLoad(block: suspend () -> T?): T? = try {
        block()
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        Timber.e(e, "Kaynak/bolum yuklemesi hata verdi")
        null
    }

    /** Motoru arka planda hazirla; beklemeden devam et. */
    private fun warmUpServerInBackground() {
        viewModelScope.launch { runCatching { startServerInternal() } }
    }

    /** Oynatma/indirme icin motoru bekle, ama sonsuza kadar degil. */
    private suspend fun ensureServerReady() {
        withTimeoutOrNull(SERVER_START_TIMEOUT_MS) { startServerInternal() }
            ?: error("Torrent motoru ${SERVER_START_TIMEOUT_MS / 1000} sn içinde hazır olmadı")
    }

    fun selectEpisode(episode: EpisodeOption) {
        val item = streams.value.forItem ?: return
        streamsJob?.cancel()
        streams.value = streams.value.copy(
            seasonDownloadSeason = null,
            selectedVideoId = episode.videoId,
            selectedEpisodeLabel = episodeDisplayLabel(episode.season, episode.episode, episode.title),
            releaseDateLabel = episode.releaseDate,
            isLoading = true,
            streams = emptyList(),
            error = null,
        )
        streamsJob = viewModelScope.launch {
            warmUpServerInBackground()
            loadStreamsInto(item = item, videoId = episode.videoId, guessStreamPath = false)
        }
    }

    fun selectSeason(season: Int) {
        streams.value = streams.value.copy(selectedSeason = season)
    }

    fun selectStreamProvider(provider: String?) {
        streams.value = streams.value.copy(selectedProvider = provider)
    }

    fun selectStreamSortCriterion(criterion: StreamSortCriterion) {
        streams.value = streams.value.copy(sortCriterion = criterion)
        com.stremio.mobile.data.StreamSortPrefs.set(appContext, criterion)
    }

    /** Bolum listesinde uzun basma: bolumu izlendi / izlenmedi yap. */
    fun toggleEpisodeWatched(episode: com.stremio.mobile.data.model.EpisodeOption) {
        watchedLibraryDirty = true
        val newState = !episode.watched
        val ok = core.markVideoWatched(episode.videoId, newState)
        if (ok) {
            streams.value = streams.value.copy(
                episodes = streams.value.episodes.map {
                    if (it.videoId == episode.videoId) it.copy(watched = newState) else it
                },
            )
        }
        android.widget.Toast.makeText(
            appContext,
            when {
                !ok -> "İşaretlenemedi, listeyi kapatıp tekrar aç"
                newState -> "İzlendi olarak işaretlendi"
                else -> "İzlenmedi olarak işaretlendi"
            },
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    /** Ana ekrana gidilirken video oynuyorsa kucuk pencereye (PiP) gec. */
    fun shouldEnterPip(): Boolean =
        playerOpen.value && playbackRepository.getPlayer()?.runtimeState?.value?.isPlaying == true

    /** Izlediklerim karti "Bolumler": dizide bolum listesini, filmde detay sayfasini acar. */
    fun openEpisodes(item: CatalogItem) {
        if (item.type != "series") {
            openDetails(item)
            return
        }
        streamsJob?.cancel()
        streamsJob = launchStreamsMenuJob(item)
    }

    /** Bolum listesindeki "Bu sezonu indir": sezonun ilk bolumunun kaynaklarini paket secimi icin ac. */
    fun startSeasonDownload(season: Int) {
        val first = streams.value.episodes
            .filter { it.season == season }
            .minByOrNull { it.episode } ?: return
        selectEpisode(first)
        streams.value = streams.value.copy(seasonDownloadSeason = season)
    }

    fun backToEpisodes() {
        streamsJob?.cancel()
        streams.value = streams.value.copy(
            isLoading = false,
            pendingAddons = emptyList(),
            seasonDownloadSeason = null,
            selectedVideoId = null,
            selectedEpisodeLabel = null,
            releaseDateLabel = null,
            streams = emptyList(),
            error = null,
        )
    }

    private fun defaultSeasonForVideos(videos: List<com.stremio.core.types.resource.Video>): Int? {
        val currentVideo = videos.firstOrNull { it.currentVideo }
        val lastProgressedVideo = videos
            .filter { it.watched || (it.progress ?: 0.0) > 0.0 }
            .maxWithOrNull(
                compareBy<com.stremio.core.types.resource.Video> { it.seriesInfo?.season ?: 0L }
                    .thenBy { it.seriesInfo?.episode ?: 0L }
            )
        return (currentVideo ?: lastProgressedVideo)?.seriesInfo?.season?.toInt()
    }

    private fun movieReleaseDate(details: com.stremio.core.models.MetaDetails): String? {
        val content = details.metaItem?.content
        return if (content is com.stremio.core.models.LoadableMetaItem.Content.Ready) {
            formatReleaseDate(content.value.released) ?: content.value.releaseInfo
        } else {
            streams.value.forItem?.releaseInfo
        }
    }

    private data class EpisodeDisplayInfo(
        val label: String,
        val releaseDate: String?,
    )

    private fun episodeDisplayInfo(
        details: com.stremio.core.models.MetaDetails,
        videoId: String,
    ): EpisodeDisplayInfo? {
        return catalogRepository.extractVideos(details)
            .firstOrNull { it.id == videoId }
            ?.let { video ->
                EpisodeDisplayInfo(
                    label = episodeDisplayLabel(
                        season = video.seriesInfo?.season?.toInt(),
                        episode = video.seriesInfo?.episode?.toInt(),
                        title = video.title,
                    ) ?: video.title,
                    releaseDate = formatReleaseDate(video.released),
                )
            }
    }

    private fun episodeDisplayLabel(season: Int?, episode: Int?, title: String?): String? {
        val cleanTitle = title?.takeIf { it.isNotBlank() }
        val number = if ((season ?: 0) > 0 && (episode ?: 0) > 0) {
            "S${season}E${episode}"
        } else {
            null
        }
        return listOfNotNull(cleanTitle, number)
            .joinToString(" · ")
            .takeIf { it.isNotBlank() }
    }

    private fun playbackDisplayTitle(): String? {
        val current = streams.value
        val item = current.forItem ?: return null
        return if (current.isSeries) {
            // Dizi adi + bolum etiketi: indirilen dosya adinda da bu kullaniliyor.
            val label = current.selectedEpisodeLabel?.takeIf { it.isNotBlank() }
            if (label != null) item.name + " \u00b7 " + label else item.name
        } else {
            item.name
        }
    }

    private fun formatReleaseDate(timestamp: pbandk.wkt.Timestamp?): String? {
        val seconds = timestamp?.seconds ?: return null
        if (seconds <= 0L) return null
        return SimpleDateFormat("MMM d, yyyy", Locale.getDefault()).apply {
            timeZone = TimeZone.getDefault()
        }.format(Date(seconds * 1000L))
    }

    private fun buildStreamOption(index: Int, coreStream: CoreStream): StreamOption {
        val rawDescription = coreStream.stream.description?.takeIf { it.isNotBlank() }
            ?: coreStream.stream.thumbnail
        val parsed = parseStreamDescription(rawDescription)
        val quality = coreStream.stream.name?.let { name ->
            val resolutions = listOf("2160p", "4k", "1080p", "720p", "480p")
            resolutions.firstOrNull { name.contains(it, ignoreCase = true) }
                // "4k" yazan kaynaklar siralamada 2160p ile ayni sayilsin
                ?.let { if (it.equals("4k", ignoreCase = true)) "2160p" else it }
        }
        return StreamOption(
            key = "$index-${coreStream.addonTitle}-${coreStream.stream.name ?: ""}-${rawDescription ?: ""}",
            name = coreStream.stream.name?.takeIf { it.isNotBlank() } ?: coreStream.addonTitle,
            description = rawDescription,
            addonTitle = coreStream.addonTitle,
            quality = quality,
            core = coreStream,
            seeds = parsed.seeds,
            size = parsed.size,
            origin = parsed.origin,
            cleanDescription = parsed.cleanDescription,
        )
    }

    fun closeStreams() {
        streamsJob?.cancel()
        streamsJob = null
        streams.value = StreamsUiState()
    }

    fun playStream(option: StreamOption) {
        if (isMobileDataWarning.value && isUsingMobileData()) {
            pendingMobileDataStream.value = option
        } else {
            proceedWithPlayback(option)
        }
    }

    fun confirmMobileDataPlayback() {
        val option = pendingMobileDataStream.value ?: return
        pendingMobileDataStream.value = null
        proceedWithPlayback(option)
    }

    fun cancelMobileDataPlayback() {
        pendingMobileDataStream.value = null
    }

    private fun isUsingMobileData(): Boolean {
        val connectivityManager = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager ?: return false
        val activeNetwork = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR)
    }

    /** Oynatici kaynak listesinden mi acildi (indirilen dosyadan degil). */
    private var playbackFromStreams = false

    private fun proceedWithPlayback(option: StreamOption, forceEngine: PlayerEngine? = null) {
        com.stremio.mobile.player.StartupTrace.markTap()
        playbackFromStreams = true
        playJob?.cancel()
        subtitleObserverJob?.cancel()
        audioFallbackJob?.cancel()
        streams.value = streams.value.copy(isResolving = true, error = null)
        reportToCore = true
        playJob = viewModelScope.launch {
            val engine = forceEngine ?: PlayerEngine.fromProfileValue(profileSettings.value?.playerType)
            // Ayni paketten inen bolumleri oynatici yuklenmeden once beklet: motor dosya
            // degistirince indirmeyi keserdi, kesilen indirme de beklemeye alinamiyordu.
            com.stremio.mobile.download.StreamDownloader.onPlaybackStarted(
                (option.core.stream.source as? com.stremio.core.types.resource.Stream.Source.Tramvai)
                    ?.value?.infoHash,
            )
            if (streamRequiresLocalServer(option)) {
                runCatching { ensureServerReady() }
                    .onFailure { error ->
                        val errorMsg = "Torrent motoru başlatılamadı: ${error.message ?: "bilinmeyen hata"}"
                        com.posthog.PostHog.capture(
                            event = "Stream Playback Failed",
                            properties = mapOf(
                                "player_engine" to engine.name,
                                "error_message" to errorMsg
                            )
                        )
                        streams.value = streams.value.copy(
                            isResolving = false,
                            error = errorMsg,
                        )
                        // Liste doluyken hata metni ekranda gorunmuyordu; Play'e basinca hicbir sey
                        // olmuyormus gibi kaliyordu.
                        android.widget.Toast.makeText(appContext, errorMsg, android.widget.Toast.LENGTH_LONG).show()
                        com.stremio.mobile.download.StreamDownloader.onPlaybackStopped()
                        return@launch
                    }
            }
            val loaded = playbackRepository.resolveAndLoadStream(
                option = option,
                engine = engine,
                displayTitle = playbackDisplayTitle(),
            )
            if (!loaded) {
                com.posthog.PostHog.capture(
                    event = "Stream Playback Failed",
                    properties = mapOf(
                        "player_engine" to engine.name,
                        "error_message" to "Could not resolve a playable stream."
                    )
                )
                streams.value = streams.value.copy(isResolving = false, error = "Could not resolve a playable stream.")
                android.widget.Toast.makeText(appContext, "Bu kaynak açılamadı, başka bir kaynak dene.", android.widget.Toast.LENGTH_LONG).show()
                com.stremio.mobile.download.StreamDownloader.onPlaybackStopped()
                return@launch
            }
            com.posthog.PostHog.capture(
                event = "Stream Playback Started",
                properties = mapOf(
                    "stream_type" to option.addonTitle,
                    "player_engine" to engine.name,
                    "is_resolving" to streamRequiresLocalServer(option)
                )
            )
            rememberLocalStreamSelection(option)
            lastPlayedOption = option
            nextVideo.value = null
            showNextVideoPopup.value = false
            dismissedNextVideoId = null
            lastTimeReportMs = 0L
            showNoSeedsBanner.value = false
            noSeedsReason.value = null
            unhealthySinceMs = null
            streams.value = streams.value.copy(isResolving = false, isOpen = false)
            playerOpen.value = true
            observeAddonSubtitlesForPlayback()
            startHealthWatch(option)
            if (engine == PlayerEngine.EXO) watchForUnsupportedAudio(option)
        }
    }

    private var audioFallbackJob: Job? = null

    /**
     * ExoPlayer bu telefonda bazi ses formatlarini (EAC3 / Dolby Digital Plus, AC3, DTS,
     * TrueHD) calamiyor; video "Couldn't play this stream" ile duruyordu. Bu hata gelirse ayni
     * kaynak kendiliginden MPV ile (her formati calar) yeniden aciliyor.
     */
    private fun watchForUnsupportedAudio(option: StreamOption) {
        audioFallbackJob?.cancel()
        val player = playbackRepository.getPlayer() ?: return
        audioFallbackJob = viewModelScope.launch {
            val error = player.runtimeState.first { it.error != null }.error ?: return@launch
            val lower = error.lowercase()
            val audioUnsupported = ("audiorenderer" in lower || "audio/" in lower) &&
                ("unsupported" in lower || "decoder init failed" in lower)
            // parti9: MKV'de zlib ile sikistirilmis parca (genelde altyazi). ExoPlayer acamiyor,
            // MPV aciyor. Ornek hata: "Source error: ContentCompAlgo 0 not supported".
            val containerUnsupported = "contentcompalgo" in lower
            if (!audioUnsupported && !containerUnsupported) return@launch
            if (!playerOpen.value || lastPlayedOption != option) return@launch
            android.widget.Toast.makeText(
                appContext,
                if (containerUnsupported) {
                    "Bu dosya varsayılan oynatıcıda açılmıyor, MPV ile açılıyor…"
                } else {
                    "Bu kaynağın sesi varsayılan oynatıcıda çalmıyor, MPV ile açılıyor…"
                },
                android.widget.Toast.LENGTH_LONG,
            ).show()
            // Oynatici ekrani yeni (MPV) oynaticiyla bastan kurulsun.
            playerOpen.value = false
            proceedWithPlayback(option, forceEngine = PlayerEngine.MPV)
        }
    }

    private fun streamRequiresLocalServer(option: StreamOption): Boolean {
        if (option.core.stream.source is com.stremio.core.types.resource.Stream.Source.Tramvai) {
            return true
        }
        val directUrl = runCatching { core.directUrl(option.core.stream) }.getOrNull()
        return directUrl?.startsWith(StremioCore.STREAMING_SERVER_BASE) == true
    }

    private fun rememberLocalStreamSelection(option: StreamOption) {
        val currentStreams = streams.value
        val item = currentStreams.forItem ?: return
        val videoId = currentStreams.selectedVideoId
            ?: item.continueWatchingVideoId
            ?: item.id
        authRepository.rememberLocalStreamSelection(item.type, item.id, videoId, option)
    }

    // ------------------------------------------------------------------ indirme

    /** Oynaticidaki indirme simgesi: su an oynayan videoyu indirir. */
    fun downloadFromPlayer() {
        val uri = playbackState.value.activeUri
        val title = playbackState.value.title
        val option = lastPlayedOption
        val path = option?.core?.streamRequest?.path
        viewModelScope.launch {
            // Izlerken kullanilan altyazilar bu dosyaya uygun olanlar; once onlar.
            val fromPlayback = pickDownloadSubtitles(
                synchronized(playbackAddonSubtitles) { playbackAddonSubtitles.toList() }
                    .map { com.stremio.mobile.download.SubtitleSource(it.url, it.lang) },
            )
            val subtitles = fromPlayback.ifEmpty {
                if (path != null) fetchDownloadSubtitles(path.type, path.id, option) else emptyList()
            }
            // Izlerken kullanilan altyazilar zaten bu dosyaya uygun; bitince degistirme.
            val query = if (fromPlayback.isEmpty()) {
                path?.let { com.stremio.mobile.download.SubtitleQuery(it.type, it.id) }
            } else {
                null
            }
            val watchRef = option?.let { runCatching { core.encodeWatchRef(it.core) }.getOrNull() }
            val message = com.stremio.mobile.download.StreamDownloader.enqueue(appContext, uri, title, subtitles, query, watchRef)
            android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Kaynak listesindeki indirme simgesi: oynaticiyi acmadan indirir. */
    fun downloadStream(option: StreamOption) {
        val title = playbackDisplayTitle()
        val path = option.core.streamRequest.path
        viewModelScope.launch {
            if (streamRequiresLocalServer(option)) {
                runCatching { ensureServerReady() }.onFailure { error ->
                    android.widget.Toast.makeText(
                        appContext,
                        "Torrent motoru başlatılamadı: " + (error.message ?: "bilinmeyen hata"),
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                    return@launch
                }
            }
            val url = downloadUrlFor(option)
            val subtitles = fetchDownloadSubtitles(path.type, path.id, option)
            val query = com.stremio.mobile.download.SubtitleQuery(path.type, path.id)
            val watchRef = runCatching { core.encodeWatchRef(option.core) }.getOrNull()
            val message = com.stremio.mobile.download.StreamDownloader.enqueue(appContext, url, title, subtitles, query, watchRef)
            android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Kaynak listesinde "Butun sezon": secilen kaynagin paketinden sezonun tum bolumlerini
     * indirir. Her bolumun paketteki dosyasi eklentiden sorulur (ayni torrent, farkli dosya).
     * Ayni paketten bolumler sirayla iner (biri bitince digeri baslar).
     */
    fun downloadSeason(option: StreamOption) {
        // Sezon secim modundan cik (kaynak listesi tekrar normal oynatsin).
        streams.value = streams.value.copy(seasonDownloadSeason = null)
        val st = streams.value
        val item = st.forItem ?: return downloadStream(option)
        val tramvai = (option.core.stream.source as? com.stremio.core.types.resource.Stream.Source.Tramvai)
            ?.value ?: return downloadStream(option)
        val currentVideoId = option.core.streamRequest.path.id
        val season = st.episodes.firstOrNull { it.videoId == currentVideoId }?.season
            ?: st.selectedSeason ?: return downloadStream(option)
        val episodes = st.episodes.filter { it.season == season }.sortedBy { it.episode }
        if (episodes.isEmpty()) return downloadStream(option)
        viewModelScope.launch {
            runCatching { ensureServerReady() }.onFailure { error ->
                android.widget.Toast.makeText(
                    appContext,
                    "Torrent motoru başlatılamadı: " + (error.message ?: "bilinmeyen hata"),
                    android.widget.Toast.LENGTH_LONG,
                ).show()
                return@launch
            }
            android.widget.Toast.makeText(
                appContext,
                "Sezon $season hazırlanıyor (${episodes.size} bölüm)…",
                android.widget.Toast.LENGTH_SHORT,
            ).show()
            var added = 0
            val missing = mutableListOf<Int>()
            for (episode in episodes) {
                val episodeOption = if (episode.videoId == currentVideoId) {
                    option
                } else {
                    findEpisodeInPack(option, tramvai.infoHash, episode.videoId)
                }
                if (episodeOption == null) {
                    missing += episode.episode
                    continue
                }
                val label = episodeDisplayLabel(episode.season, episode.episode, episode.title)
                    ?: "S${episode.season}E${episode.episode}"
                val result = enqueueDownload(episodeOption, item.name + " \u00b7 " + label)
                if (result.startsWith("İndirme başladı") || result.startsWith("Kaldığı yerden")) added++
            }
            val message = buildString {
                append("Sezon $season: $added bölüm indirme listesine eklendi.")
                if (missing.isNotEmpty()) {
                    append(" Bu pakette bulunamayan bölümler: ")
                    append(missing.joinToString(", "))
                }
            }
            android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Eklentiye bolumun kaynaklarini sorar, ayni torrentteki dosyayi bulur. */
    private suspend fun findEpisodeInPack(
        option: StreamOption,
        infoHash: String,
        videoId: String,
    ): StreamOption? = withContext(Dispatchers.IO) {
        runCatching {
            val request = option.core.streamRequest
            val base = request.base.removeSuffix("/manifest.json").trimEnd('/')
            val url = java.net.URL("$base/stream/${request.path.type}/$videoId.json")
            val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 20_000
            }
            val body = try {
                if (conn.responseCode !in 200..299) return@runCatching null
                conn.inputStream.bufferedReader().use { it.readText() }
            } finally {
                conn.disconnect()
            }
            val array = JSONObject(body).optJSONArray("streams") ?: return@runCatching null
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                if (!obj.optString("infoHash").equals(infoHash, ignoreCase = true)) continue
                if (!obj.has("fileIdx")) continue
                val fileIdx = obj.optInt("fileIdx")
                val hints = obj.optJSONObject("behaviorHints")
                val filename = hints?.optString("filename")?.takeIf { it.isNotBlank() }
                val videoHash = hints?.optString("videoHash")?.takeIf { it.isNotBlank() }
                val videoSize = hints?.optLong("videoSize")?.takeIf { it > 0 }
                val stream = option.core.stream
                val tramvai = (stream.source as com.stremio.core.types.resource.Stream.Source.Tramvai).value
                val newStream = stream.copy(
                    source = com.stremio.core.types.resource.Stream.Source.Tramvai(tramvai.copy(fileIdx = fileIdx)),
                    behaviorHints = stream.behaviorHints.copy(filename = filename, videoHash = videoHash, videoSize = videoSize),
                )
                val newRequest = request.copy(path = request.path.copy(id = videoId))
                return@runCatching option.copy(core = option.core.copy(stream = newStream, streamRequest = newRequest))
            }
            null
        }.getOrNull()
    }

    /** Bir kaynagi indirme listesine ekler (altyazi ve izleme bilgisiyle), mesaji dondurur. */
    private suspend fun enqueueDownload(option: StreamOption, title: String?): String {
        val path = option.core.streamRequest.path
        val url = downloadUrlFor(option)
        val subtitles = fetchDownloadSubtitles(path.type, path.id, option)
        val query = com.stremio.mobile.download.SubtitleQuery(path.type, path.id)
        val watchRef = runCatching { core.encodeWatchRef(option.core) }.getOrNull()
        return com.stremio.mobile.download.StreamDownloader.enqueue(appContext, url, title, subtitles, query, watchRef)
    }

    /** Torrent icin indirme adresi: tracker listesi + motorun "tam indirme" modu. */
    private fun downloadUrlFor(option: StreamOption): String? =
        core.torrentUrlWithTrackers(option.core.stream, download = true)
            ?: runCatching { core.directUrl(option.core.stream) }.getOrNull()

    /**
     * Indirilen bolumun yanina kaydedilecek altyazilar: sadece Turkce ve Ingilizce,
     * her dilden en fazla 3 tane, eklentinin verdigi sirayla.
     *
     * Eklentiye indirilen dosyanin adi, boyutu ve (varsa) kimligi de gonderilir; eklenti
     * once bu SURUME uyan altyazilari verir. Onceden sadece "Avatar altyazilari" diye
     * soruluyordu, en populer altyazilar baska surumlere ait olabiliyordu (konusmalar kayiyor
     * ya da atliyor gibi gorunuyordu).
     */
    private suspend fun fetchDownloadSubtitles(
        type: String,
        id: String,
        option: StreamOption? = null,
    ): List<com.stremio.mobile.download.SubtitleSource> = withContext(Dispatchers.IO) {
        runCatching {
            val hints = option?.core?.stream?.behaviorHints
            val extras = buildList {
                hints?.videoHash?.takeIf { it.isNotBlank() }?.let { add("videoHash=" + encodeExtra(it)) }
                hints?.videoSize?.takeIf { it > 0 }?.let { add("videoSize=$it") }
                hints?.filename?.takeIf { it.isNotBlank() }?.let { add("filename=" + encodeExtra(it)) }
            }
            val idPath = id
            val url = if (extras.isEmpty()) {
                java.net.URL("https://opensubtitles-v3.strem.io/subtitles/$type/$idPath.json")
            } else {
                java.net.URL(
                    "https://opensubtitles-v3.strem.io/subtitles/$type/$idPath/" +
                        extras.joinToString("&") + ".json",
                )
            }
            val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 10_000
            }
            try {
                if (conn.responseCode !in 200..299) return@runCatching emptyList()
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val array = JSONObject(body).optJSONArray("subtitles") ?: return@runCatching emptyList()
                val all = mutableListOf<com.stremio.mobile.download.SubtitleSource>()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val subUrl = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
                    all += com.stremio.mobile.download.SubtitleSource(subUrl, obj.optString("lang"))
                }
                pickDownloadSubtitles(all)
            } finally {
                conn.disconnect()
            }
        }.getOrDefault(emptyList())
    }

    /** Sadece Turkce ve Ingilizce, her dilden en fazla 3, verilen sirayla. */
    private fun pickDownloadSubtitles(
        all: List<com.stremio.mobile.download.SubtitleSource>,
    ): List<com.stremio.mobile.download.SubtitleSource> {
        val wanted = mapOf("tur" to "tur", "tr" to "tur", "eng" to "eng", "en" to "eng")
        val perLang = mutableMapOf<String, Int>()
        val result = mutableListOf<com.stremio.mobile.download.SubtitleSource>()
        for (sub in all) {
            val lang = wanted[sub.lang.lowercase()] ?: continue
            val count = perLang[lang] ?: 0
            if (count >= 3) continue
            perLang[lang] = count + 1
            result += com.stremio.mobile.download.SubtitleSource(sub.url, lang)
        }
        return result
    }

    private fun encodeExtra(value: String): String =
        java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /** Indirilenler sekmesinden bir dosyayi uygulamanin kendi oynaticisinda acar. */
    fun playDownloadedFile(file: java.io.File) {
        // Indirilen dosyalar ham haliyle duruyor (EAC3, DTS gibi sesler cevrilmemis).
        // ExoPlayer bunlari telefona gore acamayabiliyor; MPV kodekleri kendisi cozuyor.
        val engine = PlayerEngine.MPV
        playbackFromStreams = false
        runCatching { playbackRepository.loadLocalFile(file, engine) }
            .onSuccess { tracked ->
                // Eski indirmelerde kaynak bilgisi yok: core'daki onceki videonun suresini bozmasin.
                reportToCore = tracked
                lastTimeReportMs = 0L
                nextVideo.value = null
                showNextVideoPopup.value = false
                showNoSeedsBanner.value = false
                noSeedsReason.value = null
                playerOpen.value = true
            }
    }

    fun closePlayer() {
        playJob?.cancel()
        playJob = null
        nextVideoJob?.cancel()
        nextVideoJob = null
        subtitleObserverJob?.cancel()
        subtitleObserverJob = null
        audioFallbackJob?.cancel()
        audioFallbackJob = null
        noSeedsPollJob?.cancel()
        noSeedsPollJob = null
        playbackRepository.release()
        playerOpen.value = false
        nextVideo.value = null
        showNextVideoPopup.value = false
        showNoSeedsBanner.value = false
        noSeedsReason.value = null

        lastServerActivityMs = 0L
        viewModelScope.launch {
            stopServerIfIdle()
        }

        com.stremio.mobile.download.StreamDownloader.onPlaybackStopped()

        // Diziden geri cikinca bolum listesine don. Liste yeniden yuklenir ki izlenen bolum
        // ve kalinan yer guncel gorunsun.
        val item = streams.value.forItem
        if (playbackFromStreams && item != null && streams.value.isSeries) {
            streamsJob?.cancel()
            streamsJob = launchStreamsMenuJob(item)
        }
        playbackFromStreams = false
    }

    /** Polls live torrent health for a torrent stream and surfaces a fallback when it's dead/too slow. */
    private fun startHealthWatch(option: StreamOption) {
        noSeedsPollJob?.cancel()
        unhealthySinceMs = null
        val source = option.core.stream.source
        if (source !is com.stremio.core.types.resource.Stream.Source.Tramvai) return
        val infoHash = source.value.infoHash
        val fileIndex = source.value.fileIdx ?: StremioCore.STREAMING_SERVER_AUTO_FILE_INDEX

        lastTickPositionMs = -1L
        lastPositionAdvanceAtMs = System.currentTimeMillis()
        playerPaused = false
        noSeedsDismissedKey = null

        noSeedsPollJob = viewModelScope.launch {
            while (true) {
                // Core cagrilari arka planda: video oynarken ana is parcacigini mesgul etmesin.
                withContext(Dispatchers.Default) {
                    playbackRepository.requestStreamStatistics(infoHash, fileIndex)
                }
                // Local JNI/HTTP roundtrip to the on-device streaming server; comfortably finishes well under this.
                delay(800)
                val stats = withContext(Dispatchers.Default) { playbackRepository.getStreamStatistics() }
                if (stats != null && stats.infoHash == infoHash) {
                    val tooFewSeeds = stats.peers < minSeedsThreshold.value
                    val tooSlow = minDownloadSpeedBps.value > 0 && stats.downloadSpeed < minDownloadSpeedBps.value
                    val isNearComplete = stats.streamProgress >= 0.95
                    // Motor artik sadece gereken parcalari indiriyor: tampon doluyken hiz
                    // bilerek ~0 olur. Bu yuzden uyari sadece video gercekten ilerlemiyorsa
                    // (duraklatilmamisken 5 sn takiliysa) verilir.
                    val playbackStalled = !playerPaused &&
                        System.currentTimeMillis() - lastPositionAdvanceAtMs >= 5_000
                    val dismissed = noSeedsDismissedKey != null && noSeedsDismissedKey == option.key
                    if ((tooFewSeeds || tooSlow) && !isNearComplete && playbackStalled && !dismissed) {
                        val since = unhealthySinceMs ?: System.currentTimeMillis().also { unhealthySinceMs = it }
                        if (System.currentTimeMillis() - since >= 20_000) {
                            val reason = if (tooFewSeeds) "No seeds found for this stream." else "This stream is downloading too slowly."
                            if (isAutoSwitchOnDeadStream.value && playNextBestStream()) {
                                return@launch
                            }
                            noSeedsReason.value = reason
                            showNoSeedsBanner.value = true
                        }
                    } else {
                        unhealthySinceMs = null
                        showNoSeedsBanner.value = false
                    }
                }
                delay(2_200)
            }
        }
    }

    /** Switches to the best remaining candidate stream, ranked by seeds then closeness to the preferred quality. Returns false if there was nothing else to try. */
    fun playNextBestStream(): Boolean {
        val current = lastPlayedOption
        val candidates = streams.value.streams.filter { it.key != current?.key }
        // Once ayni kalitede en cok seed'li kaynak: kotu kaynaktan kacarken 4K/REMUX gibi
        // agir bir dosyaya gecip daha cok takilmasin.
        val sameQuality = current?.quality?.let { q -> candidates.filter { it.quality == q } }.orEmpty()
        val best = sameQuality.maxByOrNull { parseSeedCount(it.seeds) }
            ?: candidates.sortedWith(
                compareByDescending<StreamOption> { parseSeedCount(it.seeds) }
                    .thenByDescending { qualityScore(it.quality, preferredQuality.value) }
            ).firstOrNull()
            ?: return false
        showNoSeedsBanner.value = false
        playStream(best)
        return true
    }

    /** Called every ~500ms by [PlayerScreen]'s position tracker. */
    fun onPlayerTick(positionMs: Long, durationMs: Long) {
        lastServerActivityMs = System.currentTimeMillis()
        if (positionMs != lastTickPositionMs) {
            lastTickPositionMs = positionMs
            lastPositionAdvanceAtMs = System.currentTimeMillis()
        }
        if (durationMs <= 0) return

        if (reportToCore && (positionMs - lastTimeReportMs >= 5_000 || lastTimeReportMs == 0L)) {
            lastTimeReportMs = positionMs
            playbackRepository.reportTimeChanged(positionMs, durationMs)
        }

        // Siradaki bolum asagidaki oynatici akisindan geliyor (observeAddonSubtitlesForPlayback).
        // Onceden burada yarim saniyede bir, dizinin tum bolum listesiyle birlikte oynatici
        // durumu ana is parcaciginda bastan okunuyordu: oynatici ekraninda takilma yapiyordu.
        val next = nextVideo.value
        if (next == null) {
            showNextVideoPopup.value = false
            return
        }

        val notificationDurationMs = profileSettings.value?.nextVideoNotificationDuration ?: return
        val remainingMs = durationMs - positionMs
        showNextVideoPopup.value = remainingMs in 0..notificationDurationMs && dismissedNextVideoId != next.id
    }

    fun onPlayerSeek(positionMs: Long, durationMs: Long) {
        lastTimeReportMs = positionMs
        if (reportToCore) playbackRepository.reportSeek(positionMs, durationMs)
    }

    /** Oynayan video core'un izleme kaydina bagli mi (eski indirmeler degil). */
    private var reportToCore = true

    fun onPlayerPausedChanged(paused: Boolean) {
        playerPaused = paused
        if (!paused) lastPositionAdvanceAtMs = System.currentTimeMillis()
        if (reportToCore) playbackRepository.reportPausedChanged(paused)
    }

    /** "Kaynak yavas" uyarisini kapatir; bu kaynakta bir daha gosterilmez. */
    fun dismissNoSeedsBanner() {
        noSeedsDismissedKey = lastPlayedOption?.key
        showNoSeedsBanner.value = false
    }

    fun dismissNextVideoPopup() {
        dismissedNextVideoId = nextVideo.value?.id
        showNextVideoPopup.value = false
    }

    /** Called when ExoPlayer reaches the end of the current stream. */
    fun onPlaybackEnded() {
        watchedLibraryDirty = true
        if (reportToCore) playbackRepository.reportEnded()
        // Uyku zamanlayicisi "bolum bitince": siradaki bolume gecme, oynaticiyi kapat.
        if (com.stremio.mobile.presentation.screens.PlaybackCarry.sleepAtEpisodeEnd) {
            com.stremio.mobile.presentation.screens.PlaybackCarry.sleepAtEpisodeEnd = false
            closePlayer()
            return
        }
        val next = nextVideo.value
        // Geri sayim siradaki bolumu zaten aramaya basladiysa tekrar baslatma.
        if (nextVideoJob?.isActive == true) return
        if (profileSettings.value?.bingeWatching == true && next != null) {
            playNextVideo(next)
        } else {
            closePlayer()
        }
    }

    /** Plays [video] next: re-resolves its streams and auto-picks one, skipping the streams sheet. */
    fun playNextVideo(video: com.stremio.core.types.resource.Video) {
        val item = streams.value.forItem ?: return
        playbackRepository.reportNextVideo()
        // Popup bir daha acilip geri sayimi yeniden baslatmasin (arama yarida kesiliyordu).
        dismissedNextVideoId = video.id
        showNextVideoPopup.value = false
        streams.value = streams.value.copy(
            selectedVideoId = video.id,
            selectedEpisodeLabel = episodeDisplayLabel(
                season = video.seriesInfo?.season?.toInt(),
                episode = video.seriesInfo?.episode?.toInt(),
                title = video.title,
            ),
            releaseDateLabel = formatReleaseDate(video.released),
        )
        nextVideoJob?.cancel()
        nextVideoJob = viewModelScope.launch {
            warmUpServerInBackground()
            val last = lastPlayedOption
            var picked: StreamOption? = null
            guardLoad { withTimeoutOrNull(STREAMS_TIMEOUT_MS) {
                catalogRepository.getMetaDetailsFlowWithRetry(
                    type = item.type,
                    id = item.id,
                    videoId = video.id,
                    guessStreamPath = false,
                    retryOn = CatalogRepository.RetryOn.STREAMS,
                ).first { details ->
                    val options = catalogRepository.extractStreams(details).mapIndexed { index, coreStream ->
                        buildStreamOption(index, coreStream)
                    }
                    // Kaynak listesi yeni bolume ait olsun: "kotu kaynak, siradakine gec" ozelligi
                    // onceden bir onceki bolumun listesinden seciyordu.
                    if (streams.value.forItem?.id == item.id && streams.value.selectedVideoId == video.id) {
                        streams.value = streams.value.copy(streams = options)
                    }
                    val done = allStreamRequestsDone(details, guessStreamPath = false)
                    // Onceden ilk cevap veren eklentinin ILK kaynagi seciliyordu (rastgele kalite).
                    // Simdi: ayni eklentiden ayni kalitede, en cok seed'li kaynak; yoksa en iyi kalite.
                    val sameAddon = last?.let { l -> options.filter { it.addonTitle == l.addonTitle } }.orEmpty()
                    // Once ayni sezon paketi (ayni torrent): esler hazir, bolum cok daha hizli acilir.
                    val lastHash = (last?.core?.stream?.source as? com.stremio.core.types.resource.Stream.Source.Tramvai)
                        ?.value?.infoHash
                    val samePack = lastHash?.let { hash ->
                        options.firstOrNull {
                            (it.core.stream.source as? com.stremio.core.types.resource.Stream.Source.Tramvai)
                                ?.value?.infoHash.equals(hash, ignoreCase = true)
                        }
                    }
                    val candidate = samePack
                        ?: bestStreamFor(sameAddon, last?.quality)
                        ?: if (done) bestStreamFor(options, last?.quality) else null
                    if (candidate != null) picked = candidate
                    candidate != null || done
                }
            } }
            if (picked != null) {
                playStream(picked!!)
            } else {
                // Siradaki bolum icin kaynak bulunamadi: son karede donup kalmasin.
                android.widget.Toast.makeText(appContext, "Sıradaki bölüm için kaynak bulunamadı", android.widget.Toast.LENGTH_LONG).show()
                closePlayer()
            }
        }
    }

    /** Ayni kalite (yoksa tercih edilen kalite sirasi) ve en cok seed. */
    private val prewarmedTorrents = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /**
     * Listenin en ustundeki 2 torrenti ve 4K olmayan en iyi 2 torrenti motorda onceden acar (sadece torrent bilgisi ve eslere
     * baglanma; motor yeni torrentte dosyalari indirmeden bekletiyor, yani video verisi inmez).
     * Kullanici bunlardan birine dokundugunda ilk 10-15 sn'lik "isinma" cogunlukla bitmis oluyor.
     */
    private fun prewarmTopStreams(
        options: List<StreamOption>,
        criterion: com.stremio.mobile.data.model.StreamSortCriterion,
    ) {
        val quality = preferredQualityValue()
        val sorted = when (criterion) {
            com.stremio.mobile.data.model.StreamSortCriterion.DEFAULT -> options
            com.stremio.mobile.data.model.StreamSortCriterion.SEEDS -> options.sortedByDescending { parseSeedCount(it.seeds) }
            com.stremio.mobile.data.model.StreamSortCriterion.SIZE ->
                options.sortedByDescending { com.stremio.mobile.data.model.parseSizeBytes(it.size) }
            com.stremio.mobile.data.model.StreamSortCriterion.QUALITY -> options.sortedWith(
                compareByDescending<StreamOption> { qualityScore(it.quality, quality) }
                    .thenByDescending { parseSeedCount(it.seeds) }
            )
        }
        // Listenin ustu genelde 4K; kullanici cogu zaman daha asagidaki 1080p/720p'yi seciyor.
        // Bu yuzden: en ustteki 2 + 4K olmayan en iyi 2 (toplam en fazla 4, tekrar yok).
        val candidates = sorted.take(2) + sorted.filter { it.quality != "2160p" }.take(2)
        val urls = candidates.asSequence()
            .mapNotNull { catalogRepository.torrentUrlWithTrackers(it.core.stream) }
            .distinctBy { it.substringBefore('?') }
            .filter { prewarmedTorrents.add(it.substringBefore('?')) }
            .toList()
        if (urls.isEmpty()) return
        viewModelScope.launch {
            runCatching { ensureServerReady() }.onFailure { return@launch }
            // Hepsi ayni anda; biri yavassa digerlerini bekletmesin.
            urls.forEach { url ->
                launch(Dispatchers.IO) {
                    runCatching {
                        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
                        c.requestMethod = "HEAD"
                        c.connectTimeout = 3_000
                        c.readTimeout = 30_000
                        try { c.responseCode } finally { c.disconnect() }
                    }
                }
            }
        }
    }

    private fun bestStreamFor(options: List<StreamOption>, wantedQuality: String?): StreamOption? {
        if (options.isEmpty()) return null
        val quality = wantedQuality ?: preferredQualityValue()
        return options.maxWithOrNull(
            compareBy<StreamOption> { qualityScore(it.quality, quality) }
                .thenBy { parseSeedCount(it.seeds) }
        )
    }

    private fun preferredQualityValue(): String = preferredQuality.value

    fun attachPlayerView(view: android.view.View) = playbackRepository.attachView(view)

    fun detachPlayerView() = playbackRepository.detachView()

    fun getSubtitlePrefs(): Pair<Int, Int> = playbackRepository.getSubtitlePrefs()

    fun updateSubtitlePrefs(sizePercent: Int, offsetPercent: Int) {
        playbackRepository.updateSubtitlePrefs(sizePercent, offsetPercent)
    }

    fun getPlayerStreamState(): com.stremio.core.models.Player.StreamState? =
        playbackRepository.getPlayerStreamState()

    fun rememberAudioTrack(track: PlayerTrackOption) {
        playbackRepository.rememberAudioTrack(track)
    }

    fun rememberSubtitleTrack(track: PlayerTrackOption) {
        playbackRepository.rememberSubtitleTrack(track)
    }

    fun rememberSubtitlesDisabled() {
        playbackRepository.rememberSubtitlesDisabled()
    }

    fun rememberSubtitleStyle(style: PlayerSubtitleStyle) {
        playbackRepository.rememberSubtitleStyle(style)
    }

    fun importLocalSubtitle(uri: Uri) {
        viewModelScope.launch {
            val track = withContext(Dispatchers.IO) { copyLocalSubtitle(uri) } ?: return@launch
            playbackRepository.addLocalSubtitle(track)
        }
    }

    fun getPlayer(): com.stremio.mobile.player.Player? = playbackRepository.getPlayer()

    fun acceptIntent(intent: Intent?) {
        latestIntentUri.value = intent?.dataString
        // Eklenti ayar sayfalarindaki "Install" dugmesi stremio://.../manifest.json acar:
        // https adresine cevirip eklenti penceresini goster (kullanici "Kur"a basar).
        val data = intent?.dataString
        if (data != null && data.startsWith("stremio://", ignoreCase = true) &&
            data.substringBefore('?').endsWith("manifest.json", ignoreCase = true)
        ) {
            installAddonByUrl("https://" + data.substring("stremio://".length))
        }
    }

    fun startServer() {
        viewModelScope.launch {
            runCatching { startServerInternal() }
        }
    }

    fun stopServer() {
        viewModelScope.launch {
            serverController.stop()
        }
    }

    private var backgroundIdleJob: Job? = null

    /** Uygulama on plana geldi: arkada kapatilan motoru geri ac. */
    fun onAppForegrounded() {
        backgroundIdleJob?.cancel()
        backgroundIdleJob = null
        if (serverController.state.value is StreamingServerState.Stopped) {
            startServer()
        }
    }

    /**
     * Uygulama arka plana gecti. Motor arkada acik kalirsa baglanmaya/paylasmaya devam edip
     * sarj yer. Izleme ve indirme yoksa bir sure sonra motoru kapat.
     * - Video acik degil, indirme yok: 90 sn sonra kapanir.
     * - Video acik ama durdurulmus: 15 dk sonra oynatici kapanir (yer kaydedilir), motor kapanir.
     * - Video oynuyor ya da indirme suruyor: kapanmaz.
     */
    fun onAppBackgrounded() {
        backgroundIdleJob?.cancel()
        backgroundIdleJob = viewModelScope.launch {
            var idleMs = 0L
            var pausedMs = 0L
            while (true) {
                delay(BACKGROUND_CHECK_MS)
                val downloading = com.stremio.mobile.download.StreamDownloader.active.any { it.isRunning }
                val player = playbackRepository.getPlayer()
                val playing = player?.runtimeState?.value?.isPlaying == true
                when {
                    downloading || playing -> { idleMs = 0L; pausedMs = 0L }
                    player != null -> {
                        idleMs = 0L
                        pausedMs += BACKGROUND_CHECK_MS
                        if (pausedMs >= BACKGROUND_PAUSED_PLAYER_STOP_MS) {
                            Timber.i("Arka planda video uzun suredir durdurulmus: oynatici kapatiliyor")
                            closePlayer()
                            pausedMs = 0L
                        }
                    }
                    else -> {
                        pausedMs = 0L
                        idleMs += BACKGROUND_CHECK_MS
                        if (idleMs >= BACKGROUND_IDLE_STOP_MS &&
                            serverController.state.value !is StreamingServerState.Stopped
                        ) {
                            Timber.i("Arka planda izleme/indirme yok: torrent motoru kapatiliyor")
                            serverController.stop()
                            break
                        }
                    }
                }
            }
        }
    }

    fun checkServerWorking() {
        viewModelScope.launch {
            isPingLoading.value = true
            serverPingStatus.value = "Checking..."
            val currentState = serverController.state.value
            if (currentState is StreamingServerState.Ready) {
                val url = "${currentState.baseUrl}/heartbeat"
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val connection = URL(url).openConnection() as HttpURLConnection
                        connection.requestMethod = "GET"
                        connection.connectTimeout = 3000
                        connection.readTimeout = 3000
                        val responseCode = connection.responseCode
                        if (responseCode == 200) {
                            val text = connection.inputStream.bufferedReader().use { it.readText() }
                            text.contains("success")
                        } else {
                            false
                        }
                    } catch (e: Exception) {
                        false
                    }
                }
                if (ok) {
                    serverPingStatus.value = "Online"
                } else {
                    serverPingStatus.value = "Offline (no response)"
                }
            } else {
                serverPingStatus.value = "Server is not started"
            }
            isPingLoading.value = false
        }
    }

    fun refreshCatalogs() {
        requestedRequests.clear()
        boardRepository.loadBoard()
    }

    fun selectSection(section: MainSection) {
        selectedSection.value = section
        isDiscoverSeeAll.value = false
        if (section == MainSection.Settings) {
            fetchStreamingServerSettingsDirectly()
        }
        if (section == MainSection.Library) {
            refreshLibrary()
        }
        if (section == MainSection.Discover) {
            var req = discoverCatalogRequest.value
            if (req == null) {
                // Kesfet verisi sadece ilk giriste okunuyor; onceden her sekme degisiminde
                // tum katalog ana is parcaciginda bastan okunuyordu (sekme gecisinde takilma).
                val discover = catalogRepository.getDiscover()
                val movieType = discover.selectable.types.find { it.type.lowercase() == "movie" }
                if (movieType != null) {
                    req = movieType.request
                } else {
                    req = discover.selected?.request
                }
                if (req == null && discover.selectable.types.isNotEmpty()) {
                    req = discover.selectable.types.first().request
                }
            }
            if (req != null) {
                discoverCatalogRequest.value = req
                discoverCatalogTitle.value = "Discover"
                catalogRepository.loadDiscover(req)
            }
        }
    }

    fun search(query: String) {
        searchQuery.value = query
        searchJob?.cancel()
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            searchResults.value = CatalogShelf(title = "Search", isLoading = false)
            return
        }
        searchResults.value = CatalogShelf(title = "Search", isLoading = true)
        searchShelves.value = emptyList()
        searchJob = viewModelScope.launch {
            delay(300)
            val collector = launch {
                catalogRepository.search(trimmed)
                    .map { board -> board to boardRepository.extractBoardShelves(board).filter { it.items.isNotEmpty() } }
                    .flowOn(Dispatchers.Default)
                    .collect { (board, shelves) ->
                        val toPreload = board.catalogs
                            .flatMap { catalog -> catalog.pages.filter { it.content == null } }
                            .map { it.request.toString() }
                            .filter { it !in requestedRequests }
                        if (board.catalogs.isNotEmpty() && toPreload.isNotEmpty()) {
                            requestedRequests.addAll(toPreload)
                            catalogRepository.loadSearchRange(0, minOf(board.catalogs.size - 1, 14))
                        }
                        searchShelves.value = shelves
                        val items = shelves.flatMap { it.items }.distinctBy { "${it.type}-${it.id}" }
                        searchResults.value = CatalogShelf(
                            title = "Search",
                            items = items,
                            isLoading = false
                        )
                    }
            }
            withTimeoutOrNull(15_000) { collector.join() }
            if (searchResults.value.isLoading) {
                searchResults.value = searchResults.value.copy(
                    isLoading = false,
                    error = if (searchShelves.value.isEmpty()) "No results for \"$trimmed\"." else null,
                )
            }
            com.posthog.PostHog.capture(
                event = "Content Searched",
                properties = mapOf(
                    "query_length" to trimmed.length,
                    "has_results" to searchResults.value.items.isNotEmpty()
                )
            )
        }
    }

    fun openSearch() {
        isSearchOpen.value = true
    }

    fun clearSearch() {
        searchJob?.cancel()
        searchJob = null
        isSearchOpen.value = false
        searchQuery.value = ""
        searchResults.value = CatalogShelf(title = "Search", isLoading = false)
        searchShelves.value = emptyList()
    }

    /** Detay ekranindaki "Tekrar dene". */
    fun retryDetails() {
        val item = selectedDetails.value?.item ?: return
        catalogRepository.unloadMetaDetails()
        openDetails(item)
    }

    fun openDetails(item: CatalogItem) {
        detailsJob?.cancel()
        enrichJob?.cancel()
        enrichingId = null
        selectedDetails.value = MetaDetails(item = item, isLoading = true)
        detailsJob = viewModelScope.launch {
            // Bilgi hic gelmezse (istek takilirsa) sonsuza kadar donmesin.
            launch {
                delay(DETAILS_TIMEOUT_MS)
                val current = selectedDetails.value
                if (current != null && current.isLoading && current.item.id == item.id) {
                    selectedDetails.value = current.copy(
                        isLoading = false,
                        error = "Bilgiler yüklenemedi. İnternet bağlantını kontrol edip tekrar dene.",
                    )
                }
            }
            catalogRepository.getMetaDetailsFlowWithRetry(
                type = item.type,
                id = item.id,
                videoId = null,
                guessStreamPath = false,
                retryOn = CatalogRepository.RetryOn.META,
            )
                .collect { details ->
                    val metaItem = details.metaItem
                    if (metaItem == null) {
                        selectedDetails.value = MetaDetails(item = item, isLoading = true)
                        return@collect
                    }
                    when (val content = metaItem.content) {
                        is com.stremio.core.models.LoadableMetaItem.Content.Loading -> {
                            selectedDetails.value = MetaDetails(item = item, isLoading = true)
                        }
                        is com.stremio.core.models.LoadableMetaItem.Content.Error -> {
                            selectedDetails.value = MetaDetails(
                                item = item,
                                isLoading = false,
                                error = content.value.message,
                            )
                        }
                        is com.stremio.core.models.LoadableMetaItem.Content.Ready -> {
                            val meta = content.value
                            val imdbRating = meta.links.imdbRating() ?: item.imdbRating
                            val detailsItem = CatalogItem(
                                id = meta.id,
                                type = meta.type,
                                name = meta.name,
                                poster = meta.poster ?: item.poster,
                                background = meta.background ?: item.background,
                                releaseInfo = meta.releaseInfo ?: item.releaseInfo,
                                imdbRating = imdbRating,
                                inCinema = item.inCinema,
                                watched = meta.watched
                            )
                            val genres = meta.links.filter {
                                it.category.equals("genre", ignoreCase = true) || it.category.equals("genres", ignoreCase = true)
                            }.map { it.name }
                            val cast = meta.links.filter {
                                it.category.equals("cast", ignoreCase = true) || it.category.equals("actor", ignoreCase = true)
                            }.map { it.name }.distinct().take(8)
                            val director = meta.links.filter {
                                it.category.equals("director", ignoreCase = true) || it.category.equals("directors", ignoreCase = true)
                            }.map { it.name }.distinct().take(4)
                            val writers = meta.links.filter {
                                it.category.equals("writer", ignoreCase = true) || it.category.equals("writers", ignoreCase = true)
                            }.map { it.name }.distinct().take(4)
                            val trailer = meta.trailerStreams.firstOrNull()?.let { catalogRepository.directUrl(it) }
                            // Ayni yapim icin tekrar gelen durumda (or. izlendi isaretlenince)
                            // arka planda gelmis kadro / puanlar kaybolmasin.
                            val previous = selectedDetails.value?.takeIf { it.item.id == meta.id }

                            selectedDetails.value = MetaDetails(
                                item = detailsItem,
                                description = meta.description,
                                genres = genres,
                                cast = cast,
                                director = director.ifEmpty { previous?.director.orEmpty() },
                                runtime = meta.runtime,
                                year = meta.releaseInfo ?: detailsItem.releaseInfo,
                                trailer = trailer,
                                isLoading = false,
                                logo = meta.logo,
                                imdbRating = imdbRating,
                                writers = writers.ifEmpty { previous?.writers.orEmpty() },
                                castPeople = previous?.castPeople.orEmpty(),
                                ratings = previous?.ratings.orEmpty(),
                                progress = meta.progress?.toFloat(),
                                ratingStatus = core.ratingStatusOf(details),
                                isEnriching = previous?.isEnriching ?: false,
                            )
                            startEnrichment(
                                type = meta.type,
                                id = meta.id,
                                castNames = meta.links.filter {
                                    it.category.equals("cast", ignoreCase = true) || it.category.equals("actor", ignoreCase = true)
                                }.map { it.name }.distinct().take(20),
                                directors = director,
                                writers = writers,
                                imdbRating = imdbRating,
                            )
                        }
                        else -> {
                            selectedDetails.value = MetaDetails(item = item, isLoading = true)
                        }
                    }
                }
        }
    }

    fun closeDetails() {
        detailsJob?.cancel()
        detailsJob = null
        enrichJob?.cancel()
        enrichJob = null
        enrichingId = null
        selectedDetails.value = null
    }

    private fun updateDetailsIfSame(id: String, transform: (MetaDetails) -> MetaDetails) {
        val current = selectedDetails.value ?: return
        if (current.item.id != id) return
        selectedDetails.value = transform(current)
    }

    /**
     * Detay acildiktan sonra arka planda: fotografli oyuncu listesi (TMDB eklentisi) ve dis
     * puanlar (MDBList, anahtar varsa) paralel yuklenir. Gelmezse isimler / sadece IMDb kalir.
     */
    private fun startEnrichment(
        type: String,
        id: String,
        castNames: List<String>,
        directors: List<String>,
        writers: List<String>,
        imdbRating: String?,
    ) {
        val currentDetails = selectedDetails.value
        // Ayni yapim icin tekrar gelen durumda bastan yukleme; ama sonuc kaybolduysa
        // (arada "yukleniyor" durumu geldiyse) onbellekten aninda tekrar doldur.
        if (enrichingId == id && (enrichJob?.isActive == true || currentDetails?.castPeople?.isNotEmpty() == true)) return
        enrichingId = id
        enrichJob?.cancel()

        val fallbackPeople = castNames.map { Person(name = it, role = EnrichmentRepository.ROLE_CAST) } +
            directors.map { Person(name = it, role = EnrichmentRepository.ROLE_DIRECTOR) } +
            writers.map { Person(name = it, role = EnrichmentRepository.ROLE_WRITER) }
        val imdbOnly = imdbRating?.let {
            listOf(
                ExternalRating(
                    source = "imdb",
                    label = "IMDb",
                    value = it,
                    score = null,
                    url = if (id.startsWith("tt")) "https://www.imdb.com/title/$id/" else null,
                ),
            )
        }.orEmpty()
        updateDetailsIfSame(id) {
            it.copy(
                castPeople = it.castPeople.ifEmpty { fallbackPeople },
                ratings = it.ratings.ifEmpty { imdbOnly },
                isEnriching = true,
            )
        }

        enrichJob = viewModelScope.launch {
            val castJob = launch {
                val people = runCatching { enrichment.cast(type, id, castNames) }.getOrDefault(emptyList())
                if (people.isEmpty()) {
                    runCatching { enrichment.rememberCast(id, fallbackPeople) }
                    return@launch
                }
                // Eklenti yonetmen / senarist vermediyse Cinemeta'dakileri ekle.
                val known = people.map { it.role + "|" + it.name.lowercase(Locale.ROOT) }.toHashSet()
                val merged = people + fallbackPeople.filter {
                    it.role != EnrichmentRepository.ROLE_CAST && (it.role + "|" + it.name.lowercase(Locale.ROOT)) !in known
                }
                updateDetailsIfSame(id) { d ->
                    d.copy(
                        castPeople = merged,
                        director = d.director.ifEmpty {
                            merged.filter { it.role == EnrichmentRepository.ROLE_DIRECTOR }.map { it.name }.take(4)
                        },
                        writers = d.writers.ifEmpty {
                            merged.filter { it.role == EnrichmentRepository.ROLE_WRITER }.map { it.name }.take(4)
                        },
                    )
                }
            }
            val ratingsJob = launch {
                val external = runCatching { enrichment.ratings(type, id) }.getOrDefault(emptyList())
                if (external.isEmpty()) return@launch
                val withImdb = if (external.any { it.source == "imdb" }) external else imdbOnly + external
                updateDetailsIfSame(id) { it.copy(ratings = withImdb) }
            }
            castJob.join()
            ratingsJob.join()
            updateDetailsIfSame(id) { it.copy(isEnriching = false) }
        }
    }

    // region Kisi sayfasi --------------------------------------------------------------------

    fun openPerson(person: Person) {
        // Detay sayfasindan aciliyorsa o yapim ayni isimli kisileri ayirmak icin kullanilir.
        val source = selectedDetails.value?.item?.id?.takeIf { it.startsWith("tt") }
        openPerson(name = person.name, role = person.role, photo = person.photo, tmdbId = person.tmdbId, sourceImdbId = source)
    }

    /** Oyuncu / yonetmen sayfasini acar ve filmlerini / dizilerini yukler. */
    fun openPerson(
        name: String,
        role: String = EnrichmentRepository.ROLE_CAST,
        photo: String? = null,
        tmdbId: Int? = null,
        sourceImdbId: String? = null,
    ) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        personJob?.cancel()
        selectedPerson.value = PersonUiState(name = cleanName, role = role, photo = photo, isLoading = true)
        personJob = viewModelScope.launch {
            val works = runCatching { enrichment.personWorks(cleanName, tmdbId, sourceImdbId) }.getOrNull()
            val current = selectedPerson.value
            if (current == null || current.name != cleanName) return@launch
            if (works == null || (works.movies.isEmpty() && works.series.isEmpty())) {
                selectedPerson.value = current.copy(
                    isLoading = false,
                    works = works,
                    photo = current.photo ?: works?.photo,
                    error = "Bu kişinin yapımları bulunamadı.",
                )
                return@launch
            }
            val watchedIds = watchedIdSet()
            fun mark(list: List<CatalogItem>) = list.map { if (it.id in watchedIds) it.copy(watched = true) else it }
            selectedPerson.value = current.copy(
                isLoading = false,
                photo = works.photo ?: current.photo,
                works = works.copy(movies = mark(works.movies), series = mark(works.series)),
                error = null,
            )
        }
    }

    fun closePerson() {
        personJob?.cancel()
        personJob = null
        selectedPerson.value = null
    }

    private fun watchedIdSet(): Set<String> =
        (watchedLibrary.value.values.flatten().map { it.id } +
            library.value.items.filter { it.watched }.map { it.id }).toHashSet()

    /** "Izlediklerinin kadrosu" listesini (kitaplik + izlenenler icin) yeniden hesaplar. */
    fun loadFrequentPeople(limit: Int = 20) {
        viewModelScope.launch {
            val ids = (watchedLibrary.value.values.flatten().map { it.id } + library.value.items.map { it.id }).distinct()
            frequentPeople.value = runCatching { enrichment.frequentPeople(ids, limit) }.getOrDefault(emptyList())
        }
    }

    fun hasTmdbKey(): Boolean = enrichment.hasTmdbKey()
    fun hasMdblistKey(): Boolean = enrichment.hasMdblistKey()

    // endregion

    // region Izlendi / puan ------------------------------------------------------------------

    /** Detayi acik yapim core'da yuklu mu (kaynak listesi baska bir yapimi yuklemis olabilir). */
    private fun coreHasDetailsLoaded(): Boolean {
        val id = selectedDetails.value?.item?.id ?: return false
        return runCatching { core.getMetaDetails().selected?.metaPath?.id == id }.getOrDefault(false)
    }

    private fun toast(message: String) {
        android.widget.Toast.makeText(appContext, message, android.widget.Toast.LENGTH_SHORT).show()
    }

    /** Detaydaki yapimi tamamen izlendi / izlenmedi yapar. */
    fun markMetaWatched(watched: Boolean) {
        watchedLibraryDirty = true
        val ok = coreHasDetailsLoaded() && core.markMetaWatched(watched)
        if (ok) {
            selectedDetails.value?.let { d -> selectedDetails.value = d.copy(item = d.item.copy(watched = watched)) }
        }
        toast(
            when {
                !ok -> "İşaretlenemedi, sayfayı kapatıp tekrar aç"
                watched -> "Tamamlandı olarak işaretlendi"
                else -> "İzlenmedi olarak işaretlendi"
            },
        )
    }

    /** Detaydaki dizinin bir sezonunu izlendi / izlenmedi yapar. */
    fun markSeasonWatched(season: Int, watched: Boolean) {
        watchedLibraryDirty = true
        val ok = coreHasDetailsLoaded() && core.markSeasonWatched(season, watched)
        if (ok) {
            streams.value = streams.value.copy(
                episodes = streams.value.episodes.map {
                    if (it.season == season) it.copy(watched = watched) else it
                },
            )
        }
        toast(
            when {
                !ok -> "İşaretlenemedi, sayfayı kapatıp tekrar aç"
                watched -> "$season. sezon izlendi olarak işaretlendi"
                else -> "$season. sezon izlenmedi olarak işaretlendi"
            },
        )
    }

    /** Detaydaki yapima puan verir (LIKED = Begendim, LOVED = Bayildim; null = kaldir). */
    fun rate(status: RatingStatus?) {
        if (!core.isAuthenticated()) {
            toast("Puan vermek için hesabına giriş yapmalısın")
            return
        }
        val ok = coreHasDetailsLoaded() && core.rate(status)
        if (ok) {
            selectedDetails.value?.let { d -> selectedDetails.value = d.copy(ratingStatus = status) }
        }
        toast(
            when {
                !ok -> "Puan kaydedilemedi, sayfayı kapatıp tekrar aç"
                status == RatingStatus.LOVED -> "Bayıldım olarak kaydedildi"
                status == RatingStatus.LIKED -> "Beğendim olarak kaydedildi"
                status == RatingStatus.WATCHED -> "İzledim olarak kaydedildi"
                else -> "Puan kaldırıldı"
            },
        )
    }

    // endregion

    // region Kitaplik "Izlenenler" -----------------------------------------------------------

    /**
     * Bitmis filmleri ve dizileri yukler ([watchedLibraryState] / uiState.watchedLibrary).
     * Core'daki kitaplik alani tek oldugu icin gecici olarak "tur + izlenme" secimine gecilir,
     * sayfa sayfa okunur ve sonunda onceki secim geri yuklenir. Bu sirada normal kitaplik
     * ekrani eski haliyle kalir.
     */
    fun markWatchedLibraryDirty() {
        watchedLibraryDirty = true
    }

    fun loadWatchedLibrary() {
        if (watchedLibraryJob?.isActive == true) return
        val now = System.currentTimeMillis()
        if (!watchedLibraryDirty && watchedLibrary.value.isNotEmpty() && now - watchedLibraryLoadedAt < 60_000L) return
        watchedLibraryDirty = false
        userLibraryRequestDuringWatched = null
        watchedLibraryJob = viewModelScope.launch {
            isWatchedLibraryLoading.value = true
            val previous = runCatching { core.getLibrary().selected?.request }.getOrNull()
            suppressLibraryUpdates = true
            val result = LinkedHashMap<String, List<CatalogItem>>()
            try {
                for (type in listOf("movie", "series")) {
                    result[type] = runCatching { collectWatched(type) }
                        .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
                        .onFailure { Timber.w(it, "Izlenenler yuklenemedi: %s", type) }
                        .getOrDefault(emptyList())
                }
                watchedLibrary.value = result
                watchedLibraryLoadedAt = System.currentTimeMillis()
            } catch (e: kotlinx.coroutines.CancellationException) {
                watchedLibraryDirty = true
                throw e
            } finally {
                val restore = userLibraryRequestDuringWatched
                    ?: previous
                    ?: com.stremio.core.models.LibraryWithFilters.LibraryRequest(
                        type = null,
                        sort = com.stremio.core.models.LibraryWithFilters.Sort.LAST_WATCHED,
                        page = 1L,
                    )
                userLibraryRequestDuringWatched = null
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    runCatching { catalogRepository.loadLibrary(restore) }
                    // Ekrana once geri yuklenen secim yansisin, sonra guncellemeleri ac.
                    runCatching {
                        awaitLibrary { l ->
                            val r = l.selected?.request
                            r != null && r.type == restore.type && r.sort == restore.sort && r.page == restore.page
                        }
                    }
                    suppressLibraryUpdates = false
                    runCatching {
                        libraryWithFilters.value = core.getLibrary()
                        library.value = catalogRepository.currentLibraryShelf()
                    }
                    isWatchedLibraryLoading.value = false
                }
            }
        }
    }

    private suspend fun collectWatched(type: String): List<CatalogItem> {
        val watchedSort = com.stremio.core.models.LibraryWithFilters.Sort.WATCHED
        catalogRepository.loadLibrary(
            com.stremio.core.models.LibraryWithFilters.LibraryRequest(type = type, sort = watchedSort, page = 1L),
        )
        var page = 1L
        var lib = awaitLibrary { l ->
            val r = l.selected?.request
            r != null && r.type == type && r.sort == watchedSort && r.page == 1L
        } ?: return emptyList()
        var previousSize = 0
        while (page < WATCHED_LIBRARY_MAX_PAGES) {
            val lastPage = lib.catalog.drop(previousSize)
            // Filmlerde siralama "izlendi mi"ye gore: son sayfada izlenmis yoksa gerisi de yok.
            // Dizilerde "bitti mi" bilgisi siralamaya tam uymuyor, sonraki sayfa varsa devam.
            val keepGoing = lib.selectable.nextPage != null &&
                lastPage.isNotEmpty() &&
                (type != "movie" || lastPage.any { it.watched })
            if (!keepGoing) break
            previousSize = lib.catalog.size
            core.loadLibraryNextPage()
            val wanted = page + 1
            lib = awaitLibrary { l ->
                val r = l.selected?.request
                r != null && r.type == type && r.sort == watchedSort && r.page == wanted
            } ?: break
            page = wanted
        }
        return lib.catalog
            .filter { it.watched && it.type == type }
            .map { item ->
                CatalogItem(
                    id = item.id,
                    type = item.type,
                    name = item.name,
                    poster = item.poster,
                    background = null,
                    releaseInfo = null,
                    imdbRating = null,
                    watched = true,
                    remainingEpisodes = item.remainingEpisodes,
                )
            }
    }

    private suspend fun awaitLibrary(
        predicate: (com.stremio.core.models.LibraryWithFilters) -> Boolean,
    ): com.stremio.core.models.LibraryWithFilters? = withContext(Dispatchers.Default) {
        withTimeoutOrNull(3_000L) {
            var lib = core.getLibrary()
            while (!predicate(lib)) {
                delay(60)
                lib = core.getLibrary()
            }
            lib
        }
    }

    // endregion

    /** Postere uzun basma: kitapliga ekle/cikar ve ne oldugunu yaz. */
    fun toggleLibraryFromPoster(item: CatalogItem) {
        val inLibrary = library.value.items.any { it.id == item.id && it.type == item.type }
        toggleLibrary(item)
        android.widget.Toast.makeText(
            appContext,
            if (inLibrary) "Kitaplıktan çıkarıldı: ${item.name}" else "Kitaplığa eklendi: ${item.name}",
            android.widget.Toast.LENGTH_SHORT,
        ).show()
    }

    fun toggleLibrary(item: CatalogItem) {
        val inLibrary = library.value.items.any { it.id == item.id && it.type == item.type }
        if (inLibrary) {
            catalogRepository.removeFromLibrary(item.id)
            com.posthog.PostHog.capture(
                event = "Library Item Removed",
                properties = mapOf(
                    "item_type" to item.type,
                    "hashed_item_id" to sha256(item.id)
                )
            )
        } else {
            catalogRepository.addToLibrary(item)
            com.posthog.PostHog.capture(
                event = "Library Item Added",
                properties = mapOf(
                    "item_type" to item.type,
                    "hashed_item_id" to sha256(item.id)
                )
            )
        }
    }

    private fun observeAddons() {
        viewModelScope.launch {
            addonRepository.getAddonsFlow().collect { raw ->
                val state = addonRepository.extractAddonsUiState(raw)
                addons.value = state
                // Kurulu eklentilerin tam listesi geldiyse TMDB eklentisinin adresini hatirla.
                val allInstalled = !state.isBrowsingRemote && !state.isLoading && state.error == null &&
                    raw.selected?.request?.path?.type.isNullOrEmpty()
                if (allInstalled) {
                    _installedAddonUrls.value = state.items.map { it.transportUrl }.toSet()
                    runCatching { enrichment.updateInstalledAddons(state.items.map { it.descriptor }) }
                }
            }
        }
    }

    fun loadInstalledAddons(type: String? = null) {
        addonRepository.loadInstalledAddons(type)
    }

    /** Applies a filter taken from `state.addons.selectableTypes`/`selectableCatalogs`. */
    fun selectAddonsFilter(request: com.stremio.core.types.addon.ResourceRequest) {
        addonRepository.selectFilter(request)
    }

    fun installAddon(item: AddonItem) {
        addonRepository.installAddon(item)
        com.posthog.PostHog.capture(
            event = "Addon Installed",
            properties = mapOf(
                "addon_id" to sha256(item.id),
                "addon_name" to item.name,
                "addon_version" to (item.version ?: "unknown"),
                "official" to item.official
            )
        )
    }

    fun uninstallAddon(item: AddonItem) {
        addonRepository.uninstallAddon(item)
        com.posthog.PostHog.capture(
            event = "Addon Uninstalled",
            properties = mapOf(
                "addon_id" to sha256(item.id),
                "addon_name" to item.name,
                "addon_version" to (item.version ?: "unknown"),
                "official" to item.official
            )
        )
    }

    fun upgradeAddon(item: AddonItem) {
        addonRepository.upgradeAddon(item)
        com.posthog.PostHog.capture(
            event = "Addon Upgraded",
            properties = mapOf(
                "addon_id" to sha256(item.id),
                "addon_name" to item.name,
                "addon_version" to (item.version ?: "unknown"),
                "official" to item.official
            )
        )
    }

    fun openAddonDetails(transportUrl: String) {
        addonDetailsJob?.cancel()
        selectedAddonDetails.value = AddonDetailsUiState(transportUrl = transportUrl)
        addonDetailsJob = viewModelScope.launch {
            addonRepository.getAddonDetailsFlow(transportUrl).collect { details ->
                addonRepository.extractAddonDetailsUiState(details)?.let { selectedAddonDetails.value = it }
            }
        }
    }

    fun closeAddonDetails() {
        addonDetailsJob?.cancel()
        addonDetailsJob = null
        selectedAddonDetails.value = null
    }

    fun installAddonByUrl(rawUrl: String): Boolean {
        val url = rawUrl.trim()
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false
        val isUrl = runCatching { URL(url) }.isSuccess
        if (isUrl) {
            com.posthog.PostHog.capture(
                event = "Custom Addon Detail Opened",
                properties = mapOf(
                    "hashed_url" to sha256(url)
                )
            )
            openAddonDetails(url)
        }
        return isUrl
    }

    fun login(email: String, password: String) {
        authInFlight = true
        account.value = account.value.copy(isLoading = true, error = null)
        viewModelScope.launch {
            runCatching { authRepository.login(email, password) }.onFailure {
                authInFlight = false
                account.value = account.value.copy(isLoading = false, error = it.message ?: "Login failed")
            }
        }
    }

    fun loginWithFacebook(token: String) {
        authInFlight = true
        account.value = account.value.copy(isLoading = true, error = null)
        viewModelScope.launch {
            runCatching { authRepository.loginWithFacebook(token) }.onFailure {
                authInFlight = false
                account.value = account.value.copy(isLoading = false, error = it.message ?: "Facebook login failed")
            }
        }
    }

    fun signup(email: String, password: String, marketingConsent: Boolean) {
        authInFlight = true
        account.value = account.value.copy(isLoading = true, error = null)
        viewModelScope.launch {
            runCatching { authRepository.register(email, password, marketingConsent) }.onFailure {
                authInFlight = false
                account.value = account.value.copy(isLoading = false, error = it.message ?: "Sign up failed")
            }
        }
    }

    fun logout() {
        viewModelScope.launch { runCatching { authRepository.logout() } }
        authRepository.clearSavedSession()
        account.value = AccountUiState()
        refreshLibrary()
        com.posthog.PostHog.reset()
        com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().setUserId("")
    }

    fun clearAccountError() {
        account.value = account.value.copy(error = null)
    }

    fun setAccountError(message: String) {
        authInFlight = false
        account.value = account.value.copy(isLoading = false, error = message)
    }

    fun refreshLibrary() {
        viewModelScope.launch {
            try {
                catalogRepository.syncLibrary()
            } catch (e: Exception) {
                Timber.e(e, "Failed to sync library")
            }
        }
    }

    fun selectLibraryFilter(request: com.stremio.core.models.LibraryWithFilters.LibraryRequest) {
        if (watchedLibraryJob?.isActive == true) {
            // Izlenenler yuklemesini birak; bitiste kullanicinin yeni secimi geri yuklenir.
            userLibraryRequestDuringWatched = request
            watchedLibraryJob?.cancel()
            return
        }
        viewModelScope.launch {
            try {
                catalogRepository.loadLibrary(request)
            } catch (e: Exception) {
                Timber.e(e, "Failed to load library request")
            }
        }
    }

    private fun genreOptionFor(
        discover: com.stremio.core.models.CatalogWithFilters,
        type: String,
        genre: String,
    ): com.stremio.core.models.CatalogWithFilters.SelectableExtraOption? {
        if (!discover.selected?.request?.path?.type.equals(type, ignoreCase = true)) return null
        return discover.selectable.extra
            .firstOrNull { it.name.equals("genre", ignoreCase = true) }
            ?.options
            ?.firstOrNull { opt -> opt.value?.let { com.stremio.mobile.presentation.screens.genreMatches(it, genre) } == true }
    }

    /** Tur bulunamadi: bekleyen secimi birak, yukleniyor durumunu kapat, kullaniciya soyle. */
    private fun failPendingGenre() {
        pendingDiscoverGenre = null
        discoverCatalog.value = discoverCatalog.value.copy(isLoading = false)
        toast("Bu tür bu katalogda yok")
    }

    /** Bekleyen tur secimini uygular ya da bir adim daha (tur -> "top" katalog) dener. */
    private fun resolvePendingGenre(
        discover: com.stremio.core.models.CatalogWithFilters,
        pending: Pair<String, String>,
    ) {
        val (type, genre) = pending
        val option = genreOptionFor(discover, type, genre)
        if (option != null) {
            pendingDiscoverGenre = null
            if (!option.selected) applyDiscoverRequest(option.request)
            return
        }
        val selected = discover.selected?.request ?: return
        if (!selected.path.type.equals(type, ignoreCase = true)) return // tur katalogu daha yuklenmedi
        val top = discover.selectable.catalogs.firstOrNull {
            it.request.path.id == "top" && it.request.path.type.equals(type, ignoreCase = true)
        }
        if (top != null && selected.path.id != "top" && top.request != selected) {
            applyDiscoverRequest(top.request)
        } else {
            failPendingGenre() // bu turde boyle bir tur yok; katalog oldugu gibi kalsin
        }
    }

    /** Detaydaki tur etiketine dokununca: detayi kapat, Kesfet'te o turun yapimlarini goster. */
    fun openDiscoverGenre(type: String, genre: String) {
        if (genre.isBlank()) return
        closeDetails()
        clearSearch()
        val itemType = if (type.equals("series", true)) "series" else "movie"
        selectedSection.value = MainSection.Discover
        isDiscoverSeeAll.value = false
        val discover = runCatching { catalogRepository.getDiscover() }.getOrNull()
        if (discover == null) {
            pendingDiscoverGenre = itemType to genre
            return
        }
        val direct = genreOptionFor(discover, itemType, genre)
        if (direct != null) {
            pendingDiscoverGenre = null
            discoverCatalogTitle.value = "Discover"
            applyDiscoverRequest(direct.request)
            return
        }
        val sameType = discover.selected?.request?.path?.type.equals(itemType, ignoreCase = true)
        val next = if (sameType) {
            discover.selectable.catalogs.firstOrNull { it.request.path.id == "top" }?.request
        } else {
            discover.selectable.types.firstOrNull { it.type.equals(itemType, ignoreCase = true) }?.request
        }
        if (next == null || next == discover.selected?.request) {
            failPendingGenre()
            return
        }
        pendingDiscoverGenre = itemType to genre
        discoverCatalogTitle.value = "Discover"
        applyDiscoverRequest(next)
    }

    /** Kullanici bir filtre secti: bekleyen "detaydan tur" secimi iptal. */
    fun selectDiscoverFilter(request: com.stremio.core.types.addon.ResourceRequest) {
        pendingDiscoverGenre = null
        applyDiscoverRequest(request)
    }

    private fun applyDiscoverRequest(request: com.stremio.core.types.addon.ResourceRequest) {
        discoverCatalogRequest.value = request
        discoverCatalog.value = discoverCatalog.value.copy(isLoading = true, seeAllRequest = request)
        viewModelScope.launch {
            try {
                catalogRepository.loadDiscover(request)
            } catch (e: Exception) {
                Timber.e(e, "Failed to load discover request")
            }
        }
    }

    /**
     * Su an oynayan videonun eklenti altyazilari, eklentinin verdigi sirayla. Eklenti bunlari
     * oynayan dosyanin adina/boyutuna gore siralar; oynaticidan indirirken bunlar kaydedilir.
     */
    private val playbackAddonSubtitles = mutableListOf<ExternalSubtitle>()

    private fun observeAddonSubtitlesForPlayback() {
        subtitleObserverJob?.cancel()
        val seen = mutableSetOf<String>()
        val pending = mutableListOf<ExternalSubtitle>()
        synchronized(playbackAddonSubtitles) { playbackAddonSubtitles.clear() }
        subtitleObserverJob = viewModelScope.launch {
            // Altyazilar eklentilerden parca parca geliyor. Her parca oynaticiyi
            // yeniden yukluyordu; acilisi yavaslatiyordu. Gelenleri biriktirip
            // akis durulunca tek seferde ekliyoruz.
            // Not: oynatici durumu her saniye guncelleniyor; zamanlayiciyi sadece
            // YENI altyazi geldiginde yeniden kuruyoruz, yoksa hic tetiklenmez.
            var flushJob: kotlinx.coroutines.Job? = null
            playbackRepository.playerFlow().collect { player ->
                if (nextVideo.value == null) {
                    player.nextVideo?.let { nextVideo.value = it }
                }
                val newTracks = playbackRepository.extractAddonSubtitles(player)
                    .filter { seen.add(it.id) }
                if (newTracks.isEmpty()) return@collect
                synchronized(playbackAddonSubtitles) { playbackAddonSubtitles.addAll(newTracks) }
                pending.addAll(newTracks)
                flushJob?.cancel()
                flushJob = launch {
                    kotlinx.coroutines.delay(2_500)
                    val batch = pending.toList()
                    pending.clear()
                    if (batch.isNotEmpty()) {
                        playbackRepository.addExternalSubtitleTracks(batch)
                    }
                }
            }
        }
    }

    private fun copyLocalSubtitle(uri: Uri): ExternalSubtitle? {
        val displayName = queryDisplayName(uri) ?: "subtitle-${System.currentTimeMillis()}.srt"
        val safeName = displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val outDir = File(appContext.cacheDir, "local-subtitles").apply { mkdirs() }
        val outFile = File(outDir, "${System.currentTimeMillis()}-$safeName")
        appContext.contentResolver.openInputStream(uri)?.use { input ->
            outFile.outputStream().use { output -> input.copyTo(output) }
        } ?: return null

        return ExternalSubtitle(
            id = "local:${outFile.name}",
            lang = LanguageCatalog.LOCAL_SUBTITLES_LANGUAGE,
            url = Uri.fromFile(outFile).toString(),
            label = displayName,
            source = "Local",
            origin = "LOCAL",
            embedded = false,
            local = true,
        )
    }

    private fun queryDisplayName(uri: Uri): String? {
        return appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)
                } else {
                    null
                }
            }
    }

    private fun sha256(input: String): String {
        val bytes = input.lowercase().trim().toByteArray(Charsets.UTF_8)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private companion object {
        /** Kaynak listesi en fazla bu kadar bekler; sonra "Tekrar dene" cikar. */
        const val STREAMS_TIMEOUT_MS = 25_000L
        /** Bolum listesi (dizi bilgisi) en fazla bu kadar bekler. */
        const val EPISODES_TIMEOUT_MS = 20_000L
        /** Detay ekrani en fazla bu kadar bekler. */
        const val DETAILS_TIMEOUT_MS = 15_000L
        const val WATCHED_LIBRARY_MAX_PAGES = 10L
        /** Oynatmadan once torrent motoru en fazla bu kadar beklenir. */
        const val SERVER_START_TIMEOUT_MS = 20_000L
        /** Bu kadari izlenmis bolum "bitti" sayilir; devam et sonrakine gecer. */
        private const val CONTINUE_FINISHED_PROGRESS = 0.9f
        private const val BACKGROUND_CHECK_MS = 15_000L
        private const val BACKGROUND_IDLE_STOP_MS = 90_000L
        private const val BACKGROUND_PAUSED_PLAYER_STOP_MS = 15 * 60_000L
    }
}
