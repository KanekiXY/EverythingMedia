package com.everythingmedia.app.player

import android.content.pm.ActivityInfo
import com.everythingmedia.app.data.preferences.OrientationMode
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerFullscreenTest {
    @Test
    fun orientationModesMapToExpectedActivityOrientations() {
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
            OrientationMode.AUTO.toActivityOrientation(),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            OrientationMode.LANDSCAPE.toActivityOrientation(),
        )
        assertEquals(
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            OrientationMode.PORTRAIT.toActivityOrientation(),
        )
    }
}
