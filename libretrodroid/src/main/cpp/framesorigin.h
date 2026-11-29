// Genkan: where a hardware frame's rows start, and when a Vulkan frame is copied into the GL
// framebuffer, for a core whose two screens are stacked with the lower one first (a 3DS's) and
// split across two displays (libretrodroid.cpp's handleVideoRefresh, keepGlFrame).

#ifndef LIBRETRODROID_FRAMESORIGIN_H
#define LIBRETRODROID_FRAMESORIGIN_H

namespace libretrodroid {

/**
 * The split reads a stacked frame in GL's orientation: its first half of rows from the origin is
 * the upper screen. A GL core draws so already; a Vulkan core's frame starts at the top, so it's
 * copied in upside down and drawn as one that starts at the bottom.
 */
inline bool framesFromBottom(bool coreBottomLeft, bool vulkan, bool split, bool lowerOnTop) {
    return coreBottomLeft || (vulkan && split && lowerOnTop);
}

/**
 * A split Vulkan frame is copied into the GL framebuffer before it's read back for the other
 * display, and whole: after, the readback would read the frame before (or nothing), and the copy
 * only the half the upper display draws.
 */
inline bool presentsBeforeReadback(bool vulkan, bool split, bool lowerOnTop) {
    return vulkan && split && lowerOnTop;
}

} // namespace libretrodroid

#endif // LIBRETRODROID_FRAMESORIGIN_H
