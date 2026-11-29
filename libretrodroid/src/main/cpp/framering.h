// Genkan: which pixel buffer a GL core's frame is read into, and which one is copied out for the
// other display (libretrodroid.cpp's keepGlFrame). A read is queued each frame; a buffer is
// copied out only once the GPU has finished its read (its fence has signalled), so the copy
// never waits on the GPU. Mapping a buffer whose read was still under way made the GPU finish it
// at once, mid-frame, and a 3DS game's upper screen showed a one-frame darker picture now and
// then. A read the GPU hasn't finished by the time all the buffers are needed again is dropped
// (counted), never waited for.

#ifndef LIBRETRODROID_FRAMERING_H
#define LIBRETRODROID_FRAMERING_H

#include <cstdint>

namespace libretrodroid {

template<int N>
class FrameRing {
public:
    static_assert(N >= 2, "one buffer read while another is filled");

    /** The buffer this frame's read goes into: a free one, or else the oldest read, dropped. */
    int next() {
        int oldest = -1;
        for (int i = 0; i < N; i++) {
            if (order[i] == 0) return claim(i);
            if (oldest < 0 || order[i] < order[oldest]) oldest = i;
        }
        dropped++;
        return claim(oldest);
    }

    /**
     * The newest buffer whose read is done ([done] asks its fence), to copy out and then
     * [release]; -1 when none is. Older reads, done or not, are dropped: a newer frame is ready.
     */
    template<typename Done>
    int ready(Done done) {
        int newest = -1;
        for (int i = 0; i < N; i++) {
            if (order[i] != 0 && (newest < 0 || order[i] > order[newest]) && done(i)) newest = i;
        }
        if (newest < 0) return -1;
        for (int i = 0; i < N; i++) {
            if (order[i] != 0 && order[i] < order[newest]) {
                order[i] = 0;
                dropped++;
            }
        }
        return newest;
    }

    /** [slot] was copied out (or couldn't be): free for a new read. */
    void release(int slot) {
        order[slot] = 0;
        copied++;
    }

    /** A read that couldn't be queued: its buffer is free again, nothing counted. */
    void cancel(int slot) { order[slot] = 0; }

    bool queued(int slot) const { return order[slot] != 0; }

    void reset() {
        for (auto &o : order) o = 0;
        sequence = 0;
        copied = dropped = 0;
    }

    /** Frames copied out, and reads dropped unseen, since the last [reset]. */
    uint64_t copied = 0;
    uint64_t dropped = 0;

private:
    int claim(int slot) {
        order[slot] = ++sequence;
        return slot;
    }

    // 0: free; otherwise the order the read was queued in (higher is newer).
    uint64_t order[N] = {};
    uint64_t sequence = 0;
};

} // namespace libretrodroid

#endif // LIBRETRODROID_FRAMERING_H
