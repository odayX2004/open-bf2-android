package io.github.sami16kazah.openbf2;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.DisplayCutout;
import android.view.MotionEvent;
import android.view.WindowInsets;

import java.util.ArrayList;
import java.util.List;

/**
 * EDIT HUD (MORE &gt; EDIT HUD): the player moves, resizes, hides and copies the touch controls and adds MORE
 * actions as buttons, per level (TouchLayout). FpsPad draws it and hands it every touch while it is open. It is not
 * a Dialog, PopupWindow or Activity: those take the window focus, SDL then lets the mouse go and the game drops to
 * its menus.
 * <ul>
 * <li>The preview is a context's typical seat run through FpsPad's own layout code, with the levels applied down to
 *     the selected one: what is edited is what is shown, deeper levels are only marked.</li>
 * <li>It maps touches to TouchLayout's edits and decisions and draws; the model logic lives there.</li>
 * <li>DONE saves files/touch-layout.txt through FpsPad.stopEditor; CANCEL and Back discard, asking first.</li>
 * </ul>
 * A bug here must not end the game: draw, touch, back, livePoll and sizeChanged log an exception and close the editor
 * without saving.
 */
final class LayoutEditor {
    // the separators, the grip, the context pill's arrow, the seat stepper and the size step's minus (glyphs FpsPad
    // already draws, and two of Latin-1's)
    private static final String DOT = " \u00B7 ", DASH = " \u2014 ", GRIP = "\u25B2\u25BC", OPEN = " \u25BC",
            PREV = "\u25C0", NEXT = "\u25B6", MINUS = "\u2013";
    private static final String PAD = "pad";                     // the arrow pad's selection: its four arrows as one
    private static final int BUILT_IN = 0, COPY = 1, ADDED = 2;
    private static final int NO_SHEET = 0, CONTEXT = 1, ADD = 2;
    private static final int UNDO_MAX = 30;
    // TouchLayout.CLASSES indices: the last infantry class, the emplacement
    private static final int C_DEAD = 5, C_GUN = 13;
    /** What a pill does (P_TEXT: a caption that does nothing). */
    private static final int P_TEXT = 0, P_GRIP = 1, P_CONTEXT = 2, P_TIER = 3, P_UNDO = 4, P_ADD = 5, P_PEDALS = 6,
            P_RESET = 7, P_CANCEL = 8, P_DONE = 9, P_SMALLER = 10, P_BIGGER = 11, P_HIDE = 12, P_COPY = 13,
            P_RESET_ONE = 14, P_DELETE = 15, P_OK = 16, P_CLASS = 17, P_SCREEN = 18, P_ROLE = 19, P_SEAT_DOWN = 20,
            P_SEAT_UP = 21, P_NOW = 22, P_SHOW = 23, P_CLOSE = 24, P_ACTION = 25, P_SAVE = 26, P_DISCARD = 27,
            P_KEEP = 28, P_RESET_TIER = 29, P_RESET_ALL = 30;
    private static final String[] SCREEN_KEYS = {"screen.spawn", "screen.cmdr", "screen.other", "menu"};

    /** A control the preview shows (a built-in, a copy or an added button) where the levels down to the selected one
     *  put it. */
    private static final class Item {
        String id, label = "";
        int kind;
        float defX, defY;          // its default centre, fractions (a copy's or added button's: its base place)
        float fr;                  // FpsPad's radius fraction for the label it has here
        float x, y, r;             // pixels; x and y follow a drag
        int size;                  // percent
        boolean hidden;            // the levels hide it
        boolean here = true;       // an added button that MORE offers in this context
        boolean custom;            // moved, resized, a copy or an added button: kept on screen like FpsPad keeps it
        boolean gold, deeper, overlap;   // the selected level sets it; a deeper one does; its touch circle meets another
    }

    /** A pill; it acts at the lift when the finger is still on it. */
    private static final class Pill {
        int act, arg;
        String label;
        float weight;              // its share of a toolbar row
        boolean gold, dim, dot;    // selected or set; offered but dimmed; the context sheet's mark of a changed class
        float l, t, r, b;
    }

    private final FpsPad pad;
    private TouchLayout work;                                    // the working copy, saved at DONE
    private final String startText;
    private final boolean cleanup;                               // the file had lines DONE drops (not a newer OpenBF2's)
    private final ArrayList<String> undo = new ArrayList<>();    // the model's text before each change, newest last
    private String sizeId;                                       // size steps of one control within 1 s: one undo entry
    private long sizeAt;
    private boolean closed;                                      // stopEditor closed it: the pad is not touched again
    private float w, h;

    // the context
    private int liveCode;
    private String liveKey;
    private TouchLayout.Sample sample;
    private String[] chain;
    private int level, playLevel = 1, screenLevel;               // the last levels chosen while playing and on screens
    private TouchLayout.Preview pv;
    private TouchLayout.Sample pvSample;                         // what pv was sampled for
    private boolean pvPedals;
    private final float[] padX = new float[4], padY = new float[4];   // the arrow pad's defaults, PAD_IDS order
    private final ArrayList<Item> items = new ArrayList<>();

    // the selection and the finger
    private String sel;                                          // a control's id, PAD, or null
    private int pointer = -1;                                    // the one finger followed; the others are ignored
    private float downX, downY, grabDx, grabDy;
    private Pill pressed;
    private Item grabbed;
    private boolean wasSelected, dragging, onEmpty;
    private final Item[] padItems = new Item[4];
    private final float[] padBase = new float[8];                // the arrows' centres when the drag started

    // the toolbar, the sheets, the confirm bar and the info line
    private boolean top;                                         // the toolbar's side
    private float[] barRect = new float[4];
    private final ArrayList<Pill> bar = new ArrayList<>(), sheetPills = new ArrayList<>(),
            confirmPills = new ArrayList<>();
    private int sheet;
    private String confirm;                                      // the confirm bar's question, or null
    private int[] confirmActs;
    private String[] confirmLabels;
    private int hiClass, hiRole = 1, hiSeat = 2;                 // the context sheet's highlight
    private String tierText, selText, nowText;
    private String msg;
    private long msgUntil;
    private final ArrayList<String> msgs = new ArrayList<>();    // messages waiting their turn
    private final ArrayList<Long> msgMs = new ArrayList<>();
    private final ArrayList<Rect> cutout = new ArrayList<>();

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), stroke = new Paint(Paint.ANTI_ALIAS_FLAG),
            dashed = new Paint(Paint.ANTI_ALIAS_FLAG), text = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();

    LayoutEditor(FpsPad pad, TouchLayout work, int liveCode) {
        this.pad = pad;
        this.work = work;
        startText = work.write();
        cleanup = work.skipped() > 0 && !work.newer();
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        dashed.setStyle(Paint.Style.STROKE);
        text.setTextAlign(Paint.Align.CENTER);
        text.setFakeBoldText(true);
        readCutout();
        this.liveCode = liveCode;
        liveKey = TouchLayout.contextKey(liveCode);
        resize();
        open(liveKey);
        queue("The game keeps running while you edit.", 4000);
        if (work.newer()) {
            queue("This layout was made by a newer OpenBF2. It stays unless you change something here.", 6000);
        }
        int n = work.skipped();
        if (n > 0) queue(n == 1 ? "1 line of touch-layout.txt was not understood; DONE removes it."
                : n + " lines of touch-layout.txt were not understood; DONE removes them.", 6000);
    }

    // FpsPad's calls
    void draw(Canvas c) {
        if (closed) return;
        try {
            paint(c);
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    /** Every touch while the editor is open; always consumed. */
    boolean touch(MotionEvent e) {
        if (closed) return true;
        try {
            handle(e);
        } catch (RuntimeException x) {
            fail(x);
        }
        if (!closed) pad.invalidate();
        return true;
    }

    /** The phone's Back: the confirm bar, then the sheet, then the selection; then it closes, asking first when
     *  something changed. */
    void back() {
        if (closed) return;
        try {
            goBack();
        } catch (RuntimeException e) {
            fail(e);
        }
        if (!closed) pad.invalidate();
    }

    /** Each poll: messages time out, and the NOW mark follows the game. */
    void livePoll() {
        if (closed) return;
        try {
            boolean redraw = tick(SystemClock.uptimeMillis());
            int code = pad.liveContextCode();
            if (code != liveCode) {
                liveCode = code;
                liveKey = TouchLayout.contextKey(code);
                texts();
                layoutBar();
                if (sheet == CONTEXT) buildSheet();
                redraw = true;
            }
            if (redraw) pad.invalidate();
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    void sizeChanged() {
        if (closed) return;
        try {
            endGesture();
            resize();
            if (w > 0 && h > 0) {
                refresh();
                if (sheet != NO_SHEET) buildSheet();
                if (confirm != null) layoutConfirm();
            }
        } catch (RuntimeException e) {
            fail(e);
        }
    }

    /** A message on the info line for a while (FpsPad: a failed save). */
    void say(String message) { say(message, 5000); }

    /** An exception and where it came from, for the log. */
    static String describe(Throwable e) {
        StackTraceElement[] st = e.getStackTrace();
        return e + (st != null && st.length > 0 ? " at " + st[0] : "");
    }

    /** A bug must not end the game: it goes to the log and the editor closes without saving. */
    private void fail(RuntimeException e) {
        GameActivity.log("[touch] layout editor error: " + describe(e));
        if (closed) return;
        closed = true;
        pad.stopEditor(null);
    }

    /** Closes through FpsPad (keep: the layout to save); a failed save leaves it open. */
    private void close(TouchLayout keep) {
        if (pad.stopEditor(keep)) closed = true;
    }

    private boolean changed() { return !work.write().equals(startText); }

    /** DONE saves: a change, or a cleanup of lines that were not understood. */
    private boolean dirty() { return cleanup || changed(); }

    private void resize() {
        w = pad.getWidth();
        h = pad.getHeight();
        float sw = Math.max(2f, 0.004f * h);
        stroke.setStrokeWidth(sw);
        dashed.setStrokeWidth(sw);
        dashed.setPathEffect(new DashPathEffect(new float[] {0.018f * h, 0.012f * h}, 0f));
    }

    /** The display cutout, read once: the window keeps its size when sensorLandscape turns the phone over, so it is
     *  drawn at both short edges. */
    private void readCutout() {
        WindowInsets in = pad.getRootWindowInsets();
        DisplayCutout dc = in == null ? null : in.getDisplayCutout();
        List<Rect> rs = dc == null ? null : dc.getBoundingRects();
        if (rs == null) return;
        for (Rect r : rs) if (r != null && !r.isEmpty()) cutout.add(new Rect(r));
    }

    // the context, the level and the preview
    /** Previews a context (a key of TouchLayout.contextKeys, or the live one) at its remembered level. */
    private void open(String key) {
        endGesture();
        sample = TouchLayout.sample(key, pad.liveRoleBits());
        chain = TouchLayout.chain(sample.key);
        String d = TouchLayout.domain(sample.key);
        int want = TouchLayout.PLAY.equals(d) ? playLevel : TouchLayout.SCREEN.equals(d) ? screenLevel : 0;
        level = Math.max(0, Math.min(chain.length - 1, want));
        sizeId = null;
        refresh();
        // the toolbar goes where it covers fewer of this context's controls; the grip flips it until the next context
        int n = items.size();
        float[] cx = new float[n], cy = new float[n], reach = new float[n];
        for (int i = 0; i < n; i++) {
            Item it = items.get(i);
            cx[i] = it.x;
            cy[i] = it.y;
            reach[i] = 1.3f * it.r;
        }
        top = TouchLayout.toolbarTop(cx, cy, reach, w, h);
        layoutBar();
    }

    private boolean play() { return sample.mode == TouchLayout.MODE_PLAY; }

    private void setLevel(int l) {
        level = Math.max(0, Math.min(chain.length - 1, l));
        String d = TouchLayout.domain(sample.key);
        if (TouchLayout.PLAY.equals(d)) playLevel = level;
        else if (TouchLayout.SCREEN.equals(d)) screenLevel = level;
        sizeId = null;
        refresh();
    }

    /** After every change: the preview (sampled again when the context or the pedal choice changed), the items,
     *  the toolbar and the texts. */
    private void refresh() {
        int n = level + 1, opt = work.pedals(chain, n);
        boolean pedals = TouchLayout.drivable(sample.sit) && (opt >= 0 ? opt == 1 : pad.pedalDefault(sample.sit));
        if (pv == null || pvSample != sample || pvPedals != pedals) {
            pv = pad.preview(sample, pedals);
            pvSample = sample;
            pvPedals = pedals;
            for (int i = 0; i < 4; i++) {
                int k = indexOf(pv.ids, TouchLayout.PAD_IDS[i]);
                padX[i] = k >= 0 ? pv.fx[k] : 0.885f;
                padY[i] = k >= 0 ? pv.fy[k] : 0.76f;
            }
        }
        buildItems();
        if (sel != null && find(sel) == null) sel = null;        // this context or level does not show it
        overlaps();
        layoutBar();
        texts();
    }

    private void buildItems() {
        items.clear();
        int n = level + 1;
        for (int i = 0; i < pv.ids.length; i++) {
            if (!pv.shown[i]) continue;
            Item it = new Item();
            it.id = pv.ids[i];
            it.kind = BUILT_IN;
            it.label = pv.labels[i];
            it.fr = pv.fr[i];
            it.defX = pv.fx[i];
            it.defY = pv.fy[i];
            put(it, work.resolve(chain, n, it.id));
        }
        List<TouchLayout.Def> defs = work.defs(chain, n);
        for (int pass = 0; pass < 2; pass++) {                   // the copies, then the added buttons (FpsPad's order)
            for (TouchLayout.Def d : defs) {
                if (d.copy() != (pass == 0)) continue;
                Item it = new Item();
                it.id = d.id;
                it.defX = d.x;
                it.defY = d.y;
                if (d.copy()) {
                    int s = indexOf(pv.ids, d.source());
                    if (s < 0 || !pv.shown[s]) continue;           // a copy shows only when its control does
                    it.kind = COPY;
                    it.label = pv.labels[s];
                    it.fr = pv.fr[s];
                } else {
                    int cl = TouchLayout.cellId(d.action());
                    if (cl <= 0 || cl >= pv.cellShown.length) continue;
                    it.kind = ADDED;
                    it.here = pv.cellShown[cl];
                    it.label = it.here && pv.cellLabels[cl] != null ? pv.cellLabels[cl]
                            : TouchLayout.actionLabel(d.action());
                    it.fr = 0.055f;
                }
                put(it, work.resolve(chain, n, d.id));
            }
        }
    }

    /** The item where the levels put it, kept on screen as FpsPad keeps a customised control (placeOne). */
    private void put(Item it, TouchLayout.Look l) {
        float fx = l.hasPlace ? l.x : it.defX, fy = l.hasPlace ? l.y : it.defY;
        if (it.label == null) it.label = "";
        it.size = l.size;
        it.hidden = l.hide;
        it.r = pad.previewRadius(it.fr, l.size);
        it.custom = it.kind != BUILT_IN || fx != it.defX || fy != it.defY || l.size != 100;
        it.x = fx * w;
        it.y = fy * h;
        if (it.custom) {
            float r = Math.min(it.r, 0.5f * Math.min(w, h));
            it.x = Math.max(r, Math.min(w - r, it.x));
            it.y = Math.max(r, Math.min(h - r, it.y));
        }
        it.gold = work.setsAt(chain[level], it.id);
        it.deeper = work.setsDeeper(chain, level + 1, it.id);
        items.add(it);
    }

    private void overlaps() {
        for (int i = 0; i < items.size(); i++) items.get(i).overlap = false;
        for (int i = 0; i < items.size(); i++) {
            Item a = items.get(i);
            for (int j = i + 1; j < items.size(); j++) {
                Item b = items.get(j);
                if (meets(a, b)) a.overlap = b.overlap = true;
            }
        }
    }

    /** Two controls the player sees whose 1.3 r touch circles meet (the four arrows are one control). */
    private static boolean meets(Item a, Item b) {
        if (a == b || !visible(a) || !visible(b) || (isPad(a.id) && isPad(b.id))) return false;
        float dx = a.x - b.x, dy = a.y - b.y, s = 1.3f * (a.r + b.r);
        return dx * dx + dy * dy < s * s;
    }

    private static boolean visible(Item it) { return !it.hidden && it.here; }

    private static boolean isPad(String id) { return TouchLayout.PAD.contains(id); }

    private static String selection(Item it) { return isPad(it.id) ? PAD : it.id; }

    /** The first item of a selection (an id, or PAD), or null. */
    private Item find(String s) {
        for (int i = 0; s != null && i < items.size(); i++) if (s.equals(selection(items.get(i)))) return items.get(i);
        return null;
    }

    private Item item(String id) {
        for (int i = 0; i < items.size(); i++) if (items.get(i).id.equals(id)) return items.get(i);
        return null;
    }

    /** The visible controls' touch circles {x}, {y}, {1.3 r}, pixels: what a new button must not cover. */
    private float[][] circles() {
        int n = 0;
        for (int i = 0; i < items.size(); i++) if (visible(items.get(i))) n++;
        float[][] c = new float[3][n];
        int k = 0;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (!visible(it)) continue;
            c[0][k] = it.x;
            c[1][k] = it.y;
            c[2][k] = 1.3f * it.r;
            k++;
        }
        return c;
    }

    // the touches
    private void handle(MotionEvent e) {
        int a = e.getActionMasked();
        switch (a) {
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_POINTER_DOWN: {
                // a new gesture: whatever the last one left (a lost lift) ends without acting
                if (a == MotionEvent.ACTION_DOWN && endGesture()) refresh();
                if (pointer >= 0) return;
                int i = e.getActionIndex();
                pointer = e.getPointerId(i);
                down(e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_MOVE: {
                int i = pointer < 0 ? -1 : e.findPointerIndex(pointer);
                if (i >= 0) move(e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_POINTER_UP: {
                int i = e.getActionIndex();
                if (pointer < 0 || e.getPointerId(i) != pointer) return;   // a finger whose down it did not see
                pointer = -1;
                up(e.getX(i), e.getY(i));
                break;
            }
            case MotionEvent.ACTION_CANCEL:
                if (endGesture()) refresh();                     // a drag writes nothing
                break;
            default:
                break;
        }
    }

    /** The finger's gesture ends without acting; true when it was dragging (the items moved). */
    private boolean endGesture() {
        boolean moved = dragging;
        pointer = -1;
        pressed = null;
        grabbed = null;
        dragging = false;
        onEmpty = false;
        return moved;
    }

    private void down(float x, float y) {
        downX = x;
        downY = y;
        float s = 0.01f * h;
        if (confirm != null) {
            pressed = pillAt(confirmPills, x, y);
        } else if (sheet != NO_SHEET) {
            pressed = pillAt(sheetPills, x, y);
        } else if (x >= barRect[0] - s && x <= barRect[2] + s && y >= barRect[1] - s && y <= barRect[3] + s) {
            pressed = pillAt(bar, x, y);
        } else {
            Item it = itemAt(x, y);
            if (it == null) {
                onEmpty = true;
                return;
            }
            grabbed = it;
            wasSelected = selection(it).equals(sel);
            if (!wasSelected) select(it);
            pad.editorHaptic();
            grabDx = it.x - x;
            grabDy = it.y - y;
            if (PAD.equals(sel)) {
                for (int i = 0; i < 4; i++) {
                    Item a = item(TouchLayout.PAD_IDS[i]);
                    padItems[i] = a;
                    padBase[2 * i] = a != null ? a.x : 0f;
                    padBase[2 * i + 1] = a != null ? a.y : 0f;
                }
            }
        }
    }

    private void move(float x, float y) {
        if (grabbed == null) return;
        float dx = x - downX, dy = y - downY;
        if (!dragging) {
            float d = 0.025f * h;
            if (dx * dx + dy * dy < d * d) return;
            dragging = true;
        }
        if (PAD.equals(sel) && isPad(grabbed.id)) {
            for (int i = 0; i < 4; i++) {                        // one delta that keeps every arrow on screen
                Item a = padItems[i];
                if (a == null) continue;
                float r = Math.min(a.r, 0.5f * Math.min(w, h));
                dx = Math.max(r - padBase[2 * i], Math.min(w - r - padBase[2 * i], dx));
                dy = Math.max(r - padBase[2 * i + 1], Math.min(h - r - padBase[2 * i + 1], dy));
            }
            for (int i = 0; i < 4; i++) {
                if (padItems[i] == null) continue;
                padItems[i].x = padBase[2 * i] + dx;
                padItems[i].y = padBase[2 * i + 1] + dy;
            }
        } else {
            float r = Math.min(grabbed.r, 0.5f * Math.min(w, h));
            grabbed.x = Math.max(r, Math.min(w - r, x + grabDx));
            grabbed.y = Math.max(r, Math.min(h - r, y + grabDy));
        }
        overlaps();
    }

    private void up(float x, float y) {
        Pill p = pressed;
        Item it = grabbed;
        boolean drag = dragging, empty = onEmpty;
        endGesture();
        if (p != null) {
            if (inside(p, x, y, 0.01f * h)) act(p);
        } else if (drag) {
            drop(it);
        } else if (it != null) {
            if (wasSelected) cycle(x, y);
        } else if (empty) {
            deselect();
        }
    }

    /** Among the controls whose 1.3 r circle holds the point, the nearest relative to max(r, 0.04 h); the selected
     *  control wins inside its own circle. */
    private Item itemAt(float x, float y) {
        if (sel != null) {
            for (int i = 0; i < items.size(); i++) {
                Item it = items.get(i);
                if (sel.equals(selection(it)) && score(it, x, y) <= 1f) return it;
            }
        }
        Item best = null;
        float bestScore = 1.3f;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float s = score(it, x, y);
            if (s <= bestScore) {
                best = it;
                bestScore = s;
            }
        }
        return best;
    }

    private float score(Item it, float x, float y) {
        float dx = x - it.x, dy = y - it.y;
        return (float) Math.sqrt(dx * dx + dy * dy) / Math.max(it.r, 0.04f * h);
    }

    /** A tap on the selected control where others overlap it selects the next one under the finger. */
    private void cycle(float x, float y) {
        int cur = -1, first = -1, next = -1;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (score(it, x, y) > 1.3f) continue;
            if (selection(it).equals(sel)) {
                if (cur < 0) cur = i;
            } else {
                if (first < 0) first = i;
                if (cur >= 0 && next < 0) next = i;
            }
        }
        int pick = next >= 0 ? next : first;
        if (pick < 0) return;
        select(items.get(pick));
        pad.editorHaptic();
    }

    private void select(Item it) {
        sel = selection(it);
        sizeId = null;
        clearMessages();
        layoutBar();
        texts();
    }

    private void deselect() {
        if (sel == null) return;
        sel = null;
        sizeId = null;
        clearMessages();
        layoutBar();
        texts();
    }

    private Pill pillAt(List<Pill> pills, float x, float y) {
        Pill best = null;
        float bestD = Float.MAX_VALUE, s = 0.01f * h;
        for (int i = 0; i < pills.size(); i++) {
            Pill p = pills.get(i);
            if (p.act == P_TEXT || !inside(p, x, y, s)) continue;
            float dx = Math.max(0f, Math.max(p.l - x, x - p.r)), dy = Math.max(0f, Math.max(p.t - y, y - p.b));
            float d = dx * dx + dy * dy;                         // 0 inside: slack never beats the pill under it
            if (d < bestD) {
                best = p;
                bestD = d;
            }
        }
        return best;
    }

    private static boolean inside(Pill p, float x, float y, float slack) {
        return x >= p.l - slack && x <= p.r + slack && y >= p.t - slack && y <= p.b + slack;
    }

    private void goBack() {
        if (endGesture()) refresh();                             // a drag in progress writes nothing
        if (confirm != null) {
            confirm = null;
        } else if (sheet != NO_SHEET) {
            closeSheet();
        } else if (sel != null) {
            deselect();
        } else if (!changed()) {
            close(null);
        } else {
            ask("Save your changes?", new int[] {P_SAVE, P_DISCARD, P_KEEP},
                    new String[] {"SAVE", "DISCARD", "KEEP EDITING"});
        }
    }

    // what the pills do
    private void act(Pill p) {
        switch (p.act) {
            case P_GRIP:
                top = !top;
                layoutBar();
                break;
            case P_CONTEXT: openContextSheet(); break;
            case P_TIER: setLevel(p.arg); break;
            case P_UNDO: undoOne(); break;
            case P_ADD:
                sheet = ADD;
                buildSheet();
                break;
            case P_PEDALS: cyclePedals(); break;
            case P_RESET: {
                String t = TouchLayout.tierLabel(chain[level]);
                ask("Reset everything set for " + t + "?", new int[] {P_RESET_TIER, P_RESET_ALL, P_KEEP},
                        new String[] {"RESET " + t, "RESET EVERYTHING", "KEEP"});
                break;
            }
            case P_CANCEL:
                if (!changed()) {
                    close(null);
                } else {
                    ask("Discard your changes?", new int[] {P_DISCARD, P_KEEP}, new String[] {"DISCARD", "KEEP EDITING"});
                }
                break;
            case P_DONE:
                if (dirty()) {
                    close(work);
                } else {
                    pad.editorNote("Nothing changed");
                    close(null);
                }
                break;
            case P_SMALLER: size(-10); break;
            case P_BIGGER: size(10); break;
            case P_HIDE: hide(); break;
            case P_COPY: copy(); break;
            case P_RESET_ONE: resetOne(); break;
            case P_DELETE: delete(); break;
            case P_OK: deselect(); break;
            case P_CLASS: pickClass(p.arg); break;
            case P_SCREEN:
                closeSheet();
                open(SCREEN_KEYS[p.arg]);
                break;
            case P_ROLE:
                hiRole = p.arg;
                closeSheet();
                open(sheetKey());
                break;
            case P_SEAT_DOWN:
                hiSeat = Math.max(2, hiSeat - 1);
                buildSheet();
                break;
            case P_SEAT_UP:
                hiSeat = Math.min(8, hiSeat + 1);
                buildSheet();
                break;
            case P_NOW:
                closeSheet();
                open(liveKey);
                break;
            case P_SHOW:
                closeSheet();
                if (hiClass > 0) open(sheetKey());
                break;
            case P_CLOSE: closeSheet(); break;
            case P_ACTION: add(p.arg); break;
            case P_SAVE:
                confirm = null;
                close(work);
                break;
            case P_DISCARD:
                confirm = null;
                close(null);
                break;
            case P_KEEP: confirm = null; break;
            case P_RESET_TIER: {
                confirm = null;
                String t = chain[level], before = work.write();
                work.resetTier(t);
                commit(before);
                say("Reset " + TouchLayout.tierLabel(t), 4000);
                break;
            }
            case P_RESET_ALL: {
                confirm = null;
                String before = work.write();
                work.resetAll();
                commit(before);
                say("Everything reset: every level, the screens, the menus and the pedal choices", 4000);
                break;
            }
            default:
                break;
        }
    }

    /** After an edit: an undo entry when the model changed, and everything shown again. */
    private void commit(String before) {
        sizeId = null;
        if (!work.write().equals(before)) pushUndo(before);
        refresh();
    }

    private void pushUndo(String before) {
        undo.add(before);
        if (undo.size() > UNDO_MAX) undo.remove(0);
    }

    private void undoOne() {
        if (undo.isEmpty()) {
            say("Nothing to undo", 3000);
            return;
        }
        work = TouchLayout.parse(undo.remove(undo.size() - 1));
        sizeId = null;
        refresh();
        say("Undone", 3000);
    }

    private void size(int delta) {
        Item it = find(sel);
        if (it == null) return;
        long now = SystemClock.uptimeMillis();
        boolean same = sel.equals(sizeId) && now - sizeAt < 1000;
        String before = work.write();
        int s = PAD.equals(sel) ? work.padSize(chain, level, delta, padX, padY)
                : work.sizeStep(chain, level, it.id, delta);
        if (!work.write().equals(before)) {
            if (!same) pushUndo(before);
            sizeId = sel;
            sizeAt = now;
        }
        refresh();
        float r = pad.previewRadius(it.fr, s);
        String cap = s >= TouchLayout.SIZE_MAX || r >= 0.25f * h - 0.5f ? " (largest)"
                : s <= TouchLayout.SIZE_MIN || r <= 0.025f * h + 0.5f ? " (smallest)" : "";
        say("Size " + s + " % for " + TouchLayout.tierLabel(chain[level]) + cap, 3000);
    }

    private void hide() {
        if (sel == null) return;
        String tl = TouchLayout.tierLabel(chain[level]), before = work.write();
        if (PAD.equals(sel)) {                                   // the four arrows end up alike
            boolean hidden = work.resolve(chain, level + 1, TouchLayout.PAD_IDS[0]).hide;
            for (String id : TouchLayout.PAD_IDS) {
                if (work.resolve(chain, level + 1, id).hide == hidden) work.toggleHide(chain, level, id);
            }
            commit(before);
            say((hidden ? "Shown for " : "Hidden for ") + tl, 4000);
            return;
        }
        String id = sel;
        int r = work.toggleHide(chain, level, id);
        commit(before);
        if (r == TouchLayout.REFUSED) {
            if (id.equals("more")) say("MORE holds EDIT HUD: move it instead of hiding it", 5000);
            else if (TouchLayout.UNHIDEABLE.contains(id)) say("KEYS opens the keyboard here: it cannot be hidden", 5000);
        } else if (r == TouchLayout.HIDDEN && TouchLayout.NO_OTHER_E.contains(id)) {
            say("Hidden for " + tl + ". Nothing else presses E (MORE has no E): SHOW it here to get it back.", 6000);
        } else {
            say((r == TouchLayout.HIDDEN ? "Hidden for " : "Shown for ") + tl, 4000);
        }
    }

    private void copy() {
        if (PAD.equals(sel)) {
            say("The arrow pad cannot be copied", 4000);
            return;
        }
        Item it = find(sel);
        if (it == null) return;
        String t = chain[level];
        float[][] c = circles();
        float[] spot = TouchLayout.copySpot(it.x / w, it.y / h, it.r, c[0], c[1], c[2], w, h, barRect);
        String before = work.write();
        // an added button's copy is one more button of its action
        String id = it.kind == ADDED ? work.addAction(t, action(it.id), spot[0] / w, spot[1] / h)
                : work.addCopy(t, it.id, spot[0] / w, spot[1] / h);
        if (id == null) {
            say("No more copies: at most 8 of one control, 32 copies and added buttons in all", 5000);
            return;
        }
        sel = id;
        commit(before);
        say("Copy of " + it.label + " for " + TouchLayout.tierLabel(t) + ": it does what " + it.label
                + " does and shows when it shows", 5000);
    }

    private static String action(String addedId) { return addedId.substring(1, addedId.indexOf('#')); }

    private void add(int cl) {
        closeSheet();
        String a = TouchLayout.cellName(cl);
        if (a == null) return;
        String t = chain[level];
        float[][] c = circles();
        float[] spot = TouchLayout.freeSpot(c[0], c[1], c[2], pad.previewRadius(0.055f, 100), w, h, barRect);
        String before = work.write();
        String id = work.addAction(t, a, spot[0] / w, spot[1] / h);
        if (id == null) {
            say("No more buttons: at most 32 copies and added buttons in all", 5000);
            return;
        }
        sel = id;
        commit(before);
        say(TouchLayout.actionLabel(a) + " added for " + TouchLayout.tierLabel(t) + "; it shows where MORE offers it",
                5000);
    }

    private void delete() {
        Item it = find(sel);
        if (it == null) return;
        TouchLayout.Def d = it.kind == BUILT_IN ? null : work.def(it.id);
        if (d == null) {
            say("Only copies and added buttons can be deleted: HIDE it instead", 4000);
            return;
        }
        if (!d.tier.equals(chain[level])) {
            say("Made for " + TouchLayout.tierLabel(d.tier) + ": delete it there, or HIDE it here", 5000);
            return;
        }
        String before = work.write();
        work.delete(it.id);
        sel = null;
        commit(before);
        say("Deleted", 3000);
    }

    private void resetOne() {
        if (sel == null) return;
        String t = chain[level], before = work.write();
        if (PAD.equals(sel)) {
            for (String id : TouchLayout.PAD_IDS) work.resetControl(t, id);
        } else {
            work.resetControl(t, sel);
        }
        commit(before);
        say("Reset for " + TouchLayout.tierLabel(t), 3000);
    }

    /** The selected level's own pedal option: -1 (AUTO), 0 or 1. */
    private int ownPedals() { return work.pedals(new String[] {chain[level]}, 1); }

    private void cyclePedals() {
        String t = chain[level];
        int own = ownPedals(), next = own < 0 ? 1 : own == 1 ? 0 : -1;   // AUTO, ON, OFF
        String before = work.write();
        work.setPedals(t, next);
        commit(before);
        say("Pedals " + (next < 0 ? "AUTO" : next == 1 ? "ON" : "OFF") + " for " + TouchLayout.tierLabel(t), 4000);
    }

    private String pedalLabel() {
        int own = ownPedals();
        if (own >= 0) return own == 1 ? "PEDALS: ON" : "PEDALS: OFF";
        int up = work.pedals(chain, level);
        boolean on = up >= 0 ? up == 1 : pad.pedalDefault(sample.sit);
        return on ? "PEDALS: AUTO (ON)" : "PEDALS: AUTO (OFF)";
    }

    /** A copy or added button at its home level can go. */
    private boolean deletable() {
        Item it = find(sel);
        TouchLayout.Def d = it == null || it.kind == BUILT_IN ? null : work.def(it.id);
        return d != null && d.tier.equals(chain[level]);
    }

    /** The finger let go of a dragged control: TouchLayout decides where it stays. */
    private void drop(Item it) {
        if (it == null) return;
        String t = chain[level], before = work.write();
        int res;
        if (PAD.equals(sel) && isPad(it.id)) {
            float dx = 0f, dy = 0f;
            for (int i = 0; i < 4; i++) {
                if (padItems[i] == null) continue;
                dx = padItems[i].x - padBase[2 * i];
                dy = padItems[i].y - padBase[2 * i + 1];
                break;
            }
            res = work.padMove(chain, level, dx / w, dy / h, padX, padY, w, h);
        } else {
            res = work.moveTo(chain, level, it.id, it.x / w, it.y / h, it.defX, it.defY, w, h);
        }
        commit(before);
        if (res == TouchLayout.REFUSED) {                        // the item goes back: it has no place at this level
            say("It cannot move for " + TouchLayout.tierLabel(t), 4000);
            return;
        }
        pad.editorHaptic();
        say((res == TouchLayout.SNAPPED ? "Back to its place for " : "Moved for ") + TouchLayout.tierLabel(t)
                + warning(), 5000);
    }

    /** The first thing wrong with where the selection is now, after a dot, or "". */
    private String warning() {
        String found = "";
        int best = 99;
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (!selection(it).equals(sel)) continue;
            for (int j = 0; j < items.size() && best > 0; j++) {
                Item o = items.get(j);
                if (!selection(o).equals(sel) && meets(it, o)) {
                    found = "overlaps " + o.label;
                    best = 0;
                }
            }
            int k = 1;
            for (String wn : WARNINGS) {
                if (k >= best) break;
                if (warns(it, k)) {
                    found = wn;
                    best = k;
                }
                k++;
            }
        }
        return best < 99 ? DOT + found : "";
    }

    private static final String[] WARNINGS = {"blocks the move stick under it", "hidden while MORE is open",
            "covers the minimap tap", "blocks the game's screen under it", "near the edge"};

    /** Warning k (1-5 of WARNINGS) applies to the control; the stick, MORE and minimap ones only to a moved, resized,
     *  copied or added control. */
    private boolean warns(Item it, int k) {
        float x = it.x, y = it.y;
        boolean playing = play();
        switch (k) {
            case 1: return it.custom && playing && pv.stick && x < 0.45f * w && y > 0.20f * h;
            case 2: return it.custom && playing && underDrawer(x, y);
            case 3: return it.custom && playing && x >= 0.80f * w && y <= 0.38f * h;
            case 4: {
                float gw = 4f / 3f * h;
                return !playing && x + it.r > (w - gw) / 2f && x - it.r < (w + gw) / 2f;
            }
            default: return x - it.r < 0.06f * w || x + it.r > 0.94f * w;
        }
    }

    /** FpsPad's underDrawer: under the open MORE panel, or in the left zone its touches close it from. */
    private boolean underDrawer(float x, float y) {
        return (x >= 0.045f * w && x <= 0.435f * w && y >= 0.185f * h && y <= 0.925f * h)
                || (x < 0.45f * w && y > 0.20f * h);
    }

    // the sheets and the confirm bar
    private void openContextSheet() {
        sheet = CONTEXT;
        String[] p = sample.key.split("\\.");
        int cls = TouchLayout.PLAY.equals(TouchLayout.domain(sample.key)) ? indexOf(TouchLayout.CLASSES, p[0]) : -1;
        hiClass = Math.max(0, cls);
        hiRole = liveInfantryRole();
        hiSeat = 2;
        if (hiClass > 0 && p.length > 1) {
            int r = indexOf(hiClass <= C_DEAD ? TouchLayout.INFANTRY_ROLES : TouchLayout.SEAT_ROLES, p[1]);
            if (r > 0) hiRole = r;
            if (p.length > 2) hiSeat = Math.max(2, Math.min(8, number(p[2])));
        } else if (hiClass > C_DEAD) {
            hiRole = 1;
        }
        buildSheet();
    }

    private int liveInfantryRole() {
        int roles = pad.liveRoleBits();
        return (roles >>> 11 & 1) != 0 ? 3 : (roles >>> 12 & 1) != 0 ? 2 : 1;
    }

    /** A class tapped on the context sheet: the emplacement shows at once, the others offer their roles. */
    private void pickClass(int cls) {
        if (cls == C_GUN) {
            closeSheet();
            open(TouchLayout.CLASSES[C_GUN]);
            return;
        }
        hiClass = cls;
        hiRole = cls <= C_DEAD ? liveInfantryRole() : 1;
        hiSeat = 2;
        buildSheet();
    }

    private String sheetKey() {
        String c = TouchLayout.CLASSES[hiClass];
        if (hiClass == C_GUN) return c;
        if (hiClass <= C_DEAD) return c + "." + TouchLayout.INFANTRY_ROLES[hiRole];
        return hiRole <= 1 ? c + ".driver" : c + "." + TouchLayout.SEAT_ROLES[hiRole] + "." + hiSeat;
    }

    private void closeSheet() {
        sheet = NO_SHEET;
        sheetPills.clear();
    }

    private void buildSheet() {
        sheetPills.clear();
        if (sheet == CONTEXT) {
            float[] colX = {0.13f, 0.33f, 0.53f, 0.73f}, rowY = {0.20f, 0.30f, 0.40f, 0.50f, 0.60f};
            int[][] grid = {{1, 2, 3, 4, 5}, {6, 7, 8, 9, 10}, {11, 12, 13, 14}};
            for (int col = 0; col < grid.length; col++) {
                for (int row = 0; row < grid[col].length; row++) {
                    int cls = grid[col][row];
                    String label = TouchLayout.tierLabel(TouchLayout.CLASSES[cls]);
                    Pill p = sheetPill(P_CLASS, cls, label, colX[col], rowY[row], 0.18f);
                    p.gold = cls == hiClass;
                    p.dot = work.touches(TouchLayout.CLASSES[cls]);
                }
            }
            for (int i = 0; i < SCREEN_KEYS.length; i++) {
                Pill p = sheetPill(P_SCREEN, i, TouchLayout.tierLabel(SCREEN_KEYS[i]), colX[3], rowY[i], 0.18f);
                p.gold = hiClass == 0 && SCREEN_KEYS[i].equals(sample.key);
                p.dot = work.touches(SCREEN_KEYS[i]);
            }
            if (hiClass > 0 && hiClass != C_GUN) {
                boolean soldier = hiClass <= C_DEAD;
                String[] roles = soldier ? TouchLayout.INFANTRY_ROLES : TouchLayout.SEAT_ROLES;
                for (int r = 1; r <= 3; r++) {
                    String label = TouchLayout.tierLabel(TouchLayout.CLASSES[hiClass] + "." + roles[r]);
                    sheetPill(P_ROLE, r, label, colX[r - 1], 0.74f, 0.18f).gold = r == hiRole;
                }
                if (!soldier) {                                  // the seat of a GUNNER or PASSENGER tapped next
                    sheetPill(P_SEAT_DOWN, 0, PREV, 0.66f, 0.74f, 0.05f);
                    sheetPill(P_TEXT, 0, "SEAT " + hiSeat, 0.73f, 0.74f, 0.08f);
                    sheetPill(P_SEAT_UP, 0, NEXT, 0.80f, 0.74f, 0.05f);
                }
            }
            sheetPill(P_NOW, 0, nowText, 0.20f, 0.87f, 0.30f);
            sheetPill(P_SHOW, 0, "SHOW", 0.66f, 0.87f, 0.14f).dim = hiClass == 0;
            sheetPill(P_CLOSE, 0, "CLOSE", 0.85f, 0.87f, 0.14f);
        } else if (sheet == ADD) {
            // the 23 MORE actions in CELL_NAMES order, then SLOT 1-8 and SEAT 1-8
            for (int i = 0; i < 39; i++) {
                int cl = i < 23 ? i + 1 : i < 31 ? TouchLayout.CELL_SLOT + i - 22 : TouchLayout.CELL_SEAT + i - 31;
                String label = TouchLayout.actionLabel(TouchLayout.cellName(cl));
                Pill p = sheetPill(P_ACTION, cl, label, 0.12f + 0.152f * (i % 6), 0.17f + 0.105f * (i / 6), 0.14f);
                p.dim = !pv.cellShown[cl];                       // MORE does not offer it here; it can still be added
            }
            sheetPill(P_CLOSE, 0, "CLOSE", 0.85f, 0.90f, 0.14f);
        }
    }

    /** A sheet pill centred at (cx, cy) with width pw, fractions; 0.085 h high. */
    private Pill sheetPill(int act, int arg, String label, float cx, float cy, float pw) {
        Pill p = new Pill();
        p.act = act;
        p.arg = arg;
        p.label = label;
        p.l = (cx - pw / 2f) * w;
        p.r = (cx + pw / 2f) * w;
        p.t = (cy - 0.0425f) * h;
        p.b = (cy + 0.0425f) * h;
        sheetPills.add(p);
        return p;
    }

    private void ask(String question, int[] acts, String[] labels) {
        confirm = question;
        confirmActs = acts;
        confirmLabels = labels;
        layoutConfirm();
    }

    private void layoutConfirm() {
        confirmPills.clear();
        int n = confirmActs.length;
        float pw = n == 2 ? 0.16f : 0.14f;                       // three of 0.16 w would overlap at 0.15 w apart
        for (int i = 0; i < n; i++) {
            float cx = n == 2 ? 0.40f + 0.20f * i : 0.35f + 0.15f * i;
            Pill p = new Pill();
            p.act = confirmActs[i];
            p.label = confirmLabels[i];
            p.l = (cx - pw / 2f) * w;
            p.r = (cx + pw / 2f) * w;
            p.t = (0.54f - 0.0425f) * h;
            p.b = (0.54f + 0.0425f) * h;
            confirmPills.add(p);
        }
    }

    // the toolbar and the texts
    private void layoutBar() {
        barRect = TouchLayout.toolbarRect(top, w, h);
        bar.clear();
        List<Pill> row = new ArrayList<>();
        barPill(row, P_GRIP, 0, GRIP, 1f);
        barPill(row, P_CONTEXT, 0, contextLabel(sample.key) + (sample.key.equals(liveKey) ? " (NOW)" : "") + OPEN, 3f);
        for (int i = 0; i < chain.length; i++) {
            barPill(row, P_TIER, i, TouchLayout.tierLabel(chain[i]), 1.4f).gold = i == level;
        }
        spread(row, barRect[1] + 0.007f * h);
        if (sel == null) {
            barPill(row, P_UNDO, 0, "UNDO", 1.4f).dim = undo.isEmpty();
            if (play()) barPill(row, P_ADD, 0, "+ ADD", 1.4f);
            if (TouchLayout.drivable(sample.sit)) barPill(row, P_PEDALS, 0, pedalLabel(), 2.2f).gold = ownPedals() >= 0;
            barPill(row, P_RESET, 0, "RESET", 1.5f);
            barPill(row, P_CANCEL, 0, "CANCEL", 1.6f);
            barPill(row, P_DONE, 0, "DONE", 1.4f);
        } else {
            Item it = find(sel);
            barPill(row, P_SMALLER, 0, MINUS, 1f);
            barPill(row, P_BIGGER, 0, "+", 1f);
            barPill(row, P_HIDE, 0, it != null && it.hidden ? "SHOW" : "HIDE", 1.5f);
            barPill(row, P_COPY, 0, "COPY", 1.5f).dim = PAD.equals(sel);
            barPill(row, P_RESET_ONE, 0, "RESET", 1.5f);
            barPill(row, P_DELETE, 0, "DELETE", 1.7f).dim = !deletable();
            barPill(row, P_OK, 0, "OK", 1.2f);
        }
        spread(row, barRect[1] + 0.093f * h);
    }

    private static Pill barPill(List<Pill> row, int act, int arg, String label, float weight) {
        Pill p = new Pill();
        p.act = act;
        p.arg = arg;
        p.label = label;
        p.weight = weight;
        row.add(p);
        return p;
    }

    /** One toolbar row of 0.08 h at y: the pills share the width by weight, 0.004 w apart. */
    private void spread(List<Pill> row, float y) {
        float gap = 0.004f * w, x = barRect[0] + gap, total = 0f;
        for (Pill p : row) total += p.weight;
        float unit = (barRect[2] - barRect[0] - gap * (row.size() + 1)) / Math.max(1f, total);
        for (Pill p : row) {
            p.l = x;
            p.r = x + unit * p.weight;
            p.t = y;
            p.b = y + 0.08f * h;
            x = p.r + gap;
            bar.add(p);
        }
        row.clear();
    }

    private void texts() {
        tierText = tierText(chain[level]);
        selText = sel == null ? null : selectionText();
        nowText = "NOW: " + contextLabel(liveKey);
    }

    /** The context pill's text: the class, then the role and the seat (a screen or the menus: their level's label). */
    private static String contextLabel(String key) {
        if (!TouchLayout.PLAY.equals(TouchLayout.domain(key))) return TouchLayout.tierLabel(key);
        String[] p = key.split("\\.");
        String s = TouchLayout.tierLabel(p[0]);
        if (p.length > 1) s += DOT + TouchLayout.tierLabel(p[0] + "." + p[1]);
        if (p.length > 2) s += " " + p[2];
        return s;
    }

    /** What an edit at the level reaches. */
    private static String tierText(String t) {
        switch (t) {
            case "all":
                return "Changes apply everywhere: on foot and in every vehicle and seat"
                        + " (a more specific level still wins)";
            case "menu": return "Changes apply to the menus";
            case "screen": return "Changes apply to every in-game screen";
            case "screen.spawn": return "Changes apply to the SPAWN / SQUAD screens";
            case "screen.cmdr": return "Changes apply to the COMMANDER SCREEN";
            case "screen.other": return "Changes apply to the OTHER SCREENS";
            default: break;
        }
        String[] p = t.split("\\.");
        int cls = indexOf(TouchLayout.CLASSES, p[0]);
        String c = TouchLayout.tierLabel(p[0]);
        if (p.length == 1) {
            if (cls == C_GUN) return "Changes apply to EMPLACEMENTS";
            return cls <= C_DEAD ? "Changes apply " + c + ", every role" : "Changes apply to every " + c + " seat";
        }
        String role = TouchLayout.tierLabel(p[0] + "." + p[1]);
        if (cls <= C_DEAD) return "Changes apply " + c + " as " + role;
        if (p.length == 2 && p[1].equals("driver")) return "Changes apply to the " + c + " " + role;
        if (p.length == 2) return "Changes apply to " + c + " " + role + " seats";
        return "Changes apply to " + c + " " + role + " seat " + p[2] + " only";
    }

    /** The selection's text: its label, its caption, its size, where its place comes from, hidden or shown. */
    private String selectionText() {
        Item it = find(sel);
        if (it == null) return null;
        boolean group = PAD.equals(sel);
        String id = group ? TouchLayout.PAD_IDS[0] : it.id, t = chain[level];
        TouchLayout.Look l = work.resolve(chain, level + 1, id);
        String hidden = !l.hide ? "shown"
                : t.equals(l.hideTier) ? "hidden here" : "hidden by " + TouchLayout.tierLabel(l.hideTier);
        return (group ? "ARROWS" : it.label) + DASH + TouchLayout.caption(id) + DOT + l.size + " %" + DOT + "place: "
                + (l.placeTier != null ? TouchLayout.tierLabel(l.placeTier) : "default") + DOT + hidden
                + (work.setsDeeper(chain, level + 1, id) ? DOT + "a deeper level changes it" : "");
    }

    // the info line's messages
    private void say(String m, long ms) {
        clearMessages();
        msg = m;
        msgUntil = SystemClock.uptimeMillis() + ms;
    }

    private void queue(String m, long ms) {
        if (msg == null) {
            msg = m;
            msgUntil = SystemClock.uptimeMillis() + ms;
        } else {
            msgs.add(m);
            msgMs.add(ms);
        }
    }

    private void clearMessages() {
        msg = null;
        msgs.clear();
        msgMs.clear();
    }

    /** The message timed out: the next one, if any; true when the line changed. */
    private boolean tick(long now) {
        if (msg == null || now < msgUntil) return false;
        if (msgs.isEmpty()) {
            msg = null;
        } else {
            msg = msgs.remove(0);
            msgUntil = now + msgMs.remove(0);
        }
        return true;
    }

    // drawing: scrim, zones, previews, markers, toolbar and info line, sheet, confirm bar
    private void paint(Canvas c) {
        tick(SystemClock.uptimeMillis());
        fill.setColor(Color.argb(110, 0, 0, 0));
        c.drawRect(0f, 0f, w, h, fill);
        zones(c);
        drawItems(c);
        drawBar(c);
        if (sheet != NO_SHEET) drawSheet(c);
        if (confirm != null) drawConfirm(c);
    }

    private void zones(Canvas c) {
        fill.setColor(Color.argb(40, 120, 200, 255));
        int caption = Color.argb(160, 120, 200, 255);
        float size = 0.026f * h;
        if (!play()) {
            // BF2's centred 4:3 screen: a tap there that no control takes goes to the game
            float gw = 4f / 3f * h, l = Math.max(0f, (w - gw) / 2f), r = Math.min(w, (w + gw) / 2f);
            c.drawRect(l, 0f, r, h, fill);
            fit(c, "GAME SCREEN: taps here go to the game unless a control is there", 0.5f * w, 0.5f * h,
                    r - l - 0.04f * h, size, caption);
        } else if (dragging) {
            if (pv.stick) {
                c.drawRect(0f, 0.20f * h, 0.45f * w, h, fill);
                fit(c, "MOVE STICK", 0.225f * w, 0.96f * h, 0.4f * w, size, caption);
            }
            c.drawRect(0.80f * w, 0f, w, 0.38f * h, fill);
            fit(c, "MINIMAP", 0.90f * w, 0.19f * h, 0.18f * w, size, caption);
            c.drawRect(0.045f * w, 0.185f * h, 0.435f * w, 0.925f * h, fill);
            fit(c, "MORE PANEL", 0.24f * w, 0.215f * h, 0.36f * w, size, caption);
            c.drawRect(0f, 0f, 0.06f * w, h, fill);
            c.drawRect(0.94f * w, 0f, w, h, fill);
        }
        if (cutout.isEmpty()) return;
        stroke.setColor(Color.argb(150, 120, 200, 255));
        for (int i = 0; i < cutout.size(); i++) {
            Rect r = cutout.get(i);
            hatch(c, r.left, r.top, r.right, r.bottom);
            hatch(c, w - r.right, h - r.bottom, w - r.left, h - r.top);
        }
    }

    private void hatch(Canvas c, float l, float t, float r, float b) {
        if (r <= l || b <= t) return;
        float step = Math.max(4f, 0.02f * h), span = b - t;
        c.save();
        c.clipRect(l, t, r, b);
        for (float x = l - span; x < r; x += step) c.drawLine(x, b, x + span, t, stroke);
        c.restore();
        rect.set(l, t, r, b);
        c.drawRect(rect, stroke);
    }

    private void drawItems(Canvas c) {
        int gold = Color.argb(220, 255, 210, 100), light = Color.argb(220, 255, 230, 160);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            float x = it.x, y = it.y, r = it.r, m = 0.72f * r, d = Math.max(0.009f * h, 0.13f * r);
            pad.drawPreviewButton(c, x, y, r, it.label, it.hidden ? 35 : it.here ? 100 : 45);
            if (it.hidden) {                                     // a dashed ring and a line through the label
                dashed.setColor(Color.argb(200, 200, 160, 64));
                c.drawCircle(x, y, r, dashed);
                stroke.setColor(light);
                c.drawLine(x - 0.6f * r, y, x + 0.6f * r, y, stroke);
            }
            if (!it.here) fit(c, "not here", x, y + r + 0.025f * h, Math.max(2.4f * r, 0.08f * w), 0.024f * h, light);
            fill.setColor(gold);
            if (it.kind == COPY) {
                c.drawRect(x - m - d, y - m - d, x - m + d, y - m + d, fill);
            } else if (it.kind == ADDED) {
                fit(c, "+", x - m, y - m, 4f * d, 4f * d, gold);
            }
            if (it.gold) c.drawCircle(x + m, y - m, d, fill);   // the selected level sets it
            if (it.deeper) {                                     // a deeper level changes it
                stroke.setColor(gold);
                c.drawCircle(x + m, y + m, d, stroke);
            }
            if (it.overlap) {
                stroke.setColor(Color.argb(200, 230, 60, 50));
                c.drawCircle(x, y, 1.3f * r, stroke);
            }
        }
        if (sel == null) return;
        dashed.setColor(gold);
        for (int i = 0; i < items.size(); i++) {
            Item it = items.get(i);
            if (sel.equals(selection(it))) c.drawCircle(it.x, it.y, 1.3f * it.r, dashed);
        }
    }

    private void drawBar(Canvas c) {
        int k = dragging ? 15 : 100;                             // see-through while a control is dragged
        rect.set(barRect[0], barRect[1], barRect[2], barRect[3]);
        fill.setColor(Color.argb(200 * k / 100, 10, 12, 10));
        c.drawRoundRect(rect, 0.02f * h, 0.02f * h, fill);
        for (int i = 0; i < bar.size(); i++) drawPill(c, bar.get(i), k);
        float t = top ? barRect[3] : barRect[1] - 0.045f * h;
        rect.set(barRect[0], t, barRect[2], t + 0.045f * h);
        fill.setColor(Color.argb(170 * k / 100, 10, 12, 10));
        c.drawRoundRect(rect, 0.01f * h, 0.01f * h, fill);
        String info = msg != null ? msg : selText != null ? selText : tierText;
        fit(c, info, 0.5f * (barRect[0] + barRect[2]), t + 0.0225f * h, barRect[2] - barRect[0] - 0.02f * h, 0.03f * h,
                Color.argb(240 * k / 100, 255, 230, 160));
    }

    private void drawPill(Canvas c, Pill p, int k) {
        if (p.dim) k = k * 45 / 100;
        if (p.act != P_TEXT) {
            float rr = 0.5f * (p.b - p.t);
            rect.set(p.l, p.t, p.r, p.b);
            fill.setColor(p.gold ? Color.argb(200 * k / 100, 200, 160, 64) : Color.argb(150 * k / 100, 30, 30, 30));
            c.drawRoundRect(rect, rr, rr, fill);
            stroke.setColor(Color.argb(200 * k / 100, 200, 160, 64));
            c.drawRoundRect(rect, rr, rr, stroke);
        }
        fit(c, p.label, 0.5f * (p.l + p.r), 0.5f * (p.t + p.b), p.r - p.l - 0.03f * h, 0.032f * h,
                p.gold ? Color.argb(255 * k / 100, 30, 24, 10) : Color.argb(255 * k / 100, 255, 230, 160));
        if (p.dot) {                                             // something is set for this class or screen
            fill.setColor(Color.argb(230 * k / 100, 255, 210, 100));
            c.drawCircle(p.r - 0.022f * h, p.t + 0.022f * h, 0.01f * h, fill);
        }
    }

    private void drawSheet(Canvas c) {
        rect.set(0.03f * w, 0.04f * h, 0.97f * w, 0.96f * h);
        fill.setColor(Color.argb(225, 10, 12, 10));
        c.drawRoundRect(rect, 0.02f * h, 0.02f * h, fill);
        int title = Color.argb(240, 255, 230, 160), head = Color.argb(170, 255, 230, 160);
        if (sheet == CONTEXT) {
            fit(c, "PREVIEW AND EDIT", 0.5f * w, 0.09f * h, 0.9f * w, 0.04f * h, title);
            fit(c, "SOLDIER", 0.13f * w, 0.14f * h, 0.18f * w, 0.03f * h, head);
            fit(c, "VEHICLES", 0.33f * w, 0.14f * h, 0.18f * w, 0.03f * h, head);
            fit(c, "SCREENS", 0.73f * w, 0.14f * h, 0.18f * w, 0.03f * h, head);
        } else {
            fit(c, "ADD A BUTTON (it shows where MORE offers it)", 0.5f * w, 0.09f * h, 0.9f * w, 0.04f * h, title);
        }
        for (int i = 0; i < sheetPills.size(); i++) drawPill(c, sheetPills.get(i), 100);
    }

    private void drawConfirm(Canvas c) {
        rect.set(0.25f * w, 0.40f * h, 0.75f * w, 0.60f * h);
        fill.setColor(Color.argb(235, 10, 12, 10));
        c.drawRoundRect(rect, 0.02f * h, 0.02f * h, fill);
        stroke.setColor(Color.argb(200, 200, 160, 64));
        c.drawRoundRect(rect, 0.02f * h, 0.02f * h, stroke);
        fit(c, confirm, 0.5f * w, 0.45f * h, 0.48f * w, 0.034f * h, Color.argb(240, 255, 230, 160));
        for (int i = 0; i < confirmPills.size(); i++) drawPill(c, confirmPills.get(i), 100);
    }

    /** Centred text at most maxWidth wide (shrunk to fit). */
    private void fit(Canvas c, String s, float x, float y, float maxWidth, float size, int color) {
        if (s == null || s.isEmpty() || maxWidth <= 0f) return;
        text.setTextSize(size);
        float width = text.measureText(s);
        if (width > maxWidth) {
            size *= maxWidth / width;
            text.setTextSize(size);
        }
        text.setColor(color);
        c.drawText(s, x, y + size * 0.35f, text);
    }

    private static int indexOf(String[] a, String s) {
        for (int i = 0; i < a.length; i++) if (a[i].equals(s)) return i;
        return -1;
    }

    /** The number of one or two digits, else 0. */
    private static int number(String s) {
        if (s.isEmpty() || s.length() > 2) return 0;
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) < '0' || s.charAt(i) > '9') return 0;
        return Integer.parseInt(s);
    }
}
