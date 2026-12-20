/*
 * Genkan: the size of the picture a core hands over, for the Yomikata script's reader.picture()
 * (scripthost.h). There is none before the first frame, so the frames tell it: called with each
 * frame's size as the core gives it, the whole of a stacked frame of two screens, and the script hears
 * of it only when it changes, or when a script or a state has loaded (ScriptHost::picture).
 */
#ifndef LIBRETRODROID_SCRIPTPICTURE_H
#define LIBRETRODROID_SCRIPTPICTURE_H

namespace libretrodroid {

/** On the frame's thread; cheap when the size is the last one's. Defined in scriptjni.cpp. */
void scriptPictureShown(unsigned width, unsigned height);
/** The game has ended: the next game's script mustn't be told this one's picture. */
void scriptPictureGone();

}

#endif
