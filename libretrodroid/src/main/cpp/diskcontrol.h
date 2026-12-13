// Genkan: a core's disks (a game on several), through whichever of libretro's two calls it gives them.
#ifndef LIBRETRODROID_DISKCONTROL_H
#define LIBRETRODROID_DISKCONTROL_H

#include "libretro/libretro-common/include/libretro.h"

namespace libretrodroid {

/**
 * What a core handed over to change its disks: its own copy, so nothing of the core's is read once it
 * is gone ([clear]). The newer call (RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE) begins with the
 * older one's seven functions, and those alone are used; LRPS2 and Dolphin make only the newer one.
 * A core that makes both is taken by its last. A function a core left out counts as "can't".
 */
class DiskControl {
public:
    /** The highest RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION answered: 1 has the newer call. */
    static constexpr unsigned VERSION = 1;

    /** Answers a core's call [cmd] about its disks; false for any other call. */
    bool answer(unsigned cmd, void *data) {
        switch (cmd) {
            case RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION:
                if (data == nullptr) return false;
                *static_cast<unsigned *>(data) = VERSION;
                return true;
            case RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE:
                set(static_cast<const retro_disk_control_callback *>(data));
                return true;
            case RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE:
                setExt(static_cast<const retro_disk_control_ext_callback *>(data));
                return true;
            default:
                return false;
        }
    }

    void clear() { functions = {}; }

    /** How many disks there are to change; 0 when the core can't. */
    unsigned count() const {
        return canChange() ? functions.get_num_images() : 0;
    }

    /** The disk in; 0 when the core doesn't say. */
    unsigned current() const {
        return functions.get_image_index != nullptr ? functions.get_image_index() : 0;
    }

    /** Opens the drive, for a swap in two steps. */
    bool eject() const {
        return canChange() && functions.set_eject_state(true);
    }

    /** Puts disk [index] in and closes the drive; on the disk it had when the core doesn't take that one. */
    bool insert(unsigned index) const {
        if (index >= count()) return false;
        // The tray must be open to change what's in it; a core may close it itself.
        functions.set_eject_state(true);
        bool taken = functions.set_image_index(index);
        return functions.set_eject_state(false) && taken;
    }

private:
    /** The older call; null takes back what was given. */
    void set(const retro_disk_control_callback *given) {
        functions = given != nullptr ? *given : retro_disk_control_callback {};
    }

    /** The newer call; null takes back what was given. */
    void setExt(const retro_disk_control_ext_callback *given) {
        functions = {};
        if (given == nullptr) return;
        functions.set_eject_state = given->set_eject_state;
        functions.get_eject_state = given->get_eject_state;
        functions.get_image_index = given->get_image_index;
        functions.set_image_index = given->set_image_index;
        functions.get_num_images = given->get_num_images;
        functions.replace_image_index = given->replace_image_index;
        functions.add_image_index = given->add_image_index;
    }

    bool canChange() const {
        return functions.set_eject_state != nullptr && functions.set_image_index != nullptr && functions.get_num_images != nullptr;
    }

    retro_disk_control_callback functions {};
};

}

#endif
