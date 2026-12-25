package com.everythingmedia.app.player

import com.everythingmedia.app.data.security.SecureTokenStore
import com.everythingmedia.app.util.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject
import javax.inject.Singleton

data class SubtitleResult(
    val id: String,
    val language: String,
    val fileId: String,
    val downloadUrl: String = "",
    val release: String? = null,
    val hearingImpaired: Boolean = false,
    val forced: Boolean = false,
)

@Singleton
class OpenSubtitlesClient @Inject constructor(
    private val client: OkHttpClient,
    private val tokenStore: SecureTokenStore,
    private val json: Json,
) {
    suspend fun search(
        imdbId: String?,
        season: Int?,
        episode: Int?,
        language: String? = null,
        apiKey: String? = null,
    ): List<SubtitleResult> = withContext(Dispatchers.IO) {
        if (imdbId.isNullOrBlank()) return@withContext emptyList()
        val key = apiKey?.takeIf { it.isNotBlank() }
            ?: tokenStore.get(SecureTokenStore.OPENSUBTITLES_API_KEY)
            ?: return@withContext emptyList()
        val numericImdb = imdbId.trim()
            .removePrefix("tt")
            .takeWhile { it.isDigit() }
        if (numericImdb.isBlank()) return@withContext emptyList()
        val url = try {
            "https://api.opensubtitles.com/api/v1/subtitles".toHttpUrl().newBuilder()
                .addQueryParameter("imdb_id", numericImdb)
                .apply {
                    if (season != null) addQueryParameter("season_number", season.toString())
                    if (episode != null) addQueryParameter("episode_number", episode.toString())
                    if (!language.isNullOrBlank()) addQueryParameter("languages", language)
                }
                .build()
        } catch (_: Exception) {
            return@withContext emptyList()
        }
        val request = Request.Builder()
            .url(url)
            .header("Api-Key", key)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .build()
        try {
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) return@withContext emptyList()
                val body = response.body?.string() ?: return@withContext emptyList()
                val root = json.parseToJsonElement(body) as? JsonObject ?: return@withContext emptyList()
                val data = root["data"] as? JsonArray ?: return@withContext emptyList()
                data.mapNotNull { el ->
                    val attrs = el as? JsonObject ?: return@mapNotNull null
                    val attributes = attrs["attributes"] as? JsonObject ?: return@mapNotNull null
                    val files = attributes["files"] as? JsonArray
                    val firstFile = files?.firstOrNull() as? JsonObject
                    val fileId = firstFile?.get("file_id")?.jsonPrimitive?.contentOrNull
                        ?: return@mapNotNull null
                    val lang = attributes["language"]?.jsonPrimitive?.contentOrNull ?: "und"
                    val release = attributes["release"]?.jsonPrimitive?.contentOrNull
                    val hi = attributes["hearing_impaired"]?.jsonPrimitive?.contentOrNull
                        ?.toBooleanStrictOrNull() ?: false
                    val forced = attributes["forced"]?.jsonPrimitive?.contentOrNull
                        ?.toBooleanStrictOrNull() ?: false
                    SubtitleResult(
                        id = fileId,
                        language = lang,
                        fileId = fileId,
                        release = release,
                        hearingImpaired = hi,
                        forced = forced,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun downloadLink(fileId: String, apiKey: String? = null): String? = withContext(Dispatchers.IO) {
        val key = apiKey?.takeIf { it.isNotBlank() }
            ?: tokenStore.get(SecureTokenStore.OPENSUBTITLES_API_KEY)
            ?: return@withContext null
        try {
            val payload = buildJsonObject {
                val numeric = fileId.toLongOrNull()
                if (numeric != null) put("file_id", numeric) else put("file_id", JsonPrimitive(fileId))
            }
            val request = Request.Builder()
                .url("https://api.opensubtitles.com/api/v1/download")
                .header("Api-Key", key)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "application/json")
                .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(request).await().use { response ->
                if (!response.isSuccessful) return@withContext null
                val respBody = response.body?.string() ?: return@withContext null
                val root = json.parseToJsonElement(respBody).jsonObject
                root["link"]?.jsonPrimitive?.contentOrNull
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    companion object {
        private const val USER_AGENT = "EverythingMedia/1.0 (Android)"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
