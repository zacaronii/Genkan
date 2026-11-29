// Genkan: which pixel buffer a GL core's frame is read into and copied out of (framering.h).
#include <cstdio>
#include <set>

#include "framering.h"

using libretrodroid::FrameRing;

namespace {

int failures = 0;

void check(bool ok, const char *what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        failures++;
    }
}

void aGpuOneFrameBehindCopiesEveryFrame() {
    // Each frame's read is done by the next frame: every frame is copied, a frame late, none dropped.
    FrameRing<3> ring;
    int previous = -1;
    for (int frame = 0; frame < 100; frame++) {
        int slot = ring.next();
        check(slot != previous, "a frame's read never goes into the buffer about to be copied");
        int out = ring.ready([&](int i) { return i == previous; });
        check(out == previous, "the frame before is the one copied");
        if (out >= 0) ring.release(out);
        previous = slot;
    }
    check(ring.copied == 99, "every frame but the last copied");
    check(ring.dropped == 0, "nothing dropped");
}

void anUnfinishedReadIsNeverCopied() {
    FrameRing<3> ring;
    ring.next();
    check(ring.ready([](int) { return false; }) == -1, "nothing copied while the GPU is still reading");
    check(ring.copied == 0 && ring.dropped == 0, "nothing counted");
}

void aSlowGpuDropsTheOldestReadNotWaits() {
    // The GPU finishes nothing for four frames: the fourth read takes the oldest buffer.
    FrameRing<3> ring;
    std::set<int> slots;
    for (int frame = 0; frame < 3; frame++) slots.insert(ring.next());
    check(slots.size() == 3, "three frames, three buffers");
    int fourth = ring.next();
    check(fourth == 0, "the oldest read's buffer is reused");
    check(ring.dropped == 1, "its read counted as dropped");
}

void theNewestFinishedReadWinsAndOlderOnesGo() {
    FrameRing<3> ring;
    int a = ring.next();
    int b = ring.next();
    int c = ring.next();
    // b and a are done, c isn't: b (newer than a) is copied, a dropped, c kept.
    int out = ring.ready([&](int i) { return i == a || i == b; });
    check(out == b, "the newest finished read is copied");
    check(!ring.queued(a), "the older finished read is dropped");
    check(ring.queued(c), "the unfinished newer read is kept");
    check(ring.dropped == 1, "one dropped");
    ring.release(out);
    check(ring.next() != c, "a free buffer is used before the unfinished read");
}

void aCancelledReadFreesItsBuffer() {
    FrameRing<2> ring;
    int a = ring.next();
    ring.cancel(a);
    check(!ring.queued(a), "its buffer is free");
    check(ring.next() == a, "and used next");
    check(ring.dropped == 0 && ring.copied == 0, "nothing counted");
}

} // namespace

int main() {
    aGpuOneFrameBehindCopiesEveryFrame();
    anUnfinishedReadIsNeverCopied();
    aSlowGpuDropsTheOldestReadNotWaits();
    theNewestFinishedReadWinsAndOlderOnesGo();
    aCancelledReadFreesItsBuffer();
    if (failures == 0) std::printf("frame_ring_test: all passed\n");
    return failures == 0 ? 0 : 1;
}
