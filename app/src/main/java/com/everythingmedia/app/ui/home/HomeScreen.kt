package com.everythingmedia.app.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.BorderStroke
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.net.Uri
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import com.everythingmedia.app.data.local.db.WatchProgressEntity
import com.everythingmedia.app.domain.model.MediaItem
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.CatalogRow
import com.everythingmedia.app.ui.addons.AddonsViewModel
import com.everythingmedia.app.ui.theme.Obsidian
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary
import com.everythingmedia.app.ui.theme.AccentViolet

@Composable
fun HomeScreen(navController: NavController, viewModel: HomeViewModel = hiltViewModel()) {
    val catalogRows by viewModel.catalogRows.collectAsStateWithLifecycle()
    val isLoading by viewModel.isLoading.collectAsStateWithLifecycle()
    val isInitialized by viewModel.isInitialized.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val addonsViewModel: AddonsViewModel = hiltViewModel()
    val continueWatching by viewModel.continueWatching.collectAsStateWithLifecycle(initialValue = emptyList())
    val installedAddons by viewModel.installedAddons.collectAsStateWithLifecycle()
    val isTablet = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val hPad = if (isTablet) 14.dp else 10.dp

    var addonUrl by remember { mutableStateOf("") }

    val hero = catalogRows.firstOrNull()?.items?.firstOrNull()

    if (isLoading || !isInitialized) {
        LazyColumn(Modifier.fillMaxSize().background(Obsidian), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 80.dp)) {
            item { ShimmerBox(Modifier.fillMaxWidth().height(260.dp)) }
            item { Spacer(Modifier.height(16.dp)) }
            repeat(2) {
                item { ShimmerBox(Modifier.fillMaxWidth().height(24.dp).padding(horizontal = 16.dp)) }
                item {
                    LazyRow(contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(5) { ShimmerBox(Modifier.width(120.dp).aspectRatio(2f / 3f)) }
                    }
                }
            }
        }
        return
    }

    if (isInitialized && !isLoading && catalogRows.isEmpty() && !isOnline && installedAddons.isNotEmpty()) {
        Box(Modifier.fillMaxSize().background(Obsidian).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    Icons.Filled.WifiOff,
                    contentDescription = null,
                    tint = TextSecondary,
                    modifier = Modifier.size(48.dp),
                )
                Text("No Internet Connection", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                Text(
                    "Connect to the internet to load catalogs.",
                    color = TextSecondary,
                    style = MaterialTheme.typography.bodyMedium,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { viewModel.refresh() }, modifier = Modifier.heightIn(min = 44.dp)) { Text("Retry", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    OutlinedButton(onClick = { navController.navigate("downloads") }, modifier = Modifier.heightIn(min = 44.dp)) {
                        Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Downloads", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        return
    }

    if (isInitialized && !isLoading && catalogRows.isEmpty() && installedAddons.isEmpty()) {
        Box(Modifier.fillMaxSize().background(Obsidian), contentAlignment = Alignment.Center) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(24.dp),
                colors = CardDefaults.cardColors(containerColor = SurfaceDark),
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Filled.Movie, contentDescription = null, tint = AccentViolet, modifier = Modifier.size(28.dp))
                        Text("Welcome to Everything Media", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
                    }
                    Text("Add a Stremio/Nuvio addon to see popular movies and series.", color = TextSecondary)
                    OutlinedTextField(
                        value = addonUrl,
                        onValueChange = { addonUrl = it },
                        label = { Text("Addon manifest URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            val url = addonUrl.ifBlank { "https://v3-cinemeta.strem.io/manifest.json" }
                            addonsViewModel.addAddon(url)
                            addonUrl = ""
                        }, modifier = Modifier.heightIn(min = 40.dp)) { Text("Add Addon", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                        OutlinedButton(onClick = {
                            addonsViewModel.addAddon("https://v3-cinemeta.strem.io/manifest.json")
                        }, modifier = Modifier.heightIn(min = 40.dp)) { Text("Add Cinemeta", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
        }
        return
    }

    LazyColumn(Modifier.fillMaxSize().background(Obsidian), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 80.dp)) {
        item {
            com.everythingmedia.app.ui.common.OfflineBanner(
                isOnline = isOnline,
                onRetry = { viewModel.refresh() },
                onDownloads = { navController.navigate("downloads") },
            )
        }
        if (catalogRows.isEmpty() && installedAddons.isNotEmpty()) {
            item {
                Text(
                    "Add a catalog addon like Cinemeta to browse popular movies and series.",
                    color = TextSecondary,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        if (hero != null) {
            item {
                HeroBanner(
                    item = hero,
                    onPlay = { navController.navigate(detailRoute(hero.requestType, hero.id, hero.providerId)) },
                    onLibrary = { viewModel.addToLibrary(hero) },
                )
            }
        }
        if (continueWatching.isNotEmpty()) {
            item {
                Text(
                    "Continue Watching",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item {
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        continueWatching,
                        key = { "continue:${it.mediaId}" },
                        contentType = { "continue" },
                    ) { progress ->
                        ContinueWatchingCard(progress) {
                            navController.navigate(
                                detailRoute(
                                    type = progress.rawType.ifBlank { progress.mediaType },
                                    mediaId = progress.mediaId,
                                    providerId = progress.providerId,
                                    episodeId = progress.episodeId,
                                )
                            )
                        }
                    }
                }
            }
        }
        catalogRows.forEach { row ->
            val rowIdentity = catalogRowIdentity(row)
            item(key = "catalog-header:$rowIdentity") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium, color = TextPrimary, fontWeight = FontWeight.SemiBold)
                    TextButton(onClick = { navController.navigate("search") }) { Text("See All", color = TextSecondary) }
                }
            }
            item(key = "catalog-row:$rowIdentity") {
                LazyRow(
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(row.items, key = { "${it.type}:${it.id}:${it.providerId}" }, contentType = { "poster" }) { media ->
                        PosterCard(media) {
                            navController.navigate(detailRoute(media.requestType, media.id, media.providerId))
                        }
                    }
                }
            }
            item(key = "catalog-spacer:$rowIdentity") { Spacer(Modifier.height(8.dp)) }
        }
    }
}

private fun catalogRowIdentity(row: CatalogRow): String =
    row.catalog?.let { "${it.addonId}:${it.type}:${it.id}" } ?: "title:${row.title}"

private fun detailRoute(
    type: String,
    mediaId: String,
    providerId: String?,
    episodeId: String? = null,
): String {
    val normalizedType = MediaTypeNormalizer.routeType(type)
    val base = "detail/${Uri.encode(normalizedType)}/${Uri.encode(mediaId)}"
    val params = buildList {
        if (!providerId.isNullOrBlank()) add("providerId=${Uri.encode(providerId)}")
        if (!episodeId.isNullOrBlank()) add("episodeId=${Uri.encode(episodeId)}")
    }
    return if (params.isEmpty()) base else "$base?${params.joinToString("&")}"
}

@Composable
private fun ContinueWatchingCard(item: WatchProgressEntity, onClick: () -> Unit) {
    val context = LocalContext.current
    val fraction = if (item.durationMs > 0L) {
        (item.positionMs.toFloat() / item.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val posterModel = remember(item.poster) {
        item.poster?.takeIf { it.isNotBlank() }?.let { url ->
            ImageRequest.Builder(context).data(url).size(Size(240, 360)).crossfade(200).build()
        }
    }
    Column(Modifier.width(120.dp)) {
        Card(
            onClick = onClick,
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        ) {
            Box(Modifier.aspectRatio(2f / 3f)) {
                if (posterModel != null) {
                    AsyncImage(
                        model = posterModel,
                        contentDescription = item.name,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                }
                Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(4.dp)
                        .background(Color.White.copy(alpha = 0.25f)),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(fraction)
                            .height(4.dp)
                            .background(AccentViolet),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            item.name.ifBlank { "Continue watching" },
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            "${(fraction * 100).toInt().coerceIn(0, 100)}% watched",
            style = MaterialTheme.typography.labelSmall,
            color = TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun HeroBanner(item: MediaItem, onPlay: () -> Unit, onLibrary: () -> Unit) {
    val context = LocalContext.current
    val heroModel = remember(item.background, item.poster) {
        ImageRequest.Builder(context)
            .data(item.background ?: item.poster)
            .size(Size(1080, 720))
            .crossfade(200)
            .build()
    }
    Box(Modifier.fillMaxWidth().height(420.dp).background(SurfaceDark)) {
        AsyncImage(
            model = heroModel,
            contentDescription = item.name,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Crop,
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    colors = listOf(Color.Transparent, Obsidian.copy(alpha = 0.35f), Obsidian),
                )
            )
        )
        Column(
            Modifier.align(Alignment.BottomStart).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(item.name, style = MaterialTheme.typography.headlineMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item.year?.let { Text(it.toString(), color = TextSecondary) }
                item.rating?.let { Text("★ ${"%.1f".format(it)}", color = TextSecondary) }
                if (item.genres.isNotEmpty()) Text(item.genres.take(2).joinToString(" · "), color = TextSecondary)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onPlay, colors = ButtonDefaults.buttonColors(containerColor = AccentViolet), modifier = Modifier.heightIn(min = 40.dp)) { Text("Play", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
                OutlinedButton(onClick = onLibrary, border = BorderStroke(1.dp, Color.White.copy(alpha = 0.4f)), modifier = Modifier.heightIn(min = 40.dp)) { Text("+ Library", color = Color.White, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

@Composable
fun PosterCard(media: MediaItem, onClick: () -> Unit) {
    val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    // Kept as a State read inside graphicsLayer: the press scale animates in the draw phase
    // instead of recomposing the card (and its AsyncImage/Text) every animation frame.
    val scale = animateFloatAsState(if (pressed) 0.97f else 1f, label = "scale")
    val context = LocalContext.current
    val posterModel = remember(media.poster) {
        ImageRequest.Builder(context).data(media.poster).size(Size(240, 360)).crossfade(200).build()
    }
    val ratingText = remember(media.rating) {
        media.rating?.let { String.format(java.util.Locale.US, "★ %.1f", it) }
    }
    Column(Modifier.width(120.dp)) {
        Card(
            onClick = onClick,
            interactionSource = interactionSource,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                }
                .clip(RoundedCornerShape(12.dp)),
            colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        ) {
            Box(Modifier.aspectRatio(2f / 3f)) {
                AsyncImage(
                    model = posterModel,
                    contentDescription = media.name,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
                ratingText?.let {
                    Text(
                        it,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 4.dp, vertical = 2.dp),
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            media.name,
            style = MaterialTheme.typography.bodySmall,
            color = TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShimmerBox(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.6f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing), RepeatMode.Reverse),
        label = "alpha",
    )
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(TextSecondary.copy(alpha = alpha)))
}
