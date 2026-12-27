package dev.kinotv.launcher.system

import android.content.Context

enum class YtMusicStrategy(val prefValue: String) {
    AUTO("auto"),
    YOUTUBE("youtube"),
    SILK_WEB("silk");

    fun next(): YtMusicStrategy = when (this) {
        AUTO -> YOUTUBE
        YOUTUBE -> SILK_WEB
        SILK_WEB -> AUTO
    }

    companion object {
        fun fromPref(raw: String?): YtMusicStrategy =
            entries.firstOrNull { it.prefValue == raw } ?: AUTO
    }
}

/**
 * Local preference controlling how the YouTube Music tile opens on Fire TV.
 */
object YtMusicPreference {
    private const val PREFS_NAME = "kino_yt_music"
    private const val KEY_STRATEGY = "launch_strategy"

    fun get(context: Context): YtMusicStrategy =
        YtMusicStrategy.fromPref(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_STRATEGY, YtMusicStrategy.AUTO.prefValue)
        )

    fun set(context: Context, strategy: YtMusicStrategy) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_STRATEGY, strategy.prefValue)
            .apply()
    }

    fun cycle(context: Context): YtMusicStrategy {
        val next = get(context).next()
        set(context, next)
        return next
    }
}
