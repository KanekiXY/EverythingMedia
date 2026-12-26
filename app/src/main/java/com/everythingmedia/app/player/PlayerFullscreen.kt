package com.everythingmedia.app.player

import android.app.Activity
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.everythingmedia.app.data.preferences.OrientationMode

/** Safe insets for player controls: cutouts, transient bars, IME and edge gesture areas. */
@Composable
internal fun playerSafeAreaInsets(): WindowInsets =
    WindowInsets.safeDrawing.union(WindowInsets.mandatorySystemGestures)

internal fun OrientationMode.toActivityOrientation(): Int = when (this) {
    OrientationMode.AUTO -> ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    OrientationMode.LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    OrientationMode.PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
}

/**
 * Immersive, edge-to-edge fullscreen for the in-app player.
 *
 * Applies hidden system bars, transient swipe-to-reveal behavior, short-edge cutout drawing and
 * lock-screen-agnostic video brightness for as long as the player is composed. Re-applies the
 * immersive flags whenever the window regains focus or the activity resumes (for example after a
 * system dialog, an external player or a bottom sheet), and restores every window, cutout,
 * brightness, system-bar and orientation setting when the player exits so no stale fullscreen
 * state can leak into the rest of the app.
 */
@Composable
internal fun PlayerFullscreenEffect(activity: Activity?) {
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(activity, lifecycleOwner) {
        val window = activity?.window
        if (activity == null || window == null) {
            onDispose { }
        } else {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val decorView = window.decorView
            val originalOrientation = activity.requestedOrientation
            val originalSystemBarsBehavior = controller.systemBarsBehavior
            val originalAttributes = window.attributes
            val originalBrightness = originalAttributes.screenBrightness
            val originalCutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                originalAttributes.layoutInDisplayCutoutMode
            } else {
                null
            }

            fun applyImmersive() {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val desiredCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                    if (window.attributes.layoutInDisplayCutoutMode != desiredCutoutMode) {
                        window.attributes = window.attributes.apply {
                            layoutInDisplayCutoutMode = desiredCutoutMode
                        }
                    }
                }
            }

            applyImmersive()

            // Re-enter immersive mode if bars were restored while the player was in the
            // background or behind a temporary system/dialog window.
            val lifecycleObserver = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) applyImmersive()
            }
            lifecycleOwner.lifecycle.addObserver(lifecycleObserver)

            val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
                if (hasFocus) applyImmersive()
            }
            decorView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

            onDispose {
                lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
                if (decorView.viewTreeObserver.isAlive) {
                    decorView.viewTreeObserver.removeOnWindowFocusChangeListener(focusListener)
                }
                runCatching {
                    controller.systemBarsBehavior = originalSystemBarsBehavior
                    controller.show(WindowInsetsCompat.Type.systemBars())
                }
                window.attributes = window.attributes.apply {
                    screenBrightness = originalBrightness
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        layoutInDisplayCutoutMode = originalCutoutMode
                            ?: WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT
                    }
                }
                activity.requestedOrientation = originalOrientation
            }
        }
    }
}
