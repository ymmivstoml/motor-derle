package com.stremio.mobile.download

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** Eklentiden gelen bir altyazi. */
data class SubtitleSource(
    val url: String,
    val lang: String,
)

/** Indirilen icerigin eklentideki kimligi (altyazi aramak icin): "movie"/"series" + id. */
data class SubtitleQuery(
    val type: String,
    val id: String,
)

/** Devam eden (ya da duraklatilmis) bir indirme. */
class ActiveDownload(
    val name: String,
    val partFile: File,
    val finalFile: File,
    val url: String,
) {
    /** Dosyaya bastan itibaren kesintisiz yazilmis kisim. */
    var downloaded by mutableStateOf(0L)
    var total by mutableStateOf(0L)
    var status by mutableStateOf("Bağlanıyor")
    var finished by mutableStateOf(false)
    var completed by mutableStateOf(false)
    var paused by mutableStateOf(false)
    /** Indirme bitince dosyaya tam uyan altyazilari aramak icin. */
    @Volatile var subtitleQuery: SubtitleQuery? = null

    /** Izleme kaydi icin kaynak bilgisi (StremioCore'un sakladigi, bize opak). */
    @Volatile var watchRef: String? = null

    /** Ayni torrentten baska bir bolum iniyor; o bitince otomatik baslar. */
    var queued by mutableStateOf(false)
    /** Ayni paketten video izleniyor; izleme bitince kendiliginden devam eder. */
    @Volatile var heldByPlayback = false

    /** Torrent motorundan gelen gercek veriler. */
    var speedBps by mutableStateOf(0L)
    var peers by mutableStateOf(0)
    var torrentDownloaded by mutableStateOf(0L)

    @Volatile var cancelled = false
    @Volatile internal var job: Job? = null
    @Volatile internal var connection: HttpURLConnection? = null

    /**
     * Her baslatmada artar. Eski dongu kendi numarasi guncel degilse durur: duraklat/devam'a
     * hizlica basilinca iki dongunun ayni dosyaya yazmasini engeller.
     */
    @Volatile internal var generation = 0

    /**
     * Ekranda gosterilecek miktar. Torrent parcalari sirasiz iner; bizim dosyaya
     * yazdigimiz kisim bir parcayi beklerken duruyor gibi gorunur. Motorun indirdigi
     * miktar daha dogru, o yuzden ikisinden buyugunu gosteriyoruz.
     */
    val shownBytes: Long
        get() {
            val engine = if (total > 0) minOf(torrentDownloaded, total) else torrentDownloaded
            return maxOf(downloaded, engine)
        }

    val isRunning: Boolean get() = !finished && !paused
}

/** Indirilmis ya da yarim kalmis tek dosya. */
data class DownloadFile(
    val file: File,
    val size: Long,
    /** .part ise true: indirme bitmemis. */
    val isPartial: Boolean = false,
    /** Biliniyorsa toplam boyut (yuzde icin). */
    val total: Long? = null,
    /** Kaldigi yerden devam ettirilebilir mi (adres kayitli mi). */
    val canResume: Boolean = false,
) {
    val displayName: String
        get() = file.name.removeSuffix(StreamDownloader.PART_SUFFIX).removeSuffix(".mp4")
}

/** Bir dizi klasoru ya da "Filmler" klasoru. */
data class DownloadGroup(
    val name: String,
    val isSeries: Boolean,
    val files: List<DownloadFile>,
)

/**
 * Videoyu uygulamanin kendi icinden indirir ve duzenli bir klasor yapisina koyar:
 *
 *   Indirilenler/
 *     Dizi Adi/   -> S01E02 - Bolum Adi.mp4  (+ ayni adla .tur.1.srt, .eng.1.srt ...)
 *     Filmler/    -> Film Adi.mp4
 *
 * Inmekte olan dosya ".part" uzantili durur, yanindaki ".meta" dosyasinda adres ve
 * toplam boyut tutulur; boylece uygulama kapansa bile kaldigi yerden devam edilebilir.
 */
object StreamDownloader {

    private const val FOLDER = "Indirilenler"
    const val MOVIES_FOLDER = "Filmler"
    const val PART_SUFFIX = ".part"
    private const val META_SUFFIX = ".meta"
    private const val WATCH_SUFFIX = ".watch"
    private const val LEGACY_LENGTH_SUFFIX = ".len"
    private val VIDEO_SUFFIXES = listOf(".mp4", PART_SUFFIX)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var appContext: Context? = null

    /** Su an inen ya da duraklatilmis dosyalar. Ekran bunu canli gosterir. */
    val active = mutableStateListOf<ActiveDownload>()

    // ---------------------------------------------------------------- yollar

    fun root(context: Context): File {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
        val dir = File(base, FOLDER)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun sanitize(value: String?): String {
        val cleaned = (value ?: "")
            .replace(Regex("[\\\\/:*?\"<>|\\r\\n\\t]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(80)
        return if (cleaned.isBlank()) "video" else cleaned
    }

    /**
     * Oynatici basligi su sekilde gelir: "Dizi Adi · Bolum Adi · S2E4"
     * (filmde sadece "Film Adi"). Buradan klasor ve dosya adi cikariyoruz.
     */
    private fun targetFile(context: Context, title: String?): File {
        val raw = (title ?: "").trim()
        val parts = raw.split(" · ").map { it.trim() }.filter { it.isNotBlank() }
        val episodeToken = parts.lastOrNull()?.let { last ->
            Regex("^S(\\d{1,2})E(\\d{1,3})$", RegexOption.IGNORE_CASE).find(last)
        }

        val (dir, baseName) = if (episodeToken != null && parts.size >= 2) {
            val season = episodeToken.groupValues[1].toIntOrNull() ?: 0
            val episode = episodeToken.groupValues[2].toIntOrNull() ?: 0
            val seriesName = sanitize(parts.first())
            val episodeTitle = if (parts.size >= 3) sanitize(parts[1]) else ""
            val numbering = String.format(Locale.US, "S%02dE%02d", season, episode)
            val fileName = if (episodeTitle.isBlank() || episodeTitle == seriesName) {
                numbering
            } else {
                "$numbering - $episodeTitle"
            }
            File(root(context), seriesName) to fileName
        } else {
            File(root(context), MOVIES_FOLDER) to sanitize(raw)
        }
        if (!dir.exists()) dir.mkdirs()
        return File(dir, "$baseName.mp4")
    }

    private fun formatGb(bytes: Long): String =
        String.format(Locale.US, "%.1f GB", bytes / (1024.0 * 1024.0 * 1024.0))

    /** Indirme klasorunun bulundugu yerde bos alan ve indirilenlerin toplam boyutu (bayt). */
    fun storageInfo(context: Context): Pair<Long, Long> {
        val dir = root(context)
        val free = runCatching { dir.usableSpace }.getOrDefault(0L)
        val used = runCatching {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
        return free to used
    }

    private fun partOf(finalFile: File) = File(finalFile.parentFile, finalFile.name + PART_SUFFIX)
    private fun watchOf(finalFile: File) = File(finalFile.parentFile, finalFile.name + WATCH_SUFFIX)

    /** Indirilen video icin izleme kaydi bilgisi (yoksa null: eski indirmeler). */
    fun watchRefFor(video: File): String? =
        runCatching { watchOf(video).takeIf { it.exists() }?.readText() }.getOrNull()?.takeIf { it.isNotBlank() }
    private fun metaOf(partFile: File) = File(partFile.parentFile, partFile.name + META_SUFFIX)
    private fun legacyLengthOf(partFile: File) = File(partFile.parentFile, partFile.name + LEGACY_LENGTH_SUFFIX)
    private fun finalOf(partFile: File) = File(partFile.parentFile, partFile.name.removeSuffix(PART_SUFFIX))

    private fun writeMeta(item: ActiveDownload) {
        runCatching {
            val json = JSONObject()
                .put("url", item.url)
                .put("total", item.total)
                .put("name", item.name)
            item.subtitleQuery?.let { json.put("subType", it.type).put("subId", it.id) }
            item.watchRef?.let { json.put("watch", it) }
            metaOf(item.partFile).writeText(json.toString())
        }
    }

    private fun readMeta(partFile: File): JSONObject? =
        runCatching { JSONObject(metaOf(partFile).readText()) }.getOrNull()

    private fun savedTotal(partFile: File): Long? {
        readMeta(partFile)?.optLong("total", 0L)?.takeIf { it > 0 }?.let { return it }
        return runCatching { legacyLengthOf(partFile).readText().trim().toLong() }.getOrNull()
    }

    // ---------------------------------------------------------------- baslatma

    /**
     * Indirmeyi baslatir, kullaniciya gosterilecek mesaji dondurur.
     * Ana thread'den cagrilmali.
     *
     * - Bolum zaten inmisse yeni indirme acmaz.
     * - Zaten iniyorsa yeni indirme acmaz; duraklatilmissa devam ettirir.
     * - Yarim kalmis dosyasi varsa kaldigi yerden devam eder.
     */
    fun enqueue(
        context: Context,
        url: String?,
        title: String?,
        subtitles: List<SubtitleSource> = emptyList(),
        subtitleQuery: SubtitleQuery? = null,
        watchRef: String? = null,
    ): String {
        appContext = context.applicationContext
        if (url.isNullOrBlank()) {
            return "Video adresi bulunamadı."
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "Bu kaynak indirilemiyor (adres http değil)."
        }
        return try {
            val finalFile = targetFile(context, title)
            val name = finalFile.nameWithoutExtension

            if (finalFile.exists()) {
                return "Bu bölüm zaten indirilmiş: $name"
            }

            active.firstOrNull { it.finalFile.absolutePath == finalFile.absolutePath }?.let { existing ->
                return if (existing.paused || existing.finished) {
                    resume(existing)
                    "Kaldığı yerden devam ediyor: $name"
                } else {
                    "Bu bölüm zaten iniyor: $name"
                }
            }

            val partFile = partOf(finalFile)
            val resuming = partFile.exists() && partFile.length() > 0
            val item = ActiveDownload(name, partFile, finalFile, withDownloadFlag(url))
            item.subtitleQuery = subtitleQuery
            item.watchRef = watchRef
            active.add(0, item)
            start(item)
            downloadSubtitles(finalFile, subtitles)

            if (resuming) "Kaldığı yerden devam ediyor: $name" else "İndirme başladı: $name"
        } catch (e: Exception) {
            "İndirme başlatılamadı: " + (e.message ?: "bilinmeyen hata")
        }
    }

    /**
     * Motorun torrent adreslerine "download=1" ekler: motor dosyayi izleme penceresine gore
     * degil, tamamen indirmeye gore onceliklendirir. Onceden indirme, izlenen yerin biraz
     * ilerisinde takilip sonra ziplayarak ilerliyordu.
     */
    private fun withDownloadFlag(url: String): String {
        if (!Regex("^https?://[^/]+/[0-9a-fA-F]{40}/").containsMatchIn(url)) return url
        if (Regex("[?&]download=").containsMatchIn(url)) return url
        return if (url.contains("?")) "$url&download=1" else "$url?download=1"
    }

    /** Uygulama kapanip acildiktan sonra listede yarim kalan dosyaya "devam" denince. */
    fun resumePartial(context: Context, partFile: File): String {
        appContext = context.applicationContext
        val meta = readMeta(partFile)
        val url = meta?.optString("url")?.takeIf { it.isNotBlank() }
            ?: return "Bu indirme eski sürümden kalma, devam ettirilemiyor. Silip yeniden indir."
        val finalFile = finalOf(partFile)
        if (active.any { it.partFile.absolutePath == partFile.absolutePath }) {
            return "Zaten iniyor."
        }
        val item = ActiveDownload(finalFile.nameWithoutExtension, partFile, finalFile, withDownloadFlag(url))
        item.total = meta.optLong("total", 0L)
        val subType = meta.optString("subType")
        val subId = meta.optString("subId")
        if (subType.isNotBlank() && subId.isNotBlank()) item.subtitleQuery = SubtitleQuery(subType, subId)
        item.watchRef = meta.optString("watch").takeIf { it.isNotBlank() }
        active.add(0, item)
        start(item)
        return "Kaldığı yerden devam ediyor: " + item.name
    }

    fun pause(item: ActiveDownload) {
        if (item.finished) return
        item.paused = true
        item.queued = false
        item.status = "Duraklatıldı"
        item.speedBps = 0
        // Okumayi bekleyen baglantiyi kes ki dongu hemen dursun (ag islemi: ana thread'de degil).
        val connection = item.connection
        scope.launch { runCatching { connection?.disconnect() } }
        updateService()
    }

    fun resume(item: ActiveDownload) {
        if (item.isRunning) return
        item.heldByPlayback = false
        start(item)
    }

    // ---------------------------------------------------------------- izleme

    private const val HELD_STATUS = "Bekliyor: aynı paketten video izleniyor"

    /** Izleme surerken silinemeyen motor kopyalari (indirme bitti ama paket izleniyordu). */
    private val pendingEngineRemoval = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    /** Su an izlenen torrent (izleme yoksa null). */
    @Volatile private var playbackHash: String? = null

    /**
     * Bir torrentten video izlenmeye baslandi. Motor bir torrentte ayni anda tek dosyayla
     * calisabildigi icin ayni paketten inen bolumler izleme bitene kadar bekletilir (aksi
     * halde motor onlari keserdi). Ana thread'den cagrilmali.
     */
    fun onPlaybackStarted(infoHash: String?) {
        val hash = infoHash?.lowercase(Locale.US)
        if (hash != playbackHash) onPlaybackStopped()
        playbackHash = hash ?: return
        active.filter { it.isRunning && !it.queued && torrentOf(it.url)?.second == hash }
            .forEach { item ->
                item.heldByPlayback = true
                pause(item)
                item.status = HELD_STATUS
            }
    }

    /** Izleme bitti: bekletilen indirmeler kaldigi yerden devam eder. Ana thread'den cagrilmali. */
    fun onPlaybackStopped() {
        playbackHash = null
        val pending = pendingEngineRemoval.toList()
        pendingEngineRemoval.clear()
        // Oynatici baglantisini birazdan kapatir; motor o ana kadar silmeyi reddedebilir.
        pending.forEach { url ->
            scope.launch {
                delay(3_000)
                if (!removeEngineCopy(url)) {
                    delay(5_000)
                    removeEngineCopy(url)
                }
            }
        }
        active.filter { it.heldByPlayback && !it.finished }.forEach { item ->
            item.heldByPlayback = false
            start(item)
        }
    }

    /** Indirmeyi durdurur, dosyayi ve altyazilarini siler, listeden kaldirir. */
    fun deleteActive(item: ActiveDownload) {
        item.cancelled = true
        val connection = item.connection
        active.remove(item)
        scope.launch {
            runCatching { connection?.disconnect() }
            item.job?.join()
            deleteFiles(item.partFile)
            // Silme tam bitis anina denk geldiyse dosya adini almis olabilir; onu da sil.
            if (item.completed) deleteFiles(item.finalFile)
            if (!item.queued) {
                removeEngineCopy(item.url, except = item)
                startNextQueued(item.url, except = item)
            }
            updateService()
        }
    }

    private fun start(item: ActiveDownload) {
        // Motor bir torrentte ayni anda tek dosyayla calisabiliyor: ayni sezon paketinden
        // ikinci bolum baslarsa birincisini kesiyordu. Ayni torrentten biri iniyorsa sira bekle.
        val hash = torrentOf(item.url)?.second
        val busy = hash != null && active.any {
            it !== item && it.isRunning && !it.queued && torrentOf(it.url)?.second == hash
        }
        if (busy) {
            item.queued = true
            item.paused = false
            item.finished = false
            item.status = "Sırada (aynı paketten başka bölüm iniyor)"
            updateService()
            return
        }
        item.queued = false
        if (hash != null && hash == playbackHash) {
            // Motor ayni torrentte izlenen dosyaya gecince bu indirmeyi keserdi: izleme bitene
            // kadar bekle, bitince kendiliginden devam eder.
            item.heldByPlayback = true
            item.paused = true
            item.status = HELD_STATUS
            updateService()
            return
        }
        val previousJob = item.job
        val previousConnection = item.connection
        val myGeneration = item.generation + 1
        item.generation = myGeneration
        item.cancelled = false
        item.paused = false
        item.finished = false
        item.completed = false
        item.status = "Bağlanıyor"
        item.job = scope.launch {
            // Eski dongu hala calisiyorsa once onu durdur ve bitmesini bekle.
            runCatching { previousConnection?.disconnect() }
            previousJob?.join()
            if (item.generation == myGeneration && !item.cancelled) {
                runDownload(item, myGeneration)
            }
        }
        updateService()
    }

    private suspend fun runDownload(item: ActiveDownload, myGeneration: Int) {
        val statsJob = scope.launch { pollStats(item) }
        var connection: HttpURLConnection? = null
        try {
            val existing = if (item.partFile.exists()) item.partFile.length() else 0L

            connection = (URL(item.url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("Accept-Encoding", "identity")
                if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
            }
            if (item.generation != myGeneration) return
            item.connection = connection
            connection = connectWithEngineRetry(item, connection, myGeneration)

            val code = connection.responseCode
            if (code == 416 && existing > 0) {
                // Sunucu "istenen aralik yok" diyor: dosya zaten tam inmis.
                finishSuccessfully(item)
                return
            }
            if (code !in 200..299) {
                item.status = "Hata: sunucu $code"
                return
            }

            // 206 = kaldigi yerden; 200 = sunucu araligi desteklemedi, bastan.
            val append = code == 206 && existing > 0
            val length = connection.contentLengthLong
            item.total = when {
                append && length > 0 -> existing + length
                length > 0 -> length
                else -> item.total
            }
            item.downloaded = if (append) existing else 0L
            writeMeta(item)
            // Yer kontrolu: indirme sirasinda motorun kopyasi da diskte durur (bitince silinir),
            // yani kalan boyutun yaklasik 2 kati + 300 MB bos yer gerekir.
            val remaining = (item.total - item.downloaded).coerceAtLeast(0L)
            val free = runCatching { item.partFile.parentFile?.usableSpace ?: Long.MAX_VALUE }
                .getOrDefault(Long.MAX_VALUE)
            // Kaldigi yerden devam ederken motor kopyasinin cogu zaten diskte: tek kat yeter.
            val factor = if (item.downloaded > 0) 1 else 2
            if (remaining > 0 && free < remaining * factor + 300L * 1024 * 1024) {
                item.status = "Yeterli boş alan yok: ${formatGb(remaining * factor)} gerekiyor, ${formatGb(free)} boş"
                item.paused = true
                return
            }
            item.status = "İniyor"

            connection.inputStream.use { input ->
                FileOutputStream(item.partFile, append).use { output ->
                    val buffer = ByteArray(512 * 1024)
                    while (true) {
                        if (item.cancelled || item.paused || item.generation != myGeneration) break
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        item.downloaded += read
                    }
                    output.flush()
                }
            }

            when {
                item.generation != myGeneration -> Unit // yerine yenisi basladi
                item.cancelled -> item.status = "İptal edildi"
                item.paused -> item.status = if (item.heldByPlayback) HELD_STATUS else "Duraklatıldı"
                item.total > 0 && item.downloaded < item.total -> {
                    item.status = "Bağlantı kesildi — devam et'e bas"
                    item.paused = true
                }
                else -> finishSuccessfully(item)
            }
        } catch (e: Exception) {
            when {
                item.generation != myGeneration -> Unit
                item.cancelled -> item.status = "İptal edildi"
                item.paused -> item.status = if (item.heldByPlayback) HELD_STATUS else "Duraklatıldı"
                else -> {
                    // Yarim kalan kisim korunuyor; devam et ile surdurulebilir.
                    item.status = "Hata: " + (e.message ?: "bilinmeyen") + " — devam et'e bas"
                    item.paused = true
                }
            }
        } finally {
            statsJob.cancel()
            runCatching { connection?.disconnect() }
            if (item.generation == myGeneration) {
                item.connection = null
                item.speedBps = 0
                item.finished = !item.paused
            }
            if (item.completed) {
                withContext(Dispatchers.Main) { active.remove(item) }
                // Dosya artik Indirilenler'de: motorun ayni dosya icin tuttugu kopyayi sil
                // (yoksa telefonda iki kopya kaliyordu).
                removeEngineCopy(item.url, except = item)
            }
            if (item.generation == myGeneration && !item.isRunning) {
                startNextQueued(item.url, except = item)
            }
            updateService()
        }
    }

    /**
     * Motor arkada kapatilmis olabilir; uygulama acilinca yeniden baslamasi 1-3 sn surer.
     * Yerel motora baglanamazsa birkac kez bekleyip tekrar dene.
     */
    private suspend fun connectWithEngineRetry(
        item: ActiveDownload,
        first: HttpURLConnection,
        myGeneration: Int,
    ): HttpURLConnection {
        var attempt = 0
        var conn = first
        while (true) {
            try {
                conn.connect()
                return conn
            } catch (e: java.net.ConnectException) {
                val local = conn.url.host == "127.0.0.1" || conn.url.host == "localhost"
                if (!local || attempt >= 10 || item.paused || item.cancelled ||
                    item.generation != myGeneration
                ) throw e
                attempt++
                delay(1_000)
                val existing = if (item.partFile.exists()) item.partFile.length() else 0L
                conn = (URL(item.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 120_000
                    instanceFollowRedirects = true
                    setRequestProperty("Accept-Encoding", "identity")
                    if (existing > 0) setRequestProperty("Range", "bytes=$existing-")
                }
                item.connection = conn
            }
        }
    }

    // ---------------------------------------------------------------- torrent

    private val torrentUrlPattern = Regex("^(https?://[^/]+)/([0-9a-fA-F]{40})/")

    /** Motor adresinden (sunucu, torrent kimligi). Torrent degilse null. */
    private fun torrentOf(url: String): Pair<String, String>? =
        torrentUrlPattern.find(url)?.let { it.groupValues[1] to it.groupValues[2].lowercase(Locale.US) }

    /**
     * Motorun bu torrent icin diske yazdigi kopyayi siler. Ayni torrentten hala inen baska
     * bir bolum varsa dokunmaz; torrent su an izleniyorsa motor zaten silmeyi reddeder.
     */
    /** Motor kopyayi sildiyse true. */
    private suspend fun removeEngineCopy(url: String, except: ActiveDownload? = null): Boolean {
        val (base, hash) = torrentOf(url) ?: return false
        // Ayni paketten bitmemis baska bolum varsa (inen, sirada, bekletilen ya da duraklatilmis)
        // ya da paket izleniyorsa silme: yoksa sonraki bolum torrenti bastan bulmak zorunda kalir.
        val sameTorrent = active.any {
            it !== except && !it.completed && torrentOf(it.url)?.second == hash
        }
        if (hash == playbackHash && !sameTorrent) {
            // Paket izleniyor: izleme bitince sil (onPlaybackStopped).
            pendingEngineRemoval.add(url)
            return false
        }
        if (sameTorrent) return false
        return withContext(Dispatchers.IO) {
            runCatching {
                val conn = (URL("$base/$hash/remove?deleteFiles=1").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 3_000
                    readTimeout = 10_000
                }
                try {
                    val ok = conn.responseCode in 200..299
                    val body = if (ok) conn.inputStream.bufferedReader().use { it.readText() } else ""
                    ok && !body.contains("\"removed\":false")
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
        }
    }

    /** Ayni torrentten sirada bekleyen ilk indirmeyi baslatir. */
    private suspend fun startNextQueued(url: String, except: ActiveDownload? = null) {
        val hash = torrentOf(url)?.second ?: return
        withContext(Dispatchers.Main) {
            val next = active.lastOrNull {
                it !== except && it.queued && torrentOf(it.url)?.second == hash
            } ?: return@withContext
            start(next)
        }
    }

    private fun finishSuccessfully(item: ActiveDownload) {
        if (item.total > 0 && item.partFile.length() != item.total) {
            if (item.partFile.length() > item.total) {
                // Bozuk/fazla dosya: devam et bastan indirsin, yoksa hep ayni yere takilir.
                item.partFile.delete()
                item.downloaded = 0
            }
            item.status = "Eksik indi — devam et'e bas"
            item.paused = true
            return
        }
        if (!runCatching { item.partFile.renameTo(item.finalFile) }.getOrDefault(false)) {
            item.status = "Hata: dosya taşınamadı — devam et'e bas"
            item.paused = true
            return
        }
        item.watchRef?.let { ref -> runCatching { watchOf(item.finalFile).writeText(ref) } }
        metaOf(item.partFile).delete()
        legacyLengthOf(item.partFile).delete()
        item.status = "Bitti"
        item.completed = true
        item.subtitleQuery?.let { query ->
            val video = item.finalFile
            scope.launch { refreshSubtitlesByHash(video, query) }
        }
    }

    /**
     * Indirme bitince dosyanin OpenSubtitles parmak izi (boyut + ilk/son 64 KB) hesaplanir ve
     * eklentiden bu parmak izine gore altyazi istenir. Eklenti once tam bu dosya icin yapilmis
     * altyazilari verir; boylece baska surume ait (kayan, konusma atlayan) altyazi kalmaz.
     * Sonuc gelirse bastaki altyazilarin yerine bunlar yazilir.
     */
    private suspend fun refreshSubtitlesByHash(video: File, query: SubtitleQuery) {
        val hash = runCatching { openSubtitlesHash(video) }.getOrNull() ?: return
        val size = video.length()
        val subs = runCatching {
            val url = URL(
                "https://opensubtitles-v3.strem.io/subtitles/${query.type}/${query.id}/" +
                    "videoHash=$hash&videoSize=$size.json",
            )
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 8_000
                readTimeout = 15_000
            }
            try {
                if (conn.responseCode !in 200..299) return
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val array = JSONObject(body).optJSONArray("subtitles") ?: return
                val wanted = mapOf("tur" to "tur", "tr" to "tur", "eng" to "eng", "en" to "eng")
                val perLang = mutableMapOf<String, Int>()
                val result = mutableListOf<SubtitleSource>()
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val lang = wanted[obj.optString("lang").lowercase(Locale.US)] ?: continue
                    val subUrl = obj.optString("url").takeIf { it.isNotBlank() } ?: continue
                    val count = perLang[lang] ?: 0
                    if (count >= 3) continue
                    perLang[lang] = count + 1
                    result += SubtitleSource(subUrl, lang)
                }
                result
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
        if (subs.isNullOrEmpty() || !video.exists()) return
        // Eskileri sil, uyanlari indir.
        subtitlesFor(video).forEach { it.first.delete() }
        downloadSubtitles(video, subs)
    }

    /** OpenSubtitles parmak izi: dosya boyutu + ilk ve son 64 KB'in 64 bitlik toplamlari. */
    private fun openSubtitlesHash(file: File): String? {
        val chunk = 64 * 1024
        val length = file.length()
        if (length < chunk * 2L) return null
        var hash = length
        java.io.RandomAccessFile(file, "r").use { raf ->
            val buffer = ByteArray(chunk)
            for (offset in longArrayOf(0L, length - chunk)) {
                raf.seek(offset)
                raf.readFully(buffer)
                val longs = java.nio.ByteBuffer.wrap(buffer)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .asLongBuffer()
                while (longs.hasRemaining()) hash += longs.get()
            }
        }
        return String.format(Locale.US, "%016x", hash)
    }

    /**
     * Torrent motorundan hiz, kaynak sayisi ve gercek indirilen miktari ceker.
     * Dosya numarasi biliniyorsa dosyaya ozel istatistik kullanilir (streamProgress):
     * sezon paketlerinde torrentin tamaminin degil, sadece bu bolumun ilerlemesi gorunsun.
     */
    private suspend fun pollStats(item: ActiveDownload) {
        val match = Regex("^(https?://[^/]+)/([0-9a-fA-F]{40})/(-?\\d+)").find(item.url) ?: return
        val base = match.groupValues[1]
        val infoHash = match.groupValues[2]
        val fileIdx = match.groupValues[3].toIntOrNull() ?: -1
        val statsUrl = if (fileIdx >= 0) "$base/$infoHash/$fileIdx/stats.json" else "$base/$infoHash/stats.json"
        while (true) {
            runCatching {
                val conn = (URL(statsUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1500
                    readTimeout = 2500
                }
                try {
                    if (conn.responseCode == 200) {
                        val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                        item.speedBps = json.optDouble("downloadSpeed", 0.0).toLong()
                        item.peers = json.optInt("peers", 0)
                        val streamLen = json.optLong("streamLen", 0L)
                        val streamProgress = json.optDouble("streamProgress", -1.0)
                        item.torrentDownloaded = if (fileIdx >= 0 && streamLen > 0 && streamProgress >= 0.0) {
                            (streamProgress.coerceIn(0.0, 1.0) * streamLen).toLong()
                        } else {
                            json.optLong("downloaded", 0L)
                        }
                    }
                } finally {
                    conn.disconnect()
                }
            }
            delay(1500)
        }
    }

    // ---------------------------------------------------------------- altyazi

    /**
     * Altyazilari videonun yanina kaydeder: "S01E01 - Bolum.tur.1.srt" gibi.
     * Video oynatilirken ayni adla baslayan altyazilar otomatik listeye eklenir.
     */
    private fun downloadSubtitles(finalFile: File, subtitles: List<SubtitleSource>) {
        if (subtitles.isEmpty()) return
        val base = finalFile.nameWithoutExtension
        val dir = finalFile.parentFile ?: return
        scope.launch {
            val counters = mutableMapOf<String, Int>()
            for (sub in subtitles) {
                val lang = sub.lang.lowercase(Locale.US)
                val n = (counters[lang] ?: 0) + 1
                counters[lang] = n
                val ext = Regex("\\.(srt|vtt|ass|ssa|sub)(\\?|$)", RegexOption.IGNORE_CASE)
                    .find(sub.url)?.groupValues?.get(1)?.lowercase(Locale.US) ?: "srt"
                val target = File(dir, "$base.$lang.$n.$ext")
                if (target.exists()) continue
                runCatching {
                    val conn = (URL(sub.url).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 10_000
                        readTimeout = 20_000
                        instanceFollowRedirects = true
                    }
                    try {
                        if (conn.responseCode in 200..299) {
                            conn.inputStream.use { input ->
                                FileOutputStream(target).use { input.copyTo(it) }
                            }
                        }
                    } finally {
                        conn.disconnect()
                    }
                }.onFailure { target.delete() }
            }
        }
    }

    /** Videonun yanindaki altyazi dosyalari: (dosya, dil kodu). */
    fun subtitlesFor(video: File): List<Pair<File, String>> {
        val base = video.nameWithoutExtension
        val dir = video.parentFile ?: return emptyList()
        val pattern = Regex("^" + Regex.escape(base) + "\\.([a-z]{2,3})\\.\\d+\\.(srt|vtt|ass|ssa|sub)$", RegexOption.IGNORE_CASE)
        return dir.listFiles()
            ?.mapNotNull { f -> pattern.find(f.name)?.let { f to it.groupValues[1].lowercase(Locale.US) } }
            ?.sortedBy { it.first.name }
            ?: emptyList()
    }

    // ---------------------------------------------------------------- liste

    /**
     * Indirilenler, klasorlere gore gruplanmis halde.
     * Diziler once (alfabetik), sonra Filmler.
     */
    fun groups(context: Context): List<DownloadGroup> {
        val dir = root(context)
        val children = dir.listFiles() ?: return emptyList()
        val result = mutableListOf<DownloadGroup>()

        val folders = children.filter { it.isDirectory }.sortedBy { it.name.lowercase(Locale.getDefault()) }
        for (folder in folders) {
            val files = folder.listFiles()
                ?.let { toEntries(it.toList()) }
                ?.sortedBy { it.displayName.lowercase(Locale.getDefault()) }
                ?: emptyList()
            if (files.isEmpty()) continue
            result.add(
                DownloadGroup(
                    name = folder.name,
                    isSeries = folder.name != MOVIES_FOLDER,
                    files = files,
                )
            )
        }

        // Eski surumden kalan, klasorsuz dosyalar
        val loose = toEntries(children.toList()).sortedByDescending { it.file.lastModified() }
        if (loose.isNotEmpty()) {
            result.add(DownloadGroup(name = "Diğer", isSeries = false, files = loose))
        }

        return result.sortedBy { if (it.name == MOVIES_FOLDER) 1 else 0 }
    }

    /**
     * Klasordeki video dosyalarini listeye cevirir. Altyazi ve yardimci dosyalar gizlenir;
     * su an listede (ustte) gosterilen indirmeler de burada tekrar gosterilmez.
     */
    private fun toEntries(files: List<File>): List<DownloadFile> {
        val activePaths = active.map { it.partFile.absolutePath }.toSet()
        return files
            .filter { it.isFile }
            .filter { f -> VIDEO_SUFFIXES.any { f.name.endsWith(it) } || isLegacyVideo(f) }
            .filter { it.absolutePath !in activePaths }
            .map { f ->
                val partial = f.name.endsWith(PART_SUFFIX)
                DownloadFile(
                    file = f,
                    size = f.length(),
                    isPartial = partial,
                    total = if (partial) savedTotal(f) else null,
                    canResume = partial && readMeta(f)?.optString("url")?.isNotBlank() == true,
                )
            }
    }

    /** Ilk surumlerde uzantisiz/farkli adla kaydedilmis videolar. */
    private fun isLegacyVideo(f: File): Boolean {
        val n = f.name.lowercase(Locale.US)
        val helper = listOf(META_SUFFIX, LEGACY_LENGTH_SUFFIX, WATCH_SUFFIX, ".srt", ".vtt", ".ass", ".ssa", ".sub")
        return helper.none { n.endsWith(it) } && f.length() > 5L * 1024 * 1024
    }

    /** Listeden silme: video, yarim dosya, yardimci dosyalar ve altyazilar. */
    fun delete(file: File): Boolean {
        // Yarim kalan indirmenin motorda kalan kopyasini da sil (adres .meta'da).
        val url = if (file.name.endsWith(PART_SUFFIX)) readMeta(file)?.optString("url") else null
        val deleted = deleteFiles(file)
        if (!url.isNullOrBlank()) scope.launch { removeEngineCopy(url) }
        updateService()
        return deleted
    }

    private fun deleteFiles(file: File): Boolean = try {
        val parent = file.parentFile
        val videoFinal = if (file.name.endsWith(PART_SUFFIX)) finalOf(file) else file
        metaOf(partOf(videoFinal)).delete()
        legacyLengthOf(partOf(videoFinal)).delete()
        watchOf(videoFinal).delete()
        subtitlesFor(videoFinal).forEach { it.first.delete() }
        partOf(videoFinal).delete()
        val deleted = if (file.exists()) file.delete() else true
        if (parent != null && parent.name != FOLDER) {
            if ((parent.listFiles()?.size ?: 0) == 0) parent.delete()
        }
        deleted
    } catch (_: Exception) {
        false
    }

    // ---------------------------------------------------------------- servis

    /** Calisan indirme varsa arka plan servisini acar; yoksa servis kendini kapatir. */
    private fun updateService() {
        val context = appContext ?: return
        val anyRunning = active.any { it.isRunning }
        if (!anyRunning) return // servis kendi dongusunde bunu gorup kapanir
        runCatching {
            val intent = Intent(context, DownloadService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    // ---------------------------------------------------------------- yazi

    fun readableSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB", "TB")
        var value = bytes.toDouble() / 1024.0
        var index = 0
        while (value >= 1024.0 && index < units.size - 1) {
            value /= 1024.0
            index++
        }
        return String.format(Locale.US, "%.1f %s", value, units[index])
    }

    /** "142.0 MB / 1.4 GB (%10) · 2.1 MB/s · 34 kaynak" gibi bir satir. */
    fun progressText(item: ActiveDownload): String {
        val shown = item.shownBytes
        val parts = mutableListOf<String>()
        parts += if (item.total > 0) {
            val percent = (shown * 100 / item.total).toInt().coerceIn(0, 100)
            readableSize(shown) + " / " + readableSize(item.total) + " (%" + percent + ")"
        } else {
            readableSize(shown)
        }
        if (item.isRunning && item.speedBps > 0) parts += readableSize(item.speedBps) + "/s"
        if (item.isRunning && item.peers > 0) parts += "${item.peers} kaynak"
        return parts.joinToString("  ·  ")
    }

    /** Bildirim icin kisa ozet. */
    fun notificationSummary(): Pair<String, String>? {
        val running = active.filter { it.isRunning }
        if (running.isEmpty()) return null
        val first = running.first()
        val title = if (running.size == 1) first.name else "${running.size} indirme sürüyor"
        val text = if (running.size == 1) {
            progressText(first)
        } else {
            val speed = running.sumOf { it.speedBps }
            first.name + "  ·  " + readableSize(speed) + "/s"
        }
        return title to text
    }
}
