package com.rupeex.core.pack;

import android.content.Context;

import java.io.File;
import java.util.List;
import java.util.Locale;

import com.rupeex.core.importer.RupeeXImporter;

/**
 * "Crear pack" de RupeeX:
 *
 * 1. Lee tu copia del juego (NSP/XCI/NCA) con el importador propio de
 *    RupeeX ({@link com.rupeex.core.importer.RupeeXImporter}) y tus
 *    prod.keys, y la extrae a carpeta de dump (base/exefs + base/romfs,
 *    o updates/<version>/ si manda la actualizacion).
 * 2. Perfil oficial del juego: si ya esta en la carpeta del pack se usa
 *    tal cual; si no, se descarga el kit firmado desde el servidor
 *    estatico propio de RupeeX (repo rupeex/rupeex-kits), verificando la
 *    firma ECDSA del indice y el SHA-256 del kit antes de instalarlo
 *    ({@link KitDownloader}). Un kit es solo datos de perfil, sin codigo
 *    ni nada derivado de tu copia; el pack se crea en el telefono desde
 *    tu NSP/XCI.
 *
 * 3. Genera el resto del pack dentro del telefono ({@link OnDevicePacker}):
 *    modulos reescritos, paquete de shaders y libreria SPIR-V desde tu copia,
 *    con las herramientas propias empacadas en la APK. Nada derivado de tu
 *    juego se descarga ni sale del telefono.
 */
public final class PackBuilder {

    private PackBuilder() {}

    public interface Step {
        void onStep(String label, long done, long total);
    }

    /** Resultado de sondear un archivo de juego con el importador propio. */
    public static final class ProbeInfo {
        public String titleId;
        public String name;
        public long version = 0;
        public long maxUpdateVersion = 0;
        public String selector = "base";
    }

    private static RupeeXImporter importer;
    private static volatile String lastError;

    /** Carga las claves del usuario en el importador propio. 0 = bien. */
    public static int loadKeys(File prodKeys) {
        try {
            importer = new RupeeXImporter(RupeeXImporter.Keys.load(prodKeys));
            lastError = null;
            return 0;
        } catch (Exception e) {
            lastError = e.getMessage();
            android.util.Log.e("RupeeX-Pack", "loadKeys fallo: " + lastError, e);
            return -1;
        }
    }

    private static RupeeXImporter importer() throws Exception {
        if (importer == null) throw new Exception("Primero carga tus prod.keys en Ajustes");
        return importer;
    }

    /** Sonda un NSP/XCI/NCA: titulo base y nombre (desde el control) si hay. */
    public static ProbeInfo probe(File file) {
        try {
            List<RupeeXImporter.Title> titles = importer().probe(file);
            ProbeInfo info = new ProbeInfo();
            for (RupeeXImporter.Title t : titles) {
                if (t.kind == 0 && info.titleId == null) {
                    info.titleId = t.appId;
                    info.name = t.name;
                    info.version = t.version;
                }
                if (t.kind == 1) {
                    info.maxUpdateVersion = Math.max(info.maxUpdateVersion, t.version);
                    if (t.version > 0) info.selector = "updates/" + t.version;
                }
                if (info.titleId == null) { info.titleId = t.appId; info.name = t.name; }
            }
            if (info.titleId == null || info.titleId.isEmpty()) return null;
            return info;
        } catch (Exception e) {
            lastError = e.getMessage();
            android.util.Log.e("RupeeX-Pack", "probe fallo en " + file.getAbsolutePath() + ": " + lastError, e);
            return null;
        }
    }

    /** Extrae tu copia (NSP/XCI/NCA) a gameDir/base/... con el importador propio. 0 = bien. */
    public static int extractDump(File container, File gameDir, Step step) {
        try {
            RupeeXImporter.cancelled = false;
            RupeeXImporter.ExtractResult r = importer().extract(container, gameDir,
                    (label, done, total) -> {
                        if (RupeeXImporter.cancelled) throw new RuntimeException("cancelled");
                        step.onStep(label, done, total);
                    });
            if (r.warning != null && !r.warning.isEmpty()) lastError = r.warning;
            return 0;
        } catch (Exception e) {
            lastError = e.getMessage();
            return -1;
        }
    }

    /**
     * Asegura el perfil oficial de RupeeX en la carpeta del pack: lo usa
     * si ya esta (profile.bin en la raiz o en kit/), y si no lo descarga
     * firmado desde el servidor propio y lo instala en kit/. Si el titulo
     * aun no tiene kit publicado, falla con un mensaje claro (el dump ya
     * quedo extraido y se reintenta luego sin reextraer).
     */
    public static void ensureKit(File packDir, String titleId, Step step) throws Exception {
        if (PackLocator.profileOf(packDir) != null) {
            step.onStep("Perfil RupeeX ya presente", 1, 1);
            return;
        }
        if (titleId == null || titleId.isEmpty())
            throw new Exception("No se pudo identificar el juego para descargar su perfil oficial.");
        step.onStep("Descargando el perfil oficial de RupeeX...", 0, -1);
        boolean installed = KitDownloader.downloadAndInstall(packDir, titleId,
                (label, done, total) -> step.onStep(label, done, total));
        if (!installed) {
            throw new Exception("Tu juego ya esta extraido, pero RupeeX aun no tiene "
                    + "publicado el perfil oficial de este titulo.\n"
                    + "Cuando salga, vuelve a Crear pack: se descarga solo y no hay "
                    + "que reextraer tu copia.\n"
                    + titleId);
        }
        step.onStep("Perfil descargado y verificado", 1, 1);
    }

    /** Aviso por sub-etapa del generador en el telefono (rewrite/split/shaders/pack). */
    public interface GenStep {
        void stage(String stage, String label, long done, long total);
    }

    /**
     * Genera en el telefono modulos reescritos + libreria de shaders + pack final
     * desde el dump ya extraido y el perfil ya instalado. Reanudable: lo ya hecho
     * se salta. 0 = bien (detalle del fallo en lastError()).
     */
    public static int generatePack(Context ctx, File packDir, String titleId, String selector, GenStep gs) {
        int rc = OnDevicePacker.generate(ctx, packDir, titleId, selector,
                (stage, label, done, total) -> gs.stage(stage, label, done, total));
        if (rc != 0) lastError = OnDevicePacker.lastError();
        return rc;
    }

    /**
     * Version de Vulkan del primer dispositivo fisico (VK_MAKE_VERSION), medida en el propio
     * equipo; 0 si no se pudo medir. La usan la tarjeta del dispositivo y el predictor: sin
     * Vulkan 1.3 el host no dibuja nada (vka_dev.c), aunque el pack este completo.
     */
    public static int vulkanApiVersion() {
        return PackNative.vulkanApiVersion();
    }

    /** Pide parar el generador en curso (lo que este corriendo en el telefono). */
    public static void cancelGenerate() {
        OnDevicePacker.cancel();
    }

    public static int firmwareFonts(String firmwareDir, String outDir) {
        return RupeeXImporter.firmwareFonts(
                firmwareDir == null ? null : new File(firmwareDir),
                new File(outDir));
    }

    public static String lastError() {
        return lastError;
    }

    public static void cancel(boolean on) {
        RupeeXImporter.cancelled = on;
    }

    /** Extrae el Title ID (16 hex) de un nombre de archivo/carpeta, o "" si no hay. */
    public static String titleIdInName(String name) {
        if (name == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9A-Fa-f]{16}").matcher(name);
        return m.find() ? m.group().toUpperCase(Locale.ROOT) : "";
    }

    /** Nombre de archivo seguro para un juego. */
    public static String safeFileName(String name) {
        String s = name == null ? "juego" : name.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
        return s.isEmpty() ? "juego" : s;
    }
}
