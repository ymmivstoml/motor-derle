package com.stremio.mobile.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import java.util.concurrent.atomic.AtomicInteger

/**
 * Video acilisinin zaman cizelgesi (Logcat'te "StremioPerf" etiketiyle).
 * Oynaticinin motordan hangi parcayi ne zaman istedigini, ilk baytin ne kadar surede
 * geldigini ve motorun o sirada ne indirdigini yaziyor. Acilis neden uzun suruyor, bunu
 * gormek icin.
 */
object StartupTrace {
    const val TAG = "StremioPerf"

    @Volatile private var startMs = 0L
    @Volatile private var active = false
    @Volatile private var statsThread: Thread? = null
    @Volatile private var tapMs = 0L

    /** Kaynaga dokunuldugu an (oynatici yuklenmeden once gecen sureyi gormek icin). */
    fun markTap() {
        tapMs = SystemClock.elapsedRealtime()
    }

    fun elapsed(): Long = SystemClock.elapsedRealtime() - startMs

    fun log(message: String) {
        if (!active) return
        Log.i(TAG, "+${elapsed()}ms $message")
    }

    fun begin(uri: Uri) {
        startMs = SystemClock.elapsedRealtime()
        active = true
        val sinceTap = if (tapMs > 0) startMs - tapMs else -1
        Log.i(TAG, "+0ms ---- yukleme basladi (kaynaga dokunmadan bu yana ${sinceTap}ms): ${uri.toString().substringBefore('?')}")
        statsThread?.interrupt()
        val match = Regex("^(https?://[^/]+)/([0-9a-fA-F]{40})/(-?\\d+)").find(uri.toString()) ?: return
        val (base, hash, idx) = match.destructured
        val statsUrl = if ((idx.toIntOrNull() ?: -1) >= 0) "$base/$hash/$idx/stats.json" else "$base/$hash/stats.json"
        statsThread = Thread {
            try {
                while (active && !Thread.currentThread().isInterrupted && elapsed() < 180_000) {
                    Thread.sleep(2_000)
                    val body = runCatching {
                        val c = java.net.URL(statsUrl).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 1_500
                        c.readTimeout = 1_500
                        try { c.inputStream.bufferedReader().use { it.readText() } } finally { c.disconnect() }
                    }.getOrNull() ?: continue
                    val j = runCatching { org.json.JSONObject(body) }.getOrNull() ?: continue
                    val mb = j.optDouble("downloaded", 0.0) / 1_048_576.0
                    val speed = j.optDouble("downloadSpeed", 0.0) / 1_048_576.0
                    log(
                        "motor: indirilen=%.1fMB hiz=%.2fMB/s es=%d dosyaIlerleme=%.3f".format(
                            mb, speed, j.optInt("peers", 0), j.optDouble("streamProgress", 0.0)
                        )
                    )
                }
            } catch (_: InterruptedException) {
            }
        }.apply { isDaemon = true; start() }
    }

    fun end(reason: String) {
        if (!active) return
        log("---- $reason")
        active = false
        statsThread?.interrupt()
        statsThread = null
    }
}

/** Motor (127.0.0.1) isteklerini olcen veri kaynagi. Davranisi degistirmez, sadece yazar. */
class TracingDataSource(private val upstream: DataSource) : DataSource {
    private var id = 0
    private var openedAt = 0L
    private var firstByteLogged = false
    private var bytesRead = 0L
    private var traced = false

    override fun addTransferListener(transferListener: TransferListener) =
        upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        traced = dataSpec.uri.host == "127.0.0.1"
        if (!traced) return upstream.open(dataSpec)
        id = counter.incrementAndGet()
        openedAt = SystemClock.elapsedRealtime()
        firstByteLogged = false
        bytesRead = 0L
        StartupTrace.log("istek#$id ac: konum=${dataSpec.position / 1024}KB uzunluk=${dataSpec.length}")
        val length = upstream.open(dataSpec)
        StartupTrace.log("istek#$id cevap geldi (${SystemClock.elapsedRealtime() - openedAt}ms) toplam=${length / 1_048_576}MB")
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val n = upstream.read(buffer, offset, length)
        if (traced && n > 0) {
            bytesRead += n
            if (!firstByteLogged) {
                firstByteLogged = true
                StartupTrace.log("istek#$id ilk veri (${SystemClock.elapsedRealtime() - openedAt}ms)")
            }
        }
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        if (traced) {
            StartupTrace.log("istek#$id kapandi: ${bytesRead / 1024}KB okundu, ${SystemClock.elapsedRealtime() - openedAt}ms")
        }
        upstream.close()
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = TracingDataSource(upstream.createDataSource())
    }

    private companion object {
        val counter = AtomicInteger(0)
    }
}
