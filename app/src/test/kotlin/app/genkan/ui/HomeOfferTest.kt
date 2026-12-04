package app.genkan.ui

import app.genkan.romm.RomMAccount
import app.genkan.romm.RomMState
import org.junit.Assert.assertFalse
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
}
