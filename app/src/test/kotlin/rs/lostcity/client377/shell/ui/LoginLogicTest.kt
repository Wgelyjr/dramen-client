package rs.lostcity.client377.shell.ui

import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.2.0 login plumbing: the shared validation rules (modern form + classic
 * screen) and the classic `loginscreen` state machine pinned against the TS
 * client's button wiring (webclient289 titleScreenDraw).
 */
class LoginLogicTest {

    // ---- validation -------------------------------------------------------

    @Test
    fun devAccountEmptyFormPasses() {
        assertNull(validateLogin("", ""))
    }

    @Test
    fun namedAccountNeedsPassword() {
        assertTrue(validateLogin("zig", "")!!.contains("password"))
    }

    @Test
    fun accountNameLengthIsTheEngineRule() {
        assertNull(validateLogin("a".repeat(12), "pw"))
        assertTrue(validateLogin("a".repeat(13), "pw")!!.contains("12"))
    }

    // ---- classic state machine ---------------------------------------------

    private fun take(vararg events: ClassicLoginLogic.Event, from: Int = ClassicLoginLogic.WELCOME): Int =
        events.fold(from) { screen, e -> ClassicLoginLogic.nextScreen(screen, e) }

    @Test
    fun welcomeButtonsMatchTheTsClient() {
        assertEquals(
            ClassicLoginLogic.CREATE,
            take(ClassicLoginLogic.Event.NEW_USER),
        )
        assertEquals(
            ClassicLoginLogic.LOGIN,
            take(ClassicLoginLogic.Event.EXISTING_USER),
        )
    }

    @Test
    fun cancelReturnsToWelcomeFromEverySubScreen() {
        assertEquals(
            ClassicLoginLogic.WELCOME,
            take(ClassicLoginLogic.Event.EXISTING_USER, ClassicLoginLogic.Event.CANCEL),
        )
        assertEquals(
            ClassicLoginLogic.WELCOME,
            take(ClassicLoginLogic.Event.NEW_USER, ClassicLoginLogic.Event.CANCEL),
        )
    }

    @Test
    fun subScreensIgnoreForeignEvents() {
        // "New User" on the login form is not a thing in the TS client —
        // unknown events must not jump screens.
        assertEquals(
            ClassicLoginLogic.LOGIN,
            take(ClassicLoginLogic.Event.EXISTING_USER, ClassicLoginLogic.Event.NEW_USER),
        )
    }

    @Test
    fun unknownScreenResetsToWelcome() {
        assertEquals(
            ClassicLoginLogic.WELCOME,
            ClassicLoginLogic.nextScreen(99, ClassicLoginLogic.Event.CANCEL),
        )
    }
}
