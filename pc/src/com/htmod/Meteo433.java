/*
 * HTMOD : sondes meteo domestiques 433 MHz (capteurs de temperature / humidite OOK) decodees depuis l'audio AM du
 * poste. L'audio est couple en alternatif (passe-haut ~300 Hz, passe-bas ~3 kHz) : les impulsions sont retrouvees
 * par leurs fronts (derivee, seuil relatif au niveau local), puis decoupees comme dans rtl_433 (PPM : la duree du
 * silence porte le bit ; PWM : la duree de l'impulsion) en rangees de bits, et confiees aux formats des capteurs.
 * Formats d'apres la documentation des protocoles de rtl_433 (github.com/merbanan/rtl_433) ; valides sur ses
 * captures de test (rtl_433_tests) passees par une chaine AM de poste simulee.
 * Familles : Nexus / Rubicson / Solight / Prologue / ThermoPro / inFactory / Esperanza / Auriol HG02832 / AlectoV1
 * (PPM, PWM), Fine Offset WH2 / Telldus, LaCrosse TX141 (PWM), Oregon Scientific v2.1 et Ambient F007TH / TFA
 * 30.3208 (Manchester), Hideki / TFA / Cresta (DMC). Les capteurs FSK (WH31, TX29, Inkbird...) ne sont pas
 * receivables en AM.
 */
package com.htmod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Meteo433 {

    /** Mesure d'un capteur. temperature NaN / humidite -1 / canal -1 = absent. */
    static final class Reading {
        String model;
        int id = -1, channel = -1, humidity = -1;
        double tempC = Double.NaN;
        Boolean batteryOk;
        /** Vent, pluie... (texte libre). */
        String extra;

        String key() { return model + "/" + id + "/" + channel; }

        String text() {
            StringBuilder sb = new StringBuilder();
            if (!Double.isNaN(tempC)) sb.append(String.format(Locale.ROOT, "%.1f °C", tempC));
            if (humidity >= 0) sb.append(sb.length() > 0 ? "  " : "").append(humidity).append(" %");
            if (extra != null) sb.append(sb.length() > 0 ? "  " : "").append(extra);
            if (batteryOk != null && !batteryOk) sb.append(sb.length() > 0 ? "  " : "").append(Tr.t("pile faible"));
            return sb.toString();
        }

        @Override public String toString() {
            return model + " id " + id + (channel >= 0 ? " can " + channel : "") + " : " + text();
        }
    }

    private final int rate;

    Meteo433(int sampleRate) { this.rate = sampleRate; }

    /** Toutes les mesures distinctes trouvees dans le tampon. */
    List<Reading> decode(short[] pcm, int n) {
        Map<String, Reading> out = new LinkedHashMap<>();
        if (n < rate / 20) return new ArrayList<>();
        double[] d = derivative(pcm, n);
        for (int pol : new int[]{1, -1}) { // polarite de l'audio AM inconnue
            int[][] p = pulses(d, pol);
            for (Reading r : runAll(p[0], p[1])) out.putIfAbsent(r.key() + "/" + r.tempC + "/" + r.humidity, r);
        }
        return new ArrayList<>(out.values());
    }

    // ------------------------------------------------------------------ Impulsions

    private double[] derivative(short[] pcm, int n) {
        double mean = 0;
        for (int i = 0; i < n; i++) mean += pcm[i];
        mean /= n;
        double[] x = new double[n];
        for (int i = 1; i < n - 1; i++) x[i] = (pcm[i - 1] + pcm[i] + pcm[i + 1]) / 3.0 - mean;
        int k = Math.max(1, Math.round(rate * 60e-6f)); // derivee sur ~120 us
        double[] d = new double[n];
        for (int i = k; i < n - k; i++) d[i] = x[i + k] - x[i - k];
        return d;
    }

    /** {largeurs, silences} en microsecondes, a partir des fronts montants (+) et descendants (-). */
    private int[][] pulses(double[] d0, int pol) {
        int n = d0.length;
        double[] a = new double[n];
        for (int i = 0; i < n; i++) a[i] = Math.abs(d0[i]);
        // niveau de reference : crete maintenue dans les deux sens (~40 ms), plancher global
        double decay = Math.exp(-1.0 / (0.04 * rate));
        double[] hold = new double[n];
        double h = 0;
        for (int i = 0; i < n; i++) { h = Math.max(a[i], h * decay); hold[i] = h; }
        h = 0;
        for (int i = n - 1; i >= 0; i--) { h = Math.max(a[i], h * decay); hold[i] = Math.max(hold[i], h); }
        double[] s = Arrays.copyOf(a, n);
        Arrays.sort(s);
        double floor = 0.12 * s[(int) (n * 0.999)];
        List<int[]> edges = new ArrayList<>(); // {position, signe, force}
        int minSep = Math.max(2, Math.round(rate * 90e-6f));
        for (int i = 1; i < n - 1; i++) {
            double v = a[i];
            if (v < floor || v < 0.4 * hold[i] || v < a[i - 1] || v < a[i + 1]) continue;
            int sg = d0[i] * pol > 0 ? 1 : -1;
            if (!edges.isEmpty()) {
                int[] last = edges.get(edges.size() - 1);
                if (i - last[0] < minSep) {
                    if (v > last[2]) { last[0] = i; last[1] = sg; last[2] = (int) v; }
                    continue;
                }
                if (last[1] == sg) { // meme sens : on garde le plus franc (affaissement du passe-haut)
                    if (v > last[2]) { last[0] = i; last[2] = (int) v; }
                    continue;
                }
            }
            edges.add(new int[]{i, sg, (int) v});
        }
        List<Integer> w = new ArrayList<>(), g = new ArrayList<>();
        double us = 1e6 / rate;
        for (int k = 0; k + 1 < edges.size(); k++) {
            int[] e = edges.get(k), f = edges.get(k + 1);
            if (e[1] != 1 || f[1] != -1) continue;
            w.add((int) Math.round((f[0] - e[0]) * us));
            int gap = k + 2 < edges.size() ? (int) Math.round((edges.get(k + 2)[0] - f[0]) * us) : 1_000_000;
            g.add(gap);
        }
        int[] ww = new int[w.size()], gg = new int[g.size()];
        for (int i = 0; i < ww.length; i++) { ww[i] = w.get(i); gg[i] = g.get(i); }
        return new int[][]{ww, gg};
    }

    // ------------------------------------------------------------------ Rangees de bits (bitbuffer de rtl_433)

    static final class Bits {
        final List<byte[]> rows = new ArrayList<>();
        final List<Integer> len = new ArrayList<>();

        Bits() { newRow(); }

        void newRow() { rows.add(new byte[64]); len.add(0); }

        void add(int bit) {
            int r = rows.size() - 1, l = len.get(r);
            if (l >= 512) return;
            if (bit != 0) rows.get(r)[l >> 3] |= (byte) (0x80 >> (l & 7));
            len.set(r, l + 1);
        }

        void sync() { if (len.get(rows.size() - 1) > 0) newRow(); }

        int count() { return rows.size(); }

        int bits(int r) { return len.get(r); }

        int[] bytes(int r) {
            byte[] b = rows.get(r);
            int[] o = new int[b.length];
            for (int i = 0; i < b.length; i++) o[i] = b[i] & 0xFF;
            return o;
        }

        boolean same(int a, int b) {
            if (!len.get(a).equals(len.get(b))) return false;
            int l = len.get(a);
            byte[] x = rows.get(a), y = rows.get(b);
            for (int i = 0; i < l; i++) if (((x[i >> 3] ^ y[i >> 3]) & (0x80 >> (i & 7))) != 0) return false;
            return true;
        }

        /** Premiere rangee d'au moins minBits repetee au moins minRepeats fois, -1 sinon. */
        int repeated(int minRepeats, int minBits) {
            for (int i = 0; i < rows.size(); i++) {
                if (len.get(i) < minBits) continue;
                int c = 1;
                for (int j = i + 1; j < rows.size(); j++) if (same(i, j)) c++;
                if (c >= minRepeats) return i;
            }
            return -1;
        }

        /** nbits a partir du bit off de la rangee r, ranges en octets MSB d'abord. */
        int[] extract(int r, int off, int nbits) {
            int[] o = new int[(nbits + 7) / 8];
            byte[] b = rows.get(r);
            for (int i = 0; i < nbits; i++) {
                int p = off + i;
                if (p < len.get(r) && (b[p >> 3] & (0x80 >> (p & 7))) != 0) o[i >> 3] |= 0x80 >> (i & 7);
            }
            return o;
        }

        /** Position du motif (patBits bits MSB d'abord) a partir de start, ou la longueur de la rangee. */
        int search(int r, int start, int[] pat, int patBits) {
            int l = len.get(r);
            byte[] b = rows.get(r);
            for (int p = start; p + patBits <= l; p++) {
                boolean ok = true;
                for (int i = 0; i < patBits && ok; i++) {
                    int a = (b[(p + i) >> 3] >> (7 - ((p + i) & 7))) & 1, c = (pat[i >> 3] >> (7 - (i & 7))) & 1;
                    if (a != c) ok = false;
                }
                if (ok) return p;
            }
            return l;
        }

        int bit(int r, int p) { return p < len.get(r) ? (rows.get(r)[p >> 3] >> (7 - (p & 7))) & 1 : 0; }

        void invert() {
            for (int r = 0; r < rows.size(); r++) {
                byte[] b = rows.get(r);
                for (int i = 0; i < b.length; i++) b[i] = (byte) ~b[i];
            }
        }
    }

    interface Device { void decode(Bits b, List<Reading> out); }

    /** Decoupage PPM : la duree du silence porte le bit (court = 0, long = 1). */
    private static void ppm(int[] w, int[] g, int shortUs, int longUs, int gapLimit, int resetLimit, int syncUs, int tol,
                            Device dev, List<Reading> out) {
        int zl, zu, ol, ou, sl = 0, su = 0;
        if (tol > 0) {
            zl = shortUs - tol; zu = shortUs + tol; ol = longUs - tol; ou = longUs + tol;
            if (syncUs > 0) { sl = syncUs - tol; su = syncUs + tol; }
        } else {
            zl = 0; zu = (shortUs + longUs) / 2 + 1; ol = zu - 1; ou = gapLimit > 0 ? gapLimit : resetLimit;
        }
        Bits b = new Bits();
        boolean any = false;
        for (int i = 0; i < g.length; i++) {
            int x = g[i];
            if (x > zl && x < zu) { b.add(0); any = true; }
            else if (x > ol && x < ou) { b.add(1); any = true; }
            else if (x > sl && x < su) b.sync();
            else if (x < resetLimit) b.newRow();
            if ((i == g.length - 1 || x >= resetLimit) && any) {
                dev.decode(b, out);
                b = new Bits();
                any = false;
            }
        }
    }

    /** Decoupage PWM : la largeur de l'impulsion porte le bit (courte = 1, longue = 0), avec impulsion de sync. */
    private static void pwm(int[] w, int[] g, int shortUs, int longUs, int syncUs, int gapLimit, int resetLimit,
                            Device dev, List<Reading> out) {
        pwm(w, g, shortUs, longUs, syncUs, gapLimit, resetLimit, 0, dev, out);
    }

    private static void pwm(int[] w, int[] g, int shortUs, int longUs, int syncUs, int gapLimit, int resetLimit, int tol,
                            Device dev, List<Reading> out) {
        int ol, ou, zl, zu, sl = 0, su = 0;
        if (tol > 0) {
            ol = shortUs - tol; ou = shortUs + tol; zl = longUs - tol; zu = longUs + tol;
            if (syncUs > 0) { sl = syncUs - tol; su = syncUs + tol; }
        } else if (syncUs <= 0) { ol = 0; ou = (shortUs + longUs) / 2 + 1; zl = ou - 1; zu = Integer.MAX_VALUE; }
        else if (syncUs < shortUs) { sl = 0; su = (syncUs + shortUs) / 2 + 1; ol = su - 1; ou = (shortUs + longUs) / 2 + 1; zl = ou - 1; zu = Integer.MAX_VALUE; }
        else if (syncUs < longUs) { ol = 0; ou = (shortUs + syncUs) / 2 + 1; sl = ou - 1; su = (syncUs + longUs) / 2 + 1; zl = su - 1; zu = Integer.MAX_VALUE; }
        else { ol = 0; ou = (shortUs + longUs) / 2 + 1; zl = ou - 1; zu = (longUs + syncUs) / 2 + 1; sl = zu - 1; su = Integer.MAX_VALUE; }
        Bits b = new Bits();
        boolean any = false;
        for (int i = 0; i < w.length; i++) {
            int x = w[i];
            if (x > ol && x < ou) { b.add(1); any = true; }
            else if (x > zl && x < zu) { b.add(0); any = true; }
            else if (x > sl && x < su) b.sync();
            else if (x > ol) b.newRow();
            if ((i == w.length - 1 || g[i] > resetLimit) && any) {
                dev.decode(b, out);
                b = new Bits();
                any = false;
            } else if (gapLimit > 0 && g[i] > gapLimit && b.bits(b.count() - 1) > 0) {
                b.newRow();
            }
        }
    }

    /** Manchester « zero bit » (Oregon, Ambient) : premier front compte pour 0, front apres > 1,5 demi-bit = donnee. */
    private static void manchesterZero(int[] w, int[] g, int shortUs, int resetLimit, Device dev, List<Reading> out) {
        Bits b = new Bits();
        b.add(0);
        int since = 0;
        double lim = shortUs * 1.5;
        for (int i = 0; i < w.length; i++) {
            if (w[i] + since > lim) { b.add(1); since = 0; } else since += w[i];
            if (i == w.length - 1 || g[i] > resetLimit) {
                dev.decode(b, out);
                b = new Bits();
                b.add(0);
                since = 0;
            } else if (g[i] + since > lim) { b.add(0); since = 0; } else since += g[i];
        }
    }

    /** Manchester differentiel (Hideki) : demi-bit court + court = 1, bit long = 0. */
    private static void dmc(int[] w, int[] g, int shortUs, int longUs, int resetLimit, int tol, Device dev, List<Reading> out) {
        int[] sym = new int[w.length * 2];
        for (int i = 0; i < w.length; i++) { sym[2 * i] = w[i]; sym[2 * i + 1] = g[i]; }
        Bits b = new Bits();
        boolean any = false;
        for (int n = 0; n < sym.length; n++) {
            int x = sym[n];
            if (Math.abs(x - shortUs) < tol) {
                b.add(1);
                any = true;
                int y = n + 1 < sym.length ? sym[++n] : 0;
                if (Math.abs(y - shortUs) > tol) {
                    if (y >= resetLimit - tol) n--;
                    else if (b.bits(b.count() - 1) > 0) b.newRow();
                }
            } else if (Math.abs(x - longUs) < tol) {
                b.add(0);
                any = true;
            } else if (x >= resetLimit - tol && any) {
                dev.decode(b, out);
                b = new Bits();
                any = false;
            }
        }
        if (any) dev.decode(b, out);
    }

    // ------------------------------------------------------------------ Controles

    static int crc8(int[] m, int n, int poly, int init) {
        int r = init & 0xFF;
        for (int i = 0; i < n; i++) {
            r ^= m[i] & 0xFF;
            for (int k = 0; k < 8; k++) r = (r & 0x80) != 0 ? ((r << 1) ^ poly) & 0xFF : (r << 1) & 0xFF;
        }
        return r;
    }

    static int crc4(int[] m, int n, int poly, int init) {
        int r = (init << 4) & 0xFF, p = (poly << 4) & 0xFF;
        for (int i = 0; i < n; i++) {
            r ^= m[i] & 0xFF;
            for (int k = 0; k < 8; k++) r = (r & 0x80) != 0 ? ((r << 1) ^ p) & 0xFF : (r << 1) & 0xFF;
        }
        return (r >> 4) & 0x0F;
    }

    static int reverse8(int x) {
        x = ((x & 0xF0) >> 4) | ((x & 0x0F) << 4);
        x = ((x & 0xCC) >> 2) | ((x & 0x33) << 2);
        x = ((x & 0xAA) >> 1) | ((x & 0x55) << 1);
        return x & 0xFF;
    }

    static int reflect4(int x) {
        int lo = x & 0x0F, hi = (x >> 4) & 0x0F;
        lo = ((lo & 1) << 3) | ((lo & 2) << 1) | ((lo & 4) >> 1) | ((lo & 8) >> 3);
        hi = ((hi & 1) << 3) | ((hi & 2) << 1) | ((hi & 4) >> 1) | ((hi & 8) >> 3);
        return (hi << 4) | lo;
    }

    static int parity8(int x) { x ^= x >> 4; x &= 0xF; return (0x6996 >> x) & 1; }

    static int lfsrDigest8(int[] m, int bytes, int gen, int key) {
        int sum = 0;
        for (int k = 0; k < bytes; k++) {
            for (int i = 7; i >= 0; i--) {
                if (((m[k] >> i) & 1) != 0) sum ^= key;
                key = (key & 1) != 0 ? (key >> 1) ^ gen : key >> 1;
            }
        }
        return sum & 0xFF;
    }

    static int lfsrDigest8Reflect(int[] m, int bytes, int gen, int key) {
        int sum = 0;
        for (int k = bytes - 1; k >= 0; k--) {
            for (int i = 0; i < 8; i++) {
                if (((m[k] >> i) & 1) != 0) sum ^= key;
                key = (key & 0x80) != 0 ? ((key << 1) ^ gen) & 0xFF : (key << 1) & 0xFF;
            }
        }
        return sum & 0xFF;
    }

    private static double fToC(double f) { return Math.round((f - 32) * 5 / 9 * 10) / 10.0; }

    /** Octets 0..3 + CRC sur les quartets 7-8 (famille Rubicson / Solight / garde-fou Nexus). */
    private static boolean rubicsonCrc(int[] b) {
        int[] t = {b[0], b[1], b[2], b[3] & 0xF0, ((b[3] & 0x0F) << 4) | ((b[4] & 0xF0) >> 4)};
        return crc8(t, 5, 0x31, 0x6C) == 0;
    }

    private static double temp12(int[] b) { return ((short) ((b[1] << 12) | (b[2] << 4)) >> 4) * 0.1; }

    // ------------------------------------------------------------------ Capteurs

    private List<Reading> runAll(int[] w, int[] g) {
        List<Reading> out = new ArrayList<>();
        if (w.length < 20) return out;
        ppm(w, g, 1000, 2000, 3000, 4800, 0, 0, this::rubicson, out);
        ppm(w, g, 972, 1932, 3000, 6000, 0, 0, this::solight, out);
        ppm(w, g, 1000, 2000, 3000, 5000, 0, 0, this::nexus, out);
        // Prologue et AlectoV1 partagent le meme decoupage ; Prologue n'a pas de controle : Alecto d'abord
        ppm(w, g, 2000, 4000, 7000, 10000, 0, 0, (b, o) -> { int n0 = o.size(); alectoV1(b, o); if (o.size() == n0) prologue(b, o); }, out);
        ppm(w, g, 2000, 4000, 0, 5000, 500, 750, this::infactory, out);
        ppm(w, g, 2000, 4000, 4400, 9400, 0, 0, this::esperanza, out);
        pwm(w, g, 252, 612, 860, 750, 62990, this::auriolHg02832, out);
        pwm(w, g, 500, 1500, 0, 0, 1200, 160, this::fineoffsetWh2, out);
        pwm(w, g, 208, 417, 833, 625, 1700, this::lacrosseTx141, out);
        manchesterZero(w, g, 440, 2400, this::oregonV21, out);
        manchesterZero(w, g, 500, 2400, this::ambientF007, out);
        dmc(w, g, 520, 1040, 4000, 240, this::hideki, out);
        return out;
    }

    private void rubicson(Bits bb, List<Reading> out) {
        int r = bb.repeated(3, 36);
        if (r < 0 || bb.bits(r) < 36 || bb.bits(r) > 38) return;
        int[] b = bb.bytes(r);
        if ((b[3] & 0xF0) != 0xF0 || !rubicsonCrc(b)) return;
        Reading x = new Reading();
        x.model = "Rubicson";
        x.id = b[0];
        x.batteryOk = (b[1] & 0x80) != 0;
        x.channel = ((b[1] & 0x30) >> 4) + 1;
        x.tempC = temp12(b);
        out.add(x);
    }

    private void solight(Bits bb, List<Reading> out) {
        int r = bb.repeated(3, 36);
        if (r < 0 || bb.bits(r) != 37) return;
        int[] b = bb.bytes(r);
        if ((b[3] & 0xF0) != 0xF0 || !rubicsonCrc(b)) return;
        Reading x = new Reading();
        x.model = "Solight-TE44";
        x.id = b[0];
        x.channel = (b[1] & 0x30) >> 4;
        x.tempC = temp12(b);
        out.add(x);
    }

    private void nexus(Bits bb, List<Reading> out) {
        int r = bb.repeated(3, 36);
        if (r < 0 || bb.bits(r) > 37) return;
        int[] b = bb.bytes(r);
        if ((b[3] & 0xF0) != 0xF0) return;
        if ((b[0] == 0 && b[2] == 0 && b[3] == 0) || (b[0] == 0xFF && b[2] == 0xFF && b[3] == 0xFF)) return;
        if ((b[1] & 0x30) == 0x30 || rubicsonCrc(b)) return;
        int hum = ((b[3] & 0x0F) << 4) | (b[4] >> 4);
        Reading x = new Reading();
        x.model = hum == 0 ? "Nexus-T" : "Nexus-TH";
        x.id = b[0];
        x.batteryOk = (b[1] & 0x80) != 0;
        x.channel = ((b[1] & 0x30) >> 4) + 1;
        x.tempC = temp12(b);
        if (hum != 0) x.humidity = hum;
        if (x.tempC < -50 || x.tempC > 80 || hum > 100) return;
        out.add(x);
    }

    private void prologue(Bits bb, List<Reading> out) {
        if (bb.bits(0) <= 8 && bb.bits(0) != 0) return;
        int r = bb.repeated(4, 36);
        if (r < 0 || bb.bits(r) > 37) return;
        int[] b = bb.bytes(r);
        if ((b[0] & 0xF0) != 0x90 && (b[0] & 0xF0) != 0x50) return;
        Reading x = new Reading();
        x.model = "Prologue-TH";
        x.id = ((b[0] & 0x0F) << 4) | (b[1] >> 4);
        x.batteryOk = (b[1] & 0x08) != 0;
        x.channel = (b[1] & 0x03) + 1;
        x.tempC = ((short) ((b[2] << 8) | (b[3] & 0xF0)) >> 4) * 0.1;
        int hum = ((b[3] & 0x0F) << 4) | (b[4] >> 4);
        if (hum != 0xCC && hum <= 100) x.humidity = hum; // 0xCC : pas de sonde d'humidite
        out.add(x);
    }

    private void infactory(Bits bb, List<Reading> out) {
        for (int r = 0; r < bb.count(); r++) {
            int l = bb.bits(r);
            if (l < 40 || l > 42) continue;
            int[] b = bb.bytes(r);
            int ch = b[4] & 0x03;
            if (ch == 0) continue;
            int[] m = {b[0], (b[1] & 0x0F) | ((b[4] & 0x0F) << 4), b[2], b[3]};
            int crc = crc4(m, 4, 0x13, 0) ^ (b[4] >> 4);
            if (crc != (b[1] >> 4)) continue;
            int hum = (b[3] & 0x0F) * 10 + (b[4] >> 4);
            double f = (((b[2] << 4) | (b[3] >> 4)) - 900) * 0.1;
            if (hum > 100 || f < -40 || f > 158) continue;
            Reading x = new Reading();
            x.model = "inFactory-TH";
            x.id = b[0];
            x.channel = ch;
            x.batteryOk = ((b[1] >> 2) & 1) == 0;
            x.tempC = fToC(f);
            x.humidity = hum;
            out.add(x);
            return;
        }
    }

    private void esperanza(Bits bb, List<Reading> out) {
        for (int r = 0; r < bb.count(); r++) {
            if (bb.bits(r) != 42) continue;
            int same = 0;
            for (int k = 0; k < bb.count(); k++) if (k != r && bb.same(r, k)) same++;
            if (same < 1) continue; // trame repetee exigee (CRC de 4 bits seulement)
            int[] b = bb.extract(r, 2, 40);
            int crc = crc4(b, 4, 0x3, 0) ^ (b[4] >> 4);
            if (crc != (b[4] & 0x0F)) continue;
            Reading x = new Reading();
            x.model = "Esperanza-EWS";
            x.id = b[0];
            x.channel = ((b[1] & 0x30) >> 4) + 1;
            x.batteryOk = (b[4] & 0x40) == 0;
            x.tempC = fToC((((b[2] & 0x0F) << 8) | (b[2] & 0xF0) | (b[1] & 0x0F)) * 0.1 - 90);
            x.humidity = ((b[3] & 0x0F) << 4) | ((b[3] & 0xF0) >> 4);
            if (x.humidity > 100) continue;
            out.add(x);
            return;
        }
    }

    private static boolean alectoChecksum(int[] b) {
        int csum = 0;
        for (int i = 0; i < 4; i++) { int t = reverse8(b[i]); csum += (t & 0xF) + ((t & 0xF0) >> 4); }
        csum = (b[1] & 0x7F) == 0x6C ? csum + 0x7 : 0xF - csum;
        csum = reverse8((csum & 0xF) << 4);
        return csum == (b[4] >> 4);
    }

    private void alectoV1(Bits bb, List<Reading> out) {
        // rtl_433 lit les rangees 1 a 6 (rangee 0 = synchro) ; on tolere une rangee de tete perdue
        for (int base = 0; base <= 2 && base + 5 < bb.count(); base++) {
            if (bb.bits(base) != 36) continue;
            int[][] r = new int[6][];
            for (int k = 0; k < 6; k++) r[k] = bb.bytes(base + k);
            if (r[0][0] != r[4][0] || r[1][0] != r[5][0] || (r[0][4] & 0xF) != 0 || (r[4][4] & 0xF) != 0 || r[4][0] == 0 || r[4][1] == 0) continue;
            if (!alectoChecksum(r[0]) || !alectoChecksum(r[4])) continue;
            int[] b = r[0];
            int type = (b[1] & 0x60) >> 5;
            boolean rain = (b[1] & 0x0F) == 0x0C;
            Reading x = new Reading();
            x.model = "AlectoV1";
            x.id = reverse8(b[0]);
            x.channel = (b[0] & 0xC) >> 2;
            x.batteryOk = (b[1] & 0x80) == 0;
            if (type == 3 && rain) {
                x.model = "AlectoV1-Rain";
                x.extra = String.format(Locale.ROOT, "%.1f mm", ((reverse8(b[3]) << 8) | reverse8(b[2])) * 0.25);
            } else if (type == 3) {
                continue; // vent : non teste dans rtl_433
            } else {
                if (r[1][0] != r[2][0] || r[2][0] != r[3][0] || r[3][0] != r[4][0] || r[4][0] != r[5][0]) continue;
                x.model = "AlectoV1-Temperature";
                x.tempC = ((short) ((reverse8(b[1]) & 0xF0) | (reverse8(b[2]) << 8)) >> 4) * 0.1;
                int h = reverse8(b[3]);
                int hum = (h >> 4) * 10 + (h & 0xF);
                if (hum > 100) continue;
                x.humidity = hum;
            }
            out.add(x);
            return;
        }
    }

    private void fineoffsetWh2(Bits bb, List<Reading> out) {
        int l = bb.bits(0);
        int[] b0 = bb.bytes(0), b;
        String model;
        if (l == 48 && b0[0] == 0xFF) { b = bb.extract(0, 8, 40); model = "Fineoffset-WH2"; }
        else if (l == 55 && b0[0] == 0xFE) { b = bb.extract(0, 7, 48); model = "Fineoffset-WH2A"; }
        else if (l == 49 && b0[0] == 0xFF && (b0[1] & 0x80) == 0x80) { b = bb.extract(0, 9, 40); model = "Fineoffset-TelldusProove"; }
        else return;
        if (b[4] != crc8(b, 4, 0x31, 0)) return;
        if ((b[0] >> 4) != 4) return;
        int t = ((b[1] & 0x0F) << 8) | b[2];
        if ((t & 0x800) != 0) t = -(t & 0x7FF);
        Reading x = new Reading();
        x.model = model;
        x.id = ((b[0] & 0x0F) << 4) | ((b[1] & 0xF0) >> 4);
        x.tempC = t * 0.1;
        if (b[3] <= 100) x.humidity = b[3];
        out.add(x);
    }

    private void lacrosseTx141(Bits bb, List<Reading> out) {
        bb.invert();
        int r = bb.repeated(bb.count() > 5 ? 5 : 3, 32);
        if (r < 0) r = bb.repeated(2, 64);
        if (r < 0 && bb.count() <= 4) {
            for (int k = 0; k < bb.count() && r < 0; k++) {
                int[] b = bb.bytes(k);
                if ((bb.bits(k) == 40 || bb.bits(k) == 41) && lfsrDigest8Reflect(b, 4, 0x31, 0xF4) == b[4]) r = k;
            }
        }
        if (r < 0) return;
        int l = bb.bits(r);
        int[] b = bb.bytes(r);
        Reading x = new Reading();
        if (l >= 64) {
            if ((b[0] >> 3) != 0x01 || crc8(b, 8, 0x31, 0) != 0) return;
            int type = b[3] & 0x0F, raw = (b[4] << 4) | (b[5] >> 4);
            x.model = "LaCrosse-TX141W";
            x.id = ((b[0] & 0x07) << 16) | (b[1] << 8) | b[2];
            x.batteryOk = (b[3] >> 7) == 0;
            x.channel = (b[3] & 0x30) >> 4;
            if (type == 1) { x.tempC = (raw - 500) * 0.1; x.humidity = ((b[5] & 0x0F) << 8) | b[6]; }
            else if (type == 2) x.extra = String.format(Locale.ROOT, Tr.t("vent %.1f km/h"), raw * 0.1);
            else return;
        } else if (l == 40 || l == 41) {
            if (l == 41 && bb.count() > 12) return;
            if (lfsrDigest8Reflect(b, 4, 0x31, 0xF4) != b[4]) return; // controle exige meme avec repetitions
            x.model = "LaCrosse-TX141TH";
            x.id = b[0];
            x.batteryOk = (b[1] >> 7) == 0;
            x.channel = (b[1] & 0x30) >> 4;
            x.tempC = ((((b[1] & 0x0F) << 8) | b[2]) - 500) * 0.1;
            x.humidity = b[3];
            if (x.id == 0 || x.humidity == 0 || x.humidity > 100 || x.tempC < -40 || x.tempC > 140) return;
        } else return; // TX141 sans controle (37 bits) : trop de fausses lectures (trames Auriol...)
        out.add(x);
    }

    private static int oregonTemp10(int[] m) {
        int t = (m[5] >> 4) * 100 + (m[4] & 0x0F) * 10 + ((m[4] >> 4) & 0x0F) + (m[5] & 0x07) * 1000;
        return (m[5] & 0x08) != 0 ? -t : t;
    }

    private static boolean oregonChecksum(int[] m, int idx) {
        int sum = 0;
        for (int i = 0; i < idx - 1; i += 2) { int v = m[i >> 1]; sum += (v >> 4) + (v & 0x0F); }
        int chk;
        if ((idx & 1) != 0) { sum += m[idx >> 1] >> 4; chk = (m[idx >> 1] & 0x0F) | (m[(idx + 1) >> 1] & 0xF0); }
        else chk = (m[idx >> 1] >> 4) | ((m[idx >> 1] & 0x0F) << 4);
        return (sum & 0xFF) == chk;
    }

    private void oregonV21(Bits bb, List<Reading> out) {
        for (int row = 0; row < bb.count(); row++) {
            if (bb.bits(row) < 100) continue;
            int[] b = bb.bytes(row);
            if (!((b[1] == 0x55 && b[2] == 0x55) || (b[1] == 0xAA && b[2] == 0xAA))) continue;
            int test = (b[3] << 24) | (b[4] << 16) | (b[5] << 8) | b[6];
            int start = -1;
            for (int pi = 0; pi < 8 && start < 0; pi++) {
                int mask = 0xFFFF0000 >>> pi, p1 = 0x55990000 >>> pi, p2 = 0xAA990000 >>> pi;
                if ((test & mask) == p1 || (test & mask) == p2) start = pi + 40;
            }
            if (start < 0) continue;
            // Manchester : paire 01 -> 1, 10 -> 0 ; arret sur une paire invalide
            int[] m = new int[24];
            int nb = 0;
            for (int p = start; p + 1 < bb.bits(row) && nb < 173; p += 2) {
                int a = bb.bit(row, p), c = bb.bit(row, p + 1);
                if (a == c) break;
                if (c == 1) m[nb >> 3] |= 0x80 >> (nb & 7);
                nb++;
            }
            for (int i = 0; i < m.length; i++) m[i] = reflect4(m[i]);
            int sensor = (m[0] << 8) | m[1];
            Reading x = new Reading();
            x.channel = (m[2] >> 4) & 0x0F;
            x.id = (m[2] & 0x0F) | (m[3] & 0xF0);
            x.batteryOk = ((m[3] >> 2) & 1) == 0;
            if (sensor == 0x1D20 || sensor == 0x1D30) {
                if (!((nb == 68 || nb == 76) && oregonChecksum(m, 15))) continue;
                x.model = sensor == 0x1D30 ? "Oregon-THGR968" : nb == 76 ? "Oregon-THGR122N" : "Oregon-THGR228N";
                x.tempC = oregonTemp10(m) / 10.0;
                x.humidity = (m[6] & 0x0F) * 10 + (m[6] >> 4);
            } else if (sensor == 0xEC40 && nb == 64) {
                if (!oregonChecksum(m, 12)) continue;
                if (((m[5] >> 4) & 0x0F) > 9 || (m[4] & 0x0F) > 9 || ((m[4] >> 4) & 0x0F) > 9) continue;
                x.model = "Oregon-THN132N";
                x.tempC = oregonTemp10(m) / 10.0;
                if (x.tempC > 70 || x.tempC < -50) continue;
            } else if (sensor == 0xEC40 && nb == 76) {
                if (!oregonChecksum(m, 12)) continue;
                x.model = "Oregon-THR228N";
                x.tempC = oregonTemp10(m) / 10.0;
            } else if (sensor == 0x5D53) {
                if (!(nb == 92 && oregonChecksum(m, 19))) continue;
                x.model = "Oregon-BTHGN129";
                x.tempC = oregonTemp10(m) / 10.0;
                x.humidity = (m[6] & 0x0F) * 10 + (m[6] >> 4);
                int hpa = ((m[7] & 0x0F) | (m[8] & 0xF0)) * 2 + (m[8] & 0x01) + 600;
                x.extra = hpa + " hPa";
            } else continue;
            out.add(x);
            return;
        }
    }

    private void ambientF007(Bits bb, List<Reading> out) {
        int[] pre = {0x01, 0x45}, inv = {0xFD, 0x45};
        for (int row = 0; row < bb.count(); row++) {
            for (int[] pat : new int[][]{pre, inv}) {
                int pos = 0;
                while ((pos = bb.search(row, pos, pat, 12)) + 8 + 48 <= bb.bits(row)) {
                    int[] b = bb.extract(row, pos + 8, 48);
                    if (b[5] == (lfsrDigest8(b, 5, 0x98, 0x3E) ^ 0x64)) {
                        double f = ((((b[2] & 0x0F) << 8) | b[3]) - 400) * 0.1;
                        if (b[4] <= 100 && f >= -40 && f < 344) {
                            Reading x = new Reading();
                            x.model = "Ambientweather-F007TH";
                            x.id = b[1];
                            x.batteryOk = (b[2] & 0x80) == 0;
                            x.channel = ((b[2] & 0x70) >> 4) + 1;
                            x.tempC = fToC(f);
                            x.humidity = b[4];
                            out.add(x);
                            return;
                        }
                    }
                    pos += 15;
                }
            }
        }
    }

    private void hideki(Bits bb, List<Reading> out) {
        for (int row = 0; row < bb.count(); row++) {
            int ul = (bb.bits(row) + 4) / 9;
            if (ul != 14 && ul != 10 && ul != 9 && ul != 8) continue;
            int type = ul;
            ul -= 1;
            int[] b = bb.bytes(row);
            int sync = (b[0] << 1) | (b[1] >> 7), startpos = -1;
            for (int i = 0; i < 4; i++) {
                if (sync == 0x0D) { startpos = 9 - i; break; }
                sync >>= 1;
            }
            if (startpos < 0) continue;
            int[] bi = new int[b.length];
            for (int i = 0; i < b.length; i++) bi[i] = ~b[i] & 0xFF;
            int[] pk = new int[ul];
            boolean bad = false;
            for (int i = 0; i < ul && !bad; i++) {
                int off = startpos + i * 9;
                pk[i] = ((bi[off / 8] << (off % 8)) | (bi[off / 8 + 1] >> (8 - off % 8))) & 0xFF;
                int par = (bi[off / 8 + 1] >> (7 - off % 8)) & 1;
                if (par != parity8(pk[i])) bad = true;
            }
            if (bad) continue;
            int xr = 0;
            for (int i = 0; i < ul - 1; i++) xr ^= pk[i];
            if (xr != 0 || crc8(pk, ul, 0x07, 0) != 0) continue;
            for (int i = 0; i < ul; i++) pk[i] = reverse8(pk[i]);
            if (((pk[1] >> 1) & 0x1F) + 2 != ul) continue;
            Reading x = new Reading();
            int ch = (pk[0] >> 5) & 0x0F;
            x.channel = ch >= 5 ? ch - 1 : ch;
            x.id = pk[0] & 0x0F;
            int t = (pk[4] & 0x0F) * 100 + ((pk[3] & 0xF0) >> 4) * 10 + (pk[3] & 0x0F);
            if (((pk[4] >> 7) & 1) == 0) t = -t;
            x.batteryOk = ((pk[4] >> 6) & 1) == 1;
            if (type == 10) {
                x.model = "Hideki-TS04";
                x.tempC = t * 0.1;
                x.humidity = ((pk[5] & 0xF0) >> 4) * 10 + (pk[5] & 0x0F);
            } else if (type == 14) {
                x.model = "Hideki-Wind";
                x.tempC = t * 0.1;
                int speed = (pk[8] & 0x0F) * 100 + (pk[7] >> 4) * 10 + (pk[7] & 0x0F);
                x.extra = String.format(Locale.ROOT, Tr.t("vent %.1f km/h"), speed * 0.1 * 1.609344);
            } else if (type == 8) {
                x.model = "Hideki-Temperature";
                x.tempC = t * 0.1;
            } else {
                x.model = "Hideki-Rain";
                x.batteryOk = ((pk[1] >> 6) & 1) == 1;
                x.extra = String.format(Locale.ROOT, Tr.t("pluie %.1f mm"), ((pk[4] << 8) | pk[3]) * 0.7);
            }
            out.add(x);
            return;
        }
    }

    private void auriolHg02832(Bits bb, List<Reading> out) {
        bb.invert();
        for (int r = 0; r < bb.count(); r++) {
            if (bb.bits(r) != 40) continue;
            int[] b = bb.bytes(r);
            int d0 = b[0] ^ b[1] ^ b[2] ^ b[3];
            if ((crc8(new int[]{d0}, 1, 0x31, 0x53) ^ b[4]) != 0) continue;
            Reading x = new Reading();
            x.model = "Auriol-HG02832";
            x.id = b[0];
            x.humidity = b[1];
            x.batteryOk = (b[2] >> 7) == 0;
            x.channel = ((b[2] & 0x30) >> 4) + 1;
            x.tempC = ((short) (((b[2] & 0x0F) << 12) | (b[3] << 4)) >> 4) * 0.1;
            if (x.humidity > 100) continue;
            out.add(x);
            return;
        }
        bb.invert();
    }
}
