#ifndef LIBRETRODROID_CHEEVOS_H
#define LIBRETRODROID_CHEEVOS_H

#include <jni.h>
#include <atomic>
#include <map>
#include <mutex>
#include <string>

#include "rc_client.h"
#include "rc_libretro.h"

namespace libretrodroid {

/**
 * Genkan: RetroAchievements in the built-in player, through rcheevos' rc_client. The server calls,
 * the login, the game's load and each event go to a Java bridge (com.swordfish.libretrodroid.Cheevos);
 * memory is read through rc_libretro's regions, made from the core's memory map. Softcore, or
 * hardcore when the player asks (its rules — no state loads, no fast-forward — are the frontend's).
 */
class Cheevos {
public:
    static Cheevos& getInstance() {
        static Cheevos instance;
        return instance;
    }

    /**
     * Starts a client for [bridge] (a global ref is kept); [host] null or empty is RetroAchievements
     * itself; [hardcore] as the player starts the game.
     */
    bool start(JNIEnv* env, jobject bridge, const std::string& host, bool hardcore);
    /** Hardcore on or off. Turning it on with a game loaded holds the client until [reset]. */
    void setHardcore(bool on);
    /** After the frontend reset the game: the client starts its checks again. */
    void reset();
    void loginWithToken(const std::string& user, const std::string& token);
    /** Identifies and loads the game at [path] (console [consoleId], rc_consoles.h), its memory from the core's map. */
    void loadGame(const std::string& path, uint32_t consoleId);
    /** Loads the game [hash] names, after loadGame couldn't hash its file (its memory is set up by then). */
    void loadGameByHash(const std::string& hash);
    /** A server call's answer, for the call [handle] the bridge was given; [status] the HTTP status or an RC_API_SERVER_RESPONSE_* error. */
    void serverResponse(int64_t handle, const std::string& body, int status);
    /** The game's achievements as a JSON array, for the pause menu; "[]" before a game is loaded. */
    std::string achievementsJson();
    void stop(JNIEnv* env);

    /** After each emulated frame, while a game is loaded. */
    void doFrame();
    /** While the game is held (the pause menu): keeps the client's timers going. */
    void idle();

    bool active() const { return gameLoaded.load(); }

private:
    static uint32_t readMemory(uint32_t address, uint8_t* buffer, uint32_t numBytes, rc_client_t* client);
    static void serverCall(const rc_api_request_t* request, rc_client_server_callback_t callback, void* callbackData, rc_client_t* client);
    static void onEvent(const rc_client_event_t* event, rc_client_t* client);
    static void onLogin(int result, const char* error, rc_client_t* client, void* userdata);
    static void onLoad(int result, const char* error, rc_client_t* client, void* userdata);
    static void coreMemoryInfo(uint32_t id, rc_libretro_core_memory_info_t* info);
    static void log(const char* message, const rc_client_t* client);

    JNIEnv* env();

    std::mutex lock;
    rc_client_t* client = nullptr;
    rc_libretro_memory_regions_t regions{};
    bool regionsReady = false;
    std::atomic<bool> gameLoaded{false};
    JavaVM* vm = nullptr;
    jobject bridge = nullptr;
    // The server calls waiting for their answers: a lock of their own, as rc_client may call out
    // while one of ours holds the client's.
    std::mutex pendingLock;
    int64_t nextHandle = 1;
    std::map<int64_t, std::pair<rc_client_server_callback_t, void*>> pending;
};

} // namespace libretrodroid

#endif // LIBRETRODROID_CHEEVOS_H
