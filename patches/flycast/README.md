# Patches to Flycast

Genkan builds Flycast's libretro core from the commit `app/build.gradle.kts` pins (`flycastCommit`).
`buildFlycast` applies the patches here, in name order, to a copy of that source before building; a
patch that no longer applies fails the build rather than building without it. The patches' hash is
part of the cached library's name, so changing one rebuilds.

These are changes to Flycast's own code, so they are under its licence, GPL-2.0-or-later, like the rest of
the core (see NOTICE).

## 0001-frontend-required-device-extensions.patch

Genkan's fix to `core/rend/vulkan/vk_context_lr.cpp`. Flycast's libretro Vulkan negotiation
(`VkCreateDevice`) makes the device with its own list of extensions and ignores the ones the
frontend passes as required. RetroArch requires none it doesn't already get; Genkan's frontend
imports the core's frames as Android hardware buffers, which needs
`VK_ANDROID_external_memory_android_hardware_buffer` and `VK_EXT_queue_family_foreign` on the
device, so without them its Vulkan context couldn't be used ("the device lacks a function the
bridge uses") and the game fell back to GL. The patch also enables each required extension the
device has.

The same fix is upstream on Flycast's `dev` branch (flyinghead/flycast#2598, merged 2026-11-04),
not yet on its master, which the pinned commit follows. Drop this patch when `flycastCommit` moves to
a commit that includes #2598 (it will no longer apply then).

## 0002-write-vmu-changes-through.patch

The same as LRPS2's 0003: a VMU's blocks go to its file through a stdio buffer that only the next
block's seek or closing the file empties, so the last piece of a save was lost when the player ended
without closing. The patch flushes after each block.
