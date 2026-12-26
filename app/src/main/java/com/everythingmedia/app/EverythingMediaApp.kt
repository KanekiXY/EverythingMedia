package com.everythingmedia.app

import android.app.Application
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.everythingmedia.app.data.repository.AddonRepository
import dagger.Lazy
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import timber.log.Timber
import javax.inject.Inject

@HiltAndroidApp
class EverythingMediaApp : Application(), Configuration.Provider, SingletonImageLoader.Factory {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    /**
     * Lazily resolved so the addon/HTTP/DB dependency graph (OkHttp, Ktor, Room) is constructed
     * off the main thread during startup instead of blocking Application.onCreate().
     */
    @Inject
    lateinit var addonRepository: Lazy<AddonRepository>

    @Inject
    lateinit var okHttpClient: OkHttpClient

    private val startupScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .setMinimumLoggingLevel(if (BuildConfig.DEBUG) android.util.Log.DEBUG else android.util.Log.WARN)
            .build()

    override fun onCreate() {
        super.onCreate()
        // Keep diagnostics (including per-addon search raw counts) visible in release builds.
        Timber.plant(Timber.DebugTree())
        // Register addon providers off the main thread: HomeViewModel collects
        // sourceManager.providers and refreshes as soon as they arrive.
        startupScope.launch {
            try {
                addonRepository.get()
            } catch (e: Exception) {
                Timber.w(e, "Addon repository startup initialization failed reason=%s", e.message)
            }
        }
    }

    /**
     * Shared Coil image pipeline: bounded memory cache + disk cache and the app's OkHttp client
     * (shared connection pool / HTTP cache) so posters, backdrops and episode thumbnails are
     * reused across screens and survive process restarts via the disk cache.
     */
    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .memoryCache {
                MemoryCache.Builder()
                    .maxSizePercent(context, 0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizePercent(0.03)
                    .build()
            }
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { okHttpClient }))
            }
            .build()
}
