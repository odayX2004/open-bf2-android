package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The launcher's touch-control options, read by {@link FpsPad} when the game starts. Percentages and
 * milliseconds are stored so the sliders map one to one; every value is clamped to its range on load.
 */
final class TouchSettings {
    private static final String PREFS = "touch";
    /** AIM button modes: each tap toggles the zoom; zoomed while touched; a toggle, but a touch of 400 ms
     *  or more that starts unzoomed zooms only until the lift. */
    static final int AIM_TOGGLE = 0, AIM_HOLD = 1, AIM_PEEK = 2;

    /** Look (drag on the right, infantry) speed, percent of the default. */
    int look = 100;
    /** Look speed while the weapon is zoomed, percent of the look speed. */
    int zoomLook = 60;
    /** Flight stick speed (jets and helicopters), percent of BF2 input 1.0 per tick at full deflection. */
    int flight = 100;
    /** Turret stick speed (land and sea seats), percent of BF2 input 1.0 per tick at full deflection. */
    int turret = 100;
    /** The turret stick's vertical speed, percent of its horizontal speed. */
    int turretVertical = 70;
    /** Land and sea seats aim with a look drag instead of the turret stick. */
    boolean vehicleDrag;
    /** Button size, percent (80-120: larger buttons would close the gaps between them). */
    int size = 100;
    /** Button visibility, percent. */
    int opacity = 100;
    /** Flight stick pushed up = nose up (off: pushed up = nose down, like a real stick). */
    boolean invertFlight;
    /** CROUCH (and DUCK in turrets) stays down until pressed again (BF2 crouches only while the key is held). */
    boolean crouchToggle = true;
    /** A short vibration on every button press. */
    boolean haptics = true;
    /** AIM_TOGGLE, AIM_HOLD or AIM_PEEK. */
    int aimMode = AIM_TOGGLE;
    /** A bolt-action rifle zooms back in after its shot. */
    boolean rezoom = true;
    /** R when a gun's magazine has stayed empty for 400 ms. */
    boolean autoReload = true;
    /** Lifting the left thumb in the stick's top ring locks RUN, CRUISE or THR. */
    boolean forwardLock = true;
    /** A left FIRE (and left ALT) in seats that cannot move. */
    boolean leftFire = true;
    /** WPN tap: next weapon (F) instead of the previous one. */
    boolean wpnNext;
    /** EXIT hold before E, ms; ejecting and aircraft seats add 100 ms. */
    int exitHold = 300;
    /** The shortest key press, ms (BF2 drops a press shorter than one engine tick). */
    int minPress = 120;
    /** Stick legends, ghost sticks and one-time tips. */
    boolean hints = true;
    /** The spread of the player's own weapons, % of the game's (100: unchanged), in games the phone hosts;
     *  the engine reads it as BF2_SPREAD (set by GameActivity). Bots keep theirs. */
    int spread = 100;
    /** The touch controls: shown, hidden while a gamepad, mouse or keyboard is used (a finger brings them
     *  back), or hidden (touches then go to the game as clicks). */
    static final int TOUCH_SHOWN = 0, TOUCH_AUTO = 1, TOUCH_HIDDEN = 2;
    int touchMode = TOUCH_AUTO;
    /** Helicopter tilt mode: the right stick sets how far the helicopter leans and a released stick levels
     *  it (off: the stick turns it, like a mouse). */
    boolean heliTilt = true;
    /** The lean at full stick in tilt mode, degrees. */
    int heliTiltMax = 15;
    /** Voice chat: TALK (B, the squad) and LEADERS (V) push-to-talk buttons; needs the microphone permission,
     *  which the launcher asks for when this is turned on. */
    boolean voice;
    /** Pedals by vehicle kind (bits: 1 land vehicles and boats, 2 jets, 4 helicopters): GAS / BRAKE (THR+, THR-, AB;
     *  UP, DOWN) held like pedals instead of the stick's forward and back and its CRUISE / THR lock. EDIT HUD can
     *  set it per vehicle and seat. */
    int pedals;
    /** The one-time tips already shown (FpsPad's TIP_* bits). */
    int tips;

    static TouchSettings load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        TouchSettings s = new TouchSettings();
        s.look = clamp(p.getInt("look", s.look), 25, 300);
        s.zoomLook = clamp(p.getInt("zoomLook", s.zoomLook), 30, 100);
        s.flight = clamp(p.getInt("flight", s.flight), 25, 300);
        s.turret = clamp(p.getInt("turret", s.turret), 50, 200);
        s.turretVertical = clamp(p.getInt("turretVertical", s.turretVertical), 40, 100);
        s.vehicleDrag = p.getInt("vehicleAim", 0) == 1;
        s.size = clamp(p.getInt("size", s.size), 80, 120);
        s.opacity = clamp(p.getInt("opacity", s.opacity), 30, 150);
        s.invertFlight = p.getBoolean("invertFlight", s.invertFlight);
        s.crouchToggle = p.getBoolean("crouchToggle", s.crouchToggle);
        s.haptics = p.getBoolean("haptics", s.haptics);
        s.aimMode = clamp(p.getInt("aimMode", s.aimMode), AIM_TOGGLE, AIM_PEEK);
        s.rezoom = p.getBoolean("rezoom", s.rezoom);
        s.autoReload = p.getBoolean("autoReload", s.autoReload);
        s.forwardLock = p.getBoolean("forwardLock", s.forwardLock);
        s.leftFire = p.getBoolean("leftFire", s.leftFire);
        s.wpnNext = p.getInt("wpnTap", 0) == 1;
        s.exitHold = clamp(p.getInt("exitHold", s.exitHold), 0, 800);
        s.minPress = clamp(p.getInt("minPress", s.minPress), 80, 200);
        s.hints = p.getBoolean("hints", s.hints);
        s.spread = clamp(p.getInt("spread", s.spread), 25, 100);
        s.heliTilt = p.getBoolean("heliTilt", s.heliTilt);
        s.touchMode = clamp(p.getInt("touchMode", s.touchMode), TOUCH_SHOWN, TOUCH_HIDDEN);
        s.heliTiltMax = clamp(p.getInt("heliLean", s.heliTiltMax), 5, 35);
        s.voice = p.getBoolean("voice", false);
        s.pedals = clamp(p.getInt("pedals", 0), 0, 7);
        s.tips = p.getInt("tips", 0);
        return s;
    }

    void save(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("look", look).putInt("zoomLook", zoomLook).putInt("flight", flight)
                .putInt("turret", turret).putInt("turretVertical", turretVertical)
                .putInt("vehicleAim", vehicleDrag ? 1 : 0).putInt("size", size).putInt("opacity", opacity)
                .putBoolean("invertFlight", invertFlight).putBoolean("crouchToggle", crouchToggle)
                .putBoolean("haptics", haptics).putInt("aimMode", aimMode).putBoolean("rezoom", rezoom)
                .putBoolean("autoReload", autoReload).putBoolean("forwardLock", forwardLock)
                .putBoolean("leftFire", leftFire).putInt("wpnTap", wpnNext ? 1 : 0).putInt("exitHold", exitHold)
                .putInt("minPress", minPress).putBoolean("hints", hints).putInt("spread", spread)
                .putBoolean("heliTilt", heliTilt).putInt("touchMode", touchMode).putInt("heliLean", heliTiltMax)
                .putBoolean("voice", voice).putInt("pedals", pedals).commit();   // on disk before the game process reads it
    }

    /** Remembers which one-time tips were shown (turning Control hints off and on does not repeat them). */
    void saveTips(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("tips", tips).apply();
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
