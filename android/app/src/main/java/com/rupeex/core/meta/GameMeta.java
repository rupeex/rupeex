package com.rupeex.core.meta;

import android.content.Context;

import com.rupeex.core.cover.CoverArt;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Ficha publica de un juego (descripcion, genero, modo de juego, valoracion
 * por edad, año y desarrolladora), leida de la pagina publica del juego en la
 * tienda de Nintendo — el mismo sitio del que salen las portadas, sin clave.
 * Se guarda en cache en el telefono (files/meta/<clave>.txt). Si no hay red
 * o el juego no esta en la tienda, los campos quedan en "—".
 */
public final class GameMeta {

    public String title = "";
    public String description = "";
    public String genre = "";
    public String players = "";
    public String rating = "";
    public String year = "";
    public String developer = "";
    public String fileSize = "";

    private static final Pattern P_GENRE_LABEL = Pattern.compile("\"label\"\\s*:\\s*\"([^\"]+)\"");
    private static final Pattern P_DESC_P = Pattern.compile("(?s)<p[^>]*>(.*?)</p>");

    /** Carga desde cache si existe; si no, descarga y parsea (llamar en hilo secundario). */
    public static GameMeta load(Context ctx, String cacheKey, String gameName) {
        GameMeta cached = readCache(ctx, cacheKey);
        if (cached != null && !cached.description.isEmpty()) return cached;
        GameMeta m = fetch(gameName);
        if (m != null) {
            writeCache(ctx, cacheKey, m);
            return m;
        }
        return cached != null ? cached : new GameMeta();
    }

    public static GameMeta fetch(String gameName) {
        String slug = CoverArt.slugify(gameName);
        if (slug.isEmpty()) return null;
        byte[] html = CoverArt.fetchPublic(
                "https://www.nintendo.com/us/store/products/" + slug + "-switch/", 1536 * 1024);
        if (html == null) return null;
        String s = new String(html, StandardCharsets.UTF_8);
        GameMeta m = new GameMeta();
        m.title = gameName;

        // Genero: etiquetas del bloque "genres" de la tienda.
        int gi = s.indexOf("\"genres\"");
        if (gi >= 0) {
            String slice = s.substring(gi, Math.min(s.length(), gi + 600));
            Matcher gm = P_GENRE_LABEL.matcher(slice);
            List<String> labels = new ArrayList<>();
            while (gm.find() && labels.size() < 4) labels.add(translateGenre(gm.group(1)));
            m.genre = String.join(", ", labels);
        }

        // Jugadores: min/max del bloque numberOfPlayers.
        Matcher pm = Pattern.compile("\"numberOfPlayers\"\\s*:\\s*\\{[^}]*\"minValue\"\\s*:\\s*(\\d+)[^}]*\"maxValue\"\\s*:\\s*(\\d+|null)")
                .matcher(s);
        if (pm.find()) {
            int min = Integer.parseInt(pm.group(1));
            String maxRaw = pm.group(2);
            if ("null".equals(maxRaw) || Integer.parseInt(maxRaw) <= 1) {
                m.players = min > 1 ? "Multijugador (" + min + ")" : "Un jugador";
            } else {
                int max = Integer.parseInt(maxRaw);
                m.players = min <= 1
                        ? "Un jugador y multijugador (hasta " + max + ")"
                        : "Multijugador (" + min + "-" + max + ")";
            }
        }

        // Valoracion por edad (contenido ESRB segun la tienda).
        m.rating = firstGroup(s, "\"contentRating\"\\s*:\\s*\"([^\"]+)\"");

        // Año de salida.
        Matcher ym = Pattern.compile("\"releaseDate\"\\s*:\\s*\"(\\d{4})-(\\d{2})-(\\d{2})").matcher(s);
        if (ym.find()) {
            m.year = ym.group(1);
        }

        // Desarrolladora / editorial.
        m.developer = firstGroup(s, "\"softwareDeveloper\"\\s*:\\s*\"([^\"]+)\"");
        if (m.developer.isEmpty())
            m.developer = firstGroup(s, "\"publisher\"\\s*:\\s*\\{[^}]*\"name\"\\s*:\\s*\"([^\"]+)\"");
        if (m.developer.isEmpty())
            m.developer = firstGroup(s, "\"softwarePublisher\"\\s*:\\s*\"([^\"]+)\"");

        // Peso del archivo segun la ficha (bloque visible de especificaciones).
        Matcher fm = Pattern.compile("Game file size[^<]*Nintendo Switch:\\s*([0-9.]+\\s*[MG]B)").matcher(s);
        if (fm.find()) m.fileSize = fm.group(1).trim();

        // Descripcion: primeros parrafos largos reales de la ficha.
        List<String> paras = new ArrayList<>();
        Matcher dm = P_DESC_P.matcher(s);
        while (dm.find() && paras.size() < 2) {
            String t = unescape(dm.group(1).replaceAll("<[^>]+>", " ")).replaceAll("\\s+", " ").trim();
            String low = t.toLowerCase(Locale.ROOT);
            if (t.length() < 180) continue;
            if (low.startsWith("nintendo store") || low.startsWith("show more")) continue;
            if (low.contains("cookie") || low.contains("game file size")) continue;
            paras.add(t);
        }
        m.description = String.join(" ", paras);
        if (m.description.length() > 900) m.description = m.description.substring(0, 900).trim() + "…";
        return m;
    }

    private static String firstGroup(String s, String regex) {
        Matcher m = Pattern.compile(regex).matcher(s);
        return m.find() ? unescape(m.group(1)).trim() : "";
    }

    private static String translateGenre(String g) {
        switch (g.toLowerCase(Locale.ROOT)) {
            case "action": return "Acción";
            case "adventure": return "Aventura";
            case "platformer": return "Plataformas";
            case "racing": return "Carreras";
            case "role-playing": return "Rol";
            case "rpg": return "Rol";
            case "puzzle": return "Puzles";
            case "sports": return "Deportes";
            case "fighting": return "Lucha";
            case "shooter": return "Disparos";
            case "simulation": return "Simulación";
            case "strategy": return "Estrategia";
            case "horror": return "Terror";
            case "party": return "Fiesta";
            case "music": return "Música";
            case "educational": return "Educativo";
            case "utilities": return "Utilidades";
            default: return g;
        }
    }

    static String unescape(String s) {
        if (s == null) return "";
        String t = s.replace("\\u003C", "<").replace("\\u003E", ">")
                .replace("\\\"", "\"").replace("\\n", " ").replace("\\/", "/");
        t = t.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ");
        Matcher m = Pattern.compile("\\\\u([0-9a-fA-F]{4})").matcher(t);
        StringBuilder sb = new StringBuilder();
        int last = 0;
        while (m.find()) {
            sb.append(t, last, m.start());
            try {
                sb.append((char) Integer.parseInt(m.group(1), 16));
            } catch (Exception ignored) {}
            last = m.end();
        }
        sb.append(t.substring(last));
        return sb.toString();
    }

    // ------------------------------------------------------------------ cache

    private static File cacheFile(Context ctx, String key) {
        File dir = new File(ctx.getFilesDir(), "meta");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, key + ".txt");
    }

    private static GameMeta readCache(Context ctx, String key) {
        try {
            File f = cacheFile(ctx, key);
            if (!f.isFile()) return null;
            GameMeta m = new GameMeta();
            List<String> lines = new ArrayList<>();
            try (BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8))) {
                String ln;
                while ((ln = br.readLine()) != null) lines.add(ln);
            }
            for (String line : lines) {
                int i = line.indexOf('=');
                if (i <= 0) continue;
                String v = line.substring(i + 1);
                switch (line.substring(0, i)) {
                    case "description": m.description = v; break;
                    case "genre": m.genre = v; break;
                    case "players": m.players = v; break;
                    case "rating": m.rating = v; break;
                    case "year": m.year = v; break;
                    case "developer": m.developer = v; break;
                    case "fileSize": m.fileSize = v; break;
                    default: break;
                }
            }
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    private static void writeCache(Context ctx, String key, GameMeta m) {
        try {
            File f = cacheFile(ctx, key);
            try (OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(f), StandardCharsets.UTF_8)) {
                writeLine(w, "description", m.description);
                writeLine(w, "genre", m.genre);
                writeLine(w, "players", m.players);
                writeLine(w, "rating", m.rating);
                writeLine(w, "year", m.year);
                writeLine(w, "developer", m.developer);
                writeLine(w, "fileSize", m.fileSize);
            }
        } catch (Exception ignored) {}
    }

    private static void writeLine(OutputStreamWriter w, String k, String v) throws java.io.IOException {
        w.write(k + "=" + (v == null ? "" : v.replace("\n", " ").replace("\r", " ")) + "\n");
    }

    /** Valor para mostrar: el dato o un guion. */
    public static String orDash(String v) {
        return v == null || v.trim().isEmpty() ? "—" : v.trim();
    }
}
