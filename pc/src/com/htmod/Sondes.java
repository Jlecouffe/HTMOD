/*
 * Port Java des decodeurs de radiosondes de HTCommander (dossier lib/radiosonde ;
 * Ylian Saint-Hilaire, Apache-2.0 ; derives des decodeurs C de rs1729/radiosonde_auto_rx, zilog80).
 * Familles : RS41, DFM (06/09/17), M10, M20, iMet-1/4, LMS6, MRZ-H1 (Meteo-Radiy).
 */
package com.htmod;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

final class Sondes {

    /** Fixe GPS decode, commun a toutes les familles. */
    static final class Fix {
        String type;
        String id;
        int frameNumber;
        double lat, lon, alt, hSpeed, vSpeed, heading;
        int sats;
        long timeUtcMs;
        Double tempC;
        /** Trame valide mais sans position GPS (sonde au sol, pas encore de fix) : pas d'epingle sur la carte. */
        boolean noGps;

        String key() { return id != null && !id.isEmpty() ? id : type; }
    }

    private static final long GPS_EPOCH_MS = 315964800000L; // 1980-01-06T00:00:00Z

    static long gpsToMs(long week, long towMs) {
        return GPS_EPOCH_MS + week * 604800000L + towMs;
    }

    static long utcMs(int y, int mo, int d, int h, int mi, int s, int ms) {
        Calendar c = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        c.clear();
        c.setLenient(true);
        c.set(y, mo - 1, d, h, mi, s);
        c.set(Calendar.MILLISECOND, ms);
        return c.getTimeInMillis();
    }

    /** Date du jour (UTC) + heure du jour, pour les familles qui ne transmettent pas la date. */
    static long todayAt(int h, int mi, int s) {
        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        return utcMs(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1, now.get(Calendar.DAY_OF_MONTH), h, mi, s, 0);
    }

    static double headingDeg(double vE, double vN) {
        double d = Math.atan2(vE, vN) * 180 / Math.PI;
        return d < 0 ? d + 360 : d;
    }

    // ------------------------------------------------------------------
    // Filtre adapte commun (meme algorithme dans tous les demodulateurs Dart) :
    // DC-block + sommes prefixees, correlation du motif de synchro, pics locaux,
    // affinage du debit symbole a partir de l'espacement median des pics.
    // ------------------------------------------------------------------

    static final class Prep {
        final double[] prefix;
        /** Sommes cumulees des carres (energie locale, recherche M10/M20). */
        final double[] prefix2;
        final double std;
        final int n;

        Prep(short[] pcm, int n) {
            this.n = n;
            double mean = 0;
            for (int i = 0; i < n; i++) mean += pcm[i];
            mean /= n;
            prefix = new double[n + 1];
            prefix2 = new double[n + 1];
            double sumSq = 0;
            for (int i = 0; i < n; i++) {
                double v = pcm[i] - mean;
                prefix[i + 1] = prefix[i] + v;
                prefix2[i + 1] = prefix2[i] + v * v;
                sumSq += v * v;
            }
            std = sumSq > 0 ? Math.sqrt(sumSq / n) : 1.0;
        }
    }

    static final class Peaks {
        int[] pos = new int[0];
        int[] pol = new int[0];
        double sps;
    }

    static int round(double v) { return (int) Math.round(v); }

    static Peaks findPeaks(Prep p, double[] tmpl, double sps, int frameUnits, double thr) {
        return findPeaks(p, tmpl, sps, frameUnits, thr, false);
    }

    /**
     * local : score normalise par l'energie de la fenetre de l'entete (correlation normalisee, -1..1) au
     * lieu de l'ecart-type global. Indispensable pour les sondes en salves (M10/M20 : 0,17 s de trame par
     * seconde) : entre les salves, le souffle FM est bien plus fort que le signal et l'ecart-type global
     * ecrasait le score des vraies trames sous le seuil.
     */
    static Peaks findPeaks(Prep p, double[] tmpl, double sps, int frameUnits, double thr, boolean local) {
        Peaks out = new Peaks();
        out.sps = sps;
        int hlen = tmpl.length;
        int hdrSpan = (int) Math.ceil(hlen * sps);
        int lastOffset = p.n - hdrSpan - 1;
        if (lastOffset <= 0 || p.std <= 0) return out;
        double[] score = new double[lastOffset];
        double norm = 1.0 / (hlen * sps * p.std);
        double[] pre = p.prefix;
        for (int off = 0; off < lastOffset; off++) {
            double acc = 0;
            for (int j = 0; j < hlen; j++) {
                int s = round(off + j * sps);
                int e = round(off + (j + 1) * sps);
                acc += tmpl[j] * (pre[e] - pre[s]);
            }
            if (local) {
                int e = round(off + hlen * sps);
                double span = e - off, energy = p.prefix2[e] - p.prefix2[off];
                score[off] = energy > 0 ? acc / Math.sqrt(span * energy) : 0;
            } else {
                score[off] = acc * norm;
            }
        }
        int minGap = round(frameUnits * sps * 0.5);
        int window = round(sps * 2);
        int[] peaks = new int[16];
        int[] pols = new int[16];
        int np = 0;
        for (int i = 1; i < lastOffset - 1; i++) {
            double a = Math.abs(score[i]);
            if (a < thr) continue;
            boolean isMax = true;
            int lo = i - window < 0 ? 0 : i - window;
            int hi = i + window >= lastOffset ? lastOffset - 1 : i + window;
            for (int k = lo; k <= hi; k++) {
                if (Math.abs(score[k]) > a) { isMax = false; break; }
            }
            if (!isMax) continue;
            if (np > 0 && (i - peaks[np - 1]) < minGap) {
                if (a > Math.abs(score[peaks[np - 1]])) {
                    peaks[np - 1] = i;
                    pols[np - 1] = score[i] >= 0 ? 1 : -1;
                }
                continue;
            }
            if (np == peaks.length) {
                peaks = Arrays.copyOf(peaks, np * 2);
                pols = Arrays.copyOf(pols, np * 2);
            }
            peaks[np] = i;
            pols[np] = score[i] >= 0 ? 1 : -1;
            np++;
        }
        out.pos = Arrays.copyOf(peaks, np);
        out.pol = Arrays.copyOf(pols, np);
        if (np == 0 || local) return out; // salves isolees (M10/M20) : pas de trames contigues pour recaler le debit
        double target = frameUnits * sps;
        int[] diffs = new int[np];
        int nd = 0;
        for (int i = 1; i < np; i++) {
            int d = peaks[i] - peaks[i - 1];
            if (d > target * 0.8 && d < target * 1.2) diffs[nd++] = d;
        }
        if (nd > 0) {
            Arrays.sort(diffs, 0, nd);
            double r = (double) diffs[nd / 2] / frameUnits;
            if (Math.abs(r / sps - 1) < 0.02) out.sps = r; // ecart d'horloge plausible seulement (sinon faux pics)
        }
        return out;
    }

    static double[] signs(String bits) {
        double[] r = new double[bits.length()];
        for (int i = 0; i < r.length; i++) r[i] = bits.charAt(i) == '1' ? 1.0 : -1.0;
        return r;
    }

    // ================================================================== RS41

    static final int[] RS41_MASK = {
        0x96, 0x83, 0x3E, 0x51, 0xB1, 0x49, 0x08, 0x98, 0x32, 0x05, 0x59, 0x0E, 0xF9, 0x44, 0xC6, 0x26,
        0x21, 0x60, 0xC2, 0xEA, 0x79, 0x5D, 0x6D, 0xA1, 0x54, 0x69, 0x47, 0x0C, 0xDC, 0xE8, 0x5C, 0xF1,
        0xF7, 0x76, 0x82, 0x7F, 0x07, 0x99, 0xA2, 0x2C, 0x93, 0x7C, 0x30, 0x63, 0xF5, 0x10, 0x2E, 0x61,
        0xD0, 0xBC, 0xB4, 0xB6, 0x06, 0xAA, 0xF4, 0x23, 0x78, 0x6E, 0x3B, 0xAE, 0xBF, 0x7B, 0x4C, 0xC1,
    };
    static final String RS41_HEADER_BITS = "0000100001101101010100111000100001000100011010010100100000011111";
    static final int[] RS41_DEWHITENED_HEADER = {0x86, 0x35, 0xF4, 0x40, 0x93, 0xDF, 0x1A, 0x60};

    static final class Rs41 {
        private static final int FRAME_BYTES = 320, FRAME_BITS = 2560, FRAME_LEN = 518;
        private final int sampleRate;
        private final double[] tmpl = signs(RS41_HEADER_BITS);
        private final ReedSolomon rs = new ReedSolomon(24, 0);

        Rs41(int sampleRate) { this.sampleRate = sampleRate; }

        List<int[]> demodulate(Prep p) {
            List<int[]> frames = new ArrayList<>();
            double sps = (double) sampleRate / 4800;
            if (p.n < Math.ceil(FRAME_BITS * sps)) return frames;
            Peaks pk = findPeaks(p, tmpl, sps, FRAME_BITS, 0.5, true); // 1 trame/s : salves, comme M10
            for (int i = 0; i < pk.pos.length; i++) {
                int[] f = slice(p, pk.pos[i], pk.sps, pk.pol[i]);
                if (f != null) frames.add(f);
            }
            return frames;
        }

        private int[] slice(Prep p, int p0, double sps, int pol) {
            int[] frame = new int[FRAME_BYTES];
            for (int byteIdx = 0; byteIdx < FRAME_BYTES; byteIdx++) {
                int b = 0;
                for (int bit = 0; bit < 8; bit++) {
                    int j = byteIdx * 8 + bit;
                    int s = round(p0 + j * sps);
                    int e = round(p0 + (j + 1) * sps);
                    if (s < 0 || e > p.n || e <= s) return null;
                    double v = pol * (p.prefix[e] - p.prefix[s]);
                    if (v >= 0) b |= 1 << bit;
                }
                frame[byteIdx] = b ^ RS41_MASK[byteIdx % RS41_MASK.length];
            }
            for (int i = 0; i < RS41_DEWHITENED_HEADER.length; i++) {
                if (frame[i] != RS41_DEWHITENED_HEADER[i]) return null;
            }
            return frame;
        }

        Fix decode(int[] in) {
            if (in.length < FRAME_BYTES) return null;
            int[] f = new int[FRAME_LEN];
            System.arraycopy(in, 0, f, 0, Math.min(in.length, FRAME_LEN));
            rsEcc(f);
            if (!crcOk(f, 0x039, 0x7928)) return null;
            StringBuilder id = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                int b = f[0x03D + i];
                if (b < 0x20 || b > 0x7E) return null;
                id.append((char) b);
            }
            int frnr = f[0x03B] | (f[0x03C] << 8);
            if (!crcOk(f, 0x112, 0x7B15)) return null;
            double x = i32(f, 0x114) / 100.0, y = i32(f, 0x118) / 100.0, z = i32(f, 0x11C) / 100.0;
            if (x == 0 && y == 0 && z == 0) return null;
            final double a = 6378137.0, bb = 6356752.31424518;
            final double a2b2 = a * a - bb * bb, e2 = a2b2 / (a * a), ee2 = a2b2 / (bb * bb);
            double lam = Math.atan2(y, x);
            double pp = Math.sqrt(x * x + y * y);
            double t = Math.atan2(z * a, pp * bb);
            double st = Math.sin(t), ct = Math.cos(t);
            double phi = Math.atan2(z + ee2 * bb * st * st * st, pp - e2 * a * ct * ct * ct);
            double sphi = Math.sin(phi);
            double r = a / Math.sqrt(1 - e2 * sphi * sphi);
            double alt = pp / Math.cos(phi) - r;
            if (alt < -1000 || alt > 80000) return null;
            double vx = i16(f, 0x120) / 100.0, vy = i16(f, 0x122) / 100.0, vz = i16(f, 0x124) / 100.0;
            double vN = -vx * Math.sin(phi) * Math.cos(lam) - vy * Math.sin(phi) * Math.sin(lam) + vz * Math.cos(phi);
            double vE = -vx * Math.sin(lam) + vy * Math.cos(lam);
            double vU = vx * Math.cos(phi) * Math.cos(lam) + vy * Math.cos(phi) * Math.sin(lam) + vz * Math.sin(phi);
            if (!crcOk(f, 0x093, 0x7C1E)) return null;
            int week = f[0x095] | (f[0x096] << 8);
            long itow = u32(f, 0x097);
            if (week <= 0) return null;
            Fix fx = new Fix();
            fx.type = "RS41";
            fx.id = id.toString();
            fx.frameNumber = frnr;
            fx.lat = phi * 180 / Math.PI;
            fx.lon = lam * 180 / Math.PI;
            fx.alt = alt;
            fx.hSpeed = Math.sqrt(vN * vN + vE * vE);
            fx.vSpeed = vU;
            fx.heading = headingDeg(vE, vN);
            fx.sats = f[0x126];
            fx.timeUtcMs = gpsToMs(week, itow);
            return fx;
        }

        private void rsEcc(int[] f) {
            final int R = 24, K = 231, PAR = 8, MSG = 56;
            int[] cw1 = new int[255], cw2 = new int[255];
            for (int i = 0; i < R; i++) {
                cw1[i] = f[PAR + i];
                cw2[i] = f[PAR + R + i];
            }
            for (int i = 0; i < K; i++) {
                cw1[R + i] = f[MSG + 2 * i];
                cw2[R + i] = f[MSG + 2 * i + 1];
            }
            int e1 = rs.decode(cw1), e2 = rs.decode(cw2);
            if (e1 < 0 && e2 < 0) return;
            if (e1 >= 0) {
                for (int i = 0; i < R; i++) f[PAR + i] = cw1[i];
                for (int i = 0; i < K; i++) f[MSG + 2 * i] = cw1[R + i];
            }
            if (e2 >= 0) {
                for (int i = 0; i < R; i++) f[PAR + R + i] = cw2[i];
                for (int i = 0; i < K; i++) f[MSG + 2 * i + 1] = cw2[R + i];
            }
        }

        private static int crc16(int[] d, int start, int len) {
            int rem = 0xFFFF;
            for (int i = 0; i < len; i++) {
                rem ^= d[start + i] << 8;
                for (int j = 0; j < 8; j++) {
                    rem = (rem & 0x8000) != 0 ? ((rem << 1) ^ 0x1021) & 0xFFFF : (rem << 1) & 0xFFFF;
                }
            }
            return rem;
        }

        private static boolean crcOk(int[] f, int pos, int pck) {
            if (((pck >> 8) & 0xFF) != f[pos]) return false;
            int len = f[pos + 1];
            if (pos + len + 4 > f.length) return false;
            int crc = f[pos + 2 + len] | (f[pos + 3 + len] << 8);
            return crc == crc16(f, pos + 2, len);
        }

        private static long u32(int[] f, int p) {
            return (f[p] & 0xFFL) | ((f[p + 1] & 0xFFL) << 8) | ((f[p + 2] & 0xFFL) << 16) | ((f[p + 3] & 0xFFL) << 24);
        }

        private static int i32(int[] f, int p) { return (int) u32(f, p); }

        private static int i16(int[] f, int p) { return (short) (f[p] | (f[p + 1] << 8)); }
    }

    // ================================================================== DFM

    static final class Dfm {
        private static final int FRAME_SYMBOLS = 560, FRAME_BITS = 280, HEADER = 0x45CF;
        private final int sampleRate;
        private final double[] tmpl = signs("10011010100110010101101001010101");

        Dfm(int sampleRate) { this.sampleRate = sampleRate; }

        List<int[]> demodulate(Prep p) {
            List<int[]> frames = new ArrayList<>();
            double sps = (double) sampleRate / 2500;
            if (p.n < Math.ceil(FRAME_SYMBOLS * sps)) return frames;
            Peaks pk = findPeaks(p, tmpl, sps, FRAME_SYMBOLS, 0.35);
            for (int i = 0; i < pk.pos.length; i++) {
                int[] f = slice(p, pk.pos[i], pk.sps, pk.pol[i]);
                if (f != null) frames.add(f);
            }
            return frames;
        }

        private int[] slice(Prep p, int p0, double sps, int pol) {
            double[] syms = new double[FRAME_SYMBOLS];
            for (int j = 0; j < FRAME_SYMBOLS; j++) {
                int s = round(p0 + j * sps);
                int e = round(p0 + (j + 1) * sps);
                if (s < 0 || e > p.n || e <= s) return null;
                syms[j] = (p.prefix[e] - p.prefix[s]) / (e - s);
            }
            int[] bits = new int[FRAME_BITS];
            for (int i = 0; i < FRAME_BITS; i++) {
                double d = pol * (syms[2 * i + 1] - syms[2 * i]);
                bits[i] = d >= 0 ? 1 : 0;
            }
            int hdr = 0;
            for (int i = 0; i < 16; i++) hdr = (hdr << 1) | bits[i];
            return hdr == HEADER ? bits : null;
        }

        // --- Decodeur a etat (port de dfm_decoder.dart / dfm09mod.c) ---
        private static final int[][] H = {
            {0, 1, 1, 1, 1, 0, 0, 0},
            {1, 0, 1, 1, 0, 1, 0, 0},
            {1, 1, 0, 1, 0, 0, 1, 0},
            {1, 1, 1, 0, 0, 0, 0, 1},
        };
        private static final int[] HE = {0x7, 0xB, 0xD, 0xE, 0x8, 0x4, 0x2, 0x1};
        private static final int[] ID_FR = {0, 1, 2, 3, 4, 8};

        private int frnr = 0, sondeTyp = 0;
        private long sn6 = 0, sn = 0;
        private String sondeId = "", dfmType = "";
        private int posmode = 2;
        private int maxCh = 0, nulCh = 0, snCh = 0, chXbit = 0;
        private long snX = 0;
        private final long[] chX = {0, 0};
        private final double[] meas24 = new double[9];
        private final int[] cfgchk24 = new int[9];
        private int cfgchk = 0, ptuOut = 0;
        private char sensorTyp = 'T';
        private double rf = 220e3;
        private int frameCounter = 0;
        private final double[] pckTs = new double[9];
        private double sek = 0, lat = 0, lon = 0, alt = 0, dir = 0, horiV = 0, vertV = 0;
        private int jahr = 0, monat = 0, tag = 0, std = 0, min = 0, nSV = 0, nPRN = 0;

        {
            Arrays.fill(pckTs, -1e9);
        }

        Fix decode(int[] frame) {
            if (frame.length < FRAME_BITS) return null;
            frameCounter++;
            int hdr = 0;
            for (int i = 0; i < 16; i++) hdr = (hdr << 1) | (frame[i] & 1);
            if (hdr != HEADER) return null;
            int[] conf = decodeBlock(frame, 16, 7);
            int[] dat1 = decodeBlock(frame, 72, 13);
            int[] dat2 = decodeBlock(frame, 176, 13);
            confOut(conf);
            Fix out = null;
            Fix f1 = datOut(dat1);
            if (f1 != null) out = f1;
            Fix f2 = datOut(dat2);
            if (f2 != null) out = f2;
            return out;
        }

        private static int[] decodeBlock(int[] frame, int offset, int l) {
            int[] block = new int[8 * l];
            for (int j = 0; j < 8; j++) {
                for (int i = 0; i < l; i++) block[8 * i + j] = frame[offset + l * j + i] & 1;
            }
            int[] sym = new int[4 * l];
            for (int i = 0; i < l; i++) {
                correct(block, 8 * i);
                for (int j = 0; j < 4; j++) sym[4 * i + j] = block[8 * i + j];
            }
            return sym;
        }

        private static void correct(int[] code, int off) {
            int synval = 0;
            for (int i = 0; i < 4; i++) {
                int v = 0;
                for (int j = 0; j < 8; j++) v ^= H[i][j] & code[off + j];
                synval |= v << (3 - i);
            }
            if (synval != 0) {
                for (int j = 0; j < 8; j++) {
                    if (synval == HE[j]) {
                        code[off + j] ^= 1;
                        break;
                    }
                }
            }
        }

        private static long bits2val(int[] bits, int start, int len) {
            long v = 0;
            for (int j = 0; j < len; j++) v = (v << 1) | (bits[start + j] & 1);
            return v;
        }

        private static double fl24(long d) {
            long p = (d >> 20) & 0xF;
            long val = d & 0xFFFFF;
            return val / (double) (1L << p);
        }

        private void resetCfgchk() {
            Arrays.fill(cfgchk24, 0);
            cfgchk = 0;
            ptuOut = 0;
        }

        private void confOut(int[] conf) {
            int confId = (int) bits2val(conf, 0, 4);
            if (confId > 4 && bits2val(conf, 8, 20) == 0) nulCh = (int) bits2val(conf, 0, 8);
            if (confId > 5 && confId > maxCh && bits2val(conf, 4, 4) == 0xC) maxCh = confId;
            if (confId > 5 && (confId == (nulCh >> 4) + 1 || confId == maxCh)) {
                int sn2Ch = (int) bits2val(conf, 0, 8);
                int ch = (sn2Ch >> 4) & 0xF;
                if ((nulCh & 0x58) == 0x58) {
                    long s6 = bits2val(conf, 4, 24);
                    if (s6 == sn6 && s6 != 0) {
                        sondeTyp = 0x100 | ch;
                        ptuOut = 6;
                        sondeId = "ID" + Integer.toHexString(ch & 0xF) + ":"
                                + Long.toHexString(sn6).toUpperCase(Locale.ROOT);
                    } else {
                        sondeTyp = 0;
                        resetCfgchk();
                    }
                    sn6 = s6;
                } else if ((sn2Ch & 0xF) == 0xC || (sn2Ch & 0xF) == 0x0) {
                    long val = bits2val(conf, 8, 20);
                    int hl = (int) (val & 0xF);
                    if (hl < 2) {
                        if (snCh != ch) {
                            chXbit = 0;
                            chX[0] = 0;
                            chX[1] = 0;
                            resetCfgchk();
                        }
                        snCh = ch;
                        chX[hl] = (val >> 4) & 0xFFFF;
                        chXbit |= 1 << hl;
                        if (chXbit == 3) {
                            long s = (chX[0] << 16) | chX[1];
                            if (s == snX || snX == 0) {
                                sondeTyp = 0x100 | ch;
                                sn = s;
                                ptuOut = 0;
                                if (ch >= 0xA && ch <= 0xD) ptuOut = ch;
                                if (sn6 == 0 || (sondeTyp & 0xF) >= 0xA) {
                                    sondeId = "ID" + Integer.toHexString(sondeTyp & 0xF) + ":" + sn;
                                }
                            } else {
                                sondeTyp = 0;
                                resetCfgchk();
                            }
                            snX = s;
                            chXbit = 0;
                        }
                    }
                }
            }
            if (confId >= 0 && confId <= 8) {
                cfgchk24[confId] = 1;
                meas24[confId] = fl24(bits2val(conf, 4, 24));
                cfgchk = 0;
                if (ptuOut >= 0x5) {
                    cfgchk = cfgchk24[0] * cfgchk24[1] * cfgchk24[2] * cfgchk24[3] * cfgchk24[4] * cfgchk24[5];
                }
                if (ptuOut >= 0x7) cfgchk *= cfgchk24[6] * cfgchk24[7];
                if (ptuOut >= 0x8) cfgchk *= cfgchk24[8];
            }
            sensorTyp = 'T';
            rf = 220e3;
            switch (sondeTyp & 0xF) {
                case 0x6: dfmType = "DFM06"; break;
                case 0x7: case 0x8: dfmType = sn6 != 0 ? "DFM06P" : "PS15"; break;
                case 0xA: dfmType = "DFM09"; break;
                case 0xB: dfmType = "DFM17"; break;
                case 0xC: dfmType = sensorTyp == 'P' ? "DFM09P" : "DFM17"; break;
                case 0xD: dfmType = "DFM17P"; break;
                default: dfmType = ""; break;
            }
        }

        private Double getTemp() {
            if (cfgchk == 0 || ptuOut == 0) return null;
            double f = meas24[0], f1 = meas24[3], f2 = meas24[4];
            if (sensorTyp == 'P') {
                f = meas24[1];
                f1 = meas24[5];
                f2 = meas24[6];
            }
            final double b0 = 3260.0, t0 = 25 + 273.15, r0 = 5.0e3;
            double g = f2 / rf;
            double r = (f - f1) / g;
            if (f * f1 * f2 == 0) r = 0;
            if (r <= 0) return null;
            double t = 1 / (1 / t0 + 1 / b0 * Math.log(r / r0));
            double c = t - 273.15;
            return c < -270.0 ? null : c;
        }

        private Fix datOut(int[] dat) {
            int frId = (int) bits2val(dat, 48, 4);
            if (frId > 8) return null;
            pckTs[frId] = frameCounter;
            if (frId == 0) {
                int mode = (int) bits2val(dat, 16, 8);
                posmode = (mode > 1 && mode < 5) ? mode : -1;
                frnr = (int) bits2val(dat, 24, 8);
            }
            if (posmode <= 2) {
                if (frId == 1) {
                    long prn = bits2val(dat, 0, 32);
                    nPRN = Long.bitCount(prn);
                    sek = bits2val(dat, 32, 16) / 1000.0;
                }
                if (frId == 2) {
                    lat = (int) bits2val(dat, 0, 32) / 1e7;
                    horiV = (short) bits2val(dat, 32, 16) / 1e2;
                }
                if (frId == 3) {
                    lon = (int) bits2val(dat, 0, 32) / 1e7;
                    dir = (bits2val(dat, 32, 16) & 0xFFFF) / 1e2;
                }
                if (frId == 4) {
                    alt = (int) bits2val(dat, 0, 32) / 1e2;
                    vertV = (short) bits2val(dat, 32, 16) / 1e2;
                }
            } else if (posmode == 3 || posmode == 4) {
                if (frId == 0) {
                    sek = bits2val(dat, 0, 16) / 1000.0;
                    horiV = (short) bits2val(dat, 32, 16) / 1e2;
                }
                if (frId == 1) {
                    lat = (int) bits2val(dat, 0, 32) / 1e7;
                    dir = (bits2val(dat, 32, 16) & 0xFFFF) / 1e2;
                }
                if (frId == 2) {
                    lon = (int) bits2val(dat, 0, 32) / 1e7;
                    vertV = (short) bits2val(dat, 32, 16) / 1e2;
                }
                if (frId == 3) alt = (int) bits2val(dat, 0, 32) / 1e2;
            }
            if (frId == 8) {
                jahr = (int) bits2val(dat, 0, 12);
                monat = (int) bits2val(dat, 12, 4);
                tag = (int) bits2val(dat, 16, 5);
                std = (int) bits2val(dat, 21, 5);
                min = (int) bits2val(dat, 26, 6);
                nSV = (int) bits2val(dat, 32, 8);
                return tryEmit();
            }
            return null;
        }

        private Fix tryEmit() {
            double t8 = pckTs[8];
            for (int i : ID_FR) if (t8 - pckTs[i] >= 6.0) return null;
            if (lat == 0 && lon == 0) return null;
            if (jahr < 2000 || monat < 1 || monat > 12 || tag < 1 || tag > 31) return null;
            if (Math.abs(lat) > 90 || Math.abs(lon) > 180) return null;
            int secWhole = (int) Math.floor(sek);
            int ms = (int) Math.round((sek - secWhole) * 1e6) / 1000;
            Fix fx = new Fix();
            fx.type = dfmType.isEmpty() ? "DFM" : dfmType;
            fx.id = sondeId;
            fx.frameNumber = frnr;
            fx.lat = lat;
            fx.lon = lon;
            fx.alt = alt;
            fx.hSpeed = horiV;
            fx.vSpeed = vertV;
            fx.heading = dir;
            fx.sats = nSV != 0 ? nSV : nPRN;
            fx.timeUtcMs = utcMs(jahr, monat, tag, std, min, Math.max(0, Math.min(59, secWhole)), Math.max(0, Math.min(999, ms)));
            fx.tempC = getTemp();
            return fx;
        }
    }

    // ================================================================== M10 / M20

    /** Modem commun M10/M20 : Manchester + differentiel, octets MSB en premier. */
    static final class M10Modem {
        private final int sampleRate, chipRate, frameBytes, sync0, sync1;
        private final double[] tmpl;

        M10Modem(int sampleRate, int chipRate, int frameBytes, int sync0, int sync1) {
            this.sampleRate = sampleRate;
            this.chipRate = chipRate;
            this.frameBytes = frameBytes;
            this.sync0 = sync0;
            this.sync1 = sync1;
            double[] chips = new double[32];
            int prev = 0, c = 0;
            int[] bytes = {sync0, sync1};
            for (int by : bytes) {
                for (int k = 7; k >= 0; k--) {
                    int outBit = (by >> k) & 1;
                    int r = outBit == 1 ? prev : 1 - prev;
                    prev = r;
                    chips[c++] = r == 1 ? -1 : 1;
                    chips[c++] = r == 1 ? 1 : -1;
                }
            }
            tmpl = chips;
        }

        List<int[]> demodulate(Prep p) {
            List<int[]> frames = new ArrayList<>();
            int frameBits = frameBytes * 8, frameChips = frameBits * 2;
            double sps = (double) sampleRate / chipRate;
            if (p.n < Math.ceil(frameChips * sps)) return frames;
            Peaks pk = findPeaks(p, tmpl, sps, frameChips, 0.5, true);
            int len = frameBytes - 2; // CRC en fin de trame (M10 : 0x63, M20 : 0x44)
            for (int i = 0; i < pk.pos.length; i++) {
                // calage fin : quelques echantillons autour du pic (moins de 2 echantillons par demi-bit a 32 kHz)
                for (int dp : new int[]{0, -1, 1, -2, 2}) {
                    int[] f = slice(p, pk.pos[i] + dp, pk.sps, pk.pol[i]);
                    if (f != null && ((f[len] << 8) | f[len + 1]) == checkM10(f, len)) { frames.add(f); break; }
                }
            }
            return frames;
        }

        private int[] slice(Prep p, int p0, double sps, int pol) {
            int frameBits = frameBytes * 8;
            int[] raw = new int[frameBits];
            for (int i = 0; i < frameBits; i++) {
                int s1 = round(p0 + (2 * i) * sps);
                int m = round(p0 + (2 * i + 1) * sps);
                int e = round(p0 + (2 * i + 2) * sps);
                if (s1 < 0 || e > p.n || m <= s1 || e <= m) return null;
                double c1 = (p.prefix[m] - p.prefix[s1]) / (m - s1);
                double c2 = (p.prefix[e] - p.prefix[m]) / (e - m);
                raw[i] = (pol * (c2 - c1)) >= 0 ? 1 : 0;
            }
            int[] frame = new int[frameBytes];
            int prev = 0;
            int[] out = new int[frameBits];
            for (int i = 0; i < frameBits; i++) {
                out[i] = raw[i] == prev ? 1 : 0;
                prev = raw[i];
            }
            for (int byteIdx = 0; byteIdx < frameBytes; byteIdx++) {
                int b = 0;
                for (int k = 0; k < 8; k++) b = (b << 1) | out[byteIdx * 8 + k];
                frame[byteIdx] = b;
            }
            if (frame[0] != sync0 || frame[1] != sync1) return null;
            return frame;
        }
    }

    static int checkM10(int[] msg, int len) {
        int c = 0;
        for (int i = 0; i < len; i++) {
            int b = msg[i];
            int c1 = c & 0xFF;
            b = ((b >> 1) | ((b & 1) << 7)) & 0xFF;
            b ^= (b >> 2) & 0xFF;
            int t6 = (c & 1) ^ ((c >> 2) & 1) ^ ((c >> 4) & 1);
            int t7 = ((c >> 1) & 1) ^ ((c >> 3) & 1) ^ ((c >> 5) & 1);
            int t = (c & 0x3F) | (t6 << 6) | (t7 << 7);
            int s = (c >> 7) & 0xFF;
            s ^= (s >> 2) & 0xFF;
            c = ((c1 << 8) | ((b ^ t ^ s) & 0xFF)) & 0xFFFF;
        }
        return c & 0xFFFF;
    }

    static int i32be(int[] f, int p) { return (f[p] << 24) | (f[p + 1] << 16) | (f[p + 2] << 8) | f[p + 3]; }

    static long u32be(int[] f, int p) { return i32be(f, p) & 0xFFFFFFFFL; }

    static int i16be(int[] f, int p) { return (short) ((f[p] << 8) | f[p + 1]); }

    static int wnro(int week) {
        if (week > 4000) return -1;
        return week < 1304 ? week + 1024 : week;
    }

    private static String pad(long v, int n) {
        String s = Long.toString(v);
        StringBuilder sb = new StringBuilder();
        for (int i = s.length(); i < n; i++) sb.append('0');
        return sb.append(s).toString();
    }

    static Fix decodeM10(int[] f) {
        if (f.length < 101 || f[0] != 0x64 || f[1] != 0x9F) return null;
        int cs = (f[0x63] << 8) | f[0x64];
        if (cs != checkM10(f, 0x63)) return null;
        int week = wnro((f[0x20] << 8) | f[0x21]);
        if (week < 0) return null;
        double b60 = (1 << 30) / 90.0;
        double lat = i32be(f, 0x0E) / b60, lon = i32be(f, 0x12) / b60, alt = i32be(f, 0x16) / 1000.0;
        if (lat == 0 && lon == 0) return null;
        if (alt < -1000 || alt > 80000) return null;
        double vE = i16be(f, 0x04) / 200.0, vN = i16be(f, 0x06) / 200.0, vU = i16be(f, 0x08) / 200.0;
        int b2 = f[0x5D + 2];
        int w = f[0x5D + 3] | (f[0x5D + 4] << 8);
        String id = Integer.toHexString((b2 >> 4) & 0xF).toUpperCase(Locale.ROOT) + pad(b2 & 0xF, 2) + " "
                + Integer.toHexString(f[0x5D] & 0xF).toUpperCase(Locale.ROOT) + " "
                + ((w >> 13) & 0x7) + pad(w & 0x1FFF, 4);
        Fix fx = new Fix();
        fx.type = "M10";
        fx.id = id;
        fx.lat = lat;
        fx.lon = lon;
        fx.alt = alt;
        fx.hSpeed = Math.sqrt(vE * vE + vN * vN);
        fx.vSpeed = vU;
        fx.heading = headingDeg(vE, vN);
        fx.sats = f[0x1E];
        fx.timeUtcMs = gpsToMs(week, u32be(f, 0x0A));
        fx.noGps = fx.sats == 0 && Math.abs(lat) >= 89.9999; // valeur par defaut avant le premier fix
        return fx;
    }

    static Fix decodeM20(int[] f) {
        if (f.length < 70 || f[0] != 0x45 || f[1] != 0x20) return null;
        int cs = (f[0x44] << 8) | f[0x45];
        if (cs != checkM10(f, 0x44)) return null;
        int week = wnro((f[0x1A] << 8) | f[0x1B]);
        if (week < 0) return null;
        int gpssec = (f[0x0F] << 16) | (f[0x10] << 8) | f[0x11];
        if (gpssec / 86400 > 6) return null;
        double lat = i32be(f, 0x1C) / 1e6, lon = i32be(f, 0x20) / 1e6;
        double alt = ((f[0x08] << 16) | (f[0x09] << 8) | f[0x0A]) / 100.0;
        if (lat == 0 && lon == 0) return null;
        if (alt < -1000 || alt > 80000) return null;
        double vE = i16be(f, 0x0B) / 100.0, vN = i16be(f, 0x0D) / 100.0, vU = i16be(f, 0x18) / 100.0;
        int sn24 = (f[0x14] << 16) | (f[0x13] << 8) | f[0x12];
        int ym = sn24 & 0x7F;
        String id = (ym / 12) + pad((ym % 12) + 1, 2) + "-" + (((sn24 >> 7) & 0x7) + 1) + "-"
                + ((sn24 >> 23) & 0x1) + pad((sn24 >> 10) & 0x1FFF, 4);
        Fix fx = new Fix();
        fx.type = "M20";
        fx.id = id;
        fx.lat = lat;
        fx.lon = lon;
        fx.alt = alt;
        fx.hSpeed = Math.sqrt(vE * vE + vN * vN);
        fx.vSpeed = vU;
        fx.heading = headingDeg(vE, vN);
        fx.timeUtcMs = gpsToMs(week, gpssec * 1000L);
        return fx;
    }

    // ================================================================== iMet (Bell-202 AFSK)

    /**
     * iMet (Bell 202 : 1200 bauds, 1200 Hz = 1, 2200 Hz = 0, serie 8N1 LSB d'abord). Energie des deux tons sur
     * une fenetre glissante d'UN bit (deux bits etalaient les transitions), centree ; puis lecteur serie :
     * front de start, lecture au milieu de chaque bit, stop a 1. Valide sur l'echantillon iMet-1 de HTCommander
     * (11 positions en 10,7 s ; l'ancien decoupage par longueurs de paliers n'en trouvait aucune).
     */
    static int[] imetDemodulate(short[] pcm, int n, int sampleRate) {
        double bitlen = sampleRate / 1200.0;
        int win = (int) Math.round(bitlen);
        if (n < win * 12) return new int[0];
        double mean = 0;
        for (int i = 0; i < n; i++) mean += pcm[i];
        mean /= n;
        double[] x = new double[n];
        for (int i = 0; i < n; i++) x[i] = (pcm[i] - mean) / 32768.0;
        byte[] d = new byte[n];
        double f1I = 0, f1Q = 0, f2I = 0, f2Q = 0;
        double twoPi = 2 * Math.PI;
        int half = win / 2;
        for (int i = 0; i < n; i++) {
            double xi = x[i];
            double x0 = i >= win ? x[i - win] : 0.0;
            double a1 = twoPi * frac(2200.0 * i / sampleRate);
            double a2 = twoPi * frac(1200.0 * i / sampleRate);
            double b1 = twoPi * frac(2200.0 * (i - win) / sampleRate);
            double b2 = twoPi * frac(1200.0 * (i - win) / sampleRate);
            f1I += xi * Math.cos(a1) - x0 * Math.cos(b1);
            f1Q += -xi * Math.sin(a1) + x0 * Math.sin(b1);
            f2I += xi * Math.cos(a2) - x0 * Math.cos(b2);
            f2Q += -xi * Math.sin(a2) + x0 * Math.sin(b2);
            int j = i - half; // decision attribuee au centre de la fenetre
            if (j >= 0) d[j] = (byte) ((f2I * f2I + f2Q * f2Q) >= (f1I * f1I + f1Q * f1Q) ? 1 : 0);
        }
        int[] bytes = new int[n / win / 10 + 1];
        int nbytes = 0;
        int last = n - half - 1;
        int i = 0;
        while (i + (int) Math.ceil(10 * bitlen) < last) {
            if (d[i] == 1 && d[i + 1] == 0) {
                double c = i + 1 + bitlen / 2;
                if (d[(int) c] == 0 && d[(int) (c + 9 * bitlen)] == 1) {
                    int by = 0;
                    for (int k = 0; k < 8; k++) if (d[(int) (c + (k + 1) * bitlen)] == 1) by |= 1 << k;
                    if (nbytes == bytes.length) bytes = Arrays.copyOf(bytes, nbytes * 2);
                    bytes[nbytes++] = by;
                    i = (int) (c + 9 * bitlen);
                    continue;
                }
            }
            i++;
        }
        return Arrays.copyOf(bytes, nbytes);
    }

    private static double frac(double v) { return v - Math.floor(v); }

    static List<Fix> imetDecode(int[] b) {
        List<Fix> out = new ArrayList<>();
        int n = b.length;
        int i = 0;
        while (i < n - 1) {
            if (b[i] != 0x01) {
                i++;
                continue;
            }
            int consumed = imetPacket(b, i, b[i + 1], out);
            i += consumed > 0 ? consumed : 1;
        }
        return out;
    }

    private static int imetPacket(int[] b, int pos, int pktId, List<Fix> out) {
        int crcOff;
        switch (pktId) {
            case 0x02:
            case 0x05:
                crcOff = pktId == 0x02 ? 0x10 : 0x1C;
                if (pos + crcOff + 2 > b.length || !imetCrcOk(b, pos, crcOff)) return 0;
                Fix f = imetGps(b, pos, pktId);
                if (f != null) out.add(f);
                return crcOff + 2;
            case 0x01:
            case 0x04:
                crcOff = pktId == 0x01 ? 0x0C : 0x12;
                if (pos + crcOff + 2 > b.length || !imetCrcOk(b, pos, crcOff)) return 0;
                return crcOff + 2;
            case 0x03:
                int nData = pos + 2 < b.length ? b[pos + 2] : 0;
                int crcLen = 3 + nData;
                if (pos + crcLen + 2 > b.length || !imetCrcOk(b, pos, crcLen)) return 0;
                return crcLen + 2;
            default:
                return 0;
        }
    }

    private static boolean imetCrcOk(int[] b, int pos, int len) {
        int stored = (b[pos + len] << 8) | b[pos + len + 1];
        int rem = 0x1D0F;
        for (int i = 0; i < len; i++) {
            rem ^= b[pos + i] << 8;
            for (int j = 0; j < 8; j++) rem = (rem & 0x8000) != 0 ? ((rem << 1) ^ 0x1021) & 0xFFFF : (rem << 1) & 0xFFFF;
        }
        return stored == rem;
    }

    private static double f32le(int[] b, int p) {
        if (p + 4 > b.length) return Double.NaN;
        return Float.intBitsToFloat(b[p] | (b[p + 1] << 8) | (b[p + 2] << 16) | (b[p + 3] << 24));
    }

    private static Fix imetGps(int[] b, int pos, int pktId) {
        double lat = f32le(b, pos + 0x02), lon = f32le(b, pos + 0x06);
        int alt = ((b[pos + 0x0B] << 8) | b[pos + 0x0A]) - 5000;
        int sats = b[pos + 0x0C];
        if (Double.isNaN(lat) || Double.isNaN(lon)) return null;
        if (Math.abs(lat) > 90 || Math.abs(lon) > 180 || (lat == 0 && lon == 0)) return null;
        int tOff = pktId == 0x02 ? 0x0D : 0x19;
        int hr = b[pos + tOff], mi = b[pos + tOff + 1], se = b[pos + tOff + 2];
        if (hr > 23 || mi > 59 || se > 60) return null;
        Fix fx = new Fix();
        fx.type = "iMet";
        fx.id = "";
        fx.lat = lat;
        fx.lon = lon;
        fx.alt = alt;
        fx.sats = sats;
        if (pktId == 0x05) {
            double vE = f32le(b, pos + 0x0D), vN = f32le(b, pos + 0x11);
            fx.vSpeed = f32le(b, pos + 0x15);
            fx.hSpeed = Math.sqrt(vE * vE + vN * vN);
            fx.heading = headingDeg(vE, vN);
        }
        fx.timeUtcMs = todayAt(hr, mi, se);
        return fx;
    }

    // ================================================================== LMS6

    static final int[] POLY_A = {1, 0, 0, 1, 1, 1, 1};
    static final int[] POLY_B = {1, 1, 0, 1, 1, 0, 1};
    static final int CONV_M = 6;

    static int[] convEncode(int[] bits) {
        int len = bits.length;
        int[] raw = new int[2 * len];
        for (int k = 0; k < len; k++) {
            int cA = 0, cB = 0;
            for (int j = 0; j <= CONV_M; j++) {
                int idx = k - CONV_M + j;
                int b = idx >= 0 ? bits[idx] : 0;
                cA ^= b & POLY_A[j];
                cB ^= b & POLY_B[j];
            }
            raw[2 * k] = cA;
            raw[2 * k + 1] = cB;
        }
        return raw;
    }

    static int[] convDeconv(int[] raw) {
        int total = raw.length;
        int[] bits = new int[total / 2 + CONV_M + 1];
        int n = 0;
        while (2 * (CONV_M + n) + 1 < total) {
            int p0 = raw[2 * (CONV_M + n)], p1 = raw[2 * (CONV_M + n) + 1];
            int bitA = 0, bitB = 0;
            for (int j = 0; j < CONV_M; j++) {
                bitA ^= bits[n + j] & POLY_A[j];
                bitB ^= bits[n + j] & POLY_B[j];
            }
            if ((bitA ^ p0) == POLY_A[CONV_M] && (bitB ^ p1) == POLY_B[CONV_M]) {
                bits[n + CONV_M] = 1;
            } else if ((bitA ^ p0) == 0 && (bitB ^ p1) == 0) {
                bits[n + CONV_M] = 0;
            } else {
                return null;
            }
            n++;
        }
        return Arrays.copyOf(bits, n + CONV_M);
    }

    static final class Lms6 {
        static final int[] SYNC = {0x00, 0x58, 0xF3, 0x3F, 0xB8};
        private static final int BLOCK_BITS = 260 * 8 * 2;
        private final int sampleRate;
        private final double[] tmpl;
        private final ReedSolomon rs = new ReedSolomon(32, 112, 0x187, 2, 11);

        Lms6(int sampleRate) {
            this.sampleRate = sampleRate;
            int[] msg = new int[SYNC.length * 8];
            for (int i = 0; i < SYNC.length; i++) for (int k = 0; k < 8; k++) msg[i * 8 + k] = (SYNC[i] >> k) & 1;
            int[] raw = convEncode(msg);
            int len = Math.min(64, raw.length);
            tmpl = new double[len];
            for (int i = 0; i < len; i++) tmpl[i] = (raw[i] ^ (i & 1)) == 1 ? 1.0 : -1.0;
        }

        List<int[]> demodulate(Prep p) {
            List<int[]> blocks = new ArrayList<>();
            double sps = (double) sampleRate / 4800;
            if (p.n < Math.ceil(BLOCK_BITS * sps)) return blocks;
            Peaks pk = findPeaks(p, tmpl, sps, BLOCK_BITS, 0.35);
            for (int q = 0; q < pk.pos.length; q++) {
                int[] bits = new int[BLOCK_BITS];
                boolean ok = true;
                for (int i = 0; i < BLOCK_BITS; i++) {
                    int s = round(pk.pos[q] + i * pk.sps);
                    int e = round(pk.pos[q] + (i + 1) * pk.sps);
                    if (s < 0 || e > p.n || e <= s) { ok = false; break; }
                    bits[i] = pk.pol[q] * (p.prefix[e] - p.prefix[s]) >= 0 ? 1 : 0;
                }
                if (ok) blocks.add(bits);
            }
            return blocks;
        }

        Fix decode(int[] transmitted) {
            if (transmitted.length < 4000) return null;
            int[] raw = new int[transmitted.length];
            for (int i = 0; i < raw.length; i++) raw[i] = transmitted[i] ^ (i & 1);
            int[] msg = convDeconv(raw);
            if (msg == null || msg.length / 8 < 260) return null;
            int[] block = new int[260];
            for (int i = 0; i < 260; i++) {
                int b = 0;
                for (int k = 0; k < 8; k++) if (msg[i * 8 + k] == 1) b |= 1 << k;
                block[i] = b;
            }
            for (int i = 0; i < 5; i++) if (block[i] != SYNC[i]) return null;
            int[] cw = new int[255];
            for (int j = 0; j < 255; j++) cw[254 - j] = block[5 + j];
            if (rs.decode(cw) < 0) return null;
            for (int j = 0; j < 255; j++) block[5 + j] = cw[254 - j];
            int[] f = Arrays.copyOfRange(block, 5, 5 + 223);
            if (f[0] != 0x24 || f[1] != 0x54) return null;
            int crc = (f[221] << 8) | f[222];
            int rem = 0;
            for (int i = 0; i < 221; i++) {
                rem ^= f[i] << 8;
                for (int j = 0; j < 8; j++) rem = (rem & 0x8000) != 0 ? ((rem << 1) ^ 0x1021) & 0xFFFF : (rem << 1) & 0xFFFF;
            }
            if (crc != rem) return null;
            final int ofs = 4;
            int sn = i32be(f, ofs) & 0xFFFFFF;
            int frnr = (f[ofs + 4] << 8) | f[ofs + 5];
            long tow = u32be(f, ofs + 6);
            long gpssec = tow / 1000, ms = tow % 1000, sod = gpssec % 86400;
            double b60 = (1 << 30) / 90.0;
            double lat = i32be(f, ofs + 0x0E) / b60, lon = i32be(f, ofs + 0x12) / b60, alt = i32be(f, ofs + 0x16) / 1000.0;
            if (lat == 0 && lon == 0) return null;
            if (alt < -400 || alt > 60000) return null;
            double vE = i24be(f, ofs + 0x1A) / 1e3, vN = i24be(f, ofs + 0x1D) / 1e3, vU = i24be(f, ofs + 0x20) / 1e3;
            Fix fx = new Fix();
            fx.type = "LMS6";
            fx.id = sn != 0 ? Integer.toString(sn) : "";
            fx.frameNumber = frnr;
            fx.lat = lat;
            fx.lon = lon;
            fx.alt = alt;
            fx.hSpeed = Math.sqrt(vE * vE + vN * vN);
            fx.vSpeed = vU;
            fx.heading = headingDeg(vE, vN);
            fx.timeUtcMs = todayAt((int) (sod / 3600), (int) ((sod % 3600) / 60), (int) (sod % 60 + (ms >= 500 ? 1 : 0)));
            return fx;
        }

        private static int i24be(int[] f, int p) {
            int v = (f[p] << 16) | (f[p + 1] << 8) | f[p + 2];
            return v >= 0x800000 ? v - 0x1000000 : v;
        }
    }

    // ================================================================== Moniteur

    private final int sampleRate;
    private final Dfm dfm;
    private final Rs41 rs41;
    private final M10Modem m10, m20;
    private final Lms6 lms6;
    private final Mrz mrz;

    Sondes(int sampleRate) {
        this.sampleRate = sampleRate;
        dfm = new Dfm(sampleRate);
        rs41 = new Rs41(sampleRate);
        m10 = new M10Modem(sampleRate, 9615, 101, 0x64, 0x9F);
        m20 = new M10Modem(sampleRate, 9600, 70, 0x45, 0x20);
        lms6 = new Lms6(sampleRate);
        mrz = new Mrz(sampleRate);
    }

    /** Passe le tampon dans toutes les familles ; retourne les fixes valides. */
    List<Fix> decode(short[] pcm, int n) {
        List<Fix> out = new ArrayList<>();
        if (n < sampleRate / 2) return out;
        Prep p = new Prep(pcm, n);
        for (int[] bits : dfm.demodulate(p)) {
            Fix f = dfm.decode(bits);
            if (f != null) out.add(f);
        }
        for (int[] fr : rs41.demodulate(p)) {
            Fix f = rs41.decode(fr);
            if (f != null) out.add(f);
        }
        for (int[] fr : m10.demodulate(p)) {
            Fix f = decodeM10(fr);
            if (f != null) out.add(f);
        }
        for (int[] fr : m20.demodulate(p)) {
            Fix f = decodeM20(fr);
            if (f != null) out.add(f);
        }
        int[] imetBytes = imetDemodulate(pcm, n, sampleRate);
        if (imetBytes.length > 0) out.addAll(imetDecode(imetBytes));
        for (int[] blk : lms6.demodulate(p)) {
            Fix f = lms6.decode(blk);
            if (f != null) out.add(f);
        }
        out.addAll(mrz.decode(p));
        return out;
    }

    // ================================================================== MRZ-H1 (Meteo-Radiy)

    /**
     * Meteo-Radiy MRZ-H1 (d'apres rs1729 mp3h1mod.c) : FSK 2400 chips/s, Manchester (1200 bits/s), en-tete de
     * 44 chips, trame de 51 octets « AA BF 35 ... » (bits MSB d'abord, champs petit-boutiens) emise 6 fois,
     * CRC-16 inverse (0xA001, init FFFF) sur 45 octets (position ECEF en cm) ou 42 (variante lat/lon 1e-6).
     * Numero de serie : sous-trames 0xC / 0xD de la configuration (memorise entre les tampons).
     */
    static final class Mrz {
        static final String HEADER = "100110011001100110011001100110011001" + "10101010";
        private static final int FRAME_BYTES = 51, BITS = 8 + FRAME_BYTES * 8;
        private final int sampleRate;
        private final double[] tmpl = signs(HEADER);
        private long snC, snD;

        Mrz(int sampleRate) { this.sampleRate = sampleRate; }

        List<Fix> decode(Prep p) {
            List<Fix> out = new ArrayList<>();
            double sps = sampleRate / 2399.0;
            if (p.n < Math.ceil(BITS * 2 * sps)) return out;
            Peaks pk = findPeaks(p, tmpl, sps, BITS * 2, 0.6, true);
            String last = null;
            for (int i = 0; i < pk.pos.length; i++) {
                for (int dp : new int[]{0, -1, 1, -2, 2, -3, 3}) {
                    int[] f = slice(p, pk.pos[i] + dp, sps, pk.pol[i]);
                    if (f == null) continue;
                    int crclen = u16le(f, 30) == 0xFFFF ? 42 : 45;
                    if (crc(f, 3, crclen) != u16le(f, crclen + 3)) continue;
                    cfg(f, crclen == 45 ? 0 : -3);
                    String key = Arrays.toString(Arrays.copyOf(f, crclen + 5));
                    if (!key.equals(last)) { // chaque trame est repetee
                        Fix fx = fix(f, crclen == 42);
                        if (fx != null) out.add(fx);
                        last = key;
                    }
                    break;
                }
            }
            return out;
        }

        /** Bits Manchester a partir du debut de l'en-tete ; null si l'entete AA BF n'est pas retrouvee. */
        private int[] slice(Prep p, int p0, double sps, int pol) {
            int[] bits = new int[BITS];
            for (int k = 0; k < BITS; k++) {
                int a = round(p0 + 2 * k * sps), m = round(p0 + (2 * k + 1) * sps), e = round(p0 + (2 * k + 2) * sps);
                if (a < 0 || e > p.n || m <= a || e <= m) return null;
                double c1 = (p.prefix[m] - p.prefix[a]) / (m - a), c2 = (p.prefix[e] - p.prefix[m]) / (e - m);
                bits[k] = pol * (c1 - c2) >= 0 ? 1 : 0; // Manchester : 10 -> 1, 01 -> 0
            }
            int[] f = new int[FRAME_BYTES];
            for (int b = 0; b < FRAME_BYTES; b++) {
                int v = 0;
                for (int i = 0; i < 8; i++) v = (v << 1) | bits[8 + b * 8 + i];
                f[b] = v;
            }
            return f[0] == 0xAA && f[1] == 0xBF ? f : null;
        }

        private static int u16le(int[] f, int p) { return f[p] | (f[p + 1] << 8); }

        private static int i32le(int[] f, int p) { return f[p] | (f[p + 1] << 8) | (f[p + 2] << 16) | (f[p + 3] << 24); }

        private static int crc(int[] f, int start, int len) {
            int rem = 0xFFFF;
            for (int i = 0; i < len; i++) {
                rem ^= f[start + i];
                for (int j = 0; j < 8; j++) rem = (rem & 1) != 0 ? (rem >> 1) ^ 0xA001 : rem >> 1;
            }
            return rem & 0xFFFF;
        }

        private void cfg(int[] f, int ofs) {
            int sub = f[3] & 0xF;
            long v = (f[44 + ofs] | (f[45 + ofs] << 8) | (f[46 + ofs] << 16) | ((long) f[47 + ofs] << 24)) & 0xFFFFFFFFL;
            if (sub == 0xC) snC = v;
            if (sub == 0xD) snD = v;
        }

        private Fix fix(int[] f, boolean latlon) {
            Fix fx = new Fix();
            fx.type = "MRZ";
            fx.id = snC > 0 && snD > 0 ? "MRZ-" + snC + "-" + snD : "";
            if (latlon) {
                fx.lat = i32le(f, 7) * 1e-6;
                fx.lon = i32le(f, 11) * 1e-6;
                fx.alt = i32le(f, 15) * 1e-2;
                fx.hSpeed = (short) u16le(f, 19) / 100.0;
                fx.heading = u16le(f, 21) / 100.0;
                fx.sats = f[23];
            } else {
                double x = i32le(f, 8) / 100.0, y = i32le(f, 12) / 100.0, z = i32le(f, 16) / 100.0;
                if (x == 0 && y == 0 && z == 0) { x = 6378137.0; } // aucune position : traitee comme la position par defaut
                final double a = 6378137.0, bb = 6356752.31424518;
                final double a2b2 = a * a - bb * bb, e2 = a2b2 / (a * a), ee2 = a2b2 / (bb * bb);
                double lam = Math.atan2(y, x), pp = Math.sqrt(x * x + y * y), t = Math.atan2(z * a, pp * bb);
                double st = Math.sin(t), ct = Math.cos(t);
                double phi = Math.atan2(z + ee2 * bb * st * st * st, pp - e2 * a * ct * ct * ct);
                double sphi = Math.sin(phi);
                fx.alt = pp / Math.cos(phi) - a / Math.sqrt(1 - e2 * sphi * sphi);
                fx.lat = Math.toDegrees(phi);
                fx.lon = Math.toDegrees(lam);
                double vx = (short) u16le(f, 20) / 100.0, vy = (short) u16le(f, 22) / 100.0, vz = (short) u16le(f, 24) / 100.0;
                double vN = -vx * Math.sin(phi) * Math.cos(lam) - vy * Math.sin(phi) * Math.sin(lam) + vz * Math.cos(phi);
                double vE = -vx * Math.sin(lam) + vy * Math.cos(lam);
                fx.vSpeed = vx * Math.cos(phi) * Math.cos(lam) + vy * Math.cos(phi) * Math.sin(lam) + vz * Math.sin(phi);
                fx.hSpeed = Math.sqrt(vN * vN + vE * vE);
                fx.heading = headingDeg(vE, vN);
                fx.sats = f[26];
            }
            // position par defaut avant le premier fix : (6378137, 0, 0) m en ECEF, soit 0/0 au niveau de la mer
            fx.noGps = Math.abs(fx.lat) < 1e-6 && Math.abs(fx.lon) < 1e-6;
            if (!fx.noGps && (fx.alt < -1000 || fx.alt > 80000)) return null;
            fx.timeUtcMs = todayAt(f[4], f[5], f[6]);
            return fx;
        }
    }
}
