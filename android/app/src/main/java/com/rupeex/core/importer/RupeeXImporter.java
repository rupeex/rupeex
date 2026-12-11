package com.rupeex.core.importer;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.Inflater;

/**
 * Importador propio de RupeeX: lee la copia local del usuario (NSP/XCI/NCA)
 * con sus prod.keys y la extrae a carpeta de dump
 * ({@code base/exefs} + {@code base/romfs}, y {@code updates/update} si el
 * contenedor trae actualizacion), que es lo que el resto de RupeeX consume.
 *
 * Implementacion Java pura sobre los formatos publicos de Switch
 * (PFS0/HFS0, cabecera NCA con XTS, secciones, PFS0 de ExeFS y arbol RomFS).
 * Sin bibliotecas nativas de terceros y sin descargas: todo sale del
 * archivo que el usuario eligio y de sus propias claves.
 *
 * Soporta las secciones sparse (tabla de reubicaciones BKTR de la base,
 * huecos en cero incluidos), los RomFS de actualizacion parcheados BKTR
 * contra la base (del mismo contenedor o de un NSP/XCI suelto hermano: cada
 * NCA lee de su propio archivo), la capa de compresion de secciones
 * (entradas sin comprimir, ceros y bloques LZ4) y la extraccion de un grupo
 * de archivos sueltos (base + actualizaciones + DLC) con cada DLC a
 * {@code aoc/<indice>/}. No soporta (todavia) los
 * contenedores NSZ/XCZ comprimidos: en ese caso falla con un mensaje claro.
 */
public final class RupeeXImporter {

    public interface Progress {
        void on(String label, long done, long total);
    }

    public static final class ImportException extends Exception {
        public ImportException(String msg) { super(msg); }
    }

    /** Cancelacion pedida desde la UI (hilo de fondo lo revisa en cada paso). */
    public static volatile boolean cancelled = false;

    // Progreso global de extraccion: bytes escritos sobre el total del dump
    // (la UI muestra un solo porcentaje con tiempo estimado, sin nombres).
    private long extractTotal;
    private long extractDone;

    private static final int FS_ROMFS = 0;
    private static final int FS_PFS0 = 1;
    private static final int CT_PROGRAM = 0;
    private static final int CT_CONTROL = 2;

    // --------------------------------------------------------------- claves

    public static final class Keys {
        byte[] headerKey;
        final byte[][][] kaek = new byte[3][32][];
        final byte[][] titlekek = new byte[32][];
        final Map<String, byte[]> titleKeys = new HashMap<>();   // rights id (hex) -> clave

        public static Keys load(File prodKeys) throws ImportException {
            Keys ks = new Keys();
            byte[][] master = new byte[32][];
            byte[][] src = new byte[6][];
            try (BufferedReaderShim in = new BufferedReaderShim(prodKeys)) {
                String line;
                while ((line = in.readLine()) != null) {
                    int eq = line.indexOf('=');
                    if (eq < 0) continue;
                    String k = line.substring(0, eq).trim();
                    String v = line.substring(eq + 1).trim();
                    String[] areas = {"key_area_key_application_", "key_area_key_ocean_", "key_area_key_system_"};
                    if (k.equals("header_key")) {
                        byte[] b = hex(v, 64);
                        if (b != null) ks.headerKey = b;
                        continue;
                    }
                    boolean handled = false;
                    for (int i = 0; i < 3; i++) {
                        if (k.startsWith(areas[i]) && k.length() == areas[i].length() + 2) {
                            int g = parseGen(k.substring(areas[i].length()));
                            byte[] b = hex(v, 32);
                            if (g >= 0 && b != null) ks.kaek[i][g] = b;
                            handled = true;
                        }
                    }
                    if (handled) continue;
                    if (k.startsWith("titlekek_") && k.length() == 11) {
                        int g = parseGen(k.substring(9));
                        byte[] b = hex(v, 32);
                        if (g >= 0 && b != null) ks.titlekek[g] = b;
                    } else if (k.startsWith("master_key_") && k.length() == 13) {
                        int g = parseGen(k.substring(11));
                        byte[] b = hex(v, 32);
                        if (g >= 0 && b != null) master[g] = b;
                    } else {
                        String[] names = {"key_area_key_application_source", "key_area_key_ocean_source",
                                "key_area_key_system_source", "aes_kek_generation_source",
                                "aes_key_generation_source", "titlekek_source"};
                        for (int i = 0; i < 6; i++) {
                            if (k.equals(names[i])) {
                                byte[] b = hex(v, 32);
                                if (b != null) src[i] = b;
                            }
                        }
                    }
                }
            } catch (IOException e) {
                throw new ImportException("No se pudo leer prod.keys: " + e.getMessage());
            }
            if (ks.headerKey == null) {
                // Tipico: el usuario eligio el .zip de las claves en vez del
                // archivo prod.keys de texto que trae dentro.
                throw new ImportException("Ese archivo no es un prod.keys valido: no trae header_key.\n"
                        + "Elige el archivo prod.keys (texto), no el .zip que lo contiene.");
            }
            // Derivar lo que falte desde master_key, como hacen las herramientas publicas.
            for (int g = 0; g < 32; g++) {
                if (master[g] == null) continue;
                RupeeXAes m = new RupeeXAes(master[g]);
                if (ks.titlekek[g] == null && src[5] != null) ks.titlekek[g] = m.decryptBlock(src[5]);
                if (src[3] == null || src[4] == null) continue;
                RupeeXAes ka = new RupeeXAes(m.decryptBlock(src[3]));
                for (int i = 0; i < 3; i++) {
                    if (ks.kaek[i][g] != null || src[i] == null) continue;
                    RupeeXAes ksk = new RupeeXAes(ka.decryptBlock(src[i]));
                    ks.kaek[i][g] = ksk.decryptBlock(src[4]);
                }
            }
            // title.keys junto a prod.keys (rights id = clave)
            File dir = prodKeys.getParentFile();
            if (dir != null) {
                File tk = new File(dir, "title.keys");
                if (tk.isFile()) {
                    try (BufferedReaderShim in = new BufferedReaderShim(tk)) {
                        String line;
                        while ((line = in.readLine()) != null) {
                            int eq = line.indexOf('=');
                            if (eq < 0) continue;
                            byte[] rights = hex(line.substring(0, eq).trim(), 32);
                            byte[] key = hex(line.substring(eq + 1).trim(), 32);
                            if (rights != null && key != null) ks.titleKeys.put(hexOf(rights), key);
                        }
                    } catch (IOException ignored) {}
                }
            }
            if (ks.headerKey == null) throw new ImportException("prod.keys no trae header_key");
            if (ks.kaek[0][0] == null) throw new ImportException("prod.keys no trae key_area_key_application_00");
            return ks;
        }

        private static int parseGen(String s) {
            try { return Integer.parseInt(s, 16); } catch (NumberFormatException e) { return -1; }
        }
    }

    /** Lector de lineas minimo (evita depender de lectores con buffering distinto en Android). */
    private static final class BufferedReaderShim implements java.io.Closeable {
        private final InputStream in;
        BufferedReaderShim(File f) throws IOException { this.in = new BufferedInputStream(new FileInputStream(f)); }
        String readLine() throws IOException {
            StringBuilder sb = null;
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') break;
                if (c == '\r') continue;
                if (sb == null) sb = new StringBuilder();
                sb.append((char) c);
            }
            if (c < 0 && sb == null) return null;
            return sb == null ? "" : sb.toString();
        }
        @Override public void close() throws IOException { in.close(); }
    }

    // ------------------------------------------------------------ resultados

    public static final class Title {
        public String titleId = "";
        public String appId = "";
        public int kind;             // 0 base, 1 update, 2 dlc
        public long version;         // version del CNMT (0 si no se pudo leer)
        public String name = "";
        public String publisher = "";
        // Archivo del que sale este titulo (para agrupar base/update/DLC sueltos
        // en la misma carpeta y saber de donde extraer cada parte).
        public String filePath = "";
        public String fileName = "";
        // Marcado por la UI cuando el titulo ya esta DENTRO del pack creado
        // (leido de rupeex-pack.txt o de las carpetas updates//aoc/ del pack).
        public boolean inPack;
    }

    public static final class ExtractResult {
        public String titleId = "";
        public String name = "";
        public long version;
        public boolean baseDone;
        public boolean updateDone;
        public String warning = "";
        // DLC extraidos a <gameDir>/aoc/<indice>/ (lo que lee DM_AOC_DIR/<indice>/):
        // "0100...1001 (#1)" por cada uno; el juego corre sin el que fallo (aviso en warning).
        public int dlcCount;
        public final List<String> dlcTitles = new ArrayList<>();

        private void addWarning(String w) {
            warning = warning == null || warning.isEmpty() ? w : warning + "; " + w;
        }
    }

    private final Keys keys;

    public RupeeXImporter(Keys keys) { this.keys = keys; }

    // ------------------------------------------------------------- contenedor

    private static final class Entry {
        final String name; final long off; final long size;
        Entry(String n, long o, long s) { name = n; off = o; size = s; }
    }

    private static final class Container {
        RandomAccessFile raf;
        final List<Entry> entries = new ArrayList<>();
        final Map<String, byte[]> tickets = new HashMap<>();   // rights hex -> clave del ticket comun
    }

    private Container openContainer(File file) throws ImportException {
        Container c = new Container();
        try {
            c.raf = new RandomAccessFile(file, "r");
            long len = c.raf.length();
            if (len < 0x400) throw new ImportException(file.getName() + ": archivo demasiado chico");
            byte[] h = new byte[0x400];
            readAt(c.raf, h, 0);
            if (startsWith(h, 0, "PFS0")) {
                readFs0(c, 0, false);
            } else if (regionEquals(h, 0x100, "HEAD")) {
                long rootOff = u64(h, 0x130);
                List<Entry> root = new ArrayList<>();
                readFs0Into(c.raf, rootOff, true, root);
                Entry secure = null;
                for (Entry e : root) if (e.name.equals("secure")) secure = e;
                if (secure != null) {
                    readFs0(c, secure.off, true);
                } else {
                    for (Entry e : root) if (!e.name.equals("update")) readFs0(c, e.off, true);
                }
            } else if (isNcaFile(c.raf)) {
                c.entries.add(new Entry(file.getName(), 0, len));
            } else {
                throw new ImportException(file.getName() + ": no es NSP, XCI ni NCA (revisa tus prod.keys)");
            }
            loadTickets(c);
            return c;
        } catch (ImportException e) {
            closeQuietly(c);
            throw e;
        } catch (IOException e) {
            closeQuietly(c);
            throw new ImportException("No se pudo leer " + file.getName() + ": " + e.getMessage());
        }
    }

    private static void closeQuietly(Container c) {
        try { if (c.raf != null) c.raf.close(); } catch (IOException ignored) {}
    }

    private boolean isNcaFile(RandomAccessFile raf) throws IOException {
        if (keys.headerKey == null || raf.length() < 0x400) return false;
        byte[] hdr = new byte[0x400];
        raf.seek(0);
        raf.readFully(hdr);
        RupeeXAes.xtsDecrypt(new RupeeXAes(slice(keys.headerKey, 0, 16)),
                new RupeeXAes(slice(keys.headerKey, 16, 16)), 0, 0x200, hdr, 0, 0x400);
        return regionEquals(hdr, 0x200, "NCA3") || regionEquals(hdr, 0x200, "NCA2");
    }

    private void readFs0(Container c, long off, boolean hfs) throws IOException, ImportException {
        readFs0Into(c.raf, off, hfs, c.entries);
    }

    private void readFs0Into(RandomAccessFile raf, long off, boolean hfs, List<Entry> dest)
            throws IOException, ImportException {
        byte[] h = new byte[0x10];
        readAt(raf, h, 0, off, 0x10);
        if (!regionEquals(h, 0, hfs ? "HFS0" : "PFS0"))
            throw new ImportException("Sin cabecera " + (hfs ? "HFS0" : "PFS0") + " en el offset " + off);
        long n = u32(h, 4), ss = u32(h, 8);
        int es = hfs ? 0x40 : 0x18;
        if (n > 100000 || ss > (64L << 20)) throw new ImportException("Cabecera de contenedor invalida");
        byte[] tab = new byte[(int) (es * n + ss)];
        readAt(raf, tab, off + 0x10);
        long data = off + 0x10 + es * n + ss;
        for (long i = 0; i < n; i++) {
            byte[] e = slice(tab, (int) (es * i), es);
            long nameOff = u32(e, 0x10);
            if (nameOff >= ss) throw new ImportException("Nombre de entrada fuera de rango en el contenedor");
            String name = readCString(tab, (int) (es * n + nameOff), (int) ss - (int) nameOff);
            dest.add(new Entry(name, data + u64(e, 0), u64(e, 8)));
        }
    }

    private void loadTickets(Container c) throws IOException {
        int[][] bodyBySig = {{0x10000, 0x240}, {0x10004, 0x140}, {0x10005, 0x80},
                {0x10001, 0x140}, {0x10002, 0x80}, {0x10003, 0x60}};
        for (Entry e : c.entries) {
            if (!e.name.toLowerCase(Locale.ROOT).endsWith(".tik") || e.size < 0x2C0 || e.size > 0x4000) continue;
            byte[] t = new byte[(int) e.size];
            readAt(c.raf, t, e.off);
            int sig = (int) u32(t, 0);
            int body = 0x140;
            for (int[] p : bodyBySig) if (sig == p[0]) body = p[1];
            if (body + 0x170 <= e.size && t[body + 0x141] == 0) {
                byte[] key = slice(t, body + 0x40, 16);
                byte[] rights = slice(t, body + 0x160, 16);
                c.tickets.put(hexOf(rights), key);
            }
        }
    }

    // ------------------------------------------------------------------- NCA

    private static final class Section {
        int index;
        long off;          // desplazamiento dentro del NCA (sectores * 0x200)
        long size;
        int fsType;
        int cryptType;     // 1 ninguno, 3 CTR, 4 BKTR parche
        byte[] ctr8 = new byte[8];
        long dataOff;      // nivel de datos (ExeFS/RomFS) dentro de la seccion
        boolean sparse;
        boolean compressed;
        long sparsePhysBase;   // desplazamiento fisico (en el NCA) de los datos sparse
        Reloc[] sparseRelocs;  // null si la seccion no es sparse; vacio = sin datos
        long ctrLow32;         // u32 en fh+0x140 (centinela de la tabla de subsecciones BKTR)
        // Compresion (CompressionInfo @fh+0x178), cargada en el primer uso
        boolean compHdrOk;
        long compToff, compTsize, compCnt;
        CompTable comp;
        // Parche BKTR (seccion de actualizacion, cryptType 4), campos @fh+0x100
        boolean patchHdrOk;
        long patchRoff, patchRsize, patchSoff, patchSsize;
        Reloc[] patchRelocs;
        Subsec[] patchSubs;
        Nca patchBase;
        Section patchBaseSec;
    }

    /** Subseccion de un parche BKTR: desde off, los datos propios usan este contador. */
    private static final class Subsec {
        long off;
        long end;
        long ctrVal;
    }

    /** Entrada de la tabla de compresion: rango virtual -> fisico, tipo 0/1/3. */
    private static final class CompEntry {
        long virt;
        long phys;
        long end;
        int type;
        long psize;
    }

    /** Tabla de compresion ya cargada, con la ultima entrada LZ4 decodificada. */
    private static final class CompTable {
        CompEntry[] entries;
        long total;
        int cachedIdx = -1;
        byte[] cachedOut;
    }

    /** Entrada de la tabla de reubicaciones sparse: rango virtual -> fisico en el NCA. */
    private static final class Reloc {
        long virt;
        long phys;
        long end;
        long patch;   // indice de almacenamiento: 0 = datos del cuerpo, 1 = ceros
    }

    private static final class Nca {
        RandomAccessFile raf;
        Entry entry;
        long baseOff;
        long size;
        int contentType;
        long titleId;
        boolean keyOk;
        String keyWhy = "";
        RupeeXAes aesKey;
        final Section[] sections = new Section[4];

        Section findSection(int fsType) {
            for (Section s : sections) {
                if (s == null || s.fsType != fsType) continue;
                // Una seccion sparse sin entradas no tiene datos: cuenta como ausente.
                if (s.sparse && (s.sparseRelocs == null || s.sparseRelocs.length == 0)) continue;
                return s;
            }
            return null;
        }

        /**
         * Lectura logıca de la seccion: la capa de compresion (si la hay) va
         * sobre la capa cruda; antes de dataOff estan las capas hash, en crudo.
         */
        void readSection(Section s, long logicalOff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            if (len == 0) return;
            if (logicalOff < 0)
                throw new ImportException(entry.name + ": lectura fuera de la seccion " + s.index);
            if (s.compressed) {
                ensureComp(s);
                if (logicalOff < s.dataOff) {
                    int k = (int) Math.min((long) len, s.dataOff - logicalOff);
                    readRaw(s, logicalOff, buf, bufOff, k);
                    if (k < len) compRead(s, logicalOff + k - s.dataOff, buf, bufOff + k, len - k);
                } else {
                    compRead(s, logicalOff - s.dataOff, buf, bufOff, len);
                }
                return;
            }
            readRaw(s, logicalOff, buf, bufOff, len);
        }

        /** Capa cruda: parche BKTR si la seccion es de actualizacion, si no lectura plana. */
        void readRaw(Section s, long logicalOff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            if (s.cryptType == 4) {
                readPatch(s, logicalOff, buf, bufOff, len);
                return;
            }
            readPlain(s, logicalOff, buf, bufOff, len);
        }

        /** Bytes tal cual estan en la seccion (CTR o sin cifrar), sin parche ni compresion. */
        void readPlain(Section s, long logicalOff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            if (logicalOff > s.size || len > s.size - logicalOff)
                throw new ImportException(entry.name + ": lectura fuera de la seccion " + s.index);
            if (s.sparse) {
                readSparse(s, logicalOff, buf, bufOff, len);
                return;
            }
            if (s.cryptType == 1) {
                readAt(raf, buf, bufOff, baseOff + s.off + logicalOff, len);
            } else if (s.cryptType == 3 || s.cryptType == 4) {
                if (!keyOk) throw new ImportException(entry.name + ": " + keyWhy);
                readAt(raf, buf, bufOff, baseOff + s.off + logicalOff, len);
                aesKey.ctrCrypt(s.ctr8, s.off + logicalOff, buf, bufOff, len);
            } else {
                throw new ImportException(entry.name + ": cifrado de seccion " + s.cryptType
                        + " no soportado por el importador RupeeX");
            }
        }

        byte[] readPlainWhole(Section s, long logicalOff, int len) throws IOException, ImportException {
            byte[] b = new byte[len];
            readPlain(s, logicalOff, b, 0, len);
            return b;
        }

        byte[] readSectionWhole(Section s, long logicalOff, int len) throws IOException, ImportException {
            byte[] b = new byte[len];
            readSection(s, logicalOff, b, 0, len);
            return b;
        }

        /** Ultima entrada de reubicacion con virt <= v (o null si v va antes de la primera). */
        private Reloc findReloc(Reloc[] rs, long v) {
            int lo = 0, hi = rs.length;
            while (lo < hi) {
                int m = (lo + hi) >>> 1;
                if (rs[m].virt <= v) lo = m + 1; else hi = m;
            }
            return lo > 0 ? rs[lo - 1] : null;
        }

        /**
         * Lectura de una seccion sparse: cada rango virtual sale de su posicion
         * fisica en el cuerpo (descifrado con el contador de su posicion
         * virtual, que comparte la alineacion de 16 bytes) o es ceros si su
         * entrada es de almacenamiento 1 (lo aporta la actualizacion).
         */
        void readSparse(Section s, long logicalOff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            Reloc[] rs = s.sparseRelocs;
            if (rs == null || rs.length == 0) {
                Arrays.fill(buf, bufOff, bufOff + len, (byte) 0);
                return;
            }
            long off = logicalOff;
            int pos = bufOff, remaining = len;
            while (remaining > 0) {
                Reloc r = findReloc(rs, off);
                if (r == null || off >= r.end)
                    throw new ImportException(entry.name + ": desplazamiento " + off
                            + " fuera de la tabla sparse de la seccion " + s.index);
                int k = (int) Math.min((long) remaining, r.end - off);
                if (r.patch != 0) {
                    Arrays.fill(buf, pos, pos + k, (byte) 0);
                } else {
                    long abs = s.sparsePhysBase + r.phys + (off - r.virt);   // posicion en el NCA
                    long cabs = s.off + off;                                  // posicion del contador
                    if (s.cryptType == 1) {
                        readAt(raf, buf, pos, baseOff + abs, k);
                    } else if (s.cryptType == 3) {
                        if (!keyOk) throw new ImportException(entry.name + ": " + keyWhy);
                        if (((abs ^ cabs) & 15) != 0)
                            throw new ImportException(entry.name + ": datos sparse en " + abs
                                    + " con el contador de " + cabs + ": alineacion incorrecta");
                        readAt(raf, buf, pos, baseOff + abs, k);
                        aesKey.ctrCrypt(s.ctr8, cabs, buf, pos, k);
                    } else {
                        throw new ImportException(entry.name + ": seccion sparse " + s.index
                                + " usa cifrado " + s.cryptType + " (no soportado)");
                    }
                }
                pos += k; off += k; remaining -= k;
            }
        }

        /**
         * Carga la tabla sparse (SparseInfo @fh+0x148: desplazamiento y tamano
         * de la tabla desde physical_offset, cabecera BucketTree "BKTR" con el
         * numero de entradas, physical_offset @0x168 y generacion u16 @0x170).
         * La tabla va cifrada en CTR con el contador de la seccion en su mitad
         * de generacion (generacion << 16 en los bytes 4..7 de la plantilla),
         * en su propia posicion fisica del cuerpo.
         */
        void loadSparse(Section s, byte[] hdr, int fh) throws IOException, ImportException {
            long toff = u64(hdr, fh + 0x148);
            long tsize = u64(hdr, fh + 0x150);
            long cnt = u32(hdr, fh + 0x160);
            long pbase = u64(hdr, fh + 0x168);
            int gen = (hdr[fh + 0x170] & 0xFF) | ((hdr[fh + 0x171] & 0xFF) << 8);
            if (!regionEquals(hdr, fh + 0x158, "BKTR") || u32(hdr, fh + 0x15C) != 1)
                throw new ImportException(entry.name + ": seccion " + s.index + ": cabecera de tabla sparse invalida");
            s.sparsePhysBase = pbase;
            if (cnt == 0) {
                s.sparseRelocs = new Reloc[0];
                return;
            }
            if (!keyOk && s.cryptType != 1)
                throw new ImportException(entry.name + ": " + keyWhy);
            if (tsize < 0x8000 || tsize > (256L << 20) || toff < 0 || pbase < 0
                    || pbase + toff + tsize > size || pbase + toff + tsize < 0)
                throw new ImportException(entry.name + ": seccion " + s.index + ": tabla sparse fuera del NCA");
            byte[] tb = new byte[(int) tsize];
            long tableAbs = pbase + toff;
            readAt(raf, tb, 0, baseOff + tableAbs, (int) tsize);
            if (s.cryptType != 1) {
                byte[] tmpl = s.ctr8.clone();
                long g = ((long) gen) << 16;
                for (int j = 0; j < 4; j++) { tmpl[7 - j] = (byte) g; g >>>= 8; }
                aesKey.ctrCrypt(tmpl, tableAbs, tb, 0, tb.length);
            }
            long nb = u32(tb, 4);
            long total = u64(tb, 8);
            if (nb == 0 || 0x4000L * (nb + 1) > tsize)
                throw new ImportException(entry.name + ": seccion " + s.index
                        + ": tabla sparse invalida (" + nb + " grupos; clave o contador incorrectos?)");
            List<Reloc> list = new ArrayList<>();
            for (long i = 0; i < nb; i++) {
                int bk = (int) (0x4000L * (i + 1));
                long ne = u32(tb, bk + 4);
                long vend = u64(tb, bk + 8);
                if (ne > 0x3FF0 / 0x14)
                    throw new ImportException(entry.name + ": seccion " + s.index + ": grupo sparse " + i + " invalido");
                for (long j = 0; j < ne; j++) {
                    int e = bk + 0x10 + (int) (0x14 * j);
                    Reloc r = new Reloc();
                    r.virt = u64(tb, e);
                    r.phys = u64(tb, e + 8);
                    r.patch = u32(tb, e + 16);
                    r.end = (j + 1 < ne) ? u64(tb, e + 0x14) : vend;
                    list.add(r);
                }
            }
            if (list.size() != cnt)
                throw new ImportException(entry.name + ": seccion " + s.index + ": la tabla sparse tiene "
                        + list.size() + " entradas y la cabecera " + cnt);
            Reloc[] rs = list.toArray(new Reloc[0]);
            Arrays.sort(rs, Comparator.comparingLong(r -> r.virt));
            for (int i = 0; i + 1 < rs.length; i++)
                if (rs[i].end > rs[i + 1].virt) rs[i].end = rs[i + 1].virt;
            if (rs.length > 0) rs[rs.length - 1].end = total;
            for (int i = 0; i < rs.length; i++)
                if (rs[i].patch > 1)
                    throw new ImportException(entry.name + ": seccion " + s.index + ": entrada sparse " + i
                            + " con almacenamiento " + rs[i].patch);
            s.sparseRelocs = rs;
        }

        // ---------------------------------------------------------- parche BKTR

        /** Tabla de reubicaciones en grupos de 0x4000 (cabecera: grupos @4, fin virtual @8; entradas 0x14). */
        private Reloc[] parseBucketRelocs(byte[] tb, String que) throws ImportException {
            long nb = u32(tb, 4);
            long total = u64(tb, 8);
            if (nb == 0 || 0x4000L * (nb + 1) > tb.length)
                throw new ImportException(entry.name + ": tabla de " + que + " invalida (" + nb + " grupos)");
            List<Reloc> list = new ArrayList<>();
            for (long i = 0; i < nb; i++) {
                int bk = (int) (0x4000L * (i + 1));
                long ne = u32(tb, bk + 4);
                long vend = u64(tb, bk + 8);
                if (ne > 0x3FF0 / 0x14)
                    throw new ImportException(entry.name + ": grupo de " + que + " " + i + " invalido");
                for (long j = 0; j < ne; j++) {
                    int e = bk + 0x10 + (int) (0x14 * j);
                    Reloc r = new Reloc();
                    r.virt = u64(tb, e);
                    r.phys = u64(tb, e + 8);
                    r.patch = u32(tb, e + 16);
                    r.end = (j + 1 < ne) ? u64(tb, e + 0x14) : vend;
                    list.add(r);
                }
            }
            Reloc[] rs = list.toArray(new Reloc[0]);
            Arrays.sort(rs, Comparator.comparingLong(r -> r.virt));
            for (int i = 0; i + 1 < rs.length; i++)
                if (rs[i].end > rs[i + 1].virt) rs[i].end = rs[i + 1].virt;
            if (rs.length > 0) rs[rs.length - 1].end = total;
            return rs;
        }

        private Subsec findSub(Subsec[] ss, long p) {
            int lo = 0, hi = ss.length;
            while (lo < hi) {
                int m = (lo + hi) >>> 1;
                if (ss[m].off <= p) lo = m + 1; else hi = m;
            }
            return lo > 0 ? ss[lo - 1] : null;
        }

        /**
         * Enlaza esta seccion parcheada (cryptType 4) con la seccion base de su
         * programa: carga la tabla de reubicaciones y la de subsecciones (cada
         * subseccion propia usa su valor de contador en los bytes 4..7).
         */
        void setPatchBase(Section s, Nca base, Section baseSec) throws IOException, ImportException {
            if (s.cryptType != 4)
                throw new ImportException(entry.name + ": la seccion " + s.index + " no es un parche BKTR");
            if (!s.patchHdrOk)
                throw new ImportException(entry.name + ": la seccion " + s.index + " no trae cabeceras BKTR");
            long roff = s.patchRoff, rsize = s.patchRsize, soff = s.patchSoff, ssize = s.patchSsize;
            if (rsize < 0x4000 || rsize > (256L << 20) || ssize < 0x4000 || ssize > (256L << 20)
                    || roff < 0 || roff + rsize != soff || soff + ssize > s.size)
                throw new ImportException(entry.name + ": tablas BKTR de la seccion " + s.index + " fuera de la seccion");
            byte[] rb = readPlainWhole(s, roff, (int) rsize);
            byte[] sb = readPlainWhole(s, soff, (int) ssize);
            Reloc[] rs = parseBucketRelocs(rb, "relocalizacion BKTR");
            long nb = u32(sb, 4);
            long dataEnd = u64(sb, 8);
            if (nb == 0 || 0x4000L * (nb + 1) > ssize)
                throw new ImportException(entry.name + ": bloque de subsecciones BKTR invalido");
            if (dataEnd != roff && dataEnd != soff)
                throw new ImportException(entry.name + ": el bloque de subsecciones no coincide con las tablas BKTR");
            List<Subsec> subs = new ArrayList<>();
            for (long i = 0; i < nb; i++) {
                int bk = (int) (0x4000L * (i + 1));
                long ne = u32(sb, bk + 4);
                if (ne > 0x3FF)
                    throw new ImportException(entry.name + ": grupo de subsecciones BKTR " + i + " invalido");
                for (long j = 0; j < ne; j++) {
                    int e = bk + 0x10 + (int) (0x10 * j);
                    Subsec x = new Subsec();
                    x.off = u64(sb, e);
                    x.ctrVal = u32(sb, e + 0xC);
                    subs.add(x);
                }
            }
            Subsec sentinel = new Subsec();
            sentinel.off = dataEnd;
            sentinel.ctrVal = s.ctrLow32;
            sentinel.end = s.size;
            subs.add(sentinel);
            Subsec[] arr = subs.toArray(new Subsec[0]);
            Arrays.sort(arr, Comparator.comparingLong(x -> x.off));
            for (int i = 0; i + 1 < arr.length; i++) arr[i].end = arr[i + 1].off;
            s.patchRelocs = rs;
            s.patchSubs = arr;
            s.patchBase = base;
            s.patchBaseSec = baseSec;
        }

        /** Lectura de una seccion parcheada: rangos de la base o datos propios con su contador. */
        void readPatch(Section s, long logicalOff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            if (s.patchRelocs == null || s.patchBase == null)
                throw new ImportException(entry.name + ": la seccion parcheada " + s.index
                        + " no tiene base (hace falta el programa base en el mismo archivo)");
            long off = logicalOff;
            int pos = bufOff, remaining = len;
            while (remaining > 0) {
                Reloc r = findReloc(s.patchRelocs, off);
                if (r == null || off >= r.end)
                    throw new ImportException(entry.name + ": desplazamiento " + off
                            + " fuera de la tabla de parche de la seccion " + s.index);
                int k = (int) Math.min((long) remaining, r.end - off);
                long phys = r.phys + (off - r.virt);
                if (r.patch == 0) {
                    // Bytes crudos de la base (su capa cruda, bajo su compresion si la tuviera).
                    s.patchBase.readRaw(s.patchBaseSec, phys, buf, pos, k);
                } else {
                    if (!keyOk) throw new ImportException(entry.name + ": " + keyWhy);
                    int done = 0;
                    while (done < k) {
                        Subsec x = findSub(s.patchSubs, phys + done);
                        if (x == null || phys + done >= x.end)
                            throw new ImportException(entry.name + ": desplazamiento " + (phys + done)
                                    + " fuera de la tabla de subsecciones");
                        int m = (int) Math.min((long) (k - done), x.end - (phys + done));
                        byte[] tmpl = s.ctr8.clone();
                        long cv = x.ctrVal;
                        for (int j = 0; j < 4; j++) { tmpl[7 - j] = (byte) cv; cv >>>= 8; }
                        long abs = s.off + phys + done;
                        readAt(raf, buf, pos + done, baseOff + abs, m);
                        aesKey.ctrCrypt(tmpl, abs, buf, pos + done, m);
                        done += m;
                    }
                }
                pos += k; off += k; remaining -= k;
            }
        }

        // ---------------------------------------------------------- compresion

        private int findComp(CompEntry[] es, long v) {
            int lo = 0, hi = es.length;
            while (lo < hi) {
                int m = (lo + hi) >>> 1;
                if (es[m].virt <= v) lo = m + 1; else hi = m;
            }
            return lo - 1;
        }

        /** Carga la tabla de compresion (desde dataOff) la primera vez que se lee la seccion. */
        void ensureComp(Section s) throws IOException, ImportException {
            if (s.comp != null) return;
            if (!s.compHdrOk)
                throw new ImportException(entry.name + ": seccion " + s.index + ": cabecera de compresion invalida");
            long toff = s.compToff, tsize = s.compTsize, cnt = s.compCnt;
            long per = (0x4000 - 0x10) / 0x18;
            long sets = cnt > 0 ? (cnt + per - 1) / per : 0;
            if (cnt <= 0 || sets > (0x4000 - 0x10) / 8)
                throw new ImportException(entry.name + ": seccion " + s.index + ": " + cnt + " entradas de compresion no soportadas");
            long need = 0x4000L * (1 + sets);
            if (tsize < need || tsize > (256L << 20) || toff < 0)
                throw new ImportException(entry.name + ": seccion " + s.index + ": tabla de compresion fuera de la seccion");
            byte[] tb = new byte[(int) need];
            readRaw(s, s.dataOff + toff, tb, 0, tb.length);
            if (u32(tb, 4) != sets)
                throw new ImportException(entry.name + ": seccion " + s.index + ": la tabla de compresion trae "
                        + u32(tb, 4) + " grupos y se esperaban " + sets);
            CompTable c = new CompTable();
            c.total = u64(tb, 8);
            c.entries = new CompEntry[(int) cnt];
            int n = 0;
            for (long i = 0; i < sets; i++) {
                int bk = (int) (0x4000L * (i + 1));
                long ne = u32(tb, bk + 4);
                long vend = u64(tb, bk + 8);
                long expect = (i + 1 < sets) ? per : cnt - per * i;
                if (ne != expect)
                    throw new ImportException(entry.name + ": seccion " + s.index + ": grupo de compresion " + i + " invalido");
                for (long j = 0; j < ne; j++) {
                    int e = bk + 0x10 + (int) (0x18 * j);
                    CompEntry x = new CompEntry();
                    x.virt = u64(tb, e);
                    x.phys = u64(tb, e + 8);
                    x.type = tb[e + 0x10] & 0xFF;
                    x.psize = u32(tb, e + 0x14);
                    x.end = (j + 1 < ne) ? u64(tb, e + 0x18) : vend;
                    c.entries[n++] = x;
                }
            }
            Arrays.sort(c.entries, Comparator.comparingLong(x -> x.virt));
            for (int i = 0; i < c.entries.length; i++) {
                CompEntry x = c.entries[i];
                x.end = (i + 1 < c.entries.length) ? c.entries[i + 1].virt : c.total;
                long vs = x.end - x.virt;
                boolean bad = x.end <= x.virt || (i == 0 && x.virt != 0);
                if (x.type == 0) bad |= x.phys > toff || vs > toff - x.phys;
                else if (x.type == 3) bad |= vs > (64L << 20) || x.phys > toff || x.psize > toff - x.phys
                        || x.psize > vs + vs / 255 + 16;
                else if (x.type != 1) bad = true;
                if (bad)
                    throw new ImportException(entry.name + ": seccion " + s.index + ": entrada de compresion " + i
                            + " invalida (virtual " + x.virt + ".." + x.end + ", fisico " + x.phys + "+" + x.psize
                            + ", tipo " + x.type + ")");
            }
            s.comp = c;
        }

        /** Lectura descomprimida: ceros, tal cual, o bloque LZ4 entero (con cache de la ultima entrada). */
        void compRead(Section s, long voff, byte[] buf, int bufOff, int len)
                throws IOException, ImportException {
            CompTable c = s.comp;
            if (voff > c.total || len > c.total - voff)
                throw new ImportException(entry.name + ": lectura mas alla de la seccion descomprimida " + s.index);
            long cur = voff;
            int pos = bufOff, remaining = len;
            while (remaining > 0) {
                int idx = findComp(c.entries, cur);
                if (idx < 0)
                    throw new ImportException(entry.name + ": desplazamiento " + cur + " fuera de la tabla de compresion");
                CompEntry e = c.entries[idx];
                if (cur >= e.end)
                    throw new ImportException(entry.name + ": desplazamiento " + cur + " fuera de la tabla de compresion");
                int k = (int) Math.min((long) remaining, e.end - cur);
                int at = (int) (cur - e.virt);
                if (e.type == 1) {
                    Arrays.fill(buf, pos, pos + k, (byte) 0);
                } else if (e.type == 0) {
                    readRaw(s, s.dataOff + e.phys + at, buf, pos, k);
                } else if (e.type == 3) {
                    int vs = (int) (e.end - e.virt);
                    if (c.cachedIdx != idx || c.cachedOut == null || c.cachedOut.length != vs) {
                        byte[] in = new byte[(int) e.psize];
                        readRaw(s, s.dataOff + e.phys, in, 0, in.length);
                        byte[] out = new byte[vs];
                        int got = lz4Block(in, 0, in.length, out, 0, vs);
                        if (got < 0)
                            throw new ImportException(entry.name + ": seccion " + s.index
                                    + ": bloque LZ4 en " + e.phys + " no se pudo descomprimir");
                        c.cachedIdx = idx;
                        c.cachedOut = out;
                    }
                    System.arraycopy(c.cachedOut, at, buf, pos, k);
                } else {
                    throw new ImportException(entry.name + ": entrada de compresion tipo " + e.type + " no soportada");
                }
                pos += k; cur += k; remaining -= k;
            }
        }

        /** Descompresion de un bloque LZ4 (formato de bloque estandar). -1 si el bloque es invalido. */
        static int lz4Block(byte[] in, int inOff, int inLen, byte[] out, int outOff, int outLen) {
            int ip = inOff, iEnd = inOff + inLen, op = outOff, oEnd = outOff + outLen;
            while (ip < iEnd) {
                int token = in[ip++] & 0xFF;
                int lit = token >> 4;
                if (lit == 15) {
                    int b;
                    do {
                        if (ip >= iEnd) return -1;
                        b = in[ip++] & 0xFF;
                        lit += b;
                    } while (b == 255);
                }
                if (ip + lit > iEnd || op + lit > oEnd) return -1;
                System.arraycopy(in, ip, out, op, lit);
                ip += lit;
                op += lit;
                if (ip >= iEnd) break;
                if (ip + 2 > iEnd) return -1;
                int off = (in[ip] & 0xFF) | ((in[ip + 1] & 0xFF) << 8);
                ip += 2;
                if (off == 0 || off > op - outOff) return -1;
                int mlen = token & 0xF;
                if (mlen == 15) {
                    int b;
                    do {
                        if (ip >= iEnd) return -1;
                        b = in[ip++] & 0xFF;
                        mlen += b;
                    } while (b == 255);
                }
                mlen += 4;
                if (op + mlen > oEnd) return -1;
                int mp = op - off;
                for (int i = 0; i < mlen; i++) out[op++] = out[mp++];
            }
            return op - outOff;
        }
    }

    private Nca openNca(Container c, Entry e) throws ImportException {
        Nca n = new Nca();
        n.raf = c.raf;
        n.entry = e;
        n.baseOff = e.off;
        n.size = e.size;
        try {
            if (n.size < 0xC00) throw new ImportException(e.name + ": NCA demasiado chico");
            byte[] hdr = new byte[0xC00];
            readAt(c.raf, hdr, 0, e.off, 0xC00);
            RupeeXAes k1 = new RupeeXAes(slice(keys.headerKey, 0, 16));
            byte[] hk2 = slice(keys.headerKey, 16, 16);
            RupeeXAes k2 = new RupeeXAes(hk2);
            RupeeXAes.xtsDecrypt(k1, k2, 0, 0x200, hdr, 0, 0x400);
            boolean nca3 = regionEquals(hdr, 0x200, "NCA3");
            if (nca3) {
                RupeeXAes.xtsDecrypt(k1, k2, 2, 0x200, hdr, 0x400, 0x800);
            } else if (regionEquals(hdr, 0x200, "NCA2")) {
                for (int i = 0; i < 4; i++) RupeeXAes.xtsDecrypt(k1, k2, 0, 0x200, hdr, 0x400 + 0x200 * i, 0x200);
            } else {
                throw new ImportException(e.name + ": no es un NCA (header_key incorrecta?)");
            }
            n.contentType = hdr[0x205] & 0xFF;
            n.titleId = u64(hdr, 0x210);
            int kg = hdr[0x206] & 0xFF;
            int kg2 = hdr[0x220] & 0xFF;
            if (kg2 > kg) kg = kg2;
            if (kg > 0) kg--;
            int kaekIdx = hdr[0x207] & 0xFF;
            byte[] rights = slice(hdr, 0x230, 16);
            boolean hasRights = false;
            for (byte b : rights) if (b != 0) { hasRights = true; break; }
            if (kg >= 32 || kaekIdx > 2) {
                n.keyWhy = "generacion de clave " + kg + " / indice " + kaekIdx + " fuera de rango";
            } else if (hasRights) {
                byte[] tk = c.tickets.get(hexOf(rights));
                if (tk == null) tk = keys.titleKeys.get(hexOf(rights));
                if (tk == null) {
                    n.keyWhy = "sin ticket para este contenido (no esta en el archivo ni en title.keys)";
                } else if (keys.titlekek[kg] == null) {
                    n.keyWhy = "prod.keys no trae titlekek_" + String.format(Locale.ROOT, "%02x", kg);
                } else {
                    byte[] sectionKey = new RupeeXAes(keys.titlekek[kg]).decryptBlock(tk);
                    n.aesKey = new RupeeXAes(sectionKey);
                    n.keyOk = true;
                }
            } else {
                byte[] kaekKey = keys.kaek[kaekIdx][kg];
                if (kaekKey == null) {
                    String[] names = {"application", "ocean", "system"};
                    n.keyWhy = "prod.keys no trae key_area_key_" + names[kaekIdx] + "_"
                            + String.format(Locale.ROOT, "%02x", kg);
                } else {
                    byte[] area = new RupeeXAes(kaekKey).ecbCrypt(slice(hdr, 0x300, 0x40), false);
                    n.aesKey = new RupeeXAes(slice(area, 0x20, 16));
                    n.keyOk = true;
                }
            }
            for (int i = 0; i < 4; i++) {
                int te = 0x240 + 0x10 * i;
                long ms = u32(hdr, te), me = u32(hdr, te + 4);
                if (me == 0) continue;
                Section s = new Section();
                s.index = i;
                s.off = ms * 0x200L;
                s.size = (me - ms) * 0x200L;
                int fh = 0x400 + 0x200 * i;
                s.fsType = hdr[fh + 2] & 0xFF;
                s.cryptType = hdr[fh + 4] & 0xFF;
                for (int j = 0; j < 8; j++) s.ctr8[j] = hdr[fh + 0x140 + 7 - j];
                s.ctrLow32 = u32(hdr, fh + 0x140);
                for (int j = 0x148; j < 0x178; j++) if (hdr[fh + j] != 0) { s.sparse = true; break; }
                for (int j = 0x178; j < 0x1A0; j++) if (hdr[fh + j] != 0) { s.compressed = true; break; }
                s.compToff = u64(hdr, fh + 0x178);
                s.compTsize = u64(hdr, fh + 0x180);
                s.compCnt = u32(hdr, fh + 0x190);
                s.compHdrOk = regionEquals(hdr, fh + 0x188, "BKTR") && u32(hdr, fh + 0x18C) == 1;
                s.patchRoff = u64(hdr, fh + 0x100);
                s.patchRsize = u64(hdr, fh + 0x108);
                s.patchSoff = u64(hdr, fh + 0x120);
                s.patchSsize = u64(hdr, fh + 0x128);
                s.patchHdrOk = regionEquals(hdr, fh + 0x110, "BKTR") && regionEquals(hdr, fh + 0x130, "BKTR");
                if (s.fsType == FS_PFS0) s.dataOff = u64(hdr, fh + 0x40);
                else if (s.fsType == FS_ROMFS) s.dataOff = u64(hdr, fh + 0x90);
                if (s.sparse) n.loadSparse(s, hdr, fh);
                n.sections[i] = s;
            }
            return n;
        } catch (IOException ioe) {
            throw new ImportException(e.name + ": error de lectura (" + ioe.getMessage() + ")");
        }
    }

    // ----------------------------------------------------------------- arboles

    private static final class Node {
        String name = "";
        boolean dir;
        Nca nca;
        Section sec;
        long logicalOff;
        long size;
        final List<Node> kids = new ArrayList<>();
    }

    private Node pfs0Tree(Nca n, Section s) throws ImportException {
        try {
            byte[] h = n.readSectionWhole(s, s.dataOff, 0x10);
            if (!regionEquals(h, 0, "PFS0")) throw new ImportException(n.entry.name + ": la seccion ExeFS no es PFS0 (clave incorrecta?)");
            long cnt = u32(h, 4), ss = u32(h, 8);
            if (cnt > 10000 || ss > (16L << 20)) throw new ImportException(n.entry.name + ": cabecera PFS0 invalida");
            byte[] tab = n.readSectionWhole(s, s.dataOff + 0x10, (int) (0x18 * cnt + ss));
            long data = s.dataOff + 0x10 + 0x18 * cnt + ss;
            Node root = new Node();
            root.dir = true;
            for (long i = 0; i < cnt; i++) {
                byte[] e = slice(tab, (int) (0x18 * i), 0x18);
                long no = u32(e, 0x10);
                if (no >= ss) throw new ImportException(n.entry.name + ": nombre PFS0 fuera de rango");
                Node f = new Node();
                f.name = readCString(tab, (int) (0x18 * cnt + no), (int) ss - (int) no);
                f.nca = n; f.sec = s;
                f.logicalOff = data + u64(e, 0);
                f.size = u64(e, 8);
                root.kids.add(f);
            }
            return root;
        } catch (IOException ioe) {
            throw new ImportException(n.entry.name + ": error leyendo ExeFS (" + ioe.getMessage() + ")");
        }
    }

    private Node romfsTree(Nca n, Section s) throws ImportException {
        try {
            byte[] h = n.readSectionWhole(s, s.dataOff, 0x50);
            if (u64(h, 0) != 0x50) throw new ImportException(n.entry.name + ": la seccion RomFS no tiene cabecera RomFS (clave incorrecta?)");
            long dmo = u64(h, 0x18), dms = u64(h, 0x20);
            long fmo = u64(h, 0x38), fms = u64(h, 0x40);
            long dataBase = s.dataOff + u64(h, 0x48);
            if (dms > (512L << 20) || fms > (512L << 20)) throw new ImportException(n.entry.name + ": tablas RomFS demasiado grandes");
            byte[] dm = n.readSectionWhole(s, s.dataOff + dmo, (int) dms);
            byte[] fm = n.readSectionWhole(s, s.dataOff + fmo, (int) fms);
            Node root = new Node();
            root.dir = true;
            int[] budget = {(int) (dms / 0x18) + 1, (int) (fms / 0x20) + 1};
            romfsWalk(n, s, dm, fm, dataBase, root, 0, 0, budget);
            return root;
        } catch (IOException ioe) {
            throw new ImportException(n.entry.name + ": error leyendo RomFS (" + ioe.getMessage() + ")");
        }
    }

    private void romfsWalk(Nca n, Section s, byte[] dm, byte[] fm, long dataBase,
                           Node dir, int d, int depth, int[] budget) throws ImportException {
        if (depth > 64) throw new ImportException("RomFS demasiado profundo");
        if ((long) d + 0x18 > dm.length) throw new ImportException("RomFS: entrada de directorio fuera de rango");
        long child = u32(dm, d + 8), file = u32(dm, d + 12);
        while (file != 0xFFFFFFFFL) {
            if (file + 0x20 > fm.length) throw new ImportException("RomFS: entrada de archivo fuera de rango");
            if (--budget[1] < 0) throw new ImportException("RomFS: demasiados archivos");
            long nl = u32(fm, (int) file + 0x1C);
            if (file + 0x20 + nl > fm.length) throw new ImportException("RomFS: nombre de archivo fuera de rango");
            Node f = new Node();
            f.name = new String(fm, (int) file + 0x20, (int) nl, StandardCharsets.UTF_8);
            f.nca = n; f.sec = s;
            f.logicalOff = dataBase + u64(fm, (int) file + 8);
            f.size = u64(fm, (int) file + 16);
            dir.kids.add(f);
            file = u32(fm, (int) file + 4);
        }
        while (child != 0xFFFFFFFFL) {
            if (child + 0x18 > dm.length) throw new ImportException("RomFS: entrada de directorio fuera de rango");
            if (--budget[0] < 0) throw new ImportException("RomFS: demasiados directorios");
            long nl = u32(dm, (int) child + 0x14);
            if (child + 0x18 + nl > dm.length) throw new ImportException("RomFS: nombre de directorio fuera de rango");
            Node k = new Node();
            k.dir = true;
            k.name = new String(dm, (int) child + 0x18, (int) nl, StandardCharsets.UTF_8);
            dir.kids.add(k);
            romfsWalk(n, s, dm, fm, dataBase, k, (int) child, depth + 1, budget);
            child = u32(dm, (int) child + 4);
        }
    }

    /** Bytes totales de un arbol a escribir (para el porcentaje global de la UI). */
    private static long treeBytes(Node node) {
        if (node == null) return 0;
        if (!node.dir) return Math.max(0, node.size);
        long sum = 0;
        for (Node k : node.kids) sum += treeBytes(k);
        return sum;
    }

    private void writeNode(Node node, File destDir, Progress progress) throws IOException, ImportException {
        if (cancelled) throw new ImportException("cancelled");
        if (node.dir) {
            File d = node.name.isEmpty() ? destDir : new File(destDir, safeName(node.name));
            d.mkdirs();
            for (Node k : node.kids) writeNode(k, d, progress);
            return;
        }
        File out = new File(destDir, safeName(node.name));
        if (out.getParentFile() != null) out.getParentFile().mkdirs();
        try (OutputStream os = new BufferedOutputStream(new FileOutputStream(out))) {
            long remaining = node.size;
            long pos = 0;
            byte[] buf = new byte[1 << 20];
            while (remaining > 0) {
                if (cancelled) throw new ImportException("cancelled");
                int len = (int) Math.min(buf.length, remaining);
                node.nca.readSection(node.sec, node.logicalOff + pos, buf, 0, len);
                os.write(buf, 0, len);
                pos += len;
                remaining -= len;
                extractDone += len;
                if (progress != null) {
                    if (extractTotal > 0)
                        progress.on("Extrayendo tu copia del juego...", extractDone, extractTotal);
                    else
                        progress.on("Extrayendo tu copia del juego...", pos, Math.max(1, node.size));
                }
            }
        }
    }

    private static String safeName(String name) {
        String n = name.replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        n = n.trim();
        if (n.isEmpty() || n.equals(".") || n.equals("..")) return "_";
        return n.replaceAll("[\\\\/:*?\"<>|]", "_");
    }

    // ------------------------------------------------------- titulo y nombre

    private String[] nacpStrings(Nca ctl) {
        try {
            Section s = ctl.findSection(FS_ROMFS);
            if (s == null) return null;
            Node root = romfsTree(ctl, s);
            Node f = findChild(root, "control.nacp");
            if (f == null || f.dir || f.size < 0x3000 || f.size > 0x4000) return null;
            byte[] b = ctl.readSectionWhole(f.sec, f.logicalOff, (int) f.size);
            byte[] titles = null;
            // Nacp de sistema reciente: titulos deflate (byte 0x3215 == 1).
            if (f.size >= 0x3216 && b[0x3215] == 1) {
                int cl = (b[0] & 0xFF) | ((b[1] & 0xFF) << 8);
                if (cl > 0 && cl <= 0x3000 - 2) {
                    try {
                        Inflater inf = new Inflater(true);
                        inf.setInput(b, 2, cl);
                        byte[] out = new byte[0x6000];
                        int n = inf.inflate(out);
                        inf.end();
                        if (n >= 0x300) titles = out;
                    } catch (Exception ignored) {}
                }
                if (titles == null) return null;
                return firstTitle(titles, 0);
            }
            String[] r = firstTitle(b, 0x3000);
            if (r == null) r = firstTitle(b, 0);
            return r;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String[] firstTitle(byte[] buf, int base) {
        int entries = Math.min(16, (buf.length - base) / 0x300);
        for (int i = 0; i < entries; i++) {
            int off = base + 0x300 * i;
            if (buf[off] == 0) continue;
            String name = readFixedString(buf, off, 0x200);
            String publisher = readFixedString(buf, off + 0x200, 0x100);
            return new String[]{name, publisher};
        }
        return null;
    }

    private static Node findChild(Node dir, String name) {
        for (Node k : dir.kids) if (k.name.equals(name)) return k;
        return null;
    }

    // --------------------------------------------------------------- CNMT

    /** Titulo segun su CNMT: clase, version y NCAs de programa/control/datos. */
    private static final class MetaTitle {
        int kind = -1;              // 0 base, 1 actualizacion, 2 DLC
        long version;
        String titleIdHex = "";
        String appIdHex = "";
        String program = "";
        String control = "";
        String data = "";
        final List<String> datas = new ArrayList<>();   // todos los NCA de datos (tipo 2)
        // Contenedor y archivo de origen: en un grupo de archivos sueltos, cada
        // titulo vive en su propio NSP/XCI y su programa se abre desde ahi (el
        // parche BKTR de la actualizacion lee la base de OTRO contenedor igual:
        // cada NCA guarda su raf y su offset).
        Container container;
        File sourceFile;
    }

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private byte[] readNodeWhole(Node f) throws IOException, ImportException {
        if (f.size < 0 || f.size > (16L << 20))
            throw new ImportException(f.name + ": archivo demasiado grande para leerlo entero");
        ByteArrayOutputStream out = new ByteArrayOutputStream((int) f.size);
        byte[] buf = new byte[65536];
        long done = 0;
        while (done < f.size) {
            int k = (int) Math.min(buf.length, f.size - done);
            f.nca.readSection(f.sec, f.logicalOff + done, buf, 0, k);
            if (cancelled) throw new ImportException("cancelado");
            out.write(buf, 0, k);
            done += k;
        }
        return out.toByteArray();
    }

    private Nca openNcaByName(Container c, String name) throws ImportException {
        if (name == null || name.isEmpty()) return null;
        for (Entry e : c.entries)
            if (e.name.equalsIgnoreCase(name)) return openNca(c, e);
        return null;
    }

    /**
     * Titulos del contenedor segun sus CNMT (meta NCAs): es lo que distingue
     * la base de la actualizacion, porque el Title ID del header del NCA de
     * programa de la actualizacion es el de la base. Sin CNMT utilizables
     * devuelve lista vacia y quien llama cae al sondeo por headers.
     */
    private List<MetaTitle> parseMetas(Container c, File sourceFile) {
        List<MetaTitle> out = new ArrayList<>();
        for (Entry e : c.entries) {
            String ln = e.name.toLowerCase(Locale.ROOT);
            boolean byName = ln.endsWith(".cnmt.nca");
            boolean looseSingle = c.entries.size() == 1 && ln.endsWith(".nca");
            if (!byName && !looseSingle) continue;
            Nca m;
            try { m = openNca(c, e); } catch (ImportException ignored) { continue; }
            if (m.contentType != 1) continue;   // solo metas
            Section s = m.findSection(FS_PFS0);
            if (s == null) continue;
            Node root;
            try { root = pfs0Tree(m, s); } catch (ImportException ignored) { continue; }
            Node cf = null;
            for (Node k : root.kids)
                if (!k.dir && k.name.toLowerCase(Locale.ROOT).endsWith(".cnmt")) { cf = k; break; }
            if (cf == null || cf.size < 0x20) continue;
            byte[] b;
            try { b = readNodeWhole(cf); } catch (Exception ignored) { continue; }
            if (b.length < 0x20) continue;
            long titleId = u64(b, 0);
            long version = u32(b, 8);
            int type = b[0xC] & 0xFF;
            int ext = u16(b, 0xE), cc = u16(b, 0x10);
            int kind = type == 0x80 ? 0 : type == 0x81 ? 1 : type == 0x82 ? 2 : -1;
            if (kind < 0) continue;   // metas de sistema/delta no son titulos jugables
            long appId = kind == 0 ? titleId
                    : (ext >= 8 && b.length >= 0x28 ? u64(b, 0x20) : titleId & ~0xFFFL);
            MetaTitle t = new MetaTitle();
            t.kind = kind;
            t.version = version;
            t.titleIdHex = hex64(titleId);
            t.appIdHex = hex64(appId);
            t.container = c;
            t.sourceFile = sourceFile;
            for (int k = 0; k < cc; k++) {
                int ro = 0x20 + ext + 0x38 * k;
                if (ro + 0x38 > b.length) break;
                int ct = b[ro + 0x36] & 0xFF;
                String id = hexOf(slice(b, ro + 0x20, 16)) + ".nca";
                if (ct == 1 && t.program.isEmpty()) t.program = id;
                else if (ct == 3 && t.control.isEmpty()) t.control = id;
                else if (ct == 2 && t.data.isEmpty()) t.data = id;
                if (ct == 2) t.datas.add(id);
            }
            out.add(t);
        }
        return out;
    }

    private String controlName(Container c, MetaTitle m) {
        if (m == null || m.control == null || m.control.isEmpty()) return "";
        try {
            Nca ctl = openNcaByName(c, m.control);
            if (ctl == null) return "";
            String[] np = nacpStrings(ctl);
            return np != null ? np[0] : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    // --------------------------------------------------------------- API publica

    /** Titulos de programa del contenedor (base/actualizacion/DLC) con nombre del control si hay. */
    public List<Title> probe(File containerFile) throws ImportException {
        Container c = openContainer(containerFile);
        try {
            List<MetaTitle> metas = parseMetas(c, containerFile);
            if (!metas.isEmpty()) {
                List<Title> titles = new ArrayList<>();
                for (MetaTitle m : metas) {
                    Title t = new Title();
                    t.titleId = m.titleIdHex;
                    t.appId = m.appIdHex;
                    t.kind = m.kind;
                    t.version = m.version;
                    t.filePath = containerFile.getAbsolutePath();
                    t.fileName = containerFile.getName();
                    String nm = controlName(c, m);
                    if (!nm.isEmpty()) t.name = nm;
                    titles.add(t);
                }
                return titles;
            }
            Map<String, String[]> controlNames = new LinkedHashMap<>();
            List<Title> titles = new ArrayList<>();
            for (Entry e : c.entries) {
                String ln = e.name.toLowerCase(Locale.ROOT);
                if (!ln.endsWith(".nca")) continue;
                Nca n;
                try { n = openNca(c, e); } catch (ImportException ignored) { continue; }
                if (n.contentType == CT_CONTROL) {
                    String[] np = nacpStrings(n);
                    if (np != null) controlNames.put(appIdHex(n.titleId, 0), np);
                } else if (n.contentType == CT_PROGRAM) {
                    Title t = new Title();
                    t.titleId = hex64(n.titleId);
                    t.kind = kindOf(n.titleId);
                    t.appId = appIdHex(n.titleId, t.kind);
                    t.filePath = containerFile.getAbsolutePath();
                    t.fileName = containerFile.getName();
                    titles.add(t);
                }
            }
            for (Title t : titles) {
                String[] np = controlNames.get(t.appId);
                if (np != null) { t.name = np[0]; t.publisher = np[1]; }
            }
            return titles;
        } finally {
            closeQuietly(c);
        }
    }

    /**
     * Clase del titulo por su Title ID (solo para el respaldo sin CNMT): la
     * variacion vive en los 12 bits bajos (0 = base, 0x800 = actualizacion);
     * el ID de aplicacion es el Title ID con esos bits limpios (p. ej.
     * 0100633007D48000: base, y su actualizacion es ...D48800). Con CNMT se
     * usa la clase del CNMT, porque el header del programa de la
     * actualizacion trae el Title ID de la base.
     */
    private static int kindOf(long titleId) {
        return (titleId & 0xFFFL) == 0x800L ? 1 : 0;
    }

    private static String appIdHex(long titleId, int kind) {
        return hex64(titleId & ~0xFFFL);
    }

    /**
     * Extrae el juego a una carpeta de dump. Con CNMT (lo normal en un
     * NSP/XCI completo): si hay actualizacion, su programa manda y se extrae
     * a {@code gameDir/updates/<version>/exefs|romfs} ya parcheado y
     * descomprimido (el RomFS final, el que ve el juego); sin actualizacion,
     * la base a {@code gameDir/base/...}. Sin CNMT legible cae a los headers
     * de programa (base a {@code base/}, actualizacion a {@code updates/update/}).
     */
    public ExtractResult extract(File containerFile, File gameDir, Progress progress) throws ImportException {
        return extract(java.util.Collections.singletonList(containerFile), gameDir, progress);
    }

    /**
     * Extraccion de un grupo de archivos SUELTOS del mismo juego (base + varias
     * actualizaciones + DLC en NSP/XCI separados, o un solo archivo completo):
     * abre todos los contenedores, junta sus CNMT y extrae lo mismo que con un
     * archivo combinado —la actualizacion mas nueva ya parcheada contra la base,
     * se este donde este— mas cada DLC a {@code aoc/<indice>/}. Solo se abren
     * los archivos que {@code PackBuilder} selecciono del grupo (base, la
     * actualizacion mas nueva y un archivo por DLC): las actualizaciones
     * intermedias no se extraen, no hacen falta para el dump final.
     */
    public ExtractResult extract(List<File> containerFiles, File gameDir, Progress progress) throws ImportException {
        extractTotal = 0;
        extractDone = 0;
        List<Container> containers = new ArrayList<>();
        try {
            for (File f : containerFiles) containers.add(openContainer(f));
            List<MetaTitle> metas = new ArrayList<>();
            for (int i = 0; i < containers.size(); i++)
                metas.addAll(parseMetas(containers.get(i), containerFiles.get(i)));
            if (!metas.isEmpty()) {
                return extractWithMetas(metas, gameDir, progress);
            }
            Nca base = null, update = null;
            ExtractResult result = new ExtractResult();
            for (Container c : containers) for (Entry e : c.entries) {
                if (!e.name.toLowerCase(Locale.ROOT).endsWith(".nca")) continue;
                Nca n = openNca(c, e);
                if (n.contentType != CT_PROGRAM) continue;
                int kind = kindOf(n.titleId);
                if (kind == 0 && base == null) base = n;
                else if (kind == 1 && update == null) update = n;
            }
            Nca chosen = base != null ? base : update;
            if (chosen == null) throw new ImportException("No se encontro el programa del juego en " + (containerFiles.isEmpty() ? "los archivos elegidos" : containerFiles.get(0).getName()));
            result.titleId = appIdHex(chosen.titleId, kindOf(chosen.titleId));

            if (base != null) {
                extractProgram(base, new File(gameDir, "base"), progress);
                result.baseDone = true;
            } else {
                extractProgram(update, new File(gameDir, "base"), progress);
                result.baseDone = true;
            }
            if (base != null && update != null) {
                try {
                    linkPatchIfNeeded(base, update);
                    extractProgram(update, new File(gameDir, "updates/update"), progress);
                    result.updateDone = true;
                } catch (ImportException e) {
                    result.warning = "La actualizacion no se pudo extraer: " + e.getMessage();
                }
            }
            // Nombre desde cualquier control presente (en cualquiera de los archivos)
            outer:
            for (Container c : containers) for (Entry e : c.entries) {
                if (!e.name.toLowerCase(Locale.ROOT).endsWith(".nca")) continue;
                try {
                    Nca n = openNca(c, e);
                    if (n.contentType == CT_CONTROL && appIdHex(n.titleId, 0).equals(result.titleId)) {
                        String[] np = nacpStrings(n);
                        if (np != null) { result.name = np[0]; break outer; }
                    }
                } catch (Exception ignored) {}
            }
            return result;
        } finally {
            for (Container c : containers) closeQuietly(c);
        }
    }

    /**
     * NCA que trae el RomFS de un titulo: normalmente el programa, pero hay
     * juegos (Batman: Arkham City entre ellos) que lo guardan en un NCA de
     * datos (CNMT tipo 2). Sin esto, el parche BKTR de la actualizacion no
     * encuentra base legible aunque el archivo base este completo.
     */
    private Nca romfsSourceNca(MetaTitle meta, Nca prog) {
        if (prog != null && prog.findSection(FS_ROMFS) != null) return prog;
        if (meta == null) return prog;
        try {
            for (String dn : meta.datas) {
                Nca n = openNcaByName(meta.container, dn);
                if (n != null && n.findSection(FS_ROMFS) != null) return n;
            }
            // Respaldo: cualquier NCA del mismo contenedor y titulo con RomFS.
            long want = prog != null ? (prog.titleId & ~0xFFFL) : parseHex16(meta.titleIdHex);
            for (Entry e : meta.container.entries) {
                if (!e.name.toLowerCase(Locale.ROOT).endsWith(".nca")) continue;
                if (prog != null && e.name.equalsIgnoreCase(prog.entry.name)) continue;
                try {
                    Nca n = openNca(meta.container, e);
                    if (n.contentType == CT_CONTROL) continue;
                    if (want != 0 && (n.titleId & ~0xFFFL) != want) continue;
                    if (n.findSection(FS_ROMFS) != null) return n;
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
        return prog;
    }

    /** Si el RomFS de la actualizacion es un parche BKTR, lo enlaza con el de la base. */
    private static void linkPatchIfNeeded(Nca baseRom, Nca updRomOwner) throws ImportException {
        if (updRomOwner == null) return;
        Section urom = updRomOwner.findSection(FS_ROMFS);
        if (urom == null || urom.cryptType != 4) return;
        Section brom = baseRom != null ? baseRom.findSection(FS_ROMFS) : null;
        if (baseRom == null || brom == null)
            throw new ImportException("La actualizacion parchea el RomFS, pero de la base no se encontro "
                    + "un RomFS legible (se busco en su programa y en sus NCA de datos). "
                    + "Trae tambien el archivo NSP/XCI de la version base completo");
        try {
            updRomOwner.setPatchBase(urom, baseRom, brom);
        } catch (IOException ioe) {
            throw new ImportException(updRomOwner.entry.name + ": error leyendo las tablas del parche (" + ioe.getMessage() + ")");
        }
    }

    /** Extraccion guiada por CNMT: la actualizacion (ya parcheada) es el dump jugable.
     *  Cada titulo trae su contenedor de origen (grupo de archivos sueltos o uno solo). */
    private ExtractResult extractWithMetas(List<MetaTitle> metas, File gameDir, Progress progress) throws ImportException {
        MetaTitle baseMeta = null;
        for (MetaTitle m : metas) if (m.kind == 0) { baseMeta = m; break; }
        String appId;
        MetaTitle updMeta = null;
        if (baseMeta != null) {
            appId = baseMeta.appIdHex;
        } else {
            MetaTitle best = null;
            for (MetaTitle m : metas)
                if (m.kind == 1 && (best == null || m.version > best.version)) best = m;
            if (best == null) best = metas.get(0);
            appId = best.appIdHex;
            if (best.kind == 1) updMeta = best;
            else if (best.kind == 0) baseMeta = best;
            else {
                // Solo DLC en los archivos: su programa es lo unico extraible.
                Nca dn = openNcaByName(best.container, best.program);
                if (dn == null) throw new ImportException("No se encontro el programa en " + best.sourceFile.getName());
                ExtractResult r = new ExtractResult();
                r.titleId = appId;
                r.version = best.version;
                extractProgram(dn, new File(gameDir, "base"), progress);
                r.baseDone = true;
                r.name = controlName(best.container, best);
                return r;
            }
        }
        if (baseMeta != null) {
            for (MetaTitle m : metas)
                if (m.kind == 1 && m.appIdHex.equals(appId)
                        && (updMeta == null || m.version > updMeta.version)) updMeta = m;
        }
        Nca baseProg = baseMeta != null ? openNcaByName(baseMeta.container, baseMeta.program) : null;
        Nca updProg = updMeta != null ? openNcaByName(updMeta.container, updMeta.program) : null;
        // El RomFS puede vivir en un NCA de datos (juegos como Batman: Arkham City).
        Nca baseRom = baseMeta != null ? romfsSourceNca(baseMeta, baseProg) : null;
        Nca updRom = updMeta != null ? romfsSourceNca(updMeta, updProg) : null;
        ExtractResult result = new ExtractResult();
        result.titleId = appId;
        if (updProg != null) {
            result.version = updMeta.version;
            linkPatchIfNeeded(baseRom, updRom != null ? updRom : updProg);
            File dest = new File(new File(gameDir, "updates"), String.valueOf(updMeta.version));
            extractProgram(updProg, updRom, dest, progress);
            if (updProg.findSection(FS_PFS0) == null && baseProg != null) {
                // La actualizacion no trae ExeFS propio: el de la base completa el dump.
                Section bexe = baseProg.findSection(FS_PFS0);
                if (bexe != null) {
                    File exefs = new File(dest, "exefs");
                    exefs.mkdirs();
                    try {
                        Node tree = pfs0Tree(baseProg, bexe);
                        extractTotal += treeBytes(tree);
                        writeNode(tree, exefs, progress);
                    } catch (IOException ioe) {
                        throw new ImportException(baseProg.entry.name + ": error de escritura (" + ioe.getMessage() + ")");
                    }
                    result.baseDone = true;
                }
            }
            result.updateDone = true;
            result.name = controlName(updMeta.container, updMeta);
            if (result.name == null || result.name.isEmpty()) result.name = controlName(baseMeta.container, baseMeta);
            extractDlcs(metas, appId, gameDir, progress, result);
            return result;
        }
        if (baseProg == null)
            throw new ImportException("No se encontro el programa del juego en " + baseMeta.sourceFile.getName());
        result.version = baseMeta.version;
        extractProgram(baseProg, baseRom, new File(gameDir, "base"), progress);
        result.baseDone = true;
        result.name = controlName(baseMeta.container, baseMeta);
        extractDlcs(metas, appId, gameDir, progress, result);
        return result;
    }

    private static long parseHex16(String s) {
        try { return Long.parseUnsignedLong(s == null ? "" : s.trim(), 16); }
        catch (Exception e) { return 0; }
    }

    /** Indice AOC de un DLC (su carpeta en DM_AOC_DIR): titulo DLC - base - 0x1000
     *  (el mismo calculo que scripts/pack_dump.py dlc_index), o -1 si no es de esta base. */
    private static int dlcIndex(String appIdHex, String dlcTitleIdHex) {
        long app = parseHex16(appIdHex) & 0x00FFFFFFFFFFFFFFL;
        long tid = parseHex16(dlcTitleIdHex) & 0x00FFFFFFFFFFFFFFL;
        long idx = tid - (app & ~0xFFL) - 0x1000L;
        return idx > 0 && idx <= 2000 ? (int) idx : -1;
    }

    /** True si el titulo cae en el rango de DLC de la base (base + 0x1000 o mas, misma base alta):
     *  cubre el parche de un DLC, cuyo Title ID es el del DLC mas 0x800. */
    private static boolean inDlcRange(long titleId, long appId) {
        return appId != 0 && titleId != 0
                && (titleId & ~0xFFFFL) == (appId & ~0xFFFFL)
                && (titleId & 0xFFFFL) >= 0x1000L;
    }

    /**
     * Extrae cada DLC (su RomFS) a {@code gameDir/aoc/<indice>/}, que es lo que el
     * host monta desde DM_AOC_DIR (hle_fs.c aoc_dir: subcarpeta numerica = RomFS del
     * add-on). Por familia de DLC manda su version mas alta —un parche de DLC se
     * enlaza contra su propia base igual que la actualizacion del juego—; si un DLC
     * no se puede leer se avisa y el juego corre sin el, como hace el host.
     */
    private void extractDlcs(List<MetaTitle> metas, String appId, File gameDir,
                             Progress progress, ExtractResult result) throws ImportException {
        long app = parseHex16(appId);
        Map<String, List<MetaTitle>> byDlc = new LinkedHashMap<>();
        for (MetaTitle m : metas) {
            String key = null;
            if (m.kind == 2 && appId.equals(m.appIdHex)) key = m.titleIdHex;
            else if (m.kind == 1 && inDlcRange(parseHex16(m.titleIdHex), app))
                key = hex64(parseHex16(m.titleIdHex) & ~0xFFFL);   // familia: el titulo del DLC
            if (key != null) byDlc.computeIfAbsent(key, k -> new ArrayList<>()).add(m);
        }
        List<String> keys = new ArrayList<>(byDlc.keySet());
        java.util.Collections.sort(keys);
        for (String dlcId : keys) {
            List<MetaTitle> fam = byDlc.get(dlcId);
            int index = dlcIndex(appId, dlcId);
            if (index <= 0) {
                result.addWarning("DLC " + dlcId + " no pertenece a " + appId + ": omitido");
                continue;
            }
            MetaTitle chosen = null, dlcBase = null;
            for (MetaTitle m : fam) {
                if (chosen == null || m.version > chosen.version
                        || (m.version == chosen.version && m.kind == 1 && chosen.kind != 1)) chosen = m;
                if (m.kind == 2 && (dlcBase == null || m.version < dlcBase.version)) dlcBase = m;
            }
            try {
                Nca prog = openNcaByName(chosen.container, chosen.program);
                Nca use = prog != null && prog.findSection(FS_ROMFS) != null ? prog : null;
                if (use == null) {
                    for (String dn : chosen.datas) {
                        Nca cand = openNcaByName(chosen.container, dn);
                        if (cand != null && cand.findSection(FS_ROMFS) != null) { use = cand; break; }
                    }
                }
                if (use == null) {
                    Nca cand = romfsSourceNca(chosen, prog);
                    if (cand != null && cand.findSection(FS_ROMFS) != null) use = cand;
                }
                if (use == null) {
                    result.addWarning("DLC " + dlcId + " sin RomFS legible en " + chosen.sourceFile.getName() + ": omitido");
                    continue;
                }
                {
                    Nca dlcBaseProg = dlcBase != null && dlcBase != chosen
                            ? openNcaByName(dlcBase.container, dlcBase.program) : null;
                    Nca dlcBaseRom = dlcBase != null && dlcBase != chosen
                            ? romfsSourceNca(dlcBase, dlcBaseProg) : null;
                    linkPatchIfNeeded(dlcBaseRom, use);
                }
                File dest = new File(new File(gameDir, "aoc"), String.valueOf(index));
                if (extractRomfsTree(use, dest, progress)) {
                    result.dlcCount++;
                    String nm = controlName(chosen.container, chosen);
                    result.dlcTitles.add(dlcId + " (#" + index + ")" + (nm == null || nm.isEmpty() ? "" : " " + nm));
                }
            } catch (ImportException e) {
                if (cancelled) throw e;
                result.addWarning("DLC " + dlcId + " no extraido: " + e.getMessage());
            }
        }
    }

    /** Escribe solo el arbol RomFS de un NCA en destDir (el DLC en aoc/<indice>/). */
    private boolean extractRomfsTree(Nca n, File destDir, Progress progress) throws ImportException {
        Section rom = n.findSection(FS_ROMFS);
        if (rom == null) return false;
        try {
            Node tree = romfsTree(n, rom);
            extractTotal += treeBytes(tree);
            writeNode(tree, destDir, progress);
            return true;
        } catch (IOException ioe) {
            throw new ImportException(n.entry.name + ": error de escritura (" + ioe.getMessage() + ")");
        }
    }

    private void extractProgram(Nca n, File destBase, Progress progress) throws ImportException {
        extractProgram(n, n, destBase, progress);
    }

    /** Como extractProgram, pero el arbol RomFS se lee de romfsNca (puede ser un
     *  NCA de datos distinto del programa; null = el propio programa). */
    private void extractProgram(Nca n, Nca romfsNca, File destBase, Progress progress) throws ImportException {
        try {
            Section exe = n.findSection(FS_PFS0);
            Nca romOwner = romfsNca != null ? romfsNca : n;
            Section rom = romOwner.findSection(FS_ROMFS);
            Node exeTree = exe != null ? pfs0Tree(n, exe) : null;
            Node romTree = rom != null ? romfsTree(romOwner, rom) : null;
            extractTotal += treeBytes(exeTree) + treeBytes(romTree);
            if (exeTree != null) {
                File exefs = new File(destBase, "exefs");
                exefs.mkdirs();
                if (progress != null) progress.on("Extrayendo tu copia del juego...", extractDone, extractTotal);
                writeNode(exeTree, exefs, progress);
            }
            if (romTree != null) {
                File romfs = new File(destBase, "romfs");
                romfs.mkdirs();
                if (progress != null) progress.on("Extrayendo tu copia del juego...", extractDone, extractTotal);
                writeNode(romTree, romfs, progress);
            }
            if (exe == null && rom == null)
                throw new ImportException(n.entry.name + ": el programa no trae ExeFS ni RomFS legibles");
        } catch (IOException ioe) {
            throw new ImportException(n.entry.name + ": error de escritura (" + ioe.getMessage() + ")");
        }
    }

    /**
     * Copia las fuentes de una carpeta de firmware ya extraida por el usuario
     * (standard.ttf / nintendo_ext.ttf) a la carpeta de destino.
     * Devuelve cuantas se copiaron.
     */
    public static int firmwareFonts(File firmwareDir, File outDir) {
        int[] copied = {0};
        if (firmwareDir != null && firmwareDir.isDirectory()) {
            walkFonts(firmwareDir, outDir, 0, copied);
        }
        return copied[0];
    }

    private static void walkFonts(File dir, File outDir, int depth, int[] copied) {
        if (depth > 6 || copied[0] >= 2) return;
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File f : kids) {
            if (cancelled) return;
            if (f.isDirectory()) {
                walkFonts(f, outDir, depth + 1, copied);
            } else {
                String ln = f.getName().toLowerCase(Locale.ROOT);
                if (ln.equals("standard.ttf") || ln.equals("nintendo_ext.ttf")) {
                    try {
                        outDir.mkdirs();
                        File dest = new File(outDir, f.getName());
                        try (InputStream in = new FileInputStream(f);
                             OutputStream os = new FileOutputStream(dest)) {
                            byte[] buf = new byte[65536];
                            int r;
                            while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
                        }
                        copied[0]++;
                    } catch (IOException ignored) {}
                }
            }
            if (copied[0] >= 2) return;
        }
    }

    // ------------------------------------------------------------------ utilidades

    private static void readAt(RandomAccessFile raf, byte[] buf, long off) throws IOException {
        readAt(raf, buf, 0, off, buf.length);
    }

    private static void readAt(RandomAccessFile raf, byte[] buf, int bufOff, long off, int len) throws IOException {
        raf.seek(off);
        raf.readFully(buf, bufOff, len);
    }

    static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    static long u64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) v = (v << 8) | (b[off + i] & 0xFFL);
        return v;
    }

    static byte[] hex(String s, int hexDigits) {
        String t = s.trim();
        if (t.length() < hexDigits) return null;
        byte[] out = new byte[hexDigits / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(t.charAt(2 * i), 16);
            int lo = Character.digit(t.charAt(2 * i + 1), 16);
            if (hi < 0 || lo < 0) return null;
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    static String hexOf(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.ROOT, "%02x", x & 0xFF));
        return sb.toString();
    }

    static String hex64(long v) {
        return String.format(Locale.ROOT, "%016X", v);
    }

    static boolean regionEquals(byte[] b, int off, String s) {
        if (off + s.length() > b.length) return false;
        for (int i = 0; i < s.length(); i++) if (b[off + i] != (byte) s.charAt(i)) return false;
        return true;
    }

    static boolean startsWith(byte[] b, int off, String s) { return regionEquals(b, off, s); }

    static byte[] slice(byte[] b, int off, int len) {
        byte[] out = new byte[len];
        System.arraycopy(b, off, out, 0, Math.min(len, b.length - off));
        return out;
    }

    static String readCString(byte[] b, int off, int maxLen) {
        int end = off;
        int limit = Math.min(b.length, off + maxLen);
        while (end < limit && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    static String readFixedString(byte[] b, int off, int len) {
        int end = off;
        int limit = Math.min(b.length, off + len);
        while (end < limit && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8).trim();
    }
}
