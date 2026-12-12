// Genkan: a core's save state, taken whole or not at all.
#ifndef LIBRETRODROID_CORESTATE_H
#define LIBRETRODROID_CORESTATE_H

#include <cstddef>
#include <cstdint>
#include <vector>

namespace libretrodroid {

/**
 * [core]'s state, or nothing when it has none or refuses: a buffer it didn't fill is no state, and
 * kept as one it would replace a good one. A core whose state outgrew the size it gave (Beetle
 * Saturn) refuses once and then gives the new size, so that one is asked again.
 */
template <typename C>
std::vector<int8_t> takeState(C &core) {
    size_t size = core.retro_serialize_size();
    for (int tries = 0; tries < 2 && size > 0; tries++) {
        std::vector<int8_t> data(size);
        if (core.retro_serialize(data.data(), size)) return data;

        size_t now = core.retro_serialize_size();
        if (now == size) break;
        size = now;
    }
    return {};
}

}

#endif
