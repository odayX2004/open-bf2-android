package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.wifi.WifiManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.system.Os;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import org.libsdl.app.SDLActivity;
import org.libsdl.app.SDLSurface;

import java.io.File;
import java.util.Locale;

/**
 * Runs OpenBF2 (libbf2_client.so, its entry point is plain main) through SDL3. In the menus touch acts as
 * the mouse (SDL turns taps into clicks); while playing, {@link FpsPad} lays shooter controls over the
 * picture. The engine reads its data relative to the working directory (the imported game folder) and
 * keeps profiles and the shader cache under the app's private files.
 */
public class GameActivity extends SDLActivity {
    static final String EXTRA_MAX_FPS = "openbf2.max_fps";
    static final String EXTRA_LOW_POWER_AUDIO = "openbf2.low_power_audio";
    static final String EXTRA_RENDER_HEIGHT = "openbf2.render_height";
    static final String EXTRA_PERFORMANCE_OVERLAY = "openbf2.performance_overlay";
    /** Working directory = the game folder; the engine's output goes to the log file (crash backtraces too). */
    private static native boolean nativeSetGameDir(String dir, String log);
    private static native void nativeSetAppPaused(boolean paused);
    private static native void nativePerfStats(int[] out);
    /** 1 while the game holds the mouse (playing), 0 in menus. */
    private static native int nativeInGame();
    /** The player control map: 0 on foot, 1 land vehicle, 2 jet, 3 helicopter, 4 boat. */
    private static native int nativeControlMap();
    /** The in-game HUD pointer: -1 off, else the HUD mode it is up in (1 spawn screen, 15 commander...). */
    private static native int nativeHudPointer();
    /** Places the HUD pointer at a point of the screen, 0..1 across and down. */
    private static native void nativePlaceHudPointer(float x, float y);
    private static native void nativeHudRightClick();
    /** The local player's situation (engine Menu/BF2HudManagerUpdate.cpp documents the bits): the player,
     *  weapon, seat and context words, in that order. */
    private static native void nativePlayerStates(int[] out);
    /** A line in the game's log. */
    private static native void nativeLog(String line);

    /** A line in the game's log from the touch controls (helicopter tuning). */
    static void log(String line) {
        try {
            nativeLog(line);
        } catch (Throwable ignored) {
        }
    }

    /**
     * Asks Android for the screen mode (this screen's size) whose refresh rate suits the frame rate limit: the
     * slowest rate that shows every frame, a whole multiple of the limit when there is one (60 Hz for 30 and 60,
     * 90 Hz for 45 and 90), and the fastest rate without a limit. A 120 Hz screen left at 120 costs power for
     * frames a 60 fps limit never draws, and some phones hold games at 60 Hz unless asked. Returns the log text.
     */
    private String pickRefreshRate(int cap) {
        try {
            android.view.Display display = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode now = display.getMode();
            android.view.Display.Mode best = null;
            StringBuilder rates = new StringBuilder();
            for (android.view.Display.Mode m : display.getSupportedModes()) {
                if (m.getPhysicalWidth() != now.getPhysicalWidth() || m.getPhysicalHeight() != now.getPhysicalHeight()) continue;
                rates.append(rates.length() > 0 ? "/" : "").append(Math.round(m.getRefreshRate()));
                if (best == null || betterMode(m.getRefreshRate(), best.getRefreshRate(), cap)) best = m;
            }
            String text = "screen " + now.getPhysicalWidth() + "x" + now.getPhysicalHeight() + " at " + Math.round(now.getRefreshRate())
                    + " Hz (modes " + rates + " Hz), frame limit " + (cap > 0 ? cap + " fps" : "off");
            if (best == null) return text;
            android.view.WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            getWindow().setAttributes(lp);
            return text + ", asked for " + Math.round(best.getRefreshRate()) + " Hz";
        } catch (Throwable t) {
            return "screen mode not set (" + t + ")";
        }
    }

    private static boolean betterMode(float hz, float bestHz, int cap) {
        if (cap <= 0) return hz > bestHz;
        boolean fits = hz + 0.5f >= cap, bestFits = bestHz + 0.5f >= cap;
        if (fits != bestFits) return fits;
        if (!fits) return hz > bestHz;                      // none is fast enough: the fastest
        boolean multiple = Math.abs(hz / cap - Math.round(hz / cap)) < 0.03f;
        boolean bestMultiple = Math.abs(bestHz / cap - Math.round(bestHz / cap)) < 0.03f;
        if (multiple != bestMultiple) return multiple;
        return hz < bestHz;
    }

    /** The build, the phone's memory and how the previous run ended: Android ends a game that outgrows
     *  memory without a crash report, the next start can still name it. */
    private void logStart() {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
            android.app.ActivityManager.MemoryInfo mem = new android.app.ActivityManager.MemoryInfo();
            am.getMemoryInfo(mem);
            nativeLog("[android] build " + SetupActivity.buildName(this) + ", Android " + android.os.Build.VERSION.RELEASE
                    + ", " + android.os.Build.MODEL + ", RAM " + (mem.totalMem >> 20) + " MB (" + (mem.availMem >> 20)
                    + " MB free), graphics " + Graphics.NAMES[Graphics.current(SetupActivity.gameDir(this))]);
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                java.util.List<android.app.ApplicationExitInfo> exits = am.getHistoricalProcessExitReasons(null, 0, 1);
                if (!exits.isEmpty()) {
                    android.app.ApplicationExitInfo e = exits.get(0);
                    // for "killed by a signal" the status is the signal: 9 (SIGKILL) is Android ending the
                    // game from outside (usually memory), 11 or 6 a crash
                    nativeLog("[android] previous run ended " + new java.util.Date(e.getTimestamp()) + ": " + exitReason(e.getReason())
                            + (e.getReason() == 2 ? " " + e.getStatus() : "")
                            + (e.getDescription() != null ? " (" + e.getDescription() + ")" : "")
                            + ", memory then " + (e.getPss() >> 10) + " MB PSS / " + (e.getRss() >> 10) + " MB resident");
                    if (e.getReason() != 1 && e.getReason() != 10) keepCrashLog(e.getTimestamp());
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Each start moves the last log to openbf2.prev.log, so a crash's log is gone after two more starts. A run
     * that did not end by quitting or by the user closing it keeps its log as openbf2.crash-&lt;time&gt;.log
     * beside them (the newest three).
     */
    private void keepCrashLog(long when) {
        File dir = getExternalFilesDir(null);
        if (dir == null) return;
        File prev = new File(dir, "openbf2.prev.log");
        if (!prev.isFile()) return;
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new java.util.Date(when));
        File keep = new File(dir, "openbf2.crash-" + stamp + ".log");
        if (keep.exists()) return;
        try (java.io.InputStream in = new java.io.FileInputStream(prev); java.io.OutputStream out = new java.io.FileOutputStream(keep)) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } catch (Exception ignored) {
            keep.delete();
            return;
        }
        nativeLog("[android] that run's log is kept as " + keep.getName());
        File[] crashes = dir.listFiles((d, name) -> name.startsWith("openbf2.crash-") && name.endsWith(".log"));
        if (crashes != null && crashes.length > 3) {
            java.util.Arrays.sort(crashes);
            for (int i = 0; i < crashes.length - 3; i++) crashes[i].delete();
        }
    }

    private static String exitReason(int reason) {
        switch (reason) {
            case 1: return "the game quit";
            case 2: return "killed by a signal";
            case 3: return "LOW MEMORY (Android ended it)";
            case 4: return "Java crash";
            case 5: return "native crash";
            case 6: return "not responding";
            case 9: return "excessive resource use";
            case 10: return "closed by the user";
            default: return "reason " + reason;
        }
    }

    @Override
    public void onTrimMemory(int level) {
        if (nativeReady) nativeLog("[android] memory pressure (onTrimMemory " + level + ")");
        super.onTrimMemory(level);
    }

    private void setAppPaused(boolean paused) {
        activityPaused = paused;
        if (paused) {
            ui.removeCallbacks(perfOverlayPoll);
        } else if (perfOverlay != null) {
            ui.removeCallbacks(perfOverlayPoll);
            ui.post(perfOverlayPoll);
        }
        try {
            nativeSetAppPaused(paused);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(poll);
        setAppPaused(true);
        super.onPause();
    }

    @Override
    protected void onStop() {
        ui.removeCallbacks(poll);
        setAppPaused(true);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        setAppPaused(false);
        if (nativeReady) {
            ui.removeCallbacks(poll);
            ui.post(poll);
        }
    }

    private FpsPad pad;
    private WifiManager.MulticastLock lan;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private boolean nativeReady;
    private boolean activityPaused;
    private TextView perfOverlay;
    private final int[] perfStats = new int[3];

    private int selectedFrameRate() {
        return getIntent().getIntExtra(EXTRA_MAX_FPS, SetupActivity.frameRateLimit(this));
    }

    private boolean lowPowerAudioSelected() {
        return getIntent().getBooleanExtra(EXTRA_LOW_POWER_AUDIO, SetupActivity.lowPowerAudio(this));
    }

    private int selectedRenderHeight() {
        return getIntent().getIntExtra(EXTRA_RENDER_HEIGHT, SetupActivity.renderHeight(this));
    }

    private boolean performanceOverlaySelected() {
        return getIntent().getBooleanExtra(EXTRA_PERFORMANCE_OVERLAY, SetupActivity.performanceOverlay(this));
    }

    /** A restart the engine asked for (its command line), and the mod this run plays: set in onCreate. */
    private java.util.List<String> restart;
    private String played = "bf2";

    private void choosePlayed(File game) {
        restart = takeRestart(this);
        played = mod(game);
        if (restart != null) for (int i = 0; i + 1 < restart.size(); i++)
            if (restart.get(i).equalsIgnoreCase("+modPath")) played = restart.get(i + 1).replaceAll(".*[/\\\\]", "");
    }

    private static boolean isPr(String mod) { return PrImport.MOD_NAME.equalsIgnoreCase(mod); }

    /** Project Reality's scripts need Python 2.7 and its content a few engine changes: it has its own build of the
     *  engine. Both are the same program otherwise, and only one is ever loaded (the game has its own process). */
    @Override
    protected String[] getLibraries() {
        return isPr(played) ? new String[] { "SDL3", "dice_py27", "bf2_client_pr" }
                : new String[] { "SDL3", "dice_py", "bf2_client" };
    }

    @Override
    protected String getMainFunction() {
        return "main";
    }

    /** The render size: the screen's aspect at the selected height (the back buffer is scaled to the screen). */
    @Override
    protected String[] getArguments() {
        DisplayMetrics m = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(m);
        int w = Math.max(m.widthPixels, m.heightPixels), h = Math.min(m.widthPixels, m.heightPixels);
        int presetHeight = Graphics.renderLines(Graphics.current(SetupActivity.gameDir(this)));
        int height = Math.min(h, Math.min(selectedRenderHeight(), presetHeight));
        int width = Math.round(height * (float) w / h) & ~1;
        String[] screen = {"+fullscreen", "1", "+szx", Integer.toString(width), "+szy", Integer.toString(height)};
        if (restart != null) {
            // the engine's own restart (a mod switch, joining a server of another mod): its command line, with
            // this screen's size
            for (int i = 0; i + 1 < restart.size(); )
                if (restart.get(i).equals("+fullscreen") || restart.get(i).equals("+szx") || restart.get(i).equals("+szy")) {
                    restart.remove(i);
                    restart.remove(i);
                } else i++;
            restart.addAll(java.util.Arrays.asList(screen));
            return restart.toArray(new String[0]);
        }
        File game = SetupActivity.gameDir(this);
        java.util.List<String> args = new java.util.ArrayList<>(java.util.Arrays.asList("+modPath", "mods/" + played));
        args.addAll(java.util.Arrays.asList(screen));
        // +restart 1: the engine's skipMovies (the EA/DICE logos cannot be skipped with ESC otherwise)
        if (!new File(game, ".play-intros").exists()) { args.add("+restart"); args.add("1"); }
        if (isPr(played)) args.addAll(PrMatch.load(game).arguments());
        File provider = isPr(played) ? null : Online.providerFile(game, new File(getFilesDir(), "state/OpenBF2"));
        if (provider != null) { args.add("+onlineProviderConfig"); args.add(provider.getAbsolutePath()); }
        return args.toArray(new String[0]);
    }

    /** Where the engine writes the command line of a restart it asks for (BF2_RESTART_FILE). */
    static File restartFile(android.content.Context c) {
        return new File(c.getFilesDir(), "restart.args");
    }

    /** Whether a restart is waiting: written by the game that just quit, within the last two minutes. */
    static boolean restartPending(android.content.Context c) {
        File f = restartFile(c);
        return f.isFile() && Math.abs(System.currentTimeMillis() - f.lastModified()) < 120_000;
    }

    /** The waiting restart's arguments (the engine's quoting: double quotes group), or null; the file goes. */
    private static java.util.List<String> takeRestart(android.content.Context c) {
        File f = restartFile(c);
        if (!restartPending(c)) {
            f.delete();
            return null;
        }
        String line;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[16384];
            int n = in.read(b);
            line = n > 0 ? new String(b, 0, n, java.nio.charset.StandardCharsets.ISO_8859_1) : "";
        } catch (Exception e) {
            return null;
        } finally {
            f.delete();
        }
        java.util.List<String> out = new java.util.ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean quoted = false, any = false;
        for (char ch : line.toCharArray()) {
            if (ch == '"') { quoted = !quoted; any = true; }
            else if ((ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r') && !quoted) {
                if (any) { out.add(cur.toString()); cur.setLength(0); any = false; }
            } else { cur.append(ch); any = true; }
        }
        if (any) out.add(cur.toString());
        return out.isEmpty() ? null : out;
    }

    @Override
    protected void onCreate(Bundle saved) {
        File files = getFilesDir();
        choosePlayed(SetupActivity.gameDir(this));
        try {
            try {
                if (lowPowerAudioSelected()) {
                    File config = new File(files, "alsoft.conf");
                    try (java.io.FileOutputStream out = new java.io.FileOutputStream(config)) {
                        out.write(("[general]\n"
                                + "resampler = linear\n"
                                + "hrtf = false\n"
                                + "period_size = 1024\n"
                                + "periods = 3\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    }
                    Os.setenv("ALSOFT_CONF", config.getAbsolutePath(), true);
                } else {
                    Os.unsetenv("ALSOFT_CONF");
                }
            } catch (Exception ignored) {
            }
            // profiles (XDG_DATA_HOME/OpenBF2/Profiles) and the shader cache stay private to the app
            Os.setenv("HOME", files.getAbsolutePath(), true);
            // Project Reality has its own, as on a PC: its default keys and settings differ
            final File state = new File(files, isPr(played) ? "state-pr" : "state");
            Os.setenv("XDG_DATA_HOME", state.getAbsolutePath(), true);
            Os.setenv("XDG_CACHE_HOME", new File(files, "cache").getAbsolutePath(), true);
            // the engine's restart (BF2Engine::restartBF2) writes its command line here (see restartFile)
            Os.setenv("BF2_RESTART_FILE", restartFile(this).getAbsolutePath(), true);
            Os.setenv("BF2_FPS_CAP", Integer.toString(selectedFrameRate()), true);
            Os.setenv("SDL_ANDROID_LOW_LATENCY_AUDIO", lowPowerAudioSelected() ? "0" : "1", true);
            // the CD keys a server's challenge is answered with (joining a LAN game needs them)
            CdKeys.ensure(isPr(played) ? new File(state, "OpenBF2") : CdKeys.dataDir(files));
            // SDLHost starts text input for the whole session: the keyboard opens from the pad instead
            Os.setenv("SDL_ENABLE_SCREEN_KEYBOARD", "0", true);
            // a draw the phone's GPU driver refuses (a shader it will not compile) is logged and skipped
            // instead of ending the game; the log names it
            Os.setenv("BF2_METAL_SKIP_REFUSED_DRAWS", "1", true);
            // the launcher's "all weapons unlocked" (the engine's unlock-all mode)
            Os.setenv("BF2_UNLOCK_ALL", Unlocks.enabled(SetupActivity.gameDir(this)) ? "1" : "0", true);
            // the launcher's weapon spread for the player (percent of the game's; the engine scales it only in
            // games the phone hosts)
            Os.setenv("BF2_SPREAD", Integer.toString(TouchSettings.load(this).spread), true);
            // the launcher's graphics quality: texture size (memory) and the video preset
            int graphics = Graphics.current(SetupActivity.gameDir(this));
            Os.setenv("BF2_SKIP_MIP_LEVELS", Graphics.skipMipLevels(graphics), true);
            Os.setenv("BF2_VIDEO_SCHEME", Integer.toString(Graphics.scheme(graphics)), true);
            Os.setenv("BF2_VIEW_DISTANCE", Graphics.viewDistance(graphics), true);
            Graphics.applyToProfiles(state, graphics);
            if (isPr(played)) {
                PrMatch.applyShaders(SetupActivity.gameDir(this), graphics == 2);
                // the server the launcher's page describes: its settings and its maps
                final File settings = new File(files, "pr-server.con"), maps = new File(files, "pr-maps.con");
                final PrMatch match = PrMatch.load(SetupActivity.gameDir(this));
                match.writeServer(settings, maps);
                // the mod's scripts would set their own time limit over the server's
                Os.setenv("BF2_PR_TIME_LIMIT", Integer.toString(match.address.isEmpty() ? Math.max(0, match.minutes) * 60 : 0), true);
                Os.setenv("BF2_PR_TRACE", "1", true);              // the scripts' messages in the log
                Os.setenv("BF2_PR_SERVER", settings.getAbsolutePath(), true);
                Os.setenv("BF2_PR_MAPS", maps.getAbsolutePath(), true);
            } else Online.applyHosting(SetupActivity.gameDir(this), state);
        } catch (Exception ignored) {
        }
        super.onCreate(saved);
        if (mBrokenLibraries || mLayout == null) return;
        nativeSetGameDir(SetupActivity.gameDir(this).getAbsolutePath(),
                new File(getExternalFilesDir(null), "openbf2.log").getAbsolutePath());
        String screen = pickRefreshRate(Graphics.fpsCap(SetupActivity.gameDir(this)));
        logStart();
        log("[android] device: " + SetupActivity.deviceSummary() + ", " + screen);
        try {
            // LAN games are found by broadcast; Wi-Fi drivers drop those without this lock
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            lan = wifi.createMulticastLock("openbf2-lan");
            lan.setReferenceCounted(false);
            lan.acquire();
        } catch (Exception ignored) {
        }
        nativeReady = true;
        FpsPad.projectReality = isPr(played);
        setAppPaused(activityPaused);
        pad = new FpsPad(this, selectedFrameRate());
        mLayout.addView(pad, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        if (performanceOverlaySelected()) {
            perfOverlay = new TextView(this);
            perfOverlay.setTextColor(Color.WHITE);
            perfOverlay.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            perfOverlay.setTypeface(Typeface.MONOSPACE);
            perfOverlay.setBackgroundColor(Color.argb(136, 0, 0, 0));
            perfOverlay.setPadding(dp(8), dp(4), dp(8), dp(4));
            perfOverlay.setClickable(false);
            perfOverlay.setFocusable(false);
            FrameLayout.LayoutParams overlayParams = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP | Gravity.CENTER_HORIZONTAL);
            overlayParams.topMargin = dp(40);
            overlayParams.leftMargin = dp(32);
            overlayParams.rightMargin = dp(32);
            mLayout.addView(perfOverlay, overlayParams);
            if (!activityPaused) ui.post(perfOverlayPoll);
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private final Runnable perfOverlayPoll = new Runnable() {
        @Override public void run() {
            if (activityPaused || perfOverlay == null) return;
            String temperature = "--";
            try {
                Intent battery = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (battery != null && battery.hasExtra(android.os.BatteryManager.EXTRA_TEMPERATURE)) {
                    temperature = String.format(Locale.ROOT, "%.1f",
                            battery.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0f);
                }
            } catch (Exception ignored) {
            }
            try {
                nativePerfStats(perfStats);
            } catch (UnsatisfiedLinkError ignored) {
                java.util.Arrays.fill(perfStats, 0);
            }
            perfOverlay.setText(String.format(Locale.ROOT, "%.1f FPS | %.1f ms | %s°C | %d MB",
                    perfStats[0] / 10.0f, perfStats[1] / 10.0f, temperature, perfStats[2]));
            ui.postDelayed(this, 1000);
        }
    };

    private final int[] states = new int[6];
    /** 20 times a second: the touch controls follow what the player is doing (the engine updates it every
     *  frame; AIM and RELOAD check the weapon's answer to their press). */
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            int inGame, map, hud;
            try {
                inGame = nativeInGame();
                map = nativeControlMap();
                hud = nativeHudPointer();
                nativePlayerStates(states);
            } catch (UnsatisfiedLinkError e) {
                inGame = 0;
                map = 0;
                hud = -1;
                java.util.Arrays.fill(states, 0);
                states[4] = 0x80008000;
                states[5] = Integer.MIN_VALUE;
            }
            pad.setControlMap(map);
            pad.setHud(hud);
            pad.setAttitude(states[4]);
            pad.setHeight(states[5]);
            pad.setState(states[0], states[1], states[2], states[3]);
            pad.setPlaying(inGame != 0);
            ui.postDelayed(this, 50);
        }
    };

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(poll);
        ui.removeCallbacks(perfOverlayPoll);
        if (lan != null && lan.isHeld()) lan.release();
        super.onDestroy();
    }

    /** Back: Escape (the game's menu, closing maps and screens). A gamepad's buttons go to the touch
     *  controls, which turn them into the keys BF2 binds; a keyboard goes to the game as it is (and hides the
     *  touch controls in the automatic setting). */
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        // EDIT HUD takes the Back presses that start while it is open (sheets, then it asks before discarding); a
        // Back that went down before it opened still sends its ESC up below
        if (nativeReady && pad != null && event.getKeyCode() == KeyEvent.KEYCODE_BACK
                && pad.editorBackKey(event.getAction())) return true;
        if (nativeReady && pad != null && isGamepad(event.getDevice(), event.getSource())
                && event.getKeyCode() != KeyEvent.KEYCODE_BACK) {
            return pad.gamepadKey(event);
        }
        if (nativeReady && event.getKeyCode() == KeyEvent.KEYCODE_BACK) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) onNativeKeyDown(KeyEvent.KEYCODE_ESCAPE);
            else if (event.getAction() == KeyEvent.ACTION_UP) onNativeKeyUp(KeyEvent.KEYCODE_ESCAPE);
            return true;
        }
        if (pad != null && event.getDevice() != null && !event.getDevice().isVirtual()) pad.peripheralUsed();
        return super.dispatchKeyEvent(event);
    }

    /** SDL's surface, with the mouse buttons fixed for the game: while SDL holds the mouse (pointer capture, in
     *  game) Android reports a click only as ACTION_BUTTON_PRESS / ACTION_BUTTON_RELEASE, which SDL 3.4.20 hands
     *  to its native side, and that side knows only ACTION_DOWN / ACTION_UP: clicks were lost (no firing). They
     *  are passed on as down and up here, with the button state, and no movement. */
    @Override
    protected SDLSurface createSDLSurface(Context context) {
        return new SDLSurface(context) {
            @Override
            public boolean onCapturedPointerEvent(android.view.MotionEvent event) {
                int action = event.getActionMasked();
                if (action == android.view.MotionEvent.ACTION_BUTTON_PRESS
                        || action == android.view.MotionEvent.ACTION_BUTTON_RELEASE) {
                    onNativeMouse(event.getButtonState(), action == android.view.MotionEvent.ACTION_BUTTON_PRESS
                            ? android.view.MotionEvent.ACTION_DOWN : android.view.MotionEvent.ACTION_UP, 0, 0, true);
                    if (pad != null) pad.peripheralUsed();
                    return true;
                }
                return super.onCapturedPointerEvent(event);
            }
        };
    }

    /** A gamepad's sticks and triggers go to the touch controls (the engine does not read them); a mouse's
     *  moves go to the game. */
    @Override
    public boolean dispatchGenericMotionEvent(android.view.MotionEvent event) {
        if (nativeReady && pad != null && event.isFromSource(android.view.InputDevice.SOURCE_JOYSTICK)
                && event.getActionMasked() == android.view.MotionEvent.ACTION_MOVE) {
            return pad.gamepadMotion(event);
        }
        if (pad != null && event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) pad.peripheralUsed();
        return super.dispatchGenericMotionEvent(event);
    }

    private static boolean isGamepad(android.view.InputDevice device, int source) {
        int sources = device != null ? device.getSources() : source;
        return (sources & android.view.InputDevice.SOURCE_GAMEPAD) == android.view.InputDevice.SOURCE_GAMEPAD
                || (sources & android.view.InputDevice.SOURCE_JOYSTICK) == android.view.InputDevice.SOURCE_JOYSTICK;
    }

    /** The mod the launcher picked (game folder's .mod): "bf2", "xpack" (Special Forces) or any other mod folder. */
    static String mod(File game) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(new File(game, ".mod"))) {
            byte[] b = new byte[128];
            int n = in.read(b);
            String m = n > 0 ? new String(b, 0, n, "ISO-8859-1").trim() : "";
            if (m.matches("[A-Za-z0-9_.-]+") && new File(game, "mods/" + m).isDirectory()) return m;
        } catch (Exception ignored) {
        }
        return !new File(game, "mods/bf2/mod.desc").isFile() && !new File(game, "mods/bf2/Mod.desc").isFile()
                && PrImport.installed(game) ? PrImport.MOD_NAME : "bf2";
    }

    /** Every mod of the game folder (mods/<folder> with a Mod.desc), Battlefield 2 and Special Forces first, then
     *  the others by name: {folder, name shown}. A mod's own title is shown when its Mod.desc has a readable
     *  one (DICE's are localisation keys), otherwise the folder name. */
    static String[][] mods(File game) {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        File[] dirs = new File(game, "mods").listFiles();
        if (dirs == null) dirs = new File[0];
        java.util.Arrays.sort(dirs, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File d : dirs) {
            String folder = d.getName();
            if (!d.isDirectory() || !folder.matches("[A-Za-z0-9_.-]+")) continue;
            File desc = null;
            File[] files = d.listFiles();
            if (files != null) for (File f : files) if (f.getName().equalsIgnoreCase("mod.desc")) desc = f;
            if (desc == null) continue;
            String name;
            if (folder.equalsIgnoreCase("bf2")) name = "Battlefield 2";
            else if (folder.equalsIgnoreCase("xpack")) name = "Special Forces";
            else if (folder.equalsIgnoreCase(PrImport.MOD_NAME)) name = "Project Reality: BF2";
            else name = modTitle(desc, folder);
            String[] entry = {folder, name};
            if (folder.equalsIgnoreCase("bf2")) out.add(0, entry);
            else if (folder.equalsIgnoreCase("xpack")) out.add(out.isEmpty() || !out.get(0)[0].equalsIgnoreCase("bf2") ? 0 : 1, entry);
            else out.add(entry);
        }
        return out.toArray(new String[0][]);
    }

    private static String modTitle(File desc, String folder) {
        String fallback = folder.replace('_', ' ');
        try {
            String text = new String(java.nio.file.Files.readAllBytes(desc.toPath()), "ISO-8859-1");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<title[^>]*>([^<]*)</title>", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(text);
            if (m.find()) {
                String t = m.group(1).trim();
                if (!t.isEmpty() && !t.matches("[A-Z0-9_]+") && t.length() <= 40) return t;
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    static void setMod(File game, String mod) {
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(new File(game, ".mod"))) {
            out.write(mod.getBytes("ISO-8859-1"));
        } catch (Exception ignored) {
        }
    }

    static void placeHudPointer(float x, float y) {
        try {
            nativePlaceHudPointer(x, y);
        } catch (UnsatisfiedLinkError ignored) {
        }
    }
    /** A right click where the HUD pointer is, straight to the HUD screen; false when the engine has no such
     *  call (then the caller presses the right mouse button). */
    static boolean hudRightClick() {
        try {
            nativeHudRightClick();
            return true;
        } catch (UnsatisfiedLinkError e) {
            return false;
        }
    }
    static void keyDown(int code) { onNativeKeyDown(code); }
    static void keyUp(int code) { onNativeKeyUp(code); }
    static void mouse(int button, int action, float x, float y, boolean relative) {
        onNativeMouse(button, action, x, y, relative);
    }
    /** The Android keyboard for the game's text fields (chat, Connect to IP, names). A plain text field with
     *  no suggestions, so every key is committed at once and reaches the game as SDL text input; with input
     *  type 0 (none) many keyboards, Samsung's among them, sent nothing for digits and the dot. */
    void showKeyboard() {
        showTextInput(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, 0, 0, 1, 1);
    }
}
