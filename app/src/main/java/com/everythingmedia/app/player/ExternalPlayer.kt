package com.everythingmedia.app.player

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File

object ExternalPlayer {
    private val playerPackages = listOf(
        "org.videolan.vlc",
        "is.xyz.mpv",
        "com.mxtech.videoplayer.ad",
        "com.brouken.player",
    )

    fun launch(
        context: Context,
        url: String,
        title: String? = null,
        headers: Map<String, String> = emptyMap(),
        preferredPackage: String? = null,
    ) {
        val resolvedUri = resolveUri(context, url)
        val mime = videoMime(context, resolvedUri, url)
        val baseIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(resolvedUri, mime)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (resolvedUri.scheme == "content" || resolvedUri.scheme == "file") {
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            if (title != null) {
                putExtra("title", title)
                putExtra(Intent.EXTRA_TITLE, title)
            }
            headers.forEach { (k, v) -> putExtra(k, v) }
            if (headers.isNotEmpty()) {
                putExtra("headers", HashMap(headers))
            }
        }

        val candidates = mutableListOf<Intent>()
        val pkgs = if (preferredPackage != null) listOf(preferredPackage) + playerPackages else playerPackages
        for (pkg in pkgs) {
            candidates += Intent(baseIntent).setPackage(pkg)
        }
        candidates += baseIntent

        for (intent in candidates) {
            try {
                context.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        try {
            context.startActivity(Intent.createChooser(baseIntent, "Open with"))
        } catch (_: Exception) {
            Toast.makeText(context, "No external player found", Toast.LENGTH_SHORT).show()
        }
    }

    fun downloadExternal(
        context: Context,
        url: String,
        title: String? = null,
        headers: Map<String, String> = emptyMap(),
    ) {
        if (url.startsWith("content://") || url.startsWith("file://")) return
        val uri = Uri.parse(url)
        val mime = videoMime(context, uri, url)
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            setDataAndType(uri, mime)
            if (title != null) {
                putExtra(Intent.EXTRA_TITLE, title)
                putExtra("title", title)
            }
            headers.forEach { (k, v) -> putExtra(k, v) }
        }
        val downloaders = listOf(
            "idm.internet.download.manager",
            "com.dv.adm",
            "org.proninyaroslav.libretorrent",
            "com.delphicoder.flud",
        )
        for (pkg in downloaders) {
            try {
                context.startActivity(Intent(intent).setPackage(pkg))
                return
            } catch (_: ActivityNotFoundException) {
            } catch (_: SecurityException) {
            }
        }
        // Copy URL fallback so the user can paste it into their preferred downloader.
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("stream", url))
        Toast.makeText(context, "URL copied. No external downloader found.", Toast.LENGTH_SHORT).show()
        try {
            context.startActivity(Intent.createChooser(intent, "Download with"))
        } catch (_: Exception) {
        }
    }

    /** Converts local file:// URIs into a FileProvider content URI so Android N+ does not throw. */
    private fun resolveUri(context: Context, url: String): Uri {
        val parsed = Uri.parse(url)
        if (parsed.scheme == "file") {
            val path = parsed.path ?: return parsed
            val file = File(path)
            if (file.exists()) {
                try {
                    return FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        file,
                    )
                } catch (_: IllegalArgumentException) {
                    // File is outside configured FileProvider roots; fall through.
                }
            }
        }
        return parsed
    }

    private fun videoMime(context: Context, uri: Uri, originalUrl: String): String {
        val lower = (uri.path ?: originalUrl).substringBefore('?').lowercase()
        return when {
            lower.endsWith(".m3u8") -> "application/x-mpegURL"
            lower.endsWith(".mpd") -> "application/dash+xml"
            uri.scheme == "content" -> context.contentResolver.getType(uri) ?: "video/*"
            lower.endsWith(".mp4") || lower.endsWith(".m4v") -> "video/mp4"
            lower.endsWith(".mkv") -> "video/x-matroska"
            lower.endsWith(".webm") -> "video/webm"
            else -> "video/*"
        }
    }
}
