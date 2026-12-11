package com.rupeex.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.rupeex.R;
import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.meta.GameMeta;
import com.rupeex.core.pack.PackLocator;
import com.rupeex.core.ui.WiiSound;

import java.io.File;

/**
 * Ficha de un juego, estilo canal abierto: portada grande, descripcion,
 * genero, modo (un jugador / multijugador), valoracion, año y desarrolladora
 * desde la ficha publica de la tienda, mas las acciones del juego.
 */
public class GameDetailActivity extends AppCompatActivity {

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
        tvId.setText("ID: " + (titleId.isEmpty() ? "—" : titleId));

        TextView tvPerf = findViewById(R.id.tv_perf_pill);
        if (tvPerf != null && level != null) {
            tvPerf.setText(FpsPredictor.getIndicator(level));
            tvPerf.setTextColor(FpsPredictor.getColor(level));
        }
        TextView tvFps = findViewById(R.id.tv_detail_fps);
        if (tvFps != null) tvFps.setText("FPS estimado: " + minFps + " - " + maxFps);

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
        if (ready && archive) btnCreate.setText("Crear pack de nuevo");
        btnContents.setVisibility(View.VISIBLE);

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
            backWithPending("contents:" + titleId);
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
                            ? "Sin descripcion en la ficha publica de este juego."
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
