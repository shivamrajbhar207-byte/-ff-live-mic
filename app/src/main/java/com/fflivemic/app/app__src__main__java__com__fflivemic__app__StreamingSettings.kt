
package com.fflivemic.app

/**
 * FF Live Mic - Streaming Settings
 *
 * Resolution, FPS aur Bitrate configuration.
 */

enum class StreamResolution(
    val width: Int,
    val height: Int,
    val label: String
) {
    HD_720P(1280, 720, "720p"),
    FULL_HD_1080P(1920, 1080, "1080p")
}

enum class BitrateMode {
    AUTO,
    MANUAL
}

data class StreamingSettings(
    val resolution: StreamResolution =
        StreamResolution.HD_720P,

    val fps: Int = 30,

    val bitrateMode: BitrateMode =
        BitrateMode.AUTO,

    val manualBitrateKbps: Int = 2500
) {

    init {
        require(fps == 30 || fps == 60) {
            "FPS must be 30 or 60"
        }

        require(manualBitrateKbps in 500..12000) {
            "Bitrate must be between 500 and 12000 Kbps"
        }
    }

    val width: Int
        get() = resolution.width

    val height: Int
        get() = resolution.height

    val bitrateKbps: Int
        get() = manualBitrateKbps

    fun getStreamSummary(): String {
        val bitrateText = when (bitrateMode) {
            BitrateMode.AUTO -> "Auto"
            BitrateMode.MANUAL -> "${manualBitrateKbps} Kbps"
        }

        return "${resolution.label} | ${fps} FPS | $bitrateText"
    }

    companion object {

        fun defaultSettings(): StreamingSettings {
            return StreamingSettings()
        }

        fun get720p30(): StreamingSettings {
            return StreamingSettings(
                resolution = StreamResolution.HD_720P,
                fps = 30,
                bitrateMode = BitrateMode.AUTO
            )
        }

        fun get1080p60(): StreamingSettings {
            return StreamingSettings(
                resolution = StreamResolution.FULL_HD_1080P,
                fps = 60,
                bitrateMode = BitrateMode.AUTO
            )
        }
    }
}
