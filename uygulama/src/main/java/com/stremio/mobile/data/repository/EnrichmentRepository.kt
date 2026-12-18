package com.stremio.mobile.data.repository

import android.content.Context
import com.stremio.mobile.data.ApiKeysStore
import com.stremio.mobile.data.model.CatalogItem
import com.stremio.mobile.data.model.ExternalRating
import com.stremio.mobile.data.model.Person
import com.stremio.mobile.data.model.PersonWorks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * Detay / kisi sayfalari icin ek bilgiler: fotografli oyuncu listesi, dis puanlar (MDBList),
 * kisi filmografisi (TMDB). Hepsi istege bagli: hata olursa bos doner, asla hata firlatmaz.
 *
 * Kaynaklar:
 *  - Oyuncu fotograflari: kurulu (ya da varsayilan) TMDB Stremio eklentisi, anahtarsiz.
 *  - Puanlar: MDBList (kullanici anahtar girerse; gunde 1000 istek).
 *  - Filmografi: TMDB API (anahtar varsa), yoksa TMDB eklentisinin arama katalogu, o da
 *    olmazsa Cinemeta aramasi (yaklasik sonuc).
 *
 * Onbellek: bellekte 200 kayit (LRU) + diskte cacheDir/enrich/{anahtar}.json.
 */
class EnrichmentRepository(context: Context) {
    private val appContext = context.applicationContext
    private val diskDir = File(appContext.cacheDir, "enrich")
    private val castIndexFile = File(appContext.filesDir, "cast_index.json")

    private val memoryLock = Any()
    private val memory = object : LinkedHashMap<String, CacheEntry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean = size > MEMORY_LIMIT
    }

    /** Bu oturumda kurulu eklentilerden bulunan TMDB eklentisi adresi (null = kurulu degil / henuz bilinmiyor). */
    @Volatile private var installedTmdbBase: String? = null
    /** Kurulu eklenti listesi en az bir kez okundu mu. */
    @Volatile private var addonsKnown = false

    @Volatile private var mdblistBlockedUntilMs: Long = -1L

    /**
     * Kaynaklar paralel sorgulanir; HttpURLConnection iptal edilemedigi icin istekler bu
     * ayri kapsamda calisir: en iyi sonuc gelince beklemeden donulur, gerisi arkada biter.
     */
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private suspend fun <T> Deferred<T>.awaitUntil(deadline: Long): T? {
        if (isCompleted) return runCatching { await() }.getOrNull()
        val left = (deadline - System.currentTimeMillis()).coerceAtLeast(1L)
        return withTimeoutOrNull(left) { runCatching { await() }.getOrNull() }
    }
    /** Engelin (429) hangi anahtar icin oldugu; anahtar degisince engel sifirlanir. */
    @Volatile private var mdblistBlockKey: String? = null

    private data class CacheEntry(val savedAt: Long, val json: String)
    private data class HttpResult(val code: Int, val body: String?)

    // region TMDB eklentisi adresi --------------------------------------------------------------

    /**
     * Kurulu eklentiler degisince cagrilir. "tmdb.search" katalogu olan eklentinin adresini
     * (sonundaki /manifest.json olmadan) hatirlar.
     */
    fun updateInstalledAddons(descriptors: List<com.stremio.core.types.addon.AddonDescriptor>) {
        val match = descriptors.firstOrNull { d ->
            d.manifest.catalogs.any { it.id == TMDB_SEARCH_CATALOG }
        } ?: descriptors.firstOrNull { d ->
            d.manifest.id.contains("tmdb", ignoreCase = true) &&
                d.manifest.catalogs.any { it.id.startsWith("tmdb.") }
        }
        val base = match?.transportUrl?.let { baseOf(it) }
        installedTmdbBase = base
        addonsKnown = true
        runCatching { ApiKeysStore.tmdbAddonBase = base }
    }

    /** Kurulu bir TMDB eklentisi var mi (tmdb:… kimlikli yapimlar acilabilir mi). */
    fun hasInstalledTmdbAddon(): Boolean =
        installedTmdbBase != null || (!addonsKnown && runCatching { ApiKeysStore.tmdbAddonBase }.getOrNull() != null)

    /** Kurulu TMDB eklentisinin temel adresi; kurulu degilse null (varsayilan sunucu kullanilmaz). */
    fun tmdbAddonBase(): String? {
        installedTmdbBase?.let { return it }
        if (!addonsKnown) return runCatching { ApiKeysStore.tmdbAddonBase }.getOrNull()
        return null
    }

    private fun baseOf(transportUrl: String): String =
        transportUrl.trim().removeSuffix("/").removeSuffix("/manifest.json").removeSuffix("/")

    // endregion

    // region Oyuncular ----------------------------------------------------------------------------

    /**
     * Fotografli oyuncu listesi + yonetmen / senarist (role = "cast" / "director" / "writer").
     * Kaynaklar paralel: Wikidata (anahtarsiz, fotograf + daha uzun kadro) ve kuruluysa TMDB
     * eklentisi. [knownNames] (Cinemeta sirasi) once gelir. Hicbir kaynak cevap vermezse bos.
     */
    suspend fun cast(type: String, imdbId: String, knownNames: List<String> = emptyList()): List<Person> = withContext(Dispatchers.IO) {
        if (!imdbId.startsWith("tt") && !imdbId.startsWith("tmdb:")) return@withContext emptyList()
        val key = "cast2_${type}_$imdbId"
        getCached(key, CAST_TTL_MS)?.let { cached ->
            return@withContext runCatching { parsePeople(JSONArray(cached)) }.getOrDefault(emptyList())
        }
        val deadline = System.currentTimeMillis() + SOURCE_WAIT_MS
        val addonBase = tmdbAddonBase()
        val addonD = addonBase?.let { base ->
            ioScope.async {
                runCatching { fetchAddonCredits(base, type, imdbId) }
                    .onFailure { Timber.w(it, "Eklentiden oyuncu listesi alinamadi") }.getOrNull()
            }
        }
        val wikiD = if (imdbId.startsWith("tt")) {
            ioScope.async {
                runCatching { wikidataCast(imdbId) }
                    .onFailure { Timber.w(it, "Wikidata oyuncu listesi alinamadi") }.getOrNull()
            }
        } else null
        val addon = addonD?.awaitUntil(deadline)
        val wiki = wikiD?.awaitUntil(deadline)
        if (addon == null && wiki == null) return@withContext emptyList()
        val people = mergeCast(knownNames, addon.orEmpty(), wiki.orEmpty())
        putCached(key, peopleToJson(people).toString())
        if (people.isNotEmpty()) rememberCastInternal(imdbId, people)
        people
    }

    private fun fetchAddonCredits(base: String, type: String, imdbId: String): List<Person>? {
        val res = httpGet("$base/meta/$type/${encPath(imdbId)}.json")
        if (res.code !in 200..299 || res.body == null) return null
        val meta = JSONObject(res.body).optJSONObject("meta") ?: return null
        return parseAddonCredits(meta)
    }

    /** Eklenti (karakter adlari, sira) > Cinemeta isimleri > Wikidata; fotograflar ortak. */
    private fun mergeCast(knownNames: List<String>, addon: List<Person>, wiki: List<Person>): List<Person> {
        fun k(name: String) = name.trim().lowercase(Locale.ROOT)
        val photoByName = HashMap<String, String>()
        (addon + wiki).forEach { p -> if (p.photo != null && k(p.name) !in photoByName) photoByName[k(p.name)] = p.photo }

        val addonCast = addon.filter { it.role == ROLE_CAST }
        val wikiCast = wiki.filter { it.role == ROLE_CAST }
        val cast = LinkedHashMap<String, Person>()
        if (addonCast.isNotEmpty()) {
            addonCast.forEach { p -> cast.getOrPut(k(p.name)) { p.copy(photo = p.photo ?: photoByName[k(p.name)]) } }
        } else {
            knownNames.forEach { n ->
                if (n.isNotBlank()) cast.getOrPut(k(n)) { Person(name = n.trim(), photo = photoByName[k(n)], role = ROLE_CAST) }
            }
            wikiCast.forEach { p -> if (cast.size < CAST_MAX) cast.getOrPut(k(p.name)) { p } }
        }
        val directors = LinkedHashMap<String, Person>()
        (addon + wiki).filter { it.role == ROLE_DIRECTOR }.forEach { p ->
            directors.getOrPut(k(p.name)) { p.copy(photo = p.photo ?: photoByName[k(p.name)]) }
        }
        val writers = addon.filter { it.role == ROLE_WRITER }.distinctBy { k(it.name) }
        return cast.values.take(if (addonCast.isNotEmpty()) 25 else CAST_MAX) + directors.values.take(4) + writers.take(4)
    }

    /** Wikidata: yapimin oyunculari (P161) ve yonetmenleri (P57), fotograflariyla. */
    private fun wikidataCast(imdbId: String): List<Person>? {
        val q = "SELECT ?p ?nm ?img ?r ?n WHERE{?x wdt:P345 \"${sparqlEscape(imdbId)}\"." +
            "{?x wdt:P161 ?p.BIND(1 AS ?r)}UNION{?x wdt:P57 ?p.BIND(2 AS ?r)}" +
            "?p wikibase:sitelinks ?n.OPTIONAL{?p wdt:P18 ?img}" +
            "OPTIONAL{?p rdfs:label ?nen.FILTER(lang(?nen)=\"en\")}" +
            "OPTIONAL{?p rdfs:label ?ntr.FILTER(lang(?ntr)=\"tr\")}" +
            "BIND(COALESCE(?nen,?ntr) AS ?nm)}"
        val rows = sparql(q) ?: return null
        data class Acc(val qid: String, val name: String, var photo: String?, val role: String, val links: Int)
        val byPerson = LinkedHashMap<String, Acc>()
        rows.forEach { r ->
            val qid = r["p"] ?: return@forEach
            val name = r["nm"]?.takeIf { it.isNotBlank() && !QID_REGEX.matches(it) } ?: return@forEach
            val role = if (r["r"] == "2") ROLE_DIRECTOR else ROLE_CAST
            val key = "$role|$qid"
            val acc = byPerson.getOrPut(key) { Acc(qid, name, null, role, r["n"]?.toIntOrNull() ?: 0) }
            if (acc.photo == null) acc.photo = commonsThumb(r["img"], 200)
        }
        return byPerson.values
            .sortedByDescending { it.links }
            .map { Person(name = it.name, photo = it.photo, role = it.role) }
    }

    private fun parseAddonCredits(meta: JSONObject): List<Person> {
        val out = mutableListOf<Person>()
        val castArr = meta.optJSONObject("app_extras")?.optJSONArray("cast")
        if (castArr != null) {
            for (i in 0 until castArr.length()) {
                val o = castArr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) continue
                out += Person(
                    name = name,
                    character = o.str("character"),
                    photo = o.str("photo"),
                    role = ROLE_CAST,
                )
            }
        }
        stringsOf(meta, "director").forEach { out += Person(name = it, role = ROLE_DIRECTOR) }
        stringsOf(meta, "writer").forEach { out += Person(name = it, role = ROLE_WRITER) }
        // Bazi surumler sadece links veriyor.
        if (out.none { it.role == ROLE_DIRECTOR } || out.none { it.role == ROLE_WRITER }) {
            val links = meta.optJSONArray("links")
            if (links != null) {
                val hasDir = out.any { it.role == ROLE_DIRECTOR }
                val hasWriter = out.any { it.role == ROLE_WRITER }
                for (i in 0 until links.length()) {
                    val l = links.optJSONObject(i) ?: continue
                    val name = l.optString("name").trim()
                    if (name.isEmpty()) continue
                    when (l.optString("category").lowercase(Locale.ROOT)) {
                        "directors", "director" -> if (!hasDir) out += Person(name = name, role = ROLE_DIRECTOR)
                        "writers", "writer" -> if (!hasWriter) out += Person(name = name, role = ROLE_WRITER)
                    }
                }
            }
        }
        return out.distinctBy { it.role + "|" + it.name.lowercase(Locale.ROOT) }
    }

    private fun stringsOf(obj: JSONObject, name: String): List<String> {
        val arr = obj.optJSONArray(name)
        if (arr != null) {
            return (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf { s -> s.isNotEmpty() && s != "null" } }
        }
        val single = obj.str(name) ?: return emptyList()
        return single.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    // endregion

    // region Puanlar ------------------------------------------------------------------------------

    /** MDBList anahtari girilmis mi. */
    fun hasMdblistKey(): Boolean = ApiKeysStore.mdblistKey.isNotBlank()

    /**
     * IMDb, Rotten Tomatoes, Metacritic, Letterboxd, TMDB, Trakt puanlari (MDBList).
     * Anahtar yoksa, limit dolduysa ya da hata olursa bos liste.
     */
    suspend fun ratings(type: String, imdbId: String): List<ExternalRating> = withContext(Dispatchers.IO) {
        val apiKey = ApiKeysStore.mdblistKey
        if (apiKey.isBlank() || !imdbId.startsWith("tt")) return@withContext emptyList()
        val key = "ratings_${type}_$imdbId"
        getCached(key, RATINGS_TTL_MS)?.let { cached ->
            return@withContext runCatching { parseRatingsCache(JSONArray(cached)) }.getOrDefault(emptyList())
        }
        val now = System.currentTimeMillis()
        if (mdblistBlockKey != null && mdblistBlockKey != apiKey) {
            // Yeni anahtar: eski "gunluk limit doldu" engeli gecersiz (ApiKeysStore kaydi da siler).
            mdblistBlockedUntilMs = -1L
            runCatching { ApiKeysStore.mdblistBlockedUntil = 0L }
        }
        mdblistBlockKey = apiKey
        if (mdblistBlockedUntilMs < 0) mdblistBlockedUntilMs = runCatching { ApiKeysStore.mdblistBlockedUntil }.getOrDefault(0L)
        if (now < mdblistBlockedUntilMs) return@withContext emptyList()

        val mediaType = if (type == "series") "show" else "movie"
        val result = runCatching {
            val res = httpGet("https://api.mdblist.com/imdb/$mediaType/${encPath(imdbId)}?apikey=${enc(apiKey)}")
            when {
                res.code == 429 -> {
                    val until = nextUtcMidnight(now)
                    mdblistBlockedUntilMs = until
                    runCatching { ApiKeysStore.mdblistBlockedUntil = until }
                    null
                }
                res.code !in 200..299 || res.body == null -> null
                else -> parseMdblist(JSONObject(res.body ?: "{}"), type, imdbId)
            }
        }.onFailure { Timber.w(it, "Puanlar alinamadi") }.getOrNull() ?: return@withContext emptyList()
        putCached(key, ratingsToJson(result).toString())
        result
    }

    private fun parseMdblist(root: JSONObject, type: String, imdbId: String): List<ExternalRating> {
        val arr = root.optJSONArray("ratings") ?: return emptyList()
        val ids = root.optJSONObject("ids")
        val bySource = HashMap<String, ExternalRating>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val source = o.optString("source").lowercase(Locale.ROOT)
            val label = RATING_LABELS[source] ?: continue
            if (o.isNull("value")) continue
            val v = o.optDouble("value", Double.NaN)
            if (v.isNaN() || v <= 0.0) continue
            val score = if (o.has("score") && !o.isNull("score")) {
                o.optDouble("score", Double.NaN).takeIf { !it.isNaN() }?.roundToInt()
            } else null
            val value = formatRating(source, v)
            val url = ratingUrl(source, o.str("url"), type, imdbId, ids)
            bySource[source] = ExternalRating(source = source, label = label, value = value, score = score, url = url)
        }
        return RATING_ORDER.mapNotNull { bySource[it] }
    }

    private fun formatRating(source: String, v: Double): String = when (source) {
        "imdb", "letterboxd" -> String.format(Locale.US, "%.1f", v)
        "tomatoes", "popcorn" -> "${v.roundToInt()}%"
        "metacritic" -> "${v.roundToInt()}"
        else -> if (v > 10.0) "${v.roundToInt()}%" else String.format(Locale.US, "%.1f", v)
    }

    private fun ratingUrl(source: String, raw: String?, type: String, imdbId: String, ids: JSONObject?): String? {
        if (raw != null && raw.startsWith("http")) return raw
        val path = raw?.let { if (it.startsWith("/")) it else "/$it" }
        return when (source) {
            "imdb" -> "https://www.imdb.com/title/$imdbId/"
            "tomatoes", "popcorn" -> path?.let { "https://www.rottentomatoes.com$it" }
            "metacritic" -> path?.let { "https://www.metacritic.com$it" }
            "letterboxd" -> path?.let { "https://letterboxd.com$it" }
            "tmdb" -> ids?.optInt("tmdb", 0)?.takeIf { it > 0 }?.let {
                "https://www.themoviedb.org/${if (type == "series") "tv" else "movie"}/$it"
            }
            "trakt" -> ids?.optInt("trakt", 0)?.takeIf { it > 0 }?.let {
                "https://trakt.tv/${if (type == "series") "shows" else "movies"}/$it"
            }
            else -> null
        }
    }

    private fun nextUtcMidnight(now: Long): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        cal.timeInMillis = now
        cal.add(Calendar.DAY_OF_YEAR, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    // endregion

    // region Kisi filmografisi -------------------------------------------------------------------

    /** TMDB anahtari girilmis mi. */
    fun hasTmdbKey(): Boolean = ApiKeysStore.tmdbToken.isNotBlank()

    /**
     * Bir oyuncunun / yonetmenin filmleri ve dizileri. Kaynaklar paralel sorgulanir (en fazla
     * ~8 sn): TMDB anahtari varsa TMDB (en eksiksiz), yoksa Wikidata (anahtarsiz), o da
     * olmazsa kuruluysa TMDB eklentisinin aramasi. [sourceImdbId]: kisinin acildigi yapim
     * (ayni isimli kisileri ayirmak icin). Hicbiri olmazsa bos [PersonWorks].
     */
    suspend fun personWorks(name: String, tmdbId: Int?, sourceImdbId: String? = null): PersonWorks = withContext(Dispatchers.IO) {
        val cleanName = name.trim()
        if (cleanName.isEmpty() && tmdbId == null) return@withContext PersonWorks()
        val withKey = hasTmdbKey()
        val source = sourceImdbId?.takeIf { it.startsWith("tt") }
        val key = "person2_" + (if (withKey) "k_" else "n_") +
            (tmdbId?.toString() ?: cleanName.lowercase(Locale.ROOT)) + "_" + (source ?: "-")
        getCached(key, PERSON_TTL_MS)?.let { cached ->
            runCatching { personWorksFromJson(JSONObject(cached)) }.getOrNull()?.let { return@withContext it }
        }
        val deadline = System.currentTimeMillis() + PERSON_WAIT_MS
        val tmdbD = if (withKey) {
            ioScope.async {
                runCatching { personWorksTmdb(cleanName, tmdbId) }
                    .onFailure { Timber.w(it, "TMDB filmografi alinamadi") }.getOrNull()?.nonEmptyOrNull()
            }
        } else null
        val wikiD = if (cleanName.isNotEmpty()) {
            ioScope.async {
                runCatching { personWorksWikidata(cleanName, source) }
                    .onFailure { Timber.w(it, "Wikidata filmografi alinamadi") }.getOrNull()?.nonEmptyOrNull()
            }
        } else null
        val addonBase = tmdbAddonBase()
        val addonD = if (addonBase != null && cleanName.isNotEmpty()) {
            ioScope.async { runCatching { personWorksAddon(addonBase, cleanName) }.getOrNull()?.nonEmptyOrNull() }
        } else null

        val tmdb = tmdbD?.awaitUntil(deadline)
        val wiki = if (tmdb == null) wikiD?.awaitUntil(deadline) else null
        val best = tmdb ?: wiki ?: addonD?.awaitUntil(deadline)
        val works = best?.let { withPosterFallback(it) } ?: PersonWorks()
        if (works.movies.isNotEmpty() || works.series.isNotEmpty()) {
            putCached(key, personWorksToJson(works).toString())
        }
        works
    }

    private fun PersonWorks.nonEmptyOrNull(): PersonWorks? = takeIf { movies.isNotEmpty() || series.isNotEmpty() }

    /** Afisi olmayan tt kimlikli yapimlara Stremio'nun standart afis sunucusu (metahub). */
    private fun withPosterFallback(w: PersonWorks): PersonWorks {
        fun fix(c: CatalogItem): CatalogItem {
            if (!c.id.startsWith("tt")) return c
            return c.copy(
                poster = c.poster ?: "$METAHUB/poster/medium/${c.id}/img",
                background = c.background ?: "$METAHUB/background/medium/${c.id}/img",
            )
        }
        return w.copy(movies = w.movies.map { fix(it) }, series = w.series.map { fix(it) })
    }

    /**
     * Wikidata filmografisi. Kisi once kaynak yapimin kadrosundan (isimle) bulunur; olmazsa
     * isim + meslek (oyuncu / yonetmen / senarist) ile, en cok yapimi olan secilir.
     */
    private fun personWorksWikidata(name: String, sourceImdbId: String?): PersonWorks? {
        val names = linkedSetOf(name, titleCase(name))
        val lit = names.joinToString(" ") { "\"${sparqlEscape(it)}\"@en \"${sparqlEscape(it)}\"@tr" }
        var rows: List<Map<String, String>>? = null
        if (sourceImdbId != null) {
            val sub = "{SELECT ?p WHERE{?x wdt:P345 \"${sparqlEscape(sourceImdbId)}\";wdt:P161|wdt:P57|wdt:P58 ?p." +
                "?p rdfs:label|skos:altLabel ?nm.VALUES ?nm{$lit}}LIMIT 1}"
            rows = sparql(wikidataWorksQuery(sub))
        }
        if (rows.isNullOrEmpty()) {
            val sub = "{SELECT ?p (COUNT(DISTINCT ?w0) AS ?c) WHERE{?p rdfs:label|skos:altLabel ?nm.VALUES ?nm{$lit}" +
                "?p wdt:P106 ?o.VALUES ?o{wd:Q33999 wd:Q10800557 wd:Q10798782 wd:Q2405480 wd:Q2259451 wd:Q2526255 wd:Q3455803 wd:Q28389}" +
                "?w0 wdt:P161|wdt:P57|wdt:P58 ?p}GROUP BY ?p ORDER BY DESC(?c) LIMIT 1}"
            rows = sparql(wikidataWorksQuery(sub))
        }
        val result = rows ?: return null
        if (result.isEmpty()) return null

        data class Work(val id: String, var label: String?, val series: Boolean, var year: Int?, val links: Int, val roles: MutableSet<String>)
        val works = LinkedHashMap<String, Work>()
        var photo: String? = null
        var bio: String? = null
        result.forEach { r ->
            if (photo == null) photo = commonsThumb(r["img"], 400)
            if (bio == null) bio = r["desc"]?.takeIf { it.isNotBlank() }
            val id = r["id"]?.takeIf { it.startsWith("tt") } ?: return@forEach
            val w = works.getOrPut(id) {
                Work(id, null, r["s"] == "true", null, r["n"]?.toIntOrNull() ?: 0, HashSet())
            }
            val label = r["l"]?.takeIf { it.isNotBlank() && !QID_REGEX.matches(it) }
            if (w.label == null && label != null) w.label = label
            r["d"]?.take(4)?.toIntOrNull()?.let { y -> if (w.year == null || y < w.year!!) w.year = y }
            when (r["r"]) {
                "2" -> w.roles += ROLE_DIRECTOR
                "3" -> w.roles += ROLE_WRITER
                else -> w.roles += ROLE_CAST
            }
        }
        val sorted = works.values.filter { it.label != null }.sortedByDescending { it.links }
        fun item(w: Work) = CatalogItem(
            id = w.id,
            type = if (w.series) "series" else "movie",
            name = w.label ?: "",
            poster = null,
            background = null,
            releaseInfo = w.year?.toString(),
            imdbRating = null,
        )
        val directed = sorted.count { ROLE_DIRECTOR in it.roles }
        val acted = sorted.count { ROLE_CAST in it.roles }
        return PersonWorks(
            photo = photo,
            bio = bio,
            movies = sorted.filter { !it.series }.take(150).map { item(it) },
            series = sorted.filter { it.series }.take(80).map { item(it) },
            isFuzzy = false,
            knownFor = if (directed > acted) "Directing" else "Acting",
        )
    }

    private fun wikidataWorksQuery(personSubquery: String): String =
        "SELECT ?img ?desc ?id ?l ?s ?r ?d ?n WHERE{$personSubquery" +
            "OPTIONAL{?p wdt:P18 ?img}" +
            "OPTIONAL{?p schema:description ?desc.FILTER(lang(?desc)=\"tr\")}" +
            "{?w wdt:P161 ?p.BIND(1 AS ?r)}UNION{?w wdt:P57 ?p.BIND(2 AS ?r)}UNION{?w wdt:P58 ?p.BIND(3 AS ?r)}" +
            "?w wdt:P345 ?id;wikibase:sitelinks ?n." +
            "FILTER(STRSTARTS(?id,\"tt\"))" +
            "FILTER NOT EXISTS{?w wdt:P31 ?b.VALUES ?b{wd:Q21191270 wd:Q3464665 wd:Q1983062}}" +
            "BIND(EXISTS{?w wdt:P31 ?k.VALUES ?k{wd:Q5398426 wd:Q1259759 wd:Q526877 wd:Q63952888 wd:Q117467246}}AS ?s)" +
            "OPTIONAL{?w wdt:P577 ?d}" +
            // Etiket servisi bazen QID donduruyor (ornek: Top Gun); etiketleri dogrudan al.
            "OPTIONAL{?w rdfs:label ?ltr.FILTER(lang(?ltr)=\"tr\")}" +
            "OPTIONAL{?w rdfs:label ?len.FILTER(lang(?len)=\"en\")}" +
            "BIND(COALESCE(?ltr,?len) AS ?l)}"

    /** Wikidata SPARQL sorgusu; satirlar degisken -> deger. Hata olursa null. */
    private fun sparql(query: String): List<Map<String, String>>? {
        val url = "https://query.wikidata.org/sparql?format=json&query=" + enc(query)
        val res = httpGet(
            url,
            mapOf("User-Agent" to WIKIDATA_UA, "Accept" to "application/sparql-results+json"),
            readTimeoutMs = PERSON_WAIT_MS.toInt(),
        )
        if (res.code !in 200..299 || res.body == null) return null
        val bindings = JSONObject(res.body).optJSONObject("results")?.optJSONArray("bindings") ?: return null
        return (0 until bindings.length()).mapNotNull { i ->
            val b = bindings.optJSONObject(i) ?: return@mapNotNull null
            val row = HashMap<String, String>()
            val keys = b.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                b.optJSONObject(k)?.optString("value")?.let { row[k] = it }
            }
            row
        }
    }

    private fun sparqlEscape(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ").replace("\r", " ")

    private fun titleCase(value: String): String =
        value.trim().split(Regex("\\s+")).joinToString(" ") { w ->
            w.replaceFirstChar { c -> if (c.isLowerCase()) c.titlecase(Locale.ROOT) else c.toString() }
        }

    /** Commons P18 degeri (Special:FilePath adresi) -> kucuk resim adresi. */
    private fun commonsThumb(raw: String?, width: Int): String? {
        val v = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val https = if (v.startsWith("http://")) "https://" + v.removePrefix("http://") else v
        return if (https.contains("?")) https else "$https?width=$width"
    }

    private suspend fun personWorksTmdb(name: String, knownId: Int?): PersonWorks? {
        val personId = knownId ?: run {
            val res = tmdbGet("/search/person", mapOf("query" to name, "language" to "tr-TR", "include_adult" to "false"))
                ?: return null
            val results = res.optJSONArray("results") ?: return null
            var chosen: JSONObject? = null
            for (i in 0 until results.length()) {
                val o = results.optJSONObject(i) ?: continue
                if (o.optString("name").equals(name, ignoreCase = true)) { chosen = o; break }
            }
            (chosen ?: results.optJSONObject(0))?.optInt("id", 0)?.takeIf { it > 0 }
        } ?: return null

        val person = tmdbGet(
            "/person/$personId",
            mapOf("language" to "tr-TR", "append_to_response" to "combined_credits"),
        ) ?: return null
        var bio = person.str("biography")
        if (bio == null) {
            bio = tmdbGet("/person/$personId", mapOf("language" to "en-US"))?.str("biography")
        }
        val photo = person.str("profile_path")?.let { "$TMDB_IMG/h632$it" }
        val credits = person.optJSONObject("combined_credits")

        data class Credit(val mediaType: String, val id: Int, val obj: JSONObject, val popularity: Double)
        val all = LinkedHashMap<String, Credit>()
        fun collect(arr: JSONArray?, crew: Boolean) {
            if (arr == null) return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val mt = o.optString("media_type")
                if (mt != "movie" && mt != "tv") continue
                val id = o.optInt("id", 0)
                if (id <= 0) continue
                if (o.str("poster_path") == null) continue
                if (crew) {
                    val dept = o.optString("department")
                    val job = o.optString("job")
                    if (dept != "Directing" && dept != "Writing" && job != "Creator") continue
                }
                // Talk show / haber programi konukluklarini atla.
                val genres = o.optJSONArray("genre_ids")
                if (genres != null && (0 until genres.length()).any { genres.optInt(it) == 10767 || genres.optInt(it) == 10763 }) continue
                val k = "$mt:$id"
                if (k !in all) all[k] = Credit(mt, id, o, o.optDouble("popularity", 0.0))
            }
        }
        collect(credits?.optJSONArray("cast"), crew = false)
        collect(credits?.optJSONArray("crew"), crew = true)

        val sorted = all.values.sortedByDescending { it.popularity }
        val picked = sorted.filter { it.mediaType == "movie" }.take(30) + sorted.filter { it.mediaType == "tv" }.take(15)

        val semaphore = Semaphore(6)
        val resolved = coroutineScope {
            picked.map { c ->
                async {
                    semaphore.withPermit {
                        val imdb = resolveImdbId(c.mediaType, c.id) ?: return@withPermit null
                        val o = c.obj
                        val date = o.str(if (c.mediaType == "movie") "release_date" else "first_air_date")
                        c.mediaType to CatalogItem(
                            id = imdb,
                            type = if (c.mediaType == "movie") "movie" else "series",
                            name = o.str("title") ?: o.str("name") ?: "",
                            poster = o.str("poster_path")?.let { "$TMDB_IMG/w342$it" },
                            background = o.str("backdrop_path")?.let { "$TMDB_IMG/w780$it" },
                            releaseInfo = date?.take(4),
                            imdbRating = null,
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val movies = resolved.filter { it.first == "movie" }.map { it.second }.distinctBy { it.id }
        val series = resolved.filter { it.first == "tv" }.map { it.second }.distinctBy { it.id }
        return PersonWorks(
            photo = photo,
            bio = bio,
            movies = movies,
            series = series,
            isFuzzy = false,
            tmdbId = personId,
            knownFor = person.str("known_for_department"),
        )
    }

    private fun resolveImdbId(mediaType: String, id: Int): String? {
        val key = "ext_${mediaType}_$id"
        getCached(key, CAST_TTL_MS)?.let { return it.takeIf { v -> v.startsWith("tt") } }
        val json = tmdbGet("/$mediaType/$id/external_ids", emptyMap()) ?: return null
        val imdb = json.str("imdb_id")?.takeIf { it.startsWith("tt") }
        // Kucuk bir deger: sadece bellekte tut (diske yuzlerce dosya yazmasin).
        synchronized(memoryLock) { memory[key] = CacheEntry(System.currentTimeMillis(), imdb ?: "-") }
        return imdb
    }

    private fun personWorksAddon(base: String, name: String): PersonWorks? {
        if (name.isEmpty()) return null
        val q = encPath(name)
        val movies = fetchMetas("$base/catalog/movie/$TMDB_SEARCH_CATALOG/search=$q.json", "movie", allowTmdbIds = hasInstalledTmdbAddon())
        val series = fetchMetas("$base/catalog/series/$TMDB_SEARCH_CATALOG/search=$q.json", "series", allowTmdbIds = hasInstalledTmdbAddon())
        if (movies.isEmpty() && series.isEmpty()) return null
        return PersonWorks(movies = movies, series = series, isFuzzy = false)
    }

    /** Stremio katalog cevabindaki metas[] -> CatalogItem. Hata olursa bos. */
    private fun fetchMetas(url: String, fallbackType: String, allowTmdbIds: Boolean): List<CatalogItem> = runCatching {
        val res = httpGet(url)
        if (res.code !in 200..299 || res.body == null) return@runCatching emptyList()
        val metas = JSONObject(res.body).optJSONArray("metas") ?: return@runCatching emptyList()
        buildList {
            for (i in 0 until metas.length()) {
                val m = metas.optJSONObject(i) ?: continue
                var id = m.str("id") ?: m.str("imdb_id") ?: continue
                if (!id.startsWith("tt") && !allowTmdbIds) {
                    id = m.str("imdb_id")?.takeIf { it.startsWith("tt") } ?: continue
                }
                add(
                    CatalogItem(
                        id = id,
                        type = m.str("type") ?: fallbackType,
                        name = m.str("name") ?: continue,
                        poster = m.str("poster"),
                        background = m.str("background"),
                        releaseInfo = m.str("releaseInfo") ?: m.str("year"),
                        imdbRating = m.str("imdbRating")?.takeIf { it != "N/A" && it != "0" && it != "0.0" },
                    ),
                )
            }
        }.distinctBy { it.id }.take(60)
    }.onFailure { Timber.w(it, "Katalog aramasi alinamadi") }.getOrDefault(emptyList())

    private fun tmdbGet(path: String, params: Map<String, String>): JSONObject? {
        val token = ApiKeysStore.tmdbToken
        if (token.isBlank()) return null
        val isV3Key = V3_KEY_REGEX.matches(token)
        val query = buildList {
            params.forEach { (k, v) -> add("$k=${enc(v)}") }
            if (isV3Key) add("api_key=$token")
        }.joinToString("&")
        val url = "https://api.themoviedb.org/3$path" + if (query.isNotEmpty()) "?$query" else ""
        val headers = if (isV3Key) emptyMap() else mapOf("Authorization" to "Bearer $token")
        val res = httpGet(url, headers)
        if (res.code !in 200..299 || res.body == null) return null
        return JSONObject(res.body)
    }

    // endregion

    // region "Izlediklerinin kadrosu" -----------------------------------------------------------

    private val castIndexLock = Any()
    private var castIndex: LinkedHashMap<String, List<Person>>? = null

    /**
     * Bir yapimin kadrosunu kalici dizine yazar (cast() bunu kendisi yapar; eklentiden
     * gelmeyip sadece isimler bilindiginde de cagrilabilir).
     */
    suspend fun rememberCast(metaId: String, people: List<Person>) = withContext(Dispatchers.IO) {
        rememberCastInternal(metaId, people)
    }

    private fun rememberCastInternal(metaId: String, people: List<Person>) {
        if (people.isEmpty()) return
        runCatching {
            synchronized(castIndexLock) {
                val index = loadCastIndexLocked()
                val trimmed = people.filter { it.role == ROLE_CAST }.take(12) +
                    people.filter { it.role == ROLE_DIRECTOR }.take(3)
                val existing = index[metaId]
                // Fotografli liste varken fotosuz isim listesiyle ezme.
                if (existing != null && existing.any { it.photo != null } && trimmed.none { it.photo != null }) return
                index.remove(metaId)
                index[metaId] = trimmed
                while (index.size > CAST_INDEX_LIMIT) {
                    val first = index.keys.firstOrNull() ?: break
                    index.remove(first)
                }
                val root = JSONObject()
                index.forEach { (id, list) -> root.put(id, peopleToJson(list)) }
                castIndexFile.writeText(root.toString())
            }
        }.onFailure { Timber.w(it, "Kadro dizini yazilamadi") }
    }

    private fun loadCastIndexLocked(): LinkedHashMap<String, List<Person>> {
        castIndex?.let { return it }
        val map = LinkedHashMap<String, List<Person>>()
        runCatching {
            if (castIndexFile.exists()) {
                val root = JSONObject(castIndexFile.readText())
                val keys = root.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    map[k] = parsePeople(root.optJSONArray(k) ?: JSONArray())
                }
            }
        }
        castIndex = map
        return map
    }

    /**
     * Verilen (izlenmis) yapimlarda en cok gecen oyuncular / yonetmenler ve kac yapimda
     * gectikleri. Sadece daha once detayi acilmis yapimlar sayilir.
     */
    suspend fun frequentPeople(libraryIds: List<String>, limit: Int = 20): List<Pair<Person, Int>> = withContext(Dispatchers.IO) {
        runCatching {
            val ids = libraryIds.toHashSet()
            val index = synchronized(castIndexLock) { HashMap(loadCastIndexLocked()) }
            data class Acc(var person: Person, var count: Int, var isDirector: Boolean)
            val acc = HashMap<String, Acc>()
            index.forEach { (metaId, people) ->
                if (metaId !in ids) return@forEach
                people.distinctBy { it.name.lowercase(Locale.ROOT) }.forEach { p ->
                    val k = p.name.lowercase(Locale.ROOT)
                    val a = acc.getOrPut(k) { Acc(p.copy(character = null), 0, false) }
                    a.count++
                    if (p.role == ROLE_DIRECTOR) a.isDirector = true
                    if (a.person.photo == null && p.photo != null) a.person = a.person.copy(photo = p.photo)
                }
            }
            acc.values
                .map { (if (it.isDirector) it.person.copy(role = ROLE_DIRECTOR) else it.person.copy(role = ROLE_CAST)) to it.count }
                .sortedWith(compareByDescending<Pair<Person, Int>> { it.second }.thenBy { it.first.name })
                .take(limit)
        }.getOrDefault(emptyList())
    }

    // endregion

    // region Onbellek / HTTP yardimcilari --------------------------------------------------------

    private fun getCached(key: String, ttlMs: Long): String? {
        val now = System.currentTimeMillis()
        synchronized(memoryLock) {
            memory[key]?.let { entry ->
                if (now - entry.savedAt <= ttlMs) return entry.json
                memory.remove(key)
            }
        }
        return runCatching {
            val file = File(diskDir, fileNameFor(key))
            if (!file.exists()) return@runCatching null
            val root = JSONObject(file.readText())
            val savedAt = root.optLong("t", 0L)
            if (now - savedAt > ttlMs) {
                file.delete()
                return@runCatching null
            }
            val data = root.optString("d")
            synchronized(memoryLock) { memory[key] = CacheEntry(savedAt, data) }
            data
        }.getOrNull()
    }

    private fun putCached(key: String, json: String) {
        val now = System.currentTimeMillis()
        synchronized(memoryLock) { memory[key] = CacheEntry(now, json) }
        runCatching {
            if (!diskDir.exists()) diskDir.mkdirs()
            File(diskDir, fileNameFor(key)).writeText(JSONObject().put("t", now).put("d", json).toString())
        }.onFailure { Timber.w(it, "Onbellege yazilamadi") }
    }

    private fun fileNameFor(key: String): String {
        val prefix = key.replace(Regex("[^A-Za-z0-9._-]"), "_").take(60)
        val hash = java.security.MessageDigest.getInstance("SHA-1")
            .digest(key.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(16)
        return prefix + "_" + hash + ".json"
    }

    private fun httpGet(url: String, headers: Map<String, String> = emptyMap(), readTimeoutMs: Int = TIMEOUT_MS): HttpResult {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = TIMEOUT_MS
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", "application/json")
            headers.forEach { (k, v) -> setRequestProperty(k, v) }
        }
        return try {
            val code = conn.responseCode
            val body = if (code in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
            HttpResult(code, body)
        } finally {
            conn.disconnect()
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    /** Yol parcasi icin kodlama (bosluk %20). */
    private fun encPath(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun JSONObject.str(name: String): String? {
        if (!has(name) || isNull(name)) return null
        return optString(name).trim().takeIf { it.isNotEmpty() && it != "null" }
    }

    // endregion

    // region JSON donusumleri --------------------------------------------------------------------

    private fun peopleToJson(people: List<Person>): JSONArray = JSONArray().apply {
        people.forEach { p ->
            put(
                JSONObject()
                    .put("name", p.name)
                    .put("character", p.character ?: JSONObject.NULL)
                    .put("photo", p.photo ?: JSONObject.NULL)
                    .put("tmdbId", p.tmdbId ?: JSONObject.NULL)
                    .put("role", p.role),
            )
        }
    }

    private fun parsePeople(arr: JSONArray): List<Person> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val name = o.str("name") ?: return@mapNotNull null
        Person(
            name = name,
            character = o.str("character"),
            photo = o.str("photo"),
            tmdbId = if (o.has("tmdbId") && !o.isNull("tmdbId")) o.optInt("tmdbId") else null,
            role = o.str("role") ?: ROLE_CAST,
        )
    }

    private fun ratingsToJson(list: List<ExternalRating>): JSONArray = JSONArray().apply {
        list.forEach { r ->
            put(
                JSONObject()
                    .put("source", r.source)
                    .put("label", r.label)
                    .put("value", r.value)
                    .put("score", r.score ?: JSONObject.NULL)
                    .put("url", r.url ?: JSONObject.NULL),
            )
        }
    }

    private fun parseRatingsCache(arr: JSONArray): List<ExternalRating> = (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        ExternalRating(
            source = o.str("source") ?: return@mapNotNull null,
            label = o.str("label") ?: return@mapNotNull null,
            value = o.str("value") ?: return@mapNotNull null,
            score = if (o.has("score") && !o.isNull("score")) o.optInt("score") else null,
            url = o.str("url"),
        )
    }

    private fun itemsToJson(items: List<CatalogItem>): JSONArray = JSONArray().apply {
        items.forEach { c ->
            put(
                JSONObject()
                    .put("id", c.id)
                    .put("type", c.type)
                    .put("name", c.name)
                    .put("poster", c.poster ?: JSONObject.NULL)
                    .put("background", c.background ?: JSONObject.NULL)
                    .put("releaseInfo", c.releaseInfo ?: JSONObject.NULL)
                    .put("imdbRating", c.imdbRating ?: JSONObject.NULL),
            )
        }
    }

    private fun parseItems(arr: JSONArray?): List<CatalogItem> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            CatalogItem(
                id = o.str("id") ?: return@mapNotNull null,
                type = o.str("type") ?: return@mapNotNull null,
                name = o.str("name") ?: "",
                poster = o.str("poster"),
                background = o.str("background"),
                releaseInfo = o.str("releaseInfo"),
                imdbRating = o.str("imdbRating"),
            )
        }
    }

    private fun personWorksToJson(w: PersonWorks): JSONObject = JSONObject()
        .put("photo", w.photo ?: JSONObject.NULL)
        .put("bio", w.bio ?: JSONObject.NULL)
        .put("movies", itemsToJson(w.movies))
        .put("series", itemsToJson(w.series))
        .put("isFuzzy", w.isFuzzy)
        .put("tmdbId", w.tmdbId ?: JSONObject.NULL)
        .put("knownFor", w.knownFor ?: JSONObject.NULL)

    private fun personWorksFromJson(o: JSONObject): PersonWorks = PersonWorks(
        photo = o.str("photo"),
        bio = o.str("bio"),
        movies = parseItems(o.optJSONArray("movies")),
        series = parseItems(o.optJSONArray("series")),
        isFuzzy = o.optBoolean("isFuzzy", false),
        tmdbId = if (o.has("tmdbId") && !o.isNull("tmdbId")) o.optInt("tmdbId") else null,
        knownFor = o.str("knownFor"),
    )

    // endregion

    companion object {
        const val ROLE_CAST = "cast"
        const val ROLE_DIRECTOR = "director"
        const val ROLE_WRITER = "writer"

        const val TMDB_SEARCH_CATALOG = "tmdb.search"
        private const val METAHUB = "https://images.metahub.space"
        private const val WIKIDATA_UA = "FilmFlow/1.0 (personal Android app)"
        private val QID_REGEX = Regex("^Q\\d+$")
        private const val SOURCE_WAIT_MS = 8_000L
        private const val PERSON_WAIT_MS = 8_000L
        private const val CAST_MAX = 15
        private const val TMDB_IMG = "https://image.tmdb.org/t/p"

        private const val TIMEOUT_MS = 6_000
        private const val MEMORY_LIMIT = 200
        private const val CAST_INDEX_LIMIT = 800
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private const val RATINGS_TTL_MS = 7 * DAY_MS
        private const val CAST_TTL_MS = 30 * DAY_MS
        private const val PERSON_TTL_MS = 3 * DAY_MS

        private val V3_KEY_REGEX = Regex("^[0-9a-fA-F]{32}$")

        private val RATING_ORDER = listOf("imdb", "tomatoes", "popcorn", "metacritic", "letterboxd", "tmdb", "trakt")
        private val RATING_LABELS = mapOf(
            "imdb" to "IMDb",
            "tomatoes" to "Rotten Tomatoes",
            "popcorn" to "RT Seyirci",
            "metacritic" to "Metacritic",
            "letterboxd" to "Letterboxd",
            "tmdb" to "TMDB",
            "trakt" to "Trakt",
        )
    }
}
