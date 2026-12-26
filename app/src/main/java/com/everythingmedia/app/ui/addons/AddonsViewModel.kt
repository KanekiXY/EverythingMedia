package com.everythingmedia.app.ui.addons

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.everythingmedia.app.data.local.db.AddonEntity
import com.everythingmedia.app.data.local.db.RepoDao
import com.everythingmedia.app.data.local.db.RepoEntity
import com.everythingmedia.app.data.repository.AddonInstallResult
import com.everythingmedia.app.data.repository.AddonRepository
import com.everythingmedia.app.domain.model.AddonPreset
import com.everythingmedia.app.domain.model.AddonStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber
import javax.inject.Inject

data class PresetInstallState(
    val installing: Boolean = false,
    val installed: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class AddonsViewModel @Inject constructor(
    private val addonRepository: AddonRepository,
    private val repoDao: RepoDao,
) : ViewModel() {
    val addons: StateFlow<List<AddonEntity>> = addonRepository.addons
    val statuses: StateFlow<Map<String, AddonStatus>> = addonRepository.statuses

    val repos: StateFlow<List<RepoEntity>> = repoDao.getAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _presetStates = MutableStateFlow<Map<String, PresetInstallState>>(emptyMap())
    val presetStates: StateFlow<Map<String, PresetInstallState>> = _presetStates.asStateFlow()

    fun addAddon(url: String) {
        if (url.isBlank()) return
        viewModelScope.launch { addonRepository.addAddon(url) }
    }

    fun installPreset(preset: AddonPreset) {
        if (_presetStates.value[preset.id]?.installing == true) return
        _presetStates.update { it + (preset.id to PresetInstallState(installing = true)) }
        viewModelScope.launch {
            val result = try {
                addonRepository.installPreset(preset)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                AddonInstallResult(addon = null, errorMessage = e.message ?: "Could not install addon")
            }
            _presetStates.update { states ->
                if (result.errorMessage == null && result.addon != null) {
                    states + (preset.id to PresetInstallState(installed = true))
                } else {
                    states + (
                        preset.id to PresetInstallState(
                            installed = false,
                            error = result.errorMessage ?: "Could not install addon",
                        )
                    )
                }
            }
        }
    }

    fun removeAddon(id: String) {
        addonRepository.removeAddon(id)
    }

    fun toggleAddon(addon: AddonEntity) {
        addonRepository.toggleAddon(addon)
    }

    fun inspect(addon: AddonEntity) {
        viewModelScope.launch { addonRepository.inspect(addon) }
    }

    /**
     * Stores a CloudStream repository descriptor. Plugin fetching/execution is not implemented in
     * this build; entries are validated, persisted, toggleable and removable.
     */
    fun addRepo(rawUrl: String): Boolean {
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return false
        val canonical = parsed.toString().trimEnd('/')
        val id = canonical
        val entity = RepoEntity(
            id = id,
            name = parsed.host.ifBlank { "Repository" },
            repoUrl = canonical,
            isEnabled = true,
        )
        viewModelScope.launch {
            try {
                repoDao.insert(entity)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Repo insert failed id=%s reason=%s", id, e.message)
            }
        }
        return true
    }

    fun removeRepo(id: String) {
        viewModelScope.launch {
            try {
                repoDao.deleteById(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Repo delete failed id=%s reason=%s", id, e.message)
            }
        }
    }

    fun toggleRepo(repo: RepoEntity) {
        viewModelScope.launch {
            try {
                repoDao.update(repo.copy(isEnabled = !repo.isEnabled))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Repo toggle failed id=%s reason=%s", repo.id, e.message)
            }
        }
    }
}
