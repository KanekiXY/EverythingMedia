package com.everythingmedia.app.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun OfflineBanner(
    isOnline: Boolean,
    onRetry: () -> Unit,
    onDownloads: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (isOnline) return
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(Color(0xFF7F1D1D))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            "No Internet Connection",
            color = Color.White,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onDownloads) { Text("Downloads", color = Color.White, maxLines = 1) }
        Button(onClick = onRetry, modifier = Modifier.heightIn(min = 40.dp)) { Text("Retry", maxLines = 1) }
    }
}