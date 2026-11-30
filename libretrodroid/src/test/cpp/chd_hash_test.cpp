// Genkan: rcheevos' CD reader with CHD images through libchdr (chdhash.cpp), on the made-up disc of
// disc_sector_test (fixtures/make_chd.py): an audio track of 2 frames, then a MODE1 data track of 3
// whose sector 1 is a PC Engine CD boot block.
#include <cstdio>
#include <cstring>
#include <vector>

#include "chdhash.h"

namespace {
int failures = 0;
void check(bool ok, const char *what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        failures++;
    }
}
}

int main() {
    rc_hash_cdreader_t reader;
    libretrodroid::chdCdReader(&reader);

    void *data = reader.open_track_iterator(DISC_FIXTURE, RC_HASH_CDTRACK_FIRST_DATA, nullptr);
    check(data != nullptr, "the first data track opens");
    if (data) {
        uint32_t first = reader.first_track_sector(data);
        check(first == 2, "the data track starts at disc sector 2, after the audio track's 2 frames (not its padding)");
        std::vector<uint8_t> sector(2048);
        check(reader.read_sector(data, first + 1, sector.data(), sector.size()) == 2048, "a data sector gives its 2048 bytes of user data");
        check(std::memcmp(sector.data() + 0x20, "PC Engine CD-ROM SYSTEM\0", 24) == 0, "the track's sector 1 is the boot block");
        std::vector<uint8_t> two(4096);
        check(reader.read_sector(data, first, two.data(), two.size()) == 4096 && two[0] == 0x11 && two[2047] == 0x11
                  && std::memcmp(two.data() + 2048, sector.data(), 2048) == 0,
              "two sectors read back to back, user data only: sector 0, then the boot block");
        check(reader.read_sector(data, first + 3, sector.data(), sector.size()) == 0, "nothing past the track's end");
        check(reader.read_sector(data, first - 1, sector.data(), sector.size()) == 0, "nothing before the track's start");
        reader.close_track(data);
    }

    void *last = reader.open_track_iterator(DISC_FIXTURE, RC_HASH_CDTRACK_LAST, nullptr);
    check(last && reader.first_track_sector(last) == 2, "the last track is the data track");
    if (last) reader.close_track(last);
    void *largest = reader.open_track_iterator(DISC_FIXTURE, RC_HASH_CDTRACK_LARGEST, nullptr);
    check(largest && reader.first_track_sector(largest) == 2, "the largest track is the data track (3 frames to 2)");
    if (largest) reader.close_track(largest);

    void *audio = reader.open_track_iterator(DISC_FIXTURE, 1, nullptr);
    check(audio && reader.first_track_sector(audio) == 0, "track 1, the audio track, starts the disc");
    if (audio) {
        std::vector<uint8_t> frame(2352);
        check(reader.read_sector(audio, 0, frame.data(), frame.size()) == 2352, "an audio sector is its whole frame");
        reader.close_track(audio);
    }
    check(reader.open_track_iterator(DISC_FIXTURE, RC_HASH_CDTRACK_FIRST_OF_SECOND_SESSION, nullptr) == nullptr,
          "a CD with one session has no second");
    check(reader.open_track_iterator(DISC_FIXTURE, 7, nullptr) == nullptr, "no track 7");
    check(reader.open_track_iterator("/nonexistent/disc.chd", RC_HASH_CDTRACK_FIRST_DATA, nullptr) == nullptr, "no file, no track");
    rc_hash_iterator_t iterator;
    rc_hash_initialize_iterator(&iterator, "/nonexistent/disc.cue", nullptr, 0);
    check(reader.open_track_iterator("/nonexistent/disc.cue", RC_HASH_CDTRACK_FIRST_DATA, &iterator) == nullptr,
          "an image that isn't a CHD goes to rcheevos' own reader (here: no such file)");
    rc_hash_destroy_iterator(&iterator);
    check(reader.open_track_iterator("/nonexistent/disc.cue", RC_HASH_CDTRACK_FIRST_DATA, nullptr) == nullptr,
          "and with no iterator to read through, nothing");

    if (failures == 0) std::printf("chd hash: passed\n");
    return failures == 0 ? 0 : 1;
}
