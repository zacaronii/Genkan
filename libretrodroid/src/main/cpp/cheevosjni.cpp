#include <jni.h>
#include <string>

#include "cheevos.h"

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

JNIEXPORT jboolean JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeStart(JNIEnv* env, jclass, jobject bridge, jstring host) {
    return libretrodroid::Cheevos::getInstance().start(env, bridge, text(env, host)) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeLogin(JNIEnv* env, jclass, jstring user, jstring token) {
    libretrodroid::Cheevos::getInstance().loginWithToken(text(env, user), text(env, token));
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeLoadGame(JNIEnv* env, jclass, jstring path, jint consoleId) {
    libretrodroid::Cheevos::getInstance().loadGame(text(env, path), static_cast<uint32_t>(consoleId));
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeServerResponse(JNIEnv* env, jclass, jlong handle, jstring body, jint status) {
    libretrodroid::Cheevos::getInstance().serverResponse(handle, text(env, body), status);
}

JNIEXPORT jstring JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeAchievements(JNIEnv* env, jclass) {
    return env->NewStringUTF(libretrodroid::Cheevos::getInstance().achievementsJson().c_str());
}

JNIEXPORT void JNICALL Java_com_swordfish_libretrodroid_Cheevos_nativeStop(JNIEnv* env, jclass) {
    libretrodroid::Cheevos::getInstance().stop(env);
}

}
