// Genkan: a core's save state, taken whole or not at all (corestate.h).
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <new>

#include "corestate.h"

using libretrodroid::takeState;

namespace {

int failures = 0;
long held = 0;

void check(bool ok, const char *what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        failures++;
    }
}

// A core whose state is [size] bytes; [refusals] answers are false, each changing the size by [grows].
struct FakeCore {
    size_t size = 1000;
    int refusals = 0;
    size_t grows = 0;
    int asked = 0;

    size_t retro_serialize_size() { return size; }

    bool retro_serialize(void *data, size_t given) {
        asked++;
        if (refusals > 0) {
            refusals--;
            size += grows;
            return false;
        }
        if (given < size) return false;
        std::memset(data, 7, size);
        return true;
    }
};

}

void *operator new(size_t size) {
    held++;
    if (void *p = std::malloc(size ? size : 1)) return p;
    throw std::bad_alloc();
}
void *operator new[](size_t size) { return operator new(size); }
void operator delete(void *p) noexcept { if (p) held--; std::free(p); }
void operator delete[](void *p) noexcept { operator delete(p); }
void operator delete(void *p, size_t) noexcept { operator delete(p); }
void operator delete[](void *p, size_t) noexcept { operator delete(p); }

int main() {
    {
        FakeCore core;
        auto state = takeState(core);
        check(state.size() == 1000 && state.front() == 7 && state.back() == 7, "the state is the core's, whole");
    }
    {
        FakeCore core;
        long before = held;
        for (int i = 0; i < 10; i++) takeState(core);
        check(held == before, "ten states taken leave nothing behind");
    }
    {
        FakeCore core;
        core.refusals = 1;
        check(takeState(core).empty(), "a state the core refused is none");
        check(core.asked == 1, "a core that refused is asked once");
    }
    {
        FakeCore core;
        core.refusals = 1;
        core.grows = 24;
        auto state = takeState(core);
        check(state.size() == 1024 && state.back() == 7, "a state that outgrew its size is taken at the new one");
    }
    {
        FakeCore core;
        core.refusals = 100;
        core.grows = 24;
        check(takeState(core).empty(), "a size that keeps changing is given up");
        check(core.asked == 2, "after one more try");
    }
    {
        FakeCore core;
        core.size = 0;
        check(takeState(core).empty(), "a core without states gives none");
        check(core.asked == 0, "and isn't asked for one");
    }
    if (failures == 0) std::printf("core state: ok\n");
    return failures == 0 ? 0 : 1;
}
