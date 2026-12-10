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
 * "Crear pack" de RupeeX en el telefono:
 *
 * tu copia local (NSP/XCI/NCA) + tus prod.keys -> el importador de RupeeX
 * sondea el titulo y extrae el dump (base/exefs + base/romfs, o
 * updates/<version>/ si manda la actualizacion) mostrando un solo
 * porcentaje global con tiempo estimado. El perfil oficial del juego se
 * descarga firmado desde el servidor estatico propio de RupeeX
 * (rupeex-kits) y se verifica antes de usarlo; si ya esta en la carpeta
 * del pack, se usa tal cual. Con dump + perfil, el pack queda listo.
 */
public class PackBuildActivity extends AppCompatActivity {

    private TextView tvStep;
    private TextView tvPercent;
    private TextView tvEta;
    private ProgressBar progress;
    private Button btnCancel;
    private Button btnPlay;
    private Button btnDeleteSource;
    private Button btnBack;
    private File sourceFile;
    private volatile boolean cancelled = false;
    private volatile boolean working = true;
    private String playPath;
    private String playTitleId;
    private String playName;

    // Etapas con su tramo del 0..100 para el porcentaje global y el ETA.
    private volatile double stageStartPct;
    private volatile double stageEndPct;
    private volatile long stageStartMs;
    private volatile long lastUiMs;
    private volatile String curGenStage = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        // La creacion tarda minutos: que la pantalla no se apague sola.
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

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
        lpStep.setMargins(0, 32, 0, 8);
        tvStep.setLayoutParams(lpStep);
        root.addView(tvStep);

        tvPercent = new TextView(this);
        tvPercent.setText("0%");
        tvPercent.setTextColor(0xFFFFFFFF);
        tvPercent.setTextSize(34);
        tvPercent.setTypeface(tvPercent.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(tvPercent);

        tvEta = new TextView(this);
        tvEta.setText("Tiempo estimado: calculando...");
        tvEta.setTextColor(0xFF81D4FA);
        tvEta.setTextSize(14);
        LinearLayout.LayoutParams lpEta = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpEta.setMargins(0, 0, 0, 16);
        tvEta.setLayoutParams(lpEta);
        root.addView(tvEta);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        root.addView(progress);

        btnCancel = makeButton("Cancelar");
        btnCancel.setOnClickListener(v -> {
            cancelled = true;
            PackBuilder.cancel(true);
            PackBuilder.cancelGenerate();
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

        // Con el pack listo, el archivo original (.xci/.nsp) ya no hace falta:
        // se ofrece borrarlo para liberar espacio (con confirmacion).
        btnDeleteSource = makeButton("Borrar el archivo original y liberar espacio");
        btnDeleteSource.setVisibility(View.GONE);
        btnDeleteSource.setOnClickListener(v -> confirmDeleteSource());
        root.addView(btnDeleteSource);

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

    /** Arranca una etapa: su avance (0..1) se mapea a [startPct, endPct] del total. */
    private void beginStage(double startPct, double endPct, String label) {
        stageStartPct = startPct;
        stageEndPct = endPct;
        stageStartMs = System.currentTimeMillis();
        lastUiMs = 0;
        showStage(label, startPct, -1);
    }

    /** Avance dentro de la etapa actual; frac < 0 = sin medida todavia. */
    private void stageTick(String label, double frac) {
        long now = System.currentTimeMillis();
        if (frac >= 0 && frac < 1 && now - lastUiMs < 150) return;   // no saturar la UI
        lastUiMs = now;
        double pct = frac >= 0
                ? stageStartPct + Math.min(1.0, frac) * (stageEndPct - stageStartPct)
                : stageStartPct;
        long etaMs = -1;
        if (frac > 0.01) {
            long elapsed = now - stageStartMs;
            if (elapsed > 800) etaMs = Math.round(elapsed * (1.0 - frac) / frac);
        }
        showStage(label, pct, etaMs);
    }

    private void showStage(String label, double pct, long etaMs) {
        final int p = (int) Math.round(Math.max(0, Math.min(100, pct)));
        final String eta = etaMs >= 0
                ? "Tiempo estimado restante: " + formatEta(etaMs)
                : "Tiempo estimado: calculando...";
        runOnUiThread(() -> {
            if (label != null && !label.isEmpty()) tvStep.setText(label);
            tvPercent.setText(p + "%");
            tvEta.setText(eta);
            progress.setIndeterminate(false);
            progress.setProgress(p * 10);
        });
    }

    private static String formatEta(long ms) {
        long sec = Math.max(1, ms / 1000);
        if (sec < 60) return "menos de 1 min";
        long min = sec / 60;
        if (min < 60) return "~\u2009" + min + " min";
        return "~" + (min / 60) + " h " + (min % 60) + " min";
    }

    private void setStep(String label, long done, long total) {
        if (total > 0) stageTick(label, (double) done / (double) total);
        else stageTick(label, -1);
    }

    private PackBuilder.Step stepUi = (label, done, total) -> {
        if (cancelled) throw new RuntimeException("cancelled");
        setStep(label, done, total);
    };

    private void fail(String msg) {
        working = false;
        runOnUiThread(() -> {
            tvStep.setText(msg);
            tvEta.setText("");
            progress.setIndeterminate(false);
            btnCancel.setVisibility(View.GONE);
            btnBack.setVisibility(View.VISIBLE);
        });
    }

    @Override
    public void onBackPressed() {
        if (working) {
            android.widget.Toast.makeText(this,
                    "Espera a que termine, o pulsa Cancelar.", android.widget.Toast.LENGTH_LONG).show();
            return;
        }
        super.onBackPressed();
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

            beginStage(0, 3, "Leyendo tus claves...");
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
                setStep("Analizando tu copia del juego...", 1, 2);
                PackBuilder.ProbeInfo probe = PackBuilder.probe(source);
                if (probe == null || probe.titleId == null || probe.titleId.isEmpty()) {
                    String detail = PackBuilder.lastError();
                    fail("No se pudo identificar el juego en:\n" + source.getName()
                            + (detail != null && !detail.isEmpty() ? "\n\nDetalle: " + detail : "")
                            + "\n\nRevisa que sean tus prod.keys correctas (el archivo prod.keys, no el .zip).");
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
                beginStage(3, 38, "Extrayendo tu copia con el importador RupeeX... "
                        + "(no cierres la app)");
                int wr = PackBuilder.extractDump(source, packDir, stepUi);
                if (wr != 0) {
                    fail("No se pudo extraer tu copia.\n" + PackBuilder.lastError());
                    return;
                }
                if (cancelled) { fail("Creacion cancelada."); return; }
            }

            // Perfil oficial de RupeeX: si ya esta en la carpeta se usa; si
            // no, se descarga firmado del servidor propio y se verifica.
            File effectivePackDir = isGameFile ? packDir : source;
            beginStage(38, 43, "Buscando el perfil oficial de RupeeX...");
            try {
                PackBuilder.ensureKit(effectivePackDir, titleId, stepUi);
            } catch (Exception e) {
                fail(e.getMessage());
                return;
            }
            if (cancelled) { fail("Creacion cancelada."); return; }

            // Todo lo demas se genera aqui, en el telefono, desde tu copia:
            // modulos reescritos + libreria de shaders + pack final (reanudable).
            beginStage(43, 55, "Preparando tu juego en este telefono... (no cierres la app)");
            int gr = PackBuilder.generatePack(this, effectivePackDir, titleId, selector,
                    (stage, label, done, total) -> {
                        if (cancelled) {
                            PackBuilder.cancelGenerate();
                            throw new RuntimeException("cancelled");
                        }
                        if (!stage.equals(curGenStage)) {
                            curGenStage = stage;
                            switch (stage) {
                                case "rewrite": beginStage(43, 55, label); break;
                                case "split": beginStage(55, 68, label); break;
                                case "shaders": beginStage(68, 95, label); break;
                                default: beginStage(95, 100, label); break;
                            }
                        }
                        setStep(label, done, total);
                    });
            if (cancelled) { fail("Creacion cancelada."); return; }
            if (gr != 0) {
                fail("Tu juego ya esta extraido y tu perfil descargado, pero falta terminar "
                        + "de prepararlo en este telefono.\n" + PackBuilder.lastError()
                        + "\n\nVuelve a pulsar Crear pack: continua donde quedo, sin reextraer.");
                return;
            }

            // Registro del pack (selector del romfs para jugarlo luego)
            try (FileOutputStream fos = new FileOutputStream(new File(effectivePackDir, "rupeex-pack.txt"))) {
                String rec = "title_id=" + titleId + "\nselector=" + selector
                        + "\nname=" + (name == null ? "" : name.replace("\n", " "))
                        + "\nsource=" + source.getAbsolutePath() + "\n";
                fos.write(rec.getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}

            playPath = effectivePackDir.getAbsolutePath();
            playTitleId = titleId;
            playName = name;
            working = false;
            if (isGameFile) sourceFile = source;
            final String readyName = name;
            final File readyPackDir = effectivePackDir;
            final boolean canDelete = sourceFile != null && sourceFile.isFile();
            runOnUiThread(() -> {
                tvStep.setText("Pack listo para jugar: " + readyName + "\n" + readyPackDir.getAbsolutePath()
                        + "\n\nModulos y shaders generados en este telefono desde tu copia; "
                        + "no se descargo nada derivado de tu juego.");
                tvPercent.setText("100%");
                tvEta.setText("Listo para jugar");
                progress.setIndeterminate(false);
                progress.setProgress(1000);
                btnCancel.setVisibility(View.GONE);
                btnPlay.setVisibility(View.VISIBLE);
                if (canDelete) btnDeleteSource.setVisibility(View.VISIBLE);
                btnBack.setVisibility(View.VISIBLE);
            });
        } catch (RuntimeException e) {
            fail("Creacion cancelada.");
        } catch (Throwable e) {
            fail("Algo salio mal creando el pack:\n" + e.getMessage());
        }
    }

    /** Borra el .xci/.nsp original ya convertido en pack, con confirmacion. */
    private void confirmDeleteSource() {
        final File src = sourceFile;
        if (src == null || !src.isFile()) return;
        long mb = Math.round(src.length() / (1024.0 * 1024.0));
        new android.app.AlertDialog.Builder(this)
                .setTitle("Borrar el archivo original")
                .setMessage("El pack ya quedo creado y listo para jugar.\n\n"
                        + src.getName() + " (" + mb + " MB)\n\n"
                        + "Si lo borras recuperas ese espacio. Esto no se puede deshacer: "
                        + "para volver a crearlo necesitarias tu copia del juego otra vez.")
                .setPositiveButton("Si, borrar", (d, w) -> new Thread(() -> {
                    boolean ok = src.delete();
                    final String msg = ok
                            ? "Archivo original borrado. Liberados " + mb + " MB."
                            : "No se pudo borrar el archivo (permiso del sistema). "
                              + "Borralo desde tu explorador de archivos.";
                    runOnUiThread(() -> {
                        if (ok) btnDeleteSource.setVisibility(View.GONE);
                        tvStep.setText(tvStep.getText() + "\n\n" + msg);
                        android.widget.Toast.makeText(this, msg, android.widget.Toast.LENGTH_LONG).show();
                    });
                }).start())
                .setNegativeButton("Dejarlo", null)
                .show();
    }

    private boolean isAppPrivate(File dir) {
        try {
            String p = dir.getCanonicalPath();
            return p.startsWith(getCacheDir().getCanonicalPath())
                    || p.startsWith(getFilesDir().getCanonicalPath());
        } catch (Exception e) {
            return false;
        }
    }

    /** Carpeta del pack: la de packs de Ajustes, junto a tu copia, o la interna de la app. */
    private File choosePackDir(File source, String titleId) {
        SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
        String buildUri = prefs.getString(RupeeXSettingsActivity.PREF_BUILD_URI, null);
        String buildPosix = buildUri != null ? GameActivity.safToPosix(buildUri) : null;

        java.util.List<File> candidates = new java.util.ArrayList<>();
        if (buildPosix != null) candidates.add(new File(new File(buildPosix), titleId));
        File parent = source.getParentFile();
        File external = new File(getExternalFilesDir("packs"), titleId);
        // Junto a tu copia si es almacenamiento visible; si la copia vive en
        // la cache interna, primero la carpeta propia de packs (la cache la
        // puede borrar el sistema y el pack se perderia).
        if (parent != null && !isAppPrivate(parent)) candidates.add(new File(parent, titleId));
        candidates.add(external);
        if (parent != null && isAppPrivate(parent)) candidates.add(new File(parent, titleId));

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
