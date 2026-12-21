package rs.lostcity.client377.shell.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.io.IOException
import java.security.GeneralSecurityException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
        val KEEP_CONNECTED = booleanPreferencesKey("keep_connected")
        val ACCOUNT = stringPreferencesKey("account")
        val REMEMBER = booleanPreferencesKey("remember_account")
        val LOGIN_BLOB = stringPreferencesKey("login_blob")
        val UI_SCALE = floatPreferencesKey("ui_scale")
        val DEBUG = booleanPreferencesKey("debug_tools")
    }

    private val data get() = context.shellStore.data.catch { t ->
        if (t is IOException) emit(emptyPreferences()) else throw t
    }

    /**
     * Fire-and-forget writes run on an app-scoped coroutine, never the
     * caller's (v1.1.0 bug: Play wrote settings via the composable scope
     * and then left the composition, cancelling the pending DataStore
     * write — the login was silently never stored).
     */
    private val writeScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    private fun write(block: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        writeScope.launch { context.shellStore.edit(block) }
    }

    val server: Flow<String?> = data.map { it[Keys.SERVER] }
    val keepAwake: Flow<Boolean> = data.map { it[Keys.KEEP_AWAKE] ?: true }
    val rightClickMode: Flow<RightClickMode> =
        data.map { RightClickMode.fromKey(it[Keys.RIGHT_CLICK] ?: RightClickMode.LONG_PRESS.key) }
    val showFps: Flow<Boolean> = data.map { it[Keys.SHOW_FPS] ?: false }
    /** Clip roofs above the player's level (v0.31.1 QoL toggle). */
    val hideRoofs: Flow<Boolean> = data.map { it[Keys.HIDE_ROOFS] ?: false }
    val keepConnected: Flow<Boolean> = data.map { it[Keys.KEEP_CONNECTED] ?: true }
    val rememberedAccount: Flow<String?> = data.map { s -> if (s[Keys.REMEMBER] == true) s[Keys.ACCOUNT] else null }
    /** Bring-up diagnostics (world probe, phase cards, input counters); off by default. */
    val debugTools: Flow<Boolean> = data.map { it[Keys.DEBUG] ?: false }

    /** Interface scale (v1.1.0): 50-150% of the default size, default 100%. */
    val uiScale: Flow<Float> = data.map { it[Keys.UI_SCALE]?.coerceIn(0.5f, 1.5f) ?: 1f }

    fun setUiScale(value: Float) = write { it[Keys.UI_SCALE] = value.coerceIn(0.5f, 1.5f) }

    fun setServer(value: String) = write { it[Keys.SERVER] = value.trim() }

    /** Save (and optionally remember) the account name. */
    fun setAccount(value: String, remember: Boolean) = write {
        it[Keys.REMEMBER] = remember
        if (remember) it[Keys.ACCOUNT] = value.trim() else it.remove(Keys.ACCOUNT)
        if (!remember) it.remove(Keys.LOGIN_BLOB)
    }

    /**
     * Remembered full login (v1.1.0): the pair is sealed with the Android
     * Keystore key before it touches disk; only the opaque blob is stored.
     */
    fun saveLogin(username: String, password: String) {
        writeScope.launch {
            // Never let a keystore hiccup take the process down (v1.1.0:
            // an unguarded InvalidAlgorithmParameterException crashed the
            // app right at Play).
            val blob = try {
                LoginKeyring.seal(username, password)
            } catch (e: GeneralSecurityException) {
                android.util.Log.w("LC377", "login vault seal failed", e)
                return@launch
            }
            context.shellStore.edit { it[Keys.LOGIN_BLOB] = blob }
        }
    }

    /** The remembered login, or null when none/corrupted/keystore wiped. */
    suspend fun loadLogin(): SavedLogin? {
        val blob = data.first()[Keys.LOGIN_BLOB] ?: return null
        val login = LoginKeyring.open(blob)
        if (login == null) write { it.remove(Keys.LOGIN_BLOB) }
        return login
    }

    fun setKeepAwake(value: Boolean) = write { it[Keys.KEEP_AWAKE] = value }

    fun setRightClickMode(mode: RightClickMode) = write { it[Keys.RIGHT_CLICK] = mode.key }

    fun setShowFps(value: Boolean) = write { it[Keys.SHOW_FPS] = value }

    fun setHideRoofs(value: Boolean) = write { it[Keys.HIDE_ROOFS] = value }
    fun setKeepConnected(value: Boolean) = write { it[Keys.KEEP_CONNECTED] = value }

    fun setDebugTools(value: Boolean) = write { it[Keys.DEBUG] = value }
}
