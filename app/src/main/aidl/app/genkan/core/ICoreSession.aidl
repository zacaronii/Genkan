// What the built-in player's process offers the reader: the running game's memory and frames.
package app.genkan.core;

interface ICoreSession {
    /** The game's memory as (start, length, mirror 0/1) triples, at the addresses the game uses. */
    long[] regions() = 1;

    /** size bytes at address, or null when no region holds them all. */
    byte[] read(long address, int size) = 2;

    /** The next frame shown: "width", "height" and RGBA "pixels" (a SharedMemory), or null. */
    Bundle frame() = 3;

    /** Saves and closes the game; the process ends after. */
    oneway void quit() = 4;

    /** The size of the core's video RAM, 0 when it gives none. */
    long videoSize() = 5;

    /** size bytes of video RAM from offset, or null. */
    byte[] readVideo(long offset, int size) = 6;

    /** The core's savestate (retro_serialize), gzipped into the file at path; its size before gzip, or -1. */
    long saveStateTo(String path) = 7;

    /** The next frame at the core's own size (a PS1's 320x240), as frame() gives it, or null. */
    Bundle nativeFrame() = 8;

    // 9 was watchLayout (Yomikata's JSON layouts, no longer read): not reused.

    /** The lines to box over the game (ScreenText's JSON); blank or "[]": none. */
    oneway void showOverlay(String screenTextJson) = 10;

    /**
     * One moment of the game, whole: the next frame is kept, and before another runs, length
     * bytes of memory from address go into the file at path (in the snapshot folder; what can't
     * be read stays zeros). Whether it was taken; keptFrame() then gives that frame.
     */
    boolean captureTo(String path, long address, int length) = 11;

    /** The frame the last captureTo kept, at the core's own size, as frame() gives it, or null. */
    Bundle keptFrame() = 12;
    /** Draws the game with the ScreenLook named [look] from now on (this play only). */
    oneway void setLook(String look) = 13;
    /** A list to draw over the game, apart from the backlog (OverlayPanel's JSON): a choice's answers; blank: none. */
    oneway void showPanel(String panelJson) = 14;
    /** A cartridge's catalog id and header CRC-32 (SnesCartridge), "id crc"; null for a game that isn't one. */
    String cartridgeId() = 15;
    /**
     * The last millis of the game's picture as a looping GIF, written to the file at path (in the
     * Anki media folder); whether there were frames enough to make one.
     */
    boolean recentGif(String path, int millis) = 16;
    /**
     * Runs a Yomikata script for the game from now on (docs/script-api.md there): its source, its
     * data files by name (byte arrays), and the game's id and build as the catalog writes them.
     * Null when it loaded, else why not.
     */
    String loadScript(String name, in byte[] source, in Bundle data, String gameId, String buildId) = 17;
    /** Stops running the script. */
    oneway void unloadScript() = 18;
    /** The script feature level the player's reader runtime gives (yk_script_level). */
    int scriptLevel() = 19;
    /** Where the game's picture sits on the view: left, top, right, bottom as fractions; null before one is drawn. */
    float[] pictureBounds() = 20;
    /** Moves the game to its core's ladder step [step] while it runs; false when that needs a restart (or no such step). */
    boolean setTuningStep(String step) = 21;
    /** Plugs Wii controller [choice] (WiiController: nunchuk, classic, sideways) into the running Wii game; false for another console. */
    boolean setWiiController(String choice) = 22;
    /** The game's disks as [count, current] (DiskSet), when it has more than one; empty otherwise. */
    int[] disks() = 23;
    /** Swaps to disk [index]: opens the drive now and puts it in [emptyMs] later; false when it can't. */
    boolean swapDisk(int index, int emptyMs) = 24;
    /** The reader may have got or lost a screen of its own: the player asks again (ICoreHost.readerOnPlayer). */
    oneway void readerPlaceChanged() = 25;
}
