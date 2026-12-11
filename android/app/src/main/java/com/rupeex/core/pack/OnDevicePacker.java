package com.rupeex.core.pack;

import android.content.Context;
import android.util.Log;

import com.rupeex.BuildConfig;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Genera, dentro del telefono, lo que el host necesita y todavia faltaba tras extraer tu copia:
 *
 * 1. "rewrite": los modulos reescritos para Android (pack_android.py --code-only --in-process).
 * 2. "split": el paquete de shaders del juego (shader_split.py, dirigido por el perfil y reanudable por
 *    archivo con DM_SPLIT_RESUME).
 * 3. "shaders": la libreria SPIR-V (vk_android_build.py con el traductor y el validador como .so por ctypes,
 *    traductores sub-interpreters en paralelo, reanudable por shader).
 * 4. "pack": el pack final (pack_android.py --keep-code): pack.tsv + libreria copiada a shaders/v-&lt;cadena&gt;/.
 *
 * Todo corre en el CPython embebido (PackNative) desde el dump ya extraido en el pack: no se descarga nada
 * derivado del juego (la libreria de shaders y los modulos se generan aqui desde tu copia y se quedan aqui),
 * y no se duplica el RomFS. Cada paso es reanudable: si se interrumpe, "Crear pack" continua donde quedo sin
 * reextraer. Los conteos de workers siguen la memoria del equipo (tabla de BuildMemory de Banana Native,
 * GPL-3.0-or-later, adaptada) y bajan solos tras un fallo de memoria, con un reintento.
 */
public final class OnDevicePacker {

    private static final String TAG = "RupeeX-Pack";

    /** Aviso por etapa: (etapa, etiqueta, hecho, total); total &lt;= 0 = sin medida todavia. */
    public interface Listener {
        void onStage(String stage, String label, long done, long total);
    }

    private static volatile boolean cancelled;
    private static volatile String lastError;

    private OnDevicePacker() {}

    public static void cancel() {
        cancelled = true;
        PackNative.packInterrupt();
    }

    public static String lastError() {
        return lastError;
    }

    private static String txt(Context ctx, int resId, String fallback) {
        return ctx != null ? ctx.getString(resId) : fallback;
    }

    private static String txtFmt(Context ctx, int resId, String fallback, Object... args) {
        return ctx != null ? ctx.getString(resId, args)
                : String.format(java.util.Locale.ROOT, fallback, args);
    }

    /** ¿Ya esta el pack completo (pack.tsv + modulos reescritos + libreria de shaders de esta cadena)? */
    public static boolean isComplete(File packDir) {
        if (packDir == null || !new File(packDir, "pack.tsv").isFile()) return false;
        File lib = new File(new File(new File(packDir, "shaders"), "v-" + BuildConfig.NX_DMSH_VK_CHAIN),
                "dmsh_vk.lib");
        if (!lib.isFile()) return false;
        File[] kids = packDir.listFiles();
        if (kids == null) return false;
        boolean patched = false;
        for (File f : kids) {
            if (f.getName().endsWith(".patched.bin")) patched = true;
        }
        return patched;
    }

    private static boolean rewriteDone(File packDir) {
        return new File(packDir, "main.patched.bin").isFile()
                && new File(packDir, "main.android.key").isFile()
                && new File(packDir, "main.fixups.tsv").isFile();
    }

    /** Genera el pack completo en el telefono. 0 = bien; -1 = mal (detalle en lastError()). */
    public static int generate(Context ctx, File packDir, String titleId, String selectorHint, Listener listener) {
        cancelled = false;
        lastError = null;
        PackNative.context(ctx);
        if (!PackNative.included(ctx)) {
            lastError = txt(ctx, com.rupeex.R.string.generator_missing,
                    "Esta version de RupeeX no trae el generador en el telefono. "
                            + "Actualiza RupeeX a una version que lo incluya.");
            return -1;
        }
        try {
            return generateInner(ctx, packDir, titleId, selectorHint, listener);
        } catch (Exception e) {
            lastError = e.getMessage();
            Log.e(TAG, "generate fallo", e);
            return -1;
        }
    }

    private static int generateInner(Context ctx, File packDir, String titleId, String selectorHint,
                                     Listener listener) throws Exception {
        if (isComplete(packDir)) {
            listener.onStage("pack", txt(ctx, com.rupeex.R.string.generator_ready_already,
                    "Tu pack ya esta listo para jugar."), 1, 1);
            return 0;
        }
        File repo = PackNative.repo();
        overlayProfile(ctx, repo, packDir, titleId);

        long version = resolveVersion(packDir, selectorHint);
        String selector = version > 0 ? "updates/" + version : "base";
        File upRomfs = new File(new File(packDir, selector), "romfs");
        File upMain = new File(new File(new File(packDir, selector), "exefs"), "main");
        if (!upMain.isFile()) {
            throw new Exception(txtFmt(ctx, com.rupeex.R.string.generator_executable_missing_fmt,
                    "No se encontro el ejecutable del juego en %1$s. "
                            + "Vuelve a crear el pack desde tu NSP/XCI.", upMain.getPath()));
        }

        // El trabajo (paquete de shaders incluido) va junto al pack si el pack vive en el
        // almacenamiento del juego (hay mucho mas espacio que en la interna).
        File extFiles = ctx.getExternalFilesDir(null);
        File workBase = (extFiles != null && packDir.getPath().startsWith(extFiles.getPath()))
                ? new File(extFiles, "work") : new File(ctx.getFilesDir(), "work");
        File work = new File(workBase, titleId);
        File splitDir = new File(work, "split");
        File splitDone = new File(work, "split.done");
        File libDir = new File(work, "lib");
        File logsDir = new File(work, "logs");
        File scanDir = new File(work, "scan");
        File resultsDir = new File(work, "xlate");
        scanDir.mkdirs();
        logsDir.mkdirs();

        int kills = readMemLevel(work);
        BuildPlan plan = BuildPlan.plan(readMeminfoMb("MemTotal"), readMeminfoMb("MemAvailable"),
                kills, fastCores());
        Log.i(TAG, "generador: " + plan.why + ", version " + version);

        Map<String, String> baseEnv = new LinkedHashMap<>();
        baseEnv.put("DM_GAME", titleId);
        baseEnv.put("TMPDIR", ctx.getCacheDir().getPath());
        baseEnv.put("NX_PACK_WORK", work.getPath());
        baseEnv.put("NX_PACK_VERSION", String.valueOf(version));
        baseEnv.put("DM_PACKER_COMMIT", "rupeex-" + BuildConfig.VERSION_NAME);

        // 1) Modulos reescritos.
        if (!rewriteDone(packDir)) {
            Map<String, String> env = new LinkedHashMap<>(baseEnv);
            env.put("DM_REWRITE_J", "1");
            env.put("J", "1");
            int rc = runStep("rewrite", txt(ctx, com.rupeex.R.string.generator_rewriting,
                    "Reescribiendo los modulos de tu juego en este telefono..."),
                    "scripts/pack_android.py",
                    new String[]{packDir.getPath(), "--version", String.valueOf(version),
                            "--out", packDir.getPath(), "--code-only", "-j", "1", "--in-process"},
                    env, new File(logsDir, "rewrite.log"), listener, work);
            if (rc != 0) return failWithLog(ctx, "rewrite", new File(logsDir, "rewrite.log"));
        }

        // 2) Paquete de shaders (split), dirigido por el perfil y reanudable por archivo.
        if (!(splitDone.isFile() && new File(splitDir, "shader_map.tsv").isFile()
                && new File(splitDir, "pkg").isDirectory())) {
            splitDone.delete();
            Map<String, String> env = new LinkedHashMap<>(baseEnv);
            env.put("J", "1");                 // en este proceso: la app no puede lanzar subprocesos
            env.put("DM_SPLIT_WORKER", "");
            env.put("DM_SPLIT_RESUME", scanDir.getPath());
            env.put("DM_SPLIT_TARGETED", "1"); // leer solo los archivos que el perfil nombra
            env.put("DM_SPLIT_DIRECT", "1");
            env.put("DM_SPLIT_SELECTED", "0");
            String[] argv = {upRomfs.getPath(), upMain.getPath(),
                    new File(splitDir, "pkg").getPath(),
                    new File(splitDir, "shader_map.tsv").getPath(),
                    new File(splitDir, "shader_facts.tsv").getPath(),
                    new File(splitDir, "shader_pairs.tsv").getPath(),
                    new File(splitDir, "pso_pairs.tsv").getPath()};
            int rc = runStep("split", txt(ctx, com.rupeex.R.string.generator_finding_shaders,
                    "Buscando los shaders de tu juego..."), "dm/gfx/tools/shader_split.py",
                    argv, env, new File(logsDir, "split.log"), listener, work);
            if (rc != 0 && isOom(new File(logsDir, "split.log")) && lowerPlanOnce(work)) {
                plan = BuildPlan.plan(readMeminfoMb("MemTotal"), readMeminfoMb("MemAvailable"),
                        readMemLevel(work), fastCores());
                rc = runStep("split", txt(ctx, com.rupeex.R.string.generator_finding_shaders,
                        "Buscando los shaders de tu juego..."),
                        "dm/gfx/tools/shader_split.py", argv, env,
                        new File(logsDir, "split.log"), listener, work);
            }
            if (rc != 0) return failWithLog(ctx, "split", new File(logsDir, "split.log"));
            writeFile(splitDone, "ok\n");
        }

        // 3) Libreria de shaders SPIR-V (traductor + validador como .so; sub-interpreters en paralelo).
        File libFile = new File(new File(libDir, "v-" + BuildConfig.NX_DMSH_VK_CHAIN), "dmsh_vk.lib");
        if (!libFile.isFile()) {
            Map<String, String> env = new LinkedHashMap<>(baseEnv);
            env.put("XLATE", "libdmsh_xlate.so");
            env.put("SPIRV_VAL", "libSPIRV-Tools-shared.so");
            env.put("DMSH_VK_RESULTS", resultsDir.getPath());
            env.put("DMSH_VK_REQUIRE_ALL", "1");
            env.put("DMSH_VK_ZSTD_LEVEL", "3");   // mucho mas rapido en el telefono; misma SPIR-V
            env.put("DMSH_VK_WORKER", "");        // sin procesos: sub-interpreters de este Python
            String[] argv = {"--target", "vulkan", new File(splitDir, "pkg").getPath(), libDir.getPath()};
            int rc = inflateShaders(ctx, argv, env, plan, logsDir, listener, work);
            if (rc != 0) return failWithLog(ctx, "shaders", new File(logsDir, "shaders.log"));
        }

        // El paquete del split ya no hace falta (la libreria quedo escrita): libera espacio enseguida.
        PackNative.deleteTree(new File(splitDir, "pkg"));

        // 4) Pack final: pack.tsv + libreria dentro del pack.
        {
            Map<String, String> env = new LinkedHashMap<>(baseEnv);
            env.put("DM_REWRITE_J", "1");
            env.put("J", "1");
            int rc = runStep("pack", txt(ctx, com.rupeex.R.string.generator_building_pack,
                    "Armando el pack final en tu telefono..."), "scripts/pack_android.py",
                    new String[]{packDir.getPath(), "--version", String.valueOf(version),
                            "--out", packDir.getPath(), "--shader-cache", libDir.getPath(),
                            "--keep-code", "-j", "1", "--in-process",
                            "--made-by", "RupeeX " + BuildConfig.VERSION_NAME},
                    env, new File(logsDir, "pack.log"), listener, work);
            if (rc != 0) return failWithLog(ctx, "pack", new File(logsDir, "pack.log"));
        }

        // Limpieza: lo pesado del trabajo ya esta dentro del pack; quedan scan (reanudacion) y logs.
        PackNative.deleteTree(libDir);
        PackNative.deleteTree(resultsDir);
        PackNative.deleteTree(new File(splitDir, "pkg"));
        if (!isComplete(packDir)) {
            throw new Exception(txt(ctx, com.rupeex.R.string.generator_incomplete,
                    "El pack no quedo completo (falta pack.tsv o la libreria de shaders). "
                            + "Vuelve a pulsar Crear pack: continua donde quedo."));
        }
        listener.onStage("pack", txt(ctx, com.rupeex.R.string.generator_pack_ready,
                "Pack listo para jugar."), 1, 1);
        return 0;
    }

    /** Paso de shaders con un reintento a la mitad de workers si el fallo huele a memoria. */
    private static int inflateShaders(Context ctx, String[] argv, Map<String, String> env, BuildPlan plan,
                                      File logsDir, Listener listener, File work) {
        File log = new File(logsDir, "shaders.log");
        Map<String, String> e = new LinkedHashMap<>(env);
        e.put("DMSH_VK_PROCS", String.valueOf(plan.workers));
        e.put("DMSH_VK_XLATE_J", String.valueOf(plan.xlate));
        e.put("J", String.valueOf(plan.workers));
        int rc = runStep("shaders", txt(ctx, com.rupeex.R.string.generator_translating_shaders_first,
                        "Traduciendo los shaders de tu juego para tu GPU "
                        + "(primera vez; en este telefono, sin internet)..."),
                "dm/gfx/tools/vk_android_build.py", argv, e, log, listener, work);
        if (rc != 0 && isOom(log) && lowerPlanOnce(work)) {
            BuildPlan p2 = BuildPlan.plan(readMeminfoMb("MemTotal"), readMeminfoMb("MemAvailable"),
                    readMemLevel(work), fastCores());
            e.put("DMSH_VK_PROCS", String.valueOf(Math.max(1, p2.workers / 2)));
            e.put("DMSH_VK_XLATE_J", String.valueOf(Math.max(1, p2.xlate / 2)));
            e.put("J", String.valueOf(Math.max(1, p2.workers / 2)));
            rc = runStep("shaders", txt(ctx, com.rupeex.R.string.generator_translating_shaders,
                    "Traduciendo los shaders de tu juego para tu GPU..."),
                    "dm/gfx/tools/vk_android_build.py", argv, e, log, listener, work);
        }
        return rc;
    }

    /** Copia las tablas del perfil del kit firmado (packDir/kit/dm/games/&lt;id&gt;) al repo de herramientas. */
    private static void overlayProfile(Context ctx, File repo, File packDir, String titleId) throws Exception {
        File src = new File(new File(new File(new File(packDir, "kit"), "dm"), "games"), titleId);
        if (!new File(src, "game.tsv").isFile()) {
            throw new Exception(txt(ctx, com.rupeex.R.string.generator_kit_no_profile,
                    "Tu kit de RupeeX no trae las tablas del perfil de este juego. "
                    + "Vuelve a pulsar Crear pack para descargar el kit completo."));
        }
        File dst = new File(new File(new File(repo, "dm"), "games"), titleId);
        dst.mkdirs();
        File[] files = src.listFiles();
        if (files != null) {
            for (File f : files) {
                if (!f.isFile()) continue;
                Files.copy(f.toPath(), new File(dst, f.getName()).toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        if (!new File(dst, "shader_map.tsv").isFile()) {
            throw new Exception(txt(ctx, com.rupeex.R.string.generator_kit_no_shaders,
                    "Faltan las tablas de shaders del perfil en tu kit. "
                    + "Vuelve a pulsar Crear pack."));
        }
    }

    /** Version del dump a empaquetar: el selector dado, o el updates/ mas alto presente (0 = base). */
    private static long resolveVersion(File packDir, String selectorHint) {
        long hint = -1;
        if (selectorHint != null && selectorHint.startsWith("updates/")) {
            try {
                hint = Long.parseLong(selectorHint.substring("updates/".length()).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        if (hint >= 0) return hint;
        if (new File(new File(packDir, "base/exefs"), "main").isFile()) return 0;
        File ups = new File(packDir, "updates");
        long best = 0;
        boolean found = false;
        File[] kids = ups.listFiles();
        if (kids != null) {
            for (File k : kids) {
                if (!k.isDirectory()) continue;
                try {
                    long v = Long.parseLong(k.getName());
                    if (new File(new File(k, "exefs"), "main").isFile()) {
                        best = Math.max(best, v);
                        found = true;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return found ? best : 0;
    }

    // ---------- ejecucion de un paso, con cola de progreso ----------

    private static int runStep(String stage, String label, String tool, String[] argv,
                               Map<String, String> env, File logFile, Listener listener, File work) {
        if (cancelled) return 130;
        try {
            logFile.getParentFile().mkdirs();
            try (OutputStream out = new FileOutputStream(logFile, true)) {
                out.write(("== " + tool + " " + String.join(" ", argv) + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ignored) {
        }
        final long[] pos = {0};
        Thread tail = new Thread(() -> tailLog(logFile, pos, stage, label, listener), "rupeex-pack-tail");
        tail.setDaemon(true);
        tail.start();
        int rc = PackNative.packRun(tool, argv, env, logFile.getPath());
        if (cancelled) rc = 130;
        try {
            tail.join(1500);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        Log.i(TAG, stage + ": salida " + rc + " (log " + logFile.getPath() + ")");
        return rc;
    }

    /** Lee el log mientras corre el paso y traduce sus lineas de progreso a la UI. */
    private static void tailLog(File logFile, long[] pos, String stage, String label, Listener listener) {
        try (RandomAccessFile raf = new RandomAccessFile(logFile, "r")) {
            raf.seek(logFile.length());   // solo lo nuevo de esta ejecucion del paso
            String line;
            while (!cancelled && !Thread.currentThread().isInterrupted()) {
                line = raf.readLine();
                if (line == null) {
                    Thread.sleep(200);
                    continue;
                }
                pos[0] = raf.getFilePointer();
                long[] p = parseProgress(line);
                if (p != null) {
                    listener.onStage(stage, label, p[0], p[1]);
                }
            }
        } catch (Exception ignored) {
        }
    }

    /** "progress <done> <total> ..." (pack_android/vk_android) o "progress: <done>/<total>" (shader_split). */
    private static long[] parseProgress(String line) {
        try {
            if (line.startsWith("progress ")) {
                String[] w = line.substring("progress ".length()).trim().split("\\s+");
                if (w.length >= 2) {
                    return new long[]{Long.parseLong(w[0]), Long.parseLong(w[1])};
                }
            } else if (line.startsWith("progress:")) {
                String rest = line.substring("progress:".length()).trim();
                int slash = rest.indexOf('/');
                if (slash > 0) {
                    long done = Long.parseLong(rest.substring(0, slash).trim());
                    String tail = rest.substring(slash + 1).trim().split("\\s+")[0];
                    return new long[]{done, Long.parseLong(tail)};
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static int failWithLog(Context ctx, String stage, File logFile) {
        if (cancelled) {
            lastError = txt(ctx, com.rupeex.R.string.pack_cancelled, "Creacion cancelada.");
            return -1;
        }
        String reds = lastRedLines(logFile, 3);
        lastError = txtFmt(ctx, com.rupeex.R.string.generator_failed_stage_fmt,
                "No se pudo terminar de preparar tu juego en este telefono (paso: %1$s).\n"
                        + "%2$sDetalle completo en el log del generador; vuelve a pulsar Crear pack: "
                        + "continua donde quedo, sin reextraer tu copia.",
                stage, reds.isEmpty() ? "" : reds + "\n");
        return -1;
    }

    private static String lastRedLines(File logFile, int max) {
        List<String> reds = new ArrayList<>();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("[RED]")) {
                    reds.add(line.trim());
                    while (reds.size() > max) reds.remove(0);
                }
            }
        } catch (Exception ignored) {
        }
        return String.join("\n", reds);
    }

    private static boolean isOom(File logFile) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(logFile), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("MemoryError") || line.contains("Killed")
                        || line.contains("OutOfMemory") || line.contains("Cannot allocate")) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    // ---------- plan de memoria/workers (tabla adaptada de BuildMemory) ----------

    static final class BuildPlan {
        final int workers, xlate;
        final String why;

        BuildPlan(int workers, int xlate, String why) {
            this.workers = workers;
            this.xlate = xlate;
            this.why = why;
        }

        static BuildPlan plan(long totalMb, long availMb, int kills, int cpuWorkers) {
            int w = Math.max(1, Math.min(4, cpuWorkers)), x = 4;
            if (totalMb > 0) {
                if (totalMb >= 14000) {
                    // sin cambios
                } else if (totalMb >= 10000) {
                    x = 3;
                } else if (totalMb >= 6500) {
                    w = Math.min(w, 2);
                    x = 2;
                } else {
                    w = 1;
                    x = 1;
                }
            }
            if (availMb > 0) {
                if (availMb < 1500) {
                    w = 1;
                    x = 1;
                } else if (availMb < 2500) {
                    w = Math.min(w, 2);
                    x = Math.min(x, 2);
                }
            }
            int k = Math.min(Math.max(kills, 0), 3);
            for (int i = 0; i < k; i++) {
                w = Math.max(1, w / 2);
                x = Math.max(1, x / 2);
            }
            return new BuildPlan(w, x, "RAM " + totalMb + " MB (libre " + availMb + "), "
                    + k + " fallos de memoria antes: " + w + " workers, " + x + " traductores");
        }
    }

    private static int readMemLevel(File work) {
        try {
            String s = new String(Files.readAllBytes(new File(work, "memlevel").toPath()),
                    StandardCharsets.UTF_8).trim();
            return Math.max(0, Integer.parseInt(s));
        } catch (Exception e) {
            return 0;
        }
    }

    /** Sube el nivel de prudencia de memoria (para este y los proximos intentos) y confirma. */
    private static boolean lowerPlanOnce(File work) {
        try {
            int k = readMemLevel(work) + 1;
            if (k > 3) return false;
            writeFile(new File(work, "memlevel"), k + "\n");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static long readMeminfoMb(String key) {
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(key + ":")) {
                    String[] p = line.substring(key.length() + 1).trim().split("\\s+");
                    return Long.parseLong(p[0]) / 1024;
                }
            }
        } catch (Exception ignored) {
        }
        return 0;
    }

    /** Nucleos "rapidos" (75% del reloj maximo o mas), como el anclaje de afinidad del puente nativo. */
    private static int fastCores() {
        int n = Runtime.getRuntime().availableProcessors();
        long top = 0;
        long[] khz = new long[n];
        for (int c = 0; c < n; c++) {
            khz[c] = cpuMaxKhz(c);
            top = Math.max(top, khz[c]);
        }
        if (top <= 0) return Math.max(1, Math.min(4, n));
        int cnt = 0;
        for (long v : khz) {
            if (v * 4 >= top * 3) cnt++;
        }
        return cnt > 0 ? Math.min(4, cnt) : Math.max(1, Math.min(4, n));
    }

    private static long cpuMaxKhz(int c) {
        try (BufferedReader br = new BufferedReader(new FileReader(
                "/sys/devices/system/cpu/cpu" + c + "/cpufreq/cpuinfo_max_freq"))) {
            String s = br.readLine();
            return s == null ? 0 : Long.parseLong(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static void writeFile(File f, String text) throws IOException {
        f.getParentFile().mkdirs();
        Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
}
