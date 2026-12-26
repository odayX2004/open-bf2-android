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
    private static final int PICK_MAPS = 2, PICK_MOD_FOLDER = 3, PICK_MOD_FILE = 4, PICK_ONLINE_MAPS = 5, PICK_PR = 6;
    private static final String MODS_LABEL = "Add mods (a mod's folder, a folder of mods, or a mod's .zip / self-extracting .exe)";
    private static final String MAPS_LABEL = "Add maps (a folder of map folders, e.g. a 64-player singleplayer pack)";
    /** What OpenBF2 reads from an installation: folders, then single files (optional ones may be missing). */
    private TextView status;
    private Button pick;
    private File game;
    /** The launcher's buttons, disabled while maps are updated or added. */
    private Button playButton, againButton, mapsButton, modsButton, onlineMapsButton, prButton;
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
                    else if (line.startsWith("[join] network join") && line.trim().endsWith("-> 2"))
                        found = "the server did not take the password";
                    else if (line.startsWith("[join] network join") && !line.contains("(connected)"))
                        found = "the game on the network could not be joined (" + line.substring(20).trim() + "). Are both "
                                + "phones on the same Wi-Fi, and is that match still open?";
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
        if (playable(game)) {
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
                + "\"mods\" and \"python\") to the phone, then choose it below. About 4 GB are moved or "
                + "copied into the app, as you choose; the Windows .exe/.dll files are skipped.\n\n"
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
        TextView pr = new TextView(this);
        pr.setText("Or play Project Reality: BF2 1.9, which works without Battlefield 2: copy its folder to the phone, "
                + "already unpacked (moved into the app, so it needs its space only once) or its installer (setup.exe with "
                + "setup-1.bin to setup-8.bin, about 14 GB), and choose it.");
        pr.setTextSize(15);
        pr.setTextColor(Color.LTGRAY);
        pr.setGravity(Gravity.CENTER);
        pr.setPadding(0, 32, 0, 32);
        root.addView(pr);
        prButton = new Button(this);
        prButton.setText(prLabel());
        prButton.setOnClickListener(v -> projectReality());
        root.addView(prButton);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(20, 24, 20));
        scroll.addView(root);
        setContentView(scroll);
    }

    /** Everything needed present and no copy left half done (".copying" is removed when a copy ends). */
    static boolean hasGame(File dir) {
        for (String n : GameFolder.NEEDED_DIRS) if (!new File(dir, n).isDirectory()) return false;
        for (String n : GameFolder.NEEDED_FILES) if (!new File(dir, n).isFile()) return false;
        return new File(dir, "mods/bf2").isDirectory() && !new File(dir, ".copying").exists();
    }

    /** Something to play: Battlefield 2, or Project Reality alone (it needs no Battlefield 2). */
    static boolean playable(File dir) {
        return hasGame(dir) || PrImport.installed(dir) && !new File(dir, ".copying").exists();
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
        if (GameActivity.restartPending(this) && playable(gameDir(this))) startGame();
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
        final EditText ownAddress = new EditText(this);
        ownAddress.setSingleLine(true);
        ownAddress.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_URI);
        ownAddress.setTextColor(Color.WHITE);
        ownAddress.setHintTextColor(Color.GRAY);
        ownAddress.setHint("Address of the PC or server that runs PRMasterServer");
        ownAddress.setText(Online.address(game));
        ownAddress.setVisibility(Online.current(game) == Online.OWN ? android.view.View.VISIBLE : android.view.View.GONE);
        choice(root, "Online play (Multiplayer > Join Internet; log in or create an account of the service in "
                + "the game's login box; LAN games work with any choice)", Online.NAMES, Online.current(game),
                v -> {
                    Online.set(game, v);
                    ownAddress.setVisibility(v == Online.OWN ? android.view.View.VISIBLE : android.view.View.GONE);
                });
        root.addView(ownAddress);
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
            // Project Reality uses no online service
            int mod = mods.getCheckedRadioButtonId() - 100;
            boolean pr = mod >= 0 && mod < choices.length && PrImport.MOD_NAME.equals(choices[mod][0]);
            if (!pr && Online.current(game) == Online.OWN && !Online.setAddress(game, ownAddress.getText().toString())) {
                Toast.makeText(this, "Enter the address of your PRMasterServer (like 192.168.1.20), or choose another "
                        + "online service.", Toast.LENGTH_LONG).show();
                ownAddress.requestFocus();
                return;
            }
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
            if (PrImport.MOD_NAME.equals(GameActivity.mod(game))) prMenu(); else startGame();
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
        prButton = new Button(this);
        prButton.setText(prLabel());
        prButton.setOnClickListener(v -> projectReality());
        root.addView(prButton);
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
        for (Button b : new Button[] {pick, playButton, againButton, mapsButton, modsButton, onlineMapsButton, prButton})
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

    // ---- Project Reality: BF2, unpacked from its own Windows installer (PrImport) ---------------------------

    /** The import that is unpacking now: a tap on the button stops it. */
    /** Stops the import that is running; null when there is none. */
    private Runnable prStop;

    /** Project Reality's start menu. The mod's own one needs its Windows launcher, so the app has this one. */
    private void prMenu() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 0);
        final android.app.AlertDialog[] menu = new android.app.AlertDialog[1];
        String[] names = {"Create a server (choose maps, modes, bots)", "Join a server on this Wi-Fi",
                "Maps: add more or remove the mod"};
        Runnable[] actions = {this::createPrServer, this::findPrServers, this::projectReality};
        for (int i = 0; i < names.length; i++) {
            final Runnable action = actions[i];
            box.addView(prButton(names[i], v -> {
                menu[0].dismiss();
                action.run();
            }));
        }
        TextView note = new TextView(this);
        note.setText("A server you create is for you, bots and players on your Wi-Fi. Bots, graphics and touch controls are "
                + "set on the launcher's page. Project Reality's own online servers need the mod's Windows launcher and "
                + "account, so they cannot be joined from here.");
        note.setPadding(0, 24, 0, 0);
        box.addView(note);
        menu[0] = new android.app.AlertDialog.Builder(this).setTitle("Project Reality: BF2").setView(scrolled(box))
                .setNegativeButton("Cancel", null).show();
    }

    private Button prButton(String text, android.view.View.OnClickListener action) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(action);
        return b;
    }

    private ScrollView scrolled(android.view.View v) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(v);
        return scroll;
    }

    /** Looks for servers on the network and lists them. */
    private void findPrServers() {
        final android.app.AlertDialog wait = new android.app.AlertDialog.Builder(this).setTitle("Join a server")
                .setMessage("Looking for servers on this Wi-Fi...").setNegativeButton("Cancel", null).show();
        new Thread(() -> {
            java.util.List<LanGames.Game> found = new java.util.ArrayList<>();
            try {
                found = LanGames.search(PrImport.MOD_NAME, 3000);
            } catch (Exception e) {
                android.util.Log.w("openbf2", "LAN search", e);
            }
            final java.util.List<LanGames.Game> games = found;
            runOnUiThread(() -> {
                if (isFinishing() || !wait.isShowing()) return;
                wait.dismiss();
                showPrServers(games);
            });
        }, "lan-search").start();
    }

    private void showPrServers(java.util.List<LanGames.Game> games) {
        final java.util.List<PrMatch.Map> maps = PrMatch.maps(game);
        String[] lines = new String[games.size() + 2];
        for (int i = 0; i < games.size(); i++) {
            LanGames.Game g = games.get(i);
            PrMatch.Map m = prMap(maps, g.map);
            lines[i] = g.loading() ? g.address + ": still loading its map, search again in a moment"
                    : g.name + (g.password ? " (password)" : "") + "\n" + (m == null ? g.map + ", not on this phone" : m.title) + ", "
                    + PrMatch.modeName(g.mode) + (g.size > 0 ? " " + g.size : "") + ", " + g.players + " of " + g.max + " players";
        }
        lines[games.size()] = "Search again";
        lines[games.size() + 1] = "Enter the server's address";
        new android.app.AlertDialog.Builder(this)
                .setTitle(games.isEmpty() ? "No server found on this Wi-Fi" : "Servers on this Wi-Fi")
                .setItems(lines, (d, which) -> {
                    if (which == games.size()) findPrServers();
                    else if (which > games.size()) enterPrAddress("", "");
                    else if (games.get(which).loading()) findPrServers();
                    else if (prMap(maps, games.get(which).map) == null)
                        Toast.makeText(this, "Add this map first: every phone needs the server's maps.", Toast.LENGTH_LONG).show();
                    else if (games.get(which).password) enterPrPassword(games.get(which));
                    else joinPrServer(games.get(which).address, games.get(which).port, "");
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private static PrMatch.Map prMap(java.util.List<PrMatch.Map> maps, String name) {
        for (PrMatch.Map m : maps)
            if (m.folder.equalsIgnoreCase(LanGames.folder(name)) || m.title.equalsIgnoreCase(name.trim())) return m;
        return null;
    }

    private EditText prField(String text, String hint, int type) {
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setInputType(type);
        field.setHint(hint);
        field.setText(text);
        return field;
    }

    private static final int PR_TEXT = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS;

    private void enterPrPassword(LanGames.Game server) {
        final EditText password = prField(PrMatch.load(game).joinPassword, "Password", PR_TEXT);
        new android.app.AlertDialog.Builder(this)
                .setTitle(server.name)
                .setMessage("This server asks for a password.")
                .setView(password)
                .setPositiveButton("Join", (d, which) -> joinPrServer(server.address, server.port, password.getText().toString()))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void enterPrAddress(String text, String secret) {
        final EditText address = prField(text, "192.168.1.20", InputType.TYPE_CLASS_PHONE);
        final EditText password = prField(secret, "Password, if it has one", PR_TEXT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 0, 48, 0);
        box.addView(address);
        box.addView(password);
        new android.app.AlertDialog.Builder(this)
                .setTitle("The server's address")
                .setMessage("The phone that created the server shows it on its Create a server page.")
                .setView(box)
                .setPositiveButton("Join", (d, which) -> {
                    String a = address.getText().toString().trim();
                    if (LanGames.local(a)) {
                        joinPrServer(a, LanGames.GAME_PORT, password.getText().toString());
                        return;
                    }
                    Toast.makeText(this, "That is not an address on your Wi-Fi (like 192.168.1.20).", Toast.LENGTH_LONG).show();
                    enterPrAddress(a, password.getText().toString());
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void joinPrServer(String address, int port, String password) {
        PrMatch match = PrMatch.load(game);
        match.address = address;
        match.port = port;
        match.joinPassword = password;
        startPrMatch(match);
    }

    private void startPrMatch(PrMatch match) {
        try {
            match.save(game);
            startGame();
        } catch (Exception e) {
            Toast.makeText(this, "Cannot start: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private static final int[] PR_ROUNDS = {1, 2, 3, 5}, PR_MINUTES = {0, 15, 30, 45, 60, 90, 120};

    /** The server this phone hosts (PrMatch): its name, password, maps, rounds and time. */
    private void createPrServer() {
        final java.util.List<PrMatch.Map> maps = PrMatch.maps(game);
        if (maps.isEmpty()) {
            Toast.makeText(this, "No Project Reality map is on the phone yet: add maps with the Project Reality button.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        final PrMatch match = PrMatch.load(game);
        final java.util.List<PrMatch.Entry> chosen = match.maps;
        for (java.util.Iterator<PrMatch.Entry> it = chosen.iterator(); it.hasNext(); ) {   // maps removed since
            PrMatch.Entry e = it.next();
            PrMatch.Map m = PrMatch.map(maps, e.map);
            if (m == null || m.layer(e.mode, e.size) == null) it.remove();
        }
        if (chosen.isEmpty()) {
            PrMatch.Layer first = maps.get(0).layers.get(0);
            chosen.add(new PrMatch.Entry(maps.get(0).folder, first.mode, first.size));
        }

        final EditText server = prField(match.server, match.name + "'s server", PR_TEXT);
        final EditText password = prField(match.password, "None: everybody on this Wi-Fi can join", PR_TEXT);
        final EditText name = prField(match.name, "", PR_TEXT);
        final LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        final Runnable[] show = new Runnable[1];
        show[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < chosen.size(); i++) {
                final int at = i;
                PrMatch.Entry e = chosen.get(i);
                PrMatch.Map m = PrMatch.map(maps, e.map);
                LinearLayout row = new LinearLayout(this);
                row.setGravity(android.view.Gravity.CENTER_VERTICAL);
                TextView t = new TextView(this);
                t.setText((i + 1) + ". " + m.title + "\n    " + m.layer(e.mode, e.size).name);
                row.addView(t, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1));
                row.addView(prButton("Remove", v -> {
                    chosen.remove(at);
                    show[0].run();
                }));
                list.addView(row);
            }
            if (chosen.isEmpty()) {
                TextView t = new TextView(this);
                t.setText("No map yet.");
                list.addView(t);
            }
        };
        show[0].run();
        Button add = prButton("Add a map", v -> choosePrLayer(maps, e -> {
            chosen.add(e);
            show[0].run();
        }));

        String[] roundNames = new String[PR_ROUNDS.length], minuteNames = new String[PR_MINUTES.length];
        for (int i = 0; i < PR_ROUNDS.length; i++) roundNames[i] = PR_ROUNDS[i] == 1 ? "1 round" : PR_ROUNDS[i] + " rounds";
        for (int i = 0; i < PR_MINUTES.length; i++) minuteNames[i] = PR_MINUTES[i] == 0 ? "The mod's own (4 hours)" : PR_MINUTES[i] + " minutes";
        final android.widget.Spinner rounds = prSpinner(roundNames, indexOf(PR_ROUNDS, match.rounds));
        final android.widget.Spinner minutes = prSpinner(minuteNames, indexOf(PR_MINUTES, match.minutes));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 0);
        android.view.View[] fields = {list, server, password, rounds, minutes, name};
        String[] labels = {"Maps, played in this order (every map on this phone can be added)", "Server name", "Password",
                "Rounds on each map", "Time limit of a round", "Your name"};
        for (int i = 0; i < fields.length; i++) {
            TextView t = new TextView(this);
            t.setText(labels[i]);
            t.setTypeface(null, android.graphics.Typeface.BOLD);
            t.setPadding(0, 16, 0, 0);
            box.addView(t);
            box.addView(fields[i]);
            if (fields[i] == list) box.addView(add);
        }
        TextView note = new TextView(this);
        note.setText("Only co-op maps have bots (their number and skill are set on the launcher's page). Larger layers have more "
                + "flags and vehicles and need a faster phone. The first start of a map can take several minutes. On the "
                + "spawn screen tap a spawn point, then SPAWN."
                + (LanGames.own() == null ? "" : "\n\nOthers on this Wi-Fi find the server when its map has loaded. This "
                + "phone's address: " + LanGames.own()));
        note.setPadding(0, 24, 0, 0);
        box.addView(note);
        final android.app.AlertDialog page = new android.app.AlertDialog.Builder(this)
                .setTitle("Create a server")
                .setView(scrolled(box))
                .setPositiveButton("Start", null)
                .setNegativeButton("Cancel", null)
                .show();
        page.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (chosen.isEmpty()) {   // the page stays open
                Toast.makeText(this, "Add a map first.", Toast.LENGTH_SHORT).show();
                return;
            }
            match.server = server.getText().toString();
            match.password = password.getText().toString();
            match.name = name.getText().toString();
            match.rounds = PR_ROUNDS[Math.max(0, rounds.getSelectedItemPosition())];
            match.minutes = PR_MINUTES[Math.max(0, minutes.getSelectedItemPosition())];
            match.address = "";
            page.dismiss();
            startPrMatch(match);
        });
    }

    private interface PrChosen { void add(PrMatch.Entry e); }

    /** A map of the ones on the phone, then one of the modes and layers its files have. */
    private void choosePrLayer(java.util.List<PrMatch.Map> maps, PrChosen chosen) {
        String[] titles = new String[maps.size()];
        for (int i = 0; i < titles.length; i++) titles[i] = maps.get(i).title;
        new android.app.AlertDialog.Builder(this).setTitle("Maps on this phone (" + titles.length + ")")
                .setItems(titles, (d, at) -> {
                    PrMatch.Map m = maps.get(at);
                    String[] layers = new String[m.layers.size()];
                    for (int i = 0; i < layers.length; i++) layers[i] = m.layers.get(i).name;
                    new android.app.AlertDialog.Builder(this).setTitle(m.title)
                            .setItems(layers, (e, which) -> chosen.add(new PrMatch.Entry(m.folder, m.layers.get(which).mode,
                                    m.layers.get(which).size)))
                            .setNegativeButton("Back", (e, which) -> choosePrLayer(maps, chosen))
                            .show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private android.widget.Spinner prSpinner(String[] names, int at) {
        android.widget.Spinner s = new android.widget.Spinner(this);
        s.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, names));
        s.setSelection(at);
        return s;
    }

    private static int indexOf(int[] values, int value) {
        for (int i = 0; i < values.length; i++) if (values[i] == value) return i;
        return 0;
    }

    private String prLabel() {
        return PrImport.installed(game) ? "Project Reality: add maps or remove it"
                : "Add Project Reality: BF2 1.9 (its unpacked folder, or the folder with its setup.exe and setup-1.bin "
                + "to setup-8.bin)";
    }

    private void projectReality() {
        if (prStop != null) {
            prStop.run();
            prButton.setText("Stopping...");
            return;
        }
        if (!PrImport.installed(game)) {
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_PR);
            return;
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Project Reality")
                .setItems(new String[] {"Add maps (choose the installer's folder, or an unpacked one with more maps)", "Remove Project Reality from the phone"},
                        (d, which) -> {
                            if (which == 0) startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_PR);
                            else removePr();
                        })
                .show();
    }

    private void removePr() {
        new android.app.AlertDialog.Builder(this)
                .setTitle("Remove Project Reality?")
                .setMessage("The unpacked mod and all of its maps are deleted from this app. Your installer files are not touched, "
                        + "so it can be added again.")
                .setPositiveButton("Remove", (d, which) -> {
                    setLauncherEnabled(false);
                    prButton.setText("Removing Project Reality...");
                    new Thread(() -> {
                        PrImport.remove(game);
                        runOnUiThread(this::recreate);
                    }).start();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Reads the installer of the picked folder, lets the player choose maps and unpacks them; or takes the mod from a
     *  folder where it is unpacked already. */
    private void addPr(Uri tree) {
        setLauncherEnabled(false);
        prButton.setText("Reading the folder...");
        new Thread(() -> {
            try {
                PrFolder folder = PrFolder.find(SourceFolder.picked(getContentResolver(), tree), game);
                if (folder != null) {
                    runOnUiThread(() -> choosePrFolder(folder));
                    return;
                }
                PrImport imp = PrImport.open(getContentResolver(), tree, game);
                runOnUiThread(() -> choosePrMaps(imp));
            } catch (Exception e) {
                runOnUiThread(() -> prEnded("Not added: " + e.getMessage() + "."));
            }
        }).start();
    }

    private void prEnded(String text) {
        prStop = null;
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setLauncherEnabled(true);
        prButton.setText(text + " Tap to try again.");
    }

    private void choosePrMaps(PrImport imp) {
        if (isFinishing() || isDestroyed()) {
            imp.close();
            return;
        }
        final java.util.List<PrImport.Level> maps = imp.levels();
        final String[] names = new String[maps.size()];
        final boolean[] on = new boolean[maps.size()];
        for (int i = 0; i < names.length; i++) {
            PrImport.Level l = maps.get(i);
            StringBuilder bots = new StringBuilder();
            for (int size : l.bots) bots.append(bots.length() == 0 ? "bots at " : "/").append(size);
            names[i] = l.folder.replace('_', ' ') + "  (" + PrImport.gb(l.size) + ", " + (bots.length() == 0 ? "no bots" : bots)
                    + (l.installed ? ", on the phone" : "") + ")";
            on[i] = l.installed;
        }
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(prTitle(imp, maps, on))
                .setMultiChoiceItems(names, on, (d, which, checked) -> {
                    if (maps.get(which).installed) {                 // maps are only added here
                        on[which] = true;
                        ((android.app.AlertDialog) d).getListView().setItemChecked(which, true);
                    }
                    ((android.app.AlertDialog) d).setTitle(prTitle(imp, maps, on));
                })
                .setPositiveButton("Unpack", (d, which) -> {
                    java.util.Set<String> chosen = new java.util.HashSet<>();
                    for (int i = 0; i < on.length; i++) if (on[i]) chosen.add(maps.get(i).folder.toLowerCase(java.util.Locale.ROOT));
                    unpackPr(imp, chosen);
                })
                .setNeutralButton("All / none", null)
                .setNegativeButton("Cancel", (d, which) -> d.cancel())
                .setOnCancelListener(d -> {
                    imp.close();
                    setLauncherEnabled(true);
                    prButton.setText(prLabel());
                })
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        // set after show(), so a tap does not close the list
        dialog.getButton(android.app.AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            boolean all = true;
            for (boolean b : on) all &= b;
            for (int i = 0; i < on.length; i++) {
                on[i] = !all || maps.get(i).installed;
                dialog.getListView().setItemChecked(i, on[i]);
            }
            dialog.setTitle(prTitle(imp, maps, on));
        });
    }

    private String prTitle(PrImport imp, java.util.List<PrImport.Level> maps, boolean[] on) {
        long size = 0;
        int count = 0;
        for (int i = 0; i < on.length; i++) if (on[i] && !maps.get(i).installed) {
            size += maps.get(i).size;
            count++;
        }
        return (imp.coreLeft() > 0 ? "Project Reality (" + PrImport.gb(imp.coreLeft()) + ") and " : "") + count + " new maps ("
                + PrImport.gb(size) + "). Free: " + PrImport.gb(PrImport.free(game));
    }

    private void unpackPr(PrImport imp, java.util.Set<String> maps) {
        runPr("Unpacking Project Reality...", () -> imp.stop = true, report -> {
            try {
                imp.install(maps, report);
            } finally {
                imp.close();
            }
        }, "Project Reality is ready. The installer files can be deleted from the phone.");
    }

    /** The mod is already unpacked in the picked folder: moved or copied into the app (PrFolder). */
    private void choosePrFolder(PrFolder folder) {
        if (isFinishing() || isDestroyed()) return;
        if (folder.nothing()) {
            prEnded("Everything in that folder is in the app already.");
            return;
        }
        moveOrCopy("Project Reality is unpacked here", PrImport.gb(folder.size()) + ", " + folder.maps() + " maps", move ->
                runPr((move ? "Moving" : "Copying") + " Project Reality...", () -> folder.stop = true,
                        report -> folder.take(move, report), "Project Reality is ready."), () -> {
            setLauncherEnabled(true);
            prButton.setText(prLabel());
        });
    }

    private interface MoveChoice { void go(boolean move); }

    /** Whether an import deletes the originals as it goes (one copy on the phone) or keeps them (two copies). */
    private void moveOrCopy(String title, String size, MoveChoice choice, Runnable cancelled) {
        final android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Size: " + size + ". Free on the phone: " + PrImport.gb(PrImport.free(game)) + ".\n\n"
                        + "MOVE needs no extra space: each file is deleted from the folder you chose as soon as it is in the "
                        + "app. This cannot be undone, and the files go with the app if you uninstall it, so keep a copy on your PC. "
                        + "Files the app does not use stay in the folder.\n\n"
                        + "COPY keeps your folder and needs the same space again.")
                .setPositiveButton("Move", (d, which) -> choice.go(true))
                .setNeutralButton("Copy", (d, which) -> choice.go(false))
                .setNegativeButton("Cancel", (d, which) -> d.cancel())
                .setOnCancelListener(d -> cancelled.run())
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
    }

    private interface PrJob { void run(ModImport.Progress report) throws Exception; }

    private void runPr(String title, Runnable stop, PrJob job, String ready) {
        final boolean[] stopping = new boolean[1];
        prStop = () -> {
            stopping[0] = true;
            stop.run();
        };
        prButton.setEnabled(true);
        prButton.setText(title);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String error = null;
            try {
                job.run(msg -> runOnUiThread(() -> {
                    if (!stopping[0]) prButton.setText(msg + "\nKeep this screen open. Tap to stop (it can go on later).");
                }));
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String problem = error;
            runOnUiThread(() -> {
                if (problem != null) {
                    prEnded("Project Reality: " + problem + ".");
                    return;
                }
                prStop = null;
                GameActivity.setMod(game, PrImport.MOD_NAME);
                Toast.makeText(this, ready, Toast.LENGTH_LONG).show();
                recreate();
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
        if (req == PICK_PR) {
            if (res == RESULT_OK && data != null && data.getData() != null && prButton != null) addPr(data.getData());
            return;
        }
        if (req != PICK_FOLDER || res != RESULT_OK || data == null || data.getData() == null) return;
        final SourceFolder source = SourceFolder.picked(getContentResolver(), data.getData());
        moveOrCopy("Add the game files", "about 4 GB", move -> addGame(source, move), () -> { });
    }

    private void addGame(SourceFolder source, boolean move) {
        setLauncherEnabled(false);
        copyLabel = move ? "Moving the game files into the app. Keep this screen open.\n" : "Copying game files...";
        status.setText(copyLabel);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(() -> {
            String err = null;
            boolean found = false;
            try {
                found = GameFolder.take(source, game, move, this::showCopied);
                if (found) MapSizes.apply(game, msg -> runOnUiThread(() -> status.setText(msg)));
            } catch (Exception e) {
                err = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            final String error = err;
            final boolean ok = found && hasGame(game);
            runOnUiThread(() -> {
                getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                setLauncherEnabled(true);
                if (error == null && ok) {
                    launcher();
                } else {
                    status.setText(error != null ? "Stopped: " + error + ".\nChoose the folder again to go on."
                            : "That folder does not look like a Battlefield 2 installation (no \"mods\" "
                              + "and \"python\" folders). Please choose the folder of your installed game.");
                }
            });
        }).start();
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
        showCopied(copied[0], k[1]);
    }

    private void showCopied(long bytes, String cur) {
        final long mb = bytes >> 20;
        final TextView view = copyView;
        final String label = copyLabel;
        if (view != null) runOnUiThread(() -> view.setText(label + " " + mb + " MB\n" + cur));
    }
}
