package com.everythingmedia.app.ui.library

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.ui.theme.Obsidian
import com.everythingmedia.app.ui.theme.SurfaceDark
import com.everythingmedia.app.ui.theme.TextPrimary
import com.everythingmedia.app.ui.theme.TextSecondary

@Composable
fun LibraryScreen(navController: NavController, viewModel: LibraryViewModel = hiltViewModel()) {
    val library by viewModel.library.collectAsStateWithLifecycle()
    val watchlist by viewModel.watchlist.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableIntStateOf(0) }

    Column(Modifier.fillMaxSize().background(Obsidian)) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Library") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Watchlist") })
        }
        if (tab == 0) {
            if (library.isEmpty()) {
                EmptyLibraryState(
                    icon = Icons.Filled.VideoLibrary,
                    message = "Nothing in your library yet",
                    hint = "Add movies and series from their detail page to find them here.",
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(120.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(library, key = { "lib:${it.id}" }, contentType = { "library" }) { item ->
                        LibraryCard(
                            name = item.name,
                            poster = item.poster,
                            onClick = {
                                navigateToDetail(
                                    navController = navController,
                                    type = item.rawType.ifBlank { item.type },
                                    mediaId = item.mediaId,
                                    providerId = item.providerId.orEmpty(),
                                )
                            },
                            onRemove = { viewModel.removeLibrary(item) },
                        )
                    }
                }
            }
        } else {
            if (watchlist.isEmpty()) {
                EmptyLibraryState(
                    icon = Icons.Filled.Bookmarks,
                    message = "Your watchlist is empty",
                    hint = "Save titles you want to watch later from their detail page.",
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(120.dp),
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(watchlist, key = { "watch:${it.id}" }, contentType = { "watchlist" }) { item ->
                        LibraryCard(
                            name = item.name,
                            poster = item.poster,
                            onClick = {
                                navigateToDetail(
                                    navController = navController,
                                    type = item.rawType.ifBlank { item.type },
                                    mediaId = item.mediaId,
                                    providerId = "",
                                )
                            },
                            onRemove = { viewModel.removeWatchlist(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibraryState(icon: ImageVector, message: String, hint: String) {
    Box(
        Modifier.fillMaxSize().padding(32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(icon, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(48.dp))
            Text(
                message,
                style = MaterialTheme.typography.titleMedium,
                color = TextPrimary,
                textAlign = TextAlign.Center,
            )
            Text(
                hint,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun LibraryCard(
    name: String,
    poster: String?,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val posterModel = remember(poster) {
        ImageRequest.Builder(context)
            .data(poster)
            .size(Size(360, 540))
            .crossfade(200)
            .build()
    }
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = SurfaceDark),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .background(SurfaceDark),
            ) {
                AsyncImage(
                    model = posterModel,
                    contentDescription = name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)),
                )
            }
            Text(
                name,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = TextPrimary,
            )
            TextButton(
                onClick = onRemove,
                modifier = Modifier.heightIn(min = 40.dp).padding(horizontal = 4.dp),
            ) {
                Text("Remove", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
        }
    }
}

private fun navigateToDetail(
    navController: NavController,
    type: String,
    mediaId: String,
    providerId: String,
) {
    val routeType = MediaTypeNormalizer.routeType(type)
    val base = "detail/${Uri.encode(routeType)}/${Uri.encode(mediaId)}"
    val route = if (providerId.isBlank()) base else "$base?providerId=${Uri.encode(providerId)}"
    navController.navigate(route)
}
