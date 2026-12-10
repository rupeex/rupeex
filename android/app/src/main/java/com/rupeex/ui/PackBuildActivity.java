package com.rupeex.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.core.pack.PackBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * "Crear pack" de RupeeX en el telefono, todo propio y sin descargas:
 *
 * tu copia local (NSP/XCI/NCA) + tus prod.keys -> el importador de RupeeX
 * sondea el titulo y extrae el dump (base/exefs + base/romfs). El perfil
 * del juego (profile.bin + shaders) nunca se descarga de terceros: lo
 * genera la herramienta propia de RupeeX en tu PC y queda en la carpeta
 * del pack; con el dump extraido y el perfil en su sitio, el pack queda
 * listo para jugar con el host.
 */
public class PackBuildActivity extends AppCompatActivity {

    private TextView tvStep;
    private ProgressBar progress;
    private Button btnCancel;
    private Button btnPlay;
    private Button btnBack;
    private volatile boolean cancelled = false;
    private String playPath;
    private String playTitleId;
    private String playName;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(64, 64, 64, 64);
        root.setBackgroundColor(0xFF0A0A0A);

        TextView title = new TextView(this);
        title.setText("Crear pack en el telefono");
        title.setTextColor(0xFFFFFFFF);
        title.setTextSize(22);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        tvStep = new TextView(this);
        tvStep.setText("Preparando...");
        tvStep.setTextColor(0xFFB0BEC5);
        tvStep.setTextSize(15);
        LinearLayout.LayoutParams lpStep = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpStep.setMargins(0, 32, 0, 24);
        tvStep.setLayoutParams(lpStep);
        root.addView(tvStep);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        root.addView(progress);

        btnCancel = makeButton("Cancelar");
        btnCancel.setOnClickListener(v -> {
            cancelled = true;
            PackBuilder.cancel(true);
            setStep("Cancelando...", 0, -1);
        });
        root.addView(btnCancel);

        btnPlay = makeButton("Jugar ahora");
        btnPlay.setVisibility(View.GONE);
        btnPlay.setOnClickListener(v -> {
            Intent i = new Intent(this, GameActivity.class);
            i.putExtra("game_path", playPath);
            i.putExtra("game_name", playName);
            i.putExtra("title_id", playTitleId);
            startActivity(i);
            finish();
        });
        root.addView(btnPlay);

        btnBack = makeButton("Volver a la biblioteca");
        btnBack.setVisibility(View.GONE);
        btnBack.setOnClickListener(v -> finish());
        root.addView(btnBack);

        setContentView(root);

        String gamePath = getIntent().getStringExtra("game_path");
        String gameName = getIntent().getStringExtra("game_name");
        new Thread(() -> build(gamePath, gameName), "rupeex-crear-pack").start();
    }

    private Button makeButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setBackgroundColor(0xFF0096D6);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 24, 0, 0);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        b.setLayoutParams(lp);
        return b;
    }

    private void setStep(String label, long done, long total) {
        runOnUiThread(() -> {
            tvStep.setText(label);
            if (total > 0) {
                progress.setIndeterminate(false);
                progress.setProgress((int) Math.min(1000, done * 1000 / total));
            } else {
                progress.setIndeterminate(true);
            }
        });
    }

    private PackBuilder.Step stepUi = (label, done, total) -> {
        if (cancelled) throw new RuntimeException("cancelled");
        setStep(label, done, total);
    };

    private void fail(String msg) {
        runOnUiThread(() -> {
            tvStep.setText(msg);
            progress.setIndeterminate(false);
            btnCancel.setVisibility(View.GONE);
            btnBack.setVisibility(View.VISIBLE);
        });
    }

    private void build(String gamePath, String gameName) {
        try {
            File source = gamePath == null ? null : new File(gamePath);
            if (source == null || !source.exists()) {
                fail("No se encontro el archivo del juego:\n" + gamePath);
                return;
            }

            File keys = RupeeXSettingsActivity.internalKeysFile(this);
            if (!keys.isFile() || keys.length() == 0) {
                fail("Faltan tus prod.keys.\nElige tu archivo prod.keys en Ajustes y vuelve a intentarlo.");
                return;
            }

            setStep("Leyendo tus claves...", 0, -1);
            int kr = PackBuilder.loadKeys(keys);
            if (kr != 0) {
                fail("Tus prod.keys no se pudieron leer.\n" + PackBuilder.lastError());
                return;
            }

            boolean isArchive = source.isFile();
            String lower = source.getName().toLowerCase(Locale.ROOT);
            boolean isGameFile = isArchive && (lower.endsWith(".nsp") || lower.endsWith(".xci")
                    || lower.endsWith(".nca"));
            boolean isCompressed = isArchive && (lower.endsWith(".nsz") || lower.endsWith(".xcz"));

            String titleId;
            String name = gameName;
            String selector = "base";
            if (isGameFile) {
                setStep("Analizando tu copia del juego...", 0, -1);
                PackBuilder.ProbeInfo probe = PackBuilder.probe(source);
                if (probe == null || probe.titleId == null || probe.titleId.isEmpty()) {
                    fail("No se pudo identificar el juego en:\n" + source.getName()
                            + "\nRevisa que sean tus prod.keys correctas.");
                    return;
                }
                titleId = probe.titleId;
                if (probe.name != null && !probe.name.isEmpty()) name = probe.name;
                selector = probe.selector;
            } else if (isCompressed) {
                fail("Los NSZ/XCZ comprimidos aun no los lee el importador propio de RupeeX.\n"
                        + "Usa el NSP o XCI sin comprimir de tu mismo juego.");
                return;
            } else if (source.isDirectory()) {
                titleId = PackBuilder.titleIdInName(source.getName());
                if (titleId.isEmpty()) {
                    fail("La carpeta no trae el ID del titulo en su nombre.\n"
                            + "Para una carpeta suelta usa primero su NSP/XCI, o renombra la carpeta con el ID (16 digitos).");
                    return;
                }
            } else {
                fail("Formato no soportado todavia: " + source.getName()
                        + "\nUsa tu NSP/XCI o una carpeta de dump (base/exefs).");
                return;
            }

            File packDir = choosePackDir(source, titleId);
            if (packDir == null) {
                fail("No hay carpeta escribible para el pack.\n"
                        + "Elige la carpeta de packs en Ajustes (Biblioteca) o da permiso de todos los archivos a RupeeX.");
                return;
            }

            if (isGameFile) {
                setStep("Extrayendo tu copia con el importador RupeeX (esto tarda unos minutos)...", 0, -1);
                int wr = PackBuilder.extractDump(source, packDir, stepUi);
                if (wr != 0) {
                    fail("No se pudo extraer tu copia.\n" + PackBuilder.lastError());
                    return;
                }
                if (cancelled) { fail("Creacion cancelada."); return; }
            }

            // Perfil propio: nunca se descarga de terceros, debe estar ya en la carpeta
            try {
                PackBuilder.requireLocalKit(isGameFile ? packDir : source, stepUi);
            } catch (Exception e) {
                fail(e.getMessage());
                return;
            }
            if (cancelled) { fail("Creacion cancelada."); return; }

            // Registro del pack (selector del romfs para jugarlo luego)
            File effectivePackDir = isGameFile ? packDir : source;
            try (FileOutputStream fos = new FileOutputStream(new File(effectivePackDir, "rupeex-pack.txt"))) {
                String rec = "title_id=" + titleId + "\nselector=" + selector
                        + "\nsource=" + source.getAbsolutePath() + "\n";
                fos.write(rec.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}

            playPath = effectivePackDir.getAbsolutePath();
            playTitleId = titleId;
            playName = name;
            final String readyName = name;
            final File readyPackDir = effectivePackDir;
            runOnUiThread(() -> {
                tvStep.setText("Pack listo: " + readyName + "\n" + readyPackDir.getAbsolutePath());
                progress.setIndeterminate(false);
                progress.setProgress(1000);
                btnCancel.setVisibility(View.GONE);
                btnPlay.setVisibility(View.VISIBLE);
                btnBack.setVisibility(View.VISIBLE);
            });
        } catch (RuntimeException e) {
            fail("Creacion cancelada.");
        } catch (Throwable e) {
            fail("Algo salio mal creando el pack:\n" + e.getMessage());
        }
    }

    /** Carpeta del pack: la de packs de Ajustes, junto a tu copia, o la interna de la app. */
    private File choosePackDir(File source, String titleId) {
        SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
        String buildUri = prefs.getString(RupeeXSettingsActivity.PREF_BUILD_URI, null);
        String buildPosix = buildUri != null ? GameActivity.safToPosix(buildUri) : null;

        File[] candidates = new File[3];
        int i = 0;
        if (buildPosix != null) candidates[i++] = new File(new File(buildPosix), titleId);
        File parent = source.isDirectory() ? source.getParentFile() : source.getParentFile();
        if (parent != null) candidates[i++] = new File(parent, titleId);
        candidates[i] = new File(getExternalFilesDir("packs"), titleId);

        for (File c : candidates) {
            if (c == null) continue;
            try {
                if (!c.isDirectory()) c.mkdirs();
                File probeFile = new File(c, ".rupeex-write-test");
                try (FileOutputStream fos = new FileOutputStream(probeFile)) {
                    fos.write(1);
                }
                probeFile.delete();
                return c;
            } catch (Exception ignored) {}
        }
        return null;
    }
}
