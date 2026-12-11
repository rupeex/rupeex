package com.rupeex.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.widget.ArrayAdapter;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.slider.Slider;
import com.google.android.material.switchmaterial.SwitchMaterial;

import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.core.device.detector.DeviceDetector.DeviceInfo;
import com.rupeex.core.graphics.tiers.GraphicsTier;
import com.rupeex.core.ui.AppLang;

import com.rupeex.R;
import com.rupeex.core.ui.WiiSound;

/**
 * Ajustes de RupeeX.
 * Permite al usuario elegir: claves (prod.keys), gráficos, driver GPU,
 * controles en pantalla con transparencia y tamaño, vibración.
 */
public class RupeeXSettingsActivity extends BaseActivity {

    public static final String PREFS_NAME = "rupeex_settings";
    public static final String PREF_GRAPHICS = "graphics_tier";
    /** Pestaña inicial de la biblioteca: 0 bien, 1 regular, 2 difícil, 3 XCI/NSP. */
    public static final String PREF_DEFAULT_TAB = "default_library_tab";
    public static final String PREF_DRIVER = "gpu_driver";
    /** Carpeta interna (files/drivers/custom) del driver importado (Turnip/PanVK), si lo hay. */
    public static final String PREF_CUSTOM_DRIVER_DIR = "custom_driver_dir";
    public static final String PREF_CUSTOM_DRIVER_NAME = "custom_driver_name";
    public static final String PREF_KEYS_URI = "keys_uri";
    public static final String PREF_KEYS_NAME = "keys_name";
    public static final String PREF_CONTROLS_ENABLED = "controls_enabled";
    public static final String PREF_CONTROLS_ALPHA = "controls_alpha";
    public static final String PREF_CONTROLS_SIZE = "controls_size";
    public static final String PREF_VIBRATION = "vibration";
    // Biblioteca (como el launcher original: carpetas de add-ons, packs y firmware)
    public static final String PREF_ADDONS_URI = "addons_uri";
    public static final String PREF_ADDONS_NAME = "addons_name";
    public static final String PREF_BUILD_URI = "build_uri";
    public static final String PREF_BUILD_NAME = "build_name";
    public static final String PREF_FIRMWARE_URI = "firmware_uri";
    public static final String PREF_FIRMWARE_NAME = "firmware_name";
    public static final String PREF_DIRECT_NSP = "direct_nsp";
    /** Carpeta de juegos de la biblioteca (la misma clave que usa la pantalla principal). */
    public static final String PREF_GAMES_FOLDER = "games_folder_uri";
    public static final String PREF_GAMES_FOLDER_NAME = "games_folder_name";
    // Motor del juego (variables DM_* reales del host)
    public static final String PREF_FPS_CAP = "fps_cap";
    public static final String PREF_RES_SCALE = "res_scale";
    public static final String PREF_RAM_SAVER = "ram_saver";
    public static final String PREF_DEADZONE = "pad_deadzone";
    public static final String PREF_MOTION = "motion";
    public static final String PREF_MIX_AUDIO = "mix_audio";
    public static final String PREF_KEEP_SCREEN_ON = "keep_screen_on";
    /** Pestana abierta de Ajustes: 0 General, 1 Carpetas y claves, 2 Graficos y rendimiento, 3 Controles. */
    public static final String PREF_SETTINGS_TAB = "settings_tab";

    private DeviceInfo deviceInfo;
    private Spinner spinnerGraphics;
    private Spinner spinnerDriver;
    private TextView tvGraphicsDesc;
    private TextView tvDriverDesc;
    private TextView tvDriverStatus;
    private TextView tvDriverCurrent;
    private MaterialButton btnImportDriver;
    private TextView tvKeysStatus;
    private SwitchMaterial switchControls;
    private SwitchMaterial switchVibration;
    private Slider sliderTransparency;
    private Slider sliderSize;
    private TextView tvTransparencyValue;
    private TextView tvSizeValue;
    private TextView tvAddonsStatus;
    private TextView tvBuildStatus;
    private TextView tvFirmwareStatus;
    private TextView tvGamesFolderStatus;

    private final ActivityResultLauncher<Intent> keysPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        getContentResolver().takePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        // Como el launcher original: copia las claves a files/keys/prod.keys
                        copyKeysToInternal(uri);
                        String name = getFileName(uri);
                        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                        prefs.edit()
                                .putString(PREF_KEYS_URI, uri.toString())
                                .putString(PREF_KEYS_NAME, name)
                                .apply();
                        tvKeysStatus.setText(getString(R.string.settings_keys_loaded_fmt, name));
                        Toast.makeText(this, getString(R.string.settings_keys_saved_fmt, name), Toast.LENGTH_SHORT).show();
                    }
                }
            });

    private final ActivityResultLauncher<Intent> driverPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        importDriverZip(uri);
                    }
                }
            });

    private final ActivityResultLauncher<Intent> addonsPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) {
                    handleFolderPick(result.getData().getData(), PREF_ADDONS_URI, PREF_ADDONS_NAME,
                            tvAddonsStatus, getString(R.string.folder_status_fmt, getString(R.string.settings_addons_short), ""));
                }
            });

    private final ActivityResultLauncher<Intent> buildPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) {
                    handleFolderPick(result.getData().getData(), PREF_BUILD_URI, PREF_BUILD_NAME,
                            tvBuildStatus, getString(R.string.folder_status_fmt, "Packs", ""));
                }
            });

    private final ActivityResultLauncher<Intent> firmwarePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) {
                    handleFolderPick(result.getData().getData(), PREF_FIRMWARE_URI, PREF_FIRMWARE_NAME,
                            tvFirmwareStatus, getString(R.string.folder_status_fmt, "Firmware", ""));
                    extractFirmwareFonts(result.getData().getData());
                }
            });

    private final ActivityResultLauncher<Intent> gamesFolderPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) {
                    handleFolderPick(result.getData().getData(), PREF_GAMES_FOLDER,
                            PREF_GAMES_FOLDER_NAME, tvGamesFolderStatus,
                            getString(R.string.settings_games_folder_title) + ": ");
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_settings);

        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(getString(R.string.settings_title));
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);

        setupSettingsTabs(prefs);

        // Detectar dispositivo
        DeviceDetector detector = new DeviceDetector(this);
        deviceInfo = detector.detect();

        // --- CLAVES ---
        tvKeysStatus = findViewById(R.id.tv_keys_status);
        String savedKeysName = prefs.getString(PREF_KEYS_NAME, null);
        if (savedKeysName != null) {
            tvKeysStatus.setText(getString(R.string.settings_keys_loaded_fmt, savedKeysName));
        }

        MaterialButton btnSelectKeys = findViewById(R.id.btn_select_keys);
        btnSelectKeys.setOnClickListener(v -> openKeysPicker());

        // --- GRÁFICOS ---
        spinnerGraphics = findViewById(R.id.spinner_graphics);
        tvGraphicsDesc = findViewById(R.id.tv_graphics_desc);

        String[] graphicsOptions = {
                getString(R.string.graphics_low) + getString(R.string.graphics_recommended_suffix),
                getString(R.string.graphics_medium),
                getString(R.string.graphics_high) + getString(R.string.graphics_powerful_suffix)
        };
        ArrayAdapter<String> graphicsAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, graphicsOptions);
        graphicsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerGraphics.setAdapter(graphicsAdapter);

        String savedGraphics = prefs.getString(PREF_GRAPHICS, null);
        int graphicsIndex = 0;
        if (savedGraphics != null) {
            try {
                graphicsIndex = GraphicsTier.valueOf(savedGraphics).ordinal();
            } catch (Exception e) {
                graphicsIndex = 0;
            }
        } else {
            // Sin guardado: BAJO siempre por defecto (maximo FPS / minima latencia,
            // como pide RupeeX); el usuario puede subirlo en este mismo ajuste.
            graphicsIndex = 0;
        }
        spinnerGraphics.setSelection(graphicsIndex);
        updateGraphicsDesc(graphicsIndex);

        spinnerGraphics.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                GraphicsTier tier = GraphicsTier.values()[position];
                prefs.edit().putString(PREF_GRAPHICS, tier.name()).apply();
                updateGraphicsDesc(position);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        // --- BIBLIOTECA: pestaña inicial ---
        Spinner spinnerDefaultTab = findViewById(R.id.spinner_default_tab);
        TextView tvDefaultTabDesc = findViewById(R.id.tv_default_tab_desc);
        String[] tabOptions = {
                getString(R.string.filter_long_good),
                getString(R.string.filter_long_fair),
                getString(R.string.filter_long_bad),
                getString(R.string.filter_long_archive)
        };
        String[] tabDescs = {
                getString(R.string.tab_desc_good),
                getString(R.string.tab_desc_fair),
                getString(R.string.tab_desc_bad),
                getString(R.string.tab_desc_archive)
        };
        ArrayAdapter<String> tabAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, tabOptions);
        tabAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerDefaultTab.setAdapter(tabAdapter);
        int savedTab = prefs.getInt(PREF_DEFAULT_TAB, 0);
        if (savedTab < 0 || savedTab > 3) savedTab = 0;
        spinnerDefaultTab.setSelection(savedTab);
        tvDefaultTabDesc.setText(tabDescs[savedTab]);
        spinnerDefaultTab.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                prefs.edit().putInt(PREF_DEFAULT_TAB, position).apply();
                tvDefaultTabDesc.setText(tabDescs[position]);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        // --- IDIOMA ---
        Spinner spinnerLanguage = findViewById(R.id.spinner_language);
        String[] langOptions = {
                getString(R.string.settings_lang_system),
                getString(R.string.settings_lang_es),
                getString(R.string.settings_lang_en)
        };
        String[] langValues = {"system", "es", "en"};
        ArrayAdapter<String> langAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, langOptions);
        langAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerLanguage.setAdapter(langAdapter);
        String savedLang = AppLang.selected(this);
        int langIndex = 0;
        for (int i = 0; i < langValues.length; i++) if (langValues[i].equals(savedLang)) langIndex = i;
        spinnerLanguage.setSelection(langIndex);
        spinnerLanguage.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                String v = langValues[position];
                if (v.equals(AppLang.selected(RupeeXSettingsActivity.this))) return;
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                        .putString(AppLang.PREF_LANGUAGE, v).apply();
                AppLang.applyDefault(RupeeXSettingsActivity.this);
                recreate();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        // --- DRIVER GPU ---
        spinnerDriver = findViewById(R.id.spinner_driver);
        tvDriverDesc = findViewById(R.id.tv_driver_desc);
        tvDriverStatus = findViewById(R.id.tv_driver_status);
        tvDriverCurrent = findViewById(R.id.tv_driver_current);
        btnImportDriver = findViewById(R.id.btn_import_driver);
        btnImportDriver.setOnClickListener(v -> openDriverPicker());

        String[] driverOptions = {
                getString(R.string.settings_driver_system_opt),
                getString(R.string.settings_driver_custom_opt)
        };
        ArrayAdapter<String> driverAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, driverOptions);
        driverAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerDriver.setAdapter(driverAdapter);

        String savedDriver = prefs.getString(PREF_DRIVER, "system");
        // Compatibilidad: el antiguo valor "turnip" solo cargaba si habia driver instalado.
        boolean hasCustom = installedCustomDriverDir() != null;
        int driverIndex = ("custom".equals(savedDriver) || "turnip".equals(savedDriver)) && hasCustom ? 1 : 0;
        spinnerDriver.setSelection(driverIndex);
        updateDriverDesc(driverIndex);
        updateDriverStatus();

        spinnerDriver.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                String driver = position == 1 ? "custom" : "system";
                prefs.edit().putString(PREF_DRIVER, driver).apply();
                updateDriverDesc(position);
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        // --- INFO DEL DISPOSITIVO ---
        TextView tvInfo = findViewById(R.id.tv_device_info);
        tvInfo.setText(getString(R.string.device_card_fmt,
                deviceInfo.manufacturer, deviceInfo.model,
                deviceInfo.cpuArchitecture, deviceInfo.cpuCores,
                deviceInfo.gpu, deviceInfo.ramTotalMb,
                deviceInfo.vulkanVersion, deviceInfo.tier,
                getString(R.string.graphics_low)));

        MaterialButton btnShareInfo = findViewById(R.id.btn_share_device_info);
        if (btnShareInfo != null) {
            btnShareInfo.setOnClickListener(v -> {
                WiiSound.click(this);
                String text = tvInfo.getText().toString();
                Intent share = new Intent(Intent.ACTION_SEND);
                share.setType("text/plain");
                share.putExtra(Intent.EXTRA_TEXT, text);
                try {
                    startActivity(Intent.createChooser(share, getString(R.string.settings_share_device_info)));
                } catch (Exception e) {
                    Toast.makeText(this, getString(R.string.donate_paypal_open_failed), Toast.LENGTH_SHORT).show();
                }
            });
        }

        // --- CONTROLES EN PANTALLA ---
        switchControls = findViewById(R.id.switch_on_screen_controls);
        switchVibration = findViewById(R.id.switch_vibration);
        sliderTransparency = findViewById(R.id.slider_transparency);
        sliderSize = findViewById(R.id.slider_button_size);
        tvTransparencyValue = findViewById(R.id.tv_transparency_value);
        tvSizeValue = findViewById(R.id.tv_size_value);

        switchControls.setChecked(prefs.getBoolean(PREF_CONTROLS_ENABLED, true));
        switchVibration.setChecked(prefs.getBoolean(PREF_VIBRATION, true));

        float savedAlpha = prefs.getFloat(PREF_CONTROLS_ALPHA, 0.7f);
        sliderTransparency.setValue(savedAlpha * 100f);
        tvTransparencyValue.setText(Math.round(savedAlpha * 100) + "%");

        float savedSize = prefs.getFloat(PREF_CONTROLS_SIZE, 0.5f);
        sliderSize.setValue(savedSize * 100f);
        tvSizeValue.setText(sizeLabel(savedSize));

        switchControls.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_CONTROLS_ENABLED, isChecked).apply());

        switchVibration.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_VIBRATION, isChecked).apply());

        sliderTransparency.addOnChangeListener((slider, value, fromUser) -> {
            tvTransparencyValue.setText(Math.round(value) + "%");
            prefs.edit().putFloat(PREF_CONTROLS_ALPHA, value / 100f).apply();
        });

        sliderSize.addOnChangeListener((slider, value, fromUser) -> {
            tvSizeValue.setText(sizeLabel(value / 100f));
            prefs.edit().putFloat(PREF_CONTROLS_SIZE, value / 100f).apply();
        });

        // --- BIBLIOTECA (carpetas de add-ons, packs y firmware) ---
        tvAddonsStatus = findViewById(R.id.tv_addons_status);
        tvBuildStatus = findViewById(R.id.tv_build_status);
        tvFirmwareStatus = findViewById(R.id.tv_firmware_status);

        String addonsName = prefs.getString(PREF_ADDONS_NAME, null);
        if (addonsName != null) tvAddonsStatus.setText(getString(R.string.folder_status_fmt, getString(R.string.settings_addons_short), addonsName));
        String buildName = prefs.getString(PREF_BUILD_NAME, null);
        if (buildName != null) tvBuildStatus.setText(getString(R.string.folder_status_fmt, "Packs", buildName));
        String firmwareName = prefs.getString(PREF_FIRMWARE_NAME, null);
        if (firmwareName != null) tvFirmwareStatus.setText(getString(R.string.folder_status_fmt, "Firmware", firmwareName));

        // Carpeta de juegos de la biblioteca (la principal la pide solo sin carpeta).
        tvGamesFolderStatus = findViewById(R.id.tv_games_folder_status);
        updateGamesFolderStatus(prefs);
        findViewById(R.id.btn_select_games_folder).setOnClickListener(v -> openFolderPicker(gamesFolderPickerLauncher));

        findViewById(R.id.btn_select_addons).setOnClickListener(v -> openFolderPicker(addonsPickerLauncher));
        findViewById(R.id.btn_select_build).setOnClickListener(v -> openFolderPicker(buildPickerLauncher));
        findViewById(R.id.btn_select_firmware).setOnClickListener(v -> openFolderPicker(firmwarePickerLauncher));

        SwitchMaterial switchDirectNsp = findViewById(R.id.switch_direct_nsp);
        switchDirectNsp.setChecked(prefs.getBoolean(PREF_DIRECT_NSP, false));
        switchDirectNsp.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_DIRECT_NSP, isChecked).apply());

        // --- MOTOR DEL JUEGO ---
        Spinner spinnerFpsCap = findViewById(R.id.spinner_fps_cap);
        String[] fpsOptions = {getString(R.string.fps_auto), getString(R.string.fps_fmt, 30),
                getString(R.string.fps_fmt, 45), getString(R.string.fps_fmt, 60)};
        ArrayAdapter<String> fpsAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, fpsOptions);
        fpsAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerFpsCap.setAdapter(fpsAdapter);
        int[] fpsCaps = {0, 30, 45, 60};
        int savedCap = prefs.getInt(PREF_FPS_CAP, 0);
        int capIndex = 0;
        for (int i = 0; i < fpsCaps.length; i++) if (fpsCaps[i] == savedCap) capIndex = i;
        spinnerFpsCap.setSelection(capIndex);
        spinnerFpsCap.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                prefs.edit().putInt(PREF_FPS_CAP, fpsCaps[position]).apply();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        Spinner spinnerResScale = findViewById(R.id.spinner_res_scale);
        String[] resOptions = {getString(R.string.res_auto),
                "0.5x (" + getString(R.string.res_very_light) + ")", "0.75x",
                "1x (" + getString(R.string.res_game_size) + ")", "1.25x", "1.5x",
                "2x (" + getString(R.string.res_heavy) + ")"};
        String[] resValues = {"auto", "0.5", "0.75", "1", "1.25", "1.5", "2"};
        ArrayAdapter<String> resAdapter = new ArrayAdapter<>(this,
                android.R.layout.simple_spinner_item, resOptions);
        resAdapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinnerResScale.setAdapter(resAdapter);
        String savedRes = prefs.getString(PREF_RES_SCALE, "auto");
        int resIndex = 0;
        for (int i = 0; i < resValues.length; i++) if (resValues[i].equals(savedRes)) resIndex = i;
        spinnerResScale.setSelection(resIndex);
        spinnerResScale.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(android.widget.AdapterView<?> parent, android.view.View view, int position, long id) {
                prefs.edit().putString(PREF_RES_SCALE, resValues[position]).apply();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) {}
        });

        SwitchMaterial switchRamSaver = findViewById(R.id.switch_ram_saver);
        switchRamSaver.setChecked(prefs.getBoolean(PREF_RAM_SAVER, false));
        switchRamSaver.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_RAM_SAVER, isChecked).apply());

        Slider sliderDeadzone = findViewById(R.id.slider_deadzone);
        TextView tvDeadzoneValue = findViewById(R.id.tv_deadzone_value);
        float savedDeadzone = prefs.getFloat(PREF_DEADZONE, 0.1f);
        sliderDeadzone.setValue(savedDeadzone * 100f);
        tvDeadzoneValue.setText(Math.round(savedDeadzone * 100) + "%");
        sliderDeadzone.addOnChangeListener((slider, value, fromUser) -> {
            tvDeadzoneValue.setText(Math.round(value) + "%");
            prefs.edit().putFloat(PREF_DEADZONE, value / 100f).apply();
        });

        SwitchMaterial switchMotion = findViewById(R.id.switch_motion);
        switchMotion.setChecked(prefs.getBoolean(PREF_MOTION, true));
        switchMotion.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_MOTION, isChecked).apply());

        SwitchMaterial switchMixAudio = findViewById(R.id.switch_mix_audio);
        switchMixAudio.setChecked(prefs.getBoolean(PREF_MIX_AUDIO, false));
        switchMixAudio.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_MIX_AUDIO, isChecked).commit());

        SwitchMaterial switchKeepScreenOn = findViewById(R.id.switch_keep_screen_on);
        switchKeepScreenOn.setChecked(prefs.getBoolean(PREF_KEEP_SCREEN_ON, true));
        switchKeepScreenOn.setOnCheckedChangeListener((buttonView, isChecked) ->
                prefs.edit().putBoolean(PREF_KEEP_SCREEN_ON, isChecked).apply());
    }

    /**
     * Ajustes por pestanas en vez de una lista interminable:
     * General (idioma, pestaña inicial, info y acerca de),
     * Carpetas y claves (prod.keys, carpeta de juegos XCI/NSP, add-ons, packs, firmware),
     * Graficos y rendimiento (nivel grafico, driver GPU, motor del juego, rendimiento),
     * Controles (pantalla, sticks y opciones de juego).
     * Solo cambia la visibilidad de los paneles; todos los controles conservan sus ids.
     */
    private void setupSettingsTabs(SharedPreferences prefs) {
        final android.view.View[] panels = {
                findViewById(R.id.panel_general),
                findViewById(R.id.panel_folders),
                findViewById(R.id.panel_graphics),
                findViewById(R.id.panel_controls)};
        final MaterialButton[] tabs = {
                findViewById(R.id.btn_settings_tab_general),
                findViewById(R.id.btn_settings_tab_folders),
                findViewById(R.id.btn_settings_tab_graphics),
                findViewById(R.id.btn_settings_tab_controls)};
        int saved = prefs.getInt(PREF_SETTINGS_TAB, 0);
        if (saved < 0 || saved > 3) saved = 0;
        final int[] current = {saved};
        java.util.function.IntConsumer show = tab -> {
            current[0] = tab;
            prefs.edit().putInt(PREF_SETTINGS_TAB, tab).apply();
            for (int i = 0; i < panels.length; i++) {
                if (panels[i] != null) panels[i].setVisibility(i == tab
                        ? android.view.View.VISIBLE : android.view.View.GONE);
            }
            for (int i = 0; i < tabs.length; i++) {
                MaterialButton b = tabs[i];
                if (b == null) continue;
                if (i == tab) {
                    // Canal Wii activo: fondo burbuja azul (wii_channel) con icono/texto blanco, sin borde.
                    b.setBackgroundResource(R.drawable.wii_channel);
                    b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF0096D6));
                    b.setTextColor(0xFFFFFFFF);
                    tintTabIcon(b, 0xFFFFFFFF);
                    b.setStrokeColor(android.content.res.ColorStateList.valueOf(0xFF0096D6));
                    b.setStrokeWidth(0);
                } else {
                    // Canal inactivo: wii_channel con tint blanco, texto/icono azules, borde celeste.
                    b.setBackgroundResource(R.drawable.wii_channel);
                    b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFFFFFFFF));
                    b.setTextColor(0xFF0073A8);
                    tintTabIcon(b, 0xFF0073A8);
                    b.setStrokeColor(android.content.res.ColorStateList.valueOf(0xFF0073A8));
                    b.setStrokeWidth(2);
                }
            }
        };
        for (int i = 0; i < tabs.length; i++) {
            if (tabs[i] == null) continue;
            final int t = i;
            tabs[i].setOnClickListener(v -> {
                WiiSound.click(this);
                show.accept(t);
            });
        }
        show.accept(saved);
    }

    /** Tinta el icono del boton de pestana (blanco en activo, azul en reposo). */
    private static void tintTabIcon(MaterialButton b, int color) {
        android.graphics.drawable.Drawable icon = b.getIcon();
        if (icon == null) return;
        icon = icon.mutate();
        androidx.core.graphics.drawable.DrawableCompat.setTint(icon, color);
        b.setIcon(icon);
    }

    /** Claves copiadas dentro de la app (files/keys/prod.keys), como el launcher original. */
    public static java.io.File internalKeysFile(android.content.Context context) {
        return new java.io.File(new java.io.File(context.getFilesDir(), "keys"), "prod.keys");
    }

    private void copyKeysToInternal(Uri uri) {
        try {
            java.io.File dest = internalKeysFile(this);
            dest.getParentFile().mkdirs();
            try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                 java.io.FileOutputStream out = new java.io.FileOutputStream(dest)) {
                if (in == null) return;
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            // Validacion inmediata: un prod.keys valido trae header_key=...
            // (si eligieron el .zip, avisar aqui y no guardar basura).
            boolean valid = false;
            try (java.io.BufferedReader br = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(dest),
                            java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                int scanned = 0;
                while ((line = br.readLine()) != null && scanned++ < 2000) {
                    if (line.trim().startsWith("header_key")) { valid = true; break; }
                }
            } catch (Exception ignored) {}
            if (!valid) {
                dest.delete();
                runOnUiThread(() -> Toast.makeText(this,
                        getString(R.string.keys_invalid),
                        Toast.LENGTH_LONG).show());
            }
        } catch (Exception ignored) {
            // Si la copia falla, queda la URI guardada como respaldo
        }
    }

    private void openFolderPicker(ActivityResultLauncher<Intent> launcher) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        launcher.launch(intent);
    }

    /** Extrae las fuentes del firmware elegido a files/firmware/fonts con el
     *  importador nativo (standard.ttf / nintendo_ext.ttf), como el launcher original. */
    private void extractFirmwareFonts(Uri uri) {
        final String posix = GameActivity.safToPosix(uri.toString());
        if (posix == null) return;
        new Thread(() -> {
            String msg;
            try {
                java.io.File keys = internalKeysFile(this);
                if (keys.isFile() && keys.length() > 0) {
                    com.rupeex.core.pack.PackBuilder.loadKeys(keys);
                }
                File outDir = new File(new File(getFilesDir(), "firmware"), "fonts");
                outDir.mkdirs();
                int r = com.rupeex.core.pack.PackBuilder.firmwareFonts(posix, outDir.getAbsolutePath());
                if (r == 0 && new File(outDir, "standard.ttf").isFile()) {
                    msg = getString(R.string.firmware_fonts_ok);
                } else {
                    msg = getString(R.string.firmware_fonts_fail);
                }
            } catch (Throwable e) {
                msg = getString(R.string.firmware_fonts_fail);
            }
            final String m = msg;
            runOnUiThread(() -> Toast.makeText(this, m, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void handleFolderPick(Uri uri, String uriKey, String nameKey, TextView status, String prefix) {
        getContentResolver().takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        String name = getFileName(uri);
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                .putString(uriKey, uri.toString())
                .putString(nameKey, name)
                .apply();
        if (status != null) status.setText(prefix + name);
        Toast.makeText(this, prefix + name, Toast.LENGTH_SHORT).show();
    }

    private void updateGamesFolderStatus(SharedPreferences prefs) {
        if (tvGamesFolderStatus == null) return;
        String name = prefs.getString(PREF_GAMES_FOLDER_NAME, null);
        String uri = prefs.getString(PREF_GAMES_FOLDER, null);
        if (name != null) {
            tvGamesFolderStatus.setText(getString(R.string.folder_status_fmt,
                    getString(R.string.settings_games_folder_title), name));
        } else if (uri != null) {
            String seg = Uri.parse(uri).getLastPathSegment();
            tvGamesFolderStatus.setText(getString(R.string.folder_status_fmt,
                    getString(R.string.settings_games_folder_title), seg != null ? seg : uri));
        } else {
            tvGamesFolderStatus.setText(getString(R.string.settings_no_games_folder));
        }
    }

    private String sizeLabel(float v) {
        if (v < 0.33f) return getString(R.string.size_small);
        if (v < 0.66f) return getString(R.string.size_normal);
        return getString(R.string.size_big);
    }

    private void openKeysPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_TITLE, "prod.keys");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        keysPickerLauncher.launch(intent);
    }

    private String getFileName(Uri uri) {
        String result = null;
        if ("content".equals(uri.getScheme())) {
            try (android.database.Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int idx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) result = cursor.getString(idx);
                }
            } catch (Exception ignored) {}
        }
        if (result == null) {
            result = uri.getLastPathSegment();
        }
        return result != null ? result : "prod.keys";
    }

    private void updateGraphicsDesc(int position) {
        switch (position) {
            case 0: tvGraphicsDesc.setText(getString(R.string.graphics_desc_low)); break;
            case 1: tvGraphicsDesc.setText(getString(R.string.graphics_desc_medium)); break;
            case 2: tvGraphicsDesc.setText(getString(R.string.graphics_desc_high)); break;
        }
    }

    private void updateDriverDesc(int position) {
        if (position == 1) {
            tvDriverDesc.setText(getString(R.string.settings_driver_custom_desc));
        } else {
            tvDriverDesc.setText(getString(R.string.settings_driver_system_desc));
        }
    }

    private void openDriverPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_TITLE, "driver.zip");
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        driverPickerLauncher.launch(intent);
    }

    /** Carpeta del driver importado instalado (files/drivers/custom), o null si no hay uno valido. */
    private File installedCustomDriverDir() {
        String dir = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(PREF_CUSTOM_DRIVER_DIR, null);
        if (dir == null) return null;
        File f = new File(dir);
        return f.isDirectory() && new File(f, "meta.json").isFile() ? f : null;
    }

    private void updateDriverStatus() {
        File dir = installedCustomDriverDir();
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedDriver = prefs.getString(PREF_DRIVER, "system");
        boolean hasCustom = dir != null;
        if (!hasCustom || "system".equals(savedDriver)) {
            tvDriverStatus.setText(getString(R.string.settings_driver_none_status));
            if (tvDriverCurrent != null)
                tvDriverCurrent.setText(getString(R.string.settings_driver_current_system));
        } else {
            String name = prefs.getString(PREF_CUSTOM_DRIVER_NAME, null);
            tvDriverStatus.setText(getString(R.string.settings_driver_installed_fmt,
                    name != null ? name : dir.getName()));
            if (tvDriverCurrent != null)
                tvDriverCurrent.setText(getString(R.string.settings_driver_current_custom,
                        name != null ? name : dir.getName()));
        }
    }

    /**
     * Instala un paquete de driver (ZIP con meta.json + la .so, formato adrenotools que usan
     * Turnip/PanVK) en files/drivers/custom. El host lo carga por DM_VK_DRIVER; sin un ZIP
     * valido no se toca el driver anterior.
     */
    private void importDriverZip(Uri uri) {
        final String origBtnText = btnImportDriver != null
                ? btnImportDriver.getText().toString() : "";
        if (btnImportDriver != null) {
            btnImportDriver.setEnabled(false);
            btnImportDriver.setText(getString(R.string.settings_driver_installing));
        }
        new Thread(() -> {
            String error = null;
            String driverName = null;
            File finalDir = null;
            File driversRoot = new File(getFilesDir(), "drivers");
            File staging = new File(driversRoot, "custom-staging");
            try {
                deleteRecursively(staging);
                if (!staging.mkdirs()) throw new IOException("sin espacio para instalar");
                try (InputStream in = getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new IOException("no se pudo leer el ZIP elegido");
                    try (ZipInputStream zin = new ZipInputStream(in)) {
                        ZipEntry entry;
                        byte[] buf = new byte[8192];
                        String rootPath = staging.getCanonicalPath();
                        while ((entry = zin.getNextEntry()) != null) {
                            File dest = new File(staging, entry.getName());
                            // Nada fuera de la carpeta de instalacion (proteccion zip-slip).
                            if (!dest.getCanonicalPath().startsWith(rootPath + File.separator)) {
                                zin.closeEntry();
                                continue;
                            }
                            if (entry.isDirectory()) {
                                dest.mkdirs();
                            } else {
                                dest.getParentFile().mkdirs();
                                try (FileOutputStream out = new FileOutputStream(dest)) {
                                    int n;
                                    while ((n = zin.read(buf)) > 0) out.write(buf, 0, n);
                                }
                            }
                            zin.closeEntry();
                        }
                    }
                }
                File metaDir = findMetaDir(staging);
                if (metaDir == null) {
                    throw new IOException("ese ZIP no trae meta.json de driver (PanVK/Turnip)");
                }
                File meta = new File(metaDir, "meta.json");
                String lib = readMetaString(meta, "libraryName");
                if (lib == null || !new File(metaDir, lib).isFile()) {
                    throw new IOException("meta.json no nombra una libreria presente en el ZIP");
                }
                driverName = readMetaString(meta, "name");
                if (driverName == null) driverName = lib;
                File custom = new File(driversRoot, "custom");
                deleteRecursively(custom);
                custom.mkdirs();
                File source = metaDir;
                File[] kids = source.listFiles();
                if (kids != null) {
                    for (File kid : kids) {
                        File target = new File(custom, kid.getName());
                        if (!kid.renameTo(target)) {
                            copyRecursively(kid, target);
                            deleteRecursively(kid);
                        }
                    }
                }
                finalDir = custom;
            } catch (Exception ex) {
                error = ex.getMessage() != null ? ex.getMessage() : "no se pudo instalar el driver";
            } finally {
                deleteRecursively(staging);
            }
            final String err = error;
            final String dname = driverName;
            final File fdir = finalDir;
            runOnUiThread(() -> {
                if (btnImportDriver != null) {
                    btnImportDriver.setEnabled(true);
                    btnImportDriver.setText(origBtnText);
                }
                if (err == null && fdir != null) {
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit()
                            .putString(PREF_CUSTOM_DRIVER_DIR, fdir.getAbsolutePath())
                            .putString(PREF_CUSTOM_DRIVER_NAME, dname)
                            .putString(PREF_DRIVER, "custom")
                            .apply();
                    if (spinnerDriver != null) spinnerDriver.setSelection(1);
                    updateDriverStatus();
                    Toast.makeText(this, getString(R.string.settings_driver_installed_fmt, dname), Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(this, getString(R.string.driver_failed_fmt, err), Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private File findMetaDir(File root) {
        if (new File(root, "meta.json").isFile()) return root;
        File[] kids = root.listFiles();
        if (kids != null) {
            for (File kid : kids) {
                if (kid.isDirectory() && new File(kid, "meta.json").isFile()) return kid;
            }
        }
        return null;
    }

    private String readMetaString(File meta, String key) {
        try (InputStream in = new java.io.FileInputStream(meta)) {
            byte[] buf = new byte[8192];
            int n = in.read(buf);
            if (n <= 0) return null;
            String text = new String(buf, 0, n, StandardCharsets.UTF_8);
            Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]+)\"").matcher(text);
            return m.find() ? m.group(1) : null;
        } catch (Exception ignored) {
            return null;
        }
    }

    private void copyRecursively(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) {
                for (File kid : kids) copyRecursively(kid, new File(dst, kid.getName()));
            }
        } else {
            try (InputStream in = new java.io.FileInputStream(src);
                 FileOutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
        }
    }

    private void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (f.isDirectory() && kids != null) {
            for (File kid : kids) deleteRecursively(kid);
        }
        f.delete();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }
}
