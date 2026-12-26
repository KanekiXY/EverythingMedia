package com.everythingmedia.app.di

import android.content.Context
import androidx.room.Room
import com.everythingmedia.app.data.local.db.AppDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.ktor.client.*
import io.ktor.client.engine.okhttp.*
import io.ktor.client.plugins.contentnegotiation.*
import io.ktor.serialization.kotlinx.json.*
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Qualifier
import javax.inject.Singleton

/**
 * Addon traffic (manifest fetch + Ktor addon requests) uses this client: it deliberately has no
 * disk cache and no cross-request response reuse, so a cached response from one addon can never
 * be served to a different addon whose URL happens to match, and provider response state is
 * never shared. Media/image downloads keep the regular cached client.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class AddonClient

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideJson(): Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    /** Cached client for media/images/subtitles (Coil, downloads, OpenSubtitles). */
    @Provides
    @Singleton
    fun provideOkHttpClient(@ApplicationContext context: Context): OkHttpClient {
        val cacheDir = java.io.File(context.cacheDir, "http_cache")
        val cache = okhttp3.Cache(cacheDir, 50L * 1024 * 1024)
        return OkHttpClient.Builder()
            .cache(cache)
            .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 16
                }
            )
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.header("User-Agent") != null) {
                    chain.proceed(request)
                } else {
                    chain.proceed(
                        request.newBuilder()
                            .header("User-Agent", "EverythingMedia/1.0 (Android)")
                            .build()
                    )
                }
            }
            .build()
    }

    /**
     * Uncached client dedicated to addon transport. Metadata/stream/catalog fan-out hits the
     * same addon host concurrently, so the per-host cap is raised above OkHttp's default.
     */
    @Provides
    @Singleton
    @AddonClient
    fun provideAddonOkHttpClient(): OkHttpClient =
        OkHttpClient.Builder()
            // No shared response cache: provider responses must never leak across addons.
            .cache(null)
            .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
            .dispatcher(
                okhttp3.Dispatcher().apply {
                    maxRequests = 64
                    maxRequestsPerHost = 16
                }
            )
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.header("User-Agent") != null) {
                    chain.proceed(request)
                } else {
                    chain.proceed(
                        request.newBuilder()
                            .header("User-Agent", "EverythingMedia/1.0 (Android)")
                            .build()
                    )
                }
            }
            .build()

    @Provides
    @Singleton
    fun provideHttpClient(json: Json, @AddonClient okHttpClient: OkHttpClient): HttpClient =
        HttpClient(OkHttp) {
            expectSuccess = false
            engine { preconfigured = okHttpClient }
            install(ContentNegotiation) { json(json) }
        }

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "everything_media.db")
            .addMigrations(*AppDatabase.MIGRATIONS)
            .build()

    @Provides
    fun provideAddonDao(db: AppDatabase) = db.addonDao()

    @Provides
    fun provideRepoDao(db: AppDatabase) = db.repoDao()

    @Provides
    fun providePluginDao(db: AppDatabase) = db.pluginDao()

    @Provides
    fun provideLibraryDao(db: AppDatabase) = db.libraryDao()

    @Provides
    fun provideWatchProgressDao(db: AppDatabase) = db.watchProgressDao()

    @Provides
    fun provideDownloadDao(db: AppDatabase) = db.downloadDao()

    @Provides
    fun provideWatchlistDao(db: AppDatabase) = db.watchlistDao()

    @Provides
    fun provideCatalogCacheDao(db: AppDatabase) = db.catalogCacheDao()
}
