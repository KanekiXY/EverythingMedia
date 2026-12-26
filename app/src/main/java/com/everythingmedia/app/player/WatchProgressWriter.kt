package com.everythingmedia.app.player

import com.everythingmedia.app.data.local.db.WatchProgressDao
import com.everythingmedia.app.data.local.db.WatchProgressEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Persists playback progress on an application-lifetime IO scope so writes complete even when the
 * player screen (and its ViewModel) is popped immediately after playback.
 */
@Singleton
class WatchProgressWriter @Inject constructor(
    private val watchProgressDao: WatchProgressDao,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun save(
        mediaId: String?,
        episodeId: String?,
        positionMs: Long,
        durationMs: Long,
        name: String,
        poster: String?,
        mediaType: String,
        providerId: String,
        rawType: String = "",
        isAdult: Boolean = false,
    ) {
        if (mediaId.isNullOrBlank()) return
        if (positionMs < 5_000L || durationMs <= 0L) return
        scope.launch {
            try {
                if (positionMs >= durationMs - 15_000L) {
                    watchProgressDao.delete(mediaId, episodeId)
                } else {
                    // Local downloads do not carry poster/media-type metadata; keep metadata
                    // already recorded for this title instead of overwriting it with blanks.
                    val existing = watchProgressDao.get(mediaId, episodeId)
                        ?: watchProgressDao.getLatestForMedia(mediaId)
                    watchProgressDao.upsert(
                        WatchProgressEntity(
                            mediaId = mediaId,
                            episodeId = episodeId,
                            positionMs = positionMs,
                            durationMs = durationMs,
                            updatedAt = System.currentTimeMillis(),
                            name = existing?.name?.takeIf { it.isNotBlank() } ?: name,
                            poster = poster?.takeIf { it.isNotBlank() } ?: existing?.poster,
                            mediaType = mediaType.ifBlank { existing?.mediaType.orEmpty() },
                            providerId = providerId.ifBlank { existing?.providerId.orEmpty() },
                            rawType = rawType.ifBlank { existing?.rawType.orEmpty() },
                            isAdult = isAdult || existing?.isAdult == true,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.w(e, "Watch progress save failed mediaId=%s reason=%s", mediaId, e.message)
            }
        }
    }
}
