package com.rupeex.ui;

import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.documentfile.provider.DocumentFile;

import com.rupeex.core.importer.RupeeXImporter;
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
    /** Todos los archivos del grupo usados al crear el pack (base/update/DLC sueltos o uno solo). */
    private java.util.List<File> sourceFiles = new java.util.ArrayList<>();
    private String sourceUri;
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
        root.setBackgroundColor(0xFFE8EAED);

        TextView title = new TextView(this);
        title.setText("Crear pack en el telefono");
        title.setTextColor(0xFF0073A8);
        title.setTextSize(22);
        title.setTypeface(title.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(title);

        tvStep = new TextView(this);
        tvStep.setText("Preparando...");
        tvStep.setTextColor(0xFF3F4750);
        tvStep.setTextSize(15);
        LinearLayout.LayoutParams lpStep = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpStep.setMargins(0, 32, 0, 8);
        tvStep.setLayoutParams(lpStep);
        root.addView(tvStep);

        tvPercent = new TextView(this);
        tvPercent.setText("0%");
        tvPercent.setTextColor(0xFF0073A8);
        tvPercent.setTextSize(34);
        tvPercent.setTypeface(tvPercent.getTypeface(), android.graphics.Typeface.BOLD);
        root.addView(tvPercent);

        tvEta = new TextView(this);
        tvEta.setText("Tiempo estimado: calculando...");
        tvEta.setTextColor(0xFF0096D6);
        tvEta.setTextSize(14);
        LinearLayout.LayoutParams lpEta = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpEta.setMargins(0, 0, 0, 16);
        tvEta.setLayoutParams(lpEta);
        root.addView(tvEta);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(1000);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFF0096D6));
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
        sourceUri = getIntent().getStringExtra("source_uri");
        new Thread(() -> build(gamePath, gameName), "rupeex-crear-pack").start();
    }

    private Button makeButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(0xFFFFFFFF);
        b.setBackgroundResource(com.rupeex.R.drawable.wii_btn_blue);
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
            PackBuilder.GameGroup group = null;
            java.util.List<File> groupFiles = new java.util.ArrayList<>();
            groupFiles.add(source);
            if (isGameFile) {
                setStep("Analizando tu copia del juego...", 1, 2);
                try { group = PackBuilder.probeGroup(source); } catch (Exception ignored) { group = null; }
                // Si el archivo elegido llego copiado por SAF a la cache, sus hermanos
                // (base/update/DLC sueltos) siguen en la carpeta original: se copian
                // los relacionados (por Title ID del nombre) y se re-sondea el grupo.
                if ((group == null || group.baseTitle() == null) && sourceUri != null
                        && source.getParentFile() != null && isAppPrivate(source.getParentFile())) {
                    if (copySafSiblings(source) > 0) {
                        try { group = PackBuilder.probeGroup(source); } catch (Exception ignored) { group = null; }
                    }
                }
                if (group != null && !group.titles.isEmpty()) {
                    titleId = group.appId;
                    if (group.name != null && !group.name.isEmpty()) name = group.name;
                    selector = group.selector();
                    groupFiles = group.filesToExtract(source);
                } else {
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
                }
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
                int wr = PackBuilder.extractDump(groupFiles, packDir, stepUi);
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

            // Registro del pack (selector del romfs para jugarlo luego). Guarda
            // tambien cada archivo del grupo y cada titulo encontrado, para que
            // el menu de contenido de la biblioteca liste base, actualizaciones
            // y DLC tal como quedaron en el pack.
            try (FileOutputStream fos = new FileOutputStream(new File(effectivePackDir, "rupeex-pack.txt"))) {
                StringBuilder rec = new StringBuilder();
                rec.append("title_id=").append(titleId).append("\nselector=").append(selector)
                        .append("\nname=").append(name == null ? "" : name.replace("\n", " "))
                        .append("\nsource=").append(source.getAbsolutePath()).append("\n");
                for (File gf : groupFiles) rec.append("pack_source=").append(gf.getAbsolutePath()).append("\n");
                if (group != null) {
                    rec.append("update_version=").append(group.maxUpdateVersion()).append("\n");
                    rec.append("dlc_count=").append(group.dlcByTitleId().size()).append("\n");
                    for (RupeeXImporter.Title t : group.titles) {
                        rec.append("pack_file_title=").append(t.kind).append("\t")
                                .append(t.titleId == null ? "" : t.titleId).append("\t")
                                .append(t.version).append("\t")
                                .append(t.fileName == null ? "" : t.fileName).append("\t")
                                .append(t.name == null ? "" : t.name.replace("\n", " ").replace("\t", " "))
                                .append("\n");
                    }
                }
                fos.write(rec.toString().getBytes(StandardCharsets.UTF_8));
            } catch (Exception ignored) {}

            playPath = effectivePackDir.getAbsolutePath();
            playTitleId = titleId;
            playName = name;
            working = false;
            if (isGameFile) {
                sourceFile = source;
                sourceFiles = new java.util.ArrayList<>(groupFiles);
            }
            final String readyName = name;
            final File readyPackDir = effectivePackDir;
            final boolean canDelete = sourceFile != null && sourceFile.isFile();
            runOnUiThread(() -> {
                // Campanita de carga terminada del menu de RupeeX.
                com.rupeex.core.ui.WiiSound.playReady(this);
                tvStep.setText("Pack listo para jugar: " + readyName + "\n" + readyPackDir.getAbsolutePath()
                        + "\n\nModulos y shaders generados en este telefono desde tu copia; "
                        + "no se descargo nada derivado de tu juego.");
                tvPercent.setText("100%");
                tvEta.setText("Listo para jugar");
                progress.setIndeterminate(false);
                progress.setProgress(1000);
                btnCancel.setVisibility(View.GONE);
                btnPlay.setVisibility(View.VISIBLE);
                if (canDelete) {
                    btnDeleteSource.setVisibility(View.VISIBLE);
                    if (sourceFiles.size() > 1)
                        btnDeleteSource.setText("Borrar los archivos originales y liberar espacio");
                }
                btnBack.setVisibility(View.VISIBLE);
            });
        } catch (RuntimeException e) {
            fail("Creacion cancelada.");
        } catch (Throwable e) {
            fail("Algo salio mal creando el pack:\n" + e.getMessage());
        }
    }

    /**
     * Cuando el archivo elegido llego copiado por SAF a la cache, copia a la
     * misma carpeta de cache los hermanos que parecen del mismo juego (Title
     * ID del nombre en la base del juego o en su rango de DLC), para que
     * probeGroup los vea como grupo. Devuelve cuantos se copiaron.
     */
    private int copySafSiblings(File source) {
        int copied = 0;
        try {
            String chosenId = PackBuilder.titleIdInName(source.getName());
            if (chosenId == null || chosenId.length() != 16) return 0;
            long app;
            try { app = Long.parseUnsignedLong(chosenId, 16) & ~0xFFFL; }
            catch (Exception e) { return 0; }
            DocumentFile doc = DocumentFile.fromSingleUri(this, Uri.parse(sourceUri));
            if (doc == null) return 0;
            DocumentFile parent = doc.getParentFile();
            if (parent == null) return 0;
            File dir = source.getParentFile();
            if (dir == null) return 0;
            for (DocumentFile child : parent.listFiles()) {
                if (cancelled) break;
                if (!child.isFile()) continue;
                String cname = child.getName();
                if (cname == null || cname.equals(source.getName())) continue;
                String ln = cname.toLowerCase(Locale.ROOT);
                if (!(ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nca"))) continue;
                String sid = PackBuilder.titleIdInName(cname);
                if (sid == null || sid.length() != 16) continue;
                long tid;
                try { tid = Long.parseUnsignedLong(sid, 16); } catch (Exception e) { continue; }
                boolean rel = (tid & ~0xFFFL) == app
                        || ((tid & ~0xFFFFL) == (app & ~0xFFFFL) && (tid & 0xFFFFL) >= 0x1000L);
                if (!rel) continue;
                File dest = new File(dir, cname);
                long len = child.length();
                if (dest.isFile() && len > 0 && dest.length() == len) continue;
                setStep("Copiando archivos relacionados de tu juego: " + cname, 0, -1);
                try (java.io.InputStream in = getContentResolver().openInputStream(child.getUri());
                     FileOutputStream out = new FileOutputStream(dest)) {
                    if (in == null) continue;
                    byte[] buf = new byte[1 << 20];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        if (cancelled) throw new java.io.IOException("cancelled");
                        out.write(buf, 0, n);
                    }
                }
                copied++;
            }
        } catch (Exception ignored) {}
        return copied;
    }

    /** Borra los .xci/.nsp originales ya convertidos en pack, con confirmacion. */
    private void confirmDeleteSource() {
        final java.util.List<File> files = new java.util.ArrayList<>();
        for (File f : sourceFiles) if (f != null && f.isFile()) files.add(f);
        if (files.isEmpty() && sourceFile != null && sourceFile.isFile()) files.add(sourceFile);
        if (files.isEmpty()) return;
        long totalMb = 0;
        StringBuilder list = new StringBuilder();
        for (File f : files) {
            long mb = Math.round(f.length() / (1024.0 * 1024.0));
            totalMb += mb;
            list.append("\u2022 ").append(f.getName()).append(" (").append(mb).append(" MB)\n");
        }
        final long freedMb = totalMb;
        final boolean plural = files.size() > 1;
        new android.app.AlertDialog.Builder(this)
                .setTitle(plural ? "Borrar los archivos originales" : "Borrar el archivo original")
                .setMessage("El pack ya quedo creado y listo para jugar.\n\n"
                        + list.toString()
                        + "\nSi los borras recuperas ese espacio (" + freedMb + " MB). Esto no se puede deshacer: "
                        + "para volver a crearlo necesitarias tu copia del juego otra vez.")
                .setPositiveButton("Si, borrar", (d, w) -> new Thread(() -> {
                    int okCount = 0;
                    for (File f : files) if (f.delete()) okCount++;
                    final int okFinal = okCount;
                    final String msg = okCount == files.size()
                            ? (plural ? "Archivos originales borrados. Liberados " + freedMb + " MB."
                                      : "Archivo original borrado. Liberados " + freedMb + " MB.")
                            : "Se borraron " + okCount + " de " + files.size() + " archivos. "
                              + "Los demas no se pudieron borrar (permiso del sistema); "
                              + "borralos desde tu explorador de archivos.";
                    runOnUiThread(() -> {
                        if (okFinal == files.size()) btnDeleteSource.setVisibility(View.GONE);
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
