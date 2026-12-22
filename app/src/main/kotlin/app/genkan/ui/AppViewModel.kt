package app.genkan.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.genkan.home.DualScreenState
import app.genkan.input.PadKey
import app.genkan.library.LibrarySync
import app.genkan.library.LibraryViewSettings
import app.genkan.play.SessionTracker
import app.genkan.romm.RomMSession
import app.genkan.romm.RomMState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class Screen { LOADING, LOGIN, HOME_OFFER, LIBRARY, SETTINGS, DICTIONARIES, ANKI, READING_LOG, RETROACHIEVEMENTS, YOMIKATA, YOMIKATA_SERVERS, ANKI_SERVER, WORDS, CONSOLE, HEADPHONES, NOTICE, TUNING_STEPS, DETAILS, READING, LINES }

/** Top-screen navigation: the library when signed in, the login otherwise, settings on Start. */
@HiltViewModel
class AppViewModel @Inject constructor(
    session: RomMSession,
    private val librarySync: LibrarySync,
    private val sessionTracker: SessionTracker,
    private val viewSettings: LibraryViewSettings,
    private val dualScreen: DualScreenState,
    readingKeeper: app.genkan.play.ReadingKeeper,
) : ViewModel() {

    private val settingsOpen = MutableStateFlow(false)
    /** The settings page open over settings, if any (Dictionaries, Anki). */
    private val page = MutableStateFlow<Screen?>(null)

    /** The offer to make Genkan the Home screen is up (HomeOffer). */
    private val homeOffer = MutableStateFlow(false)

    /** The focused game's details, as a page over the library (a single screen's; Y opens it). */
    private val detailsOpen = MutableStateFlow(false)

    /** A play in an emulator app kept going while its reading is on the page (a single screen's; ReadingKeeper). */
    val reading: StateFlow<Reading?> = readingKeeper.reading

    /** A game's lines in the reader, as a page (one screen's; LinesPlace): its title while open. */
    private val _lines = MutableStateFlow<String?>(null)
    val lines: StateFlow<String?> = _lines

    private val over = combine(detailsOpen, readingKeeper.reading, _lines) { details, reading, lines -> Over(details, reading != null, lines != null) }

    private data class Over(val details: Boolean, val reading: Boolean, val lines: Boolean)

    val screen: StateFlow<Screen> = combine(session.state, settingsOpen, page, homeOffer, over) { state, settings, page, offer, (details, reading, lines) ->
        when {
            settings && page != null -> page
            settings -> Screen.SETTINGS
            state is RomMState.Loading -> Screen.LOADING
            state is RomMState.SignedIn -> when {
                offer -> Screen.HOME_OFFER
                reading -> Screen.READING
                lines -> Screen.LINES
                details -> Screen.DETAILS
                else -> Screen.LIBRARY
            }
            else -> Screen.LOGIN
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, Screen.LOADING)

    init {
        viewModelScope.launch {
            var before: RomMState = RomMState.Loading
            session.state.collect { now ->
                if (now is RomMState.SignedIn && before !is RomMState.SignedIn) {
                    val answered = viewSettings.homeOfferAnswered.first()
                    // As Android has it now: Genkan may have become Home some other way since.
                    dualScreen.refresh()
                    val isHome = dualScreen.status.value.isDefaultHome
                    if (HomeOffer.due(before, now, answered, isHome)) {
                        homeOffer.value = true
                        viewSettings.setHomeOfferPending()
                    } else if (HomeOffer.resumes(before, now, viewSettings.homeOfferPending.first(), answered, isHome)) {
                        homeOffer.value = true
                    }
                }
                before = now
            }
        }
        // Refresh the library whenever an account becomes active (app start or a new sign-in),
        // and drop it on sign-out so another account never sees the last one's games.
        viewModelScope.launch {
            session.state
                .map { (it as? RomMState.SignedIn)?.account?.let { a -> a.baseUrl + a.userId } }
                .distinctUntilChanged()
                .collect { accountKey ->
                    if (accountKey != null) {
                        // Sessions that ended while RomM was unreachable go up now.
                        launch { sessionTracker.upload() }
                        librarySync.sync()
                    } else if (session.state.value is RomMState.SignedOut) librarySync.clear()
                }
        }
    }

    private val _homeOfferRow = MutableStateFlow(HomeOffer.Answer.YES)
    /** The Home offer's row the pad is on. */
    val homeOfferRow: StateFlow<HomeOffer.Answer> = _homeOfferRow

    /** A pad key on the Home offer; the answer, if it gave one. */
    fun onHomeOfferKey(key: PadKey, repeatCount: Int): HomeOffer.Answer? {
        val result = HomeOffer.onKey(_homeOfferRow.value, key, repeatCount)
        _homeOfferRow.value = result.row
        return result.answer
    }

    /** The Home offer was answered, either way: it isn't made again. */
    fun homeOfferAnswered() {
        homeOffer.value = false
        viewModelScope.launch { viewSettings.setHomeOfferAnswered() }
    }

    fun openSettings() {
        settingsOpen.value = true
    }

    fun closeSettings() {
        settingsOpen.value = false
        page.value = null
    }

    /** A page of settings (Dictionaries, Anki): B goes back to settings, not out of them. */
    fun openPage(screen: Screen) {
        page.value = screen
    }

    fun closePage() {
        page.value = null
    }

    /** The focused game's details as a page of their own, for a device with one screen. */
    fun openDetails() {
        detailsOpen.value = true
    }

    fun closeDetails() {
        detailsOpen.value = false
    }

    /** [title]'s lines, on their page over the library or the details it was opened from. */
    fun openLines(title: String) {
        _lines.value = title
    }

    fun closeLines() {
        _lines.value = null
    }

}
