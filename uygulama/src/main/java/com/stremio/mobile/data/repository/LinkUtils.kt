package com.stremio.mobile.data.repository

import com.stremio.core.types.resource.Link
import com.stremio.core.types.resource.LinkPreview

/** Cinemeta links'teki IMDb puani ({name: "8.7", category: "imdb"}). */
@JvmName("imdbRatingOfPreviewLinks")
fun List<LinkPreview>.imdbRating(): String? =
    firstOrNull { it.category.equals("imdb", ignoreCase = true) }?.name.cleanRating()

@JvmName("imdbRatingOfMetaLinks")
fun List<Link>.imdbRating(): String? =
    firstOrNull { it.category.equals("imdb", ignoreCase = true) }?.name.cleanRating()

private fun String?.cleanRating(): String? =
    this?.trim()?.takeIf { it.isNotEmpty() && it != "N/A" && it != "0" && it != "0.0" && it.firstOrNull()?.isDigit() == true }
