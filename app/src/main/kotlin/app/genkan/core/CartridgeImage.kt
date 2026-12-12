package app.genkan.core

import java.io.File

/**
 * A cartridge's image as Yomikata's harness gives a script at 0x01000000 on, for its build check
 * (docs/script-api.md there): a Game Boy's file whole, byte for byte; a Famicom's past its 16-byte
 * iNES header and the trainer it may say is there (the program, 8 KB banks, then the CHR; a file with
 * no header as it is); a Disk System disk past its fwNES header, side after side; a Mega Drive's ROM
 * as the console sees it (an SMD dump put back in order). Null for a console without one, or a file
 * too large to be one.
 *
 * A Super Famicom cartridge is served at the bus addresses the game itself reads it at instead
 * ([served]), for a core that gives no map of it (snes9x gives none at all), as Yomikata's harness
 * does: a HiROM one at 0xC00000 on, byte for byte (4 MB at most); a LoROM one in the upper halves
 * (0x8000-0xFFFF) of banks 0x00-0x3F, bank n's the game's 32 KB at n x 0x8000. No mirrors.
 */
object CartridgeImage {

    private val INES = byteArrayOf(0x4E, 0x45, 0x53, 0x1A)
    private val FWNES = byteArrayOf(0x46, 0x44, 0x53, 0x1A)
    private const val HEADER = 16
    private const val TRAINER = 512
    /** Past the largest of these (an 8 MB Game Boy Color cartridge): not one. */
    private const val MAX_SIZE = 16L * 1024 * 1024

    /** One stretch of a served image: [length] bytes from [offset] in it, read at the console's [address]. */
    data class Piece(val address: Long, val offset: Int, val length: Int)

    /** A cartridge's bytes as they are served: [image], read at each of [pieces]' addresses. */
    class Served(val image: ByteArray, val pieces: List<Piece>)

    /** Where Genkan serves an image of its own, past every console's addresses (Yomikata's). */
    const val IMAGE_AT = 0x01000000L

    /** HiROM: the game's first 4 MB at 0xC00000 on, linear. */
    private const val HIROM_AT = 0xC00000L
    private const val HIROM_MAX = 0x400000
    /** LoROM: banks 0x00-0x3F, 32 KB each in its upper half. */
    private const val LOROM_BANK = 0x8000
    private const val LOROM_BANKS = 0x40

    /** [platform]'s cartridge in [file] as it is served ([served]); null as [of] is. */
    fun served(platform: String, file: File): Served? = runCatching {
        if (platform !in PLATFORMS && platform !in SUPER_FAMICOM) return null
        if (file.length() > MAX_SIZE) return null
        served(platform, file.readBytes())
    }.getOrNull()

    /**
     * [platform]'s cartridge as it is served: a Super Famicom's at its bus addresses, another's
     * image ([of]) whole at [IMAGE_AT]; null for a console without one.
     */
    fun served(platform: String, bytes: ByteArray): Served? {
        if (platform in SUPER_FAMICOM) return superFamicom(bytes)
        val image = of(platform, bytes) ?: return null
        return Served(image, listOf(Piece(IMAGE_AT, 0, image.size)))
    }

    /** A Super Famicom game's pieces ([CartridgeImage]'s rule); null for a file too short to hold a header. */
    private fun superFamicom(bytes: ByteArray): Served? {
        val layout = SnesCartridge.layout(bytes) ?: return null
        val game = if (layout.skip == 0) bytes else bytes.copyOfRange(layout.skip, bytes.size)
        if (game.isEmpty()) return null
        val pieces = if (layout.hiRom) {
            listOf(Piece(HIROM_AT, 0, minOf(game.size, HIROM_MAX)))
        } else {
            (0 until LOROM_BANKS).mapNotNull { bank ->
                val offset = bank * LOROM_BANK
                if (offset >= game.size) null else Piece((bank.toLong() shl 16) or 0x8000L, offset, minOf(LOROM_BANK, game.size - offset))
            }
        }
        return Served(game, pieces)
    }

    private val SUPER_FAMICOM = setOf("snes", "sfam")

    /** Whether a game of [platform] has its cartridge's image served (its code there from the start). */
    fun covers(platform: String): Boolean = platform in PLATFORMS

    fun of(platform: String, file: File): ByteArray? = runCatching {
        if (platform !in PLATFORMS || file.length() > MAX_SIZE) return null
        of(platform, file.readBytes())
    }.getOrNull()

    fun of(platform: String, bytes: ByteArray): ByteArray? = when (platform) {
        "gb", "gbc" -> bytes
        "nes", "famicom" -> if (bytes.startsWith(INES)) {
            bytes.copyOfRange(minOf(bytes.size, HEADER + if ((bytes[6].toInt() and 0x04) != 0) TRAINER else 0), bytes.size)
        } else {
            bytes
        }
        "fds" -> if (bytes.startsWith(FWNES)) bytes.copyOfRange(minOf(bytes.size, HEADER), bytes.size) else bytes
        "genesis", "genesis-slash-megadrive", "megadrive" -> MegaDriveCartridge.unpack(bytes)
        else -> null
    }?.takeIf { it.isNotEmpty() }

    private val PLATFORMS = setOf("gb", "gbc", "nes", "famicom", "fds", "genesis", "genesis-slash-megadrive", "megadrive")

    private fun ByteArray.startsWith(prefix: ByteArray) = size >= HEADER && copyOf(prefix.size).contentEquals(prefix)
}
