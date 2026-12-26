package com.everythingmedia.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.player.PlayerPayload
import com.everythingmedia.app.player.PlayerPayloadCodec
import com.everythingmedia.app.player.PlayerScreen
import com.everythingmedia.app.ui.addons.AddonsScreen
import com.everythingmedia.app.ui.detail.DetailScreen
import com.everythingmedia.app.ui.downloads.DownloadsScreen
import com.everythingmedia.app.ui.home.HomeScreen
import com.everythingmedia.app.ui.library.LibraryScreen
import com.everythingmedia.app.ui.navigation.MainBottomBar
import com.everythingmedia.app.ui.search.SearchScreen
import com.everythingmedia.app.ui.settings.SettingsScreen
import com.everythingmedia.app.ui.theme.EverythingMediaTheme
import dagger.hilt.android.AndroidEntryPoint
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    private var pendingDeepLink by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingDeepLink = parseDeepLink(intent?.data)
        setContent {
            EverythingMediaTheme {
                RequestNotificationPermission()
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    AppNavHost(
                        deepLink = pendingDeepLink,
                        onDeepLinkHandled = { pendingDeepLink = null },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        pendingDeepLink = parseDeepLink(intent.data)
    }

    /**
     * Maps external stremio:// and cloudstreamrepo:// links to safe internal routes.
     * Returns null for unknown/malformed links; only validated segments are interpolated.
     */
    private fun parseDeepLink(uri: Uri?): String? {
        if (uri == null) return null
        return when (uri.scheme?.lowercase()) {
            "stremio" -> parseStremioLink(uri)
            "cloudstreamrepo" -> parseCloudStreamRepoLink(uri)
            else -> null
        }
    }

    private fun parseStremioLink(uri: Uri): String? {
        val segments = buildList {
            uri.host?.takeIf { it.isNotBlank() && !it.contains('.') }?.let { add(it) }
            addAll(uri.pathSegments.filter { it.isNotBlank() })
        }
        val first = segments.firstOrNull()?.lowercase() ?: return null
        return when (first) {
            "detail" -> {
                if (segments.size < 3) return null
                val type = sanitizeType(segments[1]) ?: return null
                val id = segments[2].trim()
                if (id.isBlank() || id.length > 256) return null
                "detail/${Uri.encode(type)}/${Uri.encode(id)}"
            }
            "search" -> {
                val query = uri.getQueryParameter("search")
                    ?: uri.getQueryParameter("q")
                    ?: uri.getQueryParameter("query")
                if (query.isNullOrBlank()) "search" else "search?q=${Uri.encode(query.take(200))}"
            }
            "player" -> {
                val rawUrl = uri.getQueryParameter("url")?.trim().orEmpty()
                // Only allow http(s) streams from external deep links; never local file/content URIs.
                val parsed = rawUrl.toHttpUrlOrNull() ?: return null
                val title = uri.getQueryParameter("title")
                    ?.take(200)
                    ?.replace(CONTROL_CHARS_REGEX, " ")
                    ?.trim()
                    .orEmpty()
                val payload = PlayerPayload(url = parsed.toString(), title = title)
                "player?payload=${Uri.encode(PlayerPayloadCodec.encode(payload))}"
            }
            "addons", "addon" -> "addons"
            "library" -> "library"
            "downloads" -> "downloads"
            "settings" -> "settings"
            "home" -> "home"
            else -> null
        }
    }

    private fun parseCloudStreamRepoLink(uri: Uri): String? {
        val raw = uri.toString().substringAfter(':', "").trimStart('/').trim()
        if (raw.isBlank()) return null
        val candidate = if (raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        ) raw else "https://$raw"
        val parsed = candidate.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "https" && parsed.scheme != "http") return null
        return "addons?repo=${Uri.encode(parsed.toString())}"
    }

    private fun sanitizeType(raw: String): String? {
        val value = raw.trim()
        if (!SAFE_TYPE_REGEX.matches(value)) return null
        // Preserve custom addon types such as `Porn` while normalizing legacy enum names
        // (`MOVIE`) to their Stremio lowercase form.
        return MediaTypeNormalizer.routeType(value)
    }

    private companion object {
        val CONTROL_CHARS_REGEX = Regex("[\\p{Cntrl}]")
        val SAFE_TYPE_REGEX = Regex("[A-Za-z0-9][A-Za-z0-9_.+-]{0,31}")
    }
}

private val PlayerPayloadSaver = Saver<PlayerPayload, String>(
    save = { PlayerPayloadCodec.encode(it) },
    restore = { encoded -> PlayerPayloadCodec.decode(encoded) },
)

@Composable
private fun RequestNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            try {
                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } catch (_: Exception) {
            }
        }
    }
}

@Composable
fun AppNavHost(
    deepLink: String? = null,
    onDeepLinkHandled: () -> Unit = {},
) {
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route?.substringBefore('?')
    val showBottomBar = currentRoute in listOf("home", "search", "library", "downloads", "addons")
    val isPlayerRoute = currentRoute == "player"

    LaunchedEffect(deepLink) {
        val target = deepLink ?: return@LaunchedEffect
        try {
            navController.navigate(target) { launchSingleTop = true }
        } catch (_: Exception) {
        }
        onDeepLinkHandled()
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        bottomBar = { if (showBottomBar) MainBottomBar(navController) },
        // The player owns the entire window edge-to-edge; never inset or shrink it with the
        // app scaffold's system-bar padding.
        contentWindowInsets = if (isPlayerRoute) {
            WindowInsets(0, 0, 0, 0)
        } else {
            ScaffoldDefaults.contentWindowInsets
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = "home",
            modifier = if (isPlayerRoute) Modifier.fillMaxSize() else Modifier.padding(padding),
        ) {
            composable("home") { HomeScreen(navController) }
            composable(
                "search?q={q}",
                arguments = listOf(
                    navArgument("q") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                ),
            ) { entry ->
                SearchScreen(
                    navController = navController,
                    initialQuery = entry.arguments?.getString("q") ?: "",
                )
            }
            composable("library") { LibraryScreen(navController) }
            composable("downloads") { DownloadsScreen(navController) }
            composable("settings") { SettingsScreen(navController) }
            composable(
                "addons?repo={repo}",
                arguments = listOf(
                    navArgument("repo") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                ),
            ) { entry ->
                AddonsScreen(
                    navController = navController,
                    initialRepoUrl = entry.arguments?.getString("repo") ?: "",
                )
            }
            composable(
                "detail/{type}/{id}?providerId={providerId}&episodeId={episodeId}",
                arguments = listOf(
                    navArgument("type") { type = NavType.StringType },
                    navArgument("id") { type = NavType.StringType },
                    navArgument("providerId") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                    navArgument("episodeId") {
                        type = NavType.StringType
                        defaultValue = ""
                    },
                ),
            ) { entry ->
                // Navigation already decodes route arguments once; decoding again corrupts
                // ids containing percent-escaped characters.
                val type = entry.arguments?.getString("type") ?: ""
                val id = entry.arguments?.getString("id") ?: ""
                val providerId = entry.arguments?.getString("providerId") ?: ""
                val episodeId = entry.arguments?.getString("episodeId") ?: ""
                DetailScreen(navController, type, id, providerId, episodeId)
            }
            composable(
                "player?payload={payload}",
                arguments = listOf(
                    navArgument("payload") {
                        type = NavType.StringType
                        defaultValue = ""
                    }
                ),
            ) { entry ->
                val payload = PlayerPayloadCodec.decode(entry.arguments?.getString("payload"))
                if (payload != null && payload.url.isNotBlank()) {
                    // In-player episode/quality handoff: the route stays on the back stack and
                    // only the payload (and optional preserved position) is swapped.
                    var activePayload by rememberSaveable(stateSaver = PlayerPayloadSaver) {
                        mutableStateOf(payload)
                    }
                    var handoffPositionMs by rememberSaveable { mutableLongStateOf(-1L) }
                    PlayerScreen(
                        payload = activePayload,
                        onBack = { navController.popBackStack() },
                        initialPositionMs = handoffPositionMs.takeIf { it >= 0L },
                        onSwitchPayload = { nextPayload, preservePositionMs ->
                            handoffPositionMs = preservePositionMs ?: -1L
                            activePayload = nextPayload
                        },
                    )
                } else {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Unable to open stream", color = MaterialTheme.colorScheme.onBackground)
                            Button(onClick = { navController.popBackStack() }) { Text("Back") }
                        }
                    }
                }
            }
        }
    }
}
