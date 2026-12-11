package com.rupeex.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.R;
import com.rupeex.core.ui.WiiSound;
import com.rupeex.ui.GameActivity;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * Wizard de primera ejecución: guía al usuario para configurar
 * prod.keys, firmware, carpeta de juegos y carpeta de packs.
 * Estilo Nintendo Wii: pasos claros, botones grandes, sonidos Wii.
 */
public class FirstRunWizardActivity extends AppCompatActivity {

    private static final String PREFS_NAME = "rupeex_settings";
    private static final String PREF_WIZARD_DONE = "wizard_done";
    private static final String PREF_GAMES_FOLDER = "games_folder_uri";
    private static final String PREF_KEYS_URI = "keys_uri";
    private static final String PREF_FIRMWARE_URI = "firmware_uri";
    private static final String PREF_PACKS_FOLDER = "packs_folder_uri";

    private int currentStep = 0;
    private LinearLayout stepContainer;
    private TextView tvStepTitle;
    private TextView tvStepDesc;
    private Button btnNext;
    private Button btnSkip;

    private final ActivityResultLauncher<Intent> keysPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == Activity.RESULT_OK && r.getData() != null) {
                    handleKeysUri(r.getData().getData());
                }
            });
    private final ActivityResultLauncher<Intent> firmwarePicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == Activity.RESULT_OK && r.getData() != null) {
                    handleFirmwareUri(r.getData().getData());
                }
            });
    private final ActivityResultLauncher<Intent> gamesFolderPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == Activity.RESULT_OK && r.getData() != null) {
                    handleGamesFolderUri(r.getData().getData());
                }
            });
    private final ActivityResultLauncher<Intent> packsFolderPicker = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() == Activity.RESULT_OK && r.getData() != null) {
                    handlePacksFolderUri(r.getData().getData());
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTheme(R.style.Theme_RupeeX);
        setContentView(R.layout.activity_first_run_wizard);

        stepContainer = findViewById(R.id.ll_step_container);
        tvStepTitle = findViewById(R.id.tv_step_title);
        tvStepDesc = findViewById(R.id.tv_step_desc);
        btnNext = findViewById(R.id.btn_step_next);
        btnSkip = findViewById(R.id.btn_step_skip);

        btnNext.setOnClickListener(v -> {
            WiiSound.click(this);
            nextStep();
        });
        btnSkip.setOnClickListener(v -> {
            WiiSound.click(this);
            finishWizard();
        });

        showStep(0);
    }

    private void showStep(int step) {
        currentStep = step;
        stepContainer.removeAllViews();

        switch (step) {
            case 0:
                tvStepTitle.setText(R.string.wizard_step1_title);
                tvStepDesc.setText(R.string.wizard_step1_desc);
                addButton(getString(R.string.wizard_step1_btn), v -> keysPicker.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE, "prod.keys")));
                btnNext.setText(R.string.wizard_next);
                btnSkip.setVisibility(View.VISIBLE);
                break;
            case 1:
                tvStepTitle.setText(R.string.wizard_step2_title);
                tvStepDesc.setText(R.string.wizard_step2_desc);
                addButton(getString(R.string.wizard_step2_btn), v -> firmwarePicker.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)));
                btnNext.setText(R.string.wizard_next);
                btnSkip.setVisibility(View.VISIBLE);
                break;
            case 2:
                tvStepTitle.setText(R.string.wizard_step3_title);
                tvStepDesc.setText(R.string.wizard_step3_desc);
                addButton(getString(R.string.wizard_step3_btn), v -> gamesFolderPicker.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)));
                btnNext.setText(R.string.wizard_next);
                btnSkip.setVisibility(View.VISIBLE);
                break;
            case 3:
                tvStepTitle.setText(R.string.wizard_step4_title);
                tvStepDesc.setText(R.string.wizard_step4_desc);
                addButton(getString(R.string.wizard_step4_btn), v -> packsFolderPicker.launch(new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)));
                btnNext.setText(R.string.wizard_finish);
                btnSkip.setVisibility(View.GONE);
                break;
        }
    }

    private void addButton(String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextSize(16);
        b.setAllCaps(false);
        b.setBackgroundResource(R.drawable.wii_btn_blue);
        b.setTextColor(0xFFFFFFFF);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        b.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, pad, 0, pad);
        b.setLayoutParams(lp);
        b.setOnClickListener(click);
        stepContainer.addView(b);
    }

    private void nextStep() {
        if (currentStep < 3) {
            showStep(currentStep + 1);
        } else {
            finishWizard();
        }
    }

    private void finishWizard() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        prefs.edit().putBoolean(PREF_WIZARD_DONE, true).apply();
        finish();
    }

    private void handleKeysUri(Uri uri) {
        try {
            File dest = RupeeXSettingsActivity.internalKeysFile(this);
            dest.getParentFile().mkdirs();
            try (InputStream in = getContentResolver().openInputStream(uri);
                 FileOutputStream out = new FileOutputStream(dest)) {
                if (in == null) return;
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            // Validación básica
            boolean valid = false;
            try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(new java.io.FileInputStream(dest)))) {
                String line;
                while ((line = br.readLine()) != null) if (line.trim().startsWith("header_key=")) { valid = true; break; }
            }
            if (valid) {
                getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(PREF_KEYS_URI, uri.toString()).apply();
                Toast.makeText(this, getString(R.string.wizard_keys_ok), Toast.LENGTH_SHORT).show();
                nextStep();
            } else {
                Toast.makeText(this, getString(R.string.keys_invalid), Toast.LENGTH_LONG).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.wizard_keys_fail, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void handleFirmwareUri(Uri uri) {
        try {
            String path = GameActivity.safToPosix(uri.toString());
            if (path != null) {
                File fontsDir = new File(new File(getFilesDir(), "firmware"), "fonts");
                fontsDir.mkdirs();
                int r = com.rupeex.core.pack.PackBuilder.firmwareFonts(path, fontsDir.getAbsolutePath());
                if (r == 0) {
                    getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(PREF_FIRMWARE_URI, uri.toString()).apply();
                    Toast.makeText(this, getString(R.string.wizard_firmware_ok), Toast.LENGTH_SHORT).show();
                    nextStep();
                } else {
                    Toast.makeText(this, getString(R.string.wizard_firmware_fail), Toast.LENGTH_LONG).show();
                }
            }
        } catch (Exception e) {
            Toast.makeText(this, getString(R.string.wizard_firmware_fail, e.getMessage()), Toast.LENGTH_LONG).show();
        }
    }

    private void handleGamesFolderUri(Uri uri) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(PREF_GAMES_FOLDER, uri.toString()).apply();
        Toast.makeText(this, getString(R.string.wizard_games_ok), Toast.LENGTH_SHORT).show();
        nextStep();
    }

    private void handlePacksFolderUri(Uri uri) {
        getSharedPreferences(PREFS_NAME, MODE_PRIVATE).edit().putString(PREF_PACKS_FOLDER, uri.toString()).apply();
        Toast.makeText(this, getString(R.string.wizard_packs_ok), Toast.LENGTH_SHORT).show();
        nextStep();
    }

    /** Verifica si el wizard ya se completó. */
    public static boolean isWizardDone(SharedPreferences prefs) {
        return prefs.getBoolean(PREF_WIZARD_DONE, false);
    }
}