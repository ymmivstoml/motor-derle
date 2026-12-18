package com.stremio.mobile.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Istege bagli veri anahtarlari (TMDB, MDBList). Telefonda (SharedPreferences) saklanir.
 * Bos birakilirsa uygulama anahtarsiz kaynaklarla (Cinemeta, TMDB eklentisi) calisir.
 */
object ApiKeysStore {
    private const val PREFS = "api_keys"
    private const val KEY_TMDB = "tmdb_token"
    private const val KEY_MDBLIST = "mdblist_key"
    private const val KEY_MDBLIST_BLOCKED_UNTIL = "mdblist_blocked_until"
    private const val KEY_TMDB_ADDON_BASE = "tmdb_addon_base"

    private var appContext: Context? = null
    private val tmdbState = MutableStateFlow("")
    private val mdblistState = MutableStateFlow("")

    /** TMDB "API Read Access Token" (Bearer) ya da 32 haneli v3 api_key. */
    val tmdbTokenFlow: StateFlow<String> = tmdbState.asStateFlow()
    val mdblistKeyFlow: StateFlow<String> = mdblistState.asStateFlow()

    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        tmdbState.value = prefs()?.getString(KEY_TMDB, "").orEmpty()
        mdblistState.value = prefs()?.getString(KEY_MDBLIST, "").orEmpty()
    }

    var tmdbToken: String
        get() = tmdbState.value
        set(value) {
            val clean = value.trim()
            tmdbState.value = clean
            prefs()?.edit()?.putString(KEY_TMDB, clean)?.apply()
        }

    var mdblistKey: String
        get() = mdblistState.value
        set(value) {
            val clean = value.trim()
            mdblistState.value = clean
            prefs()?.edit()
                ?.putString(KEY_MDBLIST, clean)
                // Yeni anahtar girildiyse eski "gunluk limit doldu" engeli kalkar.
                ?.remove(KEY_MDBLIST_BLOCKED_UNTIL)
                ?.apply()
        }

    /** MDBList gunluk limiti dolunca (HTTP 429) bu zamana (ms, UTC) kadar istek atilmaz. */
    var mdblistBlockedUntil: Long
        get() = prefs()?.getLong(KEY_MDBLIST_BLOCKED_UNTIL, 0L) ?: 0L
        set(value) {
            prefs()?.edit()?.putLong(KEY_MDBLIST_BLOCKED_UNTIL, value)?.apply()
        }

    /** En son bulunan kurulu TMDB eklentisinin adresi (sonraki acilista hemen kullanmak icin). */
    var tmdbAddonBase: String?
        get() = prefs()?.getString(KEY_TMDB_ADDON_BASE, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs()?.edit()?.putString(KEY_TMDB_ADDON_BASE, value.orEmpty())?.apply()
        }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
