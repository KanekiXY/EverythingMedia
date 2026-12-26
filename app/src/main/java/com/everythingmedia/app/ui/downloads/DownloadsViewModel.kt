package com.everythingmedia.app.ui.downloads

import android.content.Context
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.local.db.DownloadEntity
import com.everythingmedia.app.data.preferences.SettingsRepository
import com.everythingmedia.app.data.repository.DownloadRepository
import com.everythingmedia.app.domain.model.AdultContentPolicy
import com.everythingmedia.app.download.DownloadStorage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

/** Playable location for a completed download: a FileProvider URI or a SAF document URI. */
data class ResolvedDownload(
    val uri: Uri,
    val fileName: String,
)

@HiltViewModel
class DownloadsViewModel @Inject constructor(
    @ApplicationContext private val appContext: Context,
    private val repo: DownloadRepository,
    settingsRepository: SettingsRepository,
) : ViewModel() {
    val downloads: StateFlow<List<DownloadEntity>> = combine(
        repo.getAll(),
        settingsRepository.adultContentEnabled,
    ) { items, showAdult ->
        items.filter { item ->
            showAdult || !AdultContentPolicy.isAdultStored(
                item.rawType.ifBlank { item.mediaType.orEmpty() },
                item.isAdult,
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun pause(d: DownloadEntity) = viewModelScope.launch { repo.pause(d.id) }
    fun resume(d: DownloadEntity) = viewModelScope.launch { repo.resume(d) }
    fun cancel(d: DownloadEntity) = viewModelScope.launch { repo.cancel(d.id) }
    fun delete(d: DownloadEntity) = viewModelScope.launch { repo.delete(d.id) }
    fun retry(d: DownloadEntity) = viewModelScope.launch { repo.retry(d) }

    /**
     * Resolves the bytes for a completed download off the main thread (existence check, SAF
     * query, FileProvider URI creation). [onResult] is invoked on the main thread with null when
     * the file/document is gone or unreadable.
     */
    fun resolvePlayback(d: DownloadEntity, onResult: (ResolvedDownload?) -> Unit) {
        viewModelScope.launch {
            val resolved = try {
                when (val source = repo.resolveSource(d)) {
                    is DownloadStorage.DownloadSource.Local -> {
                        val uri = FileProvider.getUriForFile(
                            appContext,
                            "${appContext.packageName}.fileprovider",
                            source.file,
                        )
                        ResolvedDownload(uri, d.fileName)
                    }
                    is DownloadStorage.DownloadSource.TreeDocument ->
                        ResolvedDownload(source.uri, d.fileName)
                    null -> null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Download resolve playback failed id=%s reason=%s", d.id, e.message)
                null
            }
            onResult(resolved)
        }
    }
}
