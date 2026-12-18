package com.fflivemic.app

import android.content.Context

/** Normalized positions are fractions of the selected stream preview area. */
data class LayoutItem(
    val id: String,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float,
    val visible: Boolean = true
)

/** Separate saved layouts for landscape Long Live and portrait Shorts Live. */
enum class StreamLayoutMode(val preferenceSuffix: String) {
    LONG("long"),
    SHORTS("shorts");

    companion object {
        fun fromStreamMode(value: String?): StreamLayoutMode =
            if (value.equals("shorts", ignoreCase = true) || value.equals("portrait", ignoreCase = true) || value == "9:16") SHORTS else LONG
    }
}

object StreamLayoutConfig {
    private const val PREFS = "stream_layout_v2"
    private const val LEGACY_PREFS = "stream_layout_v1"

    private fun key(mode: StreamLayoutMode, id: String, field: String) =
        "${mode.preferenceSuffix}_${id}_$field"

    /** Defaults for a 16:9 landscape canvas. */
    fun defaults(mode: StreamLayoutMode = StreamLayoutMode.LONG): List<LayoutItem> = when (mode) {
        StreamLayoutMode.LONG -> listOf(
            LayoutItem("game", 0f, 0f, 1f, 1f),
            LayoutItem("facecam", 0.68f, 0.68f, 0.25f, 0.25f),
            LayoutItem("comments", 0.04f, 0.68f, 0.55f, 0.25f),
            LayoutItem("floating_chat", 0.70f, 0.08f, 0.26f, 0.18f, false),
            LayoutItem("gallery_media", 0.35f, 0.25f, 0.30f, 0.30f, false)
        )
        StreamLayoutMode.SHORTS -> listOf(
            LayoutItem("game", 0f, 0f, 1f, 1f),
            LayoutItem("facecam", 0.68f, 0.70f, 0.28f, 0.20f),
            LayoutItem("comments", 0.04f, 0.70f, 0.58f, 0.24f),
            LayoutItem("floating_chat", 0.68f, 0.08f, 0.28f, 0.18f, false),
            LayoutItem("gallery_media", 0.25f, 0.30f, 0.50f, 0.25f, false)
        )
    }

    /** Compatibility overload: existing callers continue to use the Long Live layout. */
    fun load(context: Context): List<LayoutItem> = load(context, StreamLayoutMode.LONG)

    fun load(context: Context, mode: StreamLayoutMode): List<LayoutItem> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val legacy = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
        val dynamicIds = prefs.all.keys
            .filter { it.startsWith("${mode.preferenceSuffix}_gallery_media_") && it.endsWith("_x") }
            .map { it.removePrefix("${mode.preferenceSuffix}_").removeSuffix("_x") }
            .distinct()
        val baseItems = defaults(mode).filterNot { it.id == "gallery_media" }
        val mediaItems = dynamicIds.mapIndexed { index, id ->
            LayoutItem(id, 0.08f + (index % 4) * 0.06f, 0.08f + (index % 3) * 0.06f, 0.30f, 0.30f, true)
        }
        return (baseItems + mediaItems).map { d ->
            // Migrate the user's existing v1 layout into Long Live once; Shorts starts independently.
            val useLegacy = mode == StreamLayoutMode.LONG && !prefs.contains(key(mode, d.id, "x")) && legacy.contains("${d.id}_x")
            val source = if (useLegacy) legacy else prefs
            val prefix = if (useLegacy) "${d.id}_" else "${mode.preferenceSuffix}_${d.id}_"
            LayoutItem(
                d.id,
                source.getFloat(prefix + "x", d.x).coerceIn(0f, 1f),
                source.getFloat(prefix + "y", d.y).coerceIn(0f, 1f),
                source.getFloat(prefix + "w", d.width).coerceIn(0.01f, 1f),
                source.getFloat(prefix + "h", d.height).coerceIn(0.01f, 1f),
                source.getBoolean(prefix + "visible", d.visible)
            )
        }
    }

    /** Compatibility overload: existing callers continue to save the Long Live layout. */
    fun save(context: Context, items: List<LayoutItem>) = save(context, items, StreamLayoutMode.LONG)

    fun save(context: Context, items: List<LayoutItem>, mode: StreamLayoutMode) {
        val editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        items.forEach { item ->
            val prefix = "${mode.preferenceSuffix}_${item.id}_"
            val width = item.width.coerceIn(0.01f, 1f)
            val height = item.height.coerceIn(0.01f, 1f)
            editor.putFloat(prefix + "x", item.x.coerceIn(0f, (1f - width).coerceAtLeast(0f)))
            editor.putFloat(prefix + "y", item.y.coerceIn(0f, (1f - height).coerceAtLeast(0f)))
            editor.putFloat(prefix + "w", width)
            editor.putFloat(prefix + "h", height)
            editor.putBoolean(prefix + "visible", item.visible)
        }
        editor.apply()
    }
}
