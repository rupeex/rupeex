package com.rupeex.ui;

import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.DocumentsContract;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import dev.nxnative.android.Native;

/**
 * Pantalla de juego de RupeeX.
 *
 * Superficie Vulkan del host nativo a pantalla completa y, encima, los
 * controles tactiles (A/B/X/Y, sticks, D-pad, L/R/ZL/ZR, -/+) con la
 * transparencia y el tamano elegidos en Ajustes. Las posiciones siguen
 * el layout del host (x/y normalizados, r en unidades de altura) y se
 * ledeclaran con Native.touchControlsSet, asi cada toque llega al boton
 * correcto. Tambien reenvia gamepads Bluetooth/USB si hay uno conectado.
 *
 * El juego real necesita su pack preparado (profile.bin + shaders del
 * host); si el dump no lo tiene, se avisa en pantalla sin cerrar la app.
 */
public class GameActivity extends AppCompatActivity {

    // Bits de boton del host (dm/host/dm_input.h, orden NpadButton)
    private static final long BTN_A = 1L << 0, BTN_B = 1L << 1, BTN_X = 1L << 2, BTN_Y = 1L << 3;
    private static final long BTN_L = 1L << 6, BTN_R = 1L << 7, BTN_ZL = 1L << 8, BTN_ZR = 1L << 9;
    private static final long BTN_PLUS = 1L << 10, BTN_MINUS = 1L << 11;
    private static final long BTN_DPAD_ALL = (1L << 12) | (1L << 13) | (1L << 14) | (1L << 15);

    // Kinds del host (dm/host/android/input_map.h)
    private static final int KIND_BUTTON = 0, KIND_STICK = 1, KIND_DPAD = 2;

    private static final class ControlDef {
        final String label;
        final int kind;
        final long buttons;
        final int stick;
        final float x, y, r; // x por ancho, y/r por alto (unidades del host)

        ControlDef(String label, int kind, long buttons, int stick, float x, float y, float r) {
            this.label = label;
            this.kind = kind;
            this.buttons = buttons;
            this.stick = stick;
            this.x = x;
            this.y = y;
            this.r = r;
        }
    }

    // Layout tipo Switch en mano (mismo criterio que el layout por defecto del host)
    private static final ControlDef[] CONTROLS = {
            new ControlDef("LS", KIND_STICK, 0, 0, 0.13f, 0.60f, 0.15f),
            new ControlDef("+", KIND_DPAD, BTN_DPAD_ALL, 0, 0.28f, 0.83f, 0.11f),
            new ControlDef("A", KIND_BUTTON, BTN_A, 0, 0.935f, 0.55f, 0.065f),
            new ControlDef("B", KIND_BUTTON, BTN_B, 0, 0.87f, 0.69f, 0.065f),
            new ControlDef("X", KIND_BUTTON, BTN_X, 0, 0.87f, 0.41f, 0.065f),
            new ControlDef("Y", KIND_BUTTON, BTN_Y, 0, 0.805f, 0.55f, 0.065f),
            new ControlDef("RS", KIND_STICK, 0, 1, 0.72f, 0.83f, 0.11f),
            new ControlDef("ZL", KIND_BUTTON, BTN_ZL, 0, 0.05f, 0.10f, 0.065f),
            new ControlDef("L", KIND_BUTTON, BTN_L, 0, 0.14f, 0.12f, 0.065f),
            new ControlDef("R", KIND_BUTTON, BTN_R, 0, 0.86f, 0.12f, 0.065f),
            new ControlDef("ZR", KIND_BUTTON, BTN_ZR, 0, 0.95f, 0.10f, 0.065f),
            new ControlDef("-", KIND_BUTTON, BTN_MINUS, 0, 0.40f, 0.08f, 0.045f),
            new ControlDef("+", KIND_BUTTON, BTN_PLUS, 0, 0.60f, 0.08f, 0.045f),
    };

    private SurfaceView surfaceView;
    private FrameLayout controlsOverlay;
    private TextView tvStatus;
    private boolean hostStarted = false;
    private boolean hostLoaded = false;
    private boolean controlsEnabled = true;
    private boolean vibrationEnabled = true;
    private float controlsAlpha = 0.7f;
    private float controlsSize = 0.5f;
    private int lastW = 0, lastH = 0;
    private Vibrator vibrator;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(com.rupeex.R.layout.activity_game);
        hideSystemBars();

        surfaceView = findViewById(com.rupeex.R.id.surface_game);
        controlsOverlay = findViewById(com.rupeex.R.id.controls_overlay);
        tvStatus = findViewById(com.rupeex.R.id.tv_game_status);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);

        SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
        controlsEnabled = prefs.getBoolean(RupeeXSettingsActivity.PREF_CONTROLS_ENABLED, true);
        vibrationEnabled = prefs.getBoolean(RupeeXSettingsActivity.PREF_VIBRATION, true);
        controlsAlpha = prefs.getFloat(RupeeXSettingsActivity.PREF_CONTROLS_ALPHA, 0.7f);
        controlsSize = prefs.getFloat(RupeeXSettingsActivity.PREF_CONTROLS_SIZE, 0.5f);

        findViewById(com.rupeex.R.id.btn_exit_game).setOnClickListener(v -> finish());

        String gamePath = getIntent().getStringExtra("game_path");
        String gameName = getIntent().getStringExtra("game_name");

        // Todos los toques (multitouch) se resuelven aqui y van al host
        controlsOverlay.setOnTouchListener((v, event) -> {
            if (forwardTouch(event, v.getWidth(), v.getHeight())) vibrate();
            return controlsEnabled;
        });
        surfaceView.setOnTouchListener((v, event) -> {
            forwardTouch(event, v.getWidth(), v.getHeight());
            return true;
        });

        surfaceView.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override
            public void surfaceCreated(SurfaceHolder holder) {
                controlsOverlay.post(() -> rebuildControls());
                startHost(holder.getSurface(), gamePath, gameName);
            }
            @Override public void surfaceChanged(SurfaceHolder holder, int format, int w, int h) {
                if (hostLoaded) {
                    try { Native.touchLayout(w, h, 0f, 0f, 1f, 1f); } catch (Throwable ignored) {}
                }
            }
            @Override public void surfaceDestroyed(SurfaceHolder holder) {
                if (hostLoaded) {
                    try { Native.setSurface(null); } catch (Throwable ignored) {}
                }
            }
        });

        surfaceView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, orr, ob) -> {
            int w = r - l, h = b - t;
            if (w > 0 && h > 0 && (w != lastW || h != lastH)) rebuildControls();
        });

        controlsOverlay.setVisibility(controlsEnabled ? View.VISIBLE : View.GONE);
    }

    private void hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController ctl = getWindow().getInsetsController();
            if (ctl != null) {
                ctl.hide(WindowInsets.Type.systemBars());
                ctl.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideSystemBars();
    }

    // ---------- Controles en pantalla ----------

    private float sizeScale() {
        return 0.65f + controlsSize * 0.7f; // 0.5 (normal) -> 1.0
    }

    private void rebuildControls() {
        int w = surfaceView.getWidth(), h = surfaceView.getHeight();
        if (w <= 0 || h <= 0) return;
        lastW = w;
        lastH = h;
        controlsOverlay.removeAllViews();
        if (!controlsEnabled) return;

        float scale = sizeScale();
        for (ControlDef c : CONTROLS) {
            int sizePx = Math.max(24, (int) (2 * c.r * scale * h));
            Button b = new Button(this);
            b.setText(c.label);
            b.setTextColor(0xFFFFFFFF);
            b.setTextSize(sizePx > h * 0.09f ? 16 : 12);
            b.setBackground(getDrawable(com.rupeex.R.drawable.bg_touch_button));
            b.setAlpha(controlsAlpha);
            b.setClickable(false);
            b.setFocusable(false);

            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(sizePx, sizePx);
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.setMargins(Math.round(c.x * w - sizePx / 2f), Math.round(c.y * h - sizePx / 2f), 0, 0);
            b.setLayoutParams(lp);
            controlsOverlay.addView(b);
        }
        applyControlsToHost();
    }

    /** Declara el mismo layout (posiciones y radios) ante el host. */
    private void applyControlsToHost() {
        if (!hostLoaded) return;
        try {
            if (controlsEnabled) {
                float scale = sizeScale();
                float[] a = new float[CONTROLS.length * 6];
                for (int i = 0; i < CONTROLS.length; i++) {
                    ControlDef c = CONTROLS[i];
                    a[i * 6] = c.kind;
                    a[i * 6 + 1] = c.buttons;
                    a[i * 6 + 2] = c.stick;
                    a[i * 6 + 3] = c.x;
                    a[i * 6 + 4] = c.y;
                    a[i * 6 + 5] = c.r * scale;
                }
                Native.touchControlsSet(a);
            }
            Native.touchControlsEnable(controlsEnabled);
        } catch (Throwable ignored) {}
    }

    /** Reenvia cada puntero al host. Devuelve true si algun toque cayo en un control. */
    private boolean forwardTouch(MotionEvent event, int w, int h) {
        if (!hostLoaded || w <= 0 || h <= 0) return false;
        boolean onControl = false;
        int action = event.getActionMasked();
        int count = event.getPointerCount();
        try {
            for (int i = 0; i < count; i++) {
                int pointerId = event.getPointerId(i);
                float nx = event.getX(i) / w;
                float ny = event.getY(i) / h;
                int act = action;
                if (action == MotionEvent.ACTION_POINTER_DOWN
                        && event.getActionIndex() != i) act = MotionEvent.ACTION_MOVE;
                if (action == MotionEvent.ACTION_POINTER_UP
                        && event.getActionIndex() != i) act = MotionEvent.ACTION_MOVE;
                if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_POINTER_DOWN) {
                    if (hitControl(nx, ny, w, h)) onControl = true;
                }
                Native.touch(act, pointerId, nx, ny);
            }
        } catch (Throwable ignored) {}
        return onControl;
    }

    private boolean hitControl(float nx, float ny, int w, int h) {
        if (!controlsEnabled || h <= 0) return false;
        float aspect = (float) w / h;
        float scale = sizeScale();
        for (ControlDef c : CONTROLS) {
            float dx = (nx - c.x) * aspect;
            float dy = ny - c.y;
            float d = (float) Math.sqrt(dx * dx + dy * dy);
            float grab = c.kind == KIND_STICK ? 1.4f : c.kind == KIND_DPAD ? 1.3f : 1f;
            if (d <= c.r * scale * grab) return true;
        }
        return false;
    }

    private void vibrate() {
        if (!vibrationEnabled || vibrator == null) return;
        try {
            vibrator.vibrate(VibrationEffect.createOneShot(15, VibrationEffect.DEFAULT_AMPLITUDE));
        } catch (Exception ignored) {}
    }

    // ---------- Gamepad Bluetooth / USB ----------

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (hostLoaded) {
            try {
                if (Native.hasInput()
                        && Native.key(event.getDeviceId(), event.getKeyCode(),
                                event.getAction() == KeyEvent.ACTION_DOWN)) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        if (hostLoaded && (event.getSource() & android.view.InputDevice.SOURCE_JOYSTICK) != 0) {
            try {
                int[] axes = {
                        MotionEvent.AXIS_X, MotionEvent.AXIS_Y,
                        MotionEvent.AXIS_Z, MotionEvent.AXIS_RZ,
                        MotionEvent.AXIS_LTRIGGER, MotionEvent.AXIS_RTRIGGER
                };
                float[] values = new float[axes.length];
                for (int i = 0; i < axes.length; i++) values[i] = event.getAxisValue(axes[i]);
                if (Native.axes(event.getDeviceId(), axes, values)) return true;
            } catch (Throwable ignored) {}
        }
        return super.onGenericMotionEvent(event);
    }

    // ---------- Lanzamiento del host ----------

    private void startHost(Surface surface, String gamePath, String gameName) {
        if (hostStarted) return;

        if (gamePath == null || gamePath.isEmpty()) {
            showStatus("Sin juego seleccionado.\nElige tu carpeta de juegos en la pantalla principal y toca un juego real.");
            return;
        }

        File gameFile = new File(gamePath);
        File packDir = com.rupeex.core.pack.PackLocator.packDirOf(gameFile);
        File profileBin = com.rupeex.core.pack.PackLocator.profileOf(gameFile);
        if (profileBin == null) {
            String ln = gamePath.toLowerCase(java.util.Locale.ROOT);
            if (ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nsz") || ln.endsWith(".xcz")) {
                showStatus("Este es tu archivo del juego, aun sin compilar.\n"
                        + "Vuelve a la biblioteca y pulsa \"Crear pack\": RupeeX lo compila "
                        + "en el telefono (con tus prod.keys) y lo deja listo para jugar.");
            } else {
                showStatus("Falta crear el pack de este juego.\n"
                        + "Vuelve a la biblioteca y pulsa \"Crear pack\": se baja el perfil oficial "
                        + "de RupeeX y se generan en este telefono los modulos y los shaders de tu copia."
                        + "\nEl log queda en rupeex-host.log");
            }
            return;
        }
        File kitDir = com.rupeex.core.pack.PackLocator.kitDirOf(gameFile);

        // RomFS segun el tipo de pack: dump (base/romfs o updates/<version>/romfs), .nup (path:selector/romfs)
        String romfs;
        String argvDir;
        if (gameFile.isDirectory()) {
            File baseRomfs = new File(gameFile, "base/romfs");
            File plainRomfs = new File(gameFile, "romfs");
            File updRomfs = null;
            File[] updSubs = new File(gameFile, "updates").listFiles();
            long bestVer = -1;
            if (updSubs != null) {
                for (File sub : updSubs) {
                    if (!sub.isDirectory()) continue;
                    File r = new File(sub, "romfs");
                    if (!r.isDirectory()) continue;
                    long v;
                    try { v = Long.parseLong(sub.getName()); } catch (NumberFormatException e) { v = -1; }
                    if (updRomfs == null || v > bestVer) { updRomfs = r; bestVer = v; }
                }
            }
            romfs = baseRomfs.isDirectory() ? baseRomfs.getAbsolutePath()
                    : plainRomfs.isDirectory() ? plainRomfs.getAbsolutePath()
                    : updRomfs != null ? updRomfs.getAbsolutePath()
                    : gameFile.getAbsolutePath();
            argvDir = gameFile.getAbsolutePath();
        } else {
            romfs = gameFile.getAbsolutePath() + ":"
                    + com.rupeex.core.pack.PackLocator.selectorOf(gameFile) + "/romfs";
            argvDir = packDir != null ? packDir.getAbsolutePath() : gameFile.getParent();
        }

        try {
            Native.load();
            hostLoaded = true;
        } catch (Throwable e) {
            showStatus("No se pudieron cargar las librerias del host:\n" + e.getMessage());
            return;
        }

        hostStarted = true;
        showStatus("Iniciando " + (gameName != null ? gameName : "juego") + "...");

        SharedPreferences prefs = getSharedPreferences(RupeeXSettingsActivity.PREFS_NAME, MODE_PRIVATE);
        String driver = prefs.getString(RupeeXSettingsActivity.PREF_DRIVER, "system");
        String keysUriStr = prefs.getString(RupeeXSettingsActivity.PREF_KEYS_URI, null);
        String keysPath = keysUriStr != null ? safToPosix(keysUriStr) : null;
        // Prioridad a la copia interna (files/keys/prod.keys), como el launcher original
        File internalKeys = RupeeXSettingsActivity.internalKeysFile(this);
        if (internalKeys.isFile() && internalKeys.length() > 0) {
            keysPath = internalKeys.getAbsolutePath();
        }

        if (prefs.getBoolean(RupeeXSettingsActivity.PREF_KEEP_SCREEN_ON, true)) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }

        List<String> envList = new ArrayList<>();
        envList.add("DM_PROFILE_PATH=" + profileBin.getAbsolutePath());
        File seedF = new File(kitDir, "seed.bin");
        if (seedF.isFile()) envList.add("DM_PROFILE_SEED=" + seedF.getAbsolutePath());
        File pairsF = new File(kitDir, "pairs.bin");
        if (pairsF.isFile()) envList.add("DM_PROFILE_PAIRS=" + pairsF.getAbsolutePath());
        File progsF = new File(kitDir, "programs.bin");
        if (progsF.isFile()) envList.add("DM_PROFILE_PROGRAMS=" + progsF.getAbsolutePath());
        // Driver GPU: solo se pasa DM_VK_DRIVER con una carpeta de driver importado valida
        // (files/drivers/custom con meta.json: Turnip en Adreno, PanVK en Mali). Con "Sistema"
        // no se pasa nada y el host usa el driver del fabricante.
        if ("custom".equals(driver)) {
            String customDriver = prefs.getString(RupeeXSettingsActivity.PREF_CUSTOM_DRIVER_DIR, null);
            if (customDriver != null) {
                java.io.File drvDir = new java.io.File(customDriver);
                if (drvDir.isDirectory() && new java.io.File(drvDir, "meta.json").isFile()) {
                    envList.add("DM_VK_DRIVER=" + customDriver);
                }
            }
        }
        if (keysPath != null && new File(keysPath).isFile()) {
            envList.add("DM_NX_KEYS=" + keysPath);
        }
        envList.add("DM_ROMFS=" + romfs);

        // Carpetas del juego (guardado propio por titulo, como el launcher original)
        String titleId = getIntent().getStringExtra("title_id");
        String saveId = (titleId == null || titleId.isEmpty()) ? "game" : titleId;
        File extFiles = getExternalFilesDir(null);
        if (extFiles == null) extFiles = getFilesDir();
        File saveDir = new File(extFiles, "save/" + saveId);
        File tempDir = new File(extFiles, "temp/" + saveId);
        File rootDir = new File(extFiles, "root");
        saveDir.mkdirs(); tempDir.mkdirs(); rootDir.mkdirs();
        envList.add("DM_SAVE=" + saveDir.getAbsolutePath());
        envList.add("DM_TEMP=" + tempDir.getAbsolutePath());
        envList.add("DM_ROOT=" + rootDir.getAbsolutePath());
        envList.add("HOME=" + extFiles.getAbsolutePath());
        envList.add("TMPDIR=" + getCacheDir().getAbsolutePath());

        // Bajada de graficos para equipos debiles: escala de resolucion (DM_RES_SCALE)
        // Automatico sigue el nivel grafico: Bajo 0.5x, Medio 0.75x, Alto 1x (del juego).
        String resScale = prefs.getString(RupeeXSettingsActivity.PREF_RES_SCALE, "auto");
        if ("auto".equals(resScale)) {
            String tier = prefs.getString(RupeeXSettingsActivity.PREF_GRAPHICS, "LOW");
            if ("LOW".equals(tier)) resScale = "0.5";
            else if ("MEDIUM".equals(tier)) resScale = "0.75";
            else resScale = "1";
        }
        if (!"1".equals(resScale)) {
            envList.add("DM_RES_SCALE=" + resScale);
        }
        // Ahorro de RAM: reserva chica para la cache de texturas del host
        if (prefs.getBoolean(RupeeXSettingsActivity.PREF_RAM_SAVER, false)) {
            envList.add("DM_VK_IMG_RESERVE_MB=256");
        }

        // Ajustes del motor del juego (mismas variables que lee el host)
        int fpsCap = prefs.getInt(RupeeXSettingsActivity.PREF_FPS_CAP, 0);
        if (fpsCap > 0) envList.add("DM_FPS_TARGET=" + fpsCap);
        envList.add("DM_PAD_DEADZONE=" + prefs.getFloat(RupeeXSettingsActivity.PREF_DEADZONE, 0.1f));
        envList.add("DM_MOTION=" + (prefs.getBoolean(RupeeXSettingsActivity.PREF_MOTION, true) ? "1" : "0"));

        String addonsUri = prefs.getString(RupeeXSettingsActivity.PREF_ADDONS_URI, null);
        String addonsPath = addonsUri != null ? safToPosix(addonsUri) : null;
        // DLC del propio pack (aoc/<indice>/ extraidos al crearlo desde los NSP
        // sueltos) primero; si no, la carpeta de add-ons elegida en Ajustes.
        String aocPath = null;
        File packAoc = packDir != null ? new File(packDir, "aoc") : null;
        if (packAoc != null && packAoc.isDirectory()) {
            String[] aocEnts = packAoc.list();
            if (aocEnts != null && aocEnts.length > 0) aocPath = packAoc.getAbsolutePath();
        }
        if (aocPath == null && addonsPath != null && new File(addonsPath).isDirectory()) aocPath = addonsPath;
        if (aocPath != null) {
            envList.add("DM_AOC_DIR=" + aocPath);
        }

        File fontsDir = new File(new File(getFilesDir(), "firmware"), "fonts");
        if (new File(fontsDir, "standard.ttf").isFile()) {
            envList.add("DM_FONT_DIR=" + fontsDir.getAbsolutePath());
        }
        File miiModel = new File(new File(getFilesDir(), "firmware"), "miimodel");
        if (miiModel.isDirectory()) {
            envList.add("DM_MII_MODEL=" + miiModel.getAbsolutePath());
        }

        // El host espera argv[0] = nombre del programa y argv[1] = carpeta del
        // pack (sin modulos: los toma de pack.tsv o del perfil en runtime).
        String[] args = {"dmhost", argvDir};
        String[] env = envList.toArray(new String[0]);
        String logPath = new File(getFilesDir(), "rupeex-host.log").getAbsolutePath();
        String cwd = getFilesDir().getAbsolutePath();

        new Thread(() -> {
            try {
                Native.setSurface(surface);
                int w = surfaceView.getWidth(), h = surfaceView.getHeight();
                if (w > 0 && h > 0) {
                    Native.touchLayout(w, h, 0f, 0f, 1f, 1f);
                }
                applyControlsToHost();
                Native.start(args, env, logPath, cwd);
                runOnUiThread(() -> tvStatus.setVisibility(View.GONE));
            } catch (Throwable e) {
                runOnUiThread(() -> showStatus("El host se detuvo.\nRevisa rupeex-host.log"));
            }
        }, "rupeex-host-launcher").start();

        tvStatus.setVisibility(View.GONE);
    }

    private void showStatus(String msg) {
        tvStatus.setText(msg);
        tvStatus.setVisibility(View.VISIBLE);
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    /** Convierte una URI SAF (arbol/documento) a ruta POSIX, o null si no se puede. */
    static String safToPosix(String contentUri) {
        try {
            Uri uri = Uri.parse(contentUri);
            String docId;
            try {
                docId = DocumentsContract.getDocumentId(uri);
            } catch (Exception e) {
                docId = DocumentsContract.getTreeDocumentId(uri);
            }
            int colon = docId.indexOf(':');
            if (colon < 0) return null;
            String volume = docId.substring(0, colon);
            String path = docId.substring(colon + 1);
            String root = "primary".equals(volume) ? "/storage/emulated/0" : "/storage/" + volume;
            return path.isEmpty() ? root : root + "/" + path;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hostLoaded) {
            try { Native.lifecycle(3); } catch (Throwable ignored) {}
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (hostLoaded) {
            try { Native.lifecycle(0); } catch (Throwable ignored) {}
        }
    }
}
