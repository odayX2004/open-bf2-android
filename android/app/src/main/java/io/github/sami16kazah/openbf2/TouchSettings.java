package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * The launcher's touch-control options, read by {@link FpsPad} when the game starts. Percentages are
 * stored so the sliders map one to one.
 */
final class TouchSettings {
    private static final String PREFS = "touch";

    /** Look (drag on the right) speed, percent of the default. */
    int look = 100;
    /** Flight stick speed (jets and helicopters), percent of the default. */
    int flight = 100;
    /** Button size, percent. */
    int size = 100;
    /** Button visibility, percent. */
    int opacity = 100;
    /** Flight stick pushed up = nose up (off: pushed up = nose down, like a real stick). */
    boolean invertFlight;
    /** CROUCH stays down until pressed again (BF2 crouches only while the key is held). */
    boolean crouchToggle = true;
    /** A short vibration on every button press. */
    boolean haptics = true;

    static TouchSettings load(Context c) {
        SharedPreferences p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        TouchSettings s = new TouchSettings();
        s.look = p.getInt("look", s.look);
        s.flight = p.getInt("flight", s.flight);
        s.size = p.getInt("size", s.size);
        s.opacity = p.getInt("opacity", s.opacity);
        s.invertFlight = p.getBoolean("invertFlight", s.invertFlight);
        s.crouchToggle = p.getBoolean("crouchToggle", s.crouchToggle);
        s.haptics = p.getBoolean("haptics", s.haptics);
        return s;
    }

    void save(Context c) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt("look", look).putInt("flight", flight).putInt("size", size).putInt("opacity", opacity)
                .putBoolean("invertFlight", invertFlight).putBoolean("crouchToggle", crouchToggle)
                .putBoolean("haptics", haptics).apply();
    }
}
