package com.rupeex.core.scanner;

import android.content.Context;
import android.net.Uri;

import androidx.documentfile.provider.DocumentFile;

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
                // Buscar estructura base/exefs
                DocumentFile base = entry.findFile("base");
                if (base != null && base.isDirectory()) {
                    DocumentFile exefs = base.findFile("exefs");
                    if (exefs != null && exefs.isDirectory()) {
                        // Verificar que haya al menos un archivo .nso o main
                        boolean hasExecutable = false;
                        for (DocumentFile f : exefs.listFiles()) {
                            String n = f.getName();
                            if (n != null && (n.equals("main") || n.toLowerCase().endsWith(".nso") || n.toLowerCase().endsWith(".kip"))) {
                                hasExecutable = true;
                                break;
                            }
                        }
                        if (hasExecutable) {
                            String name = entry.getName();
                            if (name == null) name = "Juego";
                            games.add(new ScannedGame(name, entry.getUri().toString(), "folder"));
                        }
                    }
                }
            }
        } catch (Exception e) {
            // Ignorar entradas problemáticas
        }
    }

    /**
     * Extrae un nombre legible de una ruta de juego.
     */
    public static String cleanGameName(String rawName) {
        if (rawName == null) return "Juego desconocido";
        // Quitar título ID si está al principio (16 caracteres hex)
        String cleaned = rawName.replaceAll("^[0-9A-Fa-f]{16}[_\\-\\s]*", "");
        // Quitar extensión .nup/.nsp/.xci si quedó
        cleaned = cleaned.replaceAll("(?i)\\.(nup|nsp|xci)$", "");
        // Reemplazar guiones bajos por espacios
        cleaned = cleaned.replace("_", " ");
        return cleaned.trim().isEmpty() ? rawName : cleaned.trim();
    }
}
