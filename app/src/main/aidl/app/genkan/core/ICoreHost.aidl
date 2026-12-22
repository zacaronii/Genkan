// The reader's side of the built-in player, called from the player's process.
package app.genkan.core;

import android.content.Intent;
import android.os.ParcelFileDescriptor;
import app.genkan.core.ICoreSession;

interface ICoreHost {
    /**
     * A game started in the player; the session lasts until the player's process ends. [split]:
     * whether the core's two screens are drawn on two displays, as the player settled at its start
     * for the whole play (CoreDef.splitScreens; false for a core with one screen).
     */
    void attach(ICoreSession session, long romId, String coreId, String look, boolean split) = 1;

    /** Mono 16-bit little-endian samples the game just played, the newest at endMs (wall clock). */
    oneway void audio(in byte[] pcm, int sampleRate, long endMs) = 2;

    // 3 was layout (what a watched JSON layout read): not reused.

    /** A tap on the overlay: [text] is the line tapped, [offset] the character in it. */
    oneway void overlayTap(String text, int offset) = 4;
    /** Whether the playing game has a manual, which the stick click can bring to the bottom screen. */
    boolean hasManual() = 5;
    /** Whether the manual is open over the reader on the bottom screen. */
    boolean manualOpen() = 6;
    /** Opens the manual over the reader (fetched first when it isn't cached), or closes it. */
    oneway void setManual(boolean open) = 7;
    /** A Back in the player: closes what is open on the bottom screen first; whether it did. */
    boolean bottomBack() = 8;
    /** What the running Yomikata script said this frame: each "kind<TAB>json" (yomikata_reader.h's events). */
    oneway void scriptEvents(in String[] events) = 9;
    /** A savestate was loaded: the script was told, and forgot what was on screen. */
    oneway void scriptStateLoaded() = 10;
    /** Starts the player again with [intent] once this process has ended (a game going back to GL after Vulkan failed). */
    oneway void relaunch(in Intent intent) = 11;
    /** Whether the reader has no screen of its own (one screen, or the second one off or handed back): it opens over the game. */
    boolean readerOnPlayer() = 12;
    /**
     * Where the reader is over the game: looks the tapped text up from [offset] for the player's
     * own popup; the popup page's script, or null when nothing was found (no popup), or lookup
     * [turn] (PopupTurn) is no longer the last. Scripts and pictures come through a pipe (Piped):
     * a call's own answer has 1 MB for all of them together.
     */
    ParcelFileDescriptor popupLookup(String text, int offset, long turn) = 13;
    /**
     * What the popup page asked ("mine", "mark", "kanji", "word") of hit [index] of the entries
     * numbered [entries] (PopupShown), the ones it showed then; the script showing it, or null,
     * also when the popup has others by now.
     */
    ParcelFileDescriptor popupAction(String kind, int index, String arg, long entries) = 14;
    /** A dictionary's picture for the popup page ("<dictionary>/<file>"), or null. */
    ParcelFileDescriptor popupMedia(String path) = 15;
    /** The player's popup closed, [turn] being its last lookup: one after it stays. */
    oneway void popupClosed(long turn) = 16;
}
