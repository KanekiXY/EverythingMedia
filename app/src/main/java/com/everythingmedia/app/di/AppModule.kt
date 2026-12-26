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
import javax.inject.Singleton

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

    @Provides
    @Singleton
    fun provideOkHttpClient(@ApplicationContext context: Context): OkHttpClient {
        val cacheDir = java.io.File(context.cacheDir, "http_cache")
        val cache = okhttp3.Cache(cacheDir, 50L * 1024 * 1024)
        return OkHttpClient.Builder()
            .cache(cache)
            .connectionPool(okhttp3.ConnectionPool(8, 5, TimeUnit.MINUTES))
            // Metadata/stream/catalog fan-out hits the same addon host concurrently; raise the
            // per-host cap above OkHttp's default of 5 so parallel providers are not serialized.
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

    @Provides
    @Singleton
    fun provideHttpClient(json: Json, okHttpClient: OkHttpClient): HttpClient =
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
