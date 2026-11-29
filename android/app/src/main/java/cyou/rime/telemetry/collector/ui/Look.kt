package cyou.rime.telemetry.collector.ui

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** The app's two looks (owner 2026-11-29): the panel's, and Material You that follows the system. */
enum class LookStyle(val key: String, val label: String) {
    PANEL("panel", "Panel"),
    YOU("you", "Material You");

    companion object {
        fun of(key: String?): LookStyle? = entries.firstOrNull { it.key == key }
    }
}

/** Light, dark, or as the phone is set. */
enum class LookMode(val key: String, val label: String) {
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    SYSTEM("system", "System");

    companion object {
        fun of(key: String?): LookMode? = entries.firstOrNull { it.key == key }
    }
}

data class Look(val style: LookStyle = LookStyle.PANEL, val mode: LookMode = LookMode.SYSTEM) {
    /** Whether the screens are dark, given the phone's own setting. */
    fun dark(systemDark: Boolean): Boolean = when (mode) {
        LookMode.LIGHT -> false
        LookMode.DARK -> true
        LookMode.SYSTEM -> systemDark
    }
}

/**
 * The look chosen in Settings → Look, kept on the phone. A change shows at
 * once in every open screen (they collect [flow]) and in the widget. The
 * default is the panel's look as the phone is set, so nothing changes until
 * the owner picks.
 */
object LookStore {
    private const val PREFS = "telemetry-look"
    private const val KEY_STYLE = "style"
    private const val KEY_MODE = "mode"

    private val state = MutableStateFlow<Look?>(null)

    fun read(context: Context): Look {
        state.value?.let { return it }
        val preferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val look = parse(preferences.getString(KEY_STYLE, null), preferences.getString(KEY_MODE, null))
        state.compareAndSet(null, look)
        return state.value ?: look
    }

    fun flow(context: Context): StateFlow<Look?> {
        read(context)
        return state
    }

    fun save(context: Context, look: Look) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_STYLE, look.style.key).putString(KEY_MODE, look.mode.key).commit()
        state.value = look
        cyou.rime.telemetry.collector.HabitWidgets.changed(context)
    }

    /** Unknown or missing values fall back to the default. */
    fun parse(style: String?, mode: String?): Look = Look(LookStyle.of(style) ?: LookStyle.PANEL, LookMode.of(mode) ?: LookMode.SYSTEM)
}
