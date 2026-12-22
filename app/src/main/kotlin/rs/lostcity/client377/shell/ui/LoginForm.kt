package rs.lostcity.client377.shell.ui

/**
 * Login form plumbing shared by the modern Compose form and the classic
 * title screen (v1.2.0). Deliberately framework-free so the rules and the
 * classic state machine are unit-testable on the JVM.
 */

/**
 * Validate a sign-in attempt; returns the user-facing problem or null when
 * the form can go through. Same two rules the v1.1.x form enforced inline:
 * the engine rejects empty passwords outright, and account names cap at 12
 * characters (engine rule).
 */
fun validateLogin(username: String, password: String): String? = when {
    username.isNotBlank() && password.isEmpty() ->
        "enter the account password too (or tap remember to keep it)"
    username.length > 12 ->
        "account names are 1-12 characters (engine rule)"
    else -> null
}

/**
 * Classic login screen state machine, ported from the TS client's
 * `loginscreen` values (webclient289 `Client.titleScreenDraw`):
 * 0 = welcome ("Welcome to RuneScape" + New User / Existing User),
 * 2 = login form (username/password + Login/Cancel),
 * 3 = the create-account info page (Cancel).
 */
object ClassicLoginLogic {
    const val WELCOME = 0
    const val LOGIN = 2
    const val CREATE = 3

    enum class Event { NEW_USER, EXISTING_USER, CANCEL }

    /** TS button wiring: New User → create page, Existing User → form,
     * Cancel on any sub-screen → welcome. Unhandled events stay put. */
    fun nextScreen(current: Int, event: Event): Int = when (current) {
        WELCOME -> when (event) {
            Event.NEW_USER -> CREATE
            Event.EXISTING_USER -> LOGIN
            Event.CANCEL -> WELCOME
        }
        LOGIN, CREATE -> when (event) {
            Event.CANCEL -> WELCOME
            else -> current
        }
        else -> WELCOME
    }
}
