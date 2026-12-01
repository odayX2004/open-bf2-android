package io.github.sami16kazah.openbf2;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.SparseArray;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.List;

/**
 * Touch controls over the game picture, in BF2's default key bindings.
 * <ul>
 * <li>Menus (the game does not hold the mouse): touches fall through to SDL, which turns them into
 *     mouse clicks; only the keyboard button is drawn.</li>
 * <li>Playing: a floating stick on the left (W/A/S/D, sprint when pushed fully forward), dragging on
 *     the right looks around (relative mouse; FIRE can be dragged too), buttons for the rest.</li>
 * </ul>
 */
public class FpsPad extends View {
    private static final int MOUSE_LEFT = MotionEvent.BUTTON_PRIMARY, MOUSE_RIGHT = MotionEvent.BUTTON_SECONDARY;
    private static final float LOOK_SPEED = 0.55f;

    /** A round button: a key (Android key code) or a mouse button (negative), held while touched. */
    private static final class Button {
        final String label; final float fx, fy, fr; final int key; final boolean menu;
        float x, y, r; boolean down;
        Button(String label, float fx, float fy, float fr, int key, boolean menu) {
            this.label = label; this.fx = fx; this.fy = fy; this.fr = fr; this.key = key; this.menu = menu;
        }
        boolean hit(float px, float py) { float dx = px - x, dy = py - y; return dx * dx + dy * dy <= r * r * 1.3f; }
    }
    private static final int KEY_WHEEL = -10, KEY_KEYBOARD = -11, KEY_LMB = -1, KEY_RMB = -2;

    private final List<Button> buttons = new ArrayList<>();
    private final Button fire;
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG),
            text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private boolean playing;
    private int mouseState;

    // pointer id -> what it drives
    private static final int STICK = 1, LOOK = 2, BUTTON = 3;
    private static final class Track { int kind; Button button; float x0, y0, lastX, lastY; }
    private final SparseArray<Track> tracks = new SparseArray<>();
    private boolean keyW, keyA, keyS, keyD, keyShift;
    private float stickX0, stickY0, stickX, stickY; private boolean stickShown;

    public FpsPad(Context c) {
        super(c);
        fire = add("FIRE", 0.87f, 0.68f, 0.115f, KEY_LMB, false);
        add("AIM", 0.95f, 0.44f, 0.07f, KEY_RMB, false);
        add("JUMP", 0.74f, 0.86f, 0.07f, KeyEvent.KEYCODE_SPACE, false);
        add("CROUCH", 0.63f, 0.90f, 0.065f, KeyEvent.KEYCODE_CTRL_LEFT, false);
        add("PRONE", 0.53f, 0.92f, 0.06f, KeyEvent.KEYCODE_Z, false);
        add("RELOAD", 0.75f, 0.56f, 0.065f, KeyEvent.KEYCODE_R, false);
        add("E", 0.95f, 0.24f, 0.065f, KeyEvent.KEYCODE_E, false);
        add("WEAPON", 0.66f, 0.66f, 0.06f, KEY_WHEEL, false);
        add("CHUTE", 0.84f, 0.32f, 0.055f, KeyEvent.KEYCODE_9, false);
        // top row
        add("ESC", 0.04f, 0.08f, 0.05f, KeyEvent.KEYCODE_ESCAPE, true);   // also in menus and videos
        add("MAP", 0.12f, 0.08f, 0.05f, KeyEvent.KEYCODE_M, false);
        add("SCORE", 0.20f, 0.08f, 0.05f, KeyEvent.KEYCODE_TAB, false);
        add("Q", 0.28f, 0.08f, 0.05f, KeyEvent.KEYCODE_Q, false);
        add("SEAT", 0.36f, 0.08f, 0.05f, KeyEvent.KEYCODE_F2, false);
        add("SEAT1", 0.44f, 0.08f, 0.05f, KeyEvent.KEYCODE_F1, false);
        add("KEYS", 0.96f, 0.08f, 0.05f, KEY_KEYBOARD, true);
        fill.setStyle(Paint.Style.FILL);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3f);
        text.setColor(Color.argb(220, 255, 230, 160));
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
    }

    private Button add(String label, float fx, float fy, float fr, int key, boolean menu) {
        Button b = new Button(label, fx, fy, fr, key, menu);
        buttons.add(b);
        return b;
    }

    void setPlaying(boolean p) {
        if (p == playing) return;
        if (!p) releaseAll();
        playing = p;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        for (Button b : buttons) { b.x = b.fx * w; b.y = b.fy * h; b.r = b.fr * h; }
        text.setTextSize(0.028f * h);
    }

    @Override
    protected void onDraw(Canvas c) {
        for (Button b : buttons) {
            if (!playing && !b.menu) continue;
            fill.setColor(b.down ? Color.argb(120, 200, 160, 64) : Color.argb(60, 20, 20, 20));
            ring.setColor(Color.argb(140, 200, 160, 64));
            c.drawCircle(b.x, b.y, b.r, fill);
            c.drawCircle(b.x, b.y, b.r, ring);
            c.drawText(b.label, b.x, b.y + text.getTextSize() * 0.35f, text);
        }
        if (playing && stickShown) {
            float r = 0.16f * getHeight();
            fill.setColor(Color.argb(50, 20, 20, 20));
            c.drawCircle(stickX0, stickY0, r, fill);
            c.drawCircle(stickX0, stickY0, r, ring);
            fill.setColor(Color.argb(120, 200, 160, 64));
            c.drawCircle(stickX, stickY, r * 0.4f, fill);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        final int action = e.getActionMasked();
        final int index = e.getActionIndex();
        if (!playing) {
            // menus: only ESC and the keyboard are ours, everything else is a mouse click for SDL. A tap
            // holds the key briefly: the engine polls the keyboard once a frame (skipping a video too).
            if (action == MotionEvent.ACTION_DOWN) {
                for (final Button b : buttons)
                    if (b.menu && b.hit(e.getX(), e.getY())) {
                        press(b, true);
                        postDelayed(() -> press(b, false), 150);
                        return true;
                    }
            }
            return false;
        }
        switch (action) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                int id = e.getPointerId(index);
                float x = e.getX(index), y = e.getY(index);
                Track t = new Track();
                t.x0 = t.lastX = x; t.y0 = t.lastY = y;
                Button hit = null;
                for (Button b : buttons) if (b.hit(x, y)) { hit = b; break; }
                if (hit != null) {
                    t.kind = BUTTON; t.button = hit;
                    press(hit, true);
                } else if (x < getWidth() * 0.45f && y > getHeight() * 0.2f) {
                    t.kind = STICK;
                    stickX0 = stickX = x; stickY0 = stickY = y; stickShown = true;
                } else {
                    t.kind = LOOK;
                }
                tracks.put(id, t);
                invalidate();
                break;
            }
            case MotionEvent.ACTION_MOVE:
                for (int i = 0; i < e.getPointerCount(); i++) {
                    Track t = tracks.get(e.getPointerId(i));
                    if (t == null) continue;
                    float x = e.getX(i), y = e.getY(i);
                    if (t.kind == STICK) stick(x, y);
                    else if (t.kind == LOOK || (t.kind == BUTTON && t.button == fire)) {
                        float dx = (x - t.lastX) * LOOK_SPEED, dy = (y - t.lastY) * LOOK_SPEED;
                        if (dx != 0 || dy != 0) GameActivity.mouse(0, MotionEvent.ACTION_MOVE, dx, dy, true);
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
                if (t.kind == BUTTON) press(t.button, false);
                else if (t.kind == STICK) { stickShown = false; setMove(false, false, false, false, false); }
                invalidate();
                break;
            }
        }
        return true;
    }

    private void stick(float x, float y) {
        float r = 0.16f * getHeight();
        float dx = x - stickX0, dy = y - stickY0;
        float len = (float) Math.sqrt(dx * dx + dy * dy);
        if (len > r) { dx = dx * r / len; dy = dy * r / len; }
        stickX = stickX0 + dx; stickY = stickY0 + dy;
        float nx = dx / r, ny = dy / r;
        final float dead = 0.3f;
        setMove(ny < -dead, nx < -dead, ny > dead, nx > dead, ny < -0.92f);
        invalidate();
    }

    private void setMove(boolean w, boolean a, boolean s, boolean d, boolean shift) {
        keyW = key(KeyEvent.KEYCODE_W, keyW, w);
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

    private void press(Button b, boolean down) {
        if (b.down == down) return;
        b.down = down;
        switch (b.key) {
            case KEY_LMB: mouseButton(MOUSE_LEFT, down); break;
            case KEY_RMB: mouseButton(MOUSE_RIGHT, down); break;
            case KEY_WHEEL:
                if (down) GameActivity.mouse(0, MotionEvent.ACTION_SCROLL, 0, -1, false);
                break;
            case KEY_KEYBOARD:
                if (down) ((GameActivity) getContext()).showKeyboard();
                break;
            default:
                if (down) GameActivity.keyDown(b.key); else GameActivity.keyUp(b.key);
        }
        invalidate();
    }

    private void mouseButton(int button, boolean down) {
        mouseState = down ? (mouseState | button) : (mouseState & ~button);
        GameActivity.mouse(mouseState, down ? MotionEvent.ACTION_DOWN : MotionEvent.ACTION_UP, 0, 0, true);
    }

    private void releaseAll() {
        for (Button b : buttons) press(b, false);
        setMove(false, false, false, false, false);
        stickShown = false;
        tracks.clear();
    }
}
