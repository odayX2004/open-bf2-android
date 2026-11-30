// [CHOSEN, not recovered] Android port: the JNI entry points the Java shell (android/app) calls.
// Linked into libbf2_client.so (BF2_ANDROID_SOURCES).
#include <jni.h>
#include <SDL3/SDL.h>
#include <unistd.h>

extern "C" {

// The engine reads its data relative to the working directory (mods/, python/, Settings/).
JNIEXPORT jboolean JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeSetGameDir(JNIEnv* env, jclass, jstring dir)
{
    const char* path = env->GetStringUTFChars(dir, nullptr);
    const bool ok = path && chdir(path) == 0;
    if (path) env->ReleaseStringUTFChars(dir, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// 1 while the game holds the mouse (relative mode: on foot or in a vehicle), 0 in menus and maps.
JNIEXPORT jint JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeInGame(JNIEnv*, jclass)
{
    SDL_Window* window = SDL_GetKeyboardFocus();
    if (!window) window = SDL_GetMouseFocus();
    return window && SDL_GetWindowRelativeMouseMode(window) ? 1 : 0;
}

} // extern "C"
