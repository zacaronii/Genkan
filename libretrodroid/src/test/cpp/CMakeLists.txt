# Genkan: the Yomikata script host (src/main/cpp/scripthost.cpp) with the reader runtime, built for this
# machine and run on made-up memory. app/build.gradle.kts's scriptHostTest builds and runs it.
cmake_minimum_required(VERSION 3.20)
project(script_host_test LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 20)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(YOMIKATA_READER_SHARED OFF CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/yomikata/runtime yomikata EXCLUDE_FROM_ALL)

add_executable(script_host_test script_host_test.cpp ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp/scripthost.cpp)
target_include_directories(script_host_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)
target_link_libraries(script_host_test PRIVATE yomikata_reader)

# The part of a hardware core's framebuffer its frame filled (src/main/cpp/renderers/framefill.h).
add_executable(frame_fill_test frame_fill_test.cpp)
target_include_directories(frame_fill_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp/renderers)

# A console's address read through a core's memory descriptor (src/main/cpp/memorymap.h).
add_executable(memory_map_test memory_map_test.cpp)
target_include_directories(memory_map_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# Where a touch leaves a core's pointer (src/main/cpp/pointer.h).
add_executable(pointer_test pointer_test.cpp)
target_include_directories(pointer_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# The game a core names through Genkan's private call (src/main/cpp/gameid.h).
add_executable(game_id_test game_id_test.cpp)
target_include_directories(game_id_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# Where a hardware frame's rows start, and when a Vulkan frame is copied (src/main/cpp/framesorigin.h).
add_executable(frames_origin_test frames_origin_test.cpp)
target_include_directories(frames_origin_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# When the frame loop holds a core back by how far its sound is ahead (src/main/cpp/audiopace.h).
add_executable(audio_pace_test audio_pace_test.cpp)
target_include_directories(audio_pace_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# A game's disks, through libretro's older and newer call for them (src/main/cpp/diskcontrol.h).
add_executable(disk_control_test disk_control_test.cpp)
target_include_directories(disk_control_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# A core's save state, taken whole or not at all (src/main/cpp/corestate.h).
add_executable(core_state_test core_state_test.cpp)
target_include_directories(core_state_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)

# One sector of a CHD's data track, through libchdr (src/main/cpp/discsector.cpp), on a made-up disc.
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(WITH_SYSTEM_ZLIB ON CACHE BOOL "" FORCE)
add_subdirectory(${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/libchdr libchdr EXCLUDE_FROM_ALL)
add_executable(disc_sector_test disc_sector_test.cpp ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp/discsector.cpp)
target_include_directories(disc_sector_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)
target_link_libraries(disc_sector_test PRIVATE chdr-static)
target_compile_definitions(disc_sector_test PRIVATE DISC_FIXTURE="${CMAKE_CURRENT_SOURCE_DIR}/fixtures/pce-cd-test.chd")

# rcheevos' CD reader with CHD images through libchdr (src/main/cpp/chdhash.cpp), on the same disc.
set(RCHEEVOS ${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/rcheevos)
file(GLOB RCHEEVOS_HASH_SOURCES ${RCHEEVOS}/src/rhash/*.c ${RCHEEVOS}/src/rcheevos/*.c ${RCHEEVOS}/src/rapi/*.c)
add_library(rcheevos_host STATIC ${RCHEEVOS_HASH_SOURCES} ${RCHEEVOS}/src/rc_compat.c ${RCHEEVOS}/src/rc_util.c ${RCHEEVOS}/src/rc_version.c)
target_include_directories(rcheevos_host PUBLIC ${RCHEEVOS}/include ${RCHEEVOS}/src)
add_executable(chd_hash_test chd_hash_test.cpp ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp/chdhash.cpp)
target_include_directories(chd_hash_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)
target_link_libraries(chd_hash_test PRIVATE chdr-static rcheevos_host)
target_compile_definitions(chd_hash_test PRIVATE DISC_FIXTURE="${CMAKE_CURRENT_SOURCE_DIR}/fixtures/pce-cd-test.chd")

# The frontend's side of libretro's Vulkan handover: slots, semaphores, command buffers (src/main/cpp/vulkanhandover.h).
add_executable(vulkan_handover_test vulkan_handover_test.cpp)
target_include_directories(vulkan_handover_test PRIVATE ${CMAKE_CURRENT_SOURCE_DIR}/../../main/cpp)
