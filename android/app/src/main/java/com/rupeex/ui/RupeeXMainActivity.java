package com.rupeex.ui;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.core.device.detector.DeviceDetector.DeviceInfo;
import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.fps.predictor.FpsPredictor.Prediction;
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
 * - Totalmente gratuito con donaciones opcionales vía PayPal
 */
public class RupeeXMainActivity extends AppCompatActivity implements GameListAdapter.OnGameClickListener {

    private static final String PREFS_NAME = "rupeex_settings";
    private static final String PREF_GAMES_FOLDER = "games_folder_uri";

    private RecyclerView gamesRecyclerView;
    private GameListAdapter gamesAdapter;
    private DeviceInfo deviceInfo;
    private FpsPredictor fpsPredictor;
    private TextView tvDeviceInfo;
    private TextView tvLibraryTitle;
    private TextView tvLibraryHint;

    // Biblioteca por pestañas: 0 bien, 1 regular, 2 difícil, 3 archivos XCI/NSP.
    private final List<Prediction> allPredictions = new ArrayList<>();
    private final java.util.Set<String> twinPackPaths = new java.util.HashSet<>();
    private MaterialButton[] tabButtons;
    private int currentTab = 0;
    private boolean firstResume = true;

    // Barra inferior estilo consola + vista de la biblioteca (lista/cuadrícula).
    private android.widget.Button btnBarFilter;
    private android.widget.Button btnBarView;
    private boolean gridView = false;
    // Accion que pide la ficha del juego al volver (contents:<id> / create:<id>).
    private String pendingAction = null;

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

                        // Escanear y mostrar juegos
                        loadGamesFromFolder(uri);
                    }
                }
            });

    // Sin juegos de ejemplo: la biblioteca muestra solo juegos reales escaneados
    // de la carpeta que elige el usuario (dumps, .nup, .nsp/.xci), como el launcher original.

    /** "Crear pack desde un archivo": el usuario elige su NSP/XCI (o dump suelto)
     *  y la app lo compila a pack en el telefono (PackBuildActivity). */
    private final ActivityResultLauncher<Intent> createFilePickerLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == Activity.RESULT_OK && result.getData() != null
                        && result.getData().getData() != null) {
                    openCreateForUri(result.getData().getData());
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        setTheme(R.style.Theme_RupeeX);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        tvDeviceInfo = findViewById(R.id.tv_device_info);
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

        // Reloj del menu (arriba a la derecha, como la pantalla de canales clasica).
        final android.widget.TextView tvClock = findViewById(R.id.tv_clock);
        if (tvClock != null) {
            final android.os.Handler clockHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            final Runnable clockTick = new Runnable() {
                @Override
                public void run() {
                    try {
                        tvClock.setText(new java.text.SimpleDateFormat("HH:mm",
                                java.util.Locale.getDefault()).format(new java.util.Date()));
                    } catch (Exception ignored) {}
                    clockHandler.postDelayed(this, 20000);
                }
            };
            clockTick.run();
        }

        try {
            DeviceDetector detector = new DeviceDetector(this);
            deviceInfo = detector.detect();
            fpsPredictor = new FpsPredictor(deviceInfo);

            String deviceMsg = "Dispositivo: " + deviceInfo.manufacturer + " " + deviceInfo.model + "\n" +
                    "Procesador: " + deviceInfo.cpuArchitecture + " (" + deviceInfo.cpuCores + " cores)\n" +
                    "GPU: " + deviceInfo.gpu + "\n" +
                    "RAM: " + deviceInfo.ramTotalMb + " MB\n" +
                    "Vulkan: " + deviceInfo.vulkanVersion + "\n" +
                    "Nivel: " + deviceInfo.tier + " | Graficos por defecto: " + GraphicsTier.defaultTier().displayName;
            tvDeviceInfo.setText(deviceMsg);

            Toast.makeText(this, "RupeeX: " + deviceInfo.model + " detectado (" + deviceInfo.tier + ")", Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
            tvDeviceInfo.setText("Error detectando dispositivo: " + e.getMessage());
            deviceInfo = null;
            fpsPredictor = null;
        }

        // Configurar RecyclerView (lista por defecto; la barra inferior cambia a cuadrícula)
        gamesRecyclerView = findViewById(R.id.rv_games);
        gamesRecyclerView.setLayoutManager(new LinearLayoutManager(this));

        // Botón compartir dispositivo
        View btnShare = findViewById(R.id.btn_share_device);
        if (btnShare != null) {
            btnShare.setOnClickListener(v -> shareDeviceInfo());
        }

        // Botón elegir carpeta de juegos
        View btnChooseFolder = findViewById(R.id.btn_choose_folder);
        if (btnChooseFolder != null) {
            btnChooseFolder.setOnClickListener(v -> openFolderPicker());
        }

        // Botón crear pack desde un archivo suelto (NSP/XCI)
        View btnCreateFromFile = findViewById(R.id.btn_create_from_file);
        if (btnCreateFromFile != null) {
            btnCreateFromFile.setOnClickListener(v -> {
                Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                intent.addCategory(Intent.CATEGORY_OPENABLE);
                intent.setType("*/*");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                createFilePickerLauncher.launch(intent);
            });
        }

        // Cargar juegos reales: si hay carpeta guardada, escanearla; si no, biblioteca vacia
        SharedPreferences prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        String savedUri = prefs.getString(PREF_GAMES_FOLDER, null);
        if (savedUri != null) {
            Uri uri = Uri.parse(savedUri);
            loadGamesFromFolder(uri);
        } else {
            showEmptyState();
        }
    }

    /** Al volver de crear un pack (o de Ajustes) se reescanea: el pack nuevo
     *  aparece como listo y un XCI borrado ya no sale en la biblioteca. */
    @Override
    protected void onResume() {
        super.onResume();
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
     * no tenia accion): Ajustes siempre visible, Filtro de la biblioteca
     * (las mismas cuatro pestañas), cambio de vista Lista/Cuadricula y Donar.
     */
    private void setupBottomBar() {
        btnBarFilter = findViewById(R.id.btn_bar_filter);
        btnBarView = findViewById(R.id.btn_bar_view);
        View btnSettings = findViewById(R.id.btn_bar_settings);
        View btnDonate = findViewById(R.id.btn_bar_donate);
        if (btnSettings != null) btnSettings.setOnClickListener(v -> {
            com.rupeex.core.ui.WiiSound.click(this);
            openSettings();
        });
        if (btnDonate != null) btnDonate.setOnClickListener(v -> {
            com.rupeex.core.ui.WiiSound.click(this);
            openDonations();
        });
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

    private static final String[] TAB_SHORT = {"Bien", "Regular", "Difícil", "XCI/NSP"};
    private static final String[] TAB_LONG = {
            "Correrá bien (packs listos)",
            "Regular (packs listos)",
            "Difícil / no corre (packs listos)",
            "XCI / NSP (archivos para crear packs)"};

    private void updateFilterLabel() {
        if (btnBarFilter != null) {
            btnBarFilter.setText("Filtro: " + TAB_SHORT[Math.max(0, Math.min(3, currentTab))]);
        }
    }

    private void updateViewLabel() {
        if (btnBarView != null) {
            btnBarView.setText(gridView ? "Vista: Cuadrícula" : "Vista: Lista");
        }
    }

    private void showFilterDialog() {
        CharSequence[] items = new CharSequence[4];
        for (int i = 0; i < 4; i++) {
            items[i] = (i == currentTab ? "● " : "○ ") + TAB_LONG[i];
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle("Filtrar la biblioteca")
                .setItems(items, (d, w) -> {
                    currentTab = w;
                    updateTabStyles();
                    updateFilterLabel();
                    applyTabFilter();
                })
                .setNegativeButton("Cancelar", null)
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
        String[] labels = {"Correrá bien", "Regular", "Difícil / no corre", "XCI / NSP"};
        for (int i = 0; i < 4; i++) {
            if (tabButtons[i] != null) tabButtons[i].setText(labels[i] + " (" + counts[i] + ")");
        }
    }

    private void applyTabFilter() {
        List<Prediction> filtered = new ArrayList<>();
        for (Prediction p : allPredictions) {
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
                        ? "No hay archivos XCI/NSP en tu carpeta de juegos."
                        : "No hay packs listos en esta pestaña. Crea packs desde la pestaña XCI / NSP.")
                    : (currentTab == 3
                        ? "Toca un archivo para crear su pack en el telefono. Pulsacion larga: ver actualizaciones y DLC."
                        : "Toca un juego para ejecutarlo. Pulsacion larga: ver actualizaciones y DLC."));
        }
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
        if (tvLibraryTitle != null) tvLibraryTitle.setText("Escaneando tu carpeta de juegos...");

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
                    Toast.makeText(this, "No se encontraron juegos. La carpeta debe contener dumps con base/exefs, paquetes .nup o archivos .nsp/.xci", Toast.LENGTH_LONG).show();
                    return;
                }

                tvLibraryTitle.setText("Tus juegos (" + scanned.size() + " encontrados)");

                List<Prediction> predictions = new ArrayList<>();
                for (GameScanner.ScannedGame game : scanned) {
                    String cleanName = GameScanner.cleanGameName(game.name);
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
                        p = fpsPredictor.predict(cleanName, titleId,
                                demanding ? 8 : 4,
                                demanding ? 6144 : 4096,
                                demanding);
                    } else {
                        p = new FpsPredictor.Prediction(cleanName, titleId,
                                GraphicsTier.defaultTier(),
                                FpsPredictor.PerformanceLevel.WILL_RUN_WELL,
                                30, 60, "Funcionará bien");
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
                            ? "\n[Listo para jugar]"
                            : "\n[Falta crear el pack: tocalo y pulsa Crear pack]");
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

                // Scroll al inicio
                gamesRecyclerView.scrollToPosition(0);
            });
        }).start();
    }

    /** Biblioteca vacia: ningún juego hasta que el usuario elige su carpeta real */
    private void showEmptyState() {
        tvLibraryTitle.setText("Sin juegos todavia - elige tu carpeta de juegos para escanearla");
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
        dlgMsg.setText("Juego elegido\n\nLeyendo tu archivo...\n(No cierres la app)");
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
                .setTitle("Preparando tu juego")
                .setView(dlgBox)
                .setNegativeButton("Cancelar", (d, w) -> copyCancelled[0] = true)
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
                        runOnUiThread(() -> dlgMsg.setText("Juego elegido: " + dispName
                                + "\n\nTu copia ya estaba preparada. Leyendo..."));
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
                                runOnUiThread(() -> dlgMsg.setText("Juego elegido: " + dispName
                                        + "\n\nCopiando tu archivo a RupeeX para leerlo..."
                                        + "\n" + mb(shownCopied)
                                        + (dispTotal > 0 ? " de " + mb(dispTotal) + " MB" : " MB")
                                        + "\n(No cierres la app)"));
                            }
                        }
                    }
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        dialog.dismiss();
                        Toast.makeText(this,
                                copyCancelled[0] ? "Preparacion cancelada"
                                        : "No se pudo leer el archivo elegido",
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
        opts.add("Ver contenido (actualizaciones y DLC)");
        opts.add(ready ? "Jugar" : "Crear pack");
        if (ready && prediction.isArchive()) {
            opts.add("Crear pack de nuevo");
            opts.add("Borrar XCI/NSP original");
        }
        new android.app.AlertDialog.Builder(this)
                .setTitle(prediction.gameTitle)
                .setItems(opts.toArray(new CharSequence[0]), (d, w) -> {
                    String o = opts.get(w);
                    if (o.startsWith("Ver contenido")) showContents(prediction);
                    else if (o.equals("Jugar")) launchGame(prediction);
                    else if (o.equals("Crear pack de nuevo") || o.equals("Crear pack")) openCreate(prediction);
                    else if (o.equals("Borrar XCI/NSP original")) confirmDeleteArchive(prediction);
                })
                .show();
        return true;
    }

    private static final class Contents {
        String appId = "";
        final List<RupeeXImporter.Title> titles = new ArrayList<>();
    }

    /** Muestra, en secciones separadas, la base, las actualizaciones y los DLC
     *  que pertencen al juego (en el pack creado y/o en tu carpeta de archivos). */
    private void showContents(Prediction prediction) {
        android.widget.TextView loading = new android.widget.TextView(this);
        loading.setText("Leyendo el contenido de tu juego...\n(solo cabeceras, es rapido)");
        loading.setTextColor(0xFF2B2B2B);
        loading.setTextSize(15);
        int pad = (int) (24 * getResources().getDisplayMetrics().density);
        loading.setPadding(pad, pad, pad, pad);
        android.app.AlertDialog progress = new android.app.AlertDialog.Builder(this)
                .setTitle(prediction.gameTitle)
                .setView(loading)
                .create();
        progress.show();

        new Thread(() -> {
            Contents c = collectContents(prediction);
            String text = PackBuilder.describeContents(c.titles, c.appId);
            String full = (c.appId == null || c.appId.isEmpty() ? "" : "ID base: " + c.appId + "\n\n") + text;
            runOnUiThread(() -> {
                progress.dismiss();
                android.widget.TextView tv = new android.widget.TextView(this);
                tv.setText(full);
                tv.setTextColor(0xFF2B2B2B);
                tv.setTextSize(14);
                tv.setPadding(pad, pad, pad, pad);
                android.widget.ScrollView sv = new android.widget.ScrollView(this);
                sv.addView(tv);
                new android.app.AlertDialog.Builder(this)
                        .setTitle(prediction.gameTitle)
                        .setView(sv)
                        .setPositiveButton("Cerrar", null)
                        .show();
            });
        }, "rupeex-contenido").start();
    }

    /**
     * Junta el contenido del juego desde tres sitios y lo deduplica:
     * 1) el registro del pack creado (rupeex-pack.txt: cada archivo usado) y
     *    sus carpetas updates//aoc/;
     * 2) si la fuente es una carpeta dump, sus updates/ y dlc/;
     * 3) los archivos NSP/XCI/NCA hermanos de la misma carpeta que sondean
     *    como este juego (base, actualizaciones sueltas y DLC sueltos), con
     *    respaldo por el Title ID del nombre si un archivo no se puede abrir.
     */
    private Contents collectContents(Prediction p) {
        Contents c = new Contents();
        c.appId = guessAppId(p);

        if (p.packPath != null) {
            File packDir = new File(p.packPath);
            String recId = readPackRecordValue(packDir, "title_id=");
            if (recId != null && recId.length() == 16) c.appId = recId.toUpperCase(java.util.Locale.ROOT);
            addPackRecordTitles(packDir, c);
            scanDumpFolders(packDir, c, true);
        }

        if (p.gamePath != null && !p.isArchive()) {
            File srcDir = new File(p.gamePath);
            if (srcDir.isDirectory()) scanDumpFolders(srcDir, c, false);
        }

        if (p.isArchive() && p.gamePath != null) {
            java.util.Set<String> cand = new java.util.LinkedHashSet<>();
            File self = new File(p.gamePath);
            cand.add(self.getAbsolutePath());
            File parent = self.getParentFile();
            if (parent != null) {
                File[] sibs = parent.listFiles((d, n) -> {
                    String ln = n.toLowerCase(java.util.Locale.ROOT);
                    return ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nca");
                });
                if (sibs != null) for (File s : sibs) cand.add(s.getAbsolutePath());
            }
            String parentPath = parent != null ? parent.getAbsolutePath() : null;
            if (parentPath != null) for (Prediction q : allPredictions) {
                if (!q.isArchive() || q.gamePath == null) continue;
                File qp = new File(q.gamePath).getParentFile();
                if (qp != null && parentPath.equals(qp.getAbsolutePath())) cand.add(q.gamePath);
            }

            boolean keysOk = ensureProbeKeys();
            // Si aun no sabemos el ID base, la primera sonda legible lo dice.
            if (c.appId.isEmpty() && keysOk && self.isFile() && readableFile(self)) {
                for (RupeeXImporter.Title t : PackBuilder.probeTitles(self)) {
                    if (t.kind == 0) { c.appId = t.appId.toUpperCase(java.util.Locale.ROOT); break; }
                    if (c.appId.isEmpty() && t.appId != null && !t.appId.isEmpty())
                        c.appId = t.appId.toUpperCase(java.util.Locale.ROOT);
                }
            }

            List<String> ordered = new ArrayList<>(cand);
            java.util.Collections.sort(ordered);
            for (String path : ordered) {
                File f = new File(path);
                List<RupeeXImporter.Title> ts = null;
                if (keysOk && f.isFile() && readableFile(f)) ts = PackBuilder.probeTitles(f);
                if (ts != null && !ts.isEmpty()) {
                    for (RupeeXImporter.Title t : ts)
                        if (PackBuilder.relatedTitle(t, c.appId)) addContentTitle(c, t);
                } else {
                    RupeeXImporter.Title h = heuristicTitle(f.getName(), c.appId);
                    if (h != null) {
                        h.filePath = f.getAbsolutePath();
                        addContentTitle(c, h);
                    }
                }
            }
        }
        return c;
    }

    private static void addContentTitle(Contents c, RupeeXImporter.Title t) {
        String key = t.kind + "|" + (t.titleId == null ? "" : t.titleId.toUpperCase(java.util.Locale.ROOT))
                + "|" + t.version;
        for (RupeeXImporter.Title e : c.titles) {
            String ek = e.kind + "|" + (e.titleId == null ? "" : e.titleId.toUpperCase(java.util.Locale.ROOT))
                    + "|" + e.version;
            if (ek.equals(key)) {
                // La entrada del pack manda (trae el rotulo correcto); solo se
                // completan nombre/archivo si faltan.
                if (t.inPack && !e.inPack) {
                    e.inPack = true;
                    if ((e.fileName == null || e.fileName.isEmpty()) && t.fileName != null) e.fileName = t.fileName;
                }
                if ((e.name == null || e.name.isEmpty()) && t.name != null) e.name = t.name;
                return;
            }
        }
        c.titles.add(t);
    }

    /** Titulos guardados al crear el pack (pack_file_title=kind<tab>id<tab>version<tab>archivo<tab>nombre). */
    private void addPackRecordTitles(File packDir, Contents c) {
        File rec = new File(packDir, "rupeex-pack.txt");
        if (!rec.isFile()) return;
        try (java.io.BufferedReader br = new java.io.BufferedReader(
                new java.io.InputStreamReader(new java.io.FileInputStream(rec),
                        java.nio.charset.StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (!t.startsWith("pack_file_title=")) continue;
                String[] f = t.substring("pack_file_title=".length()).split("\t", -1);
                if (f.length < 3) continue;
                RupeeXImporter.Title ti = new RupeeXImporter.Title();
                try { ti.kind = Integer.parseInt(f[0].trim()); } catch (Exception ignored) { continue; }
                ti.titleId = f[1].trim().toUpperCase(java.util.Locale.ROOT);
                try { ti.version = Long.parseLong(f[2].trim()); } catch (Exception ignored) {}
                ti.fileName = f.length > 3 ? f[3].trim() : "";
                ti.name = f.length > 4 ? f[4].trim() : "";
                ti.appId = c.appId;
                ti.inPack = true;
                addContentTitle(c, ti);
            }
        } catch (Exception ignored) {}
    }

    /** Carpetas base/, updates/<version>/, dlc/<id>/ y aoc/<indice>/ de un dump o pack. */
    private void scanDumpFolders(File dir, Contents c, boolean includedInPack) {
        if (dir == null || !dir.isDirectory()) return;
        String label = includedInPack ? "pack: " : "carpeta: ";
        String app = c.appId;
        File base = new File(dir, "base");
        if (base.isDirectory() && (new File(base, "exefs").isDirectory() || new File(base, "romfs").isDirectory())) {
            RupeeXImporter.Title t = new RupeeXImporter.Title();
            t.kind = 0; t.titleId = app; t.appId = app;
            t.fileName = label + "base/"; t.inPack = includedInPack;
            addContentTitle(c, t);
        }
        File[] ups = new File(dir, "updates").listFiles();
        if (ups != null) for (File u : ups) {
            if (!u.isDirectory()) continue;
            long ver;
            try { ver = Long.parseLong(u.getName()); } catch (NumberFormatException e) { continue; }
            RupeeXImporter.Title t = new RupeeXImporter.Title();
            t.kind = 1; t.version = ver; t.appId = app;
            t.titleId = app.isEmpty() ? "" : hexUpper(parseHexMain(app) + 0x800L);
            t.fileName = label + "updates/" + u.getName() + "/";
            t.inPack = includedInPack;
            addContentTitle(c, t);
        }
        File[] aocs = new File(dir, "aoc").listFiles();
        if (aocs != null) for (File a : aocs) {
            int idx;
            try { idx = Integer.parseInt(a.getName().replaceAll("[.].*$", "")); }
            catch (NumberFormatException e) { continue; }
            RupeeXImporter.Title t = new RupeeXImporter.Title();
            t.kind = 2; t.appId = app;
            t.titleId = app.isEmpty() ? "" : hexUpper(parseHexMain(app) + 0x1000L + idx);
            t.fileName = label + "aoc/" + a.getName();
            t.inPack = includedInPack;
            addContentTitle(c, t);
        }
        File[] dlcs = new File(dir, "dlc").listFiles();
        if (dlcs != null) for (File d : dlcs) {
            if (!d.isDirectory() || d.getName().length() != 16) continue;
            File[] vers = d.listFiles();
            boolean any = false;
            if (vers != null) for (File v : vers) {
                if (!v.isDirectory()) continue;
                any = true;
                long ver = 0;
                try { ver = Long.parseLong(v.getName()); } catch (NumberFormatException ignored) {}
                RupeeXImporter.Title t = new RupeeXImporter.Title();
                t.kind = 2; t.appId = app;
                t.titleId = d.getName().toUpperCase(java.util.Locale.ROOT);
                t.version = ver;
                t.fileName = label + "dlc/" + d.getName() + "/" + v.getName() + "/";
                t.inPack = includedInPack;
                addContentTitle(c, t);
            }
            if (!any) {
                RupeeXImporter.Title t = new RupeeXImporter.Title();
                t.kind = 2; t.appId = app;
                t.titleId = d.getName().toUpperCase(java.util.Locale.ROOT);
                t.fileName = label + "dlc/" + d.getName() + "/";
                t.inPack = includedInPack;
                addContentTitle(c, t);
            }
        }
    }

    /** Titulo aproximado desde el nombre de archivo (Title ID entre 16 hex) cuando
     *  el archivo no se puede abrir por ruta (SAF) o faltan las claves. */
    private RupeeXImporter.Title heuristicTitle(String fileName, String appId) {
        if (fileName == null || appId == null || appId.isEmpty()) return null;
        String id = extractTitleId(fileName);
        if (id == null || id.length() != 16 || "0100000000000000".equals(id)) return null;
        long tid = parseHexMain(id), app = parseHexMain(appId);
        boolean rel = (tid & ~0xFFFL) == app
                || ((tid & ~0xFFFFL) == (app & ~0xFFFFL) && (tid & 0xFFFFL) >= 0x1000L);
        if (!rel) return null;
        RupeeXImporter.Title t = new RupeeXImporter.Title();
        t.titleId = id;
        t.appId = appId;
        t.fileName = fileName;
        long low = tid & 0xFFFL;
        t.kind = low == 0x800L ? 1 : (low >= 0x1000L ? 2 : 0);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\[v(\\d+)\\]").matcher(fileName);
        if (m.find()) {
            try { t.version = Long.parseLong(m.group(1)); } catch (Exception ignored) {}
        }
        return t;
    }

    private String guessAppId(Prediction p) {
        String id = p.titleId;
        if (id != null && id.length() == 16 && !"0100000000000000".equals(id))
            return hexUpper(parseHexMain(id) & ~0xFFFL);
        if (p.packPath != null) {
            String rec = readPackRecordValue(new File(p.packPath), "title_id=");
            if (rec != null && rec.length() == 16) return rec.toUpperCase(java.util.Locale.ROOT);
        }
        return "";
    }

    private boolean ensureProbeKeys() {
        try {
            File keys = RupeeXSettingsActivity.internalKeysFile(this);
            if (keys.isFile() && keys.length() > 0) return PackBuilder.loadKeys(keys) == 0;
        } catch (Exception ignored) {}
        return false;
    }

    private static boolean readableFile(File f) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            return raf.length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static long parseHexMain(String s) {
        try { return Long.parseUnsignedLong(s == null ? "" : s.trim(), 16); }
        catch (Exception e) { return 0; }
    }

    private static String hexUpper(long v) {
        return String.format(java.util.Locale.ROOT, "%016X", v);
    }

    /** Borra el .xci/.nsp original cuando su pack ya esta listo, con confirmacion. */
    private void confirmDeleteArchive(Prediction prediction) {
        final File f = prediction.gamePath != null ? new File(prediction.gamePath) : null;
        if (f == null || !f.isFile()) {
            Toast.makeText(this, "No se encontro el archivo del juego", Toast.LENGTH_LONG).show();
            return;
        }
        long mb = Math.round(f.length() / (1024.0 * 1024.0));
        new android.app.AlertDialog.Builder(this)
                .setTitle("Borrar el archivo original")
                .setMessage("Tu pack ya esta listo para jugar.\n\n"
                        + f.getName() + " (" + mb + " MB)\n\n"
                        + "Si lo borras recuperas ese espacio. Esto no se puede deshacer.")
                .setPositiveButton("Si, borrar", (d, w) -> new Thread(() -> {
                    boolean ok = f.delete();
                    final String m = ok
                            ? "Archivo borrado. Liberados " + mb + " MB."
                            : "No se pudo borrar el archivo (permiso del sistema). "
                              + "Borralo desde tu explorador de archivos.";
                    runOnUiThread(() -> {
                        Toast.makeText(this, m, Toast.LENGTH_LONG).show();
                        if (ok) rescanLibrary();
                    });
                }).start())
                .setNegativeButton("Dejarlo", null)
                .show();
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

    /** Compartir información del dispositivo por WhatsApp */
    private void shareDeviceInfo() {
        if (deviceInfo == null) {
            Toast.makeText(this, "No hay información del dispositivo disponible", Toast.LENGTH_SHORT).show();
            return;
        }

        String text = "RupeeX - Info del dispositivo\n" +
                "======================\n" +
                "Modelo: " + deviceInfo.manufacturer + " " + deviceInfo.model + "\n" +
                "Procesador: " + deviceInfo.cpuArchitecture + " (" + deviceInfo.cpuCores + " cores)\n" +
                "GPU: " + deviceInfo.gpu + "\n" +
                "RAM: " + deviceInfo.ramTotalMb + " MB\n" +
                "Vulkan: " + deviceInfo.vulkanVersion + "\n" +
                "Nivel: " + deviceInfo.tier + "\n" +
                "Graficos por defecto: " + GraphicsTier.defaultTier().displayName + "\n" +
                keysShareLine() + "\n" +
                firmwareShareLine() + "\n" +
                "\nEnviado desde RupeeX";

        Intent sendIntent = new Intent();
        sendIntent.setAction(Intent.ACTION_SEND);
        sendIntent.putExtra(Intent.EXTRA_TEXT, text);
        sendIntent.setType("text/plain");
        sendIntent.setPackage("com.whatsapp");

        if (sendIntent.resolveActivity(getPackageManager()) != null) {
            startActivity(sendIntent);
        } else {
            Intent shareIntent = Intent.createChooser(sendIntent, "Compartir info del dispositivo");
            startActivity(shareIntent);
        }
    }

    /** Linea para Compartir: estado y version de las prod.keys cargadas en la app.
     *  La "version" sale de la revision mas alta de master_key presente en el
     *  archivo (solo se leen los nombres de las entradas, nunca los valores). */
    private String keysShareLine() {
        java.io.File keys = RupeeXSettingsActivity.internalKeysFile(this);
        if (!keys.isFile() || keys.length() == 0) {
            return "Claves prod.keys: sin cargar";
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
        StringBuilder sb = new StringBuilder("Claves prod.keys: cargadas");
        if (maxRevText != null) sb.append(" (master_key hasta _").append(maxRevText).append(')');
        if (hasHeader) sb.append(" [header_key si]");
        else if (maxRev >= 0) sb.append(" [sin header_key]");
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
            return "Firmware: sin elegir (fuentes genericas)";
        }
        StringBuilder sb = new StringBuilder("Firmware: ");
        if (name != null) {
            sb.append(name);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d+)\\.(\\d+)\\.(\\d+)").matcher(name);
            if (m.find()) sb.append(" (version ").append(m.group()).append(')');
        } else {
            sb.append("fuentes instaladas");
        }
        sb.append(fontsInstalled ? " | fuentes instaladas" : " | fuentes sin instalar");
        return sb.toString();
    }

    public FpsPredictor getFpsPredictor() {
        return fpsPredictor;
    }

    public DeviceInfo getDeviceInfo() {
        return deviceInfo;
    }
}
