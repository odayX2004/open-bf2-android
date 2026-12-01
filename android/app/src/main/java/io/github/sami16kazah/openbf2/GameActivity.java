package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.view.ViewGroup;

import org.libsdl.app.SDLActivity;

import java.io.File;

/**
 * Runs OpenBF2 (libbf2_client.so, its entry point is plain main) through SDL3. In the menus touch acts as
 * the mouse (SDL turns taps into clicks); while playing, {@link FpsPad} lays shooter controls over the
 * picture. The engine reads its data relative to the working directory (the imported game folder) and
 * keeps profiles and the shader cache under the app's private files.
 */
public class GameActivity extends SDLActivity {
    /** Working directory = the game folder; the engine's output goes to the log file (crash backtraces too). */
    private static native boolean nativeSetGameDir(String dir, String log);
    /** 1 while the game holds the mouse (playing), 0 in menus. */
    private static native int nativeInGame();

    private FpsPad pad;
    private WifiManager.MulticastLock lan;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean nativeReady;

    @Override
    protected String[] getLibraries() {
        return new String[] { "SDL3", "dice_py", "bf2_client" };
    }

    @Override
    protected String getMainFunction() {
        return "main";
    }

    /** The render size: the screen's aspect at 720 lines (the back buffer is scaled to the screen). */
    @Override
    protected String[] getArguments() {
        DisplayMetrics m = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(m);
        int w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        int height = Math.min(h, 720);
        int width = Math.round(height * (float) w / h) & ~1;
        java.util.List<String> args = new java.util.ArrayList<>(java.util.Arrays.asList("+modPath", "mods/" + mod(SetupActivity.gameDir(this)),
                "+fullscreen", "1", "+szx", Integer.toString(width), "+szy", Integer.toString(height)));
        // +restart 1: the engine's skipMovies (the EA/DICE logos cannot be skipped with ESC otherwise)
        if (!new File(SetupActivity.gameDir(this), ".play-intros").exists()) { args.add("+restart"); args.add("1"); }
        return args.toArray(new String[0]);
    }

    @Override
    protected void onCreate(Bundle state) {
        File files = getFilesDir();
        try {
            // profiles (XDG_DATA_HOME/OpenBF2/Profiles) and the shader cache stay private to the app
            Os.setenv("HOME", files.getAbsolutePath(), true);
            Os.setenv("XDG_DATA_HOME", new File(files, "state").getAbsolutePath(), true);
            Os.setenv("XDG_CACHE_HOME", new File(files, "cache").getAbsolutePath(), true);
            // SDLHost starts text input for the whole session: the keyboard opens from the pad instead
            Os.setenv("SDL_ENABLE_SCREEN_KEYBOARD", "0", true);
            // a draw the phone's GPU driver refuses (a shader it will not compile) is logged and skipped
            // instead of ending the game; the log names it
            Os.setenv("BF2_METAL_SKIP_REFUSED_DRAWS", "1", true);
            // the launcher's "all weapons unlocked" (the engine's unlock-all mode)
            Os.setenv("BF2_UNLOCK_ALL", Unlocks.enabled(SetupActivity.gameDir(this)) ? "1" : "0", true);
        } catch (Exception ignored) {
        }
        super.onCreate(state);
        if (mBrokenLibraries || mLayout == null) return;
        nativeSetGameDir(SetupActivity.gameDir(this).getAbsolutePath(),
                new File(getExternalFilesDir(null), "openbf2.log").getAbsolutePath());
        try {
            // LAN games are found by broadcast; Wi-Fi drivers drop those without this lock
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            lan = wifi.createMulticastLock("openbf2-lan");
            lan.setReferenceCounted(false);
            lan.acquire();
        } catch (Exception ignored) {
        }
        nativeReady = true;
        pad = new FpsPad(this);
        mLayout.addView(pad, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ui.post(poll);
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            int inGame;
            try {
                inGame = nativeInGame();
            } catch (UnsatisfiedLinkError e) {
                inGame = 0;
            }
            pad.setPlaying(inGame != 0);
            ui.postDelayed(this, 150);
        }
    };

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(poll);
        if (lan != null && lan.isHeld()) lan.release();
        super.onDestroy();
    }

    /** Back: Escape (the game's menu, closing maps and screens). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (nativeReady && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) onNativeKeyDown(KeyEvent.KEYCODE_ESCAPE);
            else if (event.getAction() == KeyEvent.ACTION_UP) onNativeKeyUp(KeyEvent.KEYCODE_ESCAPE);
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    /** The mod the launcher picked (game folder's .mod): "bf2" or "xpack" (Special Forces). */
    static String mod(File game) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(new File(game, ".mod"))) {
            byte[] b = new byte[32];
            int n = in.read(b);
            String m = n > 0 ? new String(b, 0, n, "ISO-8859-1").trim() : "";
            if (m.matches("[A-Za-z0-9_]+") && new File(game, "mods/" + m).isDirectory()) return m;
        } catch (Exception ignored) {
        }
        return "bf2";
    }

    static void setMod(File game, String mod) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(game, ".mod"))) {
            out.write(mod.getBytes("ISO-8859-1"));
        } catch (Exception ignored) {
        }
    }

    static void keyDown(int code) { onNativeKeyDown(code); }
    static void keyUp(int code) { onNativeKeyUp(code); }
    static void mouse(int button, int action, float x, float y, boolean relative) {
        onNativeMouse(button, action, x, y, relative);
    }
    void showKeyboard() {
        showTextInput(0, 0, 0, 1, 1);
    }
}
