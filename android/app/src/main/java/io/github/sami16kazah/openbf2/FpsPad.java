package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.HapticFeedbackConstants;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Touch controls over the game picture, sending BF2's default key bindings (mods/bf2/Settings/Controls.con).
 * <ul>
 * <li>Menus (the game does not hold the mouse): touches fall through to SDL, which turns them into
 *     left clicks. ESC and KEYS are drawn.</li>
 * <li>HUD screens (the game holds the mouse and shows its own pointer: spawn screen, commander screen
 *     and its targeting, squad screens): a tap puts the HUD pointer under the finger and clicks
 *     (GameActivity.nativePlaceHudPointer). R-CLICK makes the next tap a right click (the commander
 *     gives orders with it); ZOOM +/- are the mouse wheel; CMDR closes the commander screen.</li>
 * <li>Playing: the layout follows the control map the engine selected (GameActivity.nativeControlMap):
 *     on foot, land vehicle or boat, jet or helicopter. A floating stick on the left drives W/A/S/D;
 *     the right side aims - dragging looks around on foot and in vehicles, and is a flight stick
 *     (held deflection keeps pitching and rolling) in aircraft. FIRE and AIM/ALT can be dragged too;
 *     dragging COMMO or SQUAD steers the commo rose. MORE opens a drawer with the remaining keys.</li>
 * </ul>
 */
public class FpsPad extends View {
    /** Layouts, as bit masks. */
    private static final int FOOT = 1, LAND = 2, AIR = 4, MENU = 8, HUD = 16, PLAY = FOOT | LAND | AIR;
    private static final int HOLD = 0, LATCH = 1, TAP = 2;
    private static final int KEY_LMB = -1, KEY_RMB = -2, KEY_WHEEL_DOWN = -3, KEY_WHEEL_UP = -4,
            KEY_KEYBOARD = -5, KEY_MORE = -6, KEY_RCLICK = -7;
    private static final int MOUSE_LEFT = MotionEvent.BUTTON_PRIMARY, MOUSE_RIGHT = MotionEvent.BUTTON_SECONDARY;
    /** Mouse counts per pixel of drag at 100 % look speed, on a 420 dpi (density 2.625) screen. */
    private static final float LOOK_SPEED = 0.55f;
    /** Mouse counts per 60 Hz frame at full flight stick deflection and 100 % speed. */
    private static final float FLIGHT_SPEED = 9f;
    private static final long TAP_MS = 150;
    /** A HUD tap: the pointer is placed at once, the button goes down this much later (the game reads
     *  clicks before it moves the pointer in a frame) and stays down at least HUD_HOLD_MS. */
    private static final long HUD_PRESS_MS = 90, HUD_HOLD_MS = 60;

    private static final class Button {
        final String label; final float fx, fy, fr; final int key, layouts, behaviour;
        boolean drawer;     // in the MORE drawer
        boolean steer;      // dragging it aims (look, the flight stick, a commo rose)
        boolean chat;       // opens the keyboard after the key (chat input)
        float x, y, r; boolean down;
        Button(String label, float fx, float fy, float fr, int key, int layouts, int behaviour) {
            this.label = label; this.fx = fx; this.fy = fy; this.fr = fr; this.key = key; this.layouts = layouts; this.behaviour = behaviour;
        }
        boolean hit(float px, float py) { float dx = px - x, dy = py - y; return dx * dx + dy * dy <= r * r * 1.35f; }
    }

    private final List<Button> buttons = new ArrayList<>();
    private final Button throttle;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG), panel = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF drawerRect = new RectF();
    private final TouchSettings settings;
    private final float density;
    private boolean playing, hudScreen, drawerOpen, rclickArmed;
    private int layout = FOOT;
    private int mouseState;

    // pointer id -> what it drives
    private static final int STICK = 1, LOOK = 2, BUTTON = 3, FLIGHT = 4, IGNORE = 5, POINT = 6;
    private static final class Track { int kind; Button button; float x0, y0, lastX, lastY, x, y; }
    private final SparseArray<Track> tracks = new SparseArray<>();
    private boolean keyW, keyA, keyS, keyD, keyShift;
    private boolean stickW, stickS;
    private float stickX0, stickY0, stickX, stickY; private boolean stickShown;

    public FpsPad(Context c) {
        super(c);
        settings = TouchSettings.load(c);
        density = c.getResources().getDisplayMetrics().density;
        // top row, left to centre (the minimap is in the top right corner)
        add("ESC", 0.035f, 0.075f, 0.05f, KeyEvent.KEYCODE_ESCAPE, PLAY | MENU | HUD, TAP);
        add("MAP", 0.105f, 0.075f, 0.05f, KeyEvent.KEYCODE_M, PLAY, TAP);
        add("SCORE", 0.17f, 0.075f, 0.05f, KeyEvent.KEYCODE_TAB, PLAY, HOLD);
        add("COMMO", 0.235f, 0.075f, 0.05f, KeyEvent.KEYCODE_Q, PLAY, HOLD).steer = true;
        add("SQUAD", 0.30f, 0.075f, 0.05f, KeyEvent.KEYCODE_T, PLAY, HOLD).steer = true;
        add("CMDR", 0.365f, 0.075f, 0.05f, KeyEvent.KEYCODE_CAPS_LOCK, PLAY, TAP);
        add("CHAT", 0.43f, 0.075f, 0.05f, KeyEvent.KEYCODE_K, PLAY, TAP).chat = true;
        add("MORE", 0.495f, 0.075f, 0.05f, KEY_MORE, PLAY, TAP);
        add("KEYS", 0.56f, 0.075f, 0.05f, KEY_KEYBOARD, PLAY, TAP);
        // accept / decline (squad invites, commander requests): PageUp / PageDown
        add("PG UP", 0.625f, 0.075f, 0.05f, KeyEvent.KEYCODE_PAGE_UP, PLAY, TAP);
        add("PG DN", 0.69f, 0.075f, 0.05f, KeyEvent.KEYCODE_PAGE_DOWN, PLAY, TAP);
        add("PG UP", 0.035f, 0.21f, 0.05f, KeyEvent.KEYCODE_PAGE_UP, HUD, TAP);
        add("PG DN", 0.035f, 0.345f, 0.05f, KeyEvent.KEYCODE_PAGE_DOWN, HUD, TAP);
        // menus and HUD screens: the right edge, beside the HUD's centred 4:3 layout
        add("KEYS", 0.965f, 0.075f, 0.05f, KEY_KEYBOARD, MENU | HUD, TAP);
        add("R-CLICK", 0.965f, 0.21f, 0.05f, KEY_RCLICK, HUD, TAP);
        add("ZOOM +", 0.965f, 0.345f, 0.05f, KEY_WHEEL_UP, HUD, TAP);
        add("ZOOM -", 0.965f, 0.48f, 0.05f, KEY_WHEEL_DOWN, HUD, TAP);
        add("CMDR", 0.965f, 0.615f, 0.05f, KeyEvent.KEYCODE_CAPS_LOCK, HUD, TAP);
        add("ENTER", 0.965f, 0.75f, 0.05f, KeyEvent.KEYCODE_ENTER, HUD, TAP);

        // right hand: the same places in every layout, named for what they do there
        add("FIRE", 0.865f, 0.70f, 0.12f, KEY_LMB, PLAY, HOLD).steer = true;
        add("AIM", 0.955f, 0.46f, 0.072f, KEY_RMB, FOOT, HOLD).steer = true;
        add("ALT", 0.955f, 0.46f, 0.072f, KEY_RMB, LAND | AIR, HOLD).steer = true;
        add("RELOAD", 0.76f, 0.53f, 0.062f, KeyEvent.KEYCODE_R, FOOT, HOLD);
        add("SMOKE", 0.76f, 0.53f, 0.062f, KeyEvent.KEYCODE_X, LAND, HOLD);
        add("FLARES", 0.76f, 0.53f, 0.062f, KeyEvent.KEYCODE_X, AIR, HOLD);
        add("JUMP", 0.745f, 0.86f, 0.072f, KeyEvent.KEYCODE_SPACE, FOOT, HOLD);
        add("BOOST", 0.745f, 0.86f, 0.072f, KeyEvent.KEYCODE_SHIFT_LEFT, LAND | AIR, HOLD);
        add("CROUCH", 0.64f, 0.90f, 0.066f, KeyEvent.KEYCODE_CTRL_LEFT, FOOT, settings.crouchToggle ? LATCH : HOLD);
        add("CAM", 0.64f, 0.90f, 0.066f, KeyEvent.KEYCODE_C, LAND | AIR, TAP);
        add("PRONE", 0.545f, 0.92f, 0.06f, KeyEvent.KEYCODE_Z, FOOT, HOLD);
        add("WPN", 0.545f, 0.92f, 0.06f, KeyEvent.KEYCODE_F, LAND, TAP);
        add("LOOK", 0.545f, 0.92f, 0.06f, KeyEvent.KEYCODE_CTRL_LEFT, AIR, HOLD);
        add("USE", 0.955f, 0.27f, 0.062f, KeyEvent.KEYCODE_E, FOOT, HOLD);
        add("EXIT", 0.955f, 0.27f, 0.062f, KeyEvent.KEYCODE_E, LAND, HOLD);
        add("EJECT", 0.955f, 0.27f, 0.062f, KeyEvent.KEYCODE_E, AIR, HOLD);
        add("CHUTE", 0.845f, 0.38f, 0.055f, KeyEvent.KEYCODE_9, FOOT, TAP);
        add("NEXT", 0.655f, 0.70f, 0.06f, KEY_WHEEL_DOWN, FOOT | LAND, TAP);
        throttle = add("THR", 0.655f, 0.70f, 0.06f, KeyEvent.KEYCODE_W, AIR, LATCH);
        // seats in vehicles (F1..F3), on the left edge
        add("S1", 0.035f, 0.33f, 0.045f, KeyEvent.KEYCODE_F1, LAND | AIR, TAP);
        add("S2", 0.035f, 0.45f, 0.045f, KeyEvent.KEYCODE_F2, LAND | AIR, TAP);
        add("S3", 0.035f, 0.57f, 0.045f, KeyEvent.KEYCODE_F3, LAND | AIR, TAP);

        // MORE: the rest of the keyboard, in rows
        for (int i = 0; i < 9; i++) drawer(Integer.toString(i + 1), i, 0, KeyEvent.KEYCODE_1 + i);
        for (int i = 0; i < 8; i++) drawer("F" + (i + 1), i, 1, KeyEvent.KEYCODE_F1 + i);
        drawer("CAM", 0, 2, KeyEvent.KEYCODE_C);
        drawer("DROP", 1, 2, KeyEvent.KEYCODE_G);
        drawer("ALT W", 2, 2, KeyEvent.KEYCODE_F);
        drawer("PREV", 3, 2, KEY_WHEEL_UP);
        drawer("NEXT", 4, 2, KEY_WHEEL_DOWN);
        drawer("3D MAP", 5, 2, KeyEvent.KEYCODE_ALT_LEFT);
        drawer("MAP +", 6, 2, KeyEvent.KEYCODE_N);
        drawer("CONSOLE", 7, 2, KeyEvent.KEYCODE_GRAVE);
        drawer("SQUAD +", 0, 3, KeyEvent.KEYCODE_INSERT);
        drawer("YES", 1, 3, KeyEvent.KEYCODE_PAGE_UP);
        drawer("NO", 2, 3, KeyEvent.KEYCODE_PAGE_DOWN);
        drawer("ALL", 3, 3, KeyEvent.KEYCODE_J).chat = true;
        drawer("TEAM", 4, 3, KeyEvent.KEYCODE_K).chat = true;
        drawer("SQD", 5, 3, KeyEvent.KEYCODE_L).chat = true;
        drawer("ENTER", 6, 3, KeyEvent.KEYCODE_ENTER);
        drawer("CRAWL", 7, 3, KeyEvent.KEYCODE_Z);

        fill.setStyle(Paint.Style.FILL);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f);
        panel.setStyle(Paint.Style.FILL);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        setHapticFeedbackEnabled(true);
    }

    private Button add(String label, float fx, float fy, float fr, int key, int layouts, int behaviour) {
        Button b = new Button(label, fx, fy, fr, key, layouts, behaviour);
        buttons.add(b);
        return b;
    }

    private Button drawer(String label, int column, int row, int key) {
        Button b = add(label, 0.15f + column * 0.064f, 0.24f + row * 0.13f, 0.05f, key, PLAY, TAP);
        b.drawer = true;
        return b;
    }

    // ---- what the game shows ---------------------------------------------------------------------
    /** Whether the game holds the mouse (playing, HUD screens included) or shows a menu. */
    void setPlaying(boolean p) {
        if (p == playing) return;
        releaseAll();
        playing = p;
        invalidate();
    }

    /** The engine's player control map: 0 on foot, 1 land vehicle, 2 jet, 3 helicopter, 4 boat. */
    void setControlMap(int map) {
        int l = map == 2 || map == 3 ? AIR : map == 1 || map == 4 ? LAND : FOOT;
        if (l == layout) return;
        releaseAll();
        layout = l;
        invalidate();
    }

    /** The HUD pointer: -1 off, else the HUD mode. The commo roses (3-8, 30, 31) keep the playing
     *  layout: they are steered by dragging the button that holds them open. */
    void setHud(int mode) {
        boolean screen = mode >= 0 && !(mode >= 3 && mode <= 8) && mode != 30 && mode != 31;
        if (screen == hudScreen) return;
        releaseAll();
        hudScreen = screen;
        invalidate();
    }

    private int active() { return !playing ? MENU : hudScreen ? HUD : layout; }

    private boolean visible(Button b) {
        int a = active();
        if ((b.layouts & a) == 0) return false;
        return !b.drawer || drawerOpen;
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        float scale = settings.size / 100f;
        for (Button b : buttons) { b.x = b.fx * w; b.y = b.fy * h; b.r = b.fr * h * (b.drawer ? 1f : scale); }
        drawerRect.set(0.11f * w, 0.17f * h, 0.70f * w, 0.70f * h);
    }

    // ---- drawing ---------------------------------------------------------------------------------
    private int alpha(int a) { return Math.max(0, Math.min(255, a * settings.opacity / 100)); }

    @Override
    protected void onDraw(Canvas c) {
        int a = active();
        boolean drawer = drawerOpen && (a & PLAY) != 0;
        if (drawer) {
            panel.setColor(Color.argb(alpha(150), 10, 12, 10));
            c.drawRoundRect(drawerRect, 24, 24, panel);
        }
        for (int pass = 0; pass < 2; pass++) for (Button b : buttons) {
            if (!visible(b) || b.drawer != (pass == 1)) continue;
            boolean lit = b.down || (b.key == KEY_RCLICK && rclickArmed) || (b.key == KEY_MORE && drawerOpen);
            fill.setColor(lit ? Color.argb(alpha(140), 200, 160, 64) : Color.argb(alpha(70), 20, 20, 20));
            ring.setColor(Color.argb(alpha(160), 200, 160, 64));
            c.drawCircle(b.x, b.y, b.r, fill);
            c.drawCircle(b.x, b.y, b.r, ring);
            text.setColor(Color.argb(alpha(230), 255, 230, 160));
            text.setTextSize(Math.min(0.034f * getHeight(), b.r * (b.label.length() > 5 ? 0.42f : 0.5f)));
            c.drawText(b.label, b.x, b.y + text.getTextSize() * 0.35f, text);
        }
        if ((a & PLAY) == 0) return;
        float r = 0.16f * getHeight();
        if (stickShown) {
            fill.setColor(Color.argb(alpha(50), 20, 20, 20));
            ring.setColor(Color.argb(alpha(160), 200, 160, 64));
            c.drawCircle(stickX0, stickY0, r, fill);
            c.drawCircle(stickX0, stickY0, r, ring);
            fill.setColor(Color.argb(alpha(120), 200, 160, 64));
            c.drawCircle(stickX, stickY, r * 0.4f, fill);
        }
        for (int i = 0; i < tracks.size(); i++) {
            Track t = tracks.valueAt(i);
            if (!flies(t)) continue;
            float[] d = deflection(t);
            fill.setColor(Color.argb(alpha(50), 20, 20, 20));
            ring.setColor(Color.argb(alpha(160), 120, 200, 255));
            c.drawCircle(t.x0, t.y0, r, fill);
            c.drawCircle(t.x0, t.y0, r, ring);
            fill.setColor(Color.argb(alpha(120), 120, 200, 255));
            c.drawCircle(t.x0 + d[0] * r, t.y0 + d[1] * r, r * 0.4f, fill);
        }
    }

    // ---- touch -----------------------------------------------------------------------------------
    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final int action = e.getActionMasked();
        final int index = e.getActionIndex();
        final int a = active();
        if (a == MENU) return menuTouch(e, action);
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                if (action == MotionEvent.ACTION_DOWN && tracks.size() > 0) releaseHeld();   // a lost UP
                int id = e.getPointerId(index);
                float x = e.getX(index), y = e.getY(index);
                Track t = new Track();
                t.x0 = t.lastX = t.x = x; t.y0 = t.lastY = t.y = y;
                Button hit = find(x, y);
                if (hit != null) {
                    t.kind = BUTTON; t.button = hit;
                    pressButton(hit);
                } else if (a == HUD) {
                    t.kind = hudPointing() ? IGNORE : POINT;   // one pointer at a time
                    if (t.kind == POINT) hudDown(x, y);
                } else if (drawerOpen && drawerRect.contains(x, y)) {
                    t.kind = IGNORE;
                } else if (x < getWidth() * 0.45f && y > getHeight() * 0.16f) {
                    t.kind = STICK;
                    stickX0 = stickX = x; stickY0 = stickY = y; stickShown = true;
                } else {
                    t.kind = layout == AIR ? FLIGHT : LOOK;
                }
                tracks.put(id, t);
                if (flies(t)) startFlight();
                invalidate();
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    Track t = tracks.get(e.getPointerId(i));
                    if (t == null) continue;
                    float x = e.getX(i), y = e.getY(i);
                    t.x = x; t.y = y;
                    if (t.kind == STICK) stick(x, y);
                    else if (t.kind == POINT) placeHud(x, y);
                    else if (flies(t)) invalidate();
                    else if (t.kind == LOOK || (t.kind == BUTTON && t.button.steer)) {
                        float k = LOOK_SPEED * settings.look / 100f * 2.625f / density;
                        look((x - t.lastX) * k, (y - t.lastY) * k);
                    }
                    t.lastX = x; t.lastY = y;
                }
                break;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP:
            case MotionEvent.ACTION_CANCEL: {
                if (action == MotionEvent.ACTION_CANCEL) { releaseAll(); break; }
                int id = e.getPointerId(index);
                Track t = tracks.get(id);
                tracks.remove(id);
                if (t == null) break;
                if (t.kind == BUTTON) releaseButton(t.button);
                else if (t.kind == POINT) hudUp();
                else if (t.kind == STICK) { stickShown = false; stickW = stickS = false; setMove(false, false, false, false, false); }
                invalidate();
                break;
            }
        }
        return true;
    }

    /** Menus: our buttons, everything else to SDL (a left click). */
    private boolean menuTouch(MotionEvent e, int action) {
        if (action != MotionEvent.ACTION_DOWN) return false;
        Button b = find(e.getX(), e.getY());
        if (b == null) return false;
        pressButton(b);
        releaseButton(b);
        return true;
    }

    /** The visible button under a point; the open drawer's buttons come first. */
    private Button find(float x, float y) {
        for (int pass = 0; pass < 2; pass++)
            for (Button b : buttons)
                if (b.drawer == (pass == 0) && visible(b) && b.hit(x, y)) return b;
        return null;
    }

    // ---- HUD screens: tap to click where the finger is -------------------------------------------
    private int hudButton;            // the mouse button of the tap in progress, 0 when none
    private boolean hudPressed, hudLifted;
    private long hudPressTime;

    private boolean hudPointing() { return hudButton != 0; }

    private void placeHud(float x, float y) {
        GameActivity.placeHudPointer(x / Math.max(1, getWidth()), y / Math.max(1, getHeight()));
    }

    private void hudDown(float x, float y) {
        placeHud(x, y);
        hudButton = rclickArmed ? MOUSE_RIGHT : MOUSE_LEFT;
        rclickArmed = false;
        hudPressed = hudLifted = false;
        postDelayed(hudPress, HUD_PRESS_MS);
    }

    private void hudUp() {
        hudLifted = true;
        if (hudPressed) postDelayed(hudRelease, Math.max(0, HUD_HOLD_MS - (SystemClock.uptimeMillis() - hudPressTime)));
    }

    private final Runnable hudPress = new Runnable() {
        @Override public void run() {
            if (hudButton == 0 || hudPressed) return;
            mouseButton(hudButton, true);
            hudPressed = true;
            hudPressTime = SystemClock.uptimeMillis();
            if (hudLifted) postDelayed(hudRelease, HUD_HOLD_MS);
        }
    };

    private final Runnable hudRelease = new Runnable() {
        @Override public void run() {
            if (hudButton != 0 && hudPressed) mouseButton(hudButton, false);
            hudButton = 0;
            hudPressed = false;
        }
    };

    private void hudCancel() {
        removeCallbacks(hudPress);
        removeCallbacks(hudRelease);
        if (hudButton != 0 && hudPressed) mouseButton(hudButton, false);
        hudButton = 0;
        hudPressed = false;
    }

    // ---- buttons ---------------------------------------------------------------------------------
    private void pressButton(final Button b) {
        if (settings.haptics) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        switch (b.behaviour) {
            case LATCH:
                send(b, !b.down);
                break;
            case TAP:
                if (b.key == KEY_MORE) { drawerOpen = !drawerOpen; break; }
                if (b.key == KEY_RCLICK) { rclickArmed = !rclickArmed; break; }
                send(b, true);
                postDelayed(() -> {
                    send(b, false);
                    if (b.chat) ((GameActivity) getContext()).showKeyboard();
                }, TAP_MS);
                break;
            default:
                send(b, true);
        }
        invalidate();
    }

    private void releaseButton(Button b) {
        if (b.behaviour == HOLD) send(b, false);
        invalidate();
    }

    /** A button's key or mouse button goes down or up. */
    private void send(Button b, boolean down) {
        if (b.down == down) return;
        b.down = down;
        switch (b.key) {
            case KEY_LMB: mouseButton(MOUSE_LEFT, down); break;
            case KEY_RMB: mouseButton(MOUSE_RIGHT, down); break;
            case KEY_WHEEL_DOWN:
                if (down) GameActivity.mouse(0, MotionEvent.ACTION_SCROLL, 0, -1, false);
                break;
            case KEY_WHEEL_UP:
                if (down) GameActivity.mouse(0, MotionEvent.ACTION_SCROLL, 0, 1, false);
                break;
            case KEY_KEYBOARD:
                if (down) ((GameActivity) getContext()).showKeyboard();
                break;
            default:
                if (b == throttle) syncThrottle();
                else if (b.key >= 0) { if (down) GameActivity.keyDown(b.key); else GameActivity.keyUp(b.key); }
        }
        invalidate();
    }

    // ---- left stick: W/A/S/D (on foot also sprint when pushed all the way forward) ---------------
    private void stick(float x, float y) {
        float r = 0.16f * getHeight();
        float dx = x - stickX0, dy = y - stickY0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len > r) { dx = dx * r / len; dy = dy * r / len; }
        stickX = stickX0 + dx; stickY = stickY0 + dy;
        float nx = dx / r, ny = dy / r;
        final float dead = 0.28f;
        stickW = ny < -dead; stickS = ny > dead;
        setMove(stickW, nx < -dead, stickS, nx > dead, layout == FOOT && ny < -0.92f);
        invalidate();
    }

    /** THR (aircraft throttle lock) keeps W down while the stick is not pulled back. */
    private void syncThrottle() { setMove(stickW, keyA, stickS, keyD, keyShift); }

    private void setMove(boolean w, boolean a, boolean s, boolean d, boolean shift) {
        boolean held = throttle.down && layout == AIR && !s;
        keyW = key(KeyEvent.KEYCODE_W, keyW, w || held);
        keyA = key(KeyEvent.KEYCODE_A, keyA, a);
        keyS = key(KeyEvent.KEYCODE_S, keyS, s);
        keyD = key(KeyEvent.KEYCODE_D, keyD, d);
        keyShift = key(KeyEvent.KEYCODE_SHIFT_LEFT, keyShift, shift);
    }

    private static boolean key(int code, boolean was, boolean now) {
        if (now && !was) GameActivity.keyDown(code);
        else if (!now && was) GameActivity.keyUp(code);
        return now;
    }

    // ---- right side: look (relative mouse) and the flight stick ---------------------------------
    private void look(float dx, float dy) {
        if (dx != 0 || dy != 0) GameActivity.mouse(0, MotionEvent.ACTION_MOVE, dx, dy, true);
    }

    /** In aircraft the right side, FIRE and ALT are a flight stick; COMMO/SQUAD still steer the rose. */
    private boolean flies(Track t) {
        if (layout != AIR || hudScreen || !playing) return false;
        return t.kind == FLIGHT || (t.kind == BUTTON && t.button.steer && t.button.key < 0);
    }

    /** A flight track's deflection, -1..1 per axis. */
    private float[] deflection(Track t) {
        float r = 0.16f * getHeight();
        float nx = (t.x - t.x0) / r, ny = (t.y - t.y0) / r;
        float len = (float) Math.sqrt(nx * nx + ny * ny);
        if (len > 1) { nx /= len; ny /= len; }
        return new float[] {nx, ny};
    }

    private boolean flying;
    private long lastFlight;
    private float restX, restY;
    private final Runnable flightTick = new Runnable() {
        @Override public void run() {
            // counts per elapsed 60 Hz frame: the same speed at any display refresh rate
            long now = SystemClock.uptimeMillis();
            float frames = Math.min(4f, (now - lastFlight) / 16.667f);
            lastFlight = now;
            boolean any = false;
            float mx = 0, my = 0;
            for (int i = 0; i < tracks.size(); i++) {
                Track t = tracks.valueAt(i);
                if (!flies(t)) continue;
                any = true;
                float[] d = deflection(t);
                mx += curve(d[0]);
                my += curve(d[1]) * (settings.invertFlight ? -1 : 1);
            }
            if (!any) { flying = false; return; }
            float k = FLIGHT_SPEED * settings.flight / 100f * frames;
            restX += mx * k; restY += my * k;
            float sx = (float) (int) restX, sy = (float) (int) restY;
            restX -= sx; restY -= sy;
            look(sx, sy);
            postOnAnimation(this);
        }
    };

    /** Dead zone 0.08, then a squared response: fine corrections near the centre, full rate at the edge. */
    private static float curve(float v) {
        float a = Math.abs(v);
        if (a < 0.08f) return 0;
        a = (a - 0.08f) / 0.92f;
        return Math.signum(v) * a * a;
    }

    private void startFlight() {
        if (flying) return;
        flying = true;
        restX = restY = 0;
        lastFlight = SystemClock.uptimeMillis();
        postOnAnimation(flightTick);
    }

    private void mouseButton(int button, boolean down) {
        mouseState = down ? (mouseState | button) : (mouseState & ~button);
        GameActivity.mouse(mouseState, down ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP, 0, 0, true);
    }

    /** Held buttons, the stick and every finger let go; latched buttons (CROUCH, THR) stay. */
    private void releaseHeld() {
        for (Button b : buttons) if (b.down && b.behaviour != LATCH) send(b, false);
        hudCancel();
        stickW = stickS = false;
        stickShown = false;
        setMove(false, false, false, false, false);   // THR keeps W down in aircraft
        tracks.clear();
        invalidate();
    }

    /** Everything up: leaving play, changing layout. */
    private void releaseAll() {
        for (Button b : buttons) if (b.down) send(b, false);
        hudCancel();
        rclickArmed = false;
        drawerOpen = false;
        stickW = stickS = false;
        setMove(false, false, false, false, false);
        stickShown = false;
        tracks.clear();
        invalidate();
    }
}
