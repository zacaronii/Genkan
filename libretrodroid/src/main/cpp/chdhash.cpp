/*
 *     Genkan's additions to LibretroDroid: CHD disc images for RetroAchievements' hashing.
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */
#include "chdhash.h"

#include <cstdio>
#include <cstring>
#include <string>
#include <vector>
#include <strings.h>

#include <libchdr/cdrom.h>
#include <libchdr/chd.h>

namespace libretrodroid {

namespace {

constexpr uint32_t USER_DATA = 2048;

/** A track of a disc image, as rcheevos' handlers are handed it: rcheevos' own, or one of a CHD. */
struct Track {
    void* inner = nullptr;          // rcheevos' handle, for an image that isn't a CHD
    chd_file* chd = nullptr;
    uint32_t imageFrame = 0;        // the track's first sector, as a frame of the image
    uint32_t frames = 0;            // its sectors
    uint32_t firstSector = 0;       // its first sector, counted from the disc's start
    int offset = -1;                // where a frame's user data starts; -1 an audio track (the whole frame)
    uint32_t unitBytes = CD_FRAME_SIZE; // a frame's size in the image (a DVD's: 2048)
    uint32_t perHunk = 0;
    int64_t hunkIndex = -1;
    std::vector<uint8_t> hunk;
};

rc_hash_cdreader_t fallback;

bool isChd(const char* path) {
    size_t length = path ? std::strlen(path) : 0;
    return length > 4 && strcasecmp(path + length - 4, ".chd") == 0;
}

/** Where a frame's 2048 bytes of user data start, by the track's type; -1 for audio or a type not read. */
int userDataOffset(const char* type) {
    if (std::strcmp(type, "MODE1_RAW") == 0) return 16;
    if (std::strcmp(type, "MODE2_RAW") == 0) return 24;
    if (std::strcmp(type, "MODE1") == 0 || std::strcmp(type, "MODE2_FORM1") == 0) return 0;
    return -1;
}

/** One track's metadata, and where it sits in the image and on the disc. */
struct TrackInfo {
    uint32_t number;
    uint32_t imageFrame;
    uint32_t frames;
    uint32_t firstSector;
    int offset;
    // A GD-ROM's high-density area (track 3 on), its second session.
    bool secondSession = false;
};

/** Where a GD-ROM's high-density area starts on the disc. */
constexpr uint32_t GD_HIGH_DENSITY = 45000;

std::vector<TrackInfo> tracksOf(chd_file* chd) {
    std::vector<TrackInfo> tracks;
    uint32_t frame = 0;
    uint32_t sector = 0;
    for (uint32_t index = 0;; index++) {
        char text[256] = {};
        uint32_t length = 0;
        int track = 0, frames = 0, pregap = 0, postgap = 0;
        char type[64] = {}, subtype[64] = {}, pgtype[64] = {}, pgsub[64] = {};
        int pad = 0;
        bool gd = false;
        if (chd_get_metadata(chd, CDROM_TRACK_METADATA2_TAG, index, text, sizeof(text) - 1, &length, nullptr, nullptr) == CHDERR_NONE) {
            if (std::sscanf(text, CDROM_TRACK_METADATA2_FORMAT, &track, type, subtype, &frames, &pregap, pgtype, pgsub, &postgap) != 8) break;
        } else if (chd_get_metadata(chd, GDROM_TRACK_METADATA_TAG, index, text, sizeof(text) - 1, &length, nullptr, nullptr) == CHDERR_NONE) {
            if (std::sscanf(text, GDROM_TRACK_METADATA_FORMAT, &track, type, subtype, &frames, &pad, &pregap, pgtype, pgsub, &postgap) != 9) break;
            gd = true;
        } else if (chd_get_metadata(chd, CDROM_TRACK_METADATA_TAG, index, text, sizeof(text) - 1, &length, nullptr, nullptr) == CHDERR_NONE) {
            if (std::sscanf(text, CDROM_TRACK_METADATA_FORMAT, &track, type, subtype, &frames) != 4) break;
        } else {
            break;
        }
        // A GD-ROM's high-density area starts at its own sector, after the low-density tracks.
        bool high = gd && track >= 3;
        if (high && track == 3) sector = GD_HIGH_DENSITY;
        // A pregap the image keeps (PGTYPE V...) comes before the track's own first sector.
        uint32_t kept = pgtype[0] == 'V' ? static_cast<uint32_t>(pregap) : 0;
        tracks.push_back({ static_cast<uint32_t>(track), frame + kept, static_cast<uint32_t>(frames) - kept, sector + kept, userDataOffset(type), high });
        sector += static_cast<uint32_t>(frames);
        // Each track is padded to a multiple of 4 frames in the image.
        frame += static_cast<uint32_t>(frames) + (4 - frames % 4) % 4;
    }
    return tracks;
}

/** The track rcheevos asks for: its number, or one of RC_HASH_CDTRACK_*; null when there's none such. */
const TrackInfo* pick(const std::vector<TrackInfo>& tracks, uint32_t wanted) {
    const TrackInfo* found = nullptr;
    for (const auto& t : tracks) {
        if (wanted == RC_HASH_CDTRACK_FIRST_DATA) {
            if (t.offset >= 0) return &t;
        } else if (wanted == RC_HASH_CDTRACK_LAST) {
            found = &t;
        } else if (wanted == RC_HASH_CDTRACK_FIRST_OF_SECOND_SESSION) {
            if (t.secondSession) return &t;
        } else if (wanted == RC_HASH_CDTRACK_LARGEST) {
            if (!found || t.frames > found->frames) found = &t;
        } else if (t.number == wanted) {
            return &t;
        }
    }
    return found;
}

void* RC_CCONV openTrack(const char* path, uint32_t track, const struct rc_hash_iterator* iterator) {
    if (!isChd(path)) {
        // rcheevos' own reader reads through the iterator's file reader: none, nothing to read with.
        if (!iterator) return nullptr;
        void* inner = fallback.open_track_iterator ? fallback.open_track_iterator(path, track, iterator)
            : fallback.open_track ? fallback.open_track(path, track) : nullptr;
        if (!inner) return nullptr;
        auto* handle = new Track();
        handle->inner = inner;
        return handle;
    }
    chd_file* chd = nullptr;
    if (chd_open(path, CHD_OPEN_READ, nullptr, &chd) != CHDERR_NONE) return nullptr;
    const chd_header* header = chd_get_header(chd);
    const TrackInfo* info = nullptr;
    std::vector<TrackInfo> tracks;
    if (header->unitbytes == CD_FRAME_SIZE && header->hunkbytes % header->unitbytes == 0) {
        tracks = tracksOf(chd);
        info = pick(tracks, track);
    } else if (header->unitbytes == USER_DATA && header->hunkbytes % header->unitbytes == 0 && track != RC_HASH_CDTRACK_FIRST_OF_SECOND_SESSION) {
        // A DVD (a PS2's): one data track of 2048-byte sectors, no track metadata.
        tracks.push_back({ 1, 0, static_cast<uint32_t>(header->logicalbytes / USER_DATA), 0, 0 });
        info = &tracks.front();
    }
    if (!info) {
        chd_close(chd);
        return nullptr;
    }
    auto* handle = new Track();
    handle->chd = chd;
    handle->imageFrame = info->imageFrame;
    handle->frames = info->frames;
    handle->firstSector = info->firstSector;
    handle->offset = info->offset;
    handle->unitBytes = header->unitbytes;
    handle->perHunk = header->hunkbytes / header->unitbytes;
    handle->hunk.resize(header->hunkbytes);
    return handle;
}

size_t RC_CCONV readSector(void* trackHandle, uint32_t sector, void* buffer, size_t requested) {
    auto* track = static_cast<Track*>(trackHandle);
    if (track->inner) return fallback.read_sector(track->inner, sector, buffer, requested);
    // A data track gives its sectors' user data back to back; an audio track its whole frames.
    const uint32_t each = track->offset >= 0 ? USER_DATA : CD_MAX_SECTOR_DATA;
    auto* out = static_cast<uint8_t*>(buffer);
    size_t done = 0;
    while (done < requested && sector >= track->firstSector && sector - track->firstSector < track->frames) {
        uint32_t at = track->imageFrame + (sector - track->firstSector);
        int64_t hunk = at / track->perHunk;
        if (hunk != track->hunkIndex) {
            if (chd_read(track->chd, static_cast<uint32_t>(hunk), track->hunk.data()) != CHDERR_NONE) break;
            track->hunkIndex = hunk;
        }
        const uint8_t* frame = track->hunk.data() + (at % track->perHunk) * track->unitBytes + (track->offset >= 0 ? track->offset : 0);
        size_t take = std::min<size_t>(each, requested - done);
        std::memcpy(out + done, frame, take);
        done += take;
        sector++;
    }
    return done;
}

void RC_CCONV closeTrack(void* trackHandle) {
    auto* track = static_cast<Track*>(trackHandle);
    if (track->inner) fallback.close_track(track->inner);
    if (track->chd) chd_close(track->chd);
    delete track;
}

uint32_t RC_CCONV firstTrackSector(void* trackHandle) {
    auto* track = static_cast<Track*>(trackHandle);
    if (track->inner) return fallback.first_track_sector(track->inner);
    return track->firstSector;
}

} // namespace

void chdCdReader(rc_hash_cdreader_t* reader) {
    rc_hash_get_default_cdreader(&fallback);
    std::memset(reader, 0, sizeof(*reader));
    reader->open_track_iterator = &openTrack;
    reader->read_sector = &readSector;
    reader->close_track = &closeTrack;
    reader->first_track_sector = &firstTrackSector;
}

} // namespace libretrodroid
