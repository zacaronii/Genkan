package app.genkan.library

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/** How the library shows a console's games on the top screen. */
enum class LibraryView {
    /** A row of game cases, face-out, flipped through one at a time. */
    SHELF,
    /** The cover grid, for browsing a long list quickly. */
    GRID;

    /** The other view, for the toggle button. */
    fun toggled(): LibraryView = if (this == SHELF) GRID else SHELF

    companion object {
        /** The view a new install starts in. */
        val DEFAULT = SHELF

        /** The view stored as [name], or [DEFAULT] when nothing (or something unknown) is stored. */
        fun parse(name: String?): LibraryView = entries.firstOrNull { it.name == name } ?: DEFAULT
    }
}

private val Context.libraryStore: DataStore<Preferences> by preferencesDataStore(name = "library")

/** Remembers which [LibraryView] the library was last left in, and the library's other choices. */
@Singleton
class LibraryViewSettings @Inject constructor(@ApplicationContext private val context: Context) {

    val view: Flow<LibraryView> = context.libraryStore.data.map { LibraryView.parse(it[VIEW]) }

    suspend fun setView(view: LibraryView) {
        context.libraryStore.edit { it[VIEW] = view.name }
    }

    /** Whether starting a game plays the insert animation (on unless switched off). */
    val insertAnimation: Flow<Boolean> = context.libraryStore.data.map { it[INSERT_ANIMATION] != false }

    suspend fun setInsertAnimation(on: Boolean) {
        context.libraryStore.edit { it[INSERT_ANIMATION] = on }
    }

    /** Whether installed games' manuals are fetched in the background after a sync; on by default. */
    val prefetchManuals: Flow<Boolean> = context.libraryStore.data.map { it[PREFETCH_MANUALS] != false }

    suspend fun setPrefetchManuals(on: Boolean) {
        context.libraryStore.edit { it[PREFETCH_MANUALS] = on }
    }

    /**
     * Whether the shelf draws the focused game as a full box from its scans (where it has a front
     * and a spine): on unless switched off.
     */
    val fullBox: Flow<Boolean> = context.libraryStore.data.map { it[FULL_BOX] != false }

    suspend fun setFullBox(on: Boolean) {
        context.libraryStore.edit { it[FULL_BOX] = on }
    }

    /** The sort and filter for consoles' games (not "Continue playing" or "Favourites"). */
    val order: Flow<LibraryOrder> = context.libraryStore.data.map(::orderOf)

    suspend fun setOrder(order: LibraryOrder) {
        context.libraryStore.edit { store(it, order) }
    }

    /** Whether the home screen plays its UI sounds (UiFeedback); off unless switched on. */
    val uiSounds: Flow<Boolean> = context.libraryStore.data.map { it[UI_SOUNDS] == true }

    suspend fun setUiSounds(on: Boolean) {
        context.libraryStore.edit { it[UI_SOUNDS] = on }
    }

    /** Whether the home screen's moves and choices come with a haptic (UiFeedback); on unless switched off. */
    val haptics: Flow<Boolean> = context.libraryStore.data.map { it[HAPTICS] != false }

    suspend fun setHaptics(on: Boolean) {
        context.libraryStore.edit { it[HAPTICS] = on }
    }

    /** Whether the offer to make Genkan the Home screen has been answered (HomeOffer), either way. */
    val homeOfferAnswered: Flow<Boolean> = context.libraryStore.data.map { it[HOME_OFFER_ANSWERED] == true }

    suspend fun setHomeOfferAnswered() {
        context.libraryStore.edit {
            it[HOME_OFFER_ANSWERED] = true
            it.remove(HOME_OFFER_PENDING)
        }
    }

    /** Whether the Home offer was made and not yet answered: it comes back at the next start. */
    val homeOfferPending: Flow<Boolean> = context.libraryStore.data.map { it[HOME_OFFER_PENDING] == true }

    suspend fun setHomeOfferPending() {
        context.libraryStore.edit { it[HOME_OFFER_PENDING] = true }
    }

    /** Each platform's usual cover shape, as the shelf measured it (CoverShapes). */
    val coverShapes: Flow<Map<String, Float>> = context.libraryStore.data.map { CoverShapes.decode(it[COVER_SHAPES]) }

    suspend fun setCoverShapes(shapes: Map<String, Float>) {
        context.libraryStore.edit { it[COVER_SHAPES] = CoverShapes.encode(shapes) }
    }

    internal companion object {
        /** The sort and filter as [prefs] hold them. */
        fun orderOf(prefs: Preferences) = LibraryOrder(LibrarySort.parse(prefs[SORT]), prefs[DOWNLOADED_ONLY] == true)

        /** Writes [order] into [prefs], for [orderOf] to read back. */
        fun store(prefs: MutablePreferences, order: LibraryOrder) {
            prefs[SORT] = order.sort.name
            prefs[DOWNLOADED_ONLY] = order.downloadedOnly
        }

        private val SORT = stringPreferencesKey("sort")
        private val DOWNLOADED_ONLY = booleanPreferencesKey("downloaded_only")
        private val VIEW = stringPreferencesKey("view")
        private val INSERT_ANIMATION = booleanPreferencesKey("insert_animation")
        private val FULL_BOX = booleanPreferencesKey("full_box")
        private val PREFETCH_MANUALS = booleanPreferencesKey("prefetch_manuals")
        private val COVER_SHAPES = stringPreferencesKey("cover_shapes")
        private val UI_SOUNDS = booleanPreferencesKey("ui_sounds")
        private val HAPTICS = booleanPreferencesKey("haptics")
        private val HOME_OFFER_ANSWERED = booleanPreferencesKey("home_offer_answered")
        private val HOME_OFFER_PENDING = booleanPreferencesKey("home_offer_pending")
    }
}
