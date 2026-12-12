package app.genkan

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import app.genkan.anki.AnkiConfig
import app.genkan.anki.AnkiConnect
import app.genkan.anki.AnkiDao
import app.genkan.anki.AnkiMiner
import app.genkan.anki.AnkiSettings
import app.genkan.anki.AnkiStatus
import app.genkan.anki.OutboxCard
import app.genkan.memory.InboxConfig
import app.genkan.memory.InboxStatus
import app.genkan.memory.RamSnapshots
import app.genkan.memory.SampleInbox
import app.genkan.memory.TextSamples
import app.genkan.romm.KeystoreTokenCipher
import app.genkan.romm.RomMAccountStore
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMState
import app.genkan.ui.AnkiSettingsViewModel
import app.genkan.ui.WordsSettingsViewModel
import app.genkan.ui.YomikataSettingsViewModel
import app.genkan.words.HachidoriConfig
import app.genkan.words.HachidoriLink
import app.genkan.words.HachidoriStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A server address that isn't one: refused when typed, and harmless when it's already stored. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ServerAddressTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val bad = listOf("my host", "fe80::1", "192.168.1.5:87711")

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    // Already stored

    @Test
    fun `a stored Hachidori address that isn't one is shown, not thrown`() = runBlocking<Unit> {
        val link = HachidoriLink(context, OkHttpClient(), mockk(relaxed = true), mockk(relaxed = true))
        link.save(HachidoriConfig("my host", enabled = true))
        link.start()
        try {
            withTimeout(10_000) { link.status.first { it is HachidoriStatus.Unreachable } }
        } finally {
            // The store outlives this test, and so would the link.
            link.save(HachidoriConfig())
            link.scope.cancel()
        }
    }

    private val card = OutboxCard(id = 1, expression = "猫", fieldsJson = "{}", pictureFile = null, createdAt = 0, audioFile = null)

    private fun miner(dao: AnkiDao, anki: AnkiConnect, address: String): AnkiMiner {
        val settings = mockk<AnkiSettings> { coEvery { current() } returns AnkiConfig(address = address) }
        return AnkiMiner(context, settings, anki, dao, mockk(relaxed = true))
    }

    @Test
    fun `a stored Anki address that isn't one keeps the cards waiting`() = runBlocking<Unit> {
        for (address in bad) {
            val dao = mockk<AnkiDao>(relaxed = true) { coEvery { pending(any()) } returns listOf(card) }
            val miner = miner(dao, AnkiConnect(OkHttpClient()), address)
            miner.send()
            assertTrue(address, miner.status.value is AnkiStatus.Unreachable)
            coVerify(exactly = 0) { dao.refuse(any(), any()) }
            coVerify(exactly = 0) { dao.sent(any()) }
        }
    }

    @Test
    fun `an answer that isn't AnkiConnect's keeps the cards waiting`() = runBlocking<Unit> {
        val dao = mockk<AnkiDao>(relaxed = true) { coEvery { pending(any()) } returns listOf(card) }
        val anki = mockk<AnkiConnect> { coEvery { modelFieldNames(any(), any()) } throws NullPointerException("no result") }
        val miner = miner(dao, anki, "anki.example")
        miner.send()
        assertTrue(miner.status.value is AnkiStatus.Unreachable)
        coVerify(exactly = 0) { dao.refuse(any(), any()) }
    }

    @Test
    fun `a stored inbox address that isn't one leaves the samples here`() = runBlocking<Unit> {
        mockkConstructor(KeystoreTokenCipher::class)
        try {
            every { anyConstructed<KeystoreTokenCipher>().encrypt(any()) } returns "sealed"
            every { anyConstructed<KeystoreTokenCipher>().decrypt(any()) } returns "token"
            val folder = File(context.filesDir, "samples").apply { mkdirs() }
            File(folder, "a.json").writeText("""{"samples":[{}]}""")
            val samples = mockk<TextSamples> { every { dir } returns folder }
            val inbox = SampleInbox(context, OkHttpClient(), samples, mockk<RamSnapshots>(relaxed = true))
            inbox.save(InboxConfig("my host", "token"))
            inbox.send()
            assertTrue(inbox.status.value is InboxStatus.Unreachable)
            assertTrue(File(folder, "a.json").isFile)
        } finally {
            unmockkConstructor(KeystoreTokenCipher::class)
        }
    }

    // As typed

    @Test
    fun `a Hachidori address that isn't one is refused before it's saved`() {
        for (address in bad) {
            val link = mockk<HachidoriLink>(relaxed = true) { every { config } returns flowOf(HachidoriConfig()) }
            val model = WordsSettingsViewModel(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), link, mockk(relaxed = true), mockk(relaxed = true))
            model.editLink { it.copy(address = address) }
            model.saveLink(true)
            coVerify(exactly = 0) { link.save(any()) }
            assertFalse(model.link.value.enabled)
            assertTrue(model.message.value, model.message.value.orEmpty().contains(address))
            // Unlinking never waits for a good address.
            model.saveLink(false)
            coVerify(exactly = 1) { link.save(HachidoriConfig(address, enabled = false)) }
        }
    }

    @Test
    fun `an Anki address that isn't one is refused before it's saved`() {
        for (address in bad) {
            val settings = mockk<AnkiSettings>(relaxed = true) { every { config } returns flowOf(AnkiConfig()) }
            val model = AnkiSettingsViewModel(settings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
            model.edit { it.copy(address = address) }
            model.saveAndTest()
            coVerify(exactly = 0) { settings.save(any()) }
            assertTrue(model.check.value, model.check.value.orEmpty().contains(address))
        }
    }

    @Test
    fun `an inbox address that isn't one is refused before it's saved`() {
        for (address in bad) {
            val inbox = mockk<SampleInbox>(relaxed = true) {
                every { config } returns flowOf(InboxConfig())
                coEvery { local() } returns emptyMap()
            }
            val catalog = mockk<app.genkan.yomikata.YomikataCatalog>(relaxed = true) { every { config } returns flowOf(app.genkan.yomikata.CatalogConfig()) }
            val model = YomikataSettingsViewModel(inbox, mockk(relaxed = true), catalog)
            model.edit { InboxConfig(address, "token") }
            model.saveAndTest()
            coVerify(exactly = 0) { inbox.save(any()) }
            assertTrue(model.check.value, model.check.value.orEmpty().contains(address))
        }
    }

    @Test
    fun `good addresses and empty ones still save`() {
        for (address in listOf("", "192.168.1.5", "anki.example:8765", "https://anki.example/path", "[fe80::1]:8765")) {
            val settings = mockk<AnkiSettings>(relaxed = true) { every { config } returns flowOf(AnkiConfig()) }
            val model = AnkiSettingsViewModel(settings, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
            model.edit { it.copy(address = address) }
            model.saveAndTest()
            coVerify(exactly = 1) { settings.save(any()) }
        }
        for (address in listOf("", "192.168.1.5", "pc.example:8771", "wss://pc.example/link")) {
            val link = mockk<HachidoriLink>(relaxed = true) { every { config } returns flowOf(HachidoriConfig()) }
            val model = WordsSettingsViewModel(mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), link, mockk(relaxed = true), mockk(relaxed = true))
            model.editLink { it.copy(address = address) }
            model.saveLink(true)
            coVerify(exactly = 1) { link.save(HachidoriConfig(address, enabled = true)) }
        }
    }

    @Test
    fun `a RomM address that isn't one fails the sign-in with a message`() = runBlocking<Unit> {
        val logins = listOf<RomMSession.(String) -> Unit>({ startDeviceLogin(it) }, { loginWithPairingCode(it, "ABCD1234") })
        for (address in bad) for (login in logins) {
            val store = mockk<RomMAccountStore>(relaxed = true) { coEvery { current() } returns null }
            val session = RomMSession(store, OkHttpClient())
            session.state.first { it == RomMState.SignedOut }
            session.login(address)
            val failed = withTimeout(10_000) { session.state.first { it is RomMState.Failed } } as RomMState.Failed
            assertTrue(failed.message, failed.message.contains(address))
        }
    }
}
