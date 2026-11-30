/*
 *     Genkan's additions to LibretroDroid: CHD disc images for RetroAchievements' hashing.
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 */
#ifndef LIBRETRODROID_CHDHASH_H
#define LIBRETRODROID_CHDHASH_H

#include "rc_hash.h"

namespace libretrodroid {

/**
 * rcheevos' CD reader with CHD images read through libchdr: a .chd's tracks from its metadata
 * (2048 bytes of user data a sector on a data track, the whole frame on audio), every other image
 * (cue/bin, iso) by rcheevos' own reader.
 */
void chdCdReader(rc_hash_cdreader_t* reader);

}

#endif
