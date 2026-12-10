package com.rupeex.core.pack;

import java.io.File;
import java.util.List;
import java.util.Locale;

import com.rupeex.core.importer.RupeeXImporter;

/**
 * "Crear pack" de RupeeX, sin nada descargado de terceros:
 *
 * 1. Lee tu copia del juego (NSP/XCI/NCA) con el importador propio de
 *    RupeeX ({@link com.rupeex.core.importer.RupeeXImporter}) y tus
 *    prod.keys, y la extrae a carpeta de dump (base/exefs + base/romfs).
 * 2. Exige el perfil del juego (profile.bin + shaders del kit) YA
 *    presente en la carpeta del pack. Ese kit lo genera la herramienta
 *    propia de RupeeX en tu PC (scripts/pack_android.py, carpeta
 *    android-pack) para los titulos con perfil en dm/games/<id>; RupeeX
 *    nunca descarga kits ni perfiles de ningun servidor ajeno.
 *
 * Con el dump extraido y el perfil local en su sitio, el pack queda
 * listo para el host generico (DM_PROFILE_PATH + DM_ROMFS).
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
                }
                if (t.kind == 1) info.maxUpdateVersion = 1;
                if (info.titleId == null) { info.titleId = t.appId; info.name = t.name; }
            }
            if (info.titleId == null || info.titleId.isEmpty()) return null;
            return info;
        } catch (Exception e) {
            lastError = e.getMessage();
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
     * Exige el perfil RupeeX ya presente en la carpeta del pack
     * (profile.bin en la raiz o en kit/, generado en tu PC con la
     * herramienta propia). Nunca descarga nada de terceros.
     */
    public static void requireLocalKit(File packDir, Step step) throws Exception {
        if (PackLocator.profileOf(packDir) != null) {
            step.onStep("Perfil RupeeX ya presente", 1, 1);
            return;
        }
        throw new Exception("El dump ya esta extraido, pero falta el perfil de este juego.\n"
                + "RupeeX no descarga perfiles de terceros: generarlo en tu PC con la "
                + "herramienta propia de RupeeX (scripts/pack_android.py sobre tu dump; "
                + "carpeta android-pack) y copia profile.bin, kit/ y la carpeta exefs "
                + "reescrita a:\n" + packDir.getAbsolutePath());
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
