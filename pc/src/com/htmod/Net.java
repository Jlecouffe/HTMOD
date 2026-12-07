/*
 * HTMod RÉSEAU : collecte des décodages de TOUTES les radios connectées vers une base MySQL / MariaDB
 * (serveur phpMyAdmin). L'onglet RÉSEAU saisit l'adresse du serveur, le port, la base, l'utilisateur,
 * le mot de passe et le nom de table ; il génère le SQL de création des tables (à importer une fois
 * dans phpMyAdmin) puis, une fois activé, insère en direct chaque trame APRS, message POCSAG et image
 * SSTV reçue. Trois tables : <nom>_aprs, <nom>_pocsag, <nom>_sstv (image en LONGBLOB).
 *
 * Les insertions passent par un fil dédié (jamais sur le fil graphique) ; en cas de serveur injoignable
 * les insertions ratées sont GARDÉES et rejouées automatiquement dès que le serveur répond à nouveau
 * (plus besoin de « forcewrite » après une coupure), sans bloquer l'appli ni perdre le décodage local.
 */
package com.htmod;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.prefs.Preferences;

final class Net {
    interface Log { void log(String s); }

    private final Preferences prefs = Preferences.userRoot().node("htmod");
    private final Log logger;
    private final ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "htmod-net");
        t.setDaemon(true);
        return t;
    });

    private volatile boolean enabled;
    private volatile Connection conn;
    private volatile long nextTry;            // ms : pas de reconnexion avant cette date (anti-martèlement)
    private volatile boolean warned;          // un seul avertissement par panne

    Net(Log logger) {
        this.logger = logger;
        this.enabled = prefs.getBoolean("netOn", false);
    }

    // ------------------------------------------------------------------ Réglages (persistés)

    String host()  { return prefs.get("netHost", ""); }
    int    port()  { return prefs.getInt("netPort", 3306); }
    String base()  { return prefs.get("netBase", ""); }
    String user()  { return prefs.get("netUser", ""); }
    String pass()  { return prefs.get("netPass", ""); }
    String rawTable() { return prefs.get("netTable", "htmod"); }

    void setHost(String s)  { prefs.put("netHost", s.trim()); drop(); }
    void setPort(int p)     { prefs.putInt("netPort", p); drop(); }
    void setBase(String s)  { prefs.put("netBase", s.trim()); drop(); }
    void setUser(String s)  { prefs.put("netUser", s.trim()); drop(); }
    void setPass(String s)  { prefs.put("netPass", s); drop(); }
    void setTable(String s) { prefs.put("netTable", s.trim()); resetCursor(); }

    boolean enabled() { return enabled; }

    void setEnabled(boolean v) {
        enabled = v;
        prefs.putBoolean("netOn", v);
        if (!v) drop();
        else { nextTry = 0; warned = false; }
    }

    /** Nom de table nettoyé (lettres, chiffres, « _ » ; jamais vide, jamais commençant par un chiffre). */
    String table() { return sanitize(rawTable()); }

    static String sanitize(String name) {
        String s = name == null ? "" : name.trim();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '_') b.append(c);
        }
        if (b.length() == 0) return "htmod";
        if (Character.isDigit(b.charAt(0))) b.insert(0, 't');
        return b.toString();
    }

    private String url() {
        return "jdbc:mariadb://" + host() + ":" + port() + "/" + base()
                + "?connectTimeout=8000&socketTimeout=20000&tcpKeepAlive=true";
    }

    // ------------------------------------------------------------------ SQL de création (import manuel)

    /** CREATE TABLE des trois tables, à coller dans phpMyAdmin (onglet SQL). */
    String createSql() {
        String t = table();
        StringBuilder b = new StringBuilder();
        b.append("-- HTMod réseau : tables de collecte (").append(t).append(")\n");
        b.append("-- À importer une fois dans phpMyAdmin (onglet SQL de la base « ").append(base()).append(" »).\n\n");

        b.append("CREATE TABLE IF NOT EXISTS `").append(t).append("_aprs` (\n")
         .append("  `id` BIGINT NOT NULL AUTO_INCREMENT,\n")
         .append("  `recu` DATETIME NOT NULL,\n")
         .append("  `radio` VARCHAR(40) NOT NULL,\n")
         .append("  `indicatif` VARCHAR(16) NOT NULL,\n")
         .append("  `destinataire` VARCHAR(16) NULL,\n")
         .append("  `type` VARCHAR(24) NULL,\n")
         .append("  `lat` DOUBLE NULL,\n")
         .append("  `lon` DOUBLE NULL,\n")
         .append("  `symbole` VARCHAR(4) NULL,\n")
         .append("  `info` TEXT NULL,\n")
         .append("  `tnc2` TEXT NULL,\n")
         .append("  PRIMARY KEY (`id`),\n")
         .append("  KEY `idx_indicatif` (`indicatif`),\n")
         .append("  KEY `idx_recu` (`recu`)\n")
         .append(") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n\n");

        b.append("CREATE TABLE IF NOT EXISTS `").append(t).append("_pocsag` (\n")
         .append("  `id` BIGINT NOT NULL AUTO_INCREMENT,\n")
         .append("  `recu` DATETIME NOT NULL,\n")
         .append("  `radio` VARCHAR(40) NOT NULL,\n")
         .append("  `ric` VARCHAR(16) NULL,\n")
         .append("  `fonction` VARCHAR(8) NULL,\n")
         .append("  `debit` VARCHAR(16) NULL,\n")
         .append("  `type` VARCHAR(16) NULL,\n")
         .append("  `message` TEXT NULL,\n")
         .append("  PRIMARY KEY (`id`),\n")
         .append("  KEY `idx_ric` (`ric`),\n")
         .append("  KEY `idx_recu` (`recu`)\n")
         .append(") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n\n");

        b.append("CREATE TABLE IF NOT EXISTS `").append(t).append("_sstv` (\n")
         .append("  `id` BIGINT NOT NULL AUTO_INCREMENT,\n")
         .append("  `recu` DATETIME NOT NULL,\n")
         .append("  `radio` VARCHAR(40) NOT NULL,\n")
         .append("  `mode` VARCHAR(24) NULL,\n")
         .append("  `station` VARCHAR(16) NULL,\n")
         .append("  `largeur` INT NULL,\n")
         .append("  `hauteur` INT NULL,\n")
         .append("  `complete` TINYINT(1) NOT NULL DEFAULT 1,\n")
         .append("  `format` VARCHAR(8) NOT NULL DEFAULT 'PNG',\n")
         .append("  `image` LONGBLOB NULL,\n")
         .append("  PRIMARY KEY (`id`),\n")
         .append("  KEY `idx_recu` (`recu`)\n")
         .append(") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;\n");
        return b.toString();
    }

    // ------------------------------------------------------------------ Connexion

    private void drop() { closeQuiet(); resetCursor(); }

    private void closeQuiet() {
        Connection c = conn;
        conn = null;
        if (c != null) try { c.close(); } catch (SQLException ignore) { }
    }

    /** Teste la connexion (bloquant, à appeler hors du fil graphique) ; renvoie null si OK, sinon le message. */
    String test() {
        if (host().isEmpty() || base().isEmpty()) return Tr.t("Adresse du serveur et nom de la base requis.");
        try {
            Class.forName("org.mariadb.jdbc.Driver");
            try (Connection c = DriverManager.getConnection(url(), user(), pass())) {
                return c.isValid(8) ? null : Tr.t("Connexion ouverte mais invalide.");
            }
        } catch (ClassNotFoundException e) {
            return Tr.t("Pilote MariaDB absent (lib manquante).");
        } catch (SQLException e) {
            return Tr.t("Échec : ") + e.getMessage();
        }
    }

    private Connection conn() throws SQLException {
        Connection c = conn;
        try {
            if (c != null && c.isValid(2)) return c;
        } catch (SQLException ignore) { }
        closeQuiet();
        long now = System.currentTimeMillis();
        if (now < nextTry) throw new SQLException("backoff");
        try {
            Class.forName("org.mariadb.jdbc.Driver");
        } catch (ClassNotFoundException e) {
            nextTry = now + 60_000;
            throw new SQLException("pilote MariaDB absent");
        }
        c = DriverManager.getConnection(url(), user(), pass());
        conn = c;
        warned = false;
        logger.log(Tr.t("Réseau : connecté à ") + host() + "/" + base());
        return c;
    }

    private void fail(Exception e) {
        nextTry = System.currentTimeMillis() + 30_000;       // on laisse souffler le serveur
        closeQuiet();
        if (!warned) {
            warned = true;
            logger.log(Tr.t("Réseau : insertion impossible (") + e.getMessage()
                    + Tr.t("), les décodages sont gardés et seront écrits dès le retour du serveur"));
        }
    }

    // ------------------------------------------------------------------ Insertions (fil dédié, rejeu automatique)

    /** Une insertion à exécuter sur la connexion ; en cas d'échec elle est gardée et rejouée plus tard. */
    private interface Insert { void run(Connection c) throws Exception; }

    private final AtomicInteger waiting = new AtomicInteger();   // insertions en attente de rejeu
    private static final int MAX_WAITING = 5000;                 // borne mémoire : au-delà on abandonne les nouvelles

    private void submit(Insert job) {
        if (!enabled) return;
        exec.execute(() -> run(job, false));
    }

    /** Exécute l'insertion ; si le serveur est injoignable, la replanifie après le délai anti-martèlement. */
    private void run(Insert job, boolean replay) {
        if (replay) waiting.decrementAndGet();
        if (!enabled) return;                                    // collecte désactivée entre-temps : on abandonne
        try {
            job.run(conn());
        } catch (Exception e) {
            fail(e);
            if (waiting.get() < MAX_WAITING) {
                waiting.incrementAndGet();
                long delay = Math.max(nextTry - System.currentTimeMillis(), 1_000) + 500;
                exec.schedule(() -> run(job, true), delay, TimeUnit.MILLISECONDS);
            }
        }
    }

    void insertAprs(String radio, long time, String callsign, String dest, String type,
                    Double lat, Double lon, String symbol, String info, String tnc2) {
        submit(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO `" + table()
                    + "_aprs`(recu,radio,indicatif,destinataire,type,lat,lon,symbole,info,tnc2) VALUES(?,?,?,?,?,?,?,?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setTimestamp(1, new Timestamp(time));
            ps.setString(2, cut(radio, 40));
            ps.setString(3, cut(callsign, 16));
            setStr(ps, 4, cut(dest, 16));
            setStr(ps, 5, cut(type, 24));
            if (lat != null) ps.setDouble(6, lat); else ps.setNull(6, Types.DOUBLE);
            if (lon != null) ps.setDouble(7, lon); else ps.setNull(7, Types.DOUBLE);
            setStr(ps, 8, cut(symbol, 4));
            setStr(ps, 9, info);
            setStr(ps, 10, tnc2);
            ps.executeUpdate();
            remember("a", ps);
            ps.close();
        });
    }

    void insertPocsag(String radio, long time, String ric, String func, String baud, String type, String message) {
        submit(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO `" + table()
                    + "_pocsag`(recu,radio,ric,fonction,debit,type,message) VALUES(?,?,?,?,?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setTimestamp(1, new Timestamp(time));
            ps.setString(2, cut(radio, 40));
            setStr(ps, 3, cut(ric, 16));
            setStr(ps, 4, cut(func, 8));
            setStr(ps, 5, cut(baud, 16));
            setStr(ps, 6, cut(type, 16));
            setStr(ps, 7, message);
            ps.executeUpdate();
            remember("p", ps);
            ps.close();
        });
    }

    void insertSstv(String radio, long time, String mode, String station, byte[] png, int w, int h, boolean complete) {
        submit(c -> {
            PreparedStatement ps = c.prepareStatement("INSERT INTO `" + table()
                    + "_sstv`(recu,radio,mode,station,largeur,hauteur,complete,format,image) VALUES(?,?,?,?,?,?,?,?,?)",
                    java.sql.Statement.RETURN_GENERATED_KEYS);
            ps.setTimestamp(1, new Timestamp(time));
            ps.setString(2, cut(radio, 40));
            setStr(ps, 3, cut(mode, 24));
            setStr(ps, 4, cut(station, 16));
            ps.setInt(5, w);
            ps.setInt(6, h);
            ps.setInt(7, complete ? 1 : 0);
            ps.setString(8, "PNG");
            if (png != null) ps.setBytes(9, png); else ps.setNull(9, Types.LONGVARBINARY);
            ps.executeUpdate();
            remember("s", ps);
            ps.close();
        });
    }

    // ------------------------------------------------------------------ Réceptions des AUTRES radios (sondage)

    /** Réceptions des autres radios du réseau, lues dans la base, à montrer dans les onglets.
     *  Appelées sur le fil réseau : passer par SwingUtilities.invokeLater pour l'interface. */
    interface Receiver {
        void netAprs(String radio, long time, String call, String type, Double lat, Double lon,
                     String symbol, String info, String tnc2);
        void netPocsag(String radio, long time, String ric, String func, String baud, String type, String message);
        void netSstv(String radio, long time, String mode, byte[] png, boolean complete);
    }

    /** ids insérés par CE poste (« a:12 », « p:3 », « s:7 ») : jamais réinjectés dans les onglets. */
    private final java.util.LinkedHashSet<String> mine = new java.util.LinkedHashSet<>();

    private void remember(String kind, PreparedStatement ps) {
        try (java.sql.ResultSet rs = ps.getGeneratedKeys()) {
            if (rs.next()) synchronized (mine) {
                mine.add(kind + ":" + rs.getLong(1));
                if (mine.size() > 4000) { java.util.Iterator<String> it = mine.iterator(); it.next(); it.remove(); }
            }
        } catch (SQLException ignore) { }
    }

    private boolean isMine(String kind, long id) {
        synchronized (mine) { return mine.contains(kind + ":" + id); }
    }

    private Receiver receiver;
    private final long[] lastSeen = {-1, -1, -1};        // dernier id vu : aprs, pocsag, sstv (-1 = pas encore initialisé)

    /** Démarre le sondage de la base (toutes les 10 s, sur le fil réseau) : les lignes insérées par les
     *  autres radios APRÈS le démarrage sont transmises au Receiver. L'historique n'est pas rejoué. */
    void startPolling(Receiver r) {
        receiver = r;
        exec.scheduleWithFixedDelay(this::poll, 5, 10, TimeUnit.SECONDS);
    }

    /** Oublie la position de lecture (serveur ou table changés). */
    private void resetCursor() { lastSeen[0] = lastSeen[1] = lastSeen[2] = -1; }

    private void poll() {
        if (!enabled || receiver == null) return;
        try {
            Connection c = conn();
            pollTable(c, 0, "_aprs", "id,recu,radio,indicatif,type,lat,lon,symbole,info,tnc2");
            pollTable(c, 1, "_pocsag", "id,recu,radio,ric,fonction,debit,type,message");
            pollTable(c, 2, "_sstv", "id,recu,radio,mode,complete,image");
        } catch (Exception e) {
            // serveur injoignable : fail()/backoff gèrent déjà la reconnexion, on retentera au tour suivant
        }
    }

    private void pollTable(Connection c, int k, String suffix, String cols) throws SQLException {
        String t = table();
        if (lastSeen[k] < 0) {                           // premier tour : on part de la fin, sans rejouer l'historique
            try (java.sql.Statement st = c.createStatement();
                 java.sql.ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(id),0) FROM `" + t + suffix + "`")) {
                rs.next();
                lastSeen[k] = rs.getLong(1);
            }
            return;
        }
        try (PreparedStatement ps = c.prepareStatement("SELECT " + cols + " FROM `" + t + suffix
                + "` WHERE id>? ORDER BY id LIMIT 200")) {
            ps.setLong(1, lastSeen[k]);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    long id = rs.getLong(1);
                    lastSeen[k] = id;
                    if (isMine(k == 0 ? "a" : k == 1 ? "p" : "s", id)) continue;
                    Timestamp ts = rs.getTimestamp(2);
                    long time = ts == null ? System.currentTimeMillis() : ts.getTime();
                    String radio = rs.getString(3);
                    if (k == 0) {
                        Object lat = rs.getObject(6), lon = rs.getObject(7);
                        receiver.netAprs(radio, time, rs.getString(4), rs.getString(5),
                                lat == null ? null : ((Number) lat).doubleValue(),
                                lon == null ? null : ((Number) lon).doubleValue(),
                                rs.getString(8), rs.getString(9), rs.getString(10));
                    } else if (k == 1) {
                        receiver.netPocsag(radio, time, rs.getString(4), rs.getString(5),
                                rs.getString(6), rs.getString(7), rs.getString(8));
                    } else {
                        receiver.netSstv(radio, time, rs.getString(4), rs.getBytes(6), rs.getInt(5) != 0);
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ Lecture (vue « Réceptions du réseau »)

    /** Dernières lignes d'une table (id décroissant), SANS l'image SSTV (voir readSstvImage).
     *  kind : "aprs", "pocsag" ou "sstv". Bloquant : à appeler hors du fil graphique. */
    java.util.List<Object[]> readRows(String kind, int limit) throws Exception {
        String t = table();
        int n = Math.max(1, Math.min(limit, 1000));
        String sql;
        if ("aprs".equals(kind))
            sql = "SELECT id,recu,radio,indicatif,type,lat,lon,info FROM `" + t + "_aprs` ORDER BY id DESC LIMIT " + n;
        else if ("pocsag".equals(kind))
            sql = "SELECT id,recu,radio,ric,fonction,debit,type,message FROM `" + t + "_pocsag` ORDER BY id DESC LIMIT " + n;
        else
            sql = "SELECT id,recu,radio,mode,largeur,hauteur,complete FROM `" + t + "_sstv` ORDER BY id DESC LIMIT " + n;
        Class.forName("org.mariadb.jdbc.Driver");
        try (Connection c = DriverManager.getConnection(url(), user(), pass());
             java.sql.Statement st = c.createStatement();
             java.sql.ResultSet rs = st.executeQuery(sql)) {
            int cols = rs.getMetaData().getColumnCount();
            java.util.List<Object[]> out = new java.util.ArrayList<>();
            while (rs.next()) {
                Object[] row = new Object[cols];
                for (int i = 0; i < cols; i++) row[i] = rs.getObject(i + 1);
                out.add(row);
            }
            return out;
        }
    }

    /** Image PNG d'une ligne SSTV (LONGBLOB) ; null si absente. Bloquant : hors du fil graphique. */
    byte[] readSstvImage(long id) throws Exception {
        Class.forName("org.mariadb.jdbc.Driver");
        try (Connection c = DriverManager.getConnection(url(), user(), pass());
             PreparedStatement ps = c.prepareStatement("SELECT image FROM `" + table() + "_sstv` WHERE id=?")) {
            ps.setLong(1, id);
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getBytes(1) : null;
            }
        }
    }

    private static void setStr(PreparedStatement ps, int i, String s) throws SQLException {
        if (s == null) ps.setNull(i, Types.VARCHAR); else ps.setString(i, s);
    }

    private static String cut(String s, int max) {
        if (s == null) return null;
        s = s.trim();
        return s.length() > max ? s.substring(0, max) : s;
    }
}
