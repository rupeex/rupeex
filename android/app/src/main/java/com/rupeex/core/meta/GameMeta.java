package com.rupeex.core.meta;

import android.content.Context;

import com.rupeex.core.cover.CoverArt;
import com.rupeex.core.ui.AppLang;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.URLEncoder;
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
        String lang = AppLang.effective(ctx);
        GameMeta cached = readCache(ctx, cacheKey, lang);
        if (cached != null && !cached.description.isEmpty()) return cached;
        GameMeta m = fetch(gameName, lang);
        if (m != null) {
            writeCache(ctx, cacheKey, lang, m);
            return m;
        }
        return cached != null ? cached : new GameMeta();
    }

    public static GameMeta fetch(String gameName) {
        return fetch(gameName, "en");
    }

    /** lang: "es" traduce genero/jugadores/valoracion y la descripcion (la tienda
     *  publica solo en ingles: se traduce con un servicio de traduccion y queda
     *  en cache; si falla, queda la descripcion original). */
    public static GameMeta fetch(String gameName, String lang) {
        String slug = CoverArt.slugify(gameName);
        if (slug.isEmpty()) return null;
        byte[] html = CoverArt.fetchPublic(
                "https://www.nintendo.com/us/store/products/" + slug + "-switch/", 1536 * 1024);
        if (html == null) return null;
        String s = new String(html, StandardCharsets.UTF_8);
        GameMeta m = new GameMeta();
        m.title = gameName;

        // Genero: etiquetas del bloque "genres" de la tienda.
        boolean es = "es".equals(lang);
        int gi = s.indexOf("\"genres\"");
        if (gi >= 0) {
            String slice = s.substring(gi, Math.min(s.length(), gi + 600));
            Matcher gm = P_GENRE_LABEL.matcher(slice);
            List<String> labels = new ArrayList<>();
            while (gm.find() && labels.size() < 4) labels.add(es ? translateGenre(gm.group(1)) : gm.group(1));
            m.genre = String.join(", ", labels);
        }

        // Jugadores: min/max del bloque numberOfPlayers.
        Matcher pm = Pattern.compile("\"numberOfPlayers\"\\s*:\\s*\\{[^}]*\"minValue\"\\s*:\\s*(\\d+)[^}]*\"maxValue\"\\s*:\\s*(\\d+|null)")
                .matcher(s);
        if (pm.find()) {
            int min = Integer.parseInt(pm.group(1));
            String maxRaw = pm.group(2);
            if ("null".equals(maxRaw) || Integer.parseInt(maxRaw) <= 1) {
                m.players = min > 1 ? (es ? "Multijugador (" + min + ")" : "Multiplayer (" + min + ")")
                        : (es ? "Un jugador" : "Single player");
            } else {
                int max = Integer.parseInt(maxRaw);
                m.players = min <= 1
                        ? (es ? "Un jugador y multijugador (hasta " + max + ")"
                              : "Single and multiplayer (up to " + max + ")")
                        : (es ? "Multijugador (" + min + "-" + max + ")"
                              : "Multiplayer (" + min + "-" + max + ")");
            }
        }

        // Valoracion por edad (contenido ESRB segun la tienda).
        m.rating = firstGroup(s, "\"contentRating\"\\s*:\\s*\"([^\"]+)\"");
        if (es) m.rating = translateRating(m.rating);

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
        if (es && !m.description.isEmpty()) {
            String translated = translateToSpanish(m.description);
            if (translated != null && !translated.isEmpty()) m.description = translated;
        }
        return m;
    }

    /** "Everyone 10+" -> "Todos 10+", "Teen" -> "Adolescentes", etc. */
    private static String translateRating(String r) {
        if (r == null || r.isEmpty()) return r;
        String t = r.replaceFirst("(?i)^Everyone", "Todos")
                .replaceFirst("(?i)^Teen", "Adolescentes")
                .replaceFirst("(?i)^Mature", "Maduro")
                .replaceFirst("(?i)^Adults only", "Solo adultos")
                .replaceFirst("(?i)^Rating pending", "Pendiente de clasificar");
        return t;
    }

    /**
     * Traduce la descripcion de la tienda (solo en ingles) al español con el
     * servicio publico MyMemory, por trozos de <=450 caracteres. Devuelve null
     * si cualquier trozo falla: mejor la descripcion original que a medias.
     */
    private static String translateToSpanish(String text) {
        try {
            List<String> chunks = new ArrayList<>();
            StringBuilder cur = new StringBuilder();
            for (String w : text.split(" ")) {
                if (cur.length() + w.length() + 1 > 450 && cur.length() > 0) {
                    chunks.add(cur.toString());
                    cur.setLength(0);
                }
                if (cur.length() > 0) cur.append(' ');
                cur.append(w);
            }
            if (cur.length() > 0) chunks.add(cur.toString());
            if (chunks.size() > 4) return null;
            StringBuilder out = new StringBuilder();
            for (String chunk : chunks) {
                String url = "https://api.mymemory.translated.net/get?q="
                        + URLEncoder.encode(chunk, "UTF-8") + "&langpair=en|es";
                byte[] data = CoverArt.fetchPublic(url, 64 * 1024);
                if (data == null) return null;
                org.json.JSONObject j = new org.json.JSONObject(new String(data, StandardCharsets.UTF_8));
                String tr = j.optJSONObject("responseData") != null
                        ? j.optJSONObject("responseData").optString("translatedText") : "";
                if (tr == null || tr.isEmpty() || tr.startsWith("INVALID")) return null;
                // MyMemory devuelve a veces la misma frase si no tradujo: se acepta tal cual.
                if (out.length() > 0) out.append(' ');
                out.append(tr.trim());
            }
            return out.toString();
        } catch (Exception e) {
            return null;
        }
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

    private static File cacheFile(Context ctx, String key, String lang) {
        File dir = new File(ctx.getFilesDir(), "meta");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, key + "." + lang + ".txt");
    }

    private static GameMeta readCache(Context ctx, String key, String lang) {
        try {
            File f = cacheFile(ctx, key, lang);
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

    private static void writeCache(Context ctx, String key, String lang, GameMeta m) {
        try {
            File f = cacheFile(ctx, key, lang);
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
