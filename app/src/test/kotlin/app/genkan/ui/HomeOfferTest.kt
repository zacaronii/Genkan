package app.genkan.ui

import app.genkan.romm.RomMAccount
import app.genkan.romm.RomMState
import app.genkan.input.PadKey
import app.genkan.ui.HomeOffer.Answer.NOT_NOW
import app.genkan.ui.HomeOffer.Answer.YES
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeOfferTest {
    private val signedIn = RomMState.SignedIn(
        RomMAccount("https://romm.example.com/", "fake-token", deviceId = null, userId = 1, username = "player1", serverVersion = "5.0.0"),
    )

    @Test
    fun `it follows a sign-in, either kind`() {
        assertTrue(HomeOffer.due(RomMState.Connecting, signedIn, answered = false, isHome = false))
        assertTrue(HomeOffer.due(RomMState.AwaitingApproval("ABCD", "https://romm.example.com"), signedIn, answered = false, isHome = false))
    }

    @Test
    fun `an account already there at the start isn't asked`() {
        assertFalse(HomeOffer.due(RomMState.Loading, signedIn, answered = false, isHome = false))
        assertFalse(HomeOffer.due(signedIn, signedIn, answered = false, isHome = false))
    }

    @Test
    fun `never twice, nor when Genkan is Home already, nor before the sign-in works`() {
        assertFalse(HomeOffer.due(RomMState.Connecting, signedIn, answered = true, isHome = false))
        assertFalse(HomeOffer.due(RomMState.Connecting, signedIn, answered = false, isHome = true))
        assertFalse(HomeOffer.due(RomMState.Connecting, RomMState.Failed("no"), answered = false, isHome = false))
    }

    @Test
    fun `the pad moves between the answers and A gives the one it's on`() {
        assertEquals(HomeOffer.KeyResult(NOT_NOW), HomeOffer.onKey(YES, PadKey.DOWN, 0))
        assertEquals(HomeOffer.KeyResult(YES), HomeOffer.onKey(NOT_NOW, PadKey.UP, 0))
        assertEquals(YES, HomeOffer.onKey(YES, PadKey.A, 0).answer)
        assertEquals(NOT_NOW, HomeOffer.onKey(NOT_NOW, PadKey.A, 0).answer)
        assertEquals(NOT_NOW, HomeOffer.onKey(YES, PadKey.B, 0).answer)
    }

    @Test
    fun `a button still held from the sign-in doesn't answer, nor does Start`() {
        assertNull(HomeOffer.onKey(YES, PadKey.A, 1).answer)
        assertNull(HomeOffer.onKey(YES, PadKey.B, 1).answer)
        assertNull(HomeOffer.onKey(YES, PadKey.START, 0).answer)
    }

    @Test
    fun `an offer left unanswered comes back at the next start, until answered`() {
        assertTrue(HomeOffer.resumes(RomMState.Loading, signedIn, pending = true, answered = false, isHome = false))
        assertFalse("never made", HomeOffer.resumes(RomMState.Loading, signedIn, pending = false, answered = false, isHome = false))
        assertFalse("answered", HomeOffer.resumes(RomMState.Loading, signedIn, pending = true, answered = true, isHome = false))
        assertFalse("Home some other way", HomeOffer.resumes(RomMState.Loading, signedIn, pending = true, answered = false, isHome = true))
        assertFalse("not at a start", HomeOffer.resumes(RomMState.Connecting, signedIn, pending = true, answered = false, isHome = false))
    }
}
