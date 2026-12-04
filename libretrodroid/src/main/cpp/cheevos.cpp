#include "cheevos.h"

#include <cstdarg>
#include <cstdio>
#include <vector>

#include "chdhash.h"
#include "genkantap.h"
#include <cstring>
#include "log.h"

namespace libretrodroid {

namespace {

/** A JSON string literal of [text]. */
std::string quoted(const char* text) {
    std::string out = "\"";
    for (const char* c = text ? text : ""; *c; c++) {
        switch (*c) {
            case '"': out += "\\\""; break;
            case '\\': out += "\\\\"; break;
            case '\n': out += "\\n"; break;
            case '\r': out += "\\r"; break;
            case '\t': out += "\\t"; break;
            default:
                if (static_cast<unsigned char>(*c) < 0x20) {
                    char buf[8];
                    snprintf(buf, sizeof(buf), "\\u%04x", *c);
                    out += buf;
                } else {
                    out += *c;
                }
        }
    }
    return out + "\"";
}

/** An achievement as the pause menu and the unlock notice read it. */
std::string achievementJson(const rc_client_achievement_t* a) {
    char head[160];
    snprintf(head, sizeof(head), "{\"id\":%u,\"points\":%u,\"unlocked\":%s,\"unlockTime\":%lld,\"progress\":",
             a->id, a->points, a->unlocked ? "true" : "false", static_cast<long long>(a->unlock_time));
    return std::string(head) + quoted(a->measured_progress) +
        ",\"title\":" + quoted(a->title) +
        ",\"description\":" + quoted(a->description) +
        ",\"badge\":" + quoted(a->unlocked ? a->badge_url : a->badge_locked_url) + "}";
}

} // namespace

bool Cheevos::start(JNIEnv* jniEnv, jobject javaBridge, const std::string& host, bool hardcore) {
    std::lock_guard<std::mutex> guard(lock);
    if (client) return true;
    jniEnv->GetJavaVM(&vm);
    bridge = jniEnv->NewGlobalRef(javaBridge);
    client = rc_client_create(&Cheevos::readMemory, &Cheevos::serverCall);
    if (!client) return false;
    rc_client_enable_logging(client, RC_CLIENT_LOG_LEVEL_INFO, &Cheevos::log);
    rc_client_set_event_handler(client, &Cheevos::onEvent);
    rc_client_set_hardcore_enabled(client, hardcore ? 1 : 0);
    if (!host.empty()) rc_client_set_host(client, host.c_str());
    // CHD discs read through libchdr; every other image by rcheevos' own readers.
    rc_hash_callbacks_t hashing;
    std::memset(&hashing, 0, sizeof(hashing));
    chdCdReader(&hashing.cdreader);
    rc_client_set_hash_callbacks(client, &hashing);
    return true;
}

void Cheevos::loginWithToken(const std::string& user, const std::string& token) {
    std::lock_guard<std::mutex> guard(lock);
    if (client) rc_client_begin_login_with_token(client, user.c_str(), token.c_str(), &Cheevos::onLogin, nullptr);
}

void Cheevos::loadGame(const std::string& path, uint32_t consoleId) {
    std::lock_guard<std::mutex> guard(lock);
    if (!client) return;
    // The core's memory as its map gives it (or its own memory calls when it has no map).
    std::vector<struct retro_memory_descriptor> descriptors = GenkanTap::getInstance().memoryDescriptors();
    struct retro_memory_map map { descriptors.empty() ? nullptr : descriptors.data(), static_cast<unsigned>(descriptors.size()) };
    if (regionsReady) rc_libretro_memory_destroy(&regions);
    regionsReady = rc_libretro_memory_init(&regions, descriptors.empty() ? nullptr : &map, &Cheevos::coreMemoryInfo, consoleId) != 0;
    LOGI("RetroAchievements: %u memory regions, %zu bytes", regions.count, regions.total_size);
    rc_client_begin_identify_and_load_game(client, consoleId, path.c_str(), nullptr, 0, &Cheevos::onLoad, nullptr);
}

void Cheevos::loadGameByHash(const std::string& hash) {
    std::lock_guard<std::mutex> guard(lock);
    if (client) rc_client_begin_load_game(client, hash.c_str(), &Cheevos::onLoad, nullptr);
}

void Cheevos::serverResponse(int64_t handle, const std::string& body, int status) {
    rc_client_server_callback_t callback;
    void* data;
    {
        std::lock_guard<std::mutex> guard(pendingLock);
        auto it = pending.find(handle);
        if (it == pending.end()) return;
        callback = it->second.first;
        data = it->second.second;
        pending.erase(it);
    }
    rc_api_server_response_t response { body.c_str(), body.size(), status };
    callback(&response, data);
}

std::string Cheevos::achievementsJson() {
    std::lock_guard<std::mutex> guard(lock);
    if (!client || !gameLoaded) return "[]";
    rc_client_achievement_list_t* list = rc_client_create_achievement_list(
        client, RC_CLIENT_ACHIEVEMENT_CATEGORY_CORE, RC_CLIENT_ACHIEVEMENT_LIST_GROUPING_PROGRESS);
    std::string out = "[";
    bool first = true;
    for (uint32_t b = 0; list && b < list->num_buckets; b++) {
        for (uint32_t i = 0; i < list->buckets[b].num_achievements; i++) {
            if (!first) out += ",";
            first = false;
            out += achievementJson(list->buckets[b].achievements[i]);
        }
    }
    if (list) rc_client_destroy_achievement_list(list);
    return out + "]";
}

void Cheevos::stop(JNIEnv* jniEnv) {
    std::lock_guard<std::mutex> guard(lock);
    gameLoaded = false;
    if (client) {
        rc_client_destroy(client);
        client = nullptr;
    }
    if (regionsReady) {
        rc_libretro_memory_destroy(&regions);
        regionsReady = false;
    }
    {
        std::lock_guard<std::mutex> pendingGuard(pendingLock);
        pending.clear();
    }
    if (bridge) {
        jniEnv->DeleteGlobalRef(bridge);
        bridge = nullptr;
    }
}

void Cheevos::setHardcore(bool on) {
    std::lock_guard<std::mutex> guard(lock);
    if (client) rc_client_set_hardcore_enabled(client, on ? 1 : 0);
}

void Cheevos::reset() {
    std::lock_guard<std::mutex> guard(lock);
    if (client) rc_client_reset(client);
}

void Cheevos::doFrame() {
    if (gameLoaded) rc_client_do_frame(client);
}

void Cheevos::idle() {
    if (client) rc_client_idle(client);
}

uint32_t Cheevos::readMemory(uint32_t address, uint8_t* buffer, uint32_t numBytes, rc_client_t*) {
    Cheevos& self = getInstance();
    if (!self.regionsReady) return 0;
    return rc_libretro_memory_read(&self.regions, address, buffer, numBytes);
}

void Cheevos::coreMemoryInfo(uint32_t id, rc_libretro_core_memory_info_t* info) {
    size_t size = 0;
    info->data = static_cast<uint8_t*>(GenkanTap::getInstance().coreMemory(id, &size));
    info->size = info->data ? size : 0;
}

void Cheevos::serverCall(const rc_api_request_t* request, rc_client_server_callback_t callback, void* callbackData, rc_client_t*) {
    Cheevos& self = getInstance();
    int64_t handle;
    {
        std::lock_guard<std::mutex> guard(self.pendingLock);
        handle = self.nextHandle++;
        self.pending[handle] = { callback, callbackData };
    }
    JNIEnv* jni = self.env();
    if (!jni || !self.bridge) {
        rc_api_server_response_t failed { "no bridge", 9, RC_API_SERVER_RESPONSE_CLIENT_ERROR };
        callback(&failed, callbackData);
        return;
    }
    jstring url = jni->NewStringUTF(request->url);
    jstring post = request->post_data ? jni->NewStringUTF(request->post_data) : nullptr;
    jstring type = request->content_type ? jni->NewStringUTF(request->content_type) : nullptr;
    jclass cls = jni->GetObjectClass(self.bridge);
    jmethodID method = jni->GetMethodID(cls, "serverCall", "(JLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V");
    jni->CallVoidMethod(self.bridge, method, static_cast<jlong>(handle), url, post, type);
    jni->DeleteLocalRef(cls);
    jni->DeleteLocalRef(url);
    if (post) jni->DeleteLocalRef(post);
    if (type) jni->DeleteLocalRef(type);
}

void Cheevos::onEvent(const rc_client_event_t* event, rc_client_t*) {
    Cheevos& self = getInstance();
    std::string json = event->achievement ? achievementJson(event->achievement) : "null";
    JNIEnv* jni = self.env();
    if (!jni || !self.bridge) return;
    jstring text = jni->NewStringUTF(json.c_str());
    jclass cls = jni->GetObjectClass(self.bridge);
    jmethodID method = jni->GetMethodID(cls, "event", "(ILjava/lang/String;)V");
    jni->CallVoidMethod(self.bridge, method, static_cast<jint>(event->type), text);
    jni->DeleteLocalRef(cls);
    jni->DeleteLocalRef(text);
}

void Cheevos::onLogin(int result, const char* error, rc_client_t*, void*) {
    Cheevos& self = getInstance();
    JNIEnv* jni = self.env();
    if (!jni || !self.bridge) return;
    jstring message = jni->NewStringUTF(error ? error : "");
    jclass cls = jni->GetObjectClass(self.bridge);
    jmethodID method = jni->GetMethodID(cls, "loggedIn", "(ILjava/lang/String;)V");
    jni->CallVoidMethod(self.bridge, method, static_cast<jint>(result), message);
    jni->DeleteLocalRef(cls);
    jni->DeleteLocalRef(message);
}

void Cheevos::onLoad(int result, const char* error, rc_client_t* client, void*) {
    Cheevos& self = getInstance();
    const rc_client_game_t* game = result == RC_OK ? rc_client_get_game_info(client) : nullptr;
    // A game RetroAchievements doesn't know comes as RC_NO_GAME_LOADED: nothing to run.
    self.gameLoaded = game != nullptr && game->id != 0;
    rc_client_user_game_summary_t summary {};
    if (self.gameLoaded) rc_client_get_user_game_summary(client, &summary);
    JNIEnv* jni = self.env();
    if (!jni || !self.bridge) return;
    jstring message = jni->NewStringUTF(error ? error : "");
    jstring title = jni->NewStringUTF(game && game->title ? game->title : "");
    jclass cls = jni->GetObjectClass(self.bridge);
    jmethodID method = jni->GetMethodID(cls, "gameLoaded", "(ILjava/lang/String;Ljava/lang/String;III)V");
    jni->CallVoidMethod(self.bridge, method, static_cast<jint>(result), message, title,
                        static_cast<jint>(game ? game->id : 0),
                        static_cast<jint>(summary.num_core_achievements),
                        static_cast<jint>(summary.num_unlocked_achievements));
    jni->DeleteLocalRef(cls);
    jni->DeleteLocalRef(message);
    jni->DeleteLocalRef(title);
}

void Cheevos::log(const char* message, const rc_client_t*) {
    LOGI("RetroAchievements: %s", message);
}

JNIEnv* Cheevos::env() {
    if (!vm) return nullptr;
    JNIEnv* jni = nullptr;
    if (vm->GetEnv(reinterpret_cast<void**>(&jni), JNI_VERSION_1_6) == JNI_EDETACHED) {
        // A thread of rc_client's or the core's: attached for good, as libretrodroid's others are.
        if (vm->AttachCurrentThread(&jni, nullptr) != JNI_OK) return nullptr;
    }
    return jni;
}

} // namespace libretrodroid
