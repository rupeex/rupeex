package com.rupeex.core.pack;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Descarga de kits firmados de RupeeX desde su propio servidor estatico
 * (repo {@code rupeex/rupeex-kits} en GitHub): baja el manifiesto, verifica
 * su firma ECDSA P-256 con la clave publica embebida en la app, baja el kit
 * del titulo, verifica su tamano y SHA-256 contra el manifiesto, y lo
 * instala en {@code <pack>/kit/} (profile.bin, seed.bin, programs.bin,
 * pairs.bin y las tablas del perfil). Un kit es solo datos de perfil: sin
 * codigo ejecutable y sin nada derivado de la copia del usuario; el pack se
 * sigue creando en el telefono desde la copia del usuario.
 */
public final class KitDownloader {

    private KitDownloader() {}

    public interface Step {
        void on(String label, long done, long total);
    }

    public static final class KitException extends Exception {
        public KitException(String msg) { super(msg); }
    }

    private static final String MANIFEST_URL =
            "https://raw.githubusercontent.com/rupeex/rupeex-kits/main/manifest.tsv";
    private static final String SIG_URL =
            "https://raw.githubusercontent.com/rupeex/rupeex-kits/main/manifest.tsv.sig";
    private static final String RELEASE_BASE =
            "https://github.com/rupeex/rupeex-kits/releases/download/kits/";

    // Clave publica de firma de kits (ECDSA P-256, signing-key.pub del repo de kits).
    private static final String PUBLIC_KEY_DER_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE0mWmM50BWngUXUVQVPBE1XsXSu/r"
                    + "LC8RKbIGrAUa6IeQ7SDtzCNU10rTKQcdppYwR3gNFHklxemBUKH4TNBXDg==";

    private static final long MAX_MANIFEST = 1L << 20;
    private static final long MAX_SIG = 8192;
    private static final long MAX_KIT = 64L << 20;
    private static final long MAX_UNZIP = 256L << 20;

    private static final class Row {
        String version = "";
        String file = "";
        long size;
        String sha256 = "";
    }

    private static byte[] fetch(String url, long cap) throws KitException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "RupeeX");
            int code = conn.getResponseCode();
            if (code != 200) throw new KitException("servidor de RupeeX respondio " + code);
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream()) {
                byte[] buf = new byte[8192];
                int n;
                long total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > cap) throw new KitException("respuesta demasiado grande del servidor de RupeeX");
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } catch (KitException e) {
            throw e;
        } catch (Exception e) {
            throw new KitException("no se pudo contactar el servidor de RupeeX (" + e.getMessage() + ")");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static void verifyManifest(byte[] manifest, byte[] sig) throws KitException {
        try {
            byte[] der = Base64.getDecoder().decode(PUBLIC_KEY_DER_B64);
            PublicKey pub = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(der));
            Signature s = Signature.getInstance("SHA256withECDSA");
            s.initVerify(pub);
            s.update(manifest);
            if (!s.verify(sig))
                throw new KitException("la firma del indice de perfiles no es valida (descarga rechazada)");
        } catch (KitException e) {
            throw e;
        } catch (Exception e) {
            throw new KitException("la firma del indice de perfiles no se pudo verificar (" + e.getMessage() + ")");
        }
    }

    private static Row findRow(byte[] manifestBytes, String titleId) {
        String text = new String(manifestBytes, StandardCharsets.UTF_8);
        for (String line : text.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("#")) continue;
            String[] cols = t.split("\t", -1);
            if (cols.length < 5) continue;
            if (!cols[0].trim().equalsIgnoreCase(titleId)) continue;
            Row r = new Row();
            r.version = cols[1].trim();
            r.file = cols[2].trim();
            try { r.size = Long.parseLong(cols[3].trim()); } catch (NumberFormatException e) { return null; }
            r.sha256 = cols[4].trim().toLowerCase(Locale.ROOT);
            return r;
        }
        return null;
    }

    /**
     * Busca el kit del titulo en el indice firmado y, si existe, lo descarga
     * verificado y lo instala en {@code packDir/kit/}.
     *
     * @return true si el kit quedo instalado; false si el titulo aun no tiene
     * kit publicado (sin error)
     */
    public static boolean downloadAndInstall(File packDir, String titleId, Step step) throws KitException {
        return downloadAndInstall(null, packDir, titleId, step);
    }

    /** Como downloadAndInstall pero con los textos de progreso en el idioma de la app (ctx). */
    public static boolean downloadAndInstall(Context ctx, File packDir, String titleId, Step step) throws KitException {
        if (step != null) step.on(txt(ctx, com.rupeex.R.string.profile_searching,
                "Buscando el perfil en RupeeX..."), 0, -1);
        byte[] manifest = fetch(MANIFEST_URL, MAX_MANIFEST);
        byte[] sig = fetch(SIG_URL, MAX_SIG);
        verifyManifest(manifest, sig);
        Row row = findRow(manifest, titleId);
        if (row == null) return false;
        if (row.size <= 0 || row.size > MAX_KIT)
            throw new KitException("el kit publicado tiene un tamano invalido (" + row.size + " bytes)");
        if (row.file.isEmpty() || row.file.contains("/") || row.file.contains("\\"))
            throw new KitException("el nombre del kit en el indice no es valido");

        File tmp = new File(packDir, ".kit-descargando.zip");
        downloadVerified(ctx, RELEASE_BASE + row.file, tmp, row, step);
        try {
            installKit(tmp, packDir);
        } finally {
            if (tmp.isFile()) tmp.delete();
        }
        if (!new File(new File(packDir, "kit"), "profile.bin").isFile())
            throw new KitException("el kit descargado no trae profile.bin (descarga rechazada)");
        if (step != null) step.on(txt(ctx, com.rupeex.R.string.profile_downloaded_verified,
                "Perfil descargado y verificado"), 1, 1);
        return true;
    }

    private static void downloadVerified(Context ctx, String url, File dest, Row row, Step step) throws KitException {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) java.net.URI.create(url).toURL().openConnection();
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(30000);
            conn.setRequestProperty("User-Agent", "RupeeX");
            int code = conn.getResponseCode();
            if (code != 200) throw new KitException("la descarga del perfil respondio " + code);
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long done = 0;
            try (InputStream in = new BufferedInputStream(conn.getInputStream());
                 OutputStream out = new BufferedOutputStream(new FileOutputStream(dest))) {
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n == 0) continue;
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    done += n;
                    if (done > row.size + (1L << 20))
                        throw new KitException("el perfil descargado es mas grande de lo anunciado");
                    if (step != null) step.on(txt(ctx, com.rupeex.R.string.profile_downloading_official,
                            "Descargando el perfil oficial de RupeeX..."), done, row.size);
                }
            }
            if (done != row.size)
                throw new KitException("la descarga del perfil quedo incompleta (" + done + " de " + row.size + ")");
            String got = toHex(md.digest());
            if (!got.equals(row.sha256))
                throw new KitException("el perfil descargado no coincide con el indice firmado (descarga rechazada)");
        } catch (KitException e) {
            if (dest.isFile()) dest.delete();
            throw e;
        } catch (Exception e) {
            if (dest.isFile()) dest.delete();
            throw new KitException("no se pudo descargar el perfil (" + e.getMessage() + ")");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String txt(Context ctx, int resId, String fallback) {
        return ctx != null ? ctx.getString(resId) : fallback;
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format(Locale.ROOT, "%02x", b & 0xFF));
        return sb.toString();
    }

    /** Instala el zip verificado: play/* -> kit/ (seed->seed.bin, programs->programs.bin), el resto bajo kit/. */
    private static void installKit(File zipFile, File packDir) throws KitException {
        File kitDir = new File(packDir, "kit");
        kitDir.mkdirs();
        long totalOut = 0;
        int count = 0;
        try (ZipInputStream zin = new ZipInputStream(new BufferedInputStream(new FileInputStream(zipFile)))) {
            ZipEntry e;
            byte[] buf = new byte[1 << 16];
            while ((e = zin.getNextEntry()) != null) {
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("/") || name.contains(".."))
                    throw new KitException("entrada invalida en el kit: " + name);
                if (++count > 10000)
                    throw new KitException("el kit trae demasiados archivos");
                String rel;
                if (name.equals("play/profile.bin")) rel = "profile.bin";
                else if (name.equals("play/seed")) rel = "seed.bin";
                else if (name.equals("play/programs")) rel = "programs.bin";
                else if (name.equals("play/pairs.bin")) rel = "pairs.bin";
                else if (name.startsWith("play/")) rel = name.substring("play/".length());
                else rel = name;
                File out = new File(kitDir, rel);
                String canon = out.getCanonicalPath();
                String kitCanon = kitDir.getCanonicalPath();
                if (!canon.startsWith(kitCanon + File.separator) && !canon.equals(kitCanon))
                    throw new KitException("entrada fuera del kit: " + name);
                if (e.isDirectory()) {
                    out.mkdirs();
                    continue;
                }
                if (out.getParentFile() != null) out.getParentFile().mkdirs();
                try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
                    int n;
                    while ((n = zin.read(buf)) >= 0) {
                        totalOut += n;
                        if (totalOut > MAX_UNZIP)
                            throw new KitException("el kit ocupa demasiado al descomprimir");
                        os.write(buf, 0, n);
                    }
                }
            }
        } catch (KitException k) {
            throw k;
        } catch (IOException ioe) {
            throw new KitException("no se pudo descomprimir el kit descargado (" + ioe.getMessage() + ")");
        }
        if (count == 0) throw new KitException("el kit descargado esta vacio");
    }
}
