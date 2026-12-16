package com.stremio.mobile.data

import android.content.Context
import com.stremio.mobile.data.model.StreamSortCriterion

/** Kaynak listesinin varsayilan siralamasi. Listede degistirince de hatirlanir. */
object StreamSortPrefs {
    private const val FILE = "stream_sort_prefs"
    private const val KEY = "default_sort"

    fun get(context: Context): StreamSortCriterion {
        val raw = context.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
        return StreamSortCriterion.entries.firstOrNull { it.name == raw } ?: StreamSortCriterion.QUALITY
    }

    fun set(context: Context, criterion: StreamSortCriterion) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, criterion.name)
            .apply()
    }
}
