package io.github.sami16kazah.openbf2;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Toast;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * First-start screen. The game data is not part of the APK: the player picks the folder of their own
 * installed Battlefield 2 (version 1.50, the one holding "mods" and "python") and the parts the engine
 * reads are copied to Android/data/io.github.sami16kazah.openbf2/files/game. The Windows programs
 * (*.exe, *.dll) are not needed and are skipped.
 */
public class SetupActivity extends Activity {
    private static final int PICK_FOLDER = 1;
    private static final int PICK_MAPS = 2, PICK_MOD_FOLDER = 3, PICK_MOD_FILE = 4, PICK_ONLINE_MAPS = 5;
    private static final String MODS_LABEL = "Add mods (a mod's folder, a folder of mods, or a mod's .zip / self-extracting .exe)";
    private static final String MAPS_LABEL = "Add maps (a folder of map folders, e.g. a 64-player singleplayer pack)";
    /** What OpenBF2 reads from an installation: folders, then single files (optional ones may be missing). */
    private static final String[] NEEDED_DIRS = {"mods", "python"};
    private static final String[] OPTIONAL_DIRS = {"Settings"};
    private static final String[] NEEDED_FILES = {"pylib-2.3.4.zip"};
    private static final String[] OPTIONAL_FILES = {"00000000.256"};
    private TextView status;
    private Button pick;
    private File game;
    /** The launcher's buttons, disabled while maps are updated or added. */
    private Button playButton, againButton, mapsButton, modsButton, onlineMapsButton;
    private CheckBox voiceBox;
    private TouchSettings voiceSettings;
    private static final int MIC_REQUEST = 11;

    private boolean micAllowed() {
        return checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Without the microphone the voice buttons would send silence: a refusal turns the setting off again. */
    @Override
    public void onRequestPermissionsResult(int req, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(req, permissions, results);
        if (req != MIC_REQUEST || voiceBox == null) return;
        boolean granted = results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (!granted) {
            voiceBox.setChecked(false);
            if (voiceSettings != null) voiceSettings.voice = false;
            Toast.makeText(this, "Voice chat needs the microphone permission (Android settings > Apps > OpenBF2 > "
                    + "Permissions).", Toast.LENGTH_LONG).show();
        }
    }
    /** Where and under which label a copy reports its progress (the setup text, or the Add maps button). */
    private volatile TextView copyView;
    private volatile String copyLabel = "Copying game files...";

    static File gameDir(Activity a) {
        return new File(a.getExternalFilesDir(null), "game");
    }

    /** A crash in the last game's log, or Android ending the game process for memory; null when it ended well. */
    private String lastRunProblem(File log) {
        String found = null;
        if (log.isFile()) {
            try (java.io.RandomAccessFile f = new java.io.RandomAccessFile(log, "r")) {
                long from = Math.max(0, f.length() - 64 * 1024);
                f.seek(from);
                byte[] tail = new byte[(int) (f.length() - from)];
                f.readFully(tail);
                for (String line : new String(tail, java.nio.charset.StandardCharsets.UTF_8).split("\n"))
                    if (line.startsWith("[crash] signal")) found = line.trim();
            } catch (Exception ignored) {
            }
        }
        if (found == null && android.os.Build.VERSION.SDK_INT >= 30) {
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                for (android.app.ApplicationExitInfo e : am.getHistoricalProcessExitReasons(null, 0, 5)) {
                    if (e.getProcessName() == null || !e.getProcessName().endsWith(":game")) continue;
                    if (e.getReason() == android.app.ApplicationExitInfo.REASON_LOW_MEMORY)
                        found = "Android ended it for low memory (try a lower graphics setting)";
                    break;   // the newest game process only
                }
            } catch (Exception ignored) {
            }
        }
        return found;
    }

    /** The phone for the log: maker and model, SoC, CPU ABI and cores (bug reports from other phones). */
    static String deviceSummary() {
        String soc = android.os.Build.HARDWARE;
        if (android.os.Build.VERSION.SDK_INT >= 31)
            soc = android.os.Build.SOC_MANUFACTURER + " " + android.os.Build.SOC_MODEL + " (" + android.os.Build.HARDWARE + ")";
        return android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + ", SoC " + soc + ", ABI "
                + android.os.Build.SUPPORTED_ABIS[0] + ", " + Runtime.getRuntime().availableProcessors() + " cores";
    }

    /** The build (date and commit, from tools/build_apk.sh): which APK a log came from. */
    static String buildName(Activity a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        game = gameDir(this);
        if (hasGame(game)) {
            launcher();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setPadding(48, 48, 48, 48);
        root.setBackgroundColor(Color.rgb(20, 24, 20));

        TextView title = new TextView(this);
        title.setText("OpenBF2");
        title.setTextSize(26);
        title.setTextColor(Color.rgb(200, 160, 64));
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setText("Open-source engine for Battlefield 2.\n"
                + "The game data is not included in this app.\n\n"
                + "Copy the folder of your own installed Battlefield 2 (1.50, the one that contains "
                + "\"mods\" and \"python\") to the phone, then choose it below. About 4 GB are copied "
                + "into the app; the Windows .exe/.dll files are skipped.\n\n"
                + "Alternatively copy mods, python, Settings and pylib-2.3.4.zip over USB to:\n"
                + game.getAbsolutePath());
        status.setTextSize(15);
        status.setTextColor(Color.LTGRAY);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, 32, 0, 32);
        root.addView(status);
        copyView = status;

        pick = new Button(this);
        pick.setText("Choose Battlefield 2 folder");
        pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER));
        root.addView(pick);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(20, 24, 20));
        scroll.addView(root);
        setContentView(scroll);
    }

    /** Everything needed present and no copy left half done (".copying" is removed when a copy ends). */
    static boolean hasGame(File dir) {
        for (String n : NEEDED_DIRS) if (!new File(dir, n).isDirectory()) return false;
        for (String n : NEEDED_FILES) if (!new File(dir, n).isFile()) return false;
        return new File(dir, "mods/bf2").isDirectory() && !new File(dir, ".copying").exists();
    }

    /** The game runs in its own process (":game"); this launcher stays behind it. When the game quits, the
     *  launcher is back, unless the engine asked for a restart (GameActivity.restartFile): then the game starts
     *  again at once with the restart's command line. */
    private void startGame() {
        startActivity(new Intent(this, GameActivity.class));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (GameActivity.restartPending(this) && hasGame(gameDir(this))) startGame();
    }

    // ---- launcher: bots and weapons for the games the phone hosts (singleplayer, co-op, LAN) --------
    private static final String[][] BOTS = {
        // label, min, max. 254: bot player ids count down from 255 and the player id range is 0-255, so a 255th
        // bot beside the player would get id -1 (GameServer::createPlayer). Past 63 goes beyond the original
        // game's 64 players; 254 ran on the PC build (Gulf of Oman 16, 128 against 126).
        {"Number of bots (more than 63 is past the original game's 64 players and needs a fast phone)", "0", "254"},
        {"Bot skill (%)", "0", "100"},
    };

    private void launcher() {
        // copies placed over USB get every map size too, and an update repairs older bot layers: in the
        // background (it rewrites level archives), with Play waiting for it
        final boolean mapsPending = !MapSizes.done(game);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(64, 32, 64, 32);
        root.setBackgroundColor(Color.rgb(20, 24, 20));
        TextView title = new TextView(this);
        title.setText("OpenBF2");
        title.setTextSize(26);
        title.setTextColor(Color.rgb(200, 160, 64));
        title.setGravity(Gravity.CENTER);
        root.addView(title);
        TextView build = new TextView(this);
        build.setText("build " + buildName(this));
        build.setTextColor(Color.GRAY);
        build.setGravity(Gravity.CENTER);
        root.addView(build);
        TextView hint = new TextView(this);
        hint.setText("Bots fight in Singleplayer and in Multiplayer > Create Game (LAN or internet) with game "
                + "mode Co-op, at 16, 32 or 64 players on every map. Many bots slow the phone down.");
        hint.setTextColor(Color.LTGRAY);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, 16, 0, 24);
        root.addView(hint);
        final int[] values = BotSettings.current(game, 15, 50);
        for (int i = 0; i < BOTS.length; i++) {
            final int index = i;
            final int min = Integer.parseInt(BOTS[i][1]), max = Integer.parseInt(BOTS[i][2]);
            values[i] = Math.max(min, Math.min(max, values[i]));
            final TextView label = new TextView(this);
            label.setTextColor(Color.WHITE);
            label.setText(BOTS[i][0] + ": " + values[i]);
            root.addView(label);
            SeekBar bar = new SeekBar(this);
            bar.setMax(max - min);
            bar.setProgress(values[i] - min);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                    values[index] = p + min;
                    label.setText(BOTS[index][0] + ": " + values[index]);
                }
                @Override public void onStartTrackingTouch(SeekBar b) {}
                @Override public void onStopTrackingTouch(SeekBar b) {}
            });
            root.addView(bar);
        }
        // the game: Battlefield 2 (mods/bf2), the Special Forces expansion (mods/xpack) or any other mod in mods/
        final RadioGroup mods = new RadioGroup(this);
        final String[][] choices = GameActivity.mods(game);
        mods.setOrientation(choices.length > 2 ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        if (choices.length > 2) {
            TextView modLabel = new TextView(this);
            modLabel.setTextColor(Color.WHITE);
            modLabel.setText("Game or mod (other mods may need content the port does not run yet; bots need their maps' "
                    + "AI navigation)");
            root.addView(modLabel);
        }
        final String current = GameActivity.mod(game);
        for (int i = 0; i < choices.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(100 + i);
            r.setText(choices[i][1]);
            r.setTextColor(Color.WHITE);
            r.setChecked(choices[i][0].equals(current));
            mods.addView(r);
        }
        root.addView(mods);
        final CheckBox unlocks = new CheckBox(this);
        unlocks.setText("All weapons unlocked (every kit's second weapon, offline and LAN)");
        unlocks.setTextColor(Color.WHITE);
        unlocks.setChecked(Unlocks.enabled(game));   // on by default
        root.addView(unlocks);
        // internet play: the community service the game's GameSpy names are looked up under (Online.java)
        choice(root, "Online play (Multiplayer > Join Internet; log in or create an account of the service in "
                + "the game's login box; LAN games work with any choice)", Online.NAMES, Online.current(game),
                v -> Online.set(game, v));
        final CheckBox hostOnline = new CheckBox(this);
        hostOnline.setText("Create Local makes internet games (listed under Join Internet by the service above; the "
                + "router must forward UDP 16567 and 29900 to this phone, so Wi-Fi only, not mobile data)");
        hostOnline.setTextColor(Color.WHITE);
        hostOnline.setChecked(Online.hostOnInternet(game));
        hostOnline.setOnCheckedChangeListener((b, on) -> Online.setHostOnInternet(game, on));
        root.addView(hostOnline);
        // CD keys: BF2 answers each server with one; LAN games accept the random key the app makes
        final File keyDir = CdKeys.dataDir(getFilesDir());
        CdKeys.ensure(keyDir);
        TextView keysLabel = new TextView(this);
        keysLabel.setTextColor(Color.WHITE);
        keysLabel.setPadding(0, 16, 0, 0);
        keysLabel.setText("CD keys (joining a game sends one; LAN games accept the random key this app made, servers "
                + "that check keys need your own). Leave a field empty to use a random key.");
        root.addView(keysLabel);
        final EditText[] keyFields = new EditText[CdKeys.PRODUCTS.length];
        for (int i = 0; i < keyFields.length; i++) {
            EditText field = new EditText(this);
            field.setSingleLine(true);
            field.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
            field.setTextColor(Color.WHITE);
            field.setHintTextColor(Color.GRAY);
            field.setHint(CdKeys.PRODUCTS[i] + " CD key (random key in use)");
            String own = CdKeys.own(keyDir, i);
            if (own != null) field.setText(own);
            root.addView(field);
            keyFields[i] = field;
        }
        final CheckBox intros = new CheckBox(this);
        intros.setText("Play the intro videos");
        intros.setTextColor(Color.WHITE);
        final File introMark = new File(game, ".play-intros");
        intros.setChecked(introMark.exists());       // off by default
        root.addView(intros);
        // graphics quality: texture size decides whether a large map fits in the phone's memory
        TextView graphicsLabel = new TextView(this);
        graphicsLabel.setTextColor(Color.WHITE);
        graphicsLabel.setPadding(0, 16, 0, 0);
        graphicsLabel.setText("Graphics (Medium loads textures at half size; High needs a lot of memory on big maps; "
                + "Very low loads them at an eighth, draws fewer lines and a shorter view, for older or hot phones)");
        root.addView(graphicsLabel);
        final RadioGroup graphics = new RadioGroup(this);
        graphics.setOrientation(RadioGroup.VERTICAL);
        final int graphicsNow = Graphics.current(game);
        for (int preset : Graphics.SHOWN) {
            RadioButton r = new RadioButton(this);
            r.setId(200 + preset);
            r.setText(Graphics.shownName(preset));
            r.setTextColor(Color.WHITE);
            r.setChecked(preset == graphicsNow);
            graphics.addView(r);
        }
        root.addView(graphics);
        // the frame rate limit: the engine's lockFps (BF2_FPS_CAP); below the screen's rate the phone stays cooler
        int capIndex = 2;
        final int capNow = Graphics.fpsCap(game);
        for (int i = 0; i < Graphics.FPS_CAPS.length; i++) if (Graphics.FPS_CAPS[i] == capNow) capIndex = i;
        choice(root, "Frame rate limit (lower is steadier, cooler and saves battery; 90 and 120 need a screen that fast)",
                Graphics.FPS_NAMES, capIndex, v -> Graphics.setFpsCap(game, Graphics.FPS_CAPS[v]));
        // touch controls (FpsPad)
        final TouchSettings touch = TouchSettings.load(this);
        TextView touchLabel = new TextView(this);
        touchLabel.setTextColor(Color.rgb(200, 160, 64));
        touchLabel.setPadding(0, 24, 0, 0);
        touchLabel.setText("Touch controls (only the buttons that work right now are shown and MORE holds every other "
                + "key; on the spawn and commander screens tap to click, R-CLICK gives orders)");
        root.addView(touchLabel);
        choice(root, "Touch controls (Auto hides them while a gamepad, mouse or keyboard is used; a touch shows them)",
                new String[] {"Shown", "Auto", "Hidden"}, touch.touchMode, v -> touch.touchMode = v);
        // voice chat: the game records through SDL, which Android allows only with the microphone permission
        final CheckBox voice = new CheckBox(this);
        voice.setText("Voice chat: TALK (your squad) and LEADERS (squad leaders and commander) buttons, hold to "
                + "speak; asks for the microphone");
        voice.setTextColor(Color.WHITE);
        voice.setChecked(touch.voice && micAllowed());
        voice.setOnCheckedChangeListener((b, on) -> {
            touch.voice = on;
            if (on && !micAllowed()) requestPermissions(new String[] {android.Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
        });
        root.addView(voice);
        voiceBox = voice;
        voiceSettings = touch;
        TextView padHelp = new TextView(this);
        padHelp.setTextColor(Color.LTGRAY);
        padHelp.setText("Gamepad: left stick move (click: sprint), right stick look or aim, RT fire, LT aim, A jump, "
                + "B crouch, X reload, Y enter/exit, LB radio (hold, aim, RT to send), RB next weapon, right stick "
                + "click camera, d-pad prone / pick up kit / squad orders / map, Start menu, Select score. In menus "
                + "and on the spawn screen the sticks move the pointer, A or RT clicks, B goes back, X is Enter. A "
                + "mouse and a keyboard work as on a PC.");
        root.addView(padHelp);
        slider(root, "Look speed (%)", 25, 300, touch.look, v -> touch.look = v);
        slider(root, "Look speed while zoomed (% of look speed)", 30, 100, touch.zoomLook, v -> touch.zoomLook = v);
        choice(root, "AIM button", new String[] {"Toggle", "Hold", "Toggle + peek"}, touch.aimMode, v -> touch.aimMode = v);
        slider(root, "Weapon spread, yours only (% of the game's; 100 = unchanged; bots keep theirs; games the phone hosts)",
                25, 100, touch.spread, v -> touch.spread = v);
        choice(root, "Aiming in tanks, gunner seats, jeeps and boats",
                new String[] {"Stick (hold to keep turning)", "Drag"}, touch.vehicleDrag ? 1 : 0, v -> touch.vehicleDrag = v == 1);
        slider(root, "Turret stick speed (%)", 50, 200, touch.turret, v -> touch.turret = v);
        slider(root, "Turret stick up and down speed (% of sideways)", 40, 100, touch.turretVertical, v -> touch.turretVertical = v);
        slider(root, "Flight stick speed, jets and helicopters (%)", 25, 300, touch.flight, v -> touch.flight = v);
        final CheckBox heliTilt = check(root, "Helicopter: the right stick tilts it and it levels itself when let go (off: the stick turns it, like a mouse)", touch.heliTilt);
        slider(root, "Helicopter lean at full stick (degrees)", 5, 35, touch.heliTiltMax, v -> touch.heliTiltMax = v);
        choice(root, "WPN tap", new String[] {"Previous weapon", "Next weapon"}, touch.wpnNext ? 1 : 0, v -> touch.wpnNext = v == 1);
        slider(root, "EXIT hold (ms; ejecting and aircraft seats +100)", 0, 800, touch.exitHold, v -> touch.exitHold = v);
        slider(root, "Shortest key press (ms)", 80, 200, touch.minPress, v -> touch.minPress = v);
        slider(root, "Button size (%)", 80, 120, touch.size, v -> touch.size = v);
        slider(root, "Button visibility (%)", 30, 150, touch.opacity, v -> touch.opacity = v);
        final CheckBox crouchToggle = check(root, "CROUCH stays down until pressed again (also DUCK in turrets)", touch.crouchToggle);
        final CheckBox rezoom = check(root, "Zoom back in after a bolt-action shot", touch.rezoom);
        final CheckBox autoReload = check(root, "Reload a gun whose magazine stays empty", touch.autoReload);
        final CheckBox forwardLock = check(root, "Forward lock: lift the left thumb in the stick's top ring for RUN, CRUISE or THR", touch.forwardLock);
        final CheckBox pedalLand = check(root, "Pedals in tanks, cars and boats: hold GAS to drive and BRAKE to brake or reverse; the stick only steers (no CRUISE lock)", (touch.pedals & 1) != 0);
        final CheckBox pedalJet = check(root, "Pedals in jets: hold THR+ for throttle, AB for afterburner, THR- to slow down; the stick is the rudder (no THR lock)", (touch.pedals & 2) != 0);
        final CheckBox pedalHeli = check(root, "Pedals in helicopters: hold UP or DOWN to climb or descend; the stick only turns", (touch.pedals & 4) != 0);
        final CheckBox leftFire = check(root, "Left FIRE in seats that cannot move (gunners, passengers)", touch.leftFire);
        final CheckBox hints = check(root, "Control hints (stick legends, one-time tips)", touch.hints);
        final CheckBox invertFlight = check(root, "Flight stick: push up for nose up (off: push up for nose down)", touch.invertFlight);
        final CheckBox haptics = check(root, "Vibrate on button press", touch.haptics);
        // the game's MORE > EDIT HUD writes files/touch-layout.txt; the launcher only deletes it (the game is not running)
        Button resetLayout = new Button(this);
        resetLayout.setText("Reset EDIT HUD (every moved, resized, hidden, copied or added touch control goes back)");
        resetLayout.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Reset the touch layout?")
                .setMessage("Every change made with MORE > EDIT HUD goes back to the default controls.")
                .setPositiveButton("Reset", (d, which) -> {
                    File layout = new File(getFilesDir(), TouchLayout.FILE);
                    File tmp = new File(layout.getPath() + ".tmp");
                    boolean had = layout.exists();
                    tmp.delete();
                    String text = !had ? "The touch layout had no changes."
                            : layout.delete() ? "Touch layout reset." : "The touch layout could not be deleted.";
                    Toast.makeText(this, text, Toast.LENGTH_LONG).show();
                })
                .setNegativeButton("Cancel", null)
                .show());
        root.addView(resetLayout);
        Button play = new Button(this);
        play.setText("Play");
        play.setOnClickListener(v -> {
            touch.crouchToggle = crouchToggle.isChecked();
            touch.rezoom = rezoom.isChecked();
            touch.autoReload = autoReload.isChecked();
            touch.forwardLock = forwardLock.isChecked();
            touch.pedals = (pedalLand.isChecked() ? 1 : 0) | (pedalJet.isChecked() ? 2 : 0) | (pedalHeli.isChecked() ? 4 : 0);
            touch.leftFire = leftFire.isChecked();
            touch.hints = hints.isChecked();
            touch.invertFlight = invertFlight.isChecked();
            touch.haptics = haptics.isChecked();
            touch.heliTilt = heliTilt.isChecked();
            // a CD key that is not 20 letters and digits is refused, and the game does not start
            for (int i = 0; i < keyFields.length; i++) {
                String text = keyFields[i].getText().toString().trim();
                String key = text.isEmpty() ? null : CdKeys.normalize(text);
                if (!text.isEmpty() && key == null) {
                    Toast.makeText(this, CdKeys.PRODUCTS[i] + " CD key: 20 letters and digits (dashes are fine)",
                            Toast.LENGTH_LONG).show();
                    keyFields[i].requestFocus();
                    return;
                }
                boolean wasOwn = CdKeys.own(keyDir, i) != null;
                if (key != null || wasOwn) CdKeys.setOwn(keyDir, i, key);
            }
            touch.save(this);
            BotSettings.apply(game, values[0], values[1]);
            ModPython.apply(game);
            int quality = graphics.getCheckedRadioButtonId() - 200;   // the preset's own index (ids 200 + preset)
            Graphics.set(game, quality >= 0 && quality < Graphics.NAMES.length ? quality : Graphics.DEFAULT);
            int picked = mods.getCheckedRadioButtonId() - 100;
            GameActivity.setMod(game, picked >= 0 && picked < choices.length ? choices[picked][0] : "bf2");
            Unlocks.set(game, unlocks.isChecked());
            try {
                if (intros.isChecked()) new FileOutputStream(introMark).close(); else introMark.delete();
            } catch (Exception ignored) {
            }
            startGame();
        });
        root.addView(play);
        // a crash or a stop for low memory in the last game, under the build line, with the log to attach
        File log = new File(getExternalFilesDir(null), "openbf2.log");
        String problem = lastRunProblem(log);
        if (problem != null) {
            TextView t = new TextView(this);
            t.setText("The last game ended with a problem: " + problem + "\nFor a bug report (GitHub issues, \"Bug or "
                    + "device report\"), attach " + log.getAbsolutePath());
            t.setTextColor(Color.rgb(255, 170, 120));
            t.setPadding(0, 8, 0, 8);
            root.addView(t, 2);
        }
        Button again = new Button(this);
        again.setText("Import the game files again");
        again.setOnClickListener(v -> {
            new File(game, ".copying").mkdirs();   // hasGame() is false until a new copy completes
            recreate();
        });
        root.addView(again);
        Button maps = new Button(this);
        maps.setText(MAPS_LABEL);
        maps.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_MAPS));
        root.addView(maps);
        Button modsAdd = new Button(this);
        modsAdd.setText(MODS_LABEL);
        modsAdd.setOnClickListener(v -> new android.app.AlertDialog.Builder(this)
                .setTitle("Add mods from")
                .setItems(new String[] {"A folder (a mod, a folder of mods, an unpacked installer)",
                        "A .zip or a self-extracting .exe"}, (d, which) -> {
                    if (which == 0) {
                        startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_MOD_FOLDER);
                    } else {
                        Intent pickFile = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        pickFile.addCategory(Intent.CATEGORY_OPENABLE);
                        pickFile.setType("*/*");
                        startActivityForResult(pickFile, PICK_MOD_FILE);
                    }
                })
                .show());
        root.addView(modsAdd);
        modsButton = modsAdd;
        // the original map files internet servers check (OnlineMaps): the bot layers stay for games the phone hosts
        Button onlineMaps = new Button(this);
        onlineMaps.setText(onlineMapsLabel());
        onlineMaps.setOnClickListener(v -> {
            Intent pickFile = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            pickFile.addCategory(Intent.CATEGORY_OPENABLE);
            pickFile.setType("*/*");
            startActivityForResult(pickFile, PICK_ONLINE_MAPS);
        });
        root.addView(onlineMaps);
        onlineMapsButton = onlineMaps;
        playButton = play;
        againButton = again;
        mapsButton = maps;
        if (mapsPending) {
            setLauncherEnabled(false);
            play.setText("Updating the maps for bots...");
            new Thread(() -> {
                try {
                    MapSizes.apply(game, msg -> runOnUiThread(() -> play.setText(msg.replace('\n', ' '))));
                } catch (Exception ignored) {
                }
                runOnUiThread(() -> {
                    play.setText("Play");
                    setLauncherEnabled(true);
                });
            }).start();
        }
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(20, 24, 20));
        scroll.addView(root);
        setContentView(scroll);
    }

    private interface IntSink { void set(int value); }

    /** A labelled slider from min to max showing its value. */
    private void slider(LinearLayout root, final String name, final int min, int max, int value, final IntSink sink) {
        final TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        value = Math.max(min, Math.min(max, value));
        label.setText(name + ": " + value);
        root.addView(label);
        SeekBar bar = new SeekBar(this);
        bar.setMax(max - min);
        bar.setProgress(value - min);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                sink.set(p + min);
                label.setText(name + ": " + (p + min));
            }
            @Override public void onStartTrackingTouch(SeekBar b) {}
            @Override public void onStopTrackingTouch(SeekBar b) {}
        });
        root.addView(bar);
    }

    private int choiceIds = 1000;

    /** A labelled row of 2-3 options (a column of more); the sink gets the index of the chosen one. */
    private void choice(LinearLayout root, String name, String[] options, int value, final IntSink sink) {
        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setText(name);
        root.addView(label);
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(options.length > 3 ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        final int base = choiceIds;
        choiceIds += 10;   // ids of their own: RadioGroup keeps one option checked by id
        for (int i = 0; i < options.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(base + i);
            r.setText(options[i]);
            r.setTextColor(Color.WHITE);
            group.addView(r);
        }
        group.check(base + Math.max(0, Math.min(options.length - 1, value)));
        group.setOnCheckedChangeListener((g, id) -> sink.set(id - base));
        root.addView(group);
    }

    private CheckBox check(LinearLayout root, String text, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(text);
        box.setTextColor(Color.WHITE);
        box.setChecked(checked);
        root.addView(box);
        return box;
    }

    /** "name value" lines of a BF2 .con file. */
    private static int setting(File con, String name, int fallback) {
        try {
            for (String line : read(con).split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length >= 2 && f[0].equalsIgnoreCase(name)) return Integer.parseInt(f[1]);
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private static void setSetting(File con, String name, int value) {
        try {
            StringBuilder out = new StringBuilder();
            boolean found = false;
            for (String line : read(con).split("\n", -1)) {
                String[] f = line.trim().split("\\s+");
                if (f.length >= 1 && f[0].equalsIgnoreCase(name)) { out.append(name).append(' ').append(value).append('\n'); found = true; }
                else if (!line.isEmpty()) out.append(line).append('\n');
            }
            if (!found) out.append(name).append(' ').append(value).append('\n');
            try (OutputStream os = new FileOutputStream(con)) { os.write(out.toString().getBytes(StandardCharsets.ISO_8859_1)); }
        } catch (Exception ignored) {
        }
    }

    private static String read(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int n = 0;
            while (n < b.length) { int r = in.read(b, n, b.length - n); if (r < 0) break; n += r; }
            return new String(b, 0, n, StandardCharsets.ISO_8859_1).replace("\r", "");
        }
    }

    private void setLauncherEnabled(boolean enabled) {
        for (Button b : new Button[] {playButton, againButton, mapsButton, modsButton, onlineMapsButton})
            if (b != null) b.setEnabled(enabled);
    }

    /**
     * Copies the maps of a picked folder into the game: every folder holding a server.zip, the picked folder
     * itself or up to three folders below it (a pack's Levels folder, or a single map). A map the game already
     * has is replaced where it is (Battlefield 2 or Special Forces), any other map goes to mods/bf2/Levels. The
     * old map is moved away only once the new copy is complete. The added maps then get their bot layers
     * ({@link MapSizes#apply}, as a launcher start does for maps copied in over USB), which keep the 32/64-player
     * layers a pack brings.
     */
    private void addMaps(Uri tree) {
        final Button maps = mapsButton;
        setLauncherEnabled(false);
        maps.setText("Looking for maps...");
        new Thread(() -> {
            String result;
            String current = null;
            int added = 0;
            try {
                List<String[]> levels = new ArrayList<>();
                String rootId = DocumentsContract.getTreeDocumentId(tree);
                findLevels(tree, rootId, nameOf(rootId), 0, levels);
                // beside mods/, on the same storage: a rename puts a finished copy in place
                File work = new File(game, ".adding"), old = new File(game, ".replaced");
                long[] copied = new long[1];
                for (String[] level : levels) {
                    current = level[1];
                    File dest = levelTarget(current);
                    File parent = dest.getParentFile();
                    if (!parent.isDirectory() && !parent.mkdirs()) throw new Exception("cannot create " + parent);
                    deleteTree(work);
                    copyLabel = "Adding map " + (added + 1) + " of " + levels.size() + ": " + current + "...";
                    copyView = maps;
                    copyTree(tree, level[0], work, copied);
                    deleteTree(old);
                    if (dest.exists() && !dest.renameTo(old)) throw new Exception("cannot move the old " + dest);
                    File placed = new File(parent, current);
                    if (!work.renameTo(placed)) {
                        old.renameTo(dest);
                        throw new Exception("cannot move the copy to " + placed);
                    }
                    deleteTree(old);
                    added++;
                }
                if (added > 0) {
                    // the bot layers of the maps that are new or replaced: the step a launcher start takes
                    // for maps copied in over USB
                    try {
                        MapSizes.apply(game, msg -> runOnUiThread(() -> maps.setText(msg.replace('\n', ' '))));
                    } catch (Exception e) {
                        // the maps are in place; the next launcher start tries again
                    }
                }
                result = levels.isEmpty()
                        ? "No maps in that folder (a map is a folder with server.zip). Tap to choose another one."
                        : "Added " + added + (added == 1 ? " map" : " maps") + ". Tap to add more.";
            } catch (Exception e) {
                result = "Stopped at " + current + ": " + e.getMessage() + " (" + added + " added). Tap to try again.";
            }
            final String text = result;
            runOnUiThread(() -> {
                maps.setText(text);
                setLauncherEnabled(true);
            });
        }).start();
    }

    /** Adds the mods of a picked folder or archive (ModImport), gives their maps their bot layers, and opens
     *  the launcher again so the new mods are in its list. */
    private void addMods(Uri picked, boolean archive) {
        final Button button = modsButton;
        setLauncherEnabled(false);
        button.setText("Looking for mods...");
        new Thread(() -> {
            ModImport imp = new ModImport(getContentResolver(), game, msg -> runOnUiThread(() -> button.setText(msg)));
            String result;
            try {
                if (archive) imp.fromArchive(picked, displayName(picked));
                else imp.fromFolder(picked);
                if (!imp.added.isEmpty()) {
                    try {
                        MapSizes.apply(game, msg -> runOnUiThread(() -> button.setText(msg.replace('\n', ' '))));
                    } catch (Exception e) {
                        // the mods are in place; the next launcher start makes the bot layers
                    }
                }
                result = imp.summary();
            } catch (Exception e) {
                result = "Stopped: " + e.getMessage() + (imp.added.isEmpty() ? "" : " (added " + String.join(", ", imp.added) + ")");
            }
            final String text = result;
            final boolean reopen = !imp.added.isEmpty();
            runOnUiThread(() -> {
                if (reopen) {
                    Toast.makeText(this, text + " Choose it above Play.", Toast.LENGTH_LONG).show();
                    recreate();                                   // the mod list shows the new mods
                } else {
                    button.setText(text + " Tap to try again.");
                    setLauncherEnabled(true);
                }
            });
        }).start();
    }

    private String onlineMapsLabel() {
        int n = OnlineMaps.count(game);
        return "Add online map files (OpenBF2-online-maps.zip, made on a PC by tools/retail_levels.py; internet servers "
                + "check the original maps)" + (n > 0 ? ": " + n + " maps have them" : "");
    }

    private void addOnlineMaps(Uri picked) {
        final Button button = onlineMapsButton;
        setLauncherEnabled(false);
        button.setText("Reading the map files...");
        new Thread(() -> {
            String result;
            try {
                result = OnlineMaps.importZip(getContentResolver(), picked, game,
                        msg -> runOnUiThread(() -> button.setText(msg)));
            } catch (Exception e) {
                result = "Stopped: " + e.getMessage();
            }
            final String text = result;
            runOnUiThread(() -> {
                Toast.makeText(this, text, Toast.LENGTH_LONG).show();
                button.setText(onlineMapsLabel());
                setLauncherEnabled(true);
            });
        }).start();
    }

    private String displayName(Uri uri) {
        try (Cursor c = getContentResolver().query(uri, new String[] {android.provider.OpenableColumns.DISPLAY_NAME},
                null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        } catch (Exception ignored) {
        }
        return "mod";
    }

    /** The maps (folders holding a server.zip) in a picked folder: the folder itself or up to three levels down. */
    private void findLevels(Uri tree, String dirId, String dirName, int depth, List<String[]> out) {
        String[][] kids = list(tree, dirId);
        for (String[] k : kids)
            if (!isDir(k) && k[1].equalsIgnoreCase("server.zip")) {
                out.add(new String[] {dirId, dirName});
                return;
            }
        if (depth >= 3) return;
        for (String[] k : kids)
            if (isDir(k)) findLevels(tree, k[0], k[1], depth + 1, out);
    }

    /** The last name in a document id ("primary:Download/Levels" -> "Levels"). */
    private static String nameOf(String docId) {
        return docId.substring(Math.max(docId.lastIndexOf('/'), docId.lastIndexOf(':')) + 1);
    }

    /** Where a map of this name goes: the folder of the map it replaces, else a new one in mods/bf2/Levels. */
    private File levelTarget(String name) {
        for (String mod : new String[] {"bf2", "xpack"}) {
            File[] levels = new File(game, "mods/" + mod + "/Levels").listFiles();
            if (levels != null) for (File level : levels)
                if (level.isDirectory() && level.getName().equalsIgnoreCase(name)) return level;
        }
        return new File(game, "mods/bf2/Levels/" + name);
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        f.delete();
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == PICK_MAPS) {
            if (res == RESULT_OK && data != null && data.getData() != null && mapsButton != null) addMaps(data.getData());
            return;
        }
        if (req == PICK_ONLINE_MAPS) {
            if (res == RESULT_OK && data != null && data.getData() != null && onlineMapsButton != null)
                addOnlineMaps(data.getData());
            return;
        }
        if (req == PICK_MOD_FOLDER || req == PICK_MOD_FILE) {
            if (res == RESULT_OK && data != null && data.getData() != null && modsButton != null)
                addMods(data.getData(), req == PICK_MOD_FILE);
            return;
        }
        if (req != PICK_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        final Uri tree = data.getData();
        pick.setEnabled(false);
        status.setText("Copying game files...");
        new Thread(() -> {
            String err = null;
            boolean found = false;
            try {
                // the picked folder itself, or one level below it (e.g. "Game Files")
                found = copyNeeded(tree, DocumentsContract.getTreeDocumentId(tree), 0);
                if (found) MapSizes.apply(game, msg -> runOnUiThread(() -> status.setText(msg)));
            } catch (Exception e) {
                err = e.toString();
            }
            final String error = err;
            final boolean ok = found && hasGame(game);
            runOnUiThread(() -> {
                if (error == null && ok) {
                    launcher();
                } else {
                    pick.setEnabled(true);
                    status.setText(error != null ? "Copy failed: " + error
                            : "That folder does not look like a Battlefield 2 installation (no \"mods\" "
                              + "and \"python\" folders). Please choose the folder of your installed game.");
                }
            });
        }).start();
    }

    private static boolean contains(String[] names, String n) {
        for (String s : names) if (s.equalsIgnoreCase(n)) return true;
        return false;
    }

    /** Copy what the engine needs from this folder (or, failing that, from one of its sub-folders). */
    private boolean copyNeeded(Uri tree, String dirId, int depth) throws Exception {
        String[][] kids = list(tree, dirId);
        int hits = 0;
        for (String[] k : kids)
            if (isDir(k) && contains(NEEDED_DIRS, k[1])) hits++;
        if (hits == NEEDED_DIRS.length) {
            long[] copied = new long[1];
            File mark = new File(game, ".copying");
            if (!game.isDirectory() && !game.mkdirs()) throw new Exception("cannot create " + game);
            new FileOutputStream(mark).close();
            MapSizes.reset(game);   // the fresh level archives get their bot layers again
            for (String[] k : kids) {
                if (isDir(k) && (contains(NEEDED_DIRS, k[1]) || contains(OPTIONAL_DIRS, k[1])))
                    copyTree(tree, k[0], new File(game, k[1]), copied);
                else if (!isDir(k) && (contains(NEEDED_FILES, k[1]) || contains(OPTIONAL_FILES, k[1])))
                    copyFile(tree, k, new File(game, k[1]), copied);
            }
            mark.delete();
            return true;
        }
        if (depth >= 1) return false;
        for (String[] k : kids)
            if (isDir(k) && copyNeeded(tree, k[0], depth + 1)) return true;
        return false;
    }

    private static boolean isDir(String[] k) {
        return DocumentsContract.Document.MIME_TYPE_DIR.equals(k[2]);
    }

    private String[][] list(Uri tree, String docId) {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId);
        String[] cols = {DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE};
        try (Cursor c = getContentResolver().query(children, cols, null, null, null)) {
            if (c == null) return new String[0][];
            String[][] out = new String[c.getCount()][];
            int i = 0;
            while (c.moveToNext()) out[i++] = new String[]{c.getString(0), c.getString(1), c.getString(2)};
            return out;
        }
    }

    private void copyTree(Uri tree, String docId, File dest, long[] copied) throws Exception {
        if (!dest.isDirectory() && !dest.mkdirs()) throw new Exception("cannot create " + dest);
        for (String[] k : list(tree, docId)) {
            File out = new File(dest, k[1]);
            if (isDir(k)) copyTree(tree, k[0], out, copied);
            else {
                String lower = k[1].toLowerCase();
                if (lower.endsWith(".exe") || lower.endsWith(".dll")) continue; // Windows programs
                copyFile(tree, k, out, copied);
            }
        }
    }

    private void copyFile(Uri tree, String[] k, File out, long[] copied) throws Exception {
        Uri doc = DocumentsContract.buildDocumentUriUsingTree(tree, k[0]);
        try (InputStream in = getContentResolver().openInputStream(doc);
             OutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[1 << 20];
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                copied[0] += n;
            }
        }
        final long mb = copied[0] >> 20;
        final String cur = k[1];
        final TextView view = copyView;
        final String label = copyLabel;
        if (view != null) runOnUiThread(() -> view.setText(label + " " + mb + " MB\n" + cur));
    }
}
