package com.rupeex.core.scanner;

import android.content.Context;
import android.net.Uri;

import android.content.Context;

import androidx.documentfile.provider.DocumentFile;

import com.rupeex.R;

import java.util.ArrayList;
import java.util.List;

/**
 * Escanea una carpeta buscando juegos de Switch en formato compatible con RupeeX.
 *
 * Formatos soportados (los mismos que escanea el host/launcher original):
 * - Carpeta con estructura base/exefs/ (dump de Switch)
 * - Archivo .nup (paquete del juego preparado para el host)
 * - Archivos .nsp / .xci (se listan; para jugarlos hace falta su pack)
 */
public class GameScanner {

    /** Información de un juego encontrado */
    public static final class ScannedGame {
        public final String name;
        public final String path;
        public final String type; // "folder" o "nup"

        public ScannedGame(String name, String path, String type) {
            this.name = name;
            this.path = path;
            this.type = type;
        }
    }

    /**
     * Escanea la carpeta raíz buscando juegos.
     * Busca en el primer y segundo nivel de profundidad.
     */
    public static List<ScannedGame> scan(Context context, Uri rootUri) {
        List<ScannedGame> games = new ArrayList<>();

        try {
            DocumentFile root = DocumentFile.fromTreeUri(context, rootUri);
            if (root == null || !root.canRead()) {
                return games;
            }

            // Nivel 1: archivos/carpetasdirectamente en la raíz
            for (DocumentFile entry : root.listFiles()) {
                checkEntry(context, entry, games);

                // Nivel 2: si es carpeta, buscar dentro (máx 100 entradas por carpeta para no saturar)
                if (entry.isDirectory()) {
                    DocumentFile[] children = entry.listFiles();
                    int limit = Math.min(children.length, 100);
                    for (int i = 0; i < limit; i++) {
                        checkEntry(context, children[i], games);
                    }
                }
            }
        } catch (Exception e) {
            // Si falla el escaneo, devolver lista vacía
        }

        return games;
    }

    /**
     * Verifica si una entrada es un juego válido.
     */
    private static void checkEntry(Context context, DocumentFile entry, List<ScannedGame> games) {
        try {
            if (entry.isFile()) {
                String name = entry.getName();
                if (name == null) return;
                String lower = name.toLowerCase();
                if (lower.endsWith(".nup")) {
                    games.add(new ScannedGame(
                            name.replaceAll("(?i)\\.nup$", ""),
                            entry.getUri().toString(),
                            "nup"
                    ));
                } else if (lower.endsWith(".nsp") || lower.endsWith(".xci")) {
                    games.add(new ScannedGame(
                            name.replaceAll("(?i)\\.(nsp|xci)$", ""),
                            entry.getUri().toString(),
                            lower.endsWith(".nsp") ? "nsp" : "xci"
                    ));
                }
            } else if (entry.isDirectory()) {
                // Estructura de dump/pack: base/exefs o updates/<version>/exefs
                // con el ejecutable main (asi los crea el importador RupeeX).
                if (hasExecutableIn(exefsOf(entry, "base")) || hasExecutableInUpdates(entry)) {
                    String name = packRecordName(context, entry);
                    if (name == null || name.isEmpty()) {
                        name = entry.getName();
                        if (name == null) name = "Juego";
                    }
                    games.add(new ScannedGame(name, entry.getUri().toString(), "folder"));
                }
            }
        } catch (Exception e) {
            // Ignorar entradas problemáticas
        }
    }

    private static DocumentFile exefsOf(DocumentFile dir, String sub) {
        if (dir == null) return null;
        DocumentFile s = dir.findFile(sub);
        return s != null && s.isDirectory() ? s.findFile("exefs") : null;
    }

    private static boolean hasExecutableIn(DocumentFile exefs) {
        if (exefs == null || !exefs.isDirectory()) return false;
        for (DocumentFile f : exefs.listFiles()) {
            String n = f.getName();
            if (n != null && (n.equals("main") || n.toLowerCase().endsWith(".nso") || n.toLowerCase().endsWith(".kip"))) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasExecutableInUpdates(DocumentFile dir) {
        DocumentFile ups = dir.findFile("updates");
        if (ups == null || !ups.isDirectory()) return false;
        for (DocumentFile ver : ups.listFiles()) {
            if (ver.isDirectory() && hasExecutableIn(ver.findFile("exefs"))) return true;
        }
        return false;
    }

    /** Nombre guardado en rupeex-pack.txt (name=) de un pack creado por RupeeX, o null. */
    private static String packRecordName(Context context, DocumentFile dir) {
        try {
            DocumentFile rec = dir.findFile("rupeex-pack.txt");
            if (rec == null || !rec.isFile()) return null;
            try (java.io.InputStream in = context.getContentResolver().openInputStream(rec.getUri());
                 java.io.BufferedReader br = new java.io.BufferedReader(
                         new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String t = line.trim();
                    if (t.startsWith("name=")) {
                        String v = t.substring("name=".length()).trim();
                        return v.isEmpty() ? null : v;
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Extrae un nombre legible de una ruta de juego.
     */
    public static String cleanGameName(String rawName) {
        return cleanGameName(null, rawName);
    }

    public static String cleanGameName(Context ctx, String rawName) {
        if (rawName == null) return ctx != null
                ? ctx.getString(R.string.unknown_game) : "Juego desconocido";
        // Quitar título ID si está al principio (16 caracteres hex)
        String cleaned = rawName.replaceAll("^[0-9A-Fa-f]{16}[_\\-\\s]*", "");
        // Quitar extensión .nup/.nsp/.xci si quedó
        cleaned = cleaned.replaceAll("(?i)\\.(nup|nsp|xci)$", "");
        // Quitar grupos entre corchetes/parentesis de version o region
        // ("Hollow Knight [v1.5.12620]" -> "Hollow Knight"): sin esto el slug
        // de la tienda no existe y la portada nunca se descarga.
        cleaned = cleaned.replaceAll("\\s*\\[[^\\]]*\\]", "");
        cleaned = cleaned.replaceAll("\\s*\\((v[0-9][^)]*|upd[^)]*|update[^)]*)\\)", "");
        cleaned = cleaned.replaceAll("(?i)\\s*-\\s*v[0-9]+(\\.[0-9]+)*\\s*$", "");
        // Reemplazar guiones bajos por espacios
        cleaned = cleaned.replace("_", " ");
        cleaned = cleaned.replaceAll("\\s+", " ").trim();
        return cleaned.isEmpty() ? rawName : cleaned;
    }
}
