package com.rupeex.ui;

import android.content.Context;

import com.rupeex.R;
import com.rupeex.core.fps.predictor.FpsPredictor.Prediction;
import com.rupeex.core.importer.RupeeXImporter;
import com.rupeex.core.pack.PackBuilder;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Contenido de un juego (base, actualizaciones y DLC) reunido desde el
 * registro del pack creado, sus carpetas updates//aoc/ y los archivos
 * NSP/XCI/NCA hermanos de la misma carpeta. Lo usan tanto el menu de
 * pulsacion larga de la biblioteca como la ficha del juego: "Ver contenido"
 * se muestra ahi mismo, sin volver a la pantalla principal.
 */
public final class GameContents {

    private GameContents() {}

    public static final class Contents {
        public String appId = "";
        public final List<RupeeXImporter.Title> titles = new ArrayList<>();
        /** Estado informativo: ""=ok, "no_keys"=falta prod.keys, "no_firmware"=falta firmware, "no_title_id"=no se pudo determinar Title ID. */
        public String status = "";
        /** True si el archivo fuente es un XCI/NSP (pestaña XCI/NSP) y no un pack creado. */
        public boolean isArchive = false;
    }

    /** Texto final con las secciones BASE / ACTUALIZACIONES / DLC (llamar en hilo secundario). */
    public static String describe(Context ctx, Prediction p, List<Prediction> all) {
        Contents c = collect(ctx, p, all);
        String text = PackBuilder.describeContents(ctx, c.titles, c.appId);
        String head = (c.appId == null || c.appId.isEmpty())
                ? "" : ctx.getString(R.string.contents_base_id, c.appId) + "\n\n";
        return head + text;
    }

    public static Contents collect(Context ctx, Prediction p, List<Prediction> all) {
        Contents c = new Contents();
        c.appId = guessAppId(p);
        c.isArchive = p.isArchive();

        if (p.packPath != null) {
            File packDir = new File(p.packPath);
            String recId = readPackRecordValue(packDir, "title_id=");
            if (recId != null && recId.length() == 16) c.appId = recId.toUpperCase(Locale.ROOT);
            addPackRecordTitles(packDir, c);
            scanDumpFolders(packDir, c, true);
            // Packs antiguos sin lineas pack_file_title=: sondear el archivo
            // original guardado en el registro (source=/pack_source=) para
            // listar tambien su base/actualizacion/DLC reales.
            String src = readPackRecordValue(packDir, "pack_source=");
            if (src == null) src = readPackRecordValue(packDir, "source=");
            if (src != null && !src.isEmpty()) {
                File af = new File(src);
                if (af.isFile() && readableFile(af) && ensureProbeKeys(ctx)) {
                    for (RupeeXImporter.Title t : PackBuilder.probeTitles(af))
                        if (PackBuilder.relatedTitle(t, c.appId)) addContentTitle(c, t);
                }
            }
            // Verificar firmware en packs creados
            if (c.appId.isEmpty()) c.status = "no_title_id";
            else if (!hasFirmware(ctx)) c.status = "no_firmware";
        }

        if (p.gamePath != null && !p.isArchive()) {
            File srcDir = new File(p.gamePath);
            if (srcDir.isDirectory()) scanDumpFolders(srcDir, c, false);
        }

        if (p.isArchive() && p.gamePath != null) {
            Set<String> cand = new LinkedHashSet<>();
            File self = new File(p.gamePath);
            cand.add(self.getAbsolutePath());
            File parent = self.getParentFile();
            if (parent != null) {
                File[] sibs = parent.listFiles((d, n) -> {
                    String ln = n.toLowerCase(Locale.ROOT);
                    return ln.endsWith(".nsp") || ln.endsWith(".xci") || ln.endsWith(".nca");
                });
                if (sibs != null) for (File s : sibs) cand.add(s.getAbsolutePath());
            }
            String parentPath = parent != null ? parent.getAbsolutePath() : null;
            if (parentPath != null && all != null) for (Prediction q : all) {
                if (!q.isArchive() || q.gamePath == null) continue;
                File qp = new File(q.gamePath).getParentFile();
                if (qp != null && parentPath.equals(qp.getAbsolutePath())) cand.add(q.gamePath);
            }

            boolean keysOk = ensureProbeKeys(ctx);
            if (c.appId.isEmpty() && keysOk && self.isFile() && readableFile(self)) {
                for (RupeeXImporter.Title t : PackBuilder.probeTitles(self)) {
                    if (t.kind == 0) { c.appId = t.appId.toUpperCase(Locale.ROOT); break; }
                    if (c.appId.isEmpty() && t.appId != null && !t.appId.isEmpty())
                        c.appId = t.appId.toUpperCase(Locale.ROOT);
                }
            }
            // Fallback: si no hay claves pero el nombre del archivo principal tiene Title ID,
            // úsalo para el heurístico (permite ver contenido en pestaña XCI/NSP sin claves).
            if (c.appId.isEmpty() && self.isFile()) {
                String fromName = extractTitleId(self.getName());
                if (!"0100000000000000".equals(fromName)) {
                    c.appId = hexUpper(parseHexMain(fromName) & ~0xFFFL);
                }
            }
            // Determinar estado para mensajes informativos
            if (c.appId.isEmpty()) {
                if (!keysOk) c.status = "no_keys";
                else c.status = "no_title_id";
            } else if (!keysOk && c.isArchive) {
                c.status = "no_keys"; // tiene appId por nombre pero no puede sondear hermanos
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
        String key = t.kind + "|" + (t.titleId == null ? "" : t.titleId.toUpperCase(Locale.ROOT))
                + "|" + t.version;
        for (RupeeXImporter.Title e : c.titles) {
            String ek = e.kind + "|" + (e.titleId == null ? "" : e.titleId.toUpperCase(Locale.ROOT))
                    + "|" + e.version;
            if (ek.equals(key)) {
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
    private static void addPackRecordTitles(File packDir, Contents c) {
        File rec = new File(packDir, "rupeex-pack.txt");
        if (!rec.isFile()) return;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(rec), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (!t.startsWith("pack_file_title=")) continue;
                String[] f = t.substring("pack_file_title=".length()).split("\t", -1);
                if (f.length < 3) continue;
                RupeeXImporter.Title ti = new RupeeXImporter.Title();
                try { ti.kind = Integer.parseInt(f[0].trim()); } catch (Exception ignored) { continue; }
                ti.titleId = f[1].trim().toUpperCase(Locale.ROOT);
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
    private static void scanDumpFolders(File dir, Contents c, boolean includedInPack) {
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
                t.titleId = d.getName().toUpperCase(Locale.ROOT);
                t.version = ver;
                t.fileName = label + "dlc/" + d.getName() + "/" + v.getName() + "/";
                t.inPack = includedInPack;
                addContentTitle(c, t);
            }
            if (!any) {
                RupeeXImporter.Title t = new RupeeXImporter.Title();
                t.kind = 2; t.appId = app;
                t.titleId = d.getName().toUpperCase(Locale.ROOT);
                t.fileName = label + "dlc/" + d.getName() + "/";
                t.inPack = includedInPack;
                addContentTitle(c, t);
            }
        }
    }

    /** Titulo aproximado desde el nombre de archivo (Title ID entre 16 hex) cuando
     *  el archivo no se puede abrir por ruta (SAF) o faltan las claves. */
    private static RupeeXImporter.Title heuristicTitle(String fileName, String appId) {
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

    private static String extractTitleId(String name) {
        if (name == null) return "0100000000000000";
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[0-9A-Fa-f]{16}").matcher(name);
        return m.find() ? m.group().toUpperCase(Locale.ROOT) : "0100000000000000";
    }

    private static String guessAppId(Prediction p) {
        String id = p.titleId;
        if (id != null && id.length() == 16 && !"0100000000000000".equals(id))
            return hexUpper(parseHexMain(id) & ~0xFFFL);
        if (p.packPath != null) {
            String rec = readPackRecordValue(new File(p.packPath), "title_id=");
            if (rec != null && rec.length() == 16) return rec.toUpperCase(Locale.ROOT);
        }
        return "";
    }

    private static boolean ensureProbeKeys(Context ctx) {
        try {
            File keys = RupeeXSettingsActivity.internalKeysFile(ctx);
            if (keys.isFile() && keys.length() > 0) return PackBuilder.loadKeys(keys) == 0;
        } catch (Exception ignored) {}
        return false;
    }

    private static boolean hasFirmware(Context ctx) {
        File firmwareDir = new File(ctx.getFilesDir(), "firmware");
        if (!firmwareDir.isDirectory()) return false;
        File fontsDir = new File(firmwareDir, "fonts");
        return fontsDir.isDirectory() && fontsDir.listFiles() != null && fontsDir.listFiles().length > 0;
    }

    private static boolean readableFile(File f) {
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            return raf.length() > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /** Valor de una clave (title_id=, name=, ...) del rupeex-pack.txt, o null. */
    public static String readPackRecordValue(File packDir, String keyPrefix) {
        File rec = new File(packDir, "rupeex-pack.txt");
        if (!rec.isFile()) return null;
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(rec), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.startsWith(keyPrefix)) return t.substring(keyPrefix.length()).trim();
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static long parseHexMain(String s) {
        try { return Long.parseUnsignedLong(s == null ? "" : s.trim(), 16); }
        catch (Exception e) { return 0; }
    }

    private static String hexUpper(long v) {
        return String.format(Locale.ROOT, "%016X", v);
    }
}
