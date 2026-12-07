/*
 * HTMOD Windows : emission APRS (colonne droite de l'onglet APRS).
 * Les parametres viennent du poste (READ_BSS_SETTINGS, GET_APRS_PATH, GET_POSITION) : indicatif et SSID,
 * symbole, commentaire de balise, intervalle, chemin, position GPS (a defaut, la position d'observation
 * de l'onglet Satellites). La trame est confiee au TNC du poste (HT_SEND_DATA), qui l'emet en AFSK 1200
 * sur le canal nomme « APRS » s'il existe, sinon sur le canal du VFO A ; pas besoin du canal audio.
 * Emission manuelle (ÉMETTRE TRAME) ou balise automatique a l'intervalle du poste, en bande radioamateur.
 * MODIFIER LES RÉGLAGES : tous les reglages APRS du poste (WRITE_BSS_SETTINGS, SET_APRS_PATH), relus ensuite.
 */
package com.htmod;

import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.prefs.Preferences;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JDialog;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;

final class AprsTxPanel extends Shack.Card {
    interface Host {
        Radio radio();
        void log(String s);
        /** Trame emise : ajoutee au trafic APRS comme une trame recue. */
        void sent(byte[] frame);
    }

    static final String TOCALL = "APZHTM"; // APZ = logiciel experimental (liste des tocalls APRS)
    static final String DEFAULT_PATH = "WIDE1-1,WIDE2-1";

    private final Host host;
    private final Preferences prefs = Preferences.userRoot().node("htmod");
    private final JTextArea params = new JTextArea();
    private final JTextField infoField = Shack.field("", 24);
    private final JLabel statusLbl = Shack.label(" ", Shack.mono(11.5f), Shack.MUTED);
    private final Shack.Key sendKey = new Shack.Key(Tr.t("ÉMETTRE TRAME")).primary().font(Shack.bold(13f));
    private final Shack.Switch autoSw = new Shack.Switch(Tr.t("Balise automatique (intervalle du poste)"), false);
    private volatile byte[] pending;
    private long lastSent;
    /** Reglages en cours d'enregistrement : objet lu avant l'ecriture (la relecture en cree un nouveau). */
    private Radio.AprsSettings savedFrom;

    AprsTxPanel(Host host) {
        super(16);
        this.host = host;
        setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
        setBorder(new EmptyBorder(12, 16, 12, 16));
        setPreferredSize(new Dimension(400, 100));
        add(left(Shack.label(Tr.t("ÉMISSION APRS · RÉGLAGES DU POSTE"), Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED)));
        add(Box.createVerticalStrut(8));
        params.setEditable(false);
        params.setOpaque(false);
        params.setFont(Shack.mono(12f));
        params.setForeground(Shack.TEXT2);
        params.setLineWrap(true);
        params.setWrapStyleWord(true);
        params.setMaximumSize(new Dimension(Integer.MAX_VALUE, 220));
        add(left(params));
        Shack.Key reload = new Shack.Key(Tr.t("RELIRE LE POSTE")).font(Shack.bold(11.5f));
        reload.addActionListener(e -> reload());
        reload.setPreferredSize(new Dimension(150, 36));
        Shack.Key edit = new Shack.Key(Tr.t("MODIFIER LES RÉGLAGES")).font(Shack.bold(11.5f));
        edit.addActionListener(e -> editSettings());
        edit.setPreferredSize(new Dimension(190, 36));
        JPanel keys = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        keys.setOpaque(false);
        keys.add(reload);
        keys.add(Box.createHorizontalStrut(8));
        keys.add(edit);
        keys.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        add(left(keys));
        add(Box.createVerticalStrut(10));
        add(left(caption(Tr.t("Champ d'information (vide = balise de position)"))));
        infoField.setText(prefs.get("aprsTxInfo", ""));
        infoField.setToolTipText(Tr.t("Ex. « >En écoute » (statut) ou « :F4ABC    :Bonjour » (message) ; vide = position + commentaire du poste"));
        infoField.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        add(left(infoField));
        add(Box.createVerticalStrut(6));
        autoSw.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        autoSw.addActionListener(e -> setAuto(autoSw.isOn(), this::confirm, this::warn));
        add(left(autoSw));
        add(Box.createVerticalStrut(6));
        add(left(statusLbl));
        add(Box.createVerticalStrut(8));
        sendKey.setMaximumSize(new Dimension(Integer.MAX_VALUE, 48));
        sendKey.setPreferredSize(new Dimension(360, 48));
        sendKey.addActionListener(e -> {
            prefs.put("aprsTxInfo", infoField.getText());
            send(infoField.getText(), this::warn);
        });
        add(left(sendKey));
        add(Box.createVerticalStrut(8));
        JLabel note = new JLabel(Tr.t("<html><body style='width:270px'>La trame est modulée par le TNC du poste (AFSK 1200) ")
                + Tr.t("et émise dès que le canal est libre, sur le canal nommé « APRS » s'il existe, sinon sur celui du VFO A. ")
                + Tr.t("Indicatif, symbole, chemin, commentaire et balise se règlent avec MODIFIER LES RÉGLAGES. Réservé aux radioamateurs.</body></html>"));
        note.setFont(Shack.body(11.5f));
        note.setForeground(Shack.MUTED);
        add(left(note));
        add(Box.createVerticalGlue());
        new Timer(1000, e -> tickAuto()).start();
        refresh();
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static JLabel caption(String s) {
        JLabel l = Shack.label(s, Shack.body(12f), Shack.MUTED);
        l.setBorder(new EmptyBorder(6, 0, 4, 0));
        return l;
    }

    private void warn(String s) { JOptionPane.showMessageDialog(this, s, "APRS", JOptionPane.WARNING_MESSAGE); }

    private boolean confirm(String s) {
        return JOptionPane.showConfirmDialog(this, s, "APRS", JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE) == JOptionPane.OK_OPTION;
    }

    private void status(String s, Color c) {
        statusLbl.setText(s);
        statusLbl.setForeground(c);
    }

    void reload() {
        Radio r = host.radio();
        if (!r.isRunning()) { warn(Tr.t("Connectez d'abord le poste.")); return; }
        r.readAprsSettings();
        status(Tr.t("Lecture des réglages APRS du poste…"), Shack.MUTED);
    }

    // ------------------------------------------------------------------ Parametres

    /** Canal d'emission : canal memoire nomme « APRS », sinon -1 (canal du VFO A). */
    private static int aprsChannel(Radio r) {
        for (int i = 0; i < r.channelCount(); i++)
            if (r.channelName(i).toUpperCase(Locale.ROOT).contains("APRS")) return i;
        return -1;
    }

    private static long txHz(Radio r, int ch) {
        if (ch < 0) ch = r.channelA();
        Radio.Channel c = r.channel(ch);
        if (c != null && c.txDisable) return 0;
        return r.channelTxHz(ch);
    }

    private static List<String> path(Radio r) {
        String p = r.aprsPath();
        if (p == null || p.trim().isEmpty()) p = DEFAULT_PATH;
        List<String> l = new ArrayList<>();
        for (String s : p.split("[,\\s]+")) if (!s.isEmpty()) l.add(s.toUpperCase(Locale.ROOT));
        return l;
    }

    /** Position a emettre : GPS du poste, sinon position d'observation ; null si aucune. */
    private double[] position(Radio r) {
        if (r.gpsLocked() && !Double.isNaN(r.gpsLat())) return new double[]{r.gpsLat(), r.gpsLon(), 1};
        try {
            double lat = Double.parseDouble(prefs.get("obsLat", "")), lon = Double.parseDouble(prefs.get("obsLon", ""));
            if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) return new double[]{lat, lon, 0};
        } catch (NumberFormatException ignore) {
        }
        return null;
    }

    /** Rafraichit l'affichage des parametres lus dans le poste (fil Swing). */
    void refresh() {
        Radio r = host.radio();
        Radio.AprsSettings a = r.aprsSettings();
        StringBuilder sb = new StringBuilder();
        if (!r.isRunning()) sb.append(Tr.t("Poste non connecté."));
        else if (a == null) sb.append(Tr.t("Réglages APRS pas encore lus…"));
        else {
            int ch = aprsChannel(r);
            long hz = txHz(r, ch);
            double[] pos = position(r);
            sb.append(Tr.pad("Indicatif", 12)).append(a.source().isEmpty() ? Tr.t("(non réglé dans le poste)") : a.source()).append('\n');
            sb.append(Tr.pad("Symbole", 12)).append(a.symbol.isEmpty() ? Tr.t("(aucun, /[ par défaut)") : a.symbol + "  " + Aprs.symbolName(symTable(a), symCode(a))).append('\n');
            sb.append(Tr.pad("Chemin", 12)).append(String.join(",", path(r))).append(r.aprsPath() == null || r.aprsPath().isEmpty() ? Tr.t(" (défaut)") : "").append('\n');
            sb.append(Tr.pad("Commentaire", 12)).append(a.beacon.isEmpty() ? Tr.t("(aucun)") : a.beacon).append('\n');
            sb.append(Tr.pad("Intervalle", 12)).append(a.intervalS > 0 ? a.intervalS + " s" : Tr.t("(non réglé)"))
                    .append(a.shareLocation ? Tr.t(" · partage de position actif") : "").append(a.smartBeacon ? " · SmartBeacon" : "").append('\n');
            sb.append(Tr.pad("Format", 12)).append(a.packetFormat == 1 ? "APRS" : Tr.t("BSS (le poste émet en BSS ; HTMod émet en APRS)")).append('\n');
            sb.append(Tr.pad("Position", 12)).append(pos == null ? Tr.t("aucune (GPS du poste sans fix, pas de position d'observation)")
                    : Aprs.fmtPos(pos[0], pos[1]) + (pos[2] > 0 ? Tr.t(" (GPS du poste)") : Tr.t(" (position d'observation)"))).append('\n');
            sb.append(Tr.pad("Canal", 12)).append(ch >= 0 ? (ch + 1) + " " + r.channelName(ch) : Tr.t("VFO A (pas de canal « APRS »)"))
                    .append(hz > 0 ? " · " + Bandscope.mhz(hz) + " MHz" + (PocsagPanel.amateur(hz) ? "" : Tr.t(" (hors bande radioamateur)")) : Tr.t(" · émission interdite"));
        }
        params.setText(sb.toString());
        String msg = r.takeAprsWriteMsg();
        if (msg != null) { savedFrom = null; status(msg, Shack.RED); }
        else if (savedFrom != null && a != null && a != savedFrom) { savedFrom = null; status(Tr.t("Réglages enregistrés et relus dans le poste."), Shack.GREEN); }
        else if (savedFrom != null && !r.isRunning()) savedFrom = null;
        boolean busy = pending != null;
        sendKey.setText(busy ? Tr.t("EN ATTENTE DU CANAL…") : Tr.t("ÉMETTRE TRAME"));
    }

    private static char symTable(Radio.AprsSettings a) { return a.symbol.length() >= 2 ? a.symbol.charAt(0) : '/'; }

    private static char symCode(Radio.AprsSettings a) {
        return a.symbol.length() >= 2 ? a.symbol.charAt(1) : a.symbol.length() == 1 ? a.symbol.charAt(0) : '[';
    }

    /** Champ d'information « !DDMM.mmN/DDDMM.mmE[commentaire » (position non compressee, sans messagerie). */
    static String positionInfo(double lat, double lon, char table, char code, String comment) {
        double la = Math.abs(lat), lo = Math.abs(lon);
        int ld = (int) la, od = (int) lo;
        double lm = (la - ld) * 60, om = (lo - od) * 60;
        if (lm >= 59.995) { ld++; lm = 0; }
        if (om >= 59.995) { od++; om = 0; }
        return String.format(Locale.ROOT, "!%02d%05.2f%c%c%03d%05.2f%c%c%s", ld, lm, lat < 0 ? 'S' : 'N', table,
                od, om, lon < 0 ? 'W' : 'E', code, comment == null ? "" : comment);
    }

    // ------------------------------------------------------------------ Modification des reglages du poste

    private static final String[] SYMBOLS = {"/[", "/>", "/k", "/v", "/u", "/j", "/<", "/b", "/R", "/U", "/-", "/y", "/r", "/#", "/&", "/_",
            "/'", "/X", "/O", "/s", "/Y", "/a", "/f", "/P", "/l", "/n", "\\k", "\\S"};

    /** Texte ASCII imprimable (le poste ne stocke pas les accents). */
    private static String ascii(String s) {
        String n = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        StringBuilder b = new StringBuilder();
        for (char c : n.toCharArray()) if (c >= ' ' && c <= '~') b.append(c);
        return b.toString().trim();
    }

    private static int intField(JTextField f, int lo, int hi, String name) {
        String t = f.getText().trim();
        int v;
        try { v = t.isEmpty() ? 0 : Integer.parseInt(t); } catch (NumberFormatException e) { v = -1; }
        if (v < lo || v > hi) throw new IllegalArgumentException(name + Tr.t(" : valeur entre ") + lo + Tr.t(" et ") + hi + ".");
        return v;
    }

    private static JLabel cap(String s) {
        JLabel l = Shack.label(s, Shack.body(12f), Shack.MUTED);
        l.setBorder(new EmptyBorder(10, 2, 4, 0));
        return l;
    }

    private static JLabel head(String s) {
        JLabel l = Shack.label(s.toUpperCase(Locale.ROOT), Shack.tracked(Shack.mono(10f), 0.14f), Shack.AMBER);
        l.setBorder(new EmptyBorder(14, 0, 2, 0));
        return l;
    }

    private static JPanel rowOf(JComponent... cs) {
        JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        r.setOpaque(false);
        for (JComponent c : cs) r.add(c);
        return r;
    }

    /** Petit bloc « titre au-dessus du champ ». */
    private static JPanel col(String t, JComponent c) {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        JLabel l = cap(t);
        l.setBorder(new EmptyBorder(6, 2, 4, 0));
        p.add(left(l));
        p.add(left(c));
        return p;
    }

    /** Fenetre de modification de tous les reglages APRS du poste. */
    void editSettings() {
        Radio r = host.radio();
        if (!r.isRunning()) { warn(Tr.t("Connectez d'abord le poste.")); return; }
        Radio.AprsSettings a = r.aprsSettings();
        if (a == null) { r.readAprsSettings(); warn(Tr.t("Réglages APRS du poste pas encore lus, réessayez dans un instant.")); return; }
        JDialog d = new JDialog(SwingUtilities.getWindowAncestor(this), Tr.t("Réglages APRS du poste"));
        d.setModal(true);
        JPanel p = new JPanel();
        p.setBackground(Shack.BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(10, 18, 14, 18));

        JTextField call = Shack.field(a.callsign, 8), ssid = Shack.field(String.valueOf(a.ssid), 3);
        JTextField sym = Shack.field(a.symbol, 3), comment = Shack.field(a.beacon, 20);
        JTextField path = Shack.field(r.aprsPath() == null ? "" : r.aprsPath(), 20);
        JTextField interval = Shack.field(String.valueOf(a.intervalS), 6);
        JTextField pttId = Shack.field(a.pttIdInfo, 14);
        JTextField fwd = Shack.field(String.valueOf(a.maxFwdTimes), 3), ttl = Shack.field(String.valueOf(a.timeToLive), 3);
        path.setToolTipText(DEFAULT_PATH);
        JLabel symName = Shack.label(" ", Shack.body(12.5f), Shack.TEXT2);
        Runnable showSym = () -> {
            String t = sym.getText().trim();
            symName.setText(t.length() == 2 ? Aprs.symbolName(t.charAt(0), t.charAt(1)) : t.isEmpty() ? Tr.t("(aucun, /[ par défaut)") : Tr.t("2 caractères : table puis code"));
        };
        sym.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { showSym.run(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { showSym.run(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { showSym.run(); }
        });
        showSym.run();
        Shack.Key pick = new Shack.Key(Tr.t("CHOISIR")).font(Shack.bold(11.5f));
        pick.setPreferredSize(new Dimension(100, 36));
        pick.addActionListener(e -> {
            JPopupMenu m = new JPopupMenu();
            for (String c : SYMBOLS) {
                JMenuItem it = new JMenuItem(c + "   " + Aprs.symbolName(c.charAt(0), c.charAt(1)));
                it.addActionListener(ev -> sym.setText(c));
                m.add(it);
            }
            m.show(pick, 0, pick.getHeight());
        });
        Shack.Switch share = new Shack.Switch(Tr.t("Balise de position du poste (partage de position)"), a.shareLocation);
        Shack.Switch smart = new Shack.Switch(Tr.t("SmartBeacon (intervalle selon la vitesse)"), a.smartBeacon);
        Shack.Switch pttPos = new Shack.Switch(Tr.t("Envoyer la position au relâchement du PTT"), a.sendLocationOnPtt);
        Shack.Switch pttIdSw = new Shack.Switch(Tr.t("Envoyer le texte d'identification au relâchement du PTT"), a.sendIdOnPtt);
        Shack.Switch volt = new Shack.Switch(Tr.t("Joindre la tension de la batterie"), a.sendVoltage);
        Shack.Switch check = new Shack.Switch(Tr.t("Autoriser la demande de position à distance"), a.allowPositionCheck);
        int[] fmt = {a.packetFormat == 1 ? 1 : 0};
        JPanel fmtKeys = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        fmtKeys.setOpaque(false);
        Shack.choice(fmtKeys, new String[]{"BSS", "APRS"}, fmt[0], i -> fmt[0] = i);

        p.add(left(head(Tr.t("Station"))));
        p.add(left(rowOf(col(Tr.t("Indicatif"), call), col("SSID", ssid))));
        p.add(left(col(Tr.t("Symbole (table + code)"), rowOf(sym, pick, symName))));
        p.add(left(col(Tr.t("Commentaire de balise"), comment)));
        p.add(left(col(Tr.t("Chemin (relais)"), path)));
        JLabel note = Shack.label(Tr.t("SSID courants : 0 station fixe, 7 portatif, 9 véhicule. Chemin habituel : WIDE1-1,WIDE2-1 (vide = défaut)."),
                Shack.body(11.5f), Shack.MUTED);
        note.setBorder(new EmptyBorder(6, 2, 0, 0));
        p.add(left(note));
        p.add(left(head(Tr.t("Balise"))));
        p.add(left(col(Tr.t("Intervalle (secondes, par pas de 10)"), interval)));
        p.add(left(cap(Tr.t("Format des trames du poste"))));
        p.add(left(fmtKeys));
        p.add(left(head("PTT")));
        p.add(left(col(Tr.t("Texte d'identification"), pttId)));
        p.add(left(head(Tr.t("Avancé"))));
        p.add(left(rowOf(col(Tr.t("Relais max."), fwd), col(Tr.t("Durée de vie"), ttl))));
        p.add(Box.createVerticalStrut(6));
        for (Shack.Switch sw : new Shack.Switch[]{share, smart, pttPos, pttIdSw, volt, check}) {
            sw.setPreferredSize(new Dimension(470, 32));
            sw.setMaximumSize(new Dimension(Integer.MAX_VALUE, 32));
            p.add(left(sw));
        }

        JPanel br = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        br.setOpaque(false);
        Shack.Key cancel = new Shack.Key(Tr.t("ANNULER")).font(Shack.bold(12f));
        cancel.addActionListener(e -> d.dispose());
        Shack.Key ok = new Shack.Key(Tr.t("ENREGISTRER DANS LE POSTE")).primary().font(Shack.bold(12f));
        ok.addActionListener(e -> {
            try {
                String c = call.getText().trim().toUpperCase(Locale.ROOT);
                if (!c.matches("[A-Z0-9]{0,6}")) throw new IllegalArgumentException(Tr.t("Indicatif : 6 lettres ou chiffres au plus, sans le SSID."));
                String sy = sym.getText().trim();
                if (!sy.isEmpty() && (sy.length() != 2 || !ascii(sy).equals(sy)))
                    throw new IllegalArgumentException(Tr.t("Symbole : 2 caractères (table puis code), ex. /[ ou />."));
                String pa = path.getText().trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "");
                if (!pa.isEmpty() && !pa.matches("[A-Z0-9]{1,6}(-[0-9]{1,2})?(,[A-Z0-9]{1,6}(-[0-9]{1,2})?){0,7}"))
                    throw new IllegalArgumentException(Tr.t("Chemin : relais séparés par des virgules, ex. WIDE1-1,WIDE2-1."));
                Radio.AprsSettings n = new Radio.AprsSettings();
                n.callsign = c;
                n.ssid = intField(ssid, 0, 15, "SSID");
                n.symbol = sy;
                n.beacon = ascii(comment.getText());
                if (n.beacon.length() > 18) throw new IllegalArgumentException(Tr.t("Commentaire de balise") + " : " + Tr.t("18 caractères max."));
                n.intervalS = intField(interval, 0, 2550, Tr.t("Intervalle")) / 10 * 10;
                n.shareLocation = share.isOn();
                n.smartBeacon = smart.isOn();
                n.packetFormat = fmt[0];
                n.sendLocationOnPtt = pttPos.isOn();
                n.sendIdOnPtt = pttIdSw.isOn();
                n.pttIdInfo = ascii(pttId.getText());
                if (n.pttIdInfo.length() > 12) throw new IllegalArgumentException(Tr.t("Texte d'identification") + " : " + Tr.t("12 caractères max."));
                n.sendVoltage = volt.isOn();
                n.allowPositionCheck = check.isOn();
                n.maxFwdTimes = intField(fwd, 0, 15, Tr.t("Relais max."));
                n.timeToLive = intField(ttl, 0, 15, Tr.t("Durée de vie"));
                if (!r.isRunning()) throw new IllegalArgumentException(Tr.t("Connectez d'abord le poste."));
                savedFrom = r.aprsSettings();
                r.takeAprsWriteMsg();
                if (!r.writeAprsSettings(n)) { savedFrom = null; throw new IllegalArgumentException(Tr.t("Réglages APRS du poste pas encore lus, réessayez dans un instant.")); }
                String cur = r.aprsPath() == null ? "" : r.aprsPath().trim().toUpperCase(Locale.ROOT);
                if (!pa.equals(cur)) r.writeAprsPath(pa);
                host.log(Tr.t("APRS : enregistrement des réglages dans le poste (") + (n.source().isEmpty() ? Tr.t("pas d'indicatif") : n.source()) + ")");
                status(Tr.t("Enregistrement dans le poste…"), Shack.AMBER);
                d.dispose();
            } catch (IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(d, ex.getMessage(), "APRS", JOptionPane.WARNING_MESSAGE);
            }
        });
        br.add(cancel);
        br.add(ok);
        p.add(left(br));
        d.setContentPane(Shack.scroll(p));
        d.pack();
        java.awt.Rectangle screen = getGraphicsConfiguration() == null ? null : getGraphicsConfiguration().getBounds();
        if (screen != null && d.getHeight() > screen.height - 80) d.setSize(d.getWidth() + 20, screen.height - 80);
        d.setLocationRelativeTo(this);
        d.setVisible(true);
    }

    // ------------------------------------------------------------------ Emission

    /** Emet une trame ; info vide = balise de position. warn recoit le message d'erreur (Swing ou page web). */
    void send(String info, java.util.function.Consumer<String> warn) {
        Radio r = host.radio();
        if (!r.isRunning()) { warn.accept(Tr.t("Connectez d'abord le poste.")); return; }
        Radio.AprsSettings a = r.aprsSettings();
        if (a == null) { r.readAprsSettings(); warn.accept(Tr.t("Réglages APRS du poste pas encore lus, réessayez dans un instant.")); return; }
        if (a.source().isEmpty()) { warn.accept(Tr.t("Aucun indicatif APRS réglé dans le poste (réglages APRS / BSS du poste ou de son appli).")); return; }
        if (pending != null || r.tncBusy()) { warn.accept(Tr.t("Une trame attend déjà que le canal se libère.")); return; }
        int ch = aprsChannel(r);
        long hz = txHz(r, ch);
        if (hz <= 0) { warn.accept(Tr.t("Émission interdite sur le canal d'émission (ou canaux pas encore lus).")); return; }
        if (!PocsagPanel.amateur(hz)) {
            warn.accept(Tr.t("Émission refusée : ") + Bandscope.mhz(hz) + Tr.t(" MHz n'est pas dans une bande radioamateur (144–146 ou 430–440 MHz)."));
            return;
        }
        info = info == null ? "" : info.trim();
        if (info.isEmpty()) {
            double[] pos = position(r);
            info = pos == null ? ">" + a.beacon : positionInfo(pos[0], pos[1], symTable(a), symCode(a), a.beacon);
        }
        byte[] frame;
        try {
            frame = Ax25.encodeUi(a.source(), TOCALL, path(r), info);
        } catch (IllegalArgumentException e) {
            warn.accept(Tr.t("Trame impossible : ") + e.getMessage());
            return;
        }
        if (!r.sendTncFrame(frame, ch)) { warn.accept(Tr.t("Le TNC du poste est occupé, réessayez.")); return; }
        pending = frame;
        lastSent = System.currentTimeMillis();
        Ax25 p = Ax25.parse(frame);
        host.log(Tr.t("APRS : émission ") + (p == null ? "" : p.tnc2()) + Tr.t(" (canal ") + (ch >= 0 ? ch + 1 : "VFO A") + ", " + Bandscope.mhz(hz) + " MHz)");
        status(Tr.t("En attente du canal libre…"), Shack.AMBER);
        refresh();
    }

    /** Resultat du TNC (Radio.Listener.onTncSent), sur n'importe quel fil. */
    void onSent(boolean ok) {
        byte[] f = pending;
        pending = null;
        if (ok && f != null) host.sent(f);
        SwingUtilities.invokeLater(() -> {
            status(ok ? Tr.t("Trame émise à ") + new java.text.SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new java.util.Date())
                    : Tr.t("Trame non émise (canal occupé ou refus du poste)."), ok ? Shack.GREEN : Shack.RED);
            refresh();
        });
    }

    void onDisconnected() {
        pending = null;
        SwingUtilities.invokeLater(this::refresh);
    }

    private void setAuto(boolean on, java.util.function.Predicate<String> confirm, java.util.function.Consumer<String> warn) {
        if (on) {
            Radio r = host.radio();
            Radio.AprsSettings a = r.aprsSettings();
            if (!r.isRunning() || a == null || a.source().isEmpty()) {
                warn.accept(!r.isRunning() ? Tr.t("Connectez d'abord le poste.") : Tr.t("Réglages APRS du poste non lus ou sans indicatif."));
                on = false;
            } else if (!confirm.test(Tr.t("Balise automatique : une position toutes les ") + interval(a) + Tr.t(" s, en ") + a.source()
                    + Tr.t(", tant que HTMod est connecté.\nContinuer ?"))) {
                on = false;
            }
        }
        autoSw.setOn(on);
        if (on) lastSent = 0; // premiere balise tout de suite
        host.log(Tr.t("APRS : balise automatique ") + (on ? Tr.t("activée") : Tr.t("arrêtée")));
    }

    /** Intervalle de la balise automatique : celui du poste, 60 s au minimum (10 min si non regle). */
    private static int interval(Radio.AprsSettings a) { return a.intervalS > 0 ? Math.max(60, a.intervalS) : 600; }

    private void tickAuto() {
        if (!autoSw.isOn()) return;
        Radio r = host.radio();
        Radio.AprsSettings a = r.aprsSettings();
        if (!r.isRunning() || a == null || pending != null) return;
        if (System.currentTimeMillis() - lastSent < interval(a) * 1000L) return;
        send("", s -> {
            lastSent = System.currentTimeMillis(); // pas de nouvel essai avant l'intervalle suivant
            status(Tr.t("Balise automatique : ") + s, Shack.RED);
        });
    }

    // ------------------------------------------------------------------ Interface web

    java.util.Map<String, Object> web() {
        return Json.obj("params", params.getText(), "status", statusLbl.getText(), "statusColor", statusLbl.getForeground(),
                "sendKey", sendKey.getText(), "auto", autoSw.isOn(), "info", prefs.get("aprsTxInfo", ""));
    }

    /** Commande web ; renvoie un message d'erreur a afficher, ou null. */
    String webCmd(String a, java.util.Map<String, String> p) {
        String[] err = {null};
        switch (a) {
            case "send":
                String info = p.getOrDefault("info", "");
                prefs.put("aprsTxInfo", info);
                infoField.setText(info);
                send(info, s -> err[0] = s);
                break;
            case "auto": setAuto("1".equals(p.get("on")), s -> true, s -> err[0] = s); break;
            case "reload":
                if (host.radio().isRunning()) host.radio().readAprsSettings();
                else err[0] = Tr.t("Connectez d'abord le poste.");
                break;
            default: break;
        }
        return err[0];
    }

}
