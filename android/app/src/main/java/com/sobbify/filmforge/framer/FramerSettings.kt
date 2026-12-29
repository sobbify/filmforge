package com.sobbify.filmforge.framer

import android.content.Context

enum class Mode(val title: String, val about: String) {
    HYBRID("Hybrid", "Suggests a frame and says why"),
    AUTO("Autoframe", "Just suggests a frame"),
    LEARN("Learn", "Explains, and leaves the framing to you"),
}

/** Crop shapes as width over height. [follows] turns with the phone. */
enum class Shape(val title: String, val ratio: Float?, val follows: Boolean = false) {
    FULL("Full", null),
    SQUARE("1:1", 1f),
    FOUR_THREE("4:3", 4f / 3, true),
    THREE_TWO("3:2", 3f / 2, true),
    WIDE("16:9", 16f / 9),
    TALL("9:16", 9f / 16);

    fun forPicture(aspect: Float): Float? = ratio?.let { if (follows && aspect < 1f) 1f / it else it }
}

/** Off until the photographer turns it on. */
class FramerSettings(context: Context) {
    private val prefs = context.getSharedPreferences("framer", Context.MODE_PRIVATE)

    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()
    var mode: Mode
        get() = Mode.values()[prefs.getInt("mode", 0).coerceIn(0, Mode.values().size - 1)]
        set(v) = prefs.edit().putInt("mode", v.ordinal).apply()
    var shape: Shape
        get() = Shape.values()[prefs.getInt("shape", 0).coerceIn(0, Shape.values().size - 1)]
        set(v) = prefs.edit().putInt("shape", v.ordinal).apply()
    var outlines: Boolean
        get() = prefs.getBoolean("outlines", true)
        set(v) = prefs.edit().putBoolean("outlines", v).apply()

    var guided: Boolean
        get() = prefs.getBoolean("guided", true)
        set(v) = prefs.edit().putBoolean("guided", v).apply()
    var autoZoom: Boolean
        get() = prefs.getBoolean("auto_zoom", true)
        set(v) = prefs.edit().putBoolean("auto_zoom", v).apply()
    var autoLevel: Boolean
        get() = prefs.getBoolean("auto_level", true)
        set(v) = prefs.edit().putBoolean("auto_level", v).apply()
    var reviews: Boolean
        get() = prefs.getBoolean("reviews", true)
        set(v) = prefs.edit().putBoolean("reviews", v).apply()

    /** The topic being practised, if any. */
    var practice: Topic?
        get() = prefs.getString("practice", null)?.let { name -> Topic.values().firstOrNull { it.name == name } }
        set(v) = prefs.edit().putString("practice", v?.name).apply()
    fun practised(topic: Topic) = prefs.getInt("practised_${topic.name}", 0)
    fun practised(topic: Topic, count: Int) = prefs.edit().putInt("practised_${topic.name}", count).apply()

    /** Scores of the latest shots, oldest first. */
    val scores: List<Int>
        get() = prefs.getString("scores", "").orEmpty().split(',').mapNotNull { it.toIntOrNull() }
    fun addScore(score: Int) =
        prefs.edit().putString("scores", (scores + score).takeLast(20).joinToString(",")).apply()

    fun muted(topic: Topic) = prefs.getBoolean("mute_${topic.name}", false)
    fun mute(topic: Topic, v: Boolean) = prefs.edit().putBoolean("mute_${topic.name}", v).apply()

    fun load(progress: Progress) = Topic.values().forEach {
        progress.shown[it] = prefs.getInt("shown_${it.name}", 0)
        progress.solved[it] = prefs.getInt("solved_${it.name}", 0)
    }

    fun save(progress: Progress) {
        val edit = prefs.edit()
        Topic.values().forEach {
            edit.putInt("shown_${it.name}", progress.shown[it] ?: 0)
            edit.putInt("solved_${it.name}", progress.solved[it] ?: 0)
        }
        edit.apply()
    }
}
