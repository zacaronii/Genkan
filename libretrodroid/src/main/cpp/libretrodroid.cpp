/*
 *     Copyright (C) 2019  Filippo Scognamiglio
 *
 *     This program is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     This program is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

#include <jni.h>

#include <EGL/egl.h>
#include <GLES3/gl3.h>

#include <chrono>
#include <string>
#include <utility>
#include <vector>
#include <unordered_set>

#include "vulkanbridge.h"
#include "libretrodroid.h"
#include "cheevos.h"
#include "genkantap.h"
#include "framestats.h"
#include "utils/libretrodroidexception.h"
#include "log.h"
#include "core.h"
#include "audio.h"
#include "video.h"
#include "renderers/renderer.h"
#include "fpssync.h"
#include "input.h"
#include "rumble.h"
#include "shadermanager.h"
#include "utils/javautils.h"
#include "environment.h"
#include "renderers/es3/framebufferrenderer.h"
#include "renderers/es2/imagerendereres2.h"
#include "renderers/es3/imagerendereres3.h"
#include "utils/utils.h"
#include "utils/rect.h"
#include "errorcodes.h"
#include "vfs/vfs.h"

namespace libretrodroid {

uintptr_t LibretroDroid::callback_get_current_framebuffer() {
    return LibretroDroid::getInstance().handleGetCurrentFrameBuffer();
}

void LibretroDroid::callback_hw_video_refresh(
    const void *data,
    unsigned width,
    unsigned height,
    size_t pitch
) {
    LOGD("hw video refresh callback called %i %i", width, height);
    LibretroDroid::getInstance().handleVideoRefresh(data, width, height, pitch);
}

void LibretroDroid::callback_audio_sample(int16_t left, int16_t right) {
    LOGE("callback audio sample (left, right) has been called");
}

size_t LibretroDroid::callback_set_audio_sample_batch(const int16_t *data, size_t frames) {
    return LibretroDroid::getInstance().handleAudioCallback(data, frames);
}

void LibretroDroid::callback_retro_set_input_poll() {
    // Do nothing in here...
}

int16_t LibretroDroid::callback_set_input_state(
    unsigned int port,
    unsigned int device,
    unsigned int index,
    unsigned int id
) {
    return LibretroDroid::getInstance().handleSetInputState(port, device, index, id);
}

void LibretroDroid::updateAudioSampleRateMultiplier() {
    if (audio) {
        audio->setPlaybackSpeed(frameSpeed);
    }
}

// TODO... Do we really need this?
void LibretroDroid::resetGlobalVariables() {
    core = nullptr;
    audio = nullptr;
    video = nullptr;
    fpsSync = nullptr;
    input = nullptr;
    rumble = nullptr;
}

int LibretroDroid::availableDisks() {
    return Environment::getInstance().getRetroDiskControlCallback() != nullptr
           ? Environment::getInstance().getRetroDiskControlCallback()->get_num_images()
           : 0;
}

int LibretroDroid::currentDisk() {
    return Environment::getInstance().getRetroDiskControlCallback() != nullptr
           ? Environment::getInstance().getRetroDiskControlCallback()->get_image_index()
           : 0;
}

bool LibretroDroid::ejectDisk() {
    auto control = Environment::getInstance().getRetroDiskControlCallback();
    return control != nullptr && control->set_eject_state(true);
}

bool LibretroDroid::insertDisk(unsigned int index) {
    auto control = Environment::getInstance().getRetroDiskControlCallback();
    if (control == nullptr || index >= control->get_num_images()) return false;
    // The tray must be open to change what's in it; a core may close it itself.
    control->set_eject_state(true);
    if (!control->set_image_index(index)) return false;
    return control->set_eject_state(false);
}

void LibretroDroid::changeDisk(unsigned int index) {
    if (Environment::getInstance().getRetroDiskControlCallback() == nullptr) {
        LOGE("Cannot swap disk. This platform does not support it.");
        return;
    }

    if (index < 0 || index >= Environment::getInstance().getRetroDiskControlCallback()->get_num_images()) {
        LOGE("Requested image index is not valid.");
        return;
    }

    if (Environment::getInstance().getRetroDiskControlCallback()->get_image_index() != index) {
        Environment::getInstance().getRetroDiskControlCallback()->set_eject_state(true);
        Environment::getInstance().getRetroDiskControlCallback()->set_image_index((unsigned) index);
        Environment::getInstance().getRetroDiskControlCallback()->set_eject_state(false);
    }
}

void LibretroDroid::updateVariable(const Variable& variable) {
    Environment::getInstance().updateVariable(variable.key, variable.value);
}

std::vector<Variable> LibretroDroid::getVariables() {
    return Environment::getInstance().getVariables();
}

std::vector<std::vector<struct Controller>> LibretroDroid::getControllers() {
    return Environment::getInstance().getControllers();
}

void LibretroDroid::setControllerType(unsigned int port, unsigned int type) {
    core->retro_set_controller_port_device(port, type);
}

bool LibretroDroid::unserializeState(int8_t *data, size_t size) {
    std::lock_guard<std::mutex> lock(coreLock);

    return core->retro_unserialize(data, size);
}

JNIEXPORT jboolean JNICALL LibretroDroid::unserializeSRAM(int8_t* data, size_t size) {
    return unserializeMemory(RETRO_MEMORY_SAVE_RAM, data, size);
}

std::vector<int8_t> LibretroDroid::serializeSRAM() {
    return serializeMemory(RETRO_MEMORY_SAVE_RAM);
}

// Genkan: a core's memory by its id (save RAM, a cartridge's clock), as RetroArch keeps it. A file
// larger than the core's memory loads as far as it fits, as RetroArch loads it (another core judged
// the cartridge's RAM larger); SramSaver keeps the file as it was before writing over it.
bool LibretroDroid::unserializeMemory(unsigned id, int8_t* data, size_t size) {
    std::lock_guard<std::mutex> lock(coreLock);

    size_t memorySize = core->retro_get_memory_size(id);
    void *memory = core->retro_get_memory_data(id);

    if (memory == nullptr || memorySize == 0) {
        LOGE("Cannot load memory %u: the core has none", id);
        return false;
    }

    if (size > memorySize) {
        LOGW("Memory %u: the file's %zu bytes are more than the core's %zu; loading the first %zu", id, size, memorySize, memorySize);
        size = memorySize;
    }

    memcpy(memory, data, size);

    return true;
}

std::vector<int8_t> LibretroDroid::serializeMemory(unsigned id) {
    std::lock_guard<std::mutex> lock(coreLock);

    size_t size = core->retro_get_memory_size(id);
    auto *memory = static_cast<int8_t *>(core->retro_get_memory_data(id));
    if (memory == nullptr || size == 0) return {};
    return std::vector<int8_t>(memory, memory + size);
}

void LibretroDroid::onSurfaceChanged(unsigned int width, unsigned int height) {
    LOGD("Performing libretrodroid onSurfaceChanged");
    video->updateScreenSize(width, height);
}

void LibretroDroid::onSurfaceCreated() {
    LOGD("Performing libretrodroid onSurfaceCreated");

    struct retro_system_av_info system_av_info {};
    core->retro_get_system_av_info(&system_av_info);

    video = nullptr;
    // Genkan: a new surface is a new context; the old one's pixel buffers went with it.
    forgetGlFrames();

    Video::RenderingOptions renderingOptions {
        Environment::getInstance().isUseHwAcceleration(),
        system_av_info.geometry.base_width,
        system_av_info.geometry.base_height,
        Environment::getInstance().isUseDepth(),
        Environment::getInstance().isUseStencil(),
        openglESVersion,
        Environment::getInstance().getPixelFormat()
    };

    auto newVideo = new Video(
        renderingOptions,
        fragmentShaderConfig,
        framesFromBottom(),
        Environment::getInstance().getScreenRotation(),
        skipDuplicateFrames,
        immersiveModeEnabled,
        viewportRect,
        immersiveModeConfig,
        viewportAlignment
    );

    video = std::unique_ptr<Video>(newVideo);

    // Genkan: a core given Vulkan has its device made now, before its context reset, as RetroArch
    // does; a new GL context makes the GL side of its frames again. A device that can't be made
    // ends the game (the JNI call reports the bridge's failure), and the player starts it again on GL.
    auto &vulkan = VulkanBridge::getInstance();
    if (vulkan.isAccepted()) {
        vulkan.onGlContextCreated();
        if (!vulkan.createContext()) return;
    }

    if (Environment::getInstance().getHwContextReset() != nullptr) {
        Environment::getInstance().getHwContextReset()();
    }
}

void LibretroDroid::onMotionEvent(
    unsigned int port,
    unsigned int source,
    float xAxis,
    float yAxis
) {
    LOGD("Received motion event: %d %.2f, %.2f", source, xAxis, yAxis);
    if (input) {
        input->onMotionEvent(port, source, xAxis, yAxis);
    }
}

void LibretroDroid::onTouchEvent(float xAxis, float yAxis) {
    LOGD("Received touch event: %.2f, %.2f", xAxis, yAxis);
    if (input && video) {
        auto [x, y] = video->getLayout().getRelativePosition(xAxis, yAxis);
        input->setKeepPointer(GenkanTap::getInstance().isKeepPointer());
        input->onMotionEvent(0, Input::MOTION_SOURCE_POINTER, x, y);
    }
}

void LibretroDroid::onKeyEvent(unsigned int port, int action, int keyCode) {
    LOGD("Received key event with action (%d) and keycode (%d)", action, keyCode);
    if (input) {
        input->onKeyEvent(port, action, keyCode);
    }
}

void LibretroDroid::create(
    unsigned int GLESVersion,
    const std::string& soFilePath,
    const std::string& systemDir,
    const std::string& savesDir,
    std::vector<Variable> variables,
    const ShaderManager::Config& shaderConfig,
    float refreshRate,
    bool lowLatencyAudio,
    bool enableVirtualFileSystem,
    bool enableMicrophone,
    bool duplicateFrames,
    std::optional<ImmersiveMode::Config> immersiveModeConfig,
    const std::string& language
) {
    LOGD("Performing libretrodroid create");

    resetGlobalVariables();

    Environment::getInstance().initialize(systemDir, savesDir, &callback_get_current_framebuffer);
    Environment::getInstance().setLanguage(language);
    Environment::getInstance().setEnableVirtualFileSystem(enableVirtualFileSystem);
    Environment::getInstance().setEnableMicrophone(enableMicrophone);

    openglESVersion = GLESVersion;
    screenRefreshRate = refreshRate;
    skipDuplicateFrames = duplicateFrames;
    immersiveModeEnabled = GLESVersion >= 3 && immersiveModeConfig.has_value();
    this->immersiveModeConfig = immersiveModeConfig.value_or(ImmersiveMode::Config{});
    audioEnabled = true;
    frameSpeed = 1;

    core = std::make_unique<Core>(soFilePath);

    core->retro_set_video_refresh(&callback_hw_video_refresh);
    core->retro_set_environment(&Environment::callback_environment);
    core->retro_set_audio_sample(&callback_audio_sample);
    core->retro_set_audio_sample_batch(&callback_set_audio_sample_batch);
    core->retro_set_input_poll(&callback_retro_set_input_poll);
    core->retro_set_input_state(&callback_set_input_state);

    std::for_each(variables.begin(), variables.end(), [&](const Variable& v) {
        updateVariable(v);
    });

    core->retro_init();

    preferLowLatencyAudio = lowLatencyAudio;

    // HW accelerated cores are only supported on opengles 3.
    if (Environment::getInstance().isUseHwAcceleration() && openglESVersion < 3) {
        throw LibretroDroidError("OpenGL ES 3 is required for this Core", ERROR_GL_NOT_COMPATIBLE);
    }

    fragmentShaderConfig = shaderConfig;

    rumble = std::make_unique<Rumble>();
}

void LibretroDroid::loadGameFromPath(const std::string& gamePath) {
    LOGD("Performing libretrodroid loadGameFromPath");
    struct retro_system_info system_info {};
    core->retro_get_system_info(&system_info);

    struct retro_game_info game_info {};
    game_info.path = Utils::cloneToCString(gamePath);
    game_info.meta = nullptr;

    if (system_info.need_fullpath) {
        game_info.data = nullptr;
        game_info.size = 0;
    } else {
        struct Utils::ReadResult file = Utils::readFileAsBytes(gamePath);
        game_info.data = file.data;
        game_info.size = file.size;
    }

    bool result = core->retro_load_game(&game_info);
    if (!result) {
        LOGE("Cannot load game. Leaving.");
        throw std::runtime_error("Cannot load game");
    }

    afterGameLoad();
}

void LibretroDroid::loadGameFromBytes(const int8_t *data, size_t size) {
    LOGD("Performing libretrodroid loadGameFromBytes");

    struct retro_system_info system_info {};
    core->retro_get_system_info(&system_info);

    struct retro_game_info game_info {};
    game_info.path = nullptr;
    game_info.meta = nullptr;

    if (system_info.need_fullpath) {
        game_info.data = nullptr;
        game_info.size = 0;
    } else {
        game_info.data = data;
        game_info.size = size;
    }

    bool result = core->retro_load_game(&game_info);
    if (!result) {
        LOGE("Cannot load game. Leaving.");
        throw std::runtime_error("Cannot load game");
    }

    afterGameLoad();
}

void LibretroDroid::loadGameFromVirtualFiles(std::vector<VFSFile> virtualFiles) {
    LOGD("Performing libretrodroid loadGameFromVirtualFiles");
    struct retro_system_info system_info {};
    core->retro_get_system_info(&system_info);

    if (virtualFiles.empty()) {
        LOGE("Calling loadGameFromVirtualFiles without any file.");
        throw std::runtime_error("Calling loadGameFromVirtualFiles without any file.");
    }

    std::string firstFilePath = virtualFiles[0].getFileName();
    int firstFileFD = virtualFiles[0].getFD();

    bool loadUsingVFS = system_info.need_fullpath || virtualFiles.size() > 1;

    struct retro_game_info game_info {};
    game_info.path = Utils::cloneToCString(firstFilePath);
    game_info.meta = nullptr;

    if (loadUsingVFS) {
        VFS::getInstance().initialize(std::move(virtualFiles));
    }

    if (loadUsingVFS) {
        game_info.data = nullptr;
        game_info.size = 0;
    } else {
        struct Utils::ReadResult file = Utils::readFileAsBytes(firstFileFD);
        game_info.data = file.data;
        game_info.size = file.size;
    }

    bool result = core->retro_load_game(&game_info);
    if (!result) {
        LOGE("Cannot load game. Leaving.");
        throw std::runtime_error("Cannot load game");
    }

    afterGameLoad();
}

void LibretroDroid::destroy() {
    std::lock_guard<std::mutex> lock(coreLock);

    LOGD("Performing libretrodroid destroy");

    if (Environment::getInstance().getHwContextDestroy() != nullptr) {
        Environment::getInstance().getHwContextDestroy()();
    }

    GenkanTap::getInstance().clear();
    core->retro_unload_game();
    core->retro_deinit();
    // Genkan: the core's Vulkan device goes after the core (vulkanbridge.h).
    VulkanBridge::getInstance().destroy();

    video = nullptr;
    core = nullptr;
    rumble = nullptr;
    fpsSync = nullptr;
    audio = nullptr;

    Environment::getInstance().deinitialize();
    VFS::getInstance().deinitialize();
}

void LibretroDroid::resume() {
    LOGD("Performing libretrodroid resume");

    input = std::make_unique<Input>();

    fpsSync->reset();
    audioPace.reset();
    stepAudioFrames = 0;
    // Genkan: held, the sound starts when it's let go.
    if (!held) audio->start();
    refreshAspectRatio();
}

void LibretroDroid::pause() {
    LOGD("Performing libretrodroid pause");
    audio->stop();

    input = nullptr;
}

void LibretroDroid::step() {
    std::lock_guard<std::mutex> lock(coreLock);

    LOGD("Stepping into retro_run()");

    // Genkan: held, the core waits; the last picture is drawn again so the screen keeps it.
    if (held) {
        Cheevos::getInstance().idle();
        if (video) video->renderFrame();
        if (fpsSync) fpsSync->wait();
        return;
    }

    unsigned frames = 1;
    if (fpsSync) {
        unsigned requestedFrames = fpsSync->advanceFrames();

        // If the application runs too slow it's better to just skip those frames.
        frames = std::min(requestedFrames, 2u);
    }

    // Genkan: a core whose sound is ahead of the frames asked of it (one whose emulation runs on a
    // thread of its own, more than a frame a run) is held back a step; not while the sound is off or
    // the game runs fast on purpose.
    size_t sound = stepAudioFrames.exchange(0);
    double made = soundPerFrame > 0 ? sound / soundPerFrame : 0;
    if (!audio || !audioEnabled || frameSpeed != 1 || soundPerFrame <= 0) {
        audioPace.reset();
    } else if (!audioPace.run(made, frames)) {
        frames = 0;
        FrameStats::getInstance().recordPaced();
    }

    videoCallbackThisStep = false;
    for (size_t i = 0; i < frames * frameSpeed; i++) {
        auto started = std::chrono::steady_clock::now();
        core->retro_run();
        // Genkan: RetroAchievements looks at each emulated frame's memory.
        Cheevos::getInstance().doFrame();
        FrameStats::getInstance().recordRun(
            std::chrono::duration_cast<std::chrono::nanoseconds>(std::chrono::steady_clock::now() - started).count()
        );
    }
    FrameStats::getInstance().recordStep();


    // Genkan: a core drawn in its video callback is drawn again when the step gave no frame.
    if (video && drawsAfterStep(video->rendersInVideoCallback(), videoCallbackThisStep)) {
        video->renderFrame();
    }

    if (fpsSync) {
        fpsSync->wait();
    }

    if (rumble && rumbleEnabled) {
        rumble->fetchFromEnvironment();
    }

    // Some games override the core geometry at runtime. These fields get updated in retro_run().
    if (video && Environment::getInstance().isGameGeometryUpdated()) {
        Environment::getInstance().clearGameGeometryUpdated();

        video->updateRendererSize(
            Environment::getInstance().getGameGeometryWidth(),
            Environment::getInstance().getGameGeometryHeight()
        );

        dirtyVideo = true;
    }

    if (video && Environment::getInstance().isScreenRotationUpdated()) {
        Environment::getInstance().clearScreenRotationUpdated();

        video->updateRotation(Environment::getInstance().getScreenRotation());
    }
}

void LibretroDroid::keepGlFrame(unsigned width, unsigned height) {
    if (glFramePixels[0] == 0) glGenBuffers(2, glFramePixels);
    GLint read = 0, alignment = 4, pack = 0;
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &read);
    glGetIntegerv(GL_PACK_ALIGNMENT, &alignment);
    glGetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &pack);
    size_t size = static_cast<size_t>(width) * height * 4;

    // This frame into the next buffer, read when the GPU gets to it.
    int now = glFrameNext;
    glBindFramebuffer(GL_READ_FRAMEBUFFER, (GLuint) video->getCurrentFramebuffer());
    glBindBuffer(GL_PIXEL_PACK_BUFFER, glFramePixels[now]);
    if (glFrameWidth[now] != width || glFrameHeight[now] != height) {
        glBufferData(GL_PIXEL_PACK_BUFFER, (GLsizeiptr) size, nullptr, GL_STREAM_READ);
    }
    glPixelStorei(GL_PACK_ALIGNMENT, 1);
    glReadPixels(0, 0, (GLsizei) width, (GLsizei) height, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    bool queued = glGetError() == GL_NO_ERROR;
    glFrameWidth[now] = queued ? width : 0;
    glFrameHeight[now] = queued ? height : 0;

    // The frame before, read by now: into the tap.
    int before = 1 - now;
    if (glFrameWidth[before] != 0) {
        size_t beforeSize = static_cast<size_t>(glFrameWidth[before]) * glFrameHeight[before] * 4;
        glBindBuffer(GL_PIXEL_PACK_BUFFER, glFramePixels[before]);
        auto *pixels = static_cast<const uint8_t *>(glMapBufferRange(GL_PIXEL_PACK_BUFFER, 0, (GLsizeiptr) beforeSize, GL_MAP_READ_BIT));
        if (pixels != nullptr) {
            GenkanTap::getInstance().keepGlFrame(pixels, glFrameWidth[before], glFrameHeight[before]);
            glUnmapBuffer(GL_PIXEL_PACK_BUFFER);
        }
    }
    glFrameNext = before;

    glPixelStorei(GL_PACK_ALIGNMENT, alignment);
    glBindBuffer(GL_PIXEL_PACK_BUFFER, (GLuint) pack);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, (GLuint) read);
}

void LibretroDroid::forgetGlFrames() {
    glFramePixels[0] = glFramePixels[1] = 0;
    glFrameWidth[0] = glFrameWidth[1] = 0;
    glFrameHeight[0] = glFrameHeight[1] = 0;
    glFrameNext = 0;
}

bool LibretroDroid::framesFromBottom() {
    auto &tap = GenkanTap::getInstance();
    return libretrodroid::framesFromBottom(Environment::getInstance().isBottomLeftOrigin(), VulkanBridge::getInstance().isAccepted(), tap.isSplitScreens(), tap.isLowerOnTop());
}

float LibretroDroid::getAspectRatio() {
    float gameAspectRatio = Environment::getInstance().retrieveGameSpecificAspectRatio();
    float ratio = gameAspectRatio > 0 ? gameAspectRatio : defaultAspectRatio;
    // Genkan: half the stacked frame is drawn here, twice as wide for its height.
    return GenkanTap::getInstance().isSplitScreens() ? ratio * 2 : ratio;
}

void LibretroDroid::refreshAspectRatio() {
    video->updateAspectRatio(getAspectRatio());
}

void LibretroDroid::setRumbleEnabled(bool enabled) {
    rumbleEnabled = enabled;
}

bool LibretroDroid::isRumbleEnabled() const {
    return rumbleEnabled;
}

void LibretroDroid::setHeld(bool value) {
    std::lock_guard<std::mutex> lock(coreLock);
    if (held == value) return;
    held = value;
    if (!audio) return;
    if (value) {
        audio->stop();
    } else {
        // Let go: the pace starts again from now, not from when it was held.
        if (fpsSync) fpsSync->reset();
        audioPace.reset();
        stepAudioFrames = 0;
        audio->start();
    }
}

void LibretroDroid::setFrameSpeed(unsigned int speed) {
    frameSpeed = speed;
    updateAudioSampleRateMultiplier();
}

void LibretroDroid::setAudioEnabled(bool enabled) {
    audioEnabled = enabled;
}

bool LibretroDroid::pictureBounds(float out[4]) {
    if (!video) return false;
    auto &bounds = video->getLayout().getRelativeForegroundBounds();
    for (int i = 0; i < 4; i++) out[i] = bounds[i];
    return bounds[2] > bounds[0] && bounds[3] > bounds[1];
}

void LibretroDroid::setShaderConfig(ShaderManager::Config shaderConfig) {
    fragmentShaderConfig = std::move(shaderConfig);
    if (video) {
        video->updateShaderType(fragmentShaderConfig);
    }
}

void LibretroDroid::handleVideoRefresh(
    const void *data,
    unsigned int width,
    unsigned int height,
    size_t pitch
) {
    videoCallbackThisStep = true;
    if (video) {
        auto &tap = GenkanTap::getInstance();
        bool presented = false;
        if (tap.isSplitScreens() && data != nullptr && data != RETRO_HW_FRAME_BUFFER_VALID) {
            // Genkan: the lower screen goes to the other display; this one draws the upper.
            tap.keepFrame(data, width, height, pitch, static_cast<retro_pixel_format>(Environment::getInstance().getPixelFormat()));
            height /= 2;
        } else if (tap.isSplitScreens() && tap.isLowerOnTop() && data == RETRO_HW_FRAME_BUFFER_VALID) {
            // Genkan: a hardware core's stacked frame, its lower screen drawn first (a 3DS's, swapped).
            // It's read back whole for the other display (and a snapshot's screen); the first half of
            // its rows from the origin, the frame's bottom half, is the upper screen this one draws. A
            // Vulkan frame is copied into the GL framebuffer first, whole and turned to GL's
            // orientation (framesorigin.h).
            auto &bridge = VulkanBridge::getInstance();
            if (presentsBeforeReadback(bridge.isAccepted(), true, true)) {
                bridge.present(width, height, (GLuint) video->getCurrentFramebuffer(), framesFromBottom());
                presented = true;
            }
            keepGlFrame(width, height);
            height /= 2;
        } else if (data != nullptr && data != RETRO_HW_FRAME_BUFFER_VALID && tap.takeFrameRequest()) {
            // Genkan: one frame at the core's own size, asked for (a snapshot's screen).
            tap.keepFrame(data, width, height, pitch, static_cast<retro_pixel_format>(Environment::getInstance().getPixelFormat()));
        }
        video->onNewFrame(data, width, height, pitch);

        // Genkan: a Vulkan core's frame is copied into the framebuffer the GL path draws from, once
        // it has grown to the frame's size (vulkanbridge.h). A failure ends the game after the run.
        auto &vulkan = VulkanBridge::getInstance();
        if (data == RETRO_HW_FRAME_BUFFER_VALID && vulkan.isAccepted() && !presented) {
            vulkan.present(width, height, (GLuint) video->getCurrentFramebuffer(), framesFromBottom());
        }

        if (video->rendersInVideoCallback()) {
            video->renderFrame();
        }
    }
}

size_t LibretroDroid::handleAudioCallback(const int16_t *data, size_t frames) {
    // Genkan: all the sound the core makes, heard or not: how fast its game runs, against its rate.
    FrameStats::getInstance().recordAudio(static_cast<int64_t>(frames));
    stepAudioFrames += frames;
    if (audio && audioEnabled) {
        audio->write(data, frames);
    }
    GenkanTap::getInstance().pushAudio(data, frames);
    return frames;
}

int16_t LibretroDroid::handleSetInputState(
    unsigned int port,
    unsigned int device,
    unsigned int index,
    unsigned int id
) {
    if (input) {
        return input->getInputState(port, device, index, id);
    }
    return 0;
}

uintptr_t LibretroDroid::handleGetCurrentFrameBuffer() {
    if (video) {
        return video->getCurrentFramebuffer();
    }
    return 0;
}

void LibretroDroid::reset() {
    std::lock_guard<std::mutex> lock(coreLock);

    core->retro_reset();
}

std::pair<int8_t*, size_t> LibretroDroid::serializeState() {
    std::lock_guard<std::mutex> lock(coreLock);

    size_t size = core->retro_serialize_size();
    auto data = new int8_t[size];

    core->retro_serialize(data, size);

    return std::pair(data, size);
}

void LibretroDroid::resetCheat() {
    std::lock_guard<std::mutex> lock(coreLock);

    core->retro_cheat_reset();
}

void LibretroDroid::setCheat(unsigned index, bool enabled, const std::string& code) {
    std::lock_guard<std::mutex> lock(coreLock);

    core->retro_cheat_set(index, enabled, Utils::cloneToCString(code));
}

bool LibretroDroid::requiresVideoRefresh() const {
    return dirtyVideo;
}

void LibretroDroid::clearRequiresVideoRefresh() {
    dirtyVideo = false;
}

void LibretroDroid::afterGameLoad() {
    struct retro_system_av_info system_av_info {};
    core->retro_get_system_av_info(&system_av_info);

    fpsSync = std::make_unique<FPSSync>(system_av_info.timing.fps, screenRefreshRate);
    FrameStats::getInstance().setContentFps(system_av_info.timing.fps);
    FrameStats::getInstance().setSampleRate(system_av_info.timing.sample_rate);
    soundPerFrame = system_av_info.timing.fps > 0 ? system_av_info.timing.sample_rate / system_av_info.timing.fps : 0;

    double inputSampleRate = system_av_info.timing.sample_rate * fpsSync->getTimeStretchFactor();

    audio = std::make_unique<Audio>(
        (int32_t) std::lround(inputSampleRate),
        system_av_info.timing.fps,
        preferLowLatencyAudio
    );

    updateAudioSampleRateMultiplier();

    GenkanTap::getInstance().setSampleRate((int32_t) std::lround(system_av_info.timing.sample_rate));
    GenkanTap::getInstance().setSystemRam(core->retro_get_memory_data, core->retro_get_memory_size);

    defaultAspectRatio = findDefaultAspectRatio(system_av_info);
}

float LibretroDroid::findDefaultAspectRatio(const retro_system_av_info& system_av_info) {
    float result = system_av_info.geometry.aspect_ratio;
    if (result < 0) {
        result =
            (float) system_av_info.geometry.base_width / (float) system_av_info.geometry.base_height;
    }
    return result;
}

void LibretroDroid::handleRumbleUpdates(const std::function<void(int, float, float)> &handler) {
    if (rumble && rumbleEnabled) {
        rumble->handleRumbleUpdates(handler);
    }
}

void LibretroDroid::setViewport(Rect viewportRect) {
    this->viewportRect = viewportRect;

    if (video != nullptr) {
        video->updateViewportSize(viewportRect);
    }
}

void LibretroDroid::setViewportAlignment(unsigned int viewportAlignment) {
    this-> viewportAlignment = viewportAlignment;

    if (video) {
        this->video->updateViewportAlignment(viewportAlignment);
    }
}

} //namespace libretrodroid
