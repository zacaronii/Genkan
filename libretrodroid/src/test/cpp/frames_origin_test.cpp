// Genkan: where a hardware frame's rows start, and when a Vulkan frame is copied (framesorigin.h).
#include <cstdio>

#include "framesorigin.h"

using libretrodroid::framesFromBottom;
using libretrodroid::presentsBeforeReadback;

namespace {

int failures = 0;

void check(bool ok, const char *what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        failures++;
    }
}

} // namespace

int main() {
    // A GL core says where its frames start; the split doesn't change it.
    check(framesFromBottom(true, false, true, true), "a GL 3DS frame starts at the bottom");
    check(framesFromBottom(true, false, false, false), "any bottom-left GL frame starts at the bottom");
    check(!framesFromBottom(false, false, false, false), "a top-left software frame starts at the top");
    // A Vulkan frame starts at the top, unless it's split with the lower screen first.
    check(!framesFromBottom(false, true, false, false), "a Vulkan PS2 frame starts at the top, as before");
    check(!framesFromBottom(false, true, true, false), "a split Vulkan frame with the upper screen first stays as it is");
    check(framesFromBottom(false, true, true, true), "a split Vulkan 3DS frame is turned to start at the bottom");
    // Only that frame is copied before its readback.
    check(presentsBeforeReadback(true, true, true), "the split Vulkan 3DS frame is copied first");
    check(!presentsBeforeReadback(false, true, true), "a GL frame needs no copy");
    check(!presentsBeforeReadback(true, false, false), "an unsplit Vulkan frame is copied after, as before");
    if (failures == 0) std::printf("frames_origin_test: all passed\n");
    return failures == 0 ? 0 : 1;
}
