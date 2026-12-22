package app.genkan.ui

import app.genkan.download.DownloadEntity
import app.genkan.download.DownloadState
import app.genkan.launch.LocalShelves
import app.genkan.library.GameEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** The hint rows say only what the focused thing can really do. */
class HintsTest {
    private val game = GameEntity(1, 2, "psx", "Example Quest", "example quest", "e.chd", 10, null, false)
    private fun download(state: DownloadState) = DownloadEntity(1, game.name, "psx", state, path = "/x", queuedAt = 0)
    private val emulator: (String) -> String? = { "DuckStation" }
    private val none: (String) -> String? = { null }

    private fun List<ButtonHint>.text() = joinToString(" | ") { h -> h.buttons.joinToString("/") { it.label } + " " + h.action }

    @Test
    fun the_library_shows_its_few_essentials_and_a_in_a_word() {
        val nav = "▲▼ Console | ◀▶ Game"
        assertEquals("$nav | X Favourite | Select Sort & view | A Download", Hints.library(game, null, emulator).text())
        assertEquals("$nav | X Favourite | Select Sort & view | A Play", Hints.library(game, download(DownloadState.INSTALLED), emulator).text())
        assertEquals("$nav | X Favourite | Select Sort & view | A Cancel", Hints.library(game, download(DownloadState.RUNNING), emulator).text())
        assertEquals("$nav | X Favourite | Select Sort & view | A Retry", Hints.library(game, download(DownloadState.FAILED), emulator).text())
    }

    @Test
    fun without_an_emulator_a_has_no_hint() {
        assertEquals("▲▼ Console | ◀▶ Game | X Favourite | Select Sort & view", Hints.library(game, download(DownloadState.INSTALLED), none).text())
    }

    @Test
    fun an_empty_console_keeps_the_way_around() {
        assertEquals("▲▼ Console | ◀▶ Game | Select Sort & view", Hints.library(null, null, emulator).text())
    }

    @Test
    fun x_marks_or_unmarks_a_favourite() {
        assertEquals("▲▼ Console | ◀▶ Game | X Unfavourite | Select Sort & view | A Download", Hints.library(game, null, emulator, favourite = true).text())
    }

    @Test
    fun local_games_open_and_have_no_favourite() {
        val app = game.copy(platformId = LocalShelves.APPS_ID, platformSlug = LocalShelves.APPS_SLUG)
        assertEquals("▲▼ Console | ◀▶ Game | Select Sort & view | A Open", Hints.library(app, null, emulator).text())
        val pc = game.copy(platformId = LocalShelves.PC_ID, platformSlug = LocalShelves.PC_SLUG)
        assertEquals("▲▼ Console | ◀▶ Game | Select Sort & view | A Play", Hints.library(pc, null, emulator).text())
    }

    @Test
    fun on_one_screen_y_opens_the_details() {
        assertEquals("▲▼ Console | ◀▶ Game | X Favourite | Y Details | Select Sort & view | A Download", Hints.library(game, null, emulator, details = true).text())
        assertEquals("L1/R1 Console | X Favourite | Y Details | Select Sort & view | A Download", Hints.library(game, null, emulator, grid = true, details = true).text())
        // An empty console has nothing to show the details of.
        assertEquals("▲▼ Console | ◀▶ Game | Select Sort & view", Hints.library(null, null, emulator, details = true).text())
    }

    @Test
    fun the_grid_says_l1_and_r1_change_console() {
        assertEquals("L1/R1 Console | X Favourite | Select Sort & view | A Download", Hints.library(game, null, emulator, grid = true).text())
    }

    @Test
    fun the_sort_and_view_panel_closes_with_b_or_select() {
        assertEquals("A Change | B/Select Close", Hints.orderPanel.text())
    }

    @Test
    fun settings_hints_follow_the_pane_and_the_row() {
        assertEquals("A Open | B/Start Library", Hints.settings(onRows = false, rowAction = null).text())
        assertEquals("B/Start Library", Hints.settings(onRows = false, rowAction = null, groupOpens = false).text())
        assertEquals("A Turn on | B Groups | Start Library", Hints.settings(onRows = true, rowAction = Hints.settingsRow("Built-in player", false)).text())
        assertEquals("A Sync library now | B Groups | Start Library", Hints.settings(onRows = true, rowAction = Hints.settingsRow("Sync library now", null)).text())
    }

    @Test
    fun dictionary_hints_follow_the_focused_row() {
        assertEquals("A Import | B Back", Hints.dictionaries(onImport = true, enabled = false, removalArmed = false).text())
        assertEquals(
            "A Turn off | L1/R1 Move up / down | X Remove | B Back",
            Hints.dictionaries(onImport = false, enabled = true, removalArmed = false).text(),
        )
        assertEquals(
            "A Turn on | L1/R1 Move up / down | X Remove (press again) | B Back",
            Hints.dictionaries(onImport = false, enabled = false, removalArmed = true).text(),
        )
    }
}
