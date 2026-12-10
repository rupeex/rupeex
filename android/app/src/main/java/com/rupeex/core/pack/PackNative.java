package com.rupeex.core.pack;

import android.content.Context;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Puente Java <-> nativo del generador en el telefono (libnxpack.so + libpython3.14.so, android/ondevice/):
 * la primera llamada desempaqueta assets/pack/python.zip y assets/pack/tools.zip a files/pack/&lt;version&gt;/
 * (python/, repo/), carga la libreria y arranca el CPython embebido; cada herramienta corre en ese Python
 * (runpy, un solo hilo a la vez) con su salida en un log, su codigo de salida devuelto y su entorno por llamada.
 *
 * Adaptado del contrato de Banana Native (GPL-3.0-or-later): misma mecanica de desempaquetado y de ejecucion,
 * con la clase y los simbolos JNI propios de RupeeX y el entorno pasado por llamada en vez de global.
 */
final class PackNative {

    private static final String TAG = "RupeeX-Pack";

    private static Context app;
    private static File root;        // filesDir/pack/<version> una vez desempaquetado y Python iniciado
    private static volatile boolean loaded;

    private PackNative() {}

    static synchronized void context(Context c) {
        if (app == null) app = c.getApplicationContext();
    }

    private static native int init0(String pythonHome);

    private static native int run0(String tool, String[] args, String[] env, String logPath);

    private static native int interrupt0();

    private static native int vulkanVersion0();

    /**
     * Version de Vulkan del primer dispositivo fisico (empaquetada VK_MAKE_VERSION), leida con el
     * mismo cargador que usa el host; 0 si no se pudo (sin etapa del generador o sin Vulkan).
     */
    static int vulkanApiVersion() {
        try {
            System.loadLibrary("nxpack");
            return vulkanVersion0();
        } catch (Throwable e) {
            return 0;
        }
    }

    /** ¿Trae esta APK el generador en el telefono (assets/pack/version.txt)? */
    static boolean included(Context c) {
        try (InputStream in = c.getAssets().open("pack/version.txt")) {
            return in.read() >= 0;
        } catch (IOException e) {
            return false;
        }
    }

    /** Corre una herramienta (ruta del repo, p. ej. "scripts/pack_android.py") hasta el final y devuelve su salida. */
    static int packRun(String tool, String[] argv, Map<String, String> env, String logPath) {
        File r;
        try {
            r = start();
        } catch (IOException | RuntimeException | UnsatisfiedLinkError e) {
            Log.e(TAG, "el generador no arranco", e);
            appendLog(logPath, "[RED] RupeeX: el generador en el telefono no arranco: " + e + "\n");
            return 1;
        }
        String[] envArr = new String[env.size()];
        int i = 0;
        for (Map.Entry<String, String> kv : env.entrySet()) {
            envArr[i++] = kv.getKey() + "=" + kv.getValue();
        }
        return run0(new File(new File(r, "repo"), tool).getPath(), argv, envArr, logPath);
    }

    /** Las herramientas desempaquetadas (repo/): arranca el packer si hace falta. */
    static File repo() throws IOException {
        return new File(start(), "repo");
    }

    /** Pide parar la herramienta en curso (KeyboardInterrupt en su hilo). Nada si no corre ninguna. */
    static void packInterrupt() {
        if (!loaded) return;
        Thread t = new Thread(() -> {
            try {
                Log.i(TAG, "interrupt: " + (interrupt0() > 0 ? "enviado" : "sin herramienta en curso"));
            } catch (Throwable e) {
                Log.w(TAG, "interrupt fallo", e);
            }
        }, "rupeex-pack-interrupt");
        t.setDaemon(true);
        t.start();
    }

    /** Desempaqueta Python y herramientas si faltan, carga libnxpack y arranca Python (una vez por proceso). */
    private static synchronized File start() throws IOException {
        if (root != null) return root;
        if (app == null) throw new IllegalStateException("PackNative.context sin fijar");
        String version;
        try (BufferedReader b = new BufferedReader(new InputStreamReader(
                app.getAssets().open("pack/version.txt"), StandardCharsets.UTF_8))) {
            version = b.readLine().trim();
        }
        if (!version.matches("[0-9a-f]{16}")) throw new IOException("assets/pack/version.txt: " + version);
        File base = new File(app.getFilesDir(), "pack"), dir = new File(base, version);
        if (!dir.isDirectory()) {
            File tmp = new File(base, version + ".tmp");
            deleteTree(tmp);
            unzip("pack/python.zip", new File(tmp, "python"));
            unzip("pack/tools.zip", new File(tmp, "repo"));
            if (!tmp.renameTo(dir)) throw new IOException("no se pudo renombrar " + tmp + " a " + dir);
            Log.i(TAG, "generador desempaquetado " + version);
        }
        File[] old = base.listFiles();
        if (old != null) {
            for (File f : old) {
                if (!f.getName().equals(version)) deleteTree(f);
            }
        }
        if (!loaded) {
            System.loadLibrary("nxpack");   // su dependencia libpython3.14.so viene en la misma APK
            // Precargar las herramientas nativas por su soname: asi el ctypes de Python las encuentra
            // siempre por nombre (libdmsh_xlate.so, libSPIRV-Tools-shared.so, helpers) sin rutas.
            for (String lib : new String[]{"dmsh_xlate", "SPIRV-Tools-shared", "zbicdec", "cra",
                    "dmsh_spvn", "dmsh_rwspin", "unoodle"}) {
                try {
                    System.loadLibrary(lib);
                } catch (Throwable e) {
                    Log.w(TAG, "no se pudo precargar lib" + lib + ".so: " + e);
                }
            }
            loaded = true;
        }
        int rc = init0(new File(dir, "python").getPath());
        if (rc != 0) {
            throw new IOException("Python no arranco (home " + new File(dir, "python")
                    + ", dm_pack_init " + rc + ")");
        }
        root = dir;
        return root;
    }

    private static void unzip(String asset, File to) throws IOException {
        String top = to.getCanonicalPath() + File.separator;
        byte[] buf = new byte[1 << 16];
        try (InputStream in = app.getAssets().open(asset); ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                File f = new File(to, e.getName());
                if (!f.getCanonicalPath().startsWith(top)) {
                    throw new IOException(asset + ": entrada fuera de su carpeta: " + e.getName());
                }
                if (e.isDirectory()) {
                    f.mkdirs();
                    continue;
                }
                f.getParentFile().mkdirs();
                try (OutputStream out = new FileOutputStream(f)) {
                    int n;
                    while ((n = z.read(buf)) > 0) out.write(buf, 0, n);
                }
            }
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) {
                for (File k : kids) deleteTree(k);
            }
        }
        f.delete();
    }

    private static void appendLog(String path, String text) {
        try (OutputStream out = new FileOutputStream(path, true)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "log " + path + ": " + e);
        }
    }
}
