package com.everythingmedia.app.data.preferences

/**
 * Persistent default video orientation. Stored in DataStore as [storageValue] and applied
 * automatically when the internal player opens (Settings -> Playback / Video Player).
 */
enum class OrientationMode(val storageValue: String, val label: String) {
    AUTO("auto", "Auto (Sensor)"),
    LANDSCAPE("landscape", "Always Landscape"),
    PORTRAIT("portrait", "Always Portrait");

    companion object {
        fun fromStorage(value: String?): OrientationMode =
            entries.firstOrNull { it.storageValue == value } ?: AUTO
    }
}
