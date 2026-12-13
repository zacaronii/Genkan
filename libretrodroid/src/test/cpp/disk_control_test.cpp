// Genkan: a game's disks, through libretro's older and newer call for them (diskcontrol.h).
#include <cstdio>
#include <cstring>

#include "diskcontrol.h"

using libretrodroid::DiskControl;

namespace {

int failures = 0;

void check(bool ok, const char *what) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", what);
        failures++;
    }
}

// A made-up drive that, like LRPS2's and Dolphin's, only takes another disk while it's open, and
// says no to being opened or closed twice.
bool trayOpen;
unsigned disk, disks;

bool setEject(bool open) {
    if (trayOpen == open) return false;
    trayOpen = open;
    return true;
}
bool getEject() { return trayOpen; }
unsigned getIndex() { return disk; }
bool setIndex(unsigned index) {
    if (!trayOpen) return false;
    disk = index;
    return true;
}
bool refuseIndex(unsigned) { return false; }
unsigned getCount() { return disks; }
unsigned otherCount() { return 5; }
bool replaceDisk(unsigned, const retro_game_info *) { return false; }
bool addDisk() { return false; }

void newDrive(unsigned count) {
    trayOpen = false;
    disk = 0;
    disks = count;
}

retro_disk_control_callback older() {
    return { setEject, getEject, getIndex, setIndex, getCount, replaceDisk, addDisk };
}

// The three functions the newer call adds may be null, and are here.
retro_disk_control_ext_callback newer() {
    return { setEject, getEject, getIndex, setIndex, getCount, replaceDisk, addDisk, nullptr, nullptr, nullptr };
}

void changes(const DiskControl &control, const char *call) {
    check(control.count() == 2 && control.current() == 0, call);
    check(control.insert(1) && control.current() == 1 && !trayOpen, call);
    // In two steps, as the player swaps: out, then in.
    check(control.eject() && trayOpen, call);
    check(control.insert(0) && control.current() == 0 && !trayOpen, call);
    check(!control.insert(2) && control.current() == 0 && !trayOpen, call);
}

void olderCall() {
    newDrive(2);
    DiskControl control;
    auto given = older();
    check(control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &given), "the older call is taken");
    changes(control, "the older call changes disks");
}

void newerCall() {
    newDrive(2);
    DiskControl control;
    auto given = newer();
    check(control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given), "the newer call is taken");
    changes(control, "the newer call changes disks, its own functions null");
}

void version() {
    DiskControl control;
    unsigned version = 0;
    check(control.answer(RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION, &version) && version == 1, "a core that asks is told of the newer call");
    check(!control.answer(RETRO_ENVIRONMENT_GET_DISK_CONTROL_INTERFACE_VERSION, nullptr), "nowhere to answer");
    check(!control.answer(RETRO_ENVIRONMENT_SET_ROTATION, &version), "another call isn't a disk one");
}

void bothCalls() {
    newDrive(2);
    auto first = older();
    first.get_num_images = otherCount;
    auto then = newer();
    DiskControl control;
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &first);
    check(control.count() == 5, "the older call counts until another comes");
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &then);
    changes(control, "a core that makes both, the newer last");

    newDrive(2);
    auto last = older();
    auto before = newer();
    before.get_num_images = otherCount;
    DiskControl other;
    other.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &before);
    other.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &last);
    changes(other, "a core that makes both, the older last");
}

void keepsACopy() {
    newDrive(2);
    DiskControl control;
    {
        auto given = newer();
        control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given);
        std::memset(&given, 0, sizeof given);
    }
    changes(control, "the core's own struct can go");
    {
        auto given = older();
        control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &given);
        std::memset(&given, 0, sizeof given);
    }
    changes(control, "the core's own older struct can go");
}

void notTaken() {
    newDrive(2);
    auto given = newer();
    given.set_image_index = refuseIndex;
    DiskControl control;
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given);
    check(control.eject() && trayOpen, "the drive is opened for a disk");
    check(!control.insert(1) && !trayOpen && control.current() == 0, "a disk the core doesn't take leaves the drive closed on the one before");
}

void nothing(const DiskControl &control, const char *when) {
    newDrive(2);
    check(control.count() == 0 && control.current() == 0 && !control.eject() && !control.insert(0) && !trayOpen, when);
}

void noneLeft() {
    DiskControl control;
    nothing(control, "no call made");
    auto given = newer();
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given);
    control.clear();
    nothing(control, "the core is gone");
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given);
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, nullptr);
    nothing(control, "the newer call with nothing");
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_EXT_INTERFACE, &given);
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, nullptr);
    nothing(control, "the older call with nothing");
}

void missingFunctions() {
    retro_disk_control_callback without[3] = { older(), older(), older() };
    without[0].set_eject_state = nullptr;
    without[1].set_image_index = nullptr;
    without[2].get_num_images = nullptr;
    for (auto &given : without) {
        DiskControl control;
        control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &given);
        nothing(control, "a function a swap needs is missing");
    }
    newDrive(2);
    disk = 1;
    auto silent = older();
    silent.get_image_index = nullptr;
    DiskControl control;
    control.answer(RETRO_ENVIRONMENT_SET_DISK_CONTROL_INTERFACE, &silent);
    check(control.count() == 2 && control.current() == 0 && control.insert(1), "a core that doesn't say which disk is in");
}

}

int main() {
    olderCall();
    newerCall();
    version();
    bothCalls();
    keepsACopy();
    notTaken();
    noneLeft();
    missingFunctions();
    if (failures == 0) std::puts("disk control: ok");
    return failures == 0 ? 0 : 1;
}
