// [CHOSEN, not recovered] Android port: the JNI entry points the Java shell (android/app) calls.
// Linked into libbf2_client.so (BF2_ANDROID_SOURCES).
#include <jni.h>
#include <SDL3/SDL.h>
#include <dlfcn.h>
#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <unwind.h>
#include <string>

namespace {

// The engine's stdout/stderr (its whole diagnostic log) go to a file the player can send: on Android
// they would otherwise be discarded. The previous run's log is kept beside it.
void openLog(const std::string& path)
{
    rename(path.c_str(), (path.substr(0, path.size() - 4) + ".prev.log").c_str());
    const int fd = open(path.c_str(), O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) return;
    dup2(fd, 1);
    dup2(fd, 2);
    close(fd);
    setvbuf(stdout, nullptr, _IOLBF, 4096);
    setvbuf(stderr, nullptr, _IOLBF, 4096);
}

struct Frames { int depth; };
_Unwind_Reason_Code frame(struct _Unwind_Context* context, void* arg)
{
    Frames* f = static_cast<Frames*>(arg);
    const uintptr_t pc = _Unwind_GetIP(context);
    if (!pc) return _URC_END_OF_STACK;
    Dl_info info{};
    if (dladdr(reinterpret_cast<void*>(pc), &info) && info.dli_fname) {
        const char* lib = strrchr(info.dli_fname, '/');
        dprintf(2, "  #%02d pc %p %s+0x%lx %s\n", f->depth, reinterpret_cast<void*>(pc), lib ? lib + 1 : info.dli_fname,
                static_cast<unsigned long>(pc - reinterpret_cast<uintptr_t>(info.dli_fbase)), info.dli_sname ? info.dli_sname : "");
    } else {
        dprintf(2, "  #%02d pc %p\n", f->depth, reinterpret_cast<void*>(pc));
    }
    return ++f->depth < 48 ? _URC_NO_REASON : _URC_END_OF_STACK;
}

// A crash prints its stack to the log (library + offset: symbolised against out/android/symbols).
void crashed(int sig, siginfo_t* info, void*)
{
    dprintf(2, "\n[crash] signal %d (%s), fault address %p\n", sig, strsignal(sig), info ? info->si_addr : nullptr);
    Frames f{0};
    _Unwind_Backtrace(frame, &f);
    signal(sig, SIG_DFL);
    raise(sig);
}

void crashReports()
{
    struct sigaction action {};
    action.sa_sigaction = crashed;
    action.sa_flags = SA_SIGINFO;
    for (int sig : {SIGSEGV, SIGBUS, SIGILL, SIGFPE, SIGABRT}) sigaction(sig, &action, nullptr);
}

int residentMemoryMb()
{
    const int fd = open("/proc/self/statm", O_RDONLY | O_CLOEXEC);
    if (fd < 0) return 0;
    char contents[64];
    const ssize_t count = read(fd, contents, sizeof(contents) - 1);
    close(fd);
    if (count <= 0) return 0;
    contents[count] = '\0';
    char* end = nullptr;
    strtoull(contents, &end, 10);
    if (end == contents || *end != ' ') return 0;
    while (*end == ' ') ++end;
    const unsigned long long residentPages = strtoull(end, &end, 10);
    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0 || residentPages == 0) return 0;
    const unsigned long long bytes = residentPages * static_cast<unsigned long long>(pageSize);
    return bytes > 20 ? static_cast<int>(bytes >> 20) : 0;
}

} // namespace

extern "C" void bf2GlesSetAppPaused(bool paused);
extern "C" void bf2GlesGetPerfStats(int* fpsX10, int* frameMsX10);

extern "C" {

// The working directory becomes the game folder (the engine reads mods/, python/, Settings/ relative to
// it) and the log file opens.
JNIEXPORT jboolean JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeSetGameDir(JNIEnv* env, jclass, jstring dir, jstring log)
{
    if (const char* logPath = env->GetStringUTFChars(log, nullptr)) {
        openLog(logPath);
        env->ReleaseStringUTFChars(log, logPath);
    }
    crashReports();
    const char* path = env->GetStringUTFChars(dir, nullptr);
    const bool ok = path && chdir(path) == 0;
    if (path) {
        fprintf(stderr, "[android] game folder %s: %s\n", path, ok ? "ok" : strerror(errno));
        env->ReleaseStringUTFChars(dir, path);
    }
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeSetAppPaused(JNIEnv*, jclass, jboolean paused)
{
    bf2GlesSetAppPaused(paused == JNI_TRUE);
}

JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativePerfStats(JNIEnv* env, jclass, jintArray out)
{
    if (!out || env->GetArrayLength(out) < 3) return;
    int fpsX10 = 0, frameMsX10 = 0;
    bf2GlesGetPerfStats(&fpsX10, &frameMsX10);
    const jint values[3] = {fpsX10, frameMsX10, residentMemoryMb()};
    env->SetIntArrayRegion(out, 0, 3, values);
}

// 1 while the game holds the mouse (relative mode: on foot or in a vehicle), 0 in menus and maps.
JNIEXPORT jint JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeInGame(JNIEnv*, jclass)
{
    SDL_Window* window = SDL_GetKeyboardFocus();
    if (!window) window = SDL_GetMouseFocus();
    return window && SDL_GetWindowRelativeMouseMode(window) ? 1 : 0;
}

// The player control map the engine selected last (IO/Input/InputManager.cpp, Android port): 0 on foot,
// 1 land vehicle, 2 jet, 3 helicopter, 4 boat. The touch controls lay their buttons out for it.
int bf2AndroidPlayerControlMap();
JNIEXPORT jint JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeControlMap(JNIEnv*, jclass)
{
    return bf2AndroidPlayerControlMap();
}

// The in-game HUD pointer (Menu/BF2HudManagerInput.cpp, Android port): -1 when it is off, else the HUD
// mode it is up in (1 spawn screen, 15 commander screen, 3-8/30/31 the commo roses, ...).
int bf2AndroidHudPointer();
void bf2AndroidPlaceHudPointer(float x, float y);
JNIEXPORT jint JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeHudPointer(JNIEnv*, jclass)
{
    return bf2AndroidHudPointer();
}

// Places the HUD pointer at a point of the screen (0..1 across and down) on the next game frame.
JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativePlaceHudPointer(JNIEnv*, jclass, jfloat x, jfloat y)
{
    bf2AndroidPlaceHudPointer(x, y);
}

// A right click where the HUD pointer is, given straight to the HUD screen (the order menus).
void bf2AndroidHudRightClick();
JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeHudRightClick(JNIEnv*, jclass)
{
    bf2AndroidHudRightClick();
}

// The local player's situation, published each HUD update (Menu/BF2HudManagerUpdate.cpp, Android port,
// where the bit layouts are documented): what the player is in or on, the weapon in hand, the vehicle's
// seats, and the context (items carried, a yes/no question, commander / squad leader, the vehicle type).
int bf2AndroidPlayerState();
int bf2AndroidWeaponState();
int bf2AndroidSeatState();
int bf2AndroidContextState();
int bf2AndroidAttitudeState();   // the vehicle's pitch and roll (helicopter tilt mode)
int bf2AndroidHeightState();     // the vehicle's height (helicopter altitude hold)
JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativePlayerStates(JNIEnv* env, jclass, jintArray out)
{
    if (!out || env->GetArrayLength(out) < 6) return;
    const jint values[6] = {bf2AndroidPlayerState(), bf2AndroidWeaponState(), bf2AndroidSeatState(), bf2AndroidContextState(),
                            bf2AndroidAttitudeState(), bf2AndroidHeightState()};
    env->SetIntArrayRegion(out, 0, 6, values);
}

// A line from the Java shell in the log (the build, the phone's memory, how the previous run ended).
JNIEXPORT void JNICALL Java_io_github_sami16kazah_openbf2_GameActivity_nativeLog(JNIEnv* env, jclass, jstring line)
{
    if (const char* text = env->GetStringUTFChars(line, nullptr)) {
        fprintf(stderr, "%s\n", text);
        env->ReleaseStringUTFChars(line, text);
    }
}

} // extern "C"
