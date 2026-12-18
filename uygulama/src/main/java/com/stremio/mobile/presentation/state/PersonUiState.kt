package com.stremio.mobile.presentation.state

import com.stremio.mobile.data.model.PersonWorks

/** Kisi sayfasi (oyuncu / yonetmen filmografisi). */
data class PersonUiState(
    val name: String,
    val role: String = "cast",
    val photo: String? = null,
    val isLoading: Boolean = true,
    val works: PersonWorks? = null,
    val error: String? = null,
)
