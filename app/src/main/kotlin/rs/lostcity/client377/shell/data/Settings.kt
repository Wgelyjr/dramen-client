package rs.lostcity.client377.shell.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map

/** Default right-click gesture: long-press (confirmed as the product default). */
enum class RightClickMode(val key: String) {
    LONG_PRESS("long_press"),
    TWO_FINGER("two_finger");

    companion object {
        fun fromKey(key: String): RightClickMode =
            entries.firstOrNull { it.key == key } ?: LONG_PRESS
    }
}

private val Context.shellStore by preferencesDataStore(name = "shell_settings")

/**
 * Shell settings (plan §6). Every gesture/profile key here follows the web
 * client's `mobile.*` config pattern: a key per behavior, sensible
 * touch-device default, always user-overridable.
 */
class SettingsRepository(private val context: Context) {

    private object Keys {
        val SERVER = stringPreferencesKey("server")
        val KEEP_AWAKE = booleanPreferencesKey("keep_awake")
        val RIGHT_CLICK = stringPreferencesKey("right_click_mode")
        val SHOW_FPS = booleanPreferencesKey("show_fps")
        val HIDE_ROOFS = booleanPreferencesKey("hide_roofs")
        val ACCOUNT = stringPreferencesKey("account")
        val REMEMBER = booleanPreferencesKey("remember_account")
        val DEBUG = booleanPreferencesKey("debug_tools")
    }

    private val data get() = context.shellStore.data.catch { t ->
        if (t is IOException) emit(emptyPreferences()) else throw t
    }

    val server: Flow<String?> = data.map { it[Keys.SERVER] }
    val keepAwake: Flow<Boolean> = data.map { it[Keys.KEEP_AWAKE] ?: true }
    val rightClickMode: Flow<RightClickMode> =
        data.map { RightClickMode.fromKey(it[Keys.RIGHT_CLICK] ?: RightClickMode.LONG_PRESS.key) }
    val showFps: Flow<Boolean> = data.map { it[Keys.SHOW_FPS] ?: false }
    /** Clip roofs above the player's level (v0.31.1 QoL toggle). */
    val hideRoofs: Flow<Boolean> = data.map { it[Keys.HIDE_ROOFS] ?: false }
    val rememberedAccount: Flow<String?> = data.map { s -> if (s[Keys.REMEMBER] == true) s[Keys.ACCOUNT] else null }
    /** Bring-up diagnostics (world probe, phase cards, input counters); off by default. */
    val debugTools: Flow<Boolean> = data.map { it[Keys.DEBUG] ?: false }

    suspend fun setServer(value: String) {
        context.shellStore.edit { it[Keys.SERVER] = value.trim() }
    }

    /** Save (and optionally remember) the account name; passwords are never persisted. */
    suspend fun setAccount(value: String, remember: Boolean) {
        context.shellStore.edit {
            it[Keys.REMEMBER] = remember
            if (remember) it[Keys.ACCOUNT] = value.trim() else it.remove(Keys.ACCOUNT)
        }
    }

    suspend fun setKeepAwake(value: Boolean) {
        context.shellStore.edit { it[Keys.KEEP_AWAKE] = value }
    }

    suspend fun setRightClickMode(mode: RightClickMode) {
        context.shellStore.edit { it[Keys.RIGHT_CLICK] = mode.key }
    }

    suspend fun setShowFps(value: Boolean) {
        context.shellStore.edit { it[Keys.SHOW_FPS] = value }
    }

    suspend fun setHideRoofs(value: Boolean) {
        context.shellStore.edit { it[Keys.HIDE_ROOFS] = value }
    }

    suspend fun setDebugTools(value: Boolean) {
        context.shellStore.edit { it[Keys.DEBUG] = value }
    }
}
