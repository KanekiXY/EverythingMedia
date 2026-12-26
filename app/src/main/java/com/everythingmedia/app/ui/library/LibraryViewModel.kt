package com.everythingmedia.app.ui.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.local.db.LibraryDao
import com.everythingmedia.app.data.local.db.LibraryEntity
import com.everythingmedia.app.data.local.db.WatchlistDao
import com.everythingmedia.app.data.local.db.WatchlistEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.domain.model.AdultContentPolicy
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val libraryDao: LibraryDao,
    private val watchlistDao: WatchlistDao,
    settingsRepository: SettingsRepository,
) : ViewModel() {
    val library: StateFlow<List<LibraryEntity>> = combine(
        libraryDao.getAll(),
        settingsRepository.adultContentEnabled,
    ) { items, showAdult ->
        items.filter { item ->
            showAdult || !AdultContentPolicy.isAdultStored(
                item.rawType.ifBlank { item.type },
                item.isAdult,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val watchlist: StateFlow<List<WatchlistEntity>> = combine(
        watchlistDao.getAll(),
        settingsRepository.adultContentEnabled,
    ) { items, showAdult ->
        items.filter { item ->
            showAdult || !AdultContentPolicy.isAdultStored(
                item.rawType.ifBlank { item.type },
                item.isAdult,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun removeLibrary(item: LibraryEntity) {
        viewModelScope.launch { libraryDao.deleteById(item.id) }
    }

    fun removeWatchlist(item: WatchlistEntity) {
        viewModelScope.launch { watchlistDao.deleteById(item.id) }
    }
}
