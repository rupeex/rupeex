package com.rupeex.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.core.device.detector.DeviceDetector.DeviceInfo;
import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.fps.predictor.FpsPredictor.Prediction;
import com.rupeex.core.meta.GameMeta;
import com.rupeex.core.ui.AppLang;
import com.google.android.material.button.MaterialButton;
import com.rupeex.core.graphics.tiers.GraphicsTier;
import com.rupeex.core.importer.RupeeXImporter;
import com.rupeex.core.pack.PackBuilder;
import com.rupeex.core.scanner.GameScanner;
import com.rupeex.store.donations.DonationsActivity;

import com.rupeex.R;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * Actividad principal de RupeeX.
 *
 * Características:
 * - Selector de carpeta para elegir dónde están los juegos
 * - Escaneo real de juegos (carpetas con base/exefs o archivos .nup)
 * - Lista de juegos con indicador de rendimiento (OK / ! / X)
 * - Detección automática de dispositivo
 * - Gráficos BAJO por defecto para máxima fluidez
 * - Tema azul y verde estilo Nintendo Switch
 * - Totalmente gratuito con donaciones opcionales vía Binance Pay o PayPal al correo
 */
public class RupeeXMainActivity extends BaseActivity implements GameListAdapter.OnGameClickListener {

    private static final String PREFS_NAME = "rupeex_settings";
    private static final String PREF_GAMES_FOLDER = "games_folder_uri";

    private RecyclerView gamesRecyclerView;
    private GameListAdapter gamesAdapter;
    private DeviceInfo deviceInfo;
    private FpsPredictor fpsPredictor;
    private TextView tvLibraryTitle;
    private TextView tvLibraryHint;

    // Biblioteca por pestañas: 0 bien, 1 regular, 2 difícil, 3 archivos XCI/NSP.
    private final List<Prediction> allPredictions = new ArrayList<>();
    private final java.util.Set<String> twinPackPaths = new java.util.HashSet<>();
    private MaterialButton[] tabButtons;
    private int currentTab = 0;
    private boolean firstResume = true;

    // Barra inferior estilo consola + vista de la biblioteca (lista/cuadrícula).
    // Solo iconos pequenos al final, sin texto (el texto va en contentDescription).
    private android.widget.ImageButton btnBarFilter;
    private android.widget.ImageButton btnBarView;
    private boolean gridView = false;
    // Accion que pide la ficha del juego al volver (contents:<id> / create:<id>).
    private String pendingAction = null;
    // Categoria (genero) elegida en el filtro inferior; "" = todas.
    private String selectedCategory = "";
    private volatile boolean genresLoading = false;
    // Idioma con el que se creo esta actividad: si cambia en Ajustes, recrear.
    private String langAtCreate = "system";
    private View btnChooseFolder;

    private final ActivityResultLauncher<Intent> folderPickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null) {
                    Uri uri = result.getData().getData();
                    if (uri != null) {
                        // Dar permiso persistente para leer la carpeta
                        getContentResolver().takePersistableUriPermission(uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);

                        // Guardar URI
                        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
                        prefs.edit().putString(PREF_GAMES_FOLDER, uri.toString()).apply();
                        updateChooseFolderVisibility();

                        // Escanear y mostrar juegos
                        loadGamesFromFolder(uri);
                    }
                }
            });

    // Sin juegos de ejemplo: la biblioteca muestra solo juegos reales escaneados
    // de la carpeta que elige el usuario (dumps, .nup, .nsp/.xci), como el launcher original.
    // (Crear pack se hace desde cada juego de la biblioteca o su ficha; el boton
    // suelto "crear desde un archivo" se elimino.)

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_RupeeX);
        super.onCreate(savedInstanceState);
        langAtCreate = AppLang.selected(this);
        setContentView(R.layout.activity_main);

        tvLibraryTitle = findViewById(R.id.tv_library_title);
        tvLibraryHint = findViewById(R.id.tv_library_hint);
        setupTabs();
        setupBottomBar();
        handlePendingIntent(getIntent());

        // El MaterialToolbar del layout necesita su listener explicito:
        // sin el, los botones Ajustes/Donar de la barra no responden.
        com.google.android.material.appbar.MaterialToolbar toolbar = findViewById(R.id.toolbar);
        if (toolbar != null) {
            toolbar.setOnMenuItemClickListener(item -> onOptionsItemSelected(item));
        }

        try {
            DeviceDetector detector = new DeviceDetector(this);
            deviceInfo = detector.detect();
            fpsPredictor = new FpsPredictor(deviceInfo);

            Toast.makeText(this, getString(R.string.device_detected_toast,
                    deviceInfo.model, deviceInfo.tier), Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            deviceInfo = null;
            fpsPredictor = null;
        }

        // Configurar RecyclerView (lista por defecto; la barra inferior cambia a cuadrícula)
        gamesRecyclerView = findViewById(R.id.rv_games);
        gamesRecyclerView.setLayoutManager(new LinearLayoutManager(this));

        // Botón elegir carpeta de juegos: solo aparece sin carpeta elegida
        // (con carpeta, se cambia desde Ajustes > Carpeta de juegos).
        btnChooseFolder = findViewById(R.id.btn_choose_folder);
        if (btnChooseFolder != null) {
            btnChooseFolder.setOnClickListener(v -> openFolderPicker());
        }
        updateChooseFolderVisibility();

        // Wizard de primera ejecución
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        if (!FirstRunWizardActivity.isWizardDone(prefs)) {
            startActivity(new Intent(this, FirstRunWizardActivity.class));
            // No terminamos aquí; el usuario vuelve y onResume reescaneará
        } else {
            // Cargar juegos reales: si hay carpeta guardada, escanearla; si no, biblioteca vacia
            String savedUri = prefs.getString(PREF_GAMES_FOLDER, null);
            if (savedUri != null) {
                Uri uri = Uri.parse(savedUri);
                loadGamesFromFolder(uri);
            } else {
                showEmptyState();
            }
        }
    }

    /** El botón de elegir carpeta solo se ve cuando aun no hay carpeta elegida. */
    private void updateChooseFolderVisibility() {
        if (btnChooseFolder == null) return;
        String saved = getSharedPreferences(PREFS_NAME, MODE_PRIVATE)
                .getString(PREF_GAMES_FOLDER, null);
        btnChooseFolder.setVisibility(saved == null ? View.VISIBLE : View.GONE);
    }

    private String graphicsName(GraphicsTier tier) {
        if (tier == GraphicsTier.HIGH) return getString(R.string.graphics_high);
        if (tier == GraphicsTier.MEDIUM) return getString(R.string.graphics_medium);
        return getString(R.string.graphics_low);
    }

    /** Al volver de crear un pack (o de Ajustes) se reescanea: el pack nuevo
     *  aparece como listo y un XCI borrado ya no sale en la biblioteca. */
    @Override
    protected void onResume() {
        super.onResume();
        // Si el idioma cambio en Ajustes, recrear para aplicar los textos nuevos.
        if (!AppLang.selected(this).equals(langAtCreate)) {
            recreate();
            return;
        }
        updateChooseFolderVisibility();
        if (firstResume) { firstResume = false; return; }
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedUri = prefs.getString(PREF_GAMES_FOLDER, null);
        if (savedUri != null) loadGamesFromFolder(Uri.parse(savedUri));
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handlePendingIntent(intent);
    }

    /** Acciones que llegan de la ficha del juego (ver contenido / crear pack). */
    private void handlePendingIntent(Intent intent) {
        if (intent == null) return;
        String p = intent.getStringExtra("pending_action");
        if (p != null && !p.isEmpty()) {
            pendingAction = p;
            processPendingAction();
        }
    }

    private void processPendingAction() {
        if (pendingAction == null || pendingAction.isEmpty()) return;
        String p = pendingAction;
        int sep = p.indexOf(':');
        if (sep < 0) { pendingAction = null; return; }
        String action = p.substring(0, sep);
        String tid = p.substring(sep + 1);
        Prediction found = findPredictionById(tid);
        if (found == null) return; // aun escaneando: se reintenta al cargar la biblioteca
        pendingAction = null;
        if ("contents".equals(action)) showContents(found);
        else if ("create".equals(action)) openCreate(found);
    }

    private Prediction findPredictionById(String tid) {
        if (tid == null || tid.isEmpty()) return null;
        Prediction fallback = null;
        for (Prediction q : allPredictions) {
            if (tid.equalsIgnoreCase(q.titleId)) {
                // Si hay pack listo, preferir esa fila (es la jugable).
                if (q.packPath != null) return q;
                if (fallback == null) fallback = q;
            }
        }
        return fallback;
    }

    /**
     * Barra inferior estilo consola (reemplaza al antiguo botón flotante, que
     * no tenia accion): solo Filtro (seccion + categoria) y Vista lista/
     * cuadricula, con iconos. Ajustes (tuerca) y Donar (corazon) ya estan
     * arriba en la barra de titulo: duplicarlos aqui no aportaba nada.
     */
    private void setupBottomBar() {
        btnBarFilter = findViewById(R.id.btn_bar_filter);
        btnBarView = findViewById(R.id.btn_bar_view);
        if (btnBarFilter != null) btnBarFilter.setOnClickListener(v -> {
            com.rupeex.core.ui.WiiSound.click(this);
            showFilterDialog();
        });
        if (btnBarView != null) btnBarView.setOnClickListener(v -> {
            com.rupeex.core.ui.WiiSound.click(this);
            gridView = !gridView;
            applyViewMode();
        });
        updateFilterLabel();
        updateViewLabel();
    }

    private String tabShort(int tab) {
        switch (tab) {
            case 0: return getString(R.string.tab_short_good);
            case 1: return getString(R.string.tab_short_fair);
            case 2: return getString(R.string.tab_short_bad);
            default: return getString(R.string.tab_short_archive);
        }
    }

    private String tabLong(int tab) {
        switch (tab) {
            case 0: return getString(R.string.filter_long_good);
            case 1: return getString(R.string.filter_long_fair);
            case 2: return getString(R.string.filter_long_bad);
            default: return getString(R.string.filter_long_archive);
        }
    }

    private void updateFilterLabel() {
        if (btnBarFilter != null) {
            String tab = tabShort(Math.max(0, Math.min(3, currentTab)));
            boolean byCategory = selectedCategory != null && !selectedCategory.isEmpty();
            // Sin texto en la barra: el estado actual va en contentDescription
            // y, si hay categoria elegida, el embudo cambia a amarillo.
            btnBarFilter.setContentDescription(byCategory
                    ? getString(R.string.filter_label_tab_cat, tab, selectedCategory)
                    : getString(R.string.filter_label_tab, tab));
            btnBarFilter.setImageResource(byCategory ? R.drawable.ic_filter_active : R.drawable.ic_filter);
        }
    }

    private void updateViewLabel() {
        if (btnBarView != null) {
            // Sin texto en la barra: icono del modo actual + descripcion accesible.
            btnBarView.setImageResource(gridView ? R.drawable.ic_view_grid : R.drawable.ic_view_list);
            btnBarView.setContentDescription(
                    gridView ? getString(R.string.view_grid) : getString(R.string.view_list));
        }
    }

    /** Categorias (generos) presentes en la biblioteca, ordenadas. */
    private List<String> collectCategories() {
        java.util.TreeSet<String> set = new java.util.TreeSet<>();
        for (Prediction p : allPredictions) {
            if (p.genre == null) continue;
            for (String g : p.genre.split(",")) {
                String t = g.trim();
                if (!t.isEmpty()) set.add(t);
            }
        }
        return new ArrayList<>(set);
    }

    private static boolean genreMatches(String genre, String category) {
        if (category == null || category.isEmpty()) return true;
        if (genre == null) return false;
        for (String g : genre.split(",")) {
            if (g.trim().equalsIgnoreCase(category)) return true;
        }
        return false;
    }

    private android.widget.RadioButton filterRadio(String text, boolean checked) {
        android.widget.RadioButton rb = new android.widget.RadioButton(this);
        rb.setText(text);
        rb.setTextSize(16);
        rb.setTextColor(0xFF2B2B2B);
        rb.setChecked(checked);
        int pad = (int) (6 * getResources().getDisplayMetrics().density);
        rb.setPadding(pad, pad, pad, pad);
        return rb;
    }

    /** Filtro de la biblioteca: seccion (las 4 pestañas) + categoria/genero. */
    private void showFilterDialog() {
        final List<String> categories = collectCategories();
        final int[] selTab = {currentTab};
        final int[] selCat = {0};
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad, pad, pad);

        android.widget.TextView hTab = new android.widget.TextView(this);
        hTab.setText(getString(R.string.filter_section_tab));
        hTab.setTextColor(0xFF0073A8);
        hTab.setTextSize(15);
        hTab.setTypeface(null, android.graphics.Typeface.BOLD);
        box.addView(hTab);

        android.widget.RadioGroup rgTabs = new android.widget.RadioGroup(this);
        for (int i = 0; i < 4; i++) {
            android.widget.RadioButton rb = filterRadio(tabLong(i), i == currentTab);
            final int t = i;
            rb.setOnCheckedChangeListener((b, checked) -> { if (checked) selTab[0] = t; });
            rgTabs.addView(rb);
        }
        box.addView(rgTabs);

        android.widget.TextView hCat = new android.widget.TextView(this);
        hCat.setText(getString(R.string.filter_section_category));
        hCat.setTextColor(0xFF0073A8);
        hCat.setTextSize(15);
        hCat.setTypeface(null, android.graphics.Typeface.BOLD);
        hCat.setPadding(0, pad / 2, 0, 0);
        box.addView(hCat);

        android.widget.RadioGroup rgCats = new android.widget.RadioGroup(this);
        android.widget.RadioButton all = filterRadio(getString(R.string.filter_all_categories),
                selectedCategory == null || selectedCategory.isEmpty());
        all.setOnCheckedChangeListener((b, checked) -> { if (checked) selCat[0] = 0; });
        rgCats.addView(all);
        for (int i = 0; i < categories.size(); i++) {
            String c = categories.get(i);
            android.widget.RadioButton rb = filterRadio(c, c.equals(selectedCategory));
            final int idx = i + 1;
            rb.setOnCheckedChangeListener((b, checked) -> { if (checked) selCat[0] = idx; });
            rgCats.addView(rb);
        }
        android.widget.ScrollView catScroll = new android.widget.ScrollView(this);
        catScroll.addView(rgCats);
        int maxH = (int) (180 * getResources().getDisplayMetrics().density);
        catScroll.setLayoutParams(new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, maxH));
        box.addView(catScroll);

        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.filter_title))
                .setView(box)
                .setPositiveButton(getString(R.string.filter_apply), (d, w) -> {
                    currentTab = selTab[0];
                    selectedCategory = selCat[0] <= 0 || selCat[0] > categories.size()
                            ? "" : categories.get(selCat[0] - 1);
                    updateTabStyles();
                    updateFilterLabel();
                    applyTabFilter();
                })
                .setNegativeButton(getString(R.string.cancel), null)
                .show();
    }

    /** Aplica el modo de vista actual (lista = 1 columna, cuadricula = 2). */
    private void applyViewMode() {
        updateViewLabel();
        if (gamesRecyclerView != null) {
            gamesRecyclerView.setLayoutManager(gridView
                    ? new GridLayoutManager(this, 2)
                    : new LinearLayoutManager(this));
        }
        applyTabFilter();
    }

    // ------------------------------------------------------------ pestañas

    private void setupTabs() {
        // Pestaña inicial elegida por el usuario en Ajustes > Biblioteca.
        try {
            SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
            int saved = prefs.getInt(RupeeXSettingsActivity.PREF_DEFAULT_TAB, 0);
            if (saved >= 0 && saved <= 3) currentTab = saved;
        } catch (Exception ignored) {}
        tabButtons = new MaterialButton[]{
                findViewById(R.id.tab_good),
                findViewById(R.id.tab_fair),
                findViewById(R.id.tab_bad),
                findViewById(R.id.tab_archive)};
        for (int i = 0; i < tabButtons.length; i++) {
            final int t = i;
            if (tabButtons[i] != null) {
                tabButtons[i].setOnClickListener(v -> {
                    com.rupeex.core.ui.WiiSound.click(this);
                    currentTab = t;
                    updateTabStyles();
                    updateFilterLabel();
                    applyTabFilter();
                });
            }
        }
        updateTabStyles();
    }

    private void updateTabStyles() {
        if (tabButtons == null) return;
        for (int i = 0; i < tabButtons.length; i++) {
            MaterialButton b = tabButtons[i];
            if (b == null) continue;
            if (i == currentTab) {
                b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0xFF0096D6));
                b.setTextColor(0xFFFFFFFF);
            } else {
                b.setBackgroundTintList(android.content.res.ColorStateList.valueOf(0x00000000));
                b.setTextColor(0xFF0073A8);
            }
        }
    }

    private static FpsPredictor.PerformanceLevel levelForTab(int tab) {
        switch (tab) {
            case 0: return FpsPredictor.PerformanceLevel.WILL_RUN_WELL;
            case 1: return FpsPredictor.PerformanceLevel.WILL_RUN_FAIR;
            default: return FpsPredictor.PerformanceLevel.MAY_STRUGGLE;
        }
    }

    /** Un XCI/NSP ya convertido se representa por su pack en las pestañas de
     *  rendimiento, para no mostrar el mismo juego dos veces. */
    private boolean hiddenByTwin(Prediction p) {
        return p.isArchive() && p.packPath != null && twinPackPaths.contains(p.packPath);
    }

    private void updateTabCounts() {
        if (tabButtons == null) return;
        int[] counts = new int[4];
        for (Prediction p : allPredictions) {
            if (p.isArchive()) counts[3]++;
            // Las pestañas de rendimiento solo cuentan packs ya creados.
            if (p.packPath == null || hiddenByTwin(p)) continue;
            if (p.level == FpsPredictor.PerformanceLevel.WILL_RUN_WELL) counts[0]++;
            else if (p.level == FpsPredictor.PerformanceLevel.WILL_RUN_FAIR) counts[1]++;
            else if (p.level == FpsPredictor.PerformanceLevel.MAY_STRUGGLE) counts[2]++;
        }
        String[] labels = {getString(R.string.tab_good), getString(R.string.tab_fair),
                getString(R.string.tab_bad), getString(R.string.tab_archive)};
        for (int i = 0; i < 4; i++) {
            if (tabButtons[i] != null) tabButtons[i].setText(labels[i] + " (" + counts[i] + ")");
        }
    }

    private void applyTabFilter() {
        if (gamesRecyclerView == null) return;
        List<Prediction> filtered = new ArrayList<>();
        for (Prediction p : allPredictions) {
            if (!genreMatches(p.genre, selectedCategory)) continue;
            if (currentTab == 3) {
                // XCI / NSP: los archivos originales, para crear packs.
                if (p.isArchive()) filtered.add(p);
            } else if (p.packPath != null && p.level == levelForTab(currentTab) && !hiddenByTwin(p)) {
                // Rendimiento: solo packs ya creados, listos para ejecutar.
                filtered.add(p);
            }
        }
        gamesAdapter = new GameListAdapter(this, filtered, this,
                gridView ? R.layout.item_game_grid : R.layout.item_game);
        gamesRecyclerView.setAdapter(gamesAdapter);
        updateFilterLabel();
        if (tvLibraryHint != null) {
            tvLibraryHint.setText(filtered.isEmpty()
                    ? (currentTab == 3
                        ? getString(R.string.library_hint_archive_empty)
                        : getString(R.string.library_hint_perf_empty))
                    : (currentTab == 3
                        ? getString(R.string.library_hint_archive)
                        : getString(R.string.library_hint_perf)));
        }
    }

    /** Lee el genero de cada juego desde su ficha publica (con cache en el
     *  telefono) para que el filtro por categoria tenga opciones. En segundo
     *  plano y una sola pasada a la vez; al terminar refresca la lista. */
    private void loadGenresInBackground(List<Prediction> snapshot) {
        if (genresLoading) return;
        genresLoading = true;
        new Thread(() -> {
            try {
                for (Prediction p : snapshot) {
                    if (p.genre != null && !p.genre.isEmpty()) continue;
                    try {
                        GameMeta m = GameMeta.load(this,
                                CoverArt.keyFor(p.titleId, p.gameTitle), p.gameTitle);
                        if (m != null && m.genre != null && !m.genre.isEmpty()) p.genre = m.genre;
                    } catch (Exception ignored) {}
                }
            } finally {
                genresLoading = false;
            }
            runOnUiThread(() -> {
                updateFilterLabel();
                applyTabFilter();
            });
        }, "rupeex-generos").start();
    }

    /** Abre el selector de carpeta (SAF) */
    private void openFolderPicker() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION |
                Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        folderPickerLauncher.launch(intent);
    }

    /** Escanea la carpeta elegida y muestra los juegos reales encontrados */
    private void loadGamesFromFolder(Uri folderUri) {
        if (tvLibraryTitle != null) tvLibraryTitle.setText(getString(R.string.library_scanning));

        // Escanear en hilo secundario para no bloquear UI
        new Thread(() -> {
            List<GameScanner.ScannedGame> scanned = GameScanner.scan(this, folderUri);

            // Sumar los packs creados dentro de la app: carpetas con dump extraido
            // (packs/<ID>/base/exefs) y, si existen, paquetes .nup antiguos.
            try {
                File packsRoot = getExternalFilesDir("packs");
                if (packsRoot != null && packsRoot.isDirectory()) {
                    java.util.Set<String> seenPaths = new java.util.HashSet<>();
                    for (GameScanner.ScannedGame g : scanned) seenPaths.add(g.path);
                    File[] subs = packsRoot.listFiles();
                    if (subs != null) for (File sub : subs) {
                        if (!sub.isDirectory()) continue;
                        if (hasPackMain(sub) && seenPaths.add(sub.getAbsolutePath())) {
                            String packName = readPackRecordName(sub);
                            scanned.add(new GameScanner.ScannedGame(
                                    packName != null ? packName : sub.getName(),
                                    sub.getAbsolutePath(), "dump"));
                            continue;
                        }
                        File[] nups = sub.listFiles((d, n) -> n.toLowerCase().endsWith(".nup"));
                        if (nups == null) continue;
                        for (File nup : nups) {
                            String p = nup.getAbsolutePath();
                            if (seenPaths.add(p) && com.rupeex.core.pack.PackLocator.isReady(nup)) {
                                scanned.add(new GameScanner.ScannedGame(sub.getName(), p, "nup"));
                            }
                        }
                    }
                }
            } catch (Exception ignored) {}

            runOnUiThread(() -> {
                if (scanned.isEmpty()) {
                    showEmptyState();
                    Toast.makeText(this, getString(R.string.library_no_games_toast), Toast.LENGTH_LONG).show();
                    return;
                }

                tvLibraryTitle.setText(getString(R.string.library_count_fmt, scanned.size()));

                List<Prediction> predictions = new ArrayList<>();
                for (GameScanner.ScannedGame game : scanned) {
                    String cleanName = GameScanner.cleanGameName(this, game.name);
                    // Extraer title ID del nombre si existe (16 hex chars)
                    String titleId = extractTitleId(game.name);
                    if ("0100000000000000".equals(titleId) && game.path != null
                            && game.path.startsWith("/")) {
                        // Pack creado por RupeeX: el ID real va en su registro.
                        String recId = readPackRecordValue(new File(game.path), "title_id=");
                        if (recId != null && recId.length() == 16) titleId = recId.toUpperCase(java.util.Locale.ROOT);
                    }
                    boolean demanding = isDemandingGame(cleanName);

                    Prediction p;
                    if (fpsPredictor != null) {
                        p = fpsPredictor.predict(this, cleanName, titleId,
                                demanding ? 8 : 4,
                                demanding ? 6144 : 4096,
                                demanding);
                    } else {
                        p = new FpsPredictor.Prediction(cleanName, titleId,
                                GraphicsTier.defaultTier(),
                                FpsPredictor.PerformanceLevel.WILL_RUN_WELL,
                                30, 60, getString(R.string.perf_good));
                    }
                    // Ruta real del juego escaneado (para lanzarlo/crearlo de verdad)
                    String posix = game.path != null && game.path.startsWith("/")
                            ? game.path : GameActivity.safToPosix(game.path);
                    p.gamePath = posix;
                    p.sourceUri = game.path;
                    p.sourceType = game.type != null ? game.type : "";
                    // Pack listo: la propia carpeta si es dump, o el pack creado
                    // desde este XCI/NSP (buscado por su registro rupeex-pack.txt).
                    p.packPath = resolveReadyPack(game, posix, titleId);
                    boolean ready = p.packPath != null;
                    p.description = p.description + (ready
                            ? getString(R.string.library_ready_suffix)
                            : getString(R.string.library_missing_pack_suffix));
                    predictions.add(p);
                }

                twinPackPaths.clear();
                for (Prediction p : predictions) {
                    if (p.packPath != null && !p.isArchive()) twinPackPaths.add(p.packPath);
                }
                allPredictions.clear();
                allPredictions.addAll(predictions);
                updateTabCounts();
                applyTabFilter();
                processPendingAction();
                loadGenresInBackground(new ArrayList<>(predictions));

                // Scroll al inicio
                gamesRecyclerView.scrollToPosition(0);
            });
        }).start();
    }

    /** Biblioteca vacia: ningún juego hasta que el usuario elige su carpeta real */
    private void showEmptyState() {
        tvLibraryTitle.setText(getString(R.string.library_none));
        allPredictions.clear();
        twinPackPaths.clear();
        updateTabCounts();
        gamesAdapter = new GameListAdapter(this, new ArrayList<>(), this,
                gridView ? R.layout.item_game_grid : R.layout.item_game);
        gamesRecyclerView.setAdapter(gamesAdapter);
    }

    /** Nombre guardado en el rupeex-pack.txt de un pack (name=), o null. */
    private static String readPackRecordName(File packDir) {
        String v = readPackRecordValue(packDir, "name=");
        return v != null && !v.isEmpty() ? v : null;
    }

    /** Valor de una clave (title_id=, name=, ...) del rupeex-pack.txt, o null. */
    private static String readPackRecordValue(File packDir, String keyPrefix) {
        File rec = new File(packDir, "rupeex-pack.txt");
        if (!rec.isFile()) return null;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(rec),
                        java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith(keyPrefix)) return t.substring(keyPrefix.length()).trim();
            }
        } catch (Exception ignored) {}
        return null;
    }

    /** Hay ejecutable en base/exefs/main o en updates/<version>/exefs/main. */
    private static boolean hasPackMain(File packDir) {
        if (new File(packDir, "base/exefs/main").isFile()) return true;
        File[] vers = new File(packDir, "updates").listFiles();
        if (vers != null) {
            for (File v : vers) {
                if (v.isDirectory() && new File(v, "exefs/main").isFile()) return true;
            }
        }
        return false;
    }

    /** Carpetas donde se buscan packs ya creados de un archivo suelto. */
    private List<File> packSearchRoots(File archive) {
        List<File> roots = new ArrayList<>();
        File parent = archive != null ? archive.getParentFile() : null;
        if (parent != null) roots.add(parent);
        File packs = getExternalFilesDir("packs");
        if (packs != null) roots.add(packs);
        try {
            SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
            String buildUri = prefs.getString(RupeeXSettingsActivity.PREF_BUILD_URI, null);
            String buildPosix = buildUri != null ? GameActivity.safToPosix(buildUri) : null;
            if (buildPosix != null) roots.add(new File(buildPosix));
        } catch (Exception ignored) {}
        return roots;
    }

    /** Pack creado desde este .xci/.nsp, segun su rupeex-pack.txt (source=). */
    private File findPackBySource(File archive) {
        if (archive == null) return null;
        String target = archive.getAbsolutePath();
        for (File root : packSearchRoots(archive)) {
            File[] subs = root.listFiles();
            if (subs == null) continue;
            for (File sub : subs) {
                if (!sub.isDirectory()) continue;
                File rec = new File(sub, "rupeex-pack.txt");
                if (!rec.isFile()) continue;
                try (java.io.BufferedReader br = new java.io.BufferedReader(
                        new java.io.InputStreamReader(new java.io.FileInputStream(rec),
                                java.nio.charset.StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String t = line.trim();
                        if (t.startsWith("source=") && t.substring("source=".length()).equals(target)) {
                            return sub;
                        }
                        if (t.startsWith("pack_source=") && t.substring("pack_source=".length()).equals(target)) {
                            return sub;
                        }
                    }
                } catch (Exception ignored) {}
            }
        }
        return null;
    }

    /** Ruta del pack listo para esta entrada, o null si falta crearlo. */
    private String resolveReadyPack(GameScanner.ScannedGame game, String posix, String titleId) {
        if (posix == null) return null;
        File src = new File(posix);
        String type = game.type != null ? game.type : "";
        boolean archive = "xci".equals(type) || "nsp".equals(type);
        if (!archive) {
            return com.rupeex.core.pack.PackLocator.isReady(src) ? posix : null;
        }
        File bySource = findPackBySource(src);
        if (bySource != null && com.rupeex.core.pack.PackLocator.isReady(bySource)) {
            return bySource.getAbsolutePath();
        }
        if (titleId != null && !titleId.isEmpty() && !"0100000000000000".equals(titleId)) {
            for (File root : packSearchRoots(src)) {
                File cand = new File(root, titleId);
                if (com.rupeex.core.pack.PackLocator.isReady(cand)) return cand.getAbsolutePath();
            }
        }
        return null;
    }

    /** Extrae el Title ID (16 caracteres hex) del nombre de la carpeta/archivo si existe */
    private String extractTitleId(String name) {
        if (name == null) return "0100000000000000";
        // Buscar secuencia de 16 caracteres hex
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9A-Fa-f]{16}").matcher(name);
        if (m.find()) {
            return m.group().toUpperCase();
        }
        return "0100000000000000";
    }

    /** Determina si un juego es exigente (para predicción) */
    private boolean isDemandingGame(String title) {
        String t = title.toLowerCase();
        return t.contains("zelda") || t.contains("breath") || t.contains("tears") ||
               t.contains("xenoblade") || t.contains("pokemon") || t.contains("pokémon") ||
               t.contains("scarlet") || t.contains("violet") || t.contains("kingdom");
    }

    /** Resuelve el archivo elegido a ruta real (copia a cache solo si no hay ruta directa)
     *  y abre la pantalla de creacion del pack. Muestra un dialogo al instante:
     *  copiar un XCI de mas de 1 GB tarda, y sin mensaje el usuario cree que
     *  el telefono no reacciono y toca de nuevo. */
    private void openCreateForUri(Uri uri) {
        final boolean[] copyCancelled = {false};
        android.widget.TextView dlgMsg = new android.widget.TextView(this);
        dlgMsg.setText(getString(R.string.prep_reading));
        dlgMsg.setTextColor(0xFF2B2B2B);
        dlgMsg.setTextSize(15);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        dlgMsg.setPadding(pad, pad, pad, pad);
        android.widget.LinearLayout dlgBox = new android.widget.LinearLayout(this);
        dlgBox.setOrientation(android.widget.LinearLayout.VERTICAL);
        dlgBox.addView(dlgMsg);
        android.widget.ProgressBar dlgBar = new android.widget.ProgressBar(this);
        dlgBox.addView(dlgBar);
        android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.prep_title))
                .setView(dlgBox)
                .setNegativeButton(getString(R.string.cancel), (d, w) -> copyCancelled[0] = true)
                .create();
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();

        new Thread(() -> {
            String posix = GameActivity.safToPosix(uri.toString());
            File f = posix != null ? new File(posix) : null;
            String name = "juego";
            long totalSize = -1;
            try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) name = c.getString(idx);
                    int sidx = c.getColumnIndex(android.provider.OpenableColumns.SIZE);
                    if (sidx >= 0 && !c.isNull(sidx)) totalSize = c.getLong(sidx);
                }
            } catch (Exception ignored) {}
            final String dispName = name;
            final long dispTotal = totalSize;
            // Ojo: en Descargas la ruta puede "existir" pero no ser legible sin
            // permiso de todos los archivos; probar a abrirla de verdad.
            boolean readable = false;
            if (f != null && f.isFile()) {
                try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                    readable = raf.length() > 0;
                } catch (Exception ignored) {}
            }
            if (!readable) {
                try {
                    File dir = new File(getCacheDir(), "import");
                    dir.mkdirs();
                    f = new File(dir, name);
                    // Reutilizar la copia en cache si ya esta completa (reintentos).
                    if (f.isFile() && dispTotal > 0 && f.length() == dispTotal) {
                        runOnUiThread(() -> dlgMsg.setText(getString(R.string.prep_chosen_fmt, dispName)));
                    } else
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                         java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                        byte[] buf = new byte[1 << 20];
                        int n;
                        long copied = 0;
                        long lastShown = -1;
                        while (in != null && (n = in.read(buf)) > 0) {
                            if (copyCancelled[0]) throw new java.io.IOException("cancelled");
                            out.write(buf, 0, n);
                            copied += n;
                            if (copied - lastShown >= (8L << 20)) {
                                lastShown = copied;
                                final long shownCopied = copied;
                                runOnUiThread(() -> dlgMsg.setText(getString(R.string.prep_copying_fmt, dispName)
                                        + "\n" + (dispTotal > 0
                                            ? getString(R.string.prep_mb_fmt, mb(shownCopied), mb(dispTotal))
                                            : getString(R.string.prep_mb_only_fmt, mb(shownCopied)))
                                        + "\n" + getString(R.string.prep_do_not_close)));
                            }
                        }
                    }
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        dialog.dismiss();
                        Toast.makeText(this,
                                copyCancelled[0] ? getString(R.string.prep_cancelled)
                                        : getString(R.string.prep_failed),
                                Toast.LENGTH_LONG).show();
                    });
                    return;
                }
            }
            final File chosen = f;
            final String chosenName = name;
            runOnUiThread(() -> {
                dialog.dismiss();
                Intent i = new Intent(this, PackBuildActivity.class);
                i.putExtra("game_path", chosen.getAbsolutePath());
                i.putExtra("game_name", chosenName);
                // Para grupos sueltos (base/update/DLC separados) por SAF: con la
                // URI original, Crear pack puede copiar tambien los hermanos.
                i.putExtra("source_uri", uri.toString());
                startActivity(i);
            });
        }).start();
    }

    private static String mb(long bytes) {
        return String.valueOf(Math.round(bytes / (1024.0 * 1024.0)));
    }

    @Override
    public void onGameClick(Prediction prediction) {
        com.rupeex.core.ui.WiiSound.click(this);
        openGameDetail(prediction);
    }

    /** Abre la ficha del juego (canal abierto): portada grande, descripcion,
     *  genero, modo de juego, valoracion, año y desarrolladora. */
    private void openGameDetail(Prediction prediction) {
        Intent i = new Intent(this, GameDetailActivity.class);
        i.putExtra("d_title", prediction.gameTitle != null ? prediction.gameTitle : "");
        i.putExtra("d_title_id", prediction.titleId != null ? prediction.titleId : "");
        i.putExtra("d_game_path", prediction.gamePath != null ? prediction.gamePath : "");
        i.putExtra("d_pack_path", prediction.packPath != null ? prediction.packPath : "");
        i.putExtra("d_source_type", prediction.sourceType != null ? prediction.sourceType : "");
        i.putExtra("d_source_uri", prediction.sourceUri != null ? prediction.sourceUri : "");
        i.putExtra("d_min_fps", prediction.estimatedMinFps);
        i.putExtra("d_max_fps", prediction.estimatedMaxFps);
        i.putExtra("d_level", prediction.level != null ? prediction.level.name() : "");
        startActivity(i);
    }

    // ------------------------------------------------------------ contenido (pulsacion larga)

    /** Pulsacion larga en un juego: menu con su contenido y sus acciones. */
    @Override
    public boolean onGameLongClick(Prediction prediction) {
        boolean ready = prediction.packPath != null
                && com.rupeex.core.pack.PackLocator.isReady(new File(prediction.packPath));
        final List<String> opts = new ArrayList<>();
        opts.add(getString(R.string.action_view_contents));
        opts.add(ready ? getString(R.string.action_play) : getString(R.string.action_create_pack));
        if (ready && prediction.isArchive()) {
            opts.add(getString(R.string.detail_recreate));
            opts.add(getString(R.string.action_delete_original));
        }
        if (ready) {
            opts.add(getString(R.string.action_delete_pack));
        }
        if (prediction.isArchive()) {
            opts.add(getString(R.string.action_delete_archive));
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(prediction.gameTitle)
                .setItems(opts.toArray(new CharSequence[0]), (d, w) -> {
                    int idx = 0;
                    if (w == idx++) showContents(prediction);
                    else if (w == idx++) {
                        if (ready) launchGame(prediction);
                        else openCreate(prediction);
                    } else if (ready && prediction.isArchive() && w == idx++) openCreate(prediction);
                    else if (ready && prediction.isArchive() && w == idx++) confirmDeleteArchive(prediction);
                    else if (ready && w == idx++) confirmDeletePack(prediction);
                    else if (prediction.isArchive() && w == idx++) confirmDeleteArchive(prediction);
                })
                .show();
        return true;
    }

    /** Muestra, en secciones separadas, la base, las actualizaciones y los DLC
     *  que pertenecen al juego (en el pack creado y/o en tu carpeta de archivos).
     *  Usa el mismo dialogo Wii de 3 secciones que la ficha del juego. */
    private void showContents(Prediction prediction) {
        android.widget.TextView loading = new android.widget.TextView(this);
        loading.setText(getString(R.string.contents_loading));
        loading.setTextColor(0xFF2B2B2B);
        loading.setTextSize(15);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        loading.setPadding(pad, pad, pad, pad);
        android.app.AlertDialog progress = new android.app.AlertDialog.Builder(this)
                .setTitle(prediction.gameTitle)
                .setView(loading)
                .create();
        progress.show();

        final List<Prediction> snapshot = new ArrayList<>(allPredictions);
        new Thread(() -> {
            GameContents.Contents c = GameContents.collect(this, prediction, snapshot);
            runOnUiThread(() -> {
                progress.dismiss();
                showContentsDialog(c, prediction.gameTitle);
            });
        }, "rupeex-contenido").start();
    }

    /** Dialogo Wii unificado con 3 secciones: Base, Actualizaciones, DLC. */
    private void showContentsDialog(GameContents.Contents c, String title) {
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

    // El contenido de un juego se lee con GameContents (ver showContents).

    /** Borra el .xci/.nsp original cuando su pack ya esta listo, con confirmacion. */
    private void confirmDeleteArchive(Prediction prediction) {
        final File f = prediction.gamePath != null ? new File(prediction.gamePath) : null;
        if (f == null || !f.isFile()) {
            Toast.makeText(this, getString(R.string.delete_not_found), Toast.LENGTH_LONG).show();
            return;
        }
        long mb = Math.round(f.length() / (1024.0 * 1024.0));
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.delete_title))
                .setMessage(getString(R.string.delete_msg_fmt, f.getName(), mb))
                .setPositiveButton(getString(R.string.delete_yes), (d, w) -> new Thread(() -> {
                    boolean ok = f.delete();
                    final String m = ok
                            ? getString(R.string.delete_done_fmt, mb)
                            : getString(R.string.delete_failed);
                    runOnUiThread(() -> {
                        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                        if (ok) rescanLibrary();
                    });
                }).start())
                .setNegativeButton(getString(R.string.delete_keep), null)
                .show();
    }

    /** Borra el pack creado (carpeta del pack) con confirmacion. */
    private void confirmDeletePack(Prediction prediction) {
        final File packDir = prediction.packPath != null ? new File(prediction.packPath) : null;
        if (packDir == null || !packDir.isDirectory()) {
            Toast.makeText(this, getString(R.string.delete_pack_not_found), Toast.LENGTH_LONG).show();
            return;
        }
        long mb = getDirSizeMb(packDir);
        new android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.delete_pack_title))
                .setMessage(getString(R.string.delete_pack_msg_fmt, packDir.getName(), mb))
                .setPositiveButton(getString(R.string.delete_yes), (d, w) -> new Thread(() -> {
                    boolean ok = deleteDir(packDir);
                    final String m = ok
                            ? getString(R.string.delete_pack_done_fmt, mb)
                            : getString(R.string.delete_pack_failed);
                    runOnUiThread(() -> {
                        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                        if (ok) rescanLibrary();
                    });
                }).start())
                .setNegativeButton(getString(R.string.delete_keep), null)
                .show();
    }

    private long getDirSizeMb(File dir) {
        long size = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) size += f.isDirectory() ? getDirSizeMb(f) : f.length();
        return Math.round(size / (1024.0 * 1024.0));
    }

    private boolean deleteDir(File dir) {
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) {
            if (f.isDirectory()) deleteDir(f);
            else f.delete();
        }
        return dir.delete();
    }

    private void rescanLibrary() {
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedUri = prefs.getString(PREF_GAMES_FOLDER, null);
        if (savedUri != null) loadGamesFromFolder(Uri.parse(savedUri));
    }

    private void openCreate(Prediction prediction) {
        // Un .xci/.nsp de la biblioteca viene por SAF: sin permiso de acceso
        // directo al almacenamiento, abrirlo por ruta falla. Se copia con el
        // mismo flujo que "Crear pack desde un archivo" (dialogo + cache).
        if (prediction.isArchive() && prediction.sourceUri != null
                && prediction.sourceUri.startsWith("content://")) {
            openCreateForUri(Uri.parse(prediction.sourceUri));
            return;
        }
        Intent intent = new Intent(this, PackBuildActivity.class);
        intent.putExtra("game_path", prediction.gamePath);
        intent.putExtra("game_name", prediction.gameTitle);
        startActivity(intent);
    }

    private void launchGame(Prediction prediction) {
        // Lanzar el juego real en la pantalla de juego (host nativo + controles).
        // Si hay pack listo se lanza el pack, no el archivo .xci/.nsp original.
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra("game_path",
                prediction.packPath != null ? prediction.packPath : prediction.gamePath);
        intent.putExtra("game_name", prediction.gameTitle);
        intent.putExtra("title_id", prediction.titleId);
        startActivity(intent);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_settings) {
            openSettings();
            return true;
        }
        if (id == R.id.action_donate) {
            openDonations();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    private void openSettings() {
        Intent intent = new Intent(this, RupeeXSettingsActivity.class);
        startActivity(intent);
    }

    private void openDonations() {
        Intent intent = new Intent(this, DonationsActivity.class);
        startActivity(intent);
    }

    /** Linea para Compartir: estado y version de las prod.keys cargadas en la app.
     *  La "version" sale de la revision mas alta de master_key presente en el
     *  archivo (solo se leen los nombres de las entradas, nunca los valores). */
    private String keysShareLine() {
        java.io.File keys = RupeeXSettingsActivity.internalKeysFile(this);
        if (!keys.isFile() || keys.length() == 0) {
            return getString(R.string.keys_none);
        }
        int maxRev = -1;
        String maxRevText = null;
        boolean hasHeader = false;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(keys), java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^master_key_([0-9a-fA-F]+)\\s*=").matcher("");
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith("header_key")) hasHeader = true;
                m.reset(t);
                if (m.find()) {
                    try {
                        int rev = Integer.parseInt(m.group(1), 16);
                        if (rev > maxRev) { maxRev = rev; maxRevText = m.group(1).toUpperCase(java.util.Locale.ROOT); }
                    } catch (NumberFormatException ignored) {}
                }
            }
        } catch (Exception ignored) {}
        StringBuilder sb = new StringBuilder(getString(R.string.keys_loaded));
        if (maxRevText != null) sb.append(getString(R.string.keys_up_to_fmt, maxRevText));
        if (hasHeader) sb.append(getString(R.string.keys_header_yes));
        else if (maxRev >= 0) sb.append(getString(R.string.keys_header_no));
        return sb.toString();
    }

    /** Linea para Compartir: firmware elegido en Ajustes, su version si el
     *  nombre de la carpeta la trae (p. ej. "Firmware.23.0.0") y si las
     *  fuentes ya fueron instaladas en files/firmware/fonts. */
    private String firmwareShareLine() {
        android.content.SharedPreferences prefs =
                getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
        String name = prefs.getString(RupeeXSettingsActivity.PREF_FIRMWARE_NAME, null);
        java.io.File fontsDir = new java.io.File(
                new java.io.File(getFilesDir(), "firmware"), "fonts");
        String[] fonts = fontsDir.list();
        boolean fontsInstalled = fonts != null && fonts.length > 0;
        if (name == null && !fontsInstalled) {
            return getString(R.string.firmware_none);
        }
        StringBuilder sb = new StringBuilder("Firmware: ");
        if (name != null) {
            sb.append(name);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d+)\\.(\\d+)\\.(\\d+)").matcher(name);
            if (m.find()) sb.append(getString(R.string.firmware_version_fmt, m.group()));
        } else {
            sb.append(getString(R.string.firmware_installed_fonts));
        }
        sb.append(getString(R.string.firmware_fonts_suffix_fmt,
                getString(fontsInstalled ? R.string.firmware_installed_fonts
                        : R.string.firmware_no_fonts)));
        return sb.toString();
    }

    public FpsPredictor getFpsPredictor() {
        return fpsPredictor;
    }

    public DeviceInfo getDeviceInfo() {
        return deviceInfo;
    }
}
