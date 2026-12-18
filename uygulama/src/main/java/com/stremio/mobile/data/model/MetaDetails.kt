package com.stremio.mobile.data.model

data class MetaDetails(
    val item: CatalogItem,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    /** Oyuncu isimleri (Cinemeta links). Fotografli liste icin [castPeople]. */
    val cast: List<String> = emptyList(),
    val director: List<String> = emptyList(),
    val runtime: String? = null,
    val year: String? = null,
    val trailer: String? = null,
    val isLoading: Boolean = false,
    val error: String? = null,
    /** Baslik logosu (meta.logo); yoksa baslik metni gosterilir. */
    val logo: String? = null,
    /** IMDb puani ("8.7"), meta.links "imdb" kategorisinden. */
    val imdbRating: String? = null,
    val writers: List<String> = emptyList(),
    /** Fotografli oyuncu listesi (TMDB eklentisinden); gelmezse isimlerden fotosuz. */
    val castPeople: List<Person> = emptyList(),
    /** Dis puanlar (IMDb, RT, Metacritic...). MDBList anahtari yoksa sadece IMDb. */
    val ratings: List<ExternalRating> = emptyList(),
    /** Izleme ilerlemesi 0..1 (meta.progress). */
    val progress: Float? = null,
    /** Kullanicinin puani (core rating_info): null = puan yok. */
    val ratingStatus: RatingStatus? = null,
    /** Kadro / puanlar arka planda yukleniyor mu. */
    val isEnriching: Boolean = false,
)

/** Oyuncu / yonetmen / senarist. [role]: "cast", "director", "writer". */
data class Person(
    val name: String,
    val character: String? = null,
    val photo: String? = null,
    val tmdbId: Int? = null,
    val role: String = "cast",
)

/**
 * Bir sitedeki puan. [source]: imdb, tomatoes, popcorn, metacritic, letterboxd, tmdb, trakt.
 * [value] gosterilecek metin ("8.7", "91%"), [score] 0..100 (renk icin; bilinmiyorsa null).
 */
data class ExternalRating(
    val source: String,
    val label: String,
    val value: String,
    val score: Int?,
    val url: String?,
)

/** Kullanicinin core'daki puani (stremio.core.types.Rating). */
enum class RatingStatus { WATCHED, LIKED, LOVED }

/** Bir kisinin filmleri / dizileri. [isFuzzy] = kesin filmografi degil, arama sonucu. */
data class PersonWorks(
    val photo: String? = null,
    val bio: String? = null,
    val movies: List<CatalogItem> = emptyList(),
    val series: List<CatalogItem> = emptyList(),
    val isFuzzy: Boolean = false,
    val tmdbId: Int? = null,
    val knownFor: String? = null,
)
