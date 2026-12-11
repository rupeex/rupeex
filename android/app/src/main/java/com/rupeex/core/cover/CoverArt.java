package com.rupeex.core.cover;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Portadas de los juegos de la biblioteca.
 *
 * Sin portadas en el APK ni en el servidor: cada imagen se descarga una vez
 * desde un lugar publico de internet (la ficha publica del juego en la tienda
 * de Nintendo, su etiqueta og:image) y queda guardada en la cache del telefono
 * (files/covers/<ID>.jpg). Si no hay red o el juego no se encuentra, la tarjeta
 * muestra el marco vacio tras el icono, sin romper nada.
 *
 * Nintendo es marca de Nintendo; aqui solo se enlaza su pagina publica, como
 * hace cualquier navegador al abrirla.
 */
public final class CoverArt {

    private CoverArt() {}

    private static final ExecutorService IO = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Set<String> inFlight = ConcurrentHashMap.newKeySet();
    private static final Map<String, Bitmap> memory = new ConcurrentHashMap<>();
    private static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final Pattern OG_IMAGE = Pattern.compile(
            "(?i)(?:property|name)\\s*=\\s*\"(?:og:image|twitter:image)\"[^>]*?content\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern OG_IMAGE2 = Pattern.compile(
            "(?i)content\\s*=\\s*\"([^\"]+)\"[^>]*?(?:property|name)\\s*=\\s*\"(?:og:image|twitter:image)\"");

    /** Clave de cache de un juego: su Title ID si es valido; si no, su nombre. */
    public static String keyFor(String titleId, String gameName) {
        if (titleId != null && titleId.length() == 16 && !"0100000000000000".equalsIgnoreCase(titleId)) {
            return titleId.toUpperCase(Locale.ROOT);
        }
        String n = gameName == null ? "juego" : gameName.toLowerCase(Locale.ROOT);
        return "n" + Integer.toHexString(n.hashCode());
    }

    public static File coverFile(Context ctx, String key) {
        File dir = new File(ctx.getFilesDir(), "covers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, key + ".jpg");
    }

    /**
     * Pone la portada en la imagen: desde memoria o disco al instante si ya
     * existe; si no, arranca la descarga (una sola vez por juego) y la imagen
     * se rellena sola cuando llegue. Marca la vista con la clave para que una
     * tarjeta reciclada nunca reciba la portada de otro juego.
     */
    public static void loadInto(ImageView iv, String titleId, String gameName) {
        if (iv == null) return;
        String key = keyFor(titleId, gameName);
        iv.setTag(key);
        Bitmap mem = memory.get(key);
        if (mem != null) {
            iv.setImageBitmap(mem);
            return;
        }
        iv.setImageBitmap(null);
        Context app = iv.getContext().getApplicationContext();
        File f = coverFile(app, key);
        if (f.isFile() && f.length() > 0) {
            Bitmap b = decodeDown(f.getAbsolutePath(), 480, 320);
            if (b != null) {
                memory.put(key, b);
                iv.setImageBitmap(b);
                return;
            }
        }
        final WeakReference<ImageView> ref = new WeakReference<>(iv);
        final String name = gameName == null ? "" : gameName;
        if (!inFlight.add(key)) return;
        IO.execute(() -> {
            Bitmap b = null;
            try {
                b = download(app, key, name);
            } catch (Throwable ignored) {
            }
            inFlight.remove(key);
            if (b == null) return;
            memory.put(key, b);
            final Bitmap bmp = b;
            MAIN.post(() -> {
                ImageView v = ref.get();
                if (v != null && key.equals(v.getTag())) v.setImageBitmap(bmp);
            });
        });
    }

    /** Identico a loadInto pero sin vista (precarga silenciosa). */
    public static void preload(Context ctx, String titleId, String gameName) {
        try {
            loadInto(new ImageView(ctx.getApplicationContext()), titleId, gameName);
        } catch (Throwable ignored) {}
    }

    // ---------------------------------------------------------------- descarga

    private static Bitmap download(Context ctx, String key, String gameName) {
        String imgUrl = nintendoImageUrl(slugify(gameName) + "-switch");
        if (imgUrl == null) {
            // Respaldo: buscar la ficha en el buscador y tomar la primera de Nintendo.
            String found = searchNintendoProductUrl(gameName);
            if (found != null) imgUrl = nintendoImageUrl(found);
        }
        if (imgUrl == null) return null;
        byte[] data = fetch(imgUrl, MAX_BYTES);
        if (data == null || data.length < 1024) return null;
        Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (b == null) return null;
        // Guardar reducido: la tarjeta no necesita mas de 480px de ancho.
        Bitmap small = b;
        if (b.getWidth() > 480) {
            int h = Math.max(1, b.getHeight() * 480 / b.getWidth());
            small = Bitmap.createScaledBitmap(b, 480, h, true);
        }
        try {
            File f = coverFile(ctx, key);
            File tmp = new File(f.getParentFile(), key + ".tmp");
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                small.compress(Bitmap.CompressFormat.JPEG, 82, out);
            }
            if (!tmp.renameTo(f)) tmp.delete();
        } catch (Throwable ignored) {}
        return small;
    }

    /** Extrae la og:image de una ficha publica; acepta slug ("hollow-knight-switch") o URL completa. */
    private static String nintendoImageUrl(String slugOrUrl) {
        String page = slugOrUrl.startsWith("http")
                ? slugOrUrl
                : "https://www.nintendo.com/us/store/products/" + slugOrUrl + "/";
        byte[] html = fetch(page, 1024 * 1024);
        if (html == null) return null;
        String s = new String(html, StandardCharsets.UTF_8);
        Matcher m = OG_IMAGE.matcher(s);
        if (m.find()) return m.group(1);
        m = OG_IMAGE2.matcher(s);
        if (m.find()) return m.group(1);
        return null;
    }

    /** Busca en DuckDuckGo (HTML publico, sin clave) la primera ficha de nintendo.com. */
    private static String searchNintendoProductUrl(String gameName) {
        try {
            String q = URLEncoder.encode("site:nintendo.com/us/store/products " + gameName + " switch", "UTF-8");
            byte[] html = fetch("https://html.duckduckgo.com/html/?q=" + q, 512 * 1024);
            if (html == null) return null;
            String s = new String(html, StandardCharsets.UTF_8);
            Matcher m = Pattern.compile("(?:uddg=|href=\")(https?://[^\"& ]*nintendo\\.com/us/store/products/[^\"& ]+)")
                    .matcher(s);
            while (m.find()) {
                String u = java.net.URLDecoder.decode(m.group(1), "UTF-8");
                if (u.contains("/us/store/products/")) return u;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    /** Descarga publica generica (misma ruta que usan las portadas). */
    public static byte[] fetchPublic(String url, int maxBytes) {
        return fetch(url, maxBytes);
    }

    private static byte[] fetch(String url, int maxBytes) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13; RupeeX) AppleWebKit/537.36");
            c.setRequestProperty("Accept", "*/*");
            if (c.getResponseCode() != HttpURLConnection.HTTP_OK) return null;
            try (InputStream in = c.getInputStream();
                 ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n, total = 0;
                while ((n = in.read(buf)) >= 0) {
                    total += n;
                    if (total > maxBytes) return null;
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static Bitmap decodeDown(String path, int maxW, int maxH) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(path, o);
            int sample = 1;
            while (o.outWidth / (sample * 2) >= maxW && o.outHeight / (sample * 2) >= maxH) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            return BitmapFactory.decodeFile(path, o);
        } catch (Throwable e) {
            return null;
        }
    }

    /** "The Legend of Zelda: Tears..." -> "the-legend-of-zelda-tears..." (slug de la tienda). */
    public static String slugify(String name) {
        if (name == null) return "";
        // Fuera grupos de version/region del nombre de archivo ("Hollow Knight
        // [v1.5.12620]"): sin esto el slug no existe en la tienda y la portada
        // (y el genero) nunca se encuentran en la pestaña XCI/NSP.
        String clean = name.replaceAll("\\[[^\\]]*\\]", " ")
                .replaceAll("(?i)\\(v[0-9][^)]*\\)", " ")
                .replaceAll("(?i)\\s+-\\s*v[0-9]+(\\.[0-9]+)*\\s*$", " ");
        String s = clean.toLowerCase(Locale.ROOT)
                .replace("\u2122", "").replace("\u00ae", "").replace("\u00a9", "");
        s = s.replace("&", " and ");
        s = s.replaceAll("[^a-z0-9]+", "-");
        s = s.replaceAll("^-+", "").replaceAll("-+$", "").replaceAll("-{2,}", "-");
        return s;
    }
}
