package com.stremio.mobile.data.repository

import com.stremio.mobile.core.StremioCore
import com.stremio.mobile.core.extensions.optNullableString
import com.stremio.mobile.core.extensions.use
import com.stremio.mobile.data.model.CatalogItem
import com.stremio.mobile.data.model.CatalogShelf
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.takeWhile
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

class CatalogRepository(private val core: StremioCore) {

    fun getDiscoverFlow(): Flow<com.stremio.core.models.CatalogWithFilters> = core.discover()

    fun getLibraryFlow(): Flow<com.stremio.core.models.LibraryWithFilters> = core.library()

    fun getLibraryShelfFlow(): Flow<CatalogShelf> {
        return core.library().map { libraryWithFilters -> libraryShelfOf(libraryWithFilters) }
    }

    /** Su anki core kitaplik durumu (ekrandaki kitaplik listesini elle tazelemek icin). */
    fun currentLibraryShelf(): CatalogShelf = libraryShelfOf(core.getLibrary())

    private fun libraryShelfOf(libraryWithFilters: com.stremio.core.models.LibraryWithFilters): CatalogShelf {
        return run {
            val catalogItems = libraryWithFilters.catalog.map { item ->
                CatalogItem(
                    id = item.id,
                    type = item.type,
                    name = item.name,
                    poster = item.poster,
                    background = null,
                    releaseInfo = null,
                    imdbRating = null,
                    watched = item.watched,
                    remainingEpisodes = item.remainingEpisodes
                )
            }
            CatalogShelf(
                title = "Library",
                items = catalogItems,
                isLoading = false
            )
        }
    }

    fun getDiscover(): com.stremio.core.models.CatalogWithFilters = core.getDiscover()

    fun loadDiscover(request: com.stremio.core.types.addon.ResourceRequest) {
        core.loadDiscover(request)
    }

    fun loadLibrary(request: com.stremio.core.models.LibraryWithFilters.LibraryRequest) {
        core.loadLibrary(request)
    }

    suspend fun syncLibrary() {
        core.syncLibrary()
    }

    fun addToLibrary(item: CatalogItem) {
        core.addToLibrary(item)
    }

    fun removeFromLibrary(id: String) {
        core.removeFromLibrary(id)
    }

    fun search(query: String): Flow<com.stremio.core.models.CatalogsWithExtra> {
        return core.search(query)
    }

    fun loadSearchRange(start: Int, end: Int) {
        core.loadSearchRange(start, end)
    }

    /** Tekrar denemede hangi hataya bakilacak. */
    enum class RetryOn {
        /** Detay ekrani / bolum listesi: dizi-film bilgisi (cinemeta) gelmezse. */
        META,
        /** Kaynak listesi: HICBIR eklentiden kaynak gelemezse. */
        STREAMS,
    }

    /**
     * getMetaDetailsFlow ile ayni, ama baglanti hatasinda ("Failed to fetch", zaman asimi)
     * kendisi tekrar dener: 1.5 sn bekleyip en fazla [maxRetries] kez.
     *
     * Detay ekrani ve kaynak listesi core'da AYNI alani (META_DETAILS) paylasiyor. Bu yuzden
     * her akis sadece kendi sectigi seyin hatasina bakiyor; alan baska bir ekranin secimine
     * gecmisse (or. kaynak listesi acildi) o hatayi kendi hatasi sanip yeniden yuklemiyor.
     * Onceki surumde detay ekrani kaynak hatasini gorup kendi secimini yukleyebiliyor,
     * kaynak listesi de sonsuza kadar "Finding streams" ekraninda kalabiliyordu.
     */
    fun getMetaDetailsFlowWithRetry(
        type: String,
        id: String,
        videoId: String?,
        guessStreamPath: Boolean,
        retryOn: RetryOn,
        maxRetries: Int = 2,
    ): Flow<com.stremio.core.models.MetaDetails> = kotlinx.coroutines.flow.flow {
        // Core ayni secim icin onceki istegi yeniden kullaniyor: yarida kalmis (sonsuza kadar
        // "Loading") ya da hata vermis istek, ekrandan cikip girince de oyle kaliyordu.
        // Boyle bir durumda once bosaltip istegi bastan gonderiyoruz; sorunsuz yuklenmis
        // olan ise oldugu gibi (aninda) kullaniliyor.
        val stale = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching { needsFreshLoad(core.getMetaDetails(), id, videoId, guessStreamPath, retryOn) }.getOrDefault(false)
        }
        if (stale) core.unloadMetaDetails()

        var attempt = 0
        while (true) {
            var retry = false
            emitAll(
                getMetaDetailsFlow(type, id, videoId, guessStreamPath)
                    .takeWhile { details ->
                        val failed = attempt < maxRetries &&
                            isOurSelection(details, id, videoId, guessStreamPath) &&
                            isNetworkFailure(details, retryOn)
                        if (failed) retry = true
                        !failed
                    }
            )
            if (!retry) break
            attempt++
            // Ayni secimle tekrar Load edince core basarisiz istegi yeniden gondermiyor;
            // once bosaltip sonra (akisi yeniden baslatarak) tekrar yukluyoruz.
            core.unloadMetaDetails()
            kotlinx.coroutines.delay(1_500)
        }
    }

    /** Core'u bosaltir; ardindan acilan akis ayni secimi bastan (yeniden istekle) yukler. */
    fun unloadMetaDetails() = core.unloadMetaDetails()

    private fun needsFreshLoad(
        details: com.stremio.core.models.MetaDetails,
        id: String,
        videoId: String?,
        guessStreamPath: Boolean,
        retryOn: RetryOn,
    ): Boolean {
        if (!isOurSelection(details, id, videoId, guessStreamPath)) return false
        return when (retryOn) {
            RetryOn.META -> {
                val meta = details.metaItem?.content
                meta is com.stremio.core.models.LoadableMetaItem.Content.Error ||
                    meta is com.stremio.core.models.LoadableMetaItem.Content.Loading
            }
            RetryOn.STREAMS -> details.streams.any {
                // "EmptyContent" = eklenti cevap verdi ama kaynak yok; bu bir hata degil.
                isRealStreamError(it) ||
                    it.content is com.stremio.core.models.LoadableStreams.Content.Loading
            }
        }
    }

    private fun isOurSelection(
        details: com.stremio.core.models.MetaDetails,
        id: String,
        videoId: String?,
        guessStreamPath: Boolean,
    ): Boolean {
        val selected = details.selected ?: return false
        if (selected.metaPath.id != id) return false
        if (videoId != null) return selected.streamPath?.id == videoId
        // Detay ekrani (kaynak istemeden) ile film kaynak listesi (tahmini kaynak) ayni filmi
        // secebiliyor; birinin hatasini digeri kendi hatasi sanip yeniden yuklemesin.
        if (selected.guessStreamPath != guessStreamPath) return false
        if (!guessStreamPath && selected.streamPath != null) return false
        return true
    }

    /** Gercek hata mi? Eklentinin "bu icerik icin kaynak yok" cevabi (EmptyContent) sayilmiyor. */
    fun isRealStreamError(loadable: com.stremio.core.models.LoadableStreams): Boolean {
        val content = loadable.content as? com.stremio.core.models.LoadableStreams.Content.Error ?: return false
        return content.value.message != "EmptyContent"
    }

    private fun isNetworkFailure(details: com.stremio.core.models.MetaDetails, retryOn: RetryOn): Boolean {
        fun looksLikeNetwork(msg: String?) = msg != null && (
            msg.contains("fetch", ignoreCase = true) ||
                msg.contains("timed out", ignoreCase = true) ||
                msg.contains("timeout", ignoreCase = true) ||
                msg.contains("error sending request", ignoreCase = true)
            )

        return when (retryOn) {
            RetryOn.META -> {
                val meta = details.metaItem?.content
                meta is com.stremio.core.models.LoadableMetaItem.Content.Error && looksLikeNetwork(meta.value.message)
            }
            RetryOn.STREAMS -> {
                val streams = details.streams
                streams.isNotEmpty() &&
                    streams.all { it.content is com.stremio.core.models.LoadableStreams.Content.Error } &&
                    streams.any {
                        looksLikeNetwork((it.content as com.stremio.core.models.LoadableStreams.Content.Error).value.message)
                    }
            }
        }
    }

    fun getMetaDetailsFlow(
        type: String,
        id: String,
        videoId: String?,
        guessStreamPath: Boolean
    ): Flow<com.stremio.core.models.MetaDetails> {
        return core.metaDetails(type = type, id = id, videoId = videoId, guessStreamPath = guessStreamPath)
    }

    fun extractVideos(details: com.stremio.core.models.MetaDetails) = core.extractVideos(details)

    fun extractStreams(details: com.stremio.core.models.MetaDetails) = core.extractStreams(details)

    fun directUrl(stream: com.stremio.core.types.resource.Stream): String? = core.directUrl(stream)

    fun torrentUrlWithTrackers(stream: com.stremio.core.types.resource.Stream): String? =
        core.torrentUrlWithTrackers(stream)

    fun extractDiscoverItems(discover: com.stremio.core.models.CatalogWithFilters): List<CatalogItem> {
        return discover.catalog.pages.flatMap { page ->
            val content = page.content
            if (content is com.stremio.core.models.LoadablePage.Content.Ready) {
                content.value.metaItems.map { item ->
                    CatalogItem(
                        id = item.id,
                        type = item.type,
                        name = item.name,
                        poster = item.poster,
                        background = item.background,
                        releaseInfo = item.releaseInfo,
                        imdbRating = item.links.imdbRating(),
                        inCinema = item.inCinema,
                        watched = item.watched
                    )
                }
            } else {
                emptyList()
            }
        }
    }

    fun fetchCatalog(endpoint: String): List<CatalogItem> {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/json")
        }

        return connection.use {
            val body = it.inputStream.bufferedReader().use { reader -> reader.readText() }
            val metas = JSONObject(body).getJSONArray("metas")
            buildList {
                for (index in 0 until metas.length()) {
                    val meta = metas.getJSONObject(index)
                    add(
                        CatalogItem(
                            id = meta.optString("id", meta.optString("imdb_id")),
                            type = meta.optString("type"),
                            name = meta.optString("name"),
                            poster = meta.optNullableString("poster"),
                            background = meta.optNullableString("background"),
                            releaseInfo = meta.optNullableString("releaseInfo"),
                            imdbRating = meta.optNullableString("imdbRating"),
                            inCinema = meta.optBoolean("inCinema", false),
                        ),
                    )
                }
            }
        }
    }

}
