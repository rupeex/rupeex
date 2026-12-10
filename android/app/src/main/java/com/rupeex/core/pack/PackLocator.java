package com.rupeex.core.pack;

import java.io.File;

/**
 * Localiza el perfil del host (profile.bin, del pack o de su kit) para una
 * ruta de juego: carpeta de dump, carpeta de pack o archivo .nup.
 * "Listo" = hay perfil; sin perfil hace falta "Crear pack".
 */
public final class PackLocator {
    private PackLocator() {}

    /** Directorio del pack: la carpeta misma, o el padre del .nup. */
    public static File packDirOf(File path) {
        if (path == null) return null;
        return path.isDirectory() ? path : path.getParentFile();
    }

    /** profile.bin del pack (raiz o kit/), o null si aun no esta creado. */
    public static File profileOf(File path) {
        File dir = packDirOf(path);
        if (dir == null) return null;
        File direct = new File(dir, "profile.bin");
        if (direct.isFile()) return direct;
        File kit = new File(new File(dir, "kit"), "profile.bin");
        if (kit.isFile()) return kit;
        return null;
    }

    /** Directorio con los archivos del kit (profile/seed/programs/pairs), o el del pack. */
    public static File kitDirOf(File path) {
        File dir = packDirOf(path);
        if (dir == null) return null;
        File kit = new File(dir, "kit");
        return kit.isDirectory() ? kit : dir;
    }

    public static boolean isReady(File path) {
        return profileOf(path) != null;
    }

    /** Selector del .nup guardado al crear el pack (rupeex-pack.txt); "base" por defecto. */
    public static String selectorOf(File nup) {
        File dir = nup == null ? null : nup.getParentFile();
        if (dir != null) {
            File rec = new File(dir, "rupeex-pack.txt");
            if (rec.isFile()) {
                try {
                    for (String line : new String(java.nio.file.Files.readAllBytes(rec.toPath()),
                            java.nio.charset.StandardCharsets.UTF_8).split("\n")) {
                        line = line.trim();
                        if (line.startsWith("selector=")) return line.substring("selector=".length());
                    }
                } catch (Exception ignored) {}
            }
        }
        return "base";
    }
}
