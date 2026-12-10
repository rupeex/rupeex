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
import androidx.recyclerview.widget.RecyclerView;

import com.rupeex.core.device.detector.DeviceDetector;
import com.rupeex.core.device.detector.DeviceDetector.DeviceInfo;
import com.rupeex.core.fps.predictor.FpsPredictor;
import com.rupeex.core.fps.predictor.FpsPredictor.Prediction;
import com.rupeex.core.graphics.tiers.GraphicsTier;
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

        // Configurar RecyclerView
        gamesRecyclerView = findViewById(R.id.rv_games);
        gamesRecyclerView.setLayoutManager(new GridLayoutManager(this, 1));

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
        tvDeviceInfo.append("\n\nEscaneando carpeta de juegos...");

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
                        File main = new File(sub, "base/exefs/main");
                        if (main.isFile() && seenPaths.add(sub.getAbsolutePath())) {
                            scanned.add(new GameScanner.ScannedGame(sub.getName(), sub.getAbsolutePath(), "dump"));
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
                    // Estado del pack: listo para jugar, o falta crearlo en el telefono
                    boolean ready = posix != null && com.rupeex.core.pack.PackLocator.isReady(new File(posix));
                    p.description = p.description + (ready
                            ? "\n[Listo para jugar]"
                            : "\n[Falta crear el pack: tocalo y pulsa Crear pack]");
                    predictions.add(p);
                }

                gamesAdapter = new GameListAdapter(this, predictions, this);
                gamesRecyclerView.setAdapter(gamesAdapter);

                // Scroll al inicio
                gamesRecyclerView.scrollToPosition(0);
            });
        }).start();
    }

    /** Biblioteca vacia: ningún juego hasta que el usuario elige su carpeta real */
    private void showEmptyState() {
        tvLibraryTitle.setText("Sin juegos todavia - elige tu carpeta de juegos para escanearla");
        gamesAdapter = new GameListAdapter(this, new ArrayList<>(), this);
        gamesRecyclerView.setAdapter(gamesAdapter);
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
     *  y abre la pantalla de creacion del pack. */
    private void openCreateForUri(Uri uri) {
        new Thread(() -> {
            String posix = GameActivity.safToPosix(uri.toString());
            File f = posix != null ? new File(posix) : null;
            String name = "juego";
            try (android.database.Cursor c = getContentResolver().query(uri, null, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                    if (idx >= 0) name = c.getString(idx);
                }
            } catch (Exception ignored) {}
            if (f == null || !f.isFile()) {
                try {
                    File dir = new File(getCacheDir(), "import");
                    dir.mkdirs();
                    f = new File(dir, name);
                    try (java.io.InputStream in = getContentResolver().openInputStream(uri);
                         java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
                        byte[] buf = new byte[1 << 20];
                        int n;
                        while (in != null && (n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                } catch (Exception e) {
                    runOnUiThread(() -> Toast.makeText(this,
                            "No se pudo leer el archivo elegido", Toast.LENGTH_LONG).show());
                    return;
                }
            }
            final File chosen = f;
            final String chosenName = name;
            runOnUiThread(() -> {
                Intent i = new Intent(this, PackBuildActivity.class);
                i.putExtra("game_path", chosen.getAbsolutePath());
                i.putExtra("game_name", chosenName);
                startActivity(i);
            });
        }).start();
    }

    @Override
    public void onGameClick(Prediction prediction) {
        File gf = prediction.gamePath != null ? new File(prediction.gamePath) : null;
        boolean ready = gf != null && com.rupeex.core.pack.PackLocator.isReady(gf);
        String state = ready ? "Listo para jugar" : "Falta crear el pack en el telefono";
        String msg = prediction.gameTitle + "\n"
                + "ID: " + prediction.titleId + "\n"
                + prediction.description + "\n"
                + "FPS estimado: " + prediction.estimatedMinFps + " - " + prediction.estimatedMaxFps + "\n\n"
                + state;
        android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(this);
        b.setTitle(prediction.gameTitle);
        b.setMessage(msg);
        if (ready) {
            b.setPositiveButton("Jugar", (d, w) -> launchGame(prediction));
            b.setNeutralButton("Crear de nuevo", (d, w) -> openCreate(prediction));
        } else {
            b.setPositiveButton("Crear pack", (d, w) -> openCreate(prediction));
        }
        b.setNegativeButton("Cancelar", null);
        b.show();
    }

    private void openCreate(Prediction prediction) {
        Intent intent = new Intent(this, PackBuildActivity.class);
        intent.putExtra("game_path", prediction.gamePath);
        intent.putExtra("game_name", prediction.gameTitle);
        startActivity(intent);
    }

    private void launchGame(Prediction prediction) {
        // Lanzar el juego real en la pantalla de juego (host nativo + controles)
        Intent intent = new Intent(this, GameActivity.class);
        intent.putExtra("game_path", prediction.gamePath);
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

    public FpsPredictor getFpsPredictor() {
        return fpsPredictor;
    }

    public DeviceInfo getDeviceInfo() {
        return deviceInfo;
    }
}
