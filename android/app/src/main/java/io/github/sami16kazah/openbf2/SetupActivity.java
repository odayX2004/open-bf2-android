package io.github.sami16kazah.openbf2;

import android.app.Activity;
import android.content.Intent;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.util.TypedValue;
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
import android.widget.Spinner;
import android.widget.TextView;
import android.view.View;
import android.widget.ArrayAdapter;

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
    private static final String PERFORMANCE_PREFS = "performance";
    private static final int[] FRAME_RATE_LIMITS = {30, 45, 60, 0};
    private static final int[] RENDER_HEIGHTS = {720, 576, 540, 480, 360};
    private static final String[] RENDER_RESOLUTIONS = {
            "720p (Crisp - Default)", "576p (Battery)", "540p (Half-Native)", "480p (Low)", "360p (Extreme / Blurry)"
    };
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

    static int frameRateLimit(android.content.Context context) {
        int value = context.getSharedPreferences(PERFORMANCE_PREFS, MODE_PRIVATE).getInt("max_fps", 30);
        for (int fps : FRAME_RATE_LIMITS) if (fps == value) return fps;
        return 30;
    }

    private static int frameRateLimitIndex(int fps) {
        for (int i = 0; i < FRAME_RATE_LIMITS.length; i++) if (FRAME_RATE_LIMITS[i] == fps) return i;
        return 0;
    }

    static boolean lowPowerAudio(android.content.Context context) {
        return context.getSharedPreferences(PERFORMANCE_PREFS, MODE_PRIVATE).getBoolean("low_power_audio", true);
    }

    static int renderHeight(android.content.Context context) {
        android.content.SharedPreferences prefs = context.getSharedPreferences(PERFORMANCE_PREFS, MODE_PRIVATE);
        if (prefs.contains("render_height")) {
            int height = prefs.getInt("render_height", 720);
            for (int supported : RENDER_HEIGHTS) if (supported == height) return height;
            return 720;
        }
        int height = prefs.getBoolean("battery_resolution", false) ? 576 : 720;
        prefs.edit().putInt("render_height", height).apply();
        return height;
    }

    static boolean performanceOverlay(android.content.Context context) {
        return context.getSharedPreferences(PERFORMANCE_PREFS, MODE_PRIVATE).getBoolean("performance_overlay", false);
    }

    /** The build (date and commit, from tools/build_apk.sh): which APK a log came from. */
    static String buildName(Activity a) {
        try {
            return a.getPackageManager().getPackageInfo(a.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    private String buildProfile() {
        try {
            android.content.pm.ApplicationInfo app = getPackageManager().getApplicationInfo(
                    getPackageName(), android.content.pm.PackageManager.GET_META_DATA);
            return app.metaData.getString("openbf2.build_profile", "");
        } catch (Exception e) {
            return "";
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
        root.setBackgroundColor(Color.rgb(11, 14, 11));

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
        status.setPadding(dp(24), dp(24), dp(24), dp(24));
        status.setBackground(cardBackground());
        root.addView(status);
        copyView = status;

        pick = new Button(this);
        pick.setText("Choose Battlefield 2 folder");
        pick.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_FOLDER));
        LinearLayout.LayoutParams pickParams = new LinearLayout.LayoutParams(-2, -2);
        pickParams.topMargin = dp(8);
        root.addView(pick, pickParams);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(11, 14, 11));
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
        Intent launch = new Intent(this, GameActivity.class);
        launch.putExtra(GameActivity.EXTRA_MAX_FPS, frameRateLimit(this));
        launch.putExtra(GameActivity.EXTRA_LOW_POWER_AUDIO, lowPowerAudio(this));
        launch.putExtra(GameActivity.EXTRA_RENDER_HEIGHT, renderHeight(this));
        launch.putExtra(GameActivity.EXTRA_PERFORMANCE_OVERLAY, performanceOverlay(this));
        startActivity(launch);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (GameActivity.restartPending(this) && hasGame(gameDir(this))) startGame();
    }

    // ---- launcher: bots and weapons for the games the phone hosts (singleplayer, co-op, LAN) --------
    private static final String[][] BOTS = {
        // label, min, max
        {"Number of bots", "0", "63"},
        {"Bot skill (%)", "0", "100"},
    };

    private void launcher() {
        // copies placed over USB get every map size too, and an update repairs older bot layers: in the
        // background (it rewrites level archives), with Play waiting for it
        final boolean mapsPending = !MapSizes.done(game);
        final LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setPadding(16, 8, 16, 8);
        shell.setBackgroundColor(Color.rgb(11, 14, 11));
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setGravity(Gravity.CENTER);
        TextView title = new TextView(this);
        title.setText("OpenBF2");
        title.setTextSize(22);
        title.setTextColor(Color.rgb(200, 160, 64));
        title.setGravity(Gravity.CENTER);
        header.addView(title);
        TextView profile = new TextView(this);
        profile.setText(buildProfile());
        profile.setTextSize(12);
        profile.setTextColor(Color.rgb(150, 158, 150));
        profile.setGravity(Gravity.CENTER);
        header.addView(profile);
        TextView build = new TextView(this);
        build.setText("build " + buildName(this));
        build.setTextColor(Color.GRAY);
        build.setGravity(Gravity.CENTER);
        header.addView(build);
        final TextView summary = new TextView(this);
        summary.setSingleLine(false);
        summary.setMaxLines(2);
        summary.setGravity(Gravity.CENTER);
        summary.setTextColor(Color.rgb(208, 214, 208));
        summary.setBackground(cardBackground());
        summary.setPadding(12, 8, 12, 8);
        header.addView(summary);
        final Runnable[] summaryUpdate = {() -> {}};
        shell.addView(header);

        final LinearLayout[] panels = new LinearLayout[4];
        final Button[] tabs = new Button[4];
        String[] tabNames = {"Play", "Performance", "Controls", "Online & Data"};
        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        ScrollView scroll = new ScrollView(this);
        for (int i = 0; i < panels.length; i++) {
            final int selected = i;
            Button tab = new Button(this);
            tab.setText(tabNames[i]);
            tab.setTextSize(11);
            tab.setAllCaps(false);
            tab.setMinWidth(0);
            tab.setMinimumWidth(0);
            tab.setPadding(dp(8), dp(8), dp(8), dp(8));
            tabs[i] = tab;
            LinearLayout.LayoutParams tabParams = new LinearLayout.LayoutParams(0, -2, 1);
            tabParams.setMargins(dp(2), 0, dp(2), 0);
            tabBar.addView(tab, tabParams);
            tab.setOnClickListener(v -> showTab(panels, tabs, selected, scroll));
        }
        shell.addView(tabBar);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(Color.rgb(11, 14, 11));
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout panelStack = new LinearLayout(this);
        panelStack.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(panelStack);
        for (int i = 0; i < panels.length; i++) {
            panels[i] = new LinearLayout(this);
            panels[i].setOrientation(LinearLayout.VERTICAL);
            panels[i].setGravity(Gravity.CENTER_HORIZONTAL);
            panels[i].setPadding(16, 12, 16, 12);
            panels[i].setBackground(cardBackground());
            LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(-1, -2);
            cardParams.setMargins(0, 8, 0, 8);
            panelStack.addView(panels[i], cardParams);
        }
        showTab(panels, tabs, 0, scroll);
        LinearLayout footer = new LinearLayout(this);
        footer.setPadding(0, 8, 0, 0);
        shell.addView(footer);
        LinearLayout root = panels[0];
        final int[] values = BotSettings.current(game, 15, 50);
        for (int i = 0; i < BOTS.length; i++) {
            final int index = i;
            final int min = Integer.parseInt(BOTS[i][1]), max = Integer.parseInt(BOTS[i][2]);
            values[i] = Math.max(min, Math.min(max, values[i]));
            final TextView label = new TextView(this);
            label.setTextColor(Color.WHITE);
            label.setText(BOTS[i][0] + ": " + values[i]);
            addInfoText(root, label, BOTS[i][0], "Choose " + BOTS[i][0].toLowerCase()
                    + ". Higher bot counts make battles busier and can slow the phone down.");
            SeekBar bar = new SeekBar(this);
            bar.setMax(max - min);
            bar.setProgress(values[i] - min);
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar b, int p, boolean user) {
                    values[index] = p + min;
                    label.setText(BOTS[index][0] + ": " + values[index]);
                    summaryUpdate[0].run();
                }
                @Override public void onStartTrackingTouch(SeekBar b) {}
                @Override public void onStopTrackingTouch(SeekBar b) {}
            });
            LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(-1, -2);
            barParams.bottomMargin = dp(8);
            root.addView(bar, barParams);
        }
        // the game: Battlefield 2 (mods/bf2), the Special Forces expansion (mods/xpack) or any other mod in mods/
        final RadioGroup mods = new RadioGroup(this);
        final String[][] choices = GameActivity.mods(game);
        mods.setOrientation(choices.length > 2 ? RadioGroup.VERTICAL : RadioGroup.HORIZONTAL);
        final String current = GameActivity.mod(game);
        TextView modLabel = new TextView(this);
        modLabel.setTextColor(Color.WHITE);
        modLabel.setText("Game or mod");
        addInfoText(root, modLabel, "Game or mod", "Select Battlefield 2, Special Forces, or an installed mod. Some mods may use more memory or run less smoothly than the base game.");
        for (int i = 0; i < choices.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(100 + i);
            r.setText(choices[i][1]);
            r.setTextColor(Color.WHITE);
            r.setChecked(choices[i][0].equals(current));
            r.setOnCheckedChangeListener((button, checked) -> {
                if (checked) summaryUpdate[0].run();
            });
            mods.addView(r);
        }
        root.addView(mods);
        final CheckBox unlocks = new CheckBox(this);
        unlocks.setText("All weapons unlocked (every kit's second weapon, offline and LAN)");
        unlocks.setTextColor(Color.WHITE);
        unlocks.setChecked(Unlocks.enabled(game));   // on by default
        addInfoCheck(root, unlocks, "Unlock the second weapon for each kit in offline and LAN games. This has no meaningful battery or performance cost; leave it off for the standard weapon unlocks.");
        root = panels[3];
        // internet play: the community service the game's GameSpy names are looked up under (Online.java)
        choice(root, "Online service",
                Online.NAMES, Online.current(game),
                v -> Online.set(game, v));
        final CheckBox hostOnline = new CheckBox(this);
        hostOnline.setText("Create Local makes internet games (requires Wi-Fi and router port forwarding)");
        hostOnline.setTextColor(Color.WHITE);
        hostOnline.setChecked(Online.hostOnInternet(game));
        hostOnline.setOnCheckedChangeListener((b, on) -> Online.setHostOnInternet(game, on));
        addInfoCheck(root, hostOnline, "Advertise locally hosted games online. This needs Wi-Fi and router port forwarding; it does not work over mobile data.");
        TextView keyInfo = new TextView(this);
        keyInfo.setTextColor(Color.WHITE);
        keyInfo.setPadding(0, 16, 0, 0);
        keyInfo.setText("CD keys");
        addInfoText(root, keyInfo, "CD keys", "Enter your own 20-character key for servers that check keys. Empty fields use the random key generated for this app.");
        final File keyDir = CdKeys.dataDir(getFilesDir());
        CdKeys.ensure(keyDir);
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
        root = panels[0];
        final CheckBox intros = new CheckBox(this);
        intros.setText("Play the intro videos");
        intros.setTextColor(Color.WHITE);
        final File introMark = new File(game, ".play-intros");
        intros.setChecked(introMark.exists());
        addInfoCheck(root, intros, "Play the game's introduction videos at startup. They add startup time and a little battery use; turn them off to get to the game faster.");
        root = panels[1];
        // graphics quality: texture size decides whether a large map fits in the phone's memory
        TextView graphicsLabel = new TextView(this);
        graphicsLabel.setTextColor(Color.WHITE);
        graphicsLabel.setText("Graphics");
        addInfoText(root, graphicsLabel, "Graphics", "Lower graphics quality uses smaller textures and less memory. Choose Medium for sharper textures if your phone has room.");
        final RadioGroup graphics = new RadioGroup(this);
        graphics.setOrientation(RadioGroup.HORIZONTAL);
        final int graphicsNow = Graphics.current(game);
        for (int i = 0; i < Graphics.NAMES.length; i++) {
            RadioButton r = new RadioButton(this);
            r.setId(200 + i);
            r.setText(Graphics.NAMES[i]);
            r.setTextColor(Color.WHITE);
            r.setChecked(i == graphicsNow);
            graphics.addView(r);
        }
        root.addView(graphics);
        final Runnable[] activePresetUpdate = {() -> {}};
        final int[] frameRateLimit = {frameRateLimit(this)};
        RadioGroup fpsOptions = choice(root, "Frame Rate Limit",
                new String[] {"30", "45", "60", "Unlimited"}, frameRateLimitIndex(frameRateLimit[0]),
                v -> {
                    frameRateLimit[0] = FRAME_RATE_LIMITS[v];
                    activePresetUpdate[0].run();
                    summaryUpdate[0].run();
                });
        final CheckBox lowPowerAudio = check(root, "Low-Power Audio", lowPowerAudio(this));
        TextView resolutionLabel = new TextView(this);
        resolutionLabel.setTextColor(Color.WHITE);
        resolutionLabel.setText("Render Resolution");
        addInfoText(root, resolutionLabel, "Render Resolution", optionHelp("Render Resolution"));
        Spinner renderResolution = new Spinner(this);
        ArrayAdapter<String> resolutionAdapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item,
                RENDER_RESOLUTIONS) {
            private TextView style(TextView item) {
                item.setTextColor(Color.WHITE);
                item.setPadding(dp(12), dp(10), dp(12), dp(10));
                item.setBackground(cardBackground());
                return item;
            }

            @Override public View getView(int position, View convertView, android.view.ViewGroup parent) {
                TextView item = style(convertView instanceof TextView ? (TextView) convertView : new TextView(SetupActivity.this));
                item.setText(getItem(position));
                return item;
            }

            @Override public View getDropDownView(int position, View convertView, android.view.ViewGroup parent) {
                TextView item = style(convertView instanceof TextView ? (TextView) convertView : new TextView(SetupActivity.this));
                item.setText(getItem(position));
                return item;
            }
        };
        renderResolution.setAdapter(resolutionAdapter);
        int selectedHeight = renderHeight(this);
        for (int i = 0; i < RENDER_HEIGHTS.length; i++)
            if (RENDER_HEIGHTS[i] == selectedHeight) renderResolution.setSelection(i);
        renderResolution.setBackground(cardBackground());
        renderResolution.setPopupBackgroundDrawable(cardBackground());
        root.addView(renderResolution);
        final CheckBox performanceOverlay = new CheckBox(this);
        performanceOverlay.setText("Performance Overlay (FPS / Frame Time / Temp / RAM)");
        performanceOverlay.setTextColor(Color.WHITE);
        performanceOverlay.setChecked(performanceOverlay(this));
        addInfoCheck(root, performanceOverlay, "Show live frame rate, frame time, battery temperature, and this game's resident memory while playing. Updates once per second; off by default.");
        performanceOverlay.setOnCheckedChangeListener((b, on) -> summaryUpdate[0].run());
        lowPowerAudio.setOnCheckedChangeListener((b, on) -> {
            activePresetUpdate[0].run();
            summaryUpdate[0].run();
        });
        graphics.setOnCheckedChangeListener((g, id) -> {
            activePresetUpdate[0].run();
            summaryUpdate[0].run();
        });
        renderResolution.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                activePresetUpdate[0].run();
                summaryUpdate[0].run();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });
        TextView presetLabel = new TextView(this);
        presetLabel.setTextColor(Color.WHITE);
        presetLabel.setText("Quick presets");
        addInfoText(root, presetLabel, "Performance presets", "Presets update graphics, frame rate, audio mode, and resolution together. Change any setting to make a custom setup.");
        LinearLayout presetRow = new LinearLayout(this);
        presetRow.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(presetRow);
        Button[] presetButtons = new Button[3];
        int[] activePreset = {-1};
        String[] presetNames = {"Battery Saver", "Balanced", "Performance"};
        Runnable updateActivePreset = () -> {
            int preset = graphics.getCheckedRadioButtonId() - 200;
            boolean low = preset >= 0 && preset < Graphics.NAMES.length && "Low".equalsIgnoreCase(Graphics.NAMES[preset]);
            boolean medium = preset >= 0 && preset < Graphics.NAMES.length && "Medium".equalsIgnoreCase(Graphics.NAMES[preset]);
            int height = RENDER_HEIGHTS[renderResolution.getSelectedItemPosition()];
            int match = low && frameRateLimit[0] == 30 && lowPowerAudio.isChecked() && height == 576 ? 0
                    : low && frameRateLimit[0] == 30 && lowPowerAudio.isChecked() && height == 720 ? 1
                    : medium && frameRateLimit[0] == 60 && !lowPowerAudio.isChecked() && height == 720 ? 2 : -1;
            activePreset[0] = match;
            for (int i = 0; i < presetButtons.length; i++) {
                presetButtons[i].setText((i == match ? "✓ " : "") + presetNames[i]);
                presetButtons[i].setTextColor(i == match ? Color.rgb(11, 14, 11) : Color.WHITE);
                presetButtons[i].setBackground(i == match ? goldBackground() : cardBackground());
            }
        };
        activePresetUpdate[0] = updateActivePreset;
        Runnable updateActivePresetHook = () -> activePresetUpdate[0].run();
        for (int i = 0; i < presetButtons.length; i++) {
            final int preset = i;
            Button button = new Button(this);
            presetButtons[i] = button;
            button.setText(presetNames[i]);
            button.setTextSize(10);
            button.setAllCaps(false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setPadding(dp(8), dp(8), dp(8), dp(8));
            LinearLayout.LayoutParams presetParams = new LinearLayout.LayoutParams(0, -2, 1);
            presetParams.setMargins(dp(2), 0, dp(2), 0);
            presetRow.addView(button, presetParams);
            button.setOnClickListener(v -> {
                if (preset == 2) {
                    graphics.check(200 + graphicsIndex("Medium"));
                    fpsOptions.check(fpsOptions.getChildAt(2).getId());
                    lowPowerAudio.setChecked(false);
                    renderResolution.setSelection(0);
                } else {
                    graphics.check(200 + graphicsIndex("Low"));
                    fpsOptions.check(fpsOptions.getChildAt(0).getId());
                    lowPowerAudio.setChecked(true);
                    renderResolution.setSelection(preset == 0 ? 1 : 0);
                }
                updateActivePresetHook.run();
                summaryUpdate[0].run();
            });
        }
        updateActivePresetHook.run();
        summaryUpdate[0] = () -> {
            int modIndex = mods.getCheckedRadioButtonId() - 100;
            String modName = modIndex >= 0 && modIndex < choices.length ? choices[modIndex][1] : "BF2";
            int graphicsIndex = graphics.getCheckedRadioButtonId() - 200;
            String graphicsName = graphicsIndex >= 0 && graphicsIndex < Graphics.NAMES.length ? Graphics.NAMES[graphicsIndex] : "Default";
            String presetName = activePreset[0] < 0 ? "Custom" : presetNames[activePreset[0]];
            summary.setText(modName + " · " + frameRateLimit[0] + " FPS · "
                    + RENDER_HEIGHTS[renderResolution.getSelectedItemPosition()] + "p · "
                    + graphicsName + " · " + values[0] + " bots · skill " + values[1] + "% · " + presetName
                    + (performanceOverlay.isChecked() ? " · Overlay" : ""));
        };
        summaryUpdate[0].run();
        // touch controls (FpsPad)
        root = panels[2];
        final TouchSettings touch = TouchSettings.load(this);
        TextView touchLabel = new TextView(this);
        touchLabel.setTextColor(Color.rgb(200, 160, 64));
        touchLabel.setPadding(0, 24, 0, 0);
        touchLabel.setText("Touch controls (only the buttons that work right now are shown and MORE holds every other "
                + "key; on the spawn and commander screens tap to click, R-CLICK gives orders)");
        addInfoText(root, touchLabel, "Touch controls", "Configure how the on-screen controls look and behave. Changes are saved for your next game.");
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
        addInfoCheck(root, voice, "Enable in-game voice chat. Android will ask for microphone permission. It has a small battery and network cost while used; disable it if you do not use voice.");
        voiceBox = voice;
        voiceSettings = touch;
        TextView padHelp = new TextView(this);
        padHelp.setTextColor(Color.LTGRAY);
        padHelp.setText("Gamepad: left stick move (click: sprint), right stick look or aim, RT fire, LT aim, A jump, "
                + "B crouch, X reload, Y enter/exit, LB radio (hold, aim, RT to send), RB next weapon, right stick "
                + "click camera, d-pad prone / pick up kit / squad orders / map, Start menu, Select score. In menus "
                + "and on the spawn screen the sticks move the pointer, A or RT clicks, B goes back, X is Enter. A "
                + "mouse and a keyboard work as on a PC.");
        addInfoText(root, padHelp, "Gamepad guide", "A short guide to the standard gamepad bindings. A keyboard and mouse also work in menus and gameplay.");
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
        addInfoAction(root, resetLayout, "Restore the default touch HUD layout. This does not reset the other touch settings.");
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
                    showTab(panels, tabs, 3, scroll);
                    keyFields[i].requestFocus();
                    return;
                }
                boolean wasOwn = CdKeys.own(keyDir, i) != null;
                if (key != null || wasOwn) CdKeys.setOwn(keyDir, i, key);
            }
            touch.save(this);
            BotSettings.apply(game, values[0], values[1]);
            ModPython.apply(game);
            int quality = graphics.getCheckedRadioButtonId() - 200;
            Graphics.set(game, quality >= 0 && quality < Graphics.NAMES.length ? quality : Graphics.DEFAULT);
            getSharedPreferences(PERFORMANCE_PREFS, MODE_PRIVATE).edit()
                    .putInt("max_fps", frameRateLimit[0])
                    .putBoolean("low_power_audio", lowPowerAudio.isChecked())
                    .putInt("render_height", RENDER_HEIGHTS[renderResolution.getSelectedItemPosition()])
                    .putBoolean("performance_overlay", performanceOverlay.isChecked())
                    .commit();
            int picked = mods.getCheckedRadioButtonId() - 100;
            GameActivity.setMod(game, picked >= 0 && picked < choices.length ? choices[picked][0] : "bf2");
            Unlocks.set(game, unlocks.isChecked());
            try {
                if (intros.isChecked()) new FileOutputStream(introMark).close(); else introMark.delete();
            } catch (Exception ignored) {
            }
            startGame();
        });
        play.setTextSize(18);
        play.setTextColor(Color.rgb(11, 14, 11));
        play.setBackground(goldBackground());
        footer.addView(play, new LinearLayout.LayoutParams(-1, -2));
        Button again = new Button(this);
        again.setText("Import the game files again");
        again.setOnClickListener(v -> {
            new File(game, ".copying").mkdirs();   // hasGame() is false until a new copy completes
            recreate();
        });
        root = panels[3];
        addInfoAction(root, again, "Re-import the game files from a folder you choose. This replaces the current game data.");
        Button maps = new Button(this);
        maps.setText(MAPS_LABEL);
        maps.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), PICK_MAPS));
        addInfoAction(root, maps, "Add map folders to your installed game. The launcher prepares bot navigation where possible.");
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
        addInfoAction(root, modsAdd, "Import a mod from a folder or archive. Newly imported mods appear in the Play tab.");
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
        addInfoAction(root, onlineMaps, "Import original online map files from the OpenBF2 online-maps archive.");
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
        setContentView(shell);
    }

    private interface IntSink { void set(int value); }

    /** A labelled slider from min to max showing its value. */
    private void slider(LinearLayout root, final String name, final int min, int max, int value, final IntSink sink) {
        final TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        value = Math.max(min, Math.min(max, value));
        label.setText(name + ": " + value);
        addInfoText(root, label, name, optionHelp(name));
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

    /** A labelled row of 2-3 options; the sink gets the index of the chosen one. */
    private RadioGroup choice(LinearLayout root, String name, String[] options, int value, final IntSink sink) {
        TextView label = new TextView(this);
        label.setTextColor(Color.WHITE);
        label.setText(name);
        addInfoText(root, label, name, optionHelp(name));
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
        LinearLayout.LayoutParams groupParams = new LinearLayout.LayoutParams(-1, -2);
        groupParams.bottomMargin = dp(8);
        root.addView(group, groupParams);
        return group;
    }

    private CheckBox check(LinearLayout root, String text, boolean checked) {
        CheckBox box = new CheckBox(this);
        box.setText(text);
        box.setTextColor(Color.WHITE);
        box.setChecked(checked);
        addInfoCheck(root, box, optionHelp(text));
        return box;
    }

    private void addInfoText(LinearLayout parent, TextView label, String title, String message) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        label.setTextColor(label.getCurrentTextColor() == Color.BLACK ? Color.WHITE : label.getCurrentTextColor());
        row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(infoButton(title, message));
        addSpacedRow(parent, row);
    }

    private void addInfoCheck(LinearLayout parent, CheckBox box, String message) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(box, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(infoButton(box.getText().toString(), message));
        addSpacedRow(parent, row);
    }

    private void addInfoAction(LinearLayout parent, Button action, String message) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(action, new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(infoButton(action.getText().toString(), message));
        addSpacedRow(parent, row);
    }

    private void addSpacedRow(LinearLayout parent, View row) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(6);
        parent.addView(row, params);
    }

    private Button infoButton(String title, String message) {
        Button info = new Button(this);
        info.setText("ⓘ");
        info.setTextSize(17);
        info.setAllCaps(false);
        info.setMinWidth(0);
        info.setMinimumWidth(0);
        info.setMinHeight(0);
        info.setMinimumHeight(0);
        info.setPadding(dp(10), dp(1), dp(10), dp(1));
        info.setContentDescription("Information about " + title);
        info.setTextColor(Color.rgb(200, 160, 64));
        info.setBackground(cardBackground());
        LinearLayout.LayoutParams infoParams = new LinearLayout.LayoutParams(dp(38), dp(38));
        infoParams.leftMargin = dp(8);
        info.setLayoutParams(infoParams);
        info.setOnClickListener(v -> {
            TextView dialogTitle = new TextView(this);
            dialogTitle.setText(title);
            dialogTitle.setTextSize(20);
            dialogTitle.setTextColor(Color.rgb(200, 160, 64));
            dialogTitle.setPadding(dp(24), dp(20), dp(24), dp(12));
            android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                    .setCustomTitle(dialogTitle)
                    .setMessage(message)
                    .setPositiveButton("Got it", null)
                    .create();
            dialog.setOnShowListener(ignored -> {
                dialog.getWindow().setBackgroundDrawable(cardBackground());
                dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setTextColor(Color.rgb(200, 160, 64));
                TextView dialogMessage = dialog.findViewById(android.R.id.message);
                if (dialogMessage != null) dialogMessage.setTextColor(Color.rgb(208, 214, 208));
            });
            dialog.show();
        });
        return info;
    }

    private String optionHelp(String name) {
        String lower = name.toLowerCase();
        if (lower.contains("bot skill"))
            return "Set how capable the bots are. Higher skill makes opponents more challenging and can make matches busier; lower skill is easier.";
        if (lower.contains("number of bots"))
            return "Choose how many bots join a match. More bots make battles busier and can reduce performance or use more battery; use fewer for cooler, smoother play.";
        if (lower.contains("fps") || lower.contains("frame rate"))
            return "This limits how many frames the game draws each second. Lower limits use less battery and keep the phone cooler; raise it for smoother motion.";
        if (lower.contains("audio"))
            return "Low-power audio reduces audio processing and can save a little battery. Turn it off if you prefer the standard audio mode.";
        if (lower.contains("resolution"))
            return "Choose the fullscreen render height. Lower resolutions draw fewer pixels and can improve battery life and performance; higher resolutions look sharper.";
        if (lower.contains("touch control"))
            return "Shown keeps touch buttons visible, Auto hides them when another input device is used, and Hidden disables on-screen controls.";
        if (lower.contains("button visibility") || lower.contains("opacity"))
            return "Adjust how visible the touch buttons are. Lower visibility makes more of the game visible; raise it if buttons are hard to see.";
        if (lower.contains("button size"))
            return "Adjust touch button size. Larger controls are easier to tap but cover more of the screen.";
        if (lower.contains("vibrate") || lower.contains("haptic"))
            return "Vibration gives feedback when you press a button, but uses a little extra battery. Turn it off to avoid vibration.";
        if (lower.contains("spread"))
            return "Adjust the weapon spread for your shots. Lower values make your weapon more accurate; raise it toward 100 to keep the game's normal spread.";
        if (lower.contains("wpn tap"))
            return "Choose whether the weapon button switches to the previous or next weapon. Pick the direction that matches how you cycle weapons.";
        if (lower.contains("vehicle") || lower.contains("aiming in tanks"))
            return "Choose how you aim while using a vehicle. Stick mode uses the look stick; Drag lets you aim by dragging on the screen. Choose whichever feels easier.";
        if (lower.contains("invert flight"))
            return "Choose whether pushing the flight stick up raises or lowers the aircraft nose. Enable it if you prefer the opposite direction.";
        if (lower.contains("flight"))
            return "Adjust aircraft control response. Higher speed reacts more quickly but can be harder to steer; choose a lower value if control feels too sensitive.";
        if (lower.contains("heli") || lower.contains("helicopter"))
            return "Choose how helicopter controls tilt and level. Enable tilt if you prefer the right stick to lean the aircraft; disable it for direct turning.";
        if (lower.contains("turret"))
            return "Adjust how quickly a turret moves. Higher values turn faster; lower values can make precise aiming easier.";
        if (lower.contains("aim button"))
            return "Choose whether aiming stays active while you hold the button or toggles on and off. Toggle is convenient; Hold gives direct control.";
        if (lower.contains("crouch"))
            return "When enabled, one press crouches and another stands up. Disable it to crouch only while holding the button.";
        if (lower.contains("zoom back"))
            return "Automatically zoom in again after a bolt-action shot. Enable it if you want to stay aimed; disable it to choose when to zoom.";
        if (lower.contains("reload"))
            return "Automatically reload when a gun's magazine is empty. Enable it for convenience; disable it if you prefer to reload manually.";
        if (lower.contains("forward lock"))
            return "Lets you use the top part of the movement stick for continuous forward movement. Enable it if you want less thumb pressure while moving.";
        if (lower.contains("pedal"))
            return "Use dedicated on-screen pedals for vehicle or aircraft movement. Enable this for separate throttle, brake, climb, or rudder controls.";
        if (lower.contains("left fire"))
            return "Shows a left-side fire button in seats where movement controls are unavailable. Enable it if that makes firing easier.";
        if (lower.contains("control hints"))
            return "Shows control legends and one-time tips. Enable it while learning the controls; turn it off when you no longer need reminders.";
        if (lower.contains("hold") || lower.contains("press"))
            return "Adjust how long a button must be pressed before its action occurs. Longer timings help avoid accidental presses; shorter timings respond sooner.";
        if (lower.contains("online"))
            return "Choose the service used to find internet servers. Choose Off for LAN only; LAN play is available with any setting.";
        if (lower.contains("aim") || lower.contains("look") || lower.contains("stick") || lower.contains("speed"))
            return "Adjust this control to match your comfort and device. Higher sensitivity or speed responds faster but may be harder to control; it has no meaningful battery or performance effect.";
        return "This changes " + name + ". It has little effect on battery life or performance. Enable it if you want this behavior; otherwise leave it off. You can change it later.";
    }

    private GradientDrawable cardBackground() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.rgb(20, 25, 20));
        shape.setCornerRadius(12);
        shape.setStroke(1, Color.rgb(42, 51, 42));
        return shape;
    }

    private GradientDrawable goldBackground() {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(Color.rgb(200, 160, 64));
        shape.setCornerRadius(10);
        return shape;
    }

    private void showTab(LinearLayout[] panels, Button[] tabs, int selected, ScrollView scroll) {
        scroll.scrollTo(0, 0);
        for (int i = 0; i < panels.length; i++) {
            panels[i].setVisibility(i == selected ? View.VISIBLE : View.GONE);
            tabs[i].setTextColor(i == selected ? Color.rgb(200, 160, 64) : Color.rgb(208, 214, 208));
            tabs[i].setBackground(i == selected ? cardBackground() : null);
        }
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private int graphicsIndex(String name) {
        for (int i = 0; i < Graphics.NAMES.length; i++)
            if (Graphics.NAMES[i].equalsIgnoreCase(name)) return i;
        return Graphics.DEFAULT;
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
