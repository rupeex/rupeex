package com.rupeex.core.pack;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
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
        return extractDump(java.util.Collections.singletonList(container), gameDir, step);
    }

    /** Extrae el grupo de archivos sueltos elegidos (base + actualizacion mas
     *  nueva + DLC, en archivos separados o en uno solo) con el importador
     *  propio. 0 = bien.
     */
    public static int extractDump(List<File> containers, File gameDir, Step step) {
        return extractDump(null, containers, gameDir, step);
    }

    /** Como extractDump pero con el texto de progreso en el idioma de la app (ctx). */
    public static int extractDump(Context ctx, List<File> containers, File gameDir, Step step) {
        try {
            RupeeXImporter.cancelled = false;
            RupeeXImporter.ExtractResult r = importer().extract(containers, gameDir,
                    (label, done, total) -> {
                        if (RupeeXImporter.cancelled) throw new RuntimeException("cancelled");
                        String shown = label;
                        if (ctx != null && "Extrayendo tu copia del juego...".equals(label))
                            shown = ctx.getString(com.rupeex.R.string.extracting_copy);
                        step.onStep(shown, done, total);
                    });
            if (r.warning != null && !r.warning.isEmpty()) lastError = r.warning;
            return 0;
        } catch (Exception e) {
            lastError = e.getMessage();
            return -1;
        }
    }

    /** Titulos de un archivo (base/update/DLC que trae), o lista vacia si no se pudo leer. */
    public static List<RupeeXImporter.Title> probeTitles(File file) {
        try {
            List<RupeeXImporter.Title> t = importer().probe(file);
            return t != null ? t : new java.util.ArrayList<>();
        } catch (Exception e) {
            return new java.util.ArrayList<>();
        }
    }

    private static long parseHex16(String s) {
        try { return Long.parseUnsignedLong(s == null ? "" : s.trim(), 16); }
        catch (Exception e) { return 0; }
    }

    /** True si el titulo pertenece al juego de {@code appId}: su aplicacion es la
     *  base, su Title ID cae en la base (actualizacion) o en el rango de DLC
     *  (base + 0x1000 o mas, incluido el parche de un DLC = DLC + 0x800). */
    public static boolean relatedTitle(RupeeXImporter.Title t, String appId) {
        if (t == null || appId == null || appId.isEmpty()) return false;
        if (appId.equalsIgnoreCase(t.appId)) return true;
        long tid = parseHex16(t.titleId), app = parseHex16(appId);
        if (tid == 0 || app == 0) return false;
        if ((tid & ~0xFFFL) == app) return true;
        return (tid & ~0xFFFFL) == (app & ~0xFFFFL) && (tid & 0xFFFFL) >= 0x1000L;
    }

    private static boolean isMainUpdate(RupeeXImporter.Title t, String appId) {
        if (t == null || t.kind != 1) return false;
        if (appId != null && appId.equalsIgnoreCase(t.appId)) return true;
        long tid = parseHex16(t.titleId), app = parseHex16(appId);
        return tid != 0 && app != 0 && (tid & ~0xFFFL) == app;
    }

    /** Grupo de archivos del mismo juego en una carpeta (base, actualizaciones y DLC sueltos). */
    public static final class GameGroup {
        public String appId = "";
        public String name = "";
        public final List<RupeeXImporter.Title> titles = new ArrayList<>();

        public RupeeXImporter.Title baseTitle() {
            RupeeXImporter.Title best = null;
            for (RupeeXImporter.Title t : titles)
                if (t.kind == 0 && (best == null || t.version > best.version)) best = t;
            return best;
        }

        public RupeeXImporter.Title newestUpdate() {
            RupeeXImporter.Title best = null;
            for (RupeeXImporter.Title t : titles)
                if (isMainUpdate(t, appId) && (best == null || t.version > best.version)) best = t;
            return best;
        }

        public long maxUpdateVersion() {
            RupeeXImporter.Title u = newestUpdate();
            return u != null ? u.version : 0;
        }

        public String selector() {
            RupeeXImporter.Title u = newestUpdate();
            return u != null ? "updates/" + u.version : "base";
        }

        /** DLC por familia (su Title ID): manda la version mas alta de cada uno. */
        public java.util.Map<String, RupeeXImporter.Title> dlcByTitleId() {
            java.util.Map<String, RupeeXImporter.Title> out = new java.util.LinkedHashMap<>();
            long app = parseHex16(appId);
            for (RupeeXImporter.Title t : titles) {
                String key = null;
                if (t.kind == 2 && appId.equalsIgnoreCase(t.appId)) key = t.titleId.toUpperCase(Locale.ROOT);
                else if (t.kind == 1 && !isMainUpdate(t, appId)) {
                    long tid = parseHex16(t.titleId);
                    if (app != 0 && (tid & ~0xFFFFL) == (app & ~0xFFFFL) && (tid & 0xFFFFL) >= 0x1000L)
                        key = String.format(Locale.ROOT, "%016X", tid & ~0xFFFL);
                }
                if (key == null || key.isEmpty()) continue;
                RupeeXImporter.Title ex = out.get(key);
                if (ex == null || t.version > ex.version) out.put(key, t);
            }
            return out;
        }

        /**
         * Archivos que hay que abrir para extraer el pack: el de la base, el de
         * la actualizacion mas nueva y uno por cada DLC (si todo viene en un
         * solo archivo combinado, la lista tiene un solo archivo). Las
         * actualizaciones intermedias no se abren: el dump final es la mas
         * nueva ya parcheada contra la base, igual que hacia el lanzador
         * original con un archivo completo.
         */
        public List<File> filesToExtract(File chosen) {
            List<File> out = new ArrayList<>();
            addFile(out, baseTitle());
            addFile(out, newestUpdate());
            for (RupeeXImporter.Title d : dlcByTitleId().values()) addFile(out, d);
            if (out.isEmpty() && chosen != null) out.add(chosen);
            return out;
        }

        private static void addFile(List<File> out, RupeeXImporter.Title t) {
            if (t == null || t.filePath == null || t.filePath.isEmpty()) return;
            File f = new File(t.filePath);
            for (File e : out) if (e.getAbsolutePath().equals(f.getAbsolutePath())) return;
            out.add(f);
        }
    }

    private static boolean isGameArchiveName(String name) {
        if (name == null) return false;
        String ln = name.toLowerCase(Locale.ROOT);
        return ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nca");
    }

    /**
     * Sondea el archivo elegido y sus hermanos de carpeta (mismo nivel, como
     * escanea la biblioteca) y devuelve el grupo del juego: base, todas las
     * actualizaciones y todos los DLC encontrados, cada titulo con su archivo.
     * Sondear solo lee cabeceras CNMT/control (no los juegos enteros), asi que
     * es barato aunque la carpeta tenga varios titulos.
     */
    public static GameGroup probeGroup(File chosen) throws Exception {
        List<RupeeXImporter.Title> self = importer().probe(chosen);
        if (self == null || self.isEmpty()) return null;
        String appId = null;
        for (RupeeXImporter.Title t : self) if (t.kind == 0) { appId = t.appId; break; }
        if (appId == null || appId.isEmpty()) appId = self.get(0).appId;
        if (appId == null || appId.isEmpty()) return null;
        appId = appId.toUpperCase(Locale.ROOT);

        GameGroup g = new GameGroup();
        g.appId = appId;
        java.util.Map<String, RupeeXImporter.Title> seen = new java.util.LinkedHashMap<>();
        addGroupTitles(g, seen, self, appId);

        File parent = chosen.getParentFile();
        File[] sibs = parent != null ? parent.listFiles((d, n) -> isGameArchiveName(n)) : null;
        if (sibs != null) {
            java.util.Arrays.sort(sibs, java.util.Comparator.comparing(File::getName));
            String chosenPath = chosen.getAbsolutePath();
            for (File sib : sibs) {
                if (sib.getAbsolutePath().equals(chosenPath)) continue;
                try {
                    addGroupTitles(g, seen, importer().probe(sib), appId);
                } catch (Exception ignored) {
                    // Un hermano ilegible no bloquea el grupo: simplemente no aporta.
                }
            }
        }
        RupeeXImporter.Title b = g.baseTitle();
        RupeeXImporter.Title u = g.newestUpdate();
        if (b != null && b.name != null && !b.name.isEmpty()) g.name = b.name;
        else if (u != null && u.name != null && !u.name.isEmpty()) g.name = u.name;
        else for (RupeeXImporter.Title t : g.titles)
            if (t.name != null && !t.name.isEmpty()) { g.name = t.name; break; }
        return g;
    }

    private static void addGroupTitles(GameGroup g, java.util.Map<String, RupeeXImporter.Title> seen,
                                       List<RupeeXImporter.Title> ts, String appId) {
        if (ts == null) return;
        for (RupeeXImporter.Title t : ts) {
            if (!relatedTitle(t, appId)) continue;
            String key = t.kind + "|" + t.titleId.toUpperCase(Locale.ROOT) + "|" + t.version;
            RupeeXImporter.Title ex = seen.get(key);
            if (ex == null) {
                seen.put(key, t);
                g.titles.add(t);
            } else if ((ex.name == null || ex.name.isEmpty()) && t.name != null && !t.name.isEmpty()) {
                ex.name = t.name;
                ex.publisher = t.publisher;
            }
        }
    }

    /** "v9.0.0" desde la version CNMT (major<<16 | minor<<8 | patch). */
    public static String formatVersion(long v) {
        return "v" + (v >> 16) + "." + ((v >> 8) & 0xFF) + "." + (v & 0xFF);
    }

    /** Indice AOC de un DLC para su rotulo (#1, #2...): el mismo calculo del importador. */
    public static int dlcIndexOf(String appId, String dlcTitleId) {
        long app = parseHex16(appId) & 0x00FFFFFFFFFFFFFFL;
        long tid = parseHex16(dlcTitleId) & 0x00FFFFFFFFFFFFFFL;
        long idx = tid - (app & ~0xFFL) - 0x1000L;
        return idx > 0 && idx <= 2000 ? (int) idx : 0;
    }

    /**
     * Texto del contenido de un juego, por secciones separadas (base,
     * actualizaciones, DLC), para el menu de pulsacion larga. Cada titulo
     * marcado inPack se rotula como incluido en el pack creado.
     */
    public static String describeContents(List<RupeeXImporter.Title> titles, String appId) {
        return describeContents(null, titles, appId);
    }

    /** Como describeContents pero con los textos en el idioma de la app (ctx). */
    public static String describeContents(Context ctx, List<RupeeXImporter.Title> titles, String appId) {
        StringBuilder sb = new StringBuilder();
        if (titles == null || titles.isEmpty()) {
            return txt(ctx, com.rupeex.R.string.contents_empty,
                    "No se encontro contenido legible de este juego.") + "\n"
                    + txt(ctx, com.rupeex.R.string.contents_empty_hint,
                    "Si son archivos NSP/XCI sueltos, revisa tus prod.keys en Ajustes "
                    + "para que RupeeX pueda leerlos.");
        }
        String app = appId;
        if (app == null || app.isEmpty()) {
            for (RupeeXImporter.Title t : titles) if (t.kind == 0) { app = t.appId; break; }
            if (app == null || app.isEmpty()) app = titles.get(0).appId;
        }
        final String appIdF = app == null ? "" : app.toUpperCase(Locale.ROOT);

        List<RupeeXImporter.Title> bases = new ArrayList<>();
        List<RupeeXImporter.Title> updates = new ArrayList<>();
        for (RupeeXImporter.Title t : titles) {
            if (t.kind == 0) bases.add(t);
            else if (isMainUpdate(t, appIdF)) updates.add(t);
        }
        java.util.Comparator<RupeeXImporter.Title> byVersionDesc =
                (a, b) -> Long.compare(b.version, a.version);
        bases.sort(byVersionDesc);
        updates.sort(byVersionDesc);

        GameGroup tmp = new GameGroup();
        tmp.appId = appIdF;
        tmp.titles.addAll(titles);
        java.util.Map<String, RupeeXImporter.Title> dlcs = tmp.dlcByTitleId();
        List<String> dlcKeys = new ArrayList<>(dlcs.keySet());
        java.util.Collections.sort(dlcKeys);

        sb.append("BASE\n");
        if (bases.isEmpty()) sb.append(txt(ctx, com.rupeex.R.string.contents_none_f, "\u2022 Ninguna encontrada")).append("\n");
        for (RupeeXImporter.Title t : bases) appendTitleLine(ctx, sb, t, "Base");
        sb.append("\n").append(txtFmt(ctx, com.rupeex.R.string.contents_updates_fmt,
                "ACTUALIZACIONES (%1$d)", updates.size())).append("\n");
        if (updates.isEmpty()) sb.append(txt(ctx, com.rupeex.R.string.contents_none_f, "\u2022 Ninguna encontrada")).append("\n");
        long maxUpd = updates.isEmpty() ? -1 : updates.get(0).version;
        for (RupeeXImporter.Title t : updates) {
            sb.append("\u2022 ").append(formatVersion(t.version))
                    .append(txtFmt(ctx, com.rupeex.R.string.contents_version_fmt,
                            " (version %1$d)", t.version));
            if (t.version == maxUpd && t.inPack) sb.append(txt(ctx,
                    com.rupeex.R.string.contents_used_by_pack, " [la que usa el pack]"));
            sb.append("\n  ").append(fileLine(t)).append(packSuffix(ctx, t)).append("\n");
        }
        sb.append("\n").append(txtFmt(ctx, com.rupeex.R.string.contents_dlc_fmt,
                "DLC (%1$d)", dlcs.size())).append("\n");
        if (dlcs.isEmpty()) sb.append(txt(ctx, com.rupeex.R.string.contents_none_m, "\u2022 Ninguno encontrado")).append("\n");
        for (String key : dlcKeys) {
            RupeeXImporter.Title t = dlcs.get(key);
            int idx = dlcIndexOf(appIdF, key);
            sb.append("\u2022 DLC #").append(idx > 0 ? idx : "?").append("  ").append(key);
            if (t.name != null && !t.name.isEmpty()) sb.append("  ").append(t.name);
            sb.append("\n  ").append(fileLine(t)).append(packSuffix(ctx, t)).append("\n");
        }
        sb.append("\n").append(txt(ctx, com.rupeex.R.string.contents_footer,
                "Al crear el pack, RupeeX usa la actualizacion mas nueva "
                + "y deja cada DLC en el pack."));
        return sb.toString();
    }

    private static String fileLine(RupeeXImporter.Title t) {
        if (t.fileName != null && !t.fileName.isEmpty()) return t.fileName;
        if (t.filePath != null && !t.filePath.isEmpty()) return new File(t.filePath).getName();
        return t.titleId;
    }

    private static String txt(Context ctx, int resId, String fallback) {
        return ctx != null ? ctx.getString(resId) : fallback;
    }

    private static String txtFmt(Context ctx, int resId, String fallback, Object... args) {
        return ctx != null ? ctx.getString(resId, args)
                : String.format(java.util.Locale.ROOT, fallback, args);
    }

    private static String packSuffix(Context ctx, RupeeXImporter.Title t) {
        return t.inPack
                ? txt(ctx, com.rupeex.R.string.contents_in_pack, "  [incluido en el pack]")
                : txt(ctx, com.rupeex.R.string.contents_in_folder, "  [en tu carpeta]");
    }

    private static void appendTitleLine(Context ctx, StringBuilder sb, RupeeXImporter.Title t, String what) {
        sb.append("\u2022 ");
        if (t.name != null && !t.name.isEmpty()) sb.append(t.name).append("  ");
        sb.append("(").append(t.titleId).append(")");
        if (t.version > 0) sb.append("  ").append(formatVersion(t.version));
        sb.append("\n  ").append(fileLine(t)).append(packSuffix(ctx, t)).append("\n");
    }

    /**
     * Asegura el perfil oficial de RupeeX en la carpeta del pack: lo usa
     * si ya esta (profile.bin en la raiz o en kit/), y si no lo descarga
     * firmado desde el servidor propio y lo instala en kit/. Si el titulo
     * aun no tiene kit publicado, falla con un mensaje claro (el dump ya
     * quedo extraido y se reintenta luego sin reextraer).
     */
    public static void ensureKit(File packDir, String titleId, Step step) throws Exception {
        ensureKit(null, packDir, titleId, step);
    }

    /** Como ensureKit pero con los textos en el idioma de la app (ctx). */
    public static void ensureKit(Context ctx, File packDir, String titleId, Step step) throws Exception {
        if (PackLocator.profileOf(packDir) != null) {
            step.onStep(txt(ctx, com.rupeex.R.string.profile_already_present,
                    "Perfil RupeeX ya presente"), 1, 1);
            return;
        }
        if (titleId == null || titleId.isEmpty())
            throw new Exception(txt(ctx, com.rupeex.R.string.profile_unidentified,
                    "No se pudo identificar el juego para descargar su perfil oficial."));
        step.onStep(txt(ctx, com.rupeex.R.string.profile_downloading_official,
                "Descargando el perfil oficial de RupeeX..."), 0, -1);
        boolean installed = KitDownloader.downloadAndInstall(ctx, packDir, titleId,
                (label, done, total) -> step.onStep(label, done, total));
        if (!installed) {
            throw new Exception(txtFmt(ctx, com.rupeex.R.string.profile_not_published_fmt,
                    "Tu juego ya esta extraido, pero RupeeX aun no tiene "
                            + "publicado el perfil oficial de este titulo.\n"
                            + "Cuando salga, vuelve a Crear pack: se descarga solo y no hay "
                            + "que reextraer tu copia.\n%1$s", titleId));
        }
        step.onStep(txt(ctx, com.rupeex.R.string.profile_downloaded_verified,
                "Perfil descargado y verificado"), 1, 1);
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
