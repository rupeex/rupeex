package com.rupeex.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.R;
import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.graphics.tiers.GraphicsTier;
import com.rupeex.core.importer.RupeeXImporter;
import com.rupeex.core.meta.GameMeta;
import com.rupeex.core.pack.PackLocator;
import com.rupeex.core.ui.WiiSound;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Ficha de un juego, estilo canal abierto: portada grande, descripcion,
 * genero, modo (un jugador / multijugador), valoracion, año y desarrolladora
 * desde la ficha publica de la tienda, mas las acciones del juego.
 */
public class GameDetailActivity extends BaseActivity {

    private String title = "";
    private String titleId = "";
    private String gamePath = "";
    private String packPath = "";
    private String sourceType = "";
    private String sourceUri = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_game_detail);

        Intent i = getIntent();
        title = nullToEmpty(i.getStringExtra("d_title"));
        titleId = nullToEmpty(i.getStringExtra("d_title_id"));
        gamePath = nullToEmpty(i.getStringExtra("d_game_path"));
        packPath = nullToEmpty(i.getStringExtra("d_pack_path"));
        sourceType = nullToEmpty(i.getStringExtra("d_source_type"));
        sourceUri = nullToEmpty(i.getStringExtra("d_source_uri"));
        int minFps = i.getIntExtra("d_min_fps", 0);
        int maxFps = i.getIntExtra("d_max_fps", 0);
        String levelName = i.getStringExtra("d_level");
        FpsPredictor.PerformanceLevel level = null;
        try {
            level = FpsPredictor.PerformanceLevel.valueOf(levelName == null ? "" : levelName);
        } catch (Exception ignored) {}

        if (getSupportActionBar() != null) {
            getSupportActionBar().setTitle(title);
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
        }

        ImageView cover = findViewById(R.id.iv_cover_big);
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            cover.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), 36f);
                }
            });
            cover.setClipToOutline(true);
        }
        CoverArt.loadInto(cover, titleId, title);

        TextView tvTitle = findViewById(R.id.tv_detail_title);
        tvTitle.setText(title);
        TextView tvId = findViewById(R.id.tv_detail_id);
        tvId.setText(getString(R.string.detail_id_fmt, titleId.isEmpty() ? "—" : titleId));

        TextView tvPerf = findViewById(R.id.tv_perf_pill);
        if (tvPerf != null && level != null) {
            tvPerf.setText(FpsPredictor.getIndicator(this, level));
            tvPerf.setTextColor(FpsPredictor.getColor(level));
        }
        TextView tvFps = findViewById(R.id.tv_detail_fps);
        if (tvFps != null) tvFps.setText(getString(R.string.detail_fps_fmt, minFps, maxFps));

        boolean ready = !packPath.isEmpty() && PackLocator.isReady(new File(packPath));
        boolean archive = "xci".equals(sourceType) || "nsp".equals(sourceType);

        Button btnPlay = findViewById(R.id.btn_detail_play);
        Button btnCreate = findViewById(R.id.btn_detail_create);
        Button btnContents = findViewById(R.id.btn_detail_contents);
        Button btnBack = findViewById(R.id.btn_detail_back);

        btnPlay.setVisibility(ready ? View.VISIBLE : View.GONE);
        // Sin pack listo mostramos Crear pack: para un archivo .xci/.nsp y tambien
        // para un dump suelto (la biblioteca resuelve el acceso si viene por SAF).
        // Con el pack ya listo y el archivo original presente, ofrecemos rehacerlo.
        boolean showCreate = !ready && (archive || !gamePath.isEmpty() || !sourceUri.isEmpty())
                || (ready && archive);
        btnCreate.setVisibility(showCreate ? View.VISIBLE : View.GONE);
        if (ready && archive) btnCreate.setText(getString(R.string.detail_recreate));
        btnContents.setVisibility(View.VISIBLE);

        // Prediccion minima para reutilizar el lector de contenido aqui mismo.
        final FpsPredictor.Prediction prediction = new FpsPredictor.Prediction(
                title, titleId, GraphicsTier.LOW,
                level != null ? level : FpsPredictor.PerformanceLevel.MAY_STRUGGLE,
                minFps, maxFps, "");
        prediction.gamePath = gamePath.isEmpty() ? null : gamePath;
        prediction.packPath = packPath.isEmpty() ? null : packPath;
        prediction.sourceType = sourceType;
        prediction.sourceUri = sourceUri.isEmpty() ? null : sourceUri;

        btnPlay.setOnClickListener(v -> {
            WiiSound.click(this);
            Intent g = new Intent(this, GameActivity.class);
            g.putExtra("game_path", packPath);
            g.putExtra("game_name", title);
            g.putExtra("title_id", titleId);
            startActivity(g);
        });
        btnCreate.setOnClickListener(v -> {
            WiiSound.click(this);
            createPack();
        });
        btnContents.setOnClickListener(v -> {
            WiiSound.click(this);
            // El contenido se muestra aqui, sin volver a la pantalla principal.
            showContents(prediction);
        });
        btnBack.setOnClickListener(v -> {
            WiiSound.click(this);
            finish();
        });

        final TextView tvLoading = findViewById(R.id.tv_meta_loading);
        final TextView tvDesc = findViewById(R.id.tv_desc);
        final TextView tvGenre = findViewById(R.id.tv_genre);
        final TextView tvPlayers = findViewById(R.id.tv_players);
        final TextView tvRating = findViewById(R.id.tv_rating);
        final TextView tvYear = findViewById(R.id.tv_year);
        final TextView tvDev = findViewById(R.id.tv_developer);
        final TextView tvSize = findViewById(R.id.tv_file_size);
        final String key = CoverArt.keyFor(titleId, title);
        new Thread(() -> {
            GameMeta m = GameMeta.load(this, key, title);
            runOnUiThread(() -> {
                if (tvLoading != null) tvLoading.setVisibility(View.GONE);
                if (tvDesc != null) {
                    tvDesc.setText(m.description.isEmpty()
                            ? getString(R.string.detail_no_description)
                            : m.description);
                }
                setText(tvGenre, m.genre);
                setText(tvPlayers, m.players);
                setText(tvRating, m.rating);
                setText(tvYear, m.year);
                setText(tvDev, m.developer);
                setText(tvSize, m.fileSize);
            });
        }, "rupeex-ficha").start();
    }

    private static void setText(TextView tv, String v) {
        if (tv != null) tv.setText(GameMeta.orDash(v));
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    /** Contenido del juego (base, actualizaciones, DLC) en un diálogo estilo Wii
     *  con 3 secciones separadas, cada una con sus miniaturas. */
    private void showContents(FpsPredictor.Prediction prediction) {
        // Escanear carpeta padre para encontrar archivos hermanos (base/update/DLC sueltos)
        // Igual que hace la pulsación larga en la biblioteca.
        List<FpsPredictor.Prediction> siblings = new ArrayList<>();
        if (prediction.gamePath != null) {
            File self = new File(prediction.gamePath);
            File parent = self.getParentFile();
            if (parent != null && parent.isDirectory()) {
                File[] sibs = parent.listFiles((d, n) -> {
                    String ln = n.toLowerCase(java.util.Locale.ROOT);
                    return ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nca");
                });
                if (sibs != null) {
                    for (File s : sibs) {
                        if (s.equals(self)) continue;
                        String name = s.getName().replaceAll("(?i)\\.(nsp|xci|nca)$", "");
                        String tid = extractTitleId(name);
                        FpsPredictor.Prediction sp = new FpsPredictor.Prediction(
                                name, tid, GraphicsTier.LOW,
                                FpsPredictor.PerformanceLevel.MAY_STRUGGLE, 0, 0, "");
                        sp.gamePath = s.getAbsolutePath();
                        sp.sourceType = s.getName().toLowerCase(java.util.Locale.ROOT).endsWith(".nsp") ? "nsp" : "xci";
                        siblings.add(sp);
                    }
                }
            }
        }
        GameContents.Contents c = GameContents.collect(this, prediction, siblings);
        showContentsDialog(c);
    }

    /** Extrae Title ID (16 hex) del nombre de archivo, igual que en RupeeXMainActivity. */
    private String extractTitleId(String name) {
        if (name == null) return "0100000000000000";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9A-Fa-f]{16}").matcher(name);
        if (m.find()) return m.group().toUpperCase();
        return "0100000000000000";
    }

    /** Muestra el diálogo Wii con 3 secciones: Base, Actualizaciones, DLC. */
    private void showContentsDialog(GameContents.Contents c) {
        View dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_game_contents, null);
        LinearLayout llBase = dialogView.findViewById(R.id.ll_section_base);
        LinearLayout llUpdates = dialogView.findViewById(R.id.ll_section_updates);
        LinearLayout llDlc = dialogView.findViewById(R.id.ll_section_dlc);
        RecyclerView rvBase = dialogView.findViewById(R.id.rv_base);
        RecyclerView rvUpdates = dialogView.findViewById(R.id.rv_updates);
        RecyclerView rvDlc = dialogView.findViewById(R.id.rv_dlc);
        TextView tvNone = dialogView.findViewById(R.id.tv_no_contents);

        ContentItemAdapter adapterBase = new ContentItemAdapter();
        ContentItemAdapter adapterUpdates = new ContentItemAdapter();
        ContentItemAdapter adapterDlc = new ContentItemAdapter();

        rvBase.setLayoutManager(new LinearLayoutManager(this));
        rvUpdates.setLayoutManager(new LinearLayoutManager(this));
        rvDlc.setLayoutManager(new LinearLayoutManager(this));
        rvBase.setAdapter(adapterBase);
        rvUpdates.setAdapter(adapterUpdates);
        rvDlc.setAdapter(adapterDlc);

        // Separar por kind: 0=base, 1=actualización, 2=DLC
        List<RupeeXImporter.Title> baseItems = new ArrayList<>();
        List<RupeeXImporter.Title> updateItems = new ArrayList<>();
        List<RupeeXImporter.Title> dlcItems = new ArrayList<>();

        for (RupeeXImporter.Title t : c.titles) {
            if (t.kind == 0) baseItems.add(t);
            else if (t.kind == 1) updateItems.add(t);
            else if (t.kind == 2) dlcItems.add(t);
        }

        adapterBase.setItems(baseItems);
        adapterUpdates.setItems(updateItems);
        adapterDlc.setItems(dlcItems);

        // Siempre mostrar las 3 secciones; si están vacías, mostrar mensaje informativo
        if (baseItems.isEmpty()) {
            showEmptySection(llBase, rvBase, getEmptyMessage(c, 0));
        }
        if (updateItems.isEmpty()) {
            showEmptySection(llUpdates, rvUpdates, getEmptyMessage(c, 1));
        }
        if (dlcItems.isEmpty()) {
            showEmptySection(llDlc, rvDlc, getEmptyMessage(c, 2));
        }

        // Mensaje de estado global (claves, firmware, title_id)
        if (!c.status.isEmpty()) {
            String statusMsg = getStatusMessage(c.status, c.isArchive);
            if (statusMsg != null) {
                TextView tvStatus = new TextView(this);
                tvStatus.setText(statusMsg);
                tvStatus.setTextColor(0xFFE65100); // naranja
                tvStatus.setTextSize(13);
                int pad = (int) (16 * getResources().getDisplayMetrics().density);
                tvStatus.setPadding(pad, pad, pad, pad);
                ((LinearLayout) dialogView.findViewById(R.id.ll_contents_root)).addView(tvStatus, 0);
            }
        }

        android.app.AlertDialog dlg = new android.app.AlertDialog.Builder(this)
                .setTitle(title)
                .setView(dialogView)
                .setPositiveButton(getString(R.string.contents_close), null)
                .create();
        dlg.show();
    }

    /** Muestra mensaje en sección vacía. */
    private void showEmptySection(LinearLayout section, RecyclerView rv, String msg) {
        rv.setVisibility(View.GONE);
        TextView tv = new TextView(this);
        tv.setText(msg);
        tv.setTextColor(0xFF757575); // gris
        tv.setTextSize(13);
        tv.setGravity(android.view.Gravity.CENTER);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        tv.setPadding(pad, pad, pad, pad);
        section.addView(tv);
    }

    /** Mensaje según tipo de sección vacía y estado. */
    private String getEmptyMessage(GameContents.Contents c, int kind) {
        if ("no_keys".equals(c.status)) {
            return c.isArchive
                    ? getString(R.string.contents_no_keys_archive)
                    : getString(R.string.contents_no_keys_pack);
        }
        if ("no_firmware".equals(c.status)) {
            return getString(R.string.contents_no_firmware);
        }
        if ("no_title_id".equals(c.status)) {
            return getString(R.string.contents_no_title_id);
        }
        switch (kind) {
            case 0: return getString(R.string.contents_no_base);
            case 1: return getString(R.string.contents_no_updates);
            case 2: return getString(R.string.contents_no_dlc);
            default: return "";
        }
    }

    /** Mensaje de estado global. */
    private String getStatusMessage(String status, boolean isArchive) {
        switch (status) {
            case "no_keys":
                return isArchive
                        ? getString(R.string.contents_status_no_keys_archive)
                        : getString(R.string.contents_status_no_keys_pack);
            case "no_firmware":
                return getString(R.string.contents_status_no_firmware);
            case "no_title_id":
                return getString(R.string.contents_status_no_title_id);
            default:
                return null;
        }
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    /** Crear pack: directo si la ruta es real y legible; si vino por SAF, la
     *  biblioteca lo resuelve (copia a cache) con la accion pendiente. */
    private void createPack() {
        boolean viaSaf = sourceUri.startsWith("content://");
        if (!viaSaf && !gamePath.isEmpty() && gamePath.startsWith("/") && new File(gamePath).isFile()) {
            Intent p = new Intent(this, PackBuildActivity.class);
            p.putExtra("game_path", gamePath);
            p.putExtra("game_name", title);
            startActivity(p);
        } else {
            backWithPending("create:" + titleId);
        }
    }

    private void backWithPending(String pendingAction) {
        Intent m = new Intent(this, RupeeXMainActivity.class);
        m.putExtra("pending_action", pendingAction);
        m.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(m);
        finish();
    }
}
