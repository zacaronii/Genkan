#include <jni.h>
#include <string>

#include "cheevos.h"
#include "chdhash.h"
#include "rc_hash.h"
#include <cstring>

// Genkan: com.swordfish.libretrodroid.Cheevos, RetroAchievements through rcheevos (cheevos.cpp).

namespace {
std::string text(JNIEnv* env, jstring value) {
    if (!value) return "";
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string out(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return out;
}
}

extern "C" {

JNIEXPORT jboolean JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeStart(JNIEnv* env, jclass, jobject bridge, jstring host, jboolean hardcore) {
    return libretrodroid::Cheevos::getInstance().start(env, bridge, text(env, host), hardcore == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeSetHardcore(JNIEnv*, jclass, jboolean on) {
    libretrodroid::Cheevos::getInstance().setHardcore(on == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeReset(JNIEnv*, jclass) {
    libretrodroid::Cheevos::getInstance().reset();
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeLogin(JNIEnv* env, jclass, jstring user, jstring token) {
    libretrodroid::Cheevos::getInstance().loginWithToken(text(env, user), text(env, token));
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeLoadGame(JNIEnv* env, jclass, jstring path, jint consoleId) {
    libretrodroid::Cheevos::getInstance().loadGame(text(env, path), static_cast<uint32_t>(consoleId));
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeLoadGameByHash(JNIEnv* env, jclass, jstring hash) {
    libretrodroid::Cheevos::getInstance().loadGameByHash(text(env, hash));
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeServerResponse(JNIEnv* env, jclass, jlong handle, jstring body, jint status) {
    libretrodroid::Cheevos::getInstance().serverResponse(handle, text(env, body), status);
}

JNIEXPORT jstring JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeAchievements(JNIEnv* env, jclass) {
    return env->NewStringUTF(libretrodroid::Cheevos::getInstance().achievementsJson().c_str());
}

JNIEXPORT jstring JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeHash(JNIEnv* env, jclass, jstring path, jint consoleId) {
    // The hash RetroAchievements knows the game by, read as the client reads it (CHD through libchdr).
    std::string file = text(env, path);
    rc_hash_iterator_t iterator;
    rc_hash_initialize_iterator(&iterator, file.c_str(), nullptr, 0);
    // The iterator keeps the path only so far: its CD reader is ours from here.
    libretrodroid::chdCdReader(&iterator.callbacks.cdreader);
    char hash[33] = {};
    int ok = rc_hash_generate(hash, static_cast<uint32_t>(consoleId), &iterator);
    rc_hash_destroy_iterator(&iterator);
    return env->NewStringUTF(ok ? hash : "");
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeStop(JNIEnv* env, jclass) {
    libretrodroid::Cheevos::getInstance().stop(env);
}

}
