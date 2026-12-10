package com.rupeex.core.importer;

/**
 * AES-128 propio de RupeeX para su importador (sin dependencias nativas ni
 * de terceros): cifrado/descifrado de bloques, ECB por lotes, CTR con la
 * plantilla de contador de las secciones NCA y XTS de cabecera NCA.
 *
 * Usa {@code javax.crypto} (AES/ECB/NoPadding) cuando la plataforma lo
 * ofrece, que es el caso normal en Android, y cae a una implementacion
 * AES pura en Java cuando no hay proveedor disponible.
 */
public final class RupeeXAes {

    /** Fuerza la ruta pura en Java (para pruebas sin proveedor JCE). */
    public static boolean forcePure = false;

    private final byte[] key;
    private final int[] encKeys;   // 44 palabras (ruta pura)
    private Object cipherEnc;      // javax.crypto.Cipher o null
    private Object cipherDec;
    private boolean cipherTried = false;

    public RupeeXAes(byte[] key16) {
        if (key16 == null || key16.length != 16) throw new IllegalArgumentException("AES-128 necesita 16 bytes");
        this.key = key16.clone();
        this.encKeys = expandKey(key16);
    }

    // ------------------------------------------------------------------ API

    public byte[] encryptBlock(byte[] in16) {
        Object c = cipher(true);
        if (c != null) {
            try { return ((javax.crypto.Cipher) c).doFinal(in16); }
            catch (Exception ignored) { cipherEnc = null; }
        }
        byte[] out = new byte[16];
        encryptBlockPure(encKeys, in16, 0, out, 0);
        return out;
    }

    public byte[] decryptBlock(byte[] in16) {
        Object c = cipher(false);
        if (c != null) {
            try { return ((javax.crypto.Cipher) c).doFinal(in16); }
            catch (Exception ignored) { cipherDec = null; }
        }
        byte[] out = new byte[16];
        decryptBlockPure(encKeys, in16, 0, out, 0);
        return out;
    }

    /** ECB en lote: data.length debe ser multiplo de 16. Devuelve un arreglo nuevo. */
    public byte[] ecbCrypt(byte[] data, boolean encrypt) {
        if (data.length == 0) return new byte[0];
        Object c = cipher(encrypt);
        if (c != null) {
            try { return ((javax.crypto.Cipher) c).doFinal(data); }
            catch (Exception ignored) { if (encrypt) cipherEnc = null; else cipherDec = null; }
        }
        byte[] out = new byte[data.length];
        for (int i = 0; i + 16 <= data.length; i += 16) {
            if (encrypt) encryptBlockPure(encKeys, data, i, out, i);
            else decryptBlockPure(encKeys, data, i, out, i);
        }
        return out;
    }

    /**
     * AES-CTR in situ con la convencion de las secciones NCA: el contador es
     * la plantilla de 8 bytes seguida del desplazamiento absoluto >> 4 en
     * big-endian (bits 64..127), y el bloque de clave avanza como entero BE.
     */
    public void ctrCrypt(byte[] tmpl8, long absOff, byte[] data, int off, int len) {
        long blk = absOff & ~15L;
        int skip = (int) (absOff - blk);
        int pos = off, remaining = len;
        // Bloque inicial parcial (si la lectura empieza dentro de un bloque)
        if (skip > 0) {
            byte[] ks = encryptBlock(counterFor(tmpl8, blk));
            int k = Math.min(16 - skip, remaining);
            for (int i = 0; i < k; i++) data[pos + i] ^= ks[skip + i];
            pos += k; remaining -= k; blk += 16; skip = 0;
        }
        int full = remaining / 16;
        if (full > 0) {
            int nBytes = full * 16;
            byte[] counters = new byte[nBytes];
            for (int i = 0, j = 0; i < full; i++, j += 16) {
                byte[] c = counterFor(tmpl8, blk);
                System.arraycopy(c, 0, counters, j, 16);
                blk += 16;
            }
            byte[] stream = ecbCrypt(counters, true);
            for (int i = 0; i < nBytes; i++) data[pos + i] ^= stream[i];
            pos += nBytes; remaining -= nBytes;
        }
        if (remaining > 0) {
            byte[] ks = encryptBlock(counterFor(tmpl8, blk));
            for (int i = 0; i < remaining; i++) data[pos + i] ^= ks[i];
        }
    }

    /** Contador CTR de las secciones NCA para el desplazamiento absoluto dado (multiplo de 16). */
    public static byte[] counterFor(byte[] tmpl8, long absBlockOff) {
        byte[] ctr = new byte[16];
        System.arraycopy(tmpl8, 0, ctr, 0, 8);
        long v = absBlockOff >> 4;
        for (int i = 0; i < 8; i++) { ctr[15 - i] = (byte) (v & 0xFF); v >>>= 8; }
        return ctr;
    }

    /**
     * Descifrado XTS de cabeceras NCA: sector inicial y tamano de sector
     * grandes (0x200), tweak = AES-enc(k2, sector en big-endian), el tweak
     * se multiplica por alpha en GF(2^128) por bloque (byte 0 el menos
     * significativo). Descifra in situ el rango [off, off+len).
     */
    public static void xtsDecrypt(RupeeXAes k1, RupeeXAes k2, long sector, int sectorSize,
                                  byte[] data, int off, int len) {
        for (int base = off; base + sectorSize <= off + len; base += sectorSize, sector++) {
            byte[] tw = new byte[16];
            long s = sector;
            for (int i = 15; i >= 0; i--) { tw[i] = (byte) (s & 0xFF); s >>>= 8; }
            byte[] t = k2.encryptBlock(tw);
            byte[] block = new byte[16];
            for (int b = 0; b < sectorSize; b += 16) {
                for (int i = 0; i < 16; i++) block[i] = (byte) (data[base + b + i] ^ t[i]);
                byte[] dec = k1.decryptBlock(block);
                for (int i = 0; i < 16; i++) data[base + b + i] = (byte) (dec[i] ^ t[i]);
                int carry = (t[15] & 0x80) != 0 ? 1 : 0;
                for (int i = 15; i > 0; i--) t[i] = (byte) ((t[i] << 1) | ((t[i - 1] & 0xFF) >>> 7));
                t[0] = (byte) ((t[0] << 1) ^ (carry != 0 ? 0x87 : 0));
            }
        }
    }

    // ------------------------------------------------------------- JCE path

    private Object cipher(boolean encrypt) {
        if (forcePure) return null;
        if (!cipherTried) { cipherTried = true; }
        if (encrypt) {
            if (cipherEnc == null) cipherEnc = makeCipher(true);
            return cipherEnc;
        } else {
            if (cipherDec == null) cipherDec = makeCipher(false);
            return cipherDec;
        }
    }

    private Object makeCipher(boolean encrypt) {
        try {
            javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("AES/ECB/NoPadding");
            c.init(encrypt ? javax.crypto.Cipher.ENCRYPT_MODE : javax.crypto.Cipher.DECRYPT_MODE,
                    new javax.crypto.spec.SecretKeySpec(key, "AES"));
            return c;
        } catch (Throwable ignored) {
            return null;
        }
    }

    // -------------------------------------------------------- Pure Java AES

    private static final int[] SBOX = buildSbox();
    private static final int[] INV_SBOX = invert(SBOX);
    private static final int[] RCON = {0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1b, 0x36};

    private static int gfMul(int a, int b) {
        int p = 0;
        for (int i = 0; i < 8; i++) {
            if ((b & 1) != 0) p ^= a;
            boolean hi = (a & 0x80) != 0;
            a = (a << 1) & 0xFF;
            if (hi) a ^= 0x1b;
            b >>>= 1;
        }
        return p;
    }

    private static int gfInv(int a) {
        if (a == 0) return 0;
        int result = 1, base = a, exp = 254;
        while (exp > 0) {
            if ((exp & 1) != 0) result = gfMul(result, base);
            base = gfMul(base, base);
            exp >>>= 1;
        }
        return result;
    }

    private static int rotl8(int x, int n) { return ((x << n) | (x >>> (8 - n))) & 0xFF; }

    private static int[] buildSbox() {
        int[] s = new int[256];
        for (int i = 0; i < 256; i++) {
            int inv = gfInv(i);
            s[i] = (inv ^ rotl8(inv, 1) ^ rotl8(inv, 2) ^ rotl8(inv, 3) ^ rotl8(inv, 4) ^ 0x63) & 0xFF;
        }
        return s;
    }

    private static int[] invert(int[] sbox) {
        int[] inv = new int[256];
        for (int i = 0; i < 256; i++) inv[sbox[i]] = i;
        return inv;
    }

    private static int[] expandKey(byte[] key16) {
        int[] w = new int[44];
        for (int i = 0; i < 4; i++) {
            w[i] = ((key16[4 * i] & 0xFF) << 24) | ((key16[4 * i + 1] & 0xFF) << 16)
                    | ((key16[4 * i + 2] & 0xFF) << 8) | (key16[4 * i + 3] & 0xFF);
        }
        for (int i = 4; i < 44; i++) {
            int t = w[i - 1];
            if (i % 4 == 0) {
                t = ((t << 8) | (t >>> 24)) & 0xFFFFFFFF;
                t = (SBOX[(t >>> 24) & 0xFF] << 24) | (SBOX[(t >>> 16) & 0xFF] << 16)
                        | (SBOX[(t >>> 8) & 0xFF] << 8) | SBOX[t & 0xFF];
                t ^= RCON[i / 4 - 1] << 24;
            }
            w[i] = w[i - 4] ^ t;
        }
        return w;
    }

    private static void addRoundKey(int[] w, int round, byte[] s) {
        int base = 4 * round;
        for (int c = 0; c < 4; c++) {
            int word = w[base + c];
            s[4 * c] ^= (byte) (word >>> 24);
            s[4 * c + 1] ^= (byte) (word >>> 16);
            s[4 * c + 2] ^= (byte) (word >>> 8);
            s[4 * c + 3] ^= (byte) word;
        }
    }

    private static void subBytes(byte[] s, int[] box) {
        for (int i = 0; i < 16; i++) s[i] = (byte) box[s[i] & 0xFF];
    }

    private static void shiftRows(byte[] s) {
        byte[] t = s.clone();
        for (int r = 0; r < 4; r++)
            for (int c = 0; c < 4; c++)
                s[r + 4 * c] = t[r + 4 * ((c + r) % 4)];
    }

    private static void invShiftRows(byte[] s) {
        byte[] t = s.clone();
        for (int r = 0; r < 4; r++)
            for (int c = 0; c < 4; c++)
                s[r + 4 * c] = t[r + 4 * ((c + 4 - r) % 4)];
    }

    private static int xtime(int x) {
        x <<= 1;
        if ((x & 0x100) != 0) x ^= 0x11b;
        return x & 0xFF;
    }

    private static void mixColumns(byte[] s) {
        for (int c = 0; c < 4; c++) {
            int i = 4 * c;
            int a0 = s[i] & 0xFF, a1 = s[i + 1] & 0xFF, a2 = s[i + 2] & 0xFF, a3 = s[i + 3] & 0xFF;
            int x0 = xtime(a0), x1 = xtime(a1), x2 = xtime(a2), x3 = xtime(a3);
            s[i] = (byte) (x0 ^ (x1 ^ a1) ^ a2 ^ a3);
            s[i + 1] = (byte) (a0 ^ x1 ^ (x2 ^ a2) ^ a3);
            s[i + 2] = (byte) (a0 ^ a1 ^ x2 ^ (x3 ^ a3));
            s[i + 3] = (byte) ((x0 ^ a0) ^ a1 ^ a2 ^ x3);
        }
    }

    private static void invMixColumns(byte[] s) {
        for (int c = 0; c < 4; c++) {
            int i = 4 * c;
            int a0 = s[i] & 0xFF, a1 = s[i + 1] & 0xFF, a2 = s[i + 2] & 0xFF, a3 = s[i + 3] & 0xFF;
            s[i] = (byte) (gfMul(a0, 14) ^ gfMul(a1, 11) ^ gfMul(a2, 13) ^ gfMul(a3, 9));
            s[i + 1] = (byte) (gfMul(a0, 9) ^ gfMul(a1, 14) ^ gfMul(a2, 11) ^ gfMul(a3, 13));
            s[i + 2] = (byte) (gfMul(a0, 13) ^ gfMul(a1, 9) ^ gfMul(a2, 14) ^ gfMul(a3, 11));
            s[i + 3] = (byte) (gfMul(a0, 11) ^ gfMul(a1, 13) ^ gfMul(a2, 9) ^ gfMul(a3, 14));
        }
    }

    private static void encryptBlockPure(int[] w, byte[] in, int inOff, byte[] out, int outOff) {
        byte[] s = new byte[16];
        System.arraycopy(in, inOff, s, 0, 16);
        addRoundKey(w, 0, s);
        for (int round = 1; round < 10; round++) {
            subBytes(s, SBOX);
            shiftRows(s);
            mixColumns(s);
            addRoundKey(w, round, s);
        }
        subBytes(s, SBOX);
        shiftRows(s);
        addRoundKey(w, 10, s);
        System.arraycopy(s, 0, out, outOff, 16);
    }

    private static void decryptBlockPure(int[] w, byte[] in, int inOff, byte[] out, int outOff) {
        byte[] s = new byte[16];
        System.arraycopy(in, inOff, s, 0, 16);
        addRoundKey(w, 10, s);
        for (int round = 9; round >= 1; round--) {
            invShiftRows(s);
            subBytes(s, INV_SBOX);
            addRoundKey(w, round, s);
            invMixColumns(s);
        }
        invShiftRows(s);
        subBytes(s, INV_SBOX);
        addRoundKey(w, 0, s);
        System.arraycopy(s, 0, out, outOff, 16);
    }
}
