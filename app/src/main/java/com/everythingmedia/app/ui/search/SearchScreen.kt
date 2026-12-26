package com.everythingmedia.app.ui.search

import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.everythingmedia.app.domain.model.MediaType
import com.everythingmedia.app.domain.model.MediaTypeNormalizer
import com.everythingmedia.app.domain.model.SearchResultPolicy
import com.everythingmedia.app.ui.home.PosterCard

@Composable
fun SearchScreen(
    navController: NavController,
    initialQuery: String = "",
    viewModel: SearchViewModel = hiltViewModel(),
) {
    val query by viewModel.query.collectAsStateWithLifecycle()
    val results by viewModel.results.collectAsStateWithLifecycle()
    val isSearching by viewModel.isSearching.collectAsStateWithLifecycle()
    val typeFilter by viewModel.typeFilter.collectAsStateWithLifecycle()
    val completedSources by viewModel.completedSources.collectAsStateWithLifecycle()
    val totalSources by viewModel.totalSources.collectAsStateWithLifecycle()
    val isOnline by viewModel.isOnline.collectAsStateWithLifecycle()
    val showAdult by viewModel.adultContentEnabled.collectAsStateWithLifecycle()

    LaunchedEffect(initialQuery) {
        if (initialQuery.isNotBlank()) viewModel.setQuery(initialQuery)
    }

    LaunchedEffect(showAdult) {
        if (!showAdult && typeFilter == MediaType.ADULT) viewModel.setTypeFilter(null)
    }

    Column(Modifier.fillMaxSize().padding(16.dp)) {
        com.everythingmedia.app.ui.common.OfflineBanner(
            isOnline = isOnline,
            onRetry = { viewModel.retry() },
            onDownloads = { navController.navigate("downloads") },
        )
        OutlinedTextField(
            value = query,
            onValueChange = viewModel::setQuery,
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text(if (showAdult) "Search movies, series, anime, adult..." else "Search movies, series, anime...")
            },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = typeFilter == null,
                onClick = { viewModel.setTypeFilter(null) },
                label = { Text("All") },
            )
            val chipTypes = if (showAdult) MediaType.entries else MediaType.entries.filter { it != MediaType.ADULT }
            chipTypes.forEach { t ->
                FilterChip(
                    selected = typeFilter == t,
                    onClick = { viewModel.setTypeFilter(t) },
                    label = { Text(t.name.lowercase().replaceFirstChar { it.uppercase() }) },
                )
            }
            FilterChip(
                selected = showAdult,
                onClick = { viewModel.setAdultContentEnabled(!showAdult) },
                label = { Text("NSFW") },
            )
        }
        if (showAdult) {
            Text(
                "Adult/NSFW addons and results are included. Turn off NSFW to hide them everywhere.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        Spacer(Modifier.height(8.dp))
        if (isSearching) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        val trimmedQuery = query.trim()
        if (trimmedQuery.length >= 2) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusText = when {
                    totalSources == 0 && !isSearching -> "No enabled sources"
                    else -> "${results.size} results from $completedSources of $totalSources sources"
                }
                Text(
                    statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!isSearching) {
                    TextButton(onClick = { viewModel.retry() }) { Text("Retry") }
                }
            }
            if (!isSearching && totalSources > 0 && results.isEmpty() && completedSources >= totalSources) {
                Text(
                    "No results for \"$trimmedQuery\"",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        if (trimmedQuery.length < 2) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Filled.SearchOff,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(44.dp),
                    )
                    Text(
                        if (showAdult) "Search movies, series, anime, and adult" else "Search movies, series, and anime",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        "Type at least 2 characters to search across your installed addons.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(120.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 80.dp),
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                items(
                    results,
                    key = { SearchResultPolicy.dedupKey(it) },
                    contentType = { "poster" },
                ) { media ->
                    PosterCard(media) {
                        val routeType = MediaTypeNormalizer.routeType(media.requestType)
                        val base = "detail/${Uri.encode(routeType)}/${Uri.encode(media.id)}"
                        val route = if (media.providerId.isBlank()) {
                            base
                        } else {
                            "$base?providerId=${Uri.encode(media.providerId)}"
                        }
                        navController.navigate(route)
                    }
                }
            }
        }
    }
}
