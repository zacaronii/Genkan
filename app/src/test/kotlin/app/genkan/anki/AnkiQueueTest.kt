package app.genkan.anki

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.genkan.library.LibraryDatabase
import app.genkan.ui.AnkiSettingsViewModel
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** Which cards wait, which go and which are refused, by what AnkiConnect answers. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [36], application = Application::class)
class AnkiQueueTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).allowMainThreadQueries().build()
    private val dao = db.anki()
    private val ours = AnkiConfig(address = "anki.example")
    private val settings = mockk<AnkiSettings>(relaxed = true) {
        coEvery { current() } returns ours
        every { config } returns flowOf(ours)
    }

    /** What addNote answers for each expression; a card without an error is added. */
    private val errors = mutableMapOf<String, String>()
    private val added = mutableListOf<String>()
    private val anki = mockk<AnkiConnect>(relaxed = true) {
        coEvery { version(any()) } returns 6
        coEvery { deckNames(any()) } returns listOf("Mining")
        coEvery { modelNames(any()) } returns listOf("Lapis")
        coEvery { modelFieldNames(any(), any()) } returns listOf("Expression")
        coEvery { addNote(any(), any(), any()) } answers {
            val word = secondArg<Map<String, String>>().getValue("Expression")
            errors[word]?.let { throw AnkiConnectError(it) }
            added += word
            1L
        }
    }
    private val miner = AnkiMiner(context, settings, anki, dao, mockk(relaxed = true))

    @Before
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After
    fun close() {
        Dispatchers.resetMain()
        db.close()
    }

    private suspend fun queue(vararg words: String, error: String? = null) = words.forEachIndexed { i, word ->
        dao.enqueue(OutboxCard(expression = word, fieldsJson = """{"Expression":"$word"}""", pictureFile = null, createdAt = i.toLong(), error = error))
    }

    private suspend fun waiting() = dao.pending(100).map { it.expression }
    private suspend fun refused() = dao.refused().first().map { it.expression }

    @Test
    fun an_answer_about_the_settings_keeps_every_card_waiting() = runBlocking<Unit> {
        queue("a", "b", "c")
        for (answer in listOf("collection is not available", "deck was not found: Mining", "model was not found: Lapis", "valid api key must be provided")) {
            for (word in listOf("a", "b", "c")) errors[word] = answer
            miner.send()
            assertEquals(answer, listOf("a", "b", "c"), waiting())
            assertTrue(miner.status.value.toString(), answer in miner.status.value.toString())
        }
        // Nothing else can go either: each pass asked once.
        coVerify(exactly = 4) { anki.addNote(any(), any(), any()) }
        errors.clear()
        miner.send()
        assertEquals(listOf("a", "b", "c"), added)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun a_wrong_key_at_the_first_question_keeps_every_card_waiting() = runBlocking<Unit> {
        queue("a", "b")
        coEvery { anki.modelFieldNames(any(), any()) } throws AnkiConnectError("valid api key must be provided")
        miner.send()
        assertEquals(listOf("a", "b"), waiting())
    }

    @Test
    fun a_card_anki_cannot_take_is_refused_and_the_others_go() = runBlocking<Unit> {
        queue("a", "b", "c")
        errors["a"] = "cannot create note because it is empty"
        errors["b"] = "cannot create note because it is a duplicate"
        miner.send()
        assertEquals(listOf("a"), refused())
        assertEquals(listOf("c"), added)
        assertEquals(emptyList<String>(), waiting())
    }

    @Test
    fun an_unknown_error_keeps_its_card_and_lets_the_others_go() = runBlocking<Unit> {
        val words = (1..25).map { "w$it" }.toTypedArray()
        queue(*words)
        errors["w1"] = "something new"
        withTimeout(10_000) { miner.send() }
        assertEquals(listOf("w1"), waiting())
        assertEquals(24, added.size)
        assertTrue(miner.status.value.toString(), "something new" in miner.status.value.toString())
    }

    @Test
    fun cards_refused_for_the_settings_by_an_older_genkan_go_again_at_start() = runBlocking<Unit> {
        queue("a", error = "deck was not found: Old")
        queue("b", error = "cannot create note because it is empty")
        miner.start()
        withTimeout(10_000) { while (added.isEmpty()) kotlinx.coroutines.delay(20) }
        assertEquals(listOf("a"), added)
        assertEquals(listOf("b"), refused())
    }

    @Test
    fun saving_the_settings_tries_the_refused_cards_again() = runBlocking<Unit> {
        queue("a", error = "cannot create note because it is empty")
        val model = AnkiSettingsViewModel(settings, anki, miner, mockk(relaxed = true))
        model.saveAndTest()
        withTimeout(10_000) { while (added.isEmpty()) kotlinx.coroutines.delay(20) }
        assertEquals(emptyList<String>(), refused())
    }
}
