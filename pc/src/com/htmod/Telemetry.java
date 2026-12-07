/*
 * HTMOD : telemetrie APRS (spec APRS 1.01, chap. 13). Une station envoie :
 *   - des DONNEES  : "T#seq,a1,a2,a3,a4,a5,bbbbbbbb" (5 voies analogiques 0-255 + 8 bits),
 *   - des DEFINITIONS, adressees a elle-meme sous forme de messages :
 *       PARM.<noms>      les noms des 5 voies puis des 8 bits,
 *       UNIT.<unites>    leurs unites,
 *       EQNS.<a,b,c...>  3 coefficients par voie : valeur = a*x^2 + b*x + c,
 *       BITS.<sens>,<titre> le sens des 8 bits et le titre du projet.
 * On memorise les definitions par indicatif et on traduit les trames de donnees en
 * valeurs lisibles (ex. « n°113 · Vbat 14.475 V · RxPkt 1160 · … »).
 */
package com.htmod;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

final class Telemetry {
    /** Les definitions d'une station (null tant qu'elles ne sont pas recues). */
    private static final class Def {
        final String[] parm = new String[13];   // 5 voies analogiques + 8 bits
        final String[] unit = new String[13];
        final double[][] eqns = new double[5][]; // [voie] = {a, b, c} ; null si inconnu
    }

    private final Map<String, Def> defs = new HashMap<>();

    private static String key(String call) {
        return call == null ? "" : call.trim().toUpperCase(Locale.ROOT);
    }

    /** Vrai si ce message est une ligne de definition de telemetrie. */
    static boolean isDefinition(String msg) {
        if (msg == null) return false;
        String m = msg.trim();
        return m.startsWith("PARM.") || m.startsWith("UNIT.") || m.startsWith("EQNS.") || m.startsWith("BITS.");
    }

    /** Enregistre une ligne de definition pour la station « call ». */
    void define(String call, String msg) {
        if (!isDefinition(msg)) return;
        String m = msg.trim();
        Def d = defs.computeIfAbsent(key(call), k -> new Def());
        String body = m.substring(5);
        if (m.startsWith("PARM.")) {
            String[] f = body.split(",", -1);
            for (int i = 0; i < f.length && i < 13; i++) d.parm[i] = f[i].trim();
        } else if (m.startsWith("UNIT.")) {
            String[] f = body.split(",", -1);
            for (int i = 0; i < f.length && i < 13; i++) d.unit[i] = f[i].trim();
        } else if (m.startsWith("EQNS.")) {
            String[] f = body.split(",", -1);
            for (int ch = 0; ch < 5; ch++) {
                int b = ch * 3;
                if (b + 2 < f.length) {
                    try {
                        d.eqns[ch] = new double[]{
                                Double.parseDouble(f[b].trim()),
                                Double.parseDouble(f[b + 1].trim()),
                                Double.parseDouble(f[b + 2].trim())};
                    } catch (NumberFormatException ignore) {
                        d.eqns[ch] = null;
                    }
                }
            }
        }
        // BITS. : sens des bits et titre du projet — non nécessaires au décodage des valeurs ;
        // la station est néanmoins enregistrée (ci-dessus) et la ligne écartée de la tuile messages.
    }

    /**
     * Decode une trame de donnees « T#… » pour la station « call ».
     * Renvoie un texte lisible, ou null si ce n'est pas une trame de donnees telemetrie.
     * Fonctionne sans definitions (valeurs brutes nommees A1…A5) et s'enrichit des que
     * PARM/UNIT/EQNS sont connus.
     */
    String decode(String call, String info) {
        if (info == null) return null;
        String s = info.trim();
        int h = s.indexOf("T#");
        if (h < 0) return null;
        s = s.substring(h + 2);
        String[] f = s.split(",");
        if (f.length < 6) return null;              // sequence + 5 voies au minimum
        Def d = defs.get(key(call));
        StringBuilder out = new StringBuilder("n°").append(f[0].trim());
        for (int ch = 0; ch < 5 && ch + 1 < f.length; ch++) {
            double x;
            try {
                x = Double.parseDouble(f[ch + 1].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            double v = x;
            if (d != null && d.eqns[ch] != null) {
                double[] e = d.eqns[ch];
                v = e[0] * x * x + e[1] * x + e[2];
            }
            String name = d != null && d.parm[ch] != null && !d.parm[ch].isEmpty() ? d.parm[ch] : "A" + (ch + 1);
            out.append(" · ").append(name).append(' ').append(fmt(v));
            String unit = d != null ? d.unit[ch] : null;
            if (unit != null && !unit.isEmpty() && !"None".equalsIgnoreCase(unit)) out.append(' ').append(unit);
        }
        // Bits numeriques : dernier champ (8 caracteres 0/1). On ne montre que les bits a 1.
        if (f.length >= 7) {
            String bits = f[6].trim();
            for (int b = 0; b < bits.length() && b < 8; b++) {
                if (bits.charAt(b) == '1') {
                    String bn = d != null && d.parm[5 + b] != null && !d.parm[5 + b].isEmpty()
                            ? d.parm[5 + b] : "B" + (b + 1);
                    out.append(" · ").append(bn);
                }
            }
        }
        return out.toString();
    }

    /** Nombre lisible : entier si rond, sinon jusqu'a 3 decimales sans zeros inutiles. */
    private static String fmt(double v) {
        if (Math.abs(v - Math.rint(v)) < 1e-9) return String.valueOf((long) Math.rint(v));
        String s = String.format(Locale.ROOT, "%.3f", v);
        int i = s.length();
        while (i > 0 && s.charAt(i - 1) == '0') i--;
        if (i > 0 && s.charAt(i - 1) == '.') i--;
        return s.substring(0, i);
    }
}
