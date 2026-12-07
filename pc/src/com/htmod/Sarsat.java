/*
 * Port Java des decodeurs SARSAT 406 MHz v1g de HTCommander
 * (sarsat_1g_demodulator.dart, sarsat_1g_decoder.dart, sarsat_country_codes.dart ;
 * Ylian Saint-Hilaire, Apache-2.0 ; derives de dec406_v1g.c de F4EHY).
 */
package com.htmod;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Sarsat {

    static final int P_UNKNOWN = 0, P_STD_LOC = 1, P_NAT_LOC = 2, P_USER = 3, P_TEST = 4,
            P_ELT_DT = 5, P_RLS = 6, P_SHIP_SEC = 7;

    /** Trame v1g decodee. */
    static final class Frame {
        int length;
        boolean crc1Ok, crc2Ok;
        int corrections1, corrections2;
        int countryCode, protocolCode, protocol;
        String hexId, identification;
        boolean hasPosition;
        double latitude, longitude;
        boolean isTest;
        int[] bits;

        String protocolName() {
            switch (protocol) {
                case P_STD_LOC: return "Standard Location";
                case P_NAT_LOC: return "National Location";
                case P_USER: return "User / User-Location";
                case P_TEST: return "Test";
                case P_ELT_DT: return "ELT(DT) Location";
                case P_RLS: return "RLS Location";
                case P_SHIP_SEC: return "Ship Security";
                default: return "Unknown";
            }
        }

        String key() {
            StringBuilder sb = new StringBuilder(bits.length);
            for (int b : bits) sb.append(b);
            return sb.toString();
        }

        String rawHex() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < bits.length; i += 4) {
                int nib = 0;
                for (int j = 0; j < 4; j++) {
                    nib <<= 1;
                    if (i + j < bits.length) nib |= bits[i + j] & 1;
                }
                sb.append(Integer.toHexString(nib).toUpperCase(Locale.ROOT));
            }
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ Decodeur

    private static final int[] G1 = {1, 0, 0, 1, 1, 0, 1, 1, 0, 1, 1, 0, 0, 1, 1, 1, 1, 0, 0, 0, 1, 1};
    private static final int[] G2 = {1, 0, 1, 0, 1, 0, 0, 1, 1, 1, 0, 0, 1};
    private static final int[] FSYNC_NORMAL = {0, 0, 0, 1, 0, 1, 1, 1, 1};
    private static final int[] FSYNC_SELFTEST = {0, 1, 1, 0, 1, 0, 0, 0, 0};

    private static long getBits(int[] s, int start, int len) {
        long v = 0;
        for (int i = 0; i < len; i++) v = (v << 1) | (s[start + i] & 1);
        return v;
    }

    private static int crcRemainder(int[] s, int[] g, int startBit, int endBit, int glen) {
        int[] div = new int[glen];
        int i = startBit;
        for (int j = 0; j < glen; j++) div[j] = s[i + j] & 1;
        while (i < endBit) {
            for (int j = 0; j < glen; j++) div[j] ^= g[j];
            while (div[0] == 0 && i < endBit) {
                for (int j = 0; j < glen - 1; j++) div[j] = div[j + 1];
                div[glen - 1] = (i < endBit - 1) ? (s[i + glen] & 1) : 0;
                i++;
            }
        }
        int sum = 0;
        for (int d : div) sum += d;
        return sum;
    }

    private static int crc(int[] s, int which) {
        return which == 1 ? crcRemainder(s, G1, 24, 85, 22) : crcRemainder(s, G2, 106, 132, 13);
    }

    private static int correct(int[] s, int which, int lo, int hi) {
        if (crc(s, which) == 0) return 0;
        for (int i = lo; i <= hi; i++) {
            s[i] ^= 1;
            if (crc(s, which) == 0) return 1;
            s[i] ^= 1;
        }
        for (int i = lo; i <= hi; i++) {
            s[i] ^= 1;
            for (int j = i + 1; j <= hi; j++) {
                s[j] ^= 1;
                if (crc(s, which) == 0) return 2;
                s[j] ^= 1;
            }
            s[i] ^= 1;
        }
        for (int i = lo; i <= hi; i++) {
            s[i] ^= 1;
            for (int j = i + 1; j <= hi; j++) {
                s[j] ^= 1;
                for (int k = j + 1; k <= hi; k++) {
                    s[k] ^= 1;
                    if (crc(s, which) == 0) return 3;
                    s[k] ^= 1;
                }
                s[j] ^= 1;
            }
            s[i] ^= 1;
        }
        return -1;
    }

    private static boolean matches(int[] bits, int off, int[] pat) {
        for (int i = 0; i < pat.length; i++) if (bits[off + i] != pat[i]) return false;
        return true;
    }

    static boolean hasSync(int[] bits) {
        if (bits.length < 24) return false;
        for (int i = 0; i < 15; i++) if (bits[i] != 1) return false;
        return matches(bits, 15, FSYNC_NORMAL) || matches(bits, 15, FSYNC_SELFTEST);
    }

    static Frame decode(int[] bits, int len) {
        if (len != 112 && len != 144) return null;
        int[] work = new int[144];
        System.arraycopy(bits, 0, work, 0, len);

        int c1 = correct(work, 1, 24, 105);
        boolean crc1Ok = c1 >= 0;
        int c2 = 0;
        boolean crc2Ok = true;
        if (len == 144) {
            long userCode = getBits(work, 36, 3);
            boolean isOrbitography = work[25] == 1 && userCode == 0;
            if (!isOrbitography) {
                c2 = correct(work, 2, 106, 131);
                crc2Ok = c2 >= 0;
            }
        }

        Frame f = new Frame();
        f.length = len;
        f.crc1Ok = crc1Ok;
        f.crc2Ok = crc2Ok;
        f.corrections1 = c1;
        f.corrections2 = c2;
        f.countryCode = (int) getBits(work, 26, 10);
        f.protocolCode = (int) getBits(work, 36, 4);
        f.isTest = matches(work, 15, FSYNC_SELFTEST);
        f.protocol = classify(work, len, f.protocolCode);
        f.identification = identify(work, f.protocol, f.protocolCode);
        double[] pos = position(work, len, f.protocol);
        if (pos != null) {
            f.hasPosition = true;
            f.latitude = pos[0];
            f.longitude = pos[1];
        }
        f.hexId = hex15(work, f.protocol);
        f.bits = new int[len];
        System.arraycopy(work, 0, f.bits, 0, len);
        return f;
    }

    private static int classify(int[] s, int len, int code) {
        int protocolFlag = s[25];
        if (len == 112) {
            if (protocolFlag != 1) return P_UNKNOWN;
            return (code & 0x7) == 7 ? P_TEST : P_USER;
        }
        if (protocolFlag == 0) {
            switch (code) {
                case 2: case 3: case 4: case 5: case 6: case 7: return P_STD_LOC;
                case 8: case 10: case 11: return P_NAT_LOC;
                case 9: return P_ELT_DT;
                case 12: return P_SHIP_SEC;
                case 13: return P_RLS;
                case 14: case 15: return P_TEST;
                default: return P_UNKNOWN;
            }
        }
        return P_USER;
    }

    private static String hex(long v, int pad) {
        String h = Long.toHexString(v).toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (int i = h.length(); i < pad; i++) sb.append('0');
        return sb.append(h).toString();
    }

    private static String identify(int[] s, int proto, int code) {
        if (proto == P_STD_LOC || proto == P_SHIP_SEC) {
            long idData = getBits(s, 40, 24);
            switch (code) {
                case 2:
                case 12:
                    return "MMSI last6: " + ((idData >> 4) & 0xFFFFF);
                case 3:
                    return "Aircraft " + hex(idData & 0xFFFFFF, 6);
                case 4: case 6: case 7:
                    return "TAC: " + ((idData >> 14) & 0x3FF) + ", Serial: " + (idData & 0x3FFF);
                case 5:
                    return "Operator: " + hex((idData >> 9) & 0x7FFF, 0) + ", Serial: " + (idData & 0x1FF);
                default:
                    return "ID: " + hex(idData, 0);
            }
        }
        if (proto == P_ELT_DT) {
            if (getBits(s, 40, 2) == 0) return "Aircraft " + hex(getBits(s, 42, 24), 6);
            return "ID not available";
        }
        return "";
    }

    private static String hex15(int[] s, int proto) {
        long idHi = 0, idLo = 0;
        for (int i = 25; i <= 84; i++) {
            long bit = s[i] & 1;
            idHi = (idHi << 1) | (idLo >> 31);
            idLo = ((idLo << 1) | bit) & 0xFFFFFFFFL;
        }
        idHi &= 0x0FFFFFFFL;
        switch (proto) {
            case P_STD_LOC:
            case P_SHIP_SEC:
                idLo = (idLo & 0xFFE00000L) | 0x000FFBFFL;
                break;
            case P_NAT_LOC:
                idLo = (idLo & 0xF8000000L) | 0x03F81FE0L;
                break;
            case P_RLS:
            case P_ELT_DT:
                idLo = (idLo & 0xFFF80000L) | 0x0003FDFFL;
                break;
            default:
                break;
        }
        return hex(idHi, 7) + hex(idLo, 8);
    }

    private static double[] position(int[] s, int len, int proto) {
        if (proto == P_STD_LOC || proto == P_SHIP_SEC) {
            double lat = getBits(s, 65, 9) * 0.25;
            if (s[64] == 1) lat = -lat;
            double lon = getBits(s, 75, 10) * 0.25;
            if (s[74] == 1) lon = -lon;
            if (len == 144 && getBits(s, 106, 4) == 0xD) {
                int latSign = s[112] == 1 ? 1 : -1;
                long latMin = getBits(s, 113, 5);
                long latSec = getBits(s, 118, 4) * 4;
                int lonSign = s[122] == 1 ? 1 : -1;
                long lonMin = getBits(s, 123, 5);
                long lonSec = getBits(s, 128, 4) * 4;
                lat += latSign * (latMin / 60.0 + latSec / 3600.0);
                lon += lonSign * (lonMin / 60.0 + lonSec / 3600.0);
            }
            return validCoord(lat, lon) ? new double[] {lat, lon} : null;
        }
        if (proto == P_USER && len == 144) {
            if (getBits(s, 36, 3) == 0) return null;
            int latSign = s[107] == 0 ? 1 : -1;
            long latDeg = getBits(s, 108, 7);
            long latMin4 = getBits(s, 115, 4);
            int lonSign = s[119] == 0 ? 1 : -1;
            long lonDeg = getBits(s, 120, 8);
            long lonMin4 = getBits(s, 128, 4);
            double lat = latSign * (latDeg + (latMin4 * 4.0) / 60.0);
            double lon = lonSign * (lonDeg + (lonMin4 * 4.0) / 60.0);
            return validCoord(lat, lon) ? new double[] {lat, lon} : null;
        }
        if (proto == P_ELT_DT && len == 144) {
            double lat = getBits(s, 67, 8) * 0.5;
            if (s[66] == 1) lat = -lat;
            double lon = getBits(s, 76, 9) * 0.5;
            if (s[75] == 1) lon = -lon;
            if (getBits(s, 112, 2) > 0) {
                int latSign = s[114] == 1 ? 1 : -1;
                long latMin = getBits(s, 115, 4);
                long latSec = getBits(s, 119, 4) * 4;
                lat += latSign * (latMin / 60.0 + latSec / 3600.0);
                int lonSign = s[123] == 1 ? 1 : -1;
                long lonMin = getBits(s, 124, 4);
                long lonSec = getBits(s, 128, 4) * 4;
                lon += lonSign * (lonMin / 60.0 + lonSec / 3600.0);
            }
            return validCoord(lat, lon) ? new double[] {lat, lon} : null;
        }
        return null;
    }

    private static boolean validCoord(double lat, double lon) {
        return lat >= -90.0 && lat <= 90.0 && lon >= -180.0 && lon <= 180.0;
    }

    // -------------------------------------------------------------- Demodulateur

    private static final int SYMBOL_RATE = 400;
    private static final String SYNC_BITS = "111111111111111" + "000101111";

    private final int sampleRate;
    private final double nominalCarrierHz;

    Sarsat(int sampleRate, double nominalCarrierHz) {
        this.sampleRate = sampleRate;
        this.nominalCarrierHz = nominalCarrierHz;
    }

    /** Retourne toutes les trames distinctes valides (BCH) trouvees dans pcm. */
    List<Frame> decode(short[] pcm, int n) {
        Map<String, Frame> results = new LinkedHashMap<>();
        if (n < sampleRate / 4) return new ArrayList<>();
        for (Frame f : decodeCoherent(pcm, n)) results.put(f.key(), f);
        for (Frame f : decodeFmDemod(pcm, n)) results.put(f.key(), f);
        // Le decoupeur (dec406) attend la sortie FM desaccentuee (integree : la phase BPSK en creneaux). Canal en
        // « audio plat » : desaccentuation 750 us + passe-haut 300 Hz par logiciel, comme le poste (valide sur
        // l'enregistrement reel EPIRB de sigidwiki : rien en audio plat sans elle, trame sans erreur avec).
        if (results.isEmpty()) for (Frame f : decodeFmDemod(deemphasis(pcm, n), n)) results.put(f.key(), f);
        if (results.isEmpty()) for (Frame f : decodePhase(pcm, n)) results.put(f.key(), f);
        return new ArrayList<>(results.values());
    }

    /**
     * Chemin robuste pour l'audio FM du poste (plat ou desaccentue) : phase reconstituee (son tel quel, ou integre
     * par un integrateur a fuite si l'audio est plat), recherche de la synchro par correlation normalisee
     * localement (15 bits a 1 + 000101111, biphase-L : 1 = +phase puis -phase), lecture demi-bit par demi-bit
     * avec calage fin, validation par le BCH de decode(). Rattrape les salves que le decoupeur dec406 manque.
     */
    private List<Frame> decodePhase(short[] pcm, int n) {
        List<Frame> out = new ArrayList<>();
        double sps = (double) sampleRate / (2 * SYMBOL_RATE); // echantillons par demi-bit
        if (n < sps * 2 * 120) return out;
        double mean = 0;
        for (int i = 0; i < n; i++) mean += pcm[i];
        mean /= n;
        double[] raw = new double[n], integ = new double[n];
        double acc = 0, leak = 1 - 1.0 / (0.02 * sampleRate); // integrateur a fuite (20 ms)
        for (int i = 0; i < n; i++) {
            raw[i] = pcm[i] - mean;
            acc = acc * leak + raw[i];
            integ[i] = acc;
        }
        String sync = SYNC_BITS;
        double[] tmpl = new double[sync.length() * 2];
        for (int k = 0; k < sync.length(); k++) {
            boolean one = sync.charAt(k) == '1';
            tmpl[2 * k] = one ? 1 : -1;
            tmpl[2 * k + 1] = one ? -1 : 1;
        }
        Map<String, Frame> res = new LinkedHashMap<>();
        for (double[] x : new double[][]{raw, integ}) {
            hp(x);
            double[] pre = new double[n + 1], pre2 = new double[n + 1];
            for (int i = 0; i < n; i++) { pre[i + 1] = pre[i] + x[i]; pre2[i + 1] = pre2[i] + x[i] * x[i]; }
            int span = round(tmpl.length * sps);
            int last = n - round(144 * 2 * sps) - 8;
            double best = 0;
            int bestPos = -1;
            double[] score = new double[Math.max(0, last)];
            for (int off = 0; off < last; off++) {
                double c = 0;
                for (int j = 0; j < tmpl.length; j++) {
                    int s0 = round(off + j * sps), e0 = round(off + (j + 1) * sps);
                    c += tmpl[j] * (pre[e0] - pre[s0]);
                }
                double en = pre2[off + span] - pre2[off];
                score[off] = en > 0 ? c / Math.sqrt(span * en) : 0;
            }
            // pics > 0,55 espaces d'au moins une trame (une salve par 50 s : quelques pics par tampon)
            for (int off = 0; off < score.length; off++) {
                double a = Math.abs(score[off]);
                if (a < 0.55) continue;
                int lo = Math.max(0, off - round(sps * 4)), hi = Math.min(score.length - 1, off + round(sps * 4));
                boolean max = true;
                for (int k = lo; k <= hi && max; k++) if (Math.abs(score[k]) > a) max = false;
                if (!max) continue;
                int pol = score[off] >= 0 ? 1 : -1;
                Frame got = null;
                for (int dp = -3; dp <= 3 && got == null; dp++) {
                    for (double ds : new double[]{1.0, 0.995, 1.005}) {
                        int[] bits = slicePhase(pre, n, off + dp, sps * ds, pol);
                        if (bits == null) continue;
                        Frame f = decode(bits, bits.length);
                        if (f != null && f.crc1Ok && (bits.length == 112 || f.crc2Ok)) { got = f; break; }
                    }
                }
                if (got != null) res.put(got.key(), got);
            }
            if (!res.isEmpty()) break;
        }
        out.addAll(res.values());
        return out;
    }

    /** Passe-haut 1er ordre 50 Hz en place (derive de frequence, fuite de l'integrateur). */
    private void hp(double[] x) {
        double a = 1.0 / (1 + 2 * Math.PI * 50.0 / sampleRate), prevIn = 0, prevOut = 0;
        for (int i = 0; i < x.length; i++) { double v = a * (prevOut + x[i] - prevIn); prevIn = x[i]; prevOut = v; x[i] = v; }
    }

    private static int[] slicePhase(double[] pre, int n, int p0, double sps, int pol) {
        int[] bits = new int[144];
        int len = 144;
        for (int k = 0; k < len; k++) {
            int a = round(p0 + 2 * k * sps), m = round(p0 + (2 * k + 1) * sps), e = round(p0 + (2 * k + 2) * sps);
            if (a < 0 || e > n || m <= a || e <= m) return null;
            double c1 = (pre[m] - pre[a]) / (m - a), c2 = (pre[e] - pre[m]) / (e - m);
            bits[k] = pol * (c1 - c2) >= 0 ? 1 : 0;
            if (k == 24 && bits[24] == 0) len = 112; // drapeau de format : trame courte
        }
        return len == 144 ? bits : java.util.Arrays.copyOf(bits, 112);
    }

    /** Desaccentuation 750 us (passe-bas 1er ordre) puis passe-haut 300 Hz du 2e ordre, niveau conserve. */
    private short[] deemphasis(short[] pcm, int n) {
        double dt = 1.0 / sampleRate;
        double a = dt / (750e-6 + dt);
        double[] y = new double[n];
        double lp = 0;
        for (int i = 0; i < n; i++) { lp += a * (pcm[i] - lp); y[i] = lp; }
        // passe-haut Butterworth 2e ordre (bilineaire), 300 Hz
        double w = Math.tan(Math.PI * 300.0 / sampleRate), q = Math.sqrt(2);
        double norm = 1 / (1 + q * w + w * w);
        double b0 = norm, b1 = -2 * norm, b2 = norm, a1 = 2 * (w * w - 1) * norm, a2 = (1 - q * w + w * w) * norm;
        double x1 = 0, x2 = 0, y1 = 0, y2 = 0, peak = 1, inPeak = 1;
        for (int i = 0; i < n; i++) {
            double x0 = y[i];
            double v = b0 * x0 + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2;
            x2 = x1; x1 = x0; y2 = y1; y1 = v;
            y[i] = v;
            peak = Math.max(peak, Math.abs(v));
            inPeak = Math.max(inPeak, Math.abs(pcm[i]));
        }
        short[] out = new short[n];
        double g = inPeak / peak;
        for (int i = 0; i < n; i++) out[i] = (short) Math.max(-32768, Math.min(32767, Math.round(y[i] * g)));
        return out;
    }

    private static int round(double v) { return (int) Math.round(v); }

    private List<Frame> decodeCoherent(short[] pcm, int n) {
        List<Frame> out = new ArrayList<>();
        double[] x = new double[n];
        double mean = 0;
        for (int i = 0; i < n; i++) mean += pcm[i];
        mean /= n;
        for (int i = 0; i < n; i++) x[i] = pcm[i] - mean;

        double fc = estimateCarrier(x);

        double w = 2 * Math.PI * fc / sampleRate;
        double[] iRaw = new double[n];
        double[] qRaw = new double[n];
        for (int i = 0; i < n; i++) {
            iRaw[i] = x[i] * Math.cos(w * i);
            qRaw[i] = -x[i] * Math.sin(w * i);
        }
        int lp = Math.max(3, round(sampleRate / (2 * fc)));
        double[] iBb = boxcar(iRaw, lp);
        double[] qBb = boxcar(qRaw, lp);

        double dcI = 0, dcQ = 0;
        for (int i = 0; i < n; i++) {
            dcI += iBb[i];
            dcQ += qBb[i];
        }
        double dcMag = Math.sqrt(dcI * dcI + dcQ * dcQ);
        if (dcMag == 0) return out;
        dcI /= dcMag;
        dcQ /= dcMag;
        double[] phase = new double[n];
        for (int i = 0; i < n; i++) {
            double ir = iBb[i] * dcI + qBb[i] * dcQ;
            double qr = qBb[i] * dcI - iBb[i] * dcQ;
            phase[i] = Math.atan2(qr, ir);
        }
        double[] pref = new double[n + 1];
        for (int i = 0; i < n; i++) pref[i + 1] = pref[i] + phase[i];

        List<Double> anchors = findSyncAnchors(pref, n);
        Map<String, Frame> results = new LinkedHashMap<>();
        double hb = sampleRate / (2.0 * SYMBOL_RATE);
        int[] bits = new int[144];
        for (double s : anchors) {
            for (int polarity = 1; polarity >= -1; polarity -= 2) {
                for (int k = 0; k < 144; k++) {
                    double b0 = meanRange(pref, n, s + 2 * k * hb, s + (2 * k + 1) * hb);
                    double b1 = meanRange(pref, n, s + (2 * k + 1) * hb, s + (2 * k + 2) * hb);
                    boolean one = polarity > 0 ? (b0 > b1) : (b0 < b1);
                    bits[k] = one ? 1 : 0;
                }
                if (!hasSync(bits)) continue;
                int len = bits[24] == 1 ? 144 : 112;
                Frame f = decode(bits, len);
                if (f == null) continue;
                if (!(f.crc1Ok && (len == 112 || f.crc2Ok))) continue;
                results.put(f.key(), f);
            }
        }
        out.addAll(results.values());
        return out;
    }

    private static double meanRange(double[] pref, int n, double lo, double hi) {
        int a = round(lo);
        int b = round(hi);
        if (a < 0) a = 0;
        if (b > n) b = n;
        if (b <= a) return 0;
        return (pref[b] - pref[a]) / (b - a);
    }

    private List<Frame> decodeFmDemod(short[] pcm, int n) {
        List<Frame> out = new ArrayList<>();
        int nb = round((double) sampleRate / SYMBOL_RATE);
        if (nb < 4 || n < nb * 40) return out;
        Map<String, Frame> results = new LinkedHashMap<>();
        int[] pos = {0};
        int guard = 0;
        while (pos[0] < n - nb * 40 && guard++ < 64) {
            int[] frame = captureTrame(pcm, n, pos, nb);
            if (frame == null) break;
            Frame f = decode(frame, frame.length);
            if (f == null) continue;
            if (f.crc1Ok && (frame.length == 112 || f.crc2Ok)) results.put(f.key(), f);
        }
        out.addAll(results.values());
        return out;
    }

    /** Port du slicer capture_trame de dec406 (autocorrelation a 1 bit). pos[0] = position de reprise. */
    private static int[] captureTrame(short[] pcm, int n, int[] pos, int nb) {
        int twoNb = 2 * nb;
        double[] y = new double[twoNb];
        final double coeff = 100.0;
        int k = 0, numBit = 0, synchro = 0, depart = 0, longueur = 144, cpte = 0;
        int etat = -1;
        int[] s = new int[150];
        for (int j = 0; j < s.length; j++) s[j] = -1;
        double mx = 10e3, mn = -10e3;
        double seuil1 = mx / coeff, seuil0 = mn / coeff;
        int i = pos[0];
        while (numBit < longueur && i < n) {
            double ech = pcm[i];
            i++;
            k = (k + 1) % twoNb;
            y[k] = ech;
            double ymoy = 0;
            for (int j = 0; j < twoNb; j++) ymoy += y[j];
            ymoy /= twoNb;
            double y1 = 0;
            for (int j = 0; j < nb; j++) {
                y1 += (y[(k + j) % twoNb] - ymoy) * (y[(k + j + nb) % twoNb] - ymoy);
            }
            if (y1 > mx) {
                mx = y1;
                seuil1 = mx / coeff;
            }
            if (y1 < mn) {
                mn = y1;
                seuil0 = mn / coeff;
            }
            if (synchro == 0) {
                if (depart == 0) {
                    if (y1 > seuil1) depart = 1;
                    cpte = 0;
                } else {
                    cpte++;
                    if (y1 < seuil0) {
                        int nb15 = cpte / nb;
                        if (nb15 >= 12 && nb15 <= 18) {
                            synchro = 1;
                            cpte = 0;
                            for (int x = 0; x < 15; x++) s[x] = 1;
                            numBit = 15;
                            etat = 0;
                        } else {
                            cpte = 0;
                            depart = 0;
                            synchro = 0;
                            etat = -1;
                            numBit = 0;
                        }
                    }
                }
            } else {
                cpte++;
                if (s[24] == 0) longueur = 112;
                if (y1 > seuil1) {
                    if (etat == 0) {
                        etat = 1;
                        cpte -= nb / 2;
                        while (cpte > 0 && numBit < longueur) {
                            s[numBit] = (s[numBit - 1] == 1) ? 0 : 1;
                            numBit++;
                            cpte -= nb;
                        }
                        cpte = 0;
                    }
                } else if (y1 < seuil0) {
                    if (etat == 1) {
                        etat = 0;
                        cpte -= nb / 2;
                        while (cpte > 0 && numBit < 149) {
                            s[numBit] = s[numBit - 1];
                            numBit++;
                            cpte -= nb;
                        }
                        cpte = 0;
                    }
                }
            }
        }
        pos[0] = i;
        if (numBit >= longueur) {
            int[] bits = new int[longueur];
            for (int j = 0; j < longueur; j++) bits[j] = s[j] == 1 ? 1 : 0;
            return bits;
        }
        return null;
    }

    /** Recherche du residu de porteuse (+/-250 Hz autour du nominal), par recurrence de rotation. */
    private double estimateCarrier(double[] x) {
        int n = x.length;
        double bestF = nominalCarrierHz;
        double bestMag = -1;
        for (double f = nominalCarrierHz - 250; f <= nominalCarrierHz + 250; f += 1.0) {
            double w = 2 * Math.PI * f / sampleRate;
            double cw = Math.cos(w), sw = Math.sin(w);
            double c = 1, s = 0;
            double si = 0, sq = 0;
            for (int i = 0; i < n; i++) {
                if ((i & 1023) == 0) {
                    c = Math.cos(w * i);
                    s = Math.sin(w * i);
                }
                si += x[i] * c;
                sq += x[i] * s;
                double nc = c * cw - s * sw;
                s = s * cw + c * sw;
                c = nc;
            }
            double mag = si * si + sq * sq;
            if (mag > bestMag) {
                bestMag = mag;
                bestF = f;
            }
        }
        return bestF;
    }

    private static double[] boxcar(double[] x, int len) {
        int n = x.length;
        double[] out = new double[n];
        if (len <= 1) {
            System.arraycopy(x, 0, out, 0, n);
            return out;
        }
        double acc = 0;
        for (int i = 0; i < n; i++) {
            acc += x[i];
            if (i >= len) acc -= x[i - len];
            int count = i < len ? i + 1 : len;
            out[i] = acc / count;
        }
        return out;
    }

    /**
     * Correlation du motif de synchro (24 bits biphase) sur la phase. Le gabarit etant constant
     * par demi-bit, la correlation se calcule par sommes prefixees (resultat identique au produit
     * echantillon par echantillon de la version Dart).
     */
    private List<Double> findSyncAnchors(double[] pref, int n) {
        double hb = sampleRate / (2.0 * SYMBOL_RATE);
        int tmplLen = round(SYNC_BITS.length() * 2 * hb);
        int halves = SYNC_BITS.length() * 2;
        int[] segStart = new int[halves];
        int[] segEnd = new int[halves];
        double[] level = new double[halves];
        for (int h = 0; h < halves; h++) {
            segStart[h] = Math.min(tmplLen, (int) Math.ceil(h * hb));
            segEnd[h] = Math.min(tmplLen, (int) Math.ceil((h + 1) * hb));
            boolean one = SYNC_BITS.charAt(h >> 1) == '1';
            boolean firstHalf = (h & 1) == 0;
            level[h] = (one == firstHalf) ? 1.0 : -1.0;
        }
        List<Double> peaks = new ArrayList<>();
        int cn = n - tmplLen;
        if (cn <= 0) return peaks;
        double[] corr = new double[cn];
        double maxAbs = 0;
        for (int s = 0; s < cn; s++) {
            double acc = 0;
            for (int h = 0; h < halves; h++) {
                acc += level[h] * (pref[s + segEnd[h]] - pref[s + segStart[h]]);
            }
            corr[s] = acc;
            double a = Math.abs(acc);
            if (a > maxAbs) maxAbs = a;
        }
        double thr = maxAbs * 0.5;
        int guard = tmplLen / 2;
        int i = 0;
        while (i < cn) {
            if (Math.abs(corr[i]) >= thr) {
                int j = i;
                double bestV = Math.abs(corr[i]);
                int bestIdx = i;
                while (j < cn && j < i + guard) {
                    if (Math.abs(corr[j]) > bestV) {
                        bestV = Math.abs(corr[j]);
                        bestIdx = j;
                    }
                    j++;
                }
                peaks.add((double) bestIdx);
                i = bestIdx + guard;
            } else {
                i++;
            }
        }
        return peaks;
    }

    // ------------------------------------------------------------------ Pays (MID)

    private static final Map<Integer, String> COUNTRIES = new HashMap<>();

    static {
        String t = "201:Albania;202:Andorra;203:Austria;204:Portugal - Azores;205:Belgium;206:Belarus;"
                + "207:Bulgaria;208:Vatican City State;209:Cyprus;210:Cyprus;211:Germany;212:Cyprus;213:Georgia;"
                + "214:Moldova;215:Malta;216:Armenia;218:Germany;219:Denmark;220:Denmark;224:Spain;225:Spain;"
                + "226:France;227:France;228:France;229:Malta;230:Finland;231:Denmark - Faroe Islands;"
                + "232:United Kingdom;233:United Kingdom;234:United Kingdom;235:United Kingdom;"
                + "236:United Kingdom - Gibraltar;237:Greece;238:Croatia;239:Greece;240:Greece;241:Greece;"
                + "242:Morocco;243:Hungary;244:Netherlands;245:Netherlands;246:Netherlands;247:Italy;248:Malta;"
                + "249:Malta;250:Ireland;251:Iceland;252:Liechtenstein;253:Luxembourg;254:Monaco;"
                + "255:Portugal - Madeira;256:Malta;257:Norway;258:Norway;259:Norway;261:Poland;262:Montenegro;"
                + "263:Portugal;264:Romania;265:Sweden;266:Sweden;267:Slovak Republic;268:San Marino;"
                + "269:Switzerland;270:Czech Republic;271:Republic of Turkiye;272:Ukraine;273:Russian Federation;"
                + "274:North Macedonia;275:Latvia;276:Estonia;277:Lithuania;278:Slovenia;279:Serbia;"
                + "301:United Kingdom - Anguilla;303:United States - Alaska;304:Antigua and Barbuda;"
                + "305:Antigua and Barbuda;306:Netherlands - Bonaire/Curacao/Sint Maarten;307:Netherlands - Aruba;"
                + "308:Bahamas;309:Bahamas;310:United Kingdom - Bermuda;311:Bahamas;312:Belize;314:Barbados;"
                + "316:Canada;319:United Kingdom - Cayman Islands;321:Costa Rica;323:Cuba;325:Dominica;"
                + "327:Dominican Republic;329:France - Guadeloupe;330:Grenada;331:Denmark - Greenland;"
                + "332:Guatemala;334:Honduras;336:Haiti;338:United States of America;339:Jamaica;"
                + "341:Saint Kitts and Nevis;343:Saint Lucia;345:Mexico;347:France - Martinique;"
                + "348:United Kingdom - Montserrat;350:Nicaragua;351:Panama;352:Panama;353:Panama;354:Panama;"
                + "355:Panama;356:Panama;357:Panama;358:United States - Puerto Rico;359:El Salvador;"
                + "361:France - Saint Pierre and Miquelon;362:Trinidad and Tobago;"
                + "364:United Kingdom - Turks and Caicos Islands;366:United States of America;"
                + "367:United States of America;368:United States of America;369:United States of America;"
                + "370:Panama;371:Panama;372:Panama;373:Panama;374:Panama;375:Saint Vincent and the Grenadines;"
                + "376:Saint Vincent and the Grenadines;377:Saint Vincent and the Grenadines;"
                + "378:United Kingdom - British Virgin Islands;379:United States - Virgin Islands;"
                + "401:Afghanistan;403:Saudi Arabia;405:Bangladesh;408:Bahrain;410:Bhutan;412:China;413:China;"
                + "414:China;416:China - Taiwan;417:Sri Lanka;419:India;422:Iran;423:Azerbaijan;425:Iraq;"
                + "428:Israel;431:Japan;432:Japan;434:Turkmenistan;436:Kazakhstan;437:Uzbekistan;438:Jordan;"
                + "440:Korea (Republic of);441:Korea (Republic of);443:State of Palestine;"
                + "445:Democratic People's Republic of Korea;447:Kuwait;450:Lebanon;451:Kyrgyz Republic;"
                + "453:China - Macao;455:Maldives;457:Mongolia;459:Nepal;461:Oman;463:Pakistan;466:Qatar;"
                + "468:Syrian Arab Republic;470:United Arab Emirates;471:United Arab Emirates;472:Tajikistan;"
                + "473:Yemen;475:Yemen;477:China - Hong Kong;478:Bosnia and Herzegovina;"
                + "501:France - Adelie Land;503:Australia;506:Myanmar;508:Brunei Darussalam;510:Micronesia;"
                + "511:Palau;512:New Zealand;514:Cambodia;515:Cambodia;516:Australia - Christmas Island;"
                + "518:New Zealand - Cook Islands;520:Fiji;523:Australia - Cocos Islands;525:Indonesia;"
                + "529:Kiribati;531:Lao People's Democratic Republic;533:Malaysia;"
                + "536:United States - Northern Mariana Islands;538:Marshall Islands;540:France - New Caledonia;"
                + "542:New Zealand - Niue;544:Nauru;546:France - French Polynesia;548:Philippines;"
                + "550:Timor-Leste;553:Papua New Guinea;555:United Kingdom - Pitcairn Island;"
                + "557:Solomon Islands;559:United States - American Samoa;561:Samoa;563:Singapore;"
                + "564:Singapore;565:Singapore;566:Singapore;567:Thailand;570:Tonga;572:Tuvalu;574:Viet Nam;"
                + "576:Vanuatu;577:Vanuatu;578:France - Wallis and Futuna Islands;"
                + "601:South Africa;603:Angola;605:Algeria;607:France - Saint Paul and Amsterdam Islands;"
                + "608:United Kingdom - Ascension Island;609:Burundi;610:Benin;611:Botswana;"
                + "612:Central African Republic;613:Cameroon;615:Congo;616:Comoros;617:Cabo Verde;"
                + "618:France - Crozet Archipelago;619:Cote d'Ivoire;620:Comoros;621:Djibouti;622:Egypt;"
                + "624:Ethiopia;625:Eritrea;626:Gabonese Republic;627:Ghana;629:Gambia;630:Guinea-Bissau;"
                + "631:Equatorial Guinea;632:Guinea;633:Burkina Faso;634:Kenya;635:France - Kerguelen Islands;"
                + "636:Liberia;637:Liberia;638:South Sudan;642:Libya;644:Lesotho;645:Mauritius;647:Madagascar;"
                + "649:Mali;650:Mozambique;654:Mauritania;655:Malawi;656:Niger;657:Nigeria;659:Namibia;"
                + "660:France - Reunion;661:Rwanda;662:Sudan;663:Senegal;664:Seychelles;"
                + "665:United Kingdom - Saint Helena;666:Somalia;667:Sierra Leone;668:Sao Tome and Principe;"
                + "669:Eswatini;670:Chad;671:Togolese Republic;672:Tunisia;674:Tanzania;675:Uganda;"
                + "676:Democratic Republic of the Congo;677:Tanzania;678:Zambia;679:Zimbabwe;"
                + "701:Argentine Republic;710:Brazil;720:Bolivia;725:Chile;730:Colombia;735:Ecuador;"
                + "740:United Kingdom - Falkland Islands;745:France - Guiana;750:Guyana;755:Paraguay;760:Peru;"
                + "765:Suriname;770:Uruguay;775:Venezuela;111:Test Code;999:Test Code";
        for (String e : t.split(";")) {
            int c = e.indexOf(':');
            COUNTRIES.put(Integer.parseInt(e.substring(0, c)), e.substring(c + 1));
        }
    }

    static String countryName(int code) { return COUNTRIES.get(code); }
}
