/*
 * HTMOD Windows : decodage du champ d'information APRS (spec APRS 1.0.1 + 1.2) :
 * positions non compressees, compressees et Mic-E, objets, items, messages, statut, NMEA brut,
 * trafic tiers (}), meteo (chapitre 12 : apres une position avec le symbole _, compressee ou non,
 * et rapport sans position _MMDDHHMM) : vent, rafales, temperature, pluie, humidite, pression, ensoleillement, neige.
 */
package com.htmod;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class Aprs {
    static final class Report {
        String source;          // indicatif emetteur (ou origine du trafic tiers)
        String name;            // nom affiche : objet/item, sinon l'indicatif
        String type = "?";
        boolean hasPos;
        double lat, lon;
        char symTable = '/', symCode = ' ';
        int course = -1;        // degres
        double speedKmh = -1;
        double altM = Double.NaN;
        String comment = "";
        String addressee, message; // messages
        boolean killed;         // objet / item supprime
        Weather wx;             // donnees meteo decodees (null si absentes)
        String tnc2;

        String summary() {
            StringBuilder sb = new StringBuilder();
            if (message != null) sb.append("→ ").append(addressee).append(" : ").append(message);
            if (hasPos) {
                if (speedKmh >= 0) sb.append(sb.length() > 0 ? "  " : "").append(Math.round(speedKmh)).append(" km/h");
                if (course >= 0) sb.append(Tr.t(" cap ")).append(course).append("°");
                if (!Double.isNaN(altM)) sb.append(sb.length() > 0 ? "  " : "").append("alt ").append(Math.round(altM)).append(" m");
            }
            if (wx != null) sb.append(sb.length() > 0 ? "  " : "").append(wx.text());
            if (!comment.isEmpty()) sb.append(sb.length() > 0 ? "  " : "").append(comment);
            return sb.toString().trim();
        }

        String symbolName() { return Aprs.symbolName(symTable, symCode); }
    }

    /** Releve meteo APRS converti en unites metriques (NaN / -1 = absent ou inconnu). */
    static final class Weather {
        int windDir = -1;               // degres d'ou vient le vent
        double windKmh = Double.NaN, gustKmh = Double.NaN;
        double tempC = Double.NaN;
        double rain1hMm = Double.NaN, rain24hMm = Double.NaN, rainMidnightMm = Double.NaN;
        double snowCm = Double.NaN;     // neige sur 24 h
        int humidity = -1;              // %
        double pressureHpa = Double.NaN;
        int luminosity = -1;            // W/m2

        String text() {
            List<String> p = new ArrayList<>();
            if (!Double.isNaN(tempC)) p.add(String.format(Locale.ROOT, "%.1f °C", tempC));
            if (humidity >= 0) p.add(Tr.t("humidité") + " " + humidity + " %");
            if (!Double.isNaN(pressureHpa)) p.add(String.format(Locale.ROOT, "%.1f hPa", pressureHpa));
            boolean calm = windKmh == 0 && (Double.isNaN(gustKmh) || gustKmh == 0);
            if (calm) {
                p.add(Tr.t("vent calme"));
            } else if (!Double.isNaN(windKmh) || windDir >= 0 || !Double.isNaN(gustKmh)) {
                StringBuilder w = new StringBuilder(Tr.t("vent"));
                if (windDir >= 0) w.append(' ').append(windDir).append('°');
                if (!Double.isNaN(windKmh)) w.append(' ').append(Math.round(windKmh)).append(" km/h");
                if (!Double.isNaN(gustKmh)) w.append(", ").append(Tr.t("rafales")).append(' ').append(Math.round(gustKmh)).append(" km/h");
                p.add(w.toString());
            }
            List<String> rain = new ArrayList<>();
            if (!Double.isNaN(rain1hMm)) rain.add(String.format(Locale.ROOT, "1 h %.1f mm", rain1hMm));
            if (!Double.isNaN(rain24hMm)) rain.add(String.format(Locale.ROOT, "24 h %.1f mm", rain24hMm));
            if (!Double.isNaN(rainMidnightMm)) rain.add(Tr.t("depuis minuit") + String.format(Locale.ROOT, " %.1f mm", rainMidnightMm));
            if (!rain.isEmpty()) p.add(Tr.t("pluie") + " " + String.join(", ", rain));
            if (!Double.isNaN(snowCm)) p.add(Tr.t("neige 24 h") + String.format(Locale.ROOT, " %.1f cm", snowCm));
            if (luminosity >= 0) p.add(Tr.t("ensoleillement") + " " + luminosity + " W/m²");
            return String.join("  ", p);
        }
    }

    private Aprs() {}

    static Report parse(Ax25 p) {
        Report r = parse(p.src, p.dst, p.info, 0);
        r.tnc2 = p.tnc2();
        return r;
    }

    static Report parse(String src, String dst, String info, int depth) {
        Report r = new Report();
        r.source = src;
        r.name = src;
        if (info == null || info.isEmpty()) { r.type = Tr.t("Vide"); return r; }
        try {
            char t = info.charAt(0);
            switch (t) {
                case '!': case '=':
                    r.type = Tr.t("Position");
                    position(r, info, 1);
                    break;
                case '/': case '@':
                    r.type = Tr.t("Position");
                    position(r, info, 8);
                    break;
                case ';':
                    r.type = Tr.t("Objet");
                    if (info.length() >= 18) {
                        r.name = info.substring(1, 10).trim();
                        r.killed = info.charAt(10) == '_';
                        position(r, info, 18);
                    }
                    break;
                case ')': {
                    r.type = "Item";
                    int end = -1;
                    for (int i = 4; i < Math.min(info.length(), 11); i++) {
                        char c = info.charAt(i);
                        if (c == '!' || c == '_') { end = i; break; }
                    }
                    if (end > 0) {
                        r.name = info.substring(1, end).trim();
                        r.killed = info.charAt(end) == '_';
                        position(r, info, end + 1);
                    }
                    break;
                }
                case '`': case '\'': case 0x1c: case 0x1d:
                    r.type = "Mic-E";
                    micE(r, dst, info);
                    break;
                case ':':
                    r.type = Tr.t("Message");
                    if (info.length() >= 11 && info.charAt(10) == ':') {
                        r.addressee = info.substring(1, 10).trim();
                        r.message = info.substring(11);
                        if (r.message.matches("(ack|rej)[A-Za-z0-9]{1,5}")) r.type = Tr.t("Accusé");
                        else if (r.addressee.startsWith("BLN")) r.type = Tr.t("Bulletin");
                    }
                    break;
                case '>':
                    r.type = Tr.t("Statut");
                    r.comment = info.substring(1).trim();
                    break;
                case '$':
                    r.type = "NMEA";
                    nmea(r, info);
                    break;
                case '}': {
                    // trafic tiers : "SRC>DST,PATH:info"
                    String inner = info.substring(1);
                    int gt = inner.indexOf('>'), colon = inner.indexOf(':');
                    if (depth < 3 && gt > 0 && colon > gt) {
                        String isrc = inner.substring(0, gt);
                        String head = inner.substring(gt + 1, colon);
                        String idst = head.split(",")[0];
                        Report in = parse(isrc, idst, inner.substring(colon + 1), depth + 1);
                        in.comment = (in.comment + Tr.t(" (via ") + src + ")").trim();
                        return in;
                    }
                    r.type = Tr.t("Tiers");
                    break;
                }
                case 'T':
                    r.type = Tr.t("Télémétrie");
                    r.comment = info;
                    break;
                case '_': {
                    // rapport sans position : _MMDDHHMM puis c...s...g...t...
                    r.type = Tr.t("Météo");
                    String rest = weather(r, info.length() > 9 ? info.substring(9) : "", true);
                    r.comment = clean(rest != null ? rest : info.substring(1));
                    break;
                }
                default:
                    // Certaines stations mettent la position plus loin (ex. "!" apres un texte)
                    int bang = info.indexOf('!');
                    if (bang > 0 && bang < 40 && info.length() - bang > 19) {
                        r.type = Tr.t("Position");
                        position(r, info, bang + 1);
                    } else {
                        r.type = Tr.t("Autre");
                        r.comment = info;
                    }
            }
        } catch (RuntimeException e) {
            r.comment = info; // paquet tronque ou non conforme
        }
        if ((r.wx != null || (r.symTable == '/' && r.symCode == '_')) && Tr.t("Position").equals(r.type)) r.type = Tr.t("Météo");
        if (r.hasPos && (Math.abs(r.lat) > 90 || Math.abs(r.lon) > 180 || (r.lat == 0 && r.lon == 0))) r.hasPos = false;
        return r;
    }

    // ------------------------------------------------------------------ Positions

    private static void position(Report r, String s, int i) {
        if (i >= s.length()) return;
        char c = s.charAt(i);
        // non compressee : commence par les degres de latitude (chiffres) ; compressee : par la table de symboles
        if ((c == '/' || c == '\\' || (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'j')) && i + 13 <= s.length()) {
            compressed(r, s, i);
            return;
        }
        uncompressed(r, s, i);
    }

    private static double ddmm(String v, int degDigits) {
        v = v.replace(' ', '0'); // ambiguite de position
        double deg = Integer.parseInt(v.substring(0, degDigits));
        double min = Double.parseDouble(v.substring(degDigits));
        return deg + min / 60.0;
    }

    private static final Pattern CSE_SPD = Pattern.compile("^(\\d{3})/(\\d{3})");
    private static final Pattern ALT = Pattern.compile("/A=(-?\\d{5,6})");

    private static void uncompressed(Report r, String s, int i) {
        if (i + 19 > s.length()) return;
        String lat = s.substring(i, i + 7);
        char ns = s.charAt(i + 7);
        r.symTable = s.charAt(i + 8);
        String lon = s.substring(i + 9, i + 17);
        char ew = s.charAt(i + 17);
        r.symCode = s.charAt(i + 18);
        if (lat.charAt(4) != '.' || lon.charAt(5) != '.') return;
        r.lat = ddmm(lat, 2) * (ns == 'S' || ns == 's' ? -1 : 1);
        r.lon = ddmm(lon, 3) * (ew == 'W' || ew == 'w' ? -1 : 1);
        r.hasPos = (ns == 'N' || ns == 'S' || ns == 'n' || ns == 's') && (ew == 'E' || ew == 'W' || ew == 'e' || ew == 'w');
        String rest = s.substring(i + 19);
        Matcher m = CSE_SPD.matcher(rest);
        if (m.find() && r.symCode != '_') {
            int cse = Integer.parseInt(m.group(1));
            int spd = Integer.parseInt(m.group(2));
            if (cse > 0 && cse <= 360) r.course = cse % 360;
            if (cse > 0 || spd > 0) r.speedKmh = spd * 1.852;
            rest = rest.substring(7);
        }
        if (r.symCode == '_') {
            String after = weather(r, rest, false);
            if (after != null) rest = after;
        }
        comment(r, rest);
    }

    private static int b91(String s, int from, int n) {
        int v = 0;
        for (int k = 0; k < n; k++) v = v * 91 + (s.charAt(from + k) - 33);
        return v;
    }

    private static void compressed(Report r, String s, int i) {
        r.symTable = s.charAt(i);
        r.lat = 90.0 - b91(s, i + 1, 4) / 380926.0;
        r.lon = -180.0 + b91(s, i + 5, 4) / 190463.0;
        r.symCode = s.charAt(i + 9);
        r.hasPos = true;
        char c = s.charAt(i + 10), sp = s.charAt(i + 11), t = s.charAt(i + 12);
        if (c != ' ') {
            int ct = t - 33;
            if ((ct & 0x18) == 0x10) {
                r.altM = Math.pow(1.002, (c - 33) * 91 + (sp - 33)) * 0.3048;
            } else if (c >= '!' && c <= 'z') {
                r.course = (c - 33) * 4;
                if (r.course == 0) r.course = -1;
                r.speedKmh = (Math.pow(1.08, sp - 33) - 1) * 1.852;
            }
        }
        String rest = s.substring(i + 13);
        if (r.symCode == '_') {
            // station meteo : les octets cs portent la direction et la vitesse du vent, pas un deplacement
            Weather w = new Weather();
            if (r.course >= 0) w.windDir = r.course;
            if (r.speedKmh >= 0) w.windKmh = r.speedKmh;
            r.course = -1;
            r.speedKmh = -1;
            r.wx = w;
            String after = weather(r, rest, false);
            if (after != null) rest = after;
        }
        comment(r, rest);
    }

    // ------------------------------------------------------------------ Meteo

    private static final Pattern WIND = Pattern.compile("^([0-9 .]{3})/([0-9 .]{3})");
    private static final Pattern NUM = Pattern.compile("-?\\d+");
    private static final Pattern FIELD = Pattern.compile("[-0-9 .]+");
    private static final double MPH = 1.609344, HUNDREDTH_INCH_MM = 0.254;

    /** Largeur du champ meteo qui suit la lettre (0 = lettre inconnue : fin des donnees). */
    private static int wxWidth(char k) {
        switch (k) {
            case 'c': case 's': case 'g': case 't': case 'r': case 'p': case 'P': case 'L': case 'l': case '#': return 3;
            case 'h': return 2;
            case 'b': return 5;
            default: return 0;
        }
    }

    /**
     * Decode les donnees meteo en tete de s (ddd/sss puis gXXXtXXXrXXX...) et les range dans r.wx.
     * Champs inconnus ("...", espaces) ignores. Renvoie le texte qui suit (commentaire, type de station),
     * ou null si s ne commence pas par des donnees meteo.
     */
    static String weather(Report r, String s, boolean positionless) {
        Weather w = r.wx != null ? r.wx : new Weather();
        int i = 0, fields = 0;
        Matcher m = WIND.matcher(s);
        if (!positionless && m.find()) {
            Integer d = num(m.group(1)), v = num(m.group(2));
            if (d != null) w.windDir = d;
            if (v != null) w.windKmh = v * MPH;
            i = 7;
            fields++;
        }
        char prev = 0;
        while (i < s.length()) {
            char k = s.charAt(i);
            int n = wxWidth(k);
            if (n == 0 || i + 1 + n > s.length()) break;
            String f = s.substring(i + 1, i + 1 + n);
            if (!FIELD.matcher(f).matches()) break;
            Integer v = num(f);
            if (v != null) {
                switch (k) {
                    case 'c': w.windDir = v; break;
                    case 's':
                        if (prev == 'c') w.windKmh = v * MPH;   // c220s004 : vitesse du vent
                        else w.snowCm = v * 2.54;               // sinon neige sur 24 h (pouces)
                        break;
                    case 'g': w.gustKmh = v * MPH; break;
                    case 't': w.tempC = (v - 32) * 5.0 / 9.0; break;
                    case 'r': w.rain1hMm = v * HUNDREDTH_INCH_MM; break;
                    case 'p': w.rain24hMm = v * HUNDREDTH_INCH_MM; break;
                    case 'P': w.rainMidnightMm = v * HUNDREDTH_INCH_MM; break;
                    case 'h': w.humidity = v == 0 ? 100 : v; break;
                    case 'b': w.pressureHpa = v / 10.0; break;
                    case 'L': w.luminosity = v; break;
                    case 'l': w.luminosity = v + 1000; break;
                    default: break;                             // # : compteur brut du pluviometre
                }
            }
            prev = k;
            i += 1 + n;
            fields++;
        }
        if (fields == 0 && r.wx == null) return null;
        if (w.windDir > 360) w.windDir = -1;
        r.wx = w;
        return s.substring(i);
    }

    private static Integer num(String f) {
        String t = f.trim();
        return NUM.matcher(t).matches() ? Integer.valueOf(t) : null;
    }

    private static void comment(Report r, String rest) {
        Matcher m = ALT.matcher(rest);
        if (m.find()) {
            r.altM = Integer.parseInt(m.group(1)) * 0.3048;
            rest = rest.substring(0, m.start()) + rest.substring(m.end());
        }
        r.comment = clean(rest);
    }

    private static String clean(String s) {
        StringBuilder sb = new StringBuilder();
        for (char ch : s.toCharArray()) if (ch >= 0x20 && ch != 0x7F) sb.append(ch);
        return sb.toString().trim();
    }

    // ------------------------------------------------------------------ Mic-E

    private static int micDigit(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'A' && c <= 'J') return c - 'A';
        if (c >= 'P' && c <= 'Y') return c - 'P';
        return 0; // K, L, Z : ambiguite
    }

    private static void micE(Report r, String dst, String s) {
        String d = dst.contains("-") ? dst.substring(0, dst.indexOf('-')) : dst;
        if (d.length() < 6 || s.length() < 9) return;
        int latDeg = micDigit(d.charAt(0)) * 10 + micDigit(d.charAt(1));
        int latMin = micDigit(d.charAt(2)) * 10 + micDigit(d.charAt(3));
        int latHun = micDigit(d.charAt(4)) * 10 + micDigit(d.charAt(5));
        boolean north = d.charAt(3) >= 'P' && d.charAt(3) <= 'Z';
        boolean lonOff = d.charAt(4) >= 'P' && d.charAt(4) <= 'Z';
        boolean west = d.charAt(5) >= 'P' && d.charAt(5) <= 'Z';
        double lat = latDeg + (latMin + latHun / 100.0) / 60.0;

        int lonDeg = s.charAt(1) - 28;
        if (lonOff) lonDeg += 100;
        if (lonDeg >= 180 && lonDeg <= 189) lonDeg -= 80;
        else if (lonDeg >= 190 && lonDeg <= 199) lonDeg -= 190;
        int lonMin = s.charAt(2) - 28;
        if (lonMin >= 60) lonMin -= 60;
        int lonHun = s.charAt(3) - 28;
        double lon = lonDeg + (lonMin + lonHun / 100.0) / 60.0;

        r.lat = north ? lat : -lat;
        r.lon = west ? -lon : lon;
        r.hasPos = true;

        int sp = s.charAt(4) - 28, dc = s.charAt(5) - 28, se = s.charAt(6) - 28;
        int speed = sp * 10 + dc / 10;
        int course = (dc % 10) * 100 + se;
        if (speed >= 800) speed -= 800;
        if (course >= 400) course -= 400;
        r.speedKmh = speed * 1.852;
        r.course = course > 0 && course <= 360 ? course % 360 : -1;
        r.symCode = s.charAt(7);
        r.symTable = s.charAt(8);

        String rest = s.length() > 9 ? s.substring(9) : "";
        // altitude : 3 caracteres base 91 suivis de '}' (metres + 10000)
        int brace = rest.indexOf('}');
        if (brace >= 3) {
            r.altM = b91(rest, brace - 3, 3) - 10000;
            rest = rest.substring(0, brace - 3) + rest.substring(brace + 1);
        }
        // indicateur de type de poste en tete de commentaire (">", "]", "`"...) et suffixe ("=", "^"...)
        if (!rest.isEmpty() && (rest.charAt(0) == '>' || rest.charAt(0) == ']' || rest.charAt(0) == '`' || rest.charAt(0) == '\''))
            rest = rest.substring(1);
        comment(r, rest);
    }

    // ------------------------------------------------------------------ NMEA

    private static void nmea(Report r, String s) {
        String[] f = s.split(",");
        try {
            if (f[0].endsWith("RMC") && f.length > 8 && "A".equals(f[2])) {
                r.lat = ddmm(f[3], 2) * ("S".equals(f[4]) ? -1 : 1);
                r.lon = ddmm(f[5], 3) * ("W".equals(f[6]) ? -1 : 1);
                r.hasPos = true;
                if (!f[7].isEmpty()) r.speedKmh = Double.parseDouble(f[7]) * 1.852;
                if (!f[8].isEmpty()) r.course = (int) Math.round(Double.parseDouble(f[8]));
            } else if (f[0].endsWith("GGA") && f.length > 9 && !f[6].equals("0")) {
                r.lat = ddmm(f[2], 2) * ("S".equals(f[3]) ? -1 : 1);
                r.lon = ddmm(f[4], 3) * ("W".equals(f[5]) ? -1 : 1);
                r.hasPos = true;
                if (!f[9].isEmpty()) r.altM = Double.parseDouble(f[9]);
            }
        } catch (RuntimeException ignore) {
        }
        r.symCode = '>';
    }

    // ------------------------------------------------------------------ Symboles

    static String symbolName(char table, char code) {
        boolean alt = table != '/';
        switch (code) {
            case '>': return Tr.t("Voiture");
            case '-': return Tr.t("Maison");
            case '#': return Tr.t("Relais numérique");
            case '&': return Tr.t("Passerelle");
            case '_': return Tr.t("Météo");
            case 'k': return alt ? Tr.t("Véhicule") : Tr.t("Camion");
            case 'u': return Tr.t("Poids lourd");
            case 'v': return Tr.t("Fourgon");
            case 'j': return "Jeep";
            case '[': return Tr.t("Piéton");
            case 'b': return Tr.t("Vélo");
            case '<': return Tr.t("Moto");
            case 'O': return alt ? Tr.t("Fusée") : Tr.t("Ballon");
            case '\'': return Tr.t("Avion");
            case '^': return alt ? Tr.t("Aéronef") : Tr.t("Gros avion");
            case 'X': return Tr.t("Hélicoptère");
            case 's': return Tr.t("Bateau");
            case 'Y': return Tr.t("Voilier");
            case 'r': return Tr.t("Antenne");
            case 'a': return "Ambulance";
            case 'f': return Tr.t("Pompiers");
            case 'P': return Tr.t("Police");
            case 'y': return Tr.t("Maison (yagi)");
            case 'l': return Tr.t("Ordinateur");
            case 'n': return Tr.t("Nœud");
            case '`': return Tr.t("Antenne parabolique");
            case 'R': return Tr.t("Camping-car");
            case 'U': return "Bus";
            case 'S': return alt ? "Satellite" : Tr.t("Navette");
            case 'E': return Tr.t("Événement");
            default: return Tr.t("Symbole ") + table + code;
        }
    }

    // ------------------------------------------------------------------ Chemin jusqu'a la station de reception

    private static final Pattern CALL = Pattern.compile("[A-Z0-9]{1,3}[0-9][A-Z0-9]{0,3}[A-Z](-[0-9]{1,2})?");

    /**
     * Relais (indicatifs) ayant repete la trame, dans l'ordre : chemin TNC2 jusqu'au dernier « * » ;
     * alias generiques (WIDE1-1, WIDE2, TRACE, RELAY...) ignores. Liste vide = recue en direct.
     */
    static List<String> repeaters(String tnc2) {
        List<String> out = new ArrayList<>();
        if (tnc2 == null) return out;
        int gt = tnc2.indexOf('>'), colon = tnc2.indexOf(':');
        if (gt < 0 || colon < gt) return out;
        String[] f = tnc2.substring(gt + 1, colon).split(",");
        int last = -1;
        for (int i = 1; i < f.length; i++) if (f[i].trim().endsWith("*")) last = i;
        boolean prevCall = false;
        for (int i = 1; i <= last; i++) {
            String c = f[i].replace("*", "").trim().toUpperCase(Locale.ROOT);
            boolean call = CALL.matcher(c).matches();
            if (call && !out.contains(c)) out.add(c);
            // alias utilise sans indicatif devant : relais qui n'a pas insere le sien
            else if (!call && !prevCall) out.add(UNKNOWN_DIGI);
            prevCall = call;
        }
        return out;
    }

    /** Relais sans indicatif dans repeaters(). */
    static final String UNKNOWN_DIGI = "?";

    private static String digiName(String c) { return UNKNOWN_DIGI.equals(c) ? Tr.t("relais sans indicatif") : c; }

    /** Trame TNC2 contenue dans le detail d'une epingle APRS (derniere ligne « SRC>DST...:info »), sinon null. */
    static String tnc2In(String details) {
        if (details == null) return null;
        String[] l = details.split("\n");
        for (int i = l.length - 1; i >= 0; i--) {
            int gt = l[i].indexOf('>'), colon = l[i].indexOf(':');
            if (gt > 0 && colon > gt && l[i].substring(0, colon).indexOf(' ') < 0) return l[i]; // en-tete sans espace
        }
        return null;
    }

    /** Distance orthodromique en km. */
    static double km(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dp = p2 - p1, dl = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return 6371.0088 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Cap initial (degres, 0 = nord) de 1 vers 2. */
    static double bearing(double lat1, double lon1, double lat2, double lon2) {
        double p1 = Math.toRadians(lat1), p2 = Math.toRadians(lat2), dl = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dl) * Math.cos(p2), x = Math.cos(p1) * Math.sin(p2) - Math.sin(p1) * Math.cos(p2) * Math.cos(dl);
        return (Math.toDegrees(Math.atan2(y, x)) + 360) % 360;
    }

    /**
     * Texte du chemin jusqu'a moi. pts : positions {lat, lon} de la station, des relais connus (null si
     * position inconnue, dans l'ordre de reps) puis la mienne en dernier.
     */
    static String routeText(List<String> reps, List<double[]> pts) {
        double[] st = pts.get(0), me = pts.get(pts.size() - 1);
        StringBuilder sb = new StringBuilder();
        sb.append(Tr.t("Jusqu'à moi : ")).append(String.format(Locale.ROOT, "%.1f km", km(me[0], me[1], st[0], st[1])))
                .append(Tr.t(" · direction ")).append(Math.round(bearing(me[0], me[1], st[0], st[1]))).append('°');
        if (reps.isEmpty()) return sb.append('\n').append(Tr.t("Reçue en direct (sans relais)")).toString();
        sb.append('\n').append(Tr.t("Reçue par ")).append(digiName(reps.get(0)));
        for (int i = 1; i < reps.size(); i++) sb.append(" → ").append(digiName(reps.get(i)));
        double total = 0;
        double[] prev = null;
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < pts.size(); i++) {
            double[] p = pts.get(i);
            if (p == null) {
                if (!UNKNOWN_DIGI.equals(reps.get(i - 1))) unknown.add(reps.get(i - 1));
                continue;
            }
            if (prev != null) total += km(prev[0], prev[1], p[0], p[1]);
            prev = p;
        }
        sb.append(" → ").append(Tr.t("moi")).append('\n').append(Tr.t("Parcours : ")).append(String.format(Locale.ROOT, "%.1f km", total));
        if (!unknown.isEmpty()) sb.append(Tr.t(" (position inconnue : ")).append(String.join(", ", unknown)).append(')');
        return sb.toString();
    }

    static String fmtPos(double lat, double lon) {
        return String.format(Locale.ROOT, "%.5f, %.5f", lat, lon);
    }
}
