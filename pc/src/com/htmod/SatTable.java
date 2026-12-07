/*
 * HTMOD : construit la table des satellites envoyee au RT-950 Pro (core/sattable.h du
 * firmware Sarsat_RT-950), a partir du catalogue de l'appli (TLE CelesTrak / Benshi,
 * frequences SatNOGS). En-tete de 16 octets, puis 168 octets par satellite, petit-boutiste ;
 * envoyee par Rt950.sendSatTable (BEGIN format 'K', meme transfert que la photo SSTV).
 *
 * Les elements kepleriens sont lus directement dans les deux lignes du TLE (colonnes fixes),
 * sans dependre de la representation interne du propagateur.
 */
package com.htmod;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SatTable {
    static final int MAX_SATS = 64;      // SATT_MAX
    static final int MAX_TX = 4;         // SATT_TX
    static final int HEADER = 16;        // SATT_HDR
    static final int RECORD = 168;       // SATT_REC

    static final int MODE_FM = 0, MODE_APRS = 1, MODE_CW = 2, MODE_DATA = 3, MODE_LINEAR = 4, MODE_OTHER = 5;

    private SatTable() { }

    /** Un satellite a-t-il de quoi partir au poste : un TLE valide et au moins une descente connue. */
    static boolean usable(SatCatalog.Sat s) {
        if (s == null || !validTle(s.tle1, s.tle2)) return false;
        for (SatCatalog.Rf r : s.rf) if (r.downHz > 0) return true;
        return false;
    }

    private static boolean validTle(String l1, String l2) {
        return l1 != null && l2 != null && l1.length() >= 69 && l2.length() >= 69
                && l1.charAt(0) == '1' && l2.charAt(0) == '2';
    }

    /** La liste des satellites du catalogue qui peuvent partir au poste (au plus MAX_SATS). */
    static List<SatCatalog.Sat> pick(List<SatCatalog.Sat> all) {
        List<SatCatalog.Sat> out = new ArrayList<>();
        for (SatCatalog.Sat s : all) {
            if (!usable(s)) continue;
            out.add(s);
            if (out.size() >= MAX_SATS) break;
        }
        return out;
    }

    /** La table pour le poste. made = quand l'appli l'a faite (secondes UTC). */
    static byte[] build(List<SatCatalog.Sat> sats, long made) {
        List<SatCatalog.Sat> sel = pick(sats);
        ByteBuffer b = ByteBuffer.allocate(HEADER + sel.size() * RECORD).order(ByteOrder.LITTLE_ENDIAN);
        b.put("SATS".getBytes(StandardCharsets.US_ASCII));
        b.put((byte) 1);                        // version
        b.put((byte) sel.size());               // count
        b.putShort((short) RECORD);
        b.putInt((int) made);
        b.putInt(0);
        for (SatCatalog.Sat s : sel) {
            int at = b.position();
            b.put(fixed(s.name, 16));
            b.putInt(s.norad);
            b.putInt(0);
            b.putDouble(epoch(s.tle1));
            b.putDouble(dbl(s.tle2, 52, 63));           // mean motion (rev / jour)
            b.putFloat((float) dbl(s.tle2, 8, 16));     // inclinaison
            b.putFloat((float) dbl(s.tle2, 17, 25));    // RAAN
            b.putFloat((float) ecc(s.tle2));            // excentricite
            b.putFloat((float) dbl(s.tle2, 34, 42));    // argument du perigee
            b.putFloat((float) dbl(s.tle2, 43, 51));    // anomalie moyenne
            b.putFloat((float) bstar(s.tle1));
            List<SatCatalog.Rf> txs = new ArrayList<>();
            for (SatCatalog.Rf r : s.rf) {
                if (r.downHz <= 0) continue;
                txs.add(r);
                if (txs.size() >= MAX_TX) break;
            }
            b.put((byte) txs.size());
            b.put(new byte[7]);
            for (int k = 0; k < MAX_TX; k++) {
                if (k >= txs.size()) { b.put(new byte[24]); continue; }
                SatCatalog.Rf r = txs.get(k);
                b.putInt((int) r.downHz);
                b.putInt((int) r.upHz);
                b.putShort((short) (r.upTone / 10));     // 0,01 Hz (HTMod) -> 0,1 Hz (table)
                b.put((byte) mode(r.name));
                b.put((byte) 0);                          // flags : 25 kHz par defaut
                b.put(fixed(r.name, 12));
            }
            if (b.position() - at != RECORD) throw new IllegalStateException("enregistrement satellite mal forme");
        }
        return b.array();
    }

    /** Devine le mode a partir du nom de la configuration radio. */
    static int mode(String name) {
        String n = name == null ? "" : name.toUpperCase(Locale.ROOT);
        if (n.contains("APRS") || n.contains("DIGI") || n.contains("PACKET")) return MODE_APRS;
        if (n.contains("LINEAR") || n.contains("TRANSP") || n.contains("SSB") || n.contains("USB") || n.contains("LSB"))
            return MODE_LINEAR;
        if (n.contains("BPSK") || n.contains("GMSK") || n.contains("FSK") || n.contains("TLM")
                || n.contains("TELEM") || n.contains("DATA")) return MODE_DATA;
        if (n.contains("CW")) return MODE_CW;
        return MODE_FM;
    }

    private static byte[] fixed(String s, int len) {
        byte[] out = new byte[len];
        if (s != null) {
            byte[] raw = s.getBytes(StandardCharsets.ISO_8859_1);
            System.arraycopy(raw, 0, out, 0, Math.min(raw.length, len));
        }
        return out;
    }

    /** Un champ numerique d'une ligne de TLE (colonnes [from, to)). */
    private static double dbl(String line, int from, int to) {
        try { return Double.parseDouble(line.substring(from, Math.min(to, line.length())).trim()); }
        catch (RuntimeException e) { return 0; }
    }

    /** Excentricite : point decimal implicite (« 0012345 » = 0,0012345). */
    private static double ecc(String line2) {
        try { return Double.parseDouble("0." + line2.substring(26, 33).trim()); }
        catch (RuntimeException e) { return 0; }
    }

    /** Epoque du TLE en secondes UTC depuis 1970. */
    private static double epoch(String line1) {
        try {
            int yy = Integer.parseInt(line1.substring(18, 20).trim());
            int year = yy < 57 ? 2000 + yy : 1900 + yy;
            double doy = Double.parseDouble(line1.substring(20, 32).trim());
            return (LocalDate.of(year, 1, 1).toEpochDay() + doy - 1.0) * 86400.0;
        } catch (RuntimeException e) { return 0; }
    }

    /** Champ « 11606-4 » d'un TLE = 0,11606e-4 (1 / rayons terrestres). */
    private static double bstar(String line1) {
        String s = line1.substring(53, 61).trim();
        if (s.isEmpty()) return 0;
        boolean neg = s.startsWith("-");
        String body = s.replaceFirst("^[+-]", "");
        int k = -1;
        for (int i = 1; i < body.length(); i++) {
            char c = body.charAt(i);
            if (c == '-' || c == '+') { k = i; break; }
        }
        if (k < 0) return 0;
        try {
            double m = Double.parseDouble("0." + body.substring(0, k));
            int e = Integer.parseInt(body.substring(k));
            double v = m * Math.pow(10, e);
            return neg ? -v : v;
        } catch (RuntimeException e) { return 0; }
    }
}
