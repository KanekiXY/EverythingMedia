package com.everythingmedia.app.ui.search

import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaType

/** Single snapshot of the Search screen state, including every addon's contributed items. */
data class SearchUiState(
    val query: String = "",
    val typeFilter: MediaType? = null,
    val results: List<MediaItem> = emptyList(),
    val isSearching: Boolean = false,
    val completedSources: Int = 0,
    val totalSources: Int = 0,
)
