/*
 * HTMOD : les vues du RD-55 Pro / RT-950 Pro (firmware Sarsat), miroir de l'appli Android du
 * poste : Etat, Ecran (les trois VFO, telecommande de mode), Decodeurs (journal du poste),
 * APRS (messages, stations, trafic), Pocsag (les messages recus par le poste), SSTV (image
 * recue, emission), Photo (envoi de l'image a emettre), Canaux (les canaux memoire). Les
 * points GPS entendus (stations APRS, balises SARSAT, sondes, navires AIS) sont poses sur la
 * carte commune de l'appli (source RT-950, filtrable par la touche RT-950 de la CARTE).
 * Tout le decodage reste dans le poste ; ces vues ne font que le refleter et le piloter
 * (Rt950.java, protocole btlink).
 */
package com.htmod;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.JSplitPane;
import javax.swing.JScrollPane;
import javax.swing.JSlider;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JTextPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;
import javax.swing.text.SimpleAttributeSet;
import javax.swing.text.StyleConstants;
import javax.swing.text.StyledDocument;

final class Rt950Panel implements Rt950.Listener {
    interface Host {
        void log(String line);
        /** Etat de la liaison pour la carte RADIO (pastille et bouton). */
        void linkChanged(boolean connected, String chipText);
        /** Station APRS du poste avec position : a persister pour la carte (rechargee au demarrage). */
        void aprsStation(String src, double lat, double lon, char symT, char symC, String sub, String via);
        /** Les satellites du catalogue de l'appli, a televerser dans le poste (onglet SAT). */
        java.util.List<SatCatalog.Sat> satellites();
        /** Met a jour les TLE (serveur Benshi + CelesTrak) et renvoie un message d'etat. */
        default String refreshSatellites() { return ""; }
        /** Message POCSAG decode par le poste (version reseau : stockage en base). */
        default void pocsag(String ric, String func, String baud, String type, String message) { }
        /** Image SSTV complete recue par le poste (version reseau : stockage en base). */
        default void sstvImage(String mode, java.awt.image.BufferedImage img) { }
    }

    /** Couleurs du journal des decodeurs (declog.h DL_*), comme l'ecran du poste. */
    private static final Color[] DL_COLORS = {
            new Color(0xE8E8E8), new Color(0xFFD24A), new Color(0x28FF28), Color.WHITE,
            new Color(0xFF4632), new Color(0x9A9A9A), new Color(0x46A0FF), new Color(0xFFB000),
            new Color(0x00D2FF), new Color(0xCDD7E6)};

    private static final String[][] DEFINITIONS = {
            {"640 × 496 (PD120 pleine définition)", "640", "496"},
            {"320 × 256 (transfert plus court)", "320", "256"}};

    private final Rt950 radio;
    private final MapPanel map;         // la carte commune de l'appli (points poses en source 1)
    private final Host host;
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
    private final Map<String, JComponent> views = new HashMap<>();

    // Etat
    private JLabel stateBig, stateSub, stateSstv, noteLbl;
    private JTextArea logArea;
    // Ecran
    private JLabel panelLbl;
    private final JLabel[] vfoName = new JLabel[3];
    private final JLabel[] vfoFreq = new JLabel[3];
    private final JLabel[] vfoSub = new JLabel[3];
    private final Shack.Card[] vfoCard = new Shack.Card[3];
    private JComboBox<String> modeCombo;
    private JTextField modeFreq;
    private Shack.Key[] rxModeKeys;
    private int rxModeSel;
    private Shack.Switch narrowSw;
    // Decodeurs
    private JTextPane decPane;
    private int decEntries;
    private final List<DecRec> decHistory = new ArrayList<>();  // la plus recente en tete
    private int decFilter = -1;                                 // -1 = tout, sinon index Rt950.KINDS
    // Pocsag
    private final PocModel pocModel = new PocModel();
    private JLabel pocCount;
    // APRS
    private JLabel ackLbl;
    private JTextField msgTo, msgText, rptDir;
    private JComboBox<String> rptSig;
    private final MsgModel msgModel = new MsgModel();
    private final StnModel stnModel = new StnModel();
    private JTextArea trafficArea;
    // SSTV
    private final BufferedImage sstvImg = new BufferedImage(160, 128, BufferedImage.TYPE_INT_RGB);
    private JComponent sstvView;
    private JLabel sstvInfo, sstvTxLbl;
    private JComboBox<String> sstvMode;
    // Photo
    private JLabel photoLbl, xferLbl;
    private JProgressBar xferBar;
    private Shack.Key photoSend;
    private Shack.Key[] defKeys;
    private int defSel;
    private JSlider quality;
    private BufferedImage photoSrc, photoPrepared;
    private byte[] photoJpeg;
    private JComponent photoPreview;
    // Canaux
    private final ChanModel chanModel = new ChanModel();
    private JTable chanTable;
    private JLabel chanLbl;
    private int chanCount = -1, chanMax = 200;
    // HF : recepteur FT8 et texte CW / RTTY du RT-950
    private final Ft8Model ft8Model = new Ft8Model();
    private JTable ft8Table;
    private JTextArea hfTextArea;
    private JLabel hfStateLbl;
    private final StringBuilder hfBuf = new StringBuilder();
    // SAT : liste cochable + televersement de la table des satellites dans le poste
    private JLabel satInfo, satXferLbl;
    private JProgressBar satBar;
    private Shack.Key satSend, satRefresh;
    private JTable satTable;
    private SatModel satModel;
    private boolean satXfer;                 // un envoi de table satellite est en cours (route onXfer)

    Rt950Panel(Rt950 radio, MapPanel map, Host host) {
        this.radio = radio;
        this.map = map;
        this.host = host;
        views.put("ETAT", buildEtat());
        views.put("ECRAN", buildEcran());
        views.put("DEC", buildDec());
        views.put("APRS", buildAprs());
        views.put("POCSAG", buildPocsag());
        views.put("SSTV", buildSstv());
        views.put("PHOTO", buildPhoto());
        views.put("CANAUX", buildCanaux());
        views.put("HF", buildHf());
        views.put("SAT", buildSat());
    }

    JComponent view(String name) { return views.get(name); }

    /** La vue affichee a change : l'ecran et l'image ne sont tires que quand on les regarde. */
    void viewShown(String name) {
        radio.watchPanel("ECRAN".equals(name));
        radio.watchImage("SSTV".equals(name));
        radio.watchHf("HF".equals(name));
        if ("CANAUX".equals(name) && chanCount < 0 && radio.isConnected()) radio.refreshChannels();
        if ("SAT".equals(name)) reloadSats();
    }

    // ------------------------------------------------------------------ Vues

    private static JPanel column() {
        JPanel p = new JPanel();
        p.setOpaque(false);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        return p;
    }

    private static JPanel rowFlow(int gap) {
        JPanel p = new JPanel(new FlowLayout(FlowLayout.LEFT, gap, 0));
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static JComponent wellOf(Component c) {
        Shack.Well w = new Shack.Well(14);
        w.setLayout(new BorderLayout());
        w.setBorder(new EmptyBorder(2, 2, 2, 2));
        w.add(Shack.scroll(c));
        return w;
    }

    private JComponent buildEtat() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setOpaque(false);
        Shack.Card card = new Shack.Card(18);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.add(left(Shack.label(Tr.t("LE POSTE"), Shack.tracked(Shack.mono(10f), 0.16f), Shack.MUTED)));
        stateBig = Shack.label(Tr.t("pas encore de nouvelles du poste"), Shack.display(26f), Shack.TEXT);
        card.add(left(stateBig));
        stateSub = Shack.label(" ", Shack.mono(13f), Shack.TEXT2);
        card.add(left(stateSub));
        stateSstv = Shack.label(" ", Shack.mono(12f), Shack.CYAN);
        card.add(left(stateSstv));
        noteLbl = Shack.label(" ", Shack.mono(12f), Shack.RED);
        card.add(left(noteLbl));
        root.add(card, BorderLayout.NORTH);

        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(Shack.mono(12f));
        logArea.setBackground(Shack.WELL);
        logArea.setForeground(Shack.TEXT2);
        logArea.setBorder(new EmptyBorder(10, 12, 10, 12));
        root.add(wellOf(logArea), BorderLayout.CENTER);
        return root;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private JComponent buildEcran() {
        JPanel root = column();
        panelLbl = Shack.label(Tr.t("l'écran du poste apparaîtra ici (RT-950 connecté, vue Écran ouverte)"), Shack.mono(12f), Shack.MUTED);
        JPanel head = rowFlow(0);
        head.add(panelLbl);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 30));
        root.add(head);
        root.add(Box.createVerticalStrut(8));

        JPanel vfos = new JPanel(new GridLayout(1, 3, 10, 0));
        vfos.setOpaque(false);
        vfos.setAlignmentX(Component.LEFT_ALIGNMENT);
        for (int i = 0; i < 3; i++) {
            final int vi = i;
            Shack.Card c = new Shack.Card(14);
            c.setLayout(new BoxLayout(c, BoxLayout.Y_AXIS));
            vfoCard[i] = c;
            vfoName[i] = Shack.label("VFO " + "ABC".charAt(i), Shack.tracked(Shack.mono(11f), 0.12f), Shack.MUTED);
            c.add(left(vfoName[i]));
            vfoFreq[i] = Shack.label("—", Shack.display(24f), Shack.TEXT);
            c.add(left(vfoFreq[i]));
            vfoSub[i] = Shack.label(" ", Shack.mono(11.5f), Shack.TEXT2);
            c.add(left(vfoSub[i]));
            c.add(Box.createVerticalStrut(8));
            Shack.Key k = new Shack.Key(Tr.t("ACTIVER ") + "ABC".charAt(i)).font(Shack.bold(11.5f));
            k.setPreferredSize(new Dimension(110, 36));
            k.setMaximumSize(new Dimension(110, 36));
            k.setAlignmentX(Component.LEFT_ALIGNMENT);
            k.addActionListener(e -> radio.vfoSel(vi));
            c.add(k);
            vfos.add(c);
        }
        vfos.setMaximumSize(new Dimension(Integer.MAX_VALUE, 170));
        root.add(vfos);
        root.add(Box.createVerticalStrut(14));

        root.add(left(Shack.section(Tr.t("Télécommande : basculer le poste de mode"))));
        Shack.Card tc = new Shack.Card(16);
        tc.setLayout(new BoxLayout(tc, BoxLayout.Y_AXIS));
        JPanel l1 = rowFlow(8);
        l1.add(Shack.label(Tr.t("Mode"), Shack.mono(12f), Shack.MUTED));
        String[] modes = new String[1 + Rt950.KINDS.length];
        modes[0] = "FM";
        System.arraycopy(Rt950.KINDS, 0, modes, 1, Rt950.KINDS.length);
        modeCombo = new JComboBox<>(modes);
        l1.add(modeCombo);
        l1.add(Shack.label(Tr.t("Fréquence MHz (vide = celle du mode)"), Shack.mono(12f), Shack.MUTED));
        modeFreq = Shack.field("", 9);
        l1.add(modeFreq);
        l1.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        tc.add(l1);
        tc.add(Box.createVerticalStrut(8));
        JPanel l2 = rowFlow(8);
        l2.add(Shack.label(Tr.t("Réception"), Shack.mono(12f), Shack.MUTED));
        JPanel ch = new JPanel(new GridLayout(1, 4, 6, 0));
        ch.setOpaque(false);
        rxModeKeys = Shack.choice(ch, new String[]{Tr.t("INCHANGÉE"), "FM", "DISC", "AM"}, 0, m -> rxModeSel = m);
        for (Shack.Key k : rxModeKeys) k.setPreferredSize(new Dimension(96, 34));
        l2.add(ch);
        narrowSw = new Shack.Switch(Tr.t("étroit (12,5 kHz)"), false);
        l2.add(narrowSw);
        Shack.Key apply = new Shack.Key(Tr.t("APPLIQUER")).primary().font(Shack.bold(12f));
        apply.setPreferredSize(new Dimension(130, 36));
        apply.addActionListener(e -> applyMode());
        l2.add(apply);
        l2.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        tc.add(l2);
        tc.setAlignmentX(Component.LEFT_ALIGNMENT);
        tc.setMaximumSize(new Dimension(Integer.MAX_VALUE, 130));
        root.add(tc);
        root.add(Box.createVerticalGlue());
        return root;
    }

    private void applyMode() {
        String name = (String) modeCombo.getSelectedItem();
        int kind = 0xFF;
        for (int i = 0; i < Rt950.KINDS.length; i++) if (Rt950.KINDS[i].equals(name)) kind = i;
        long freq = 0;
        String f = modeFreq.getText().trim().replace(',', '.');
        if (!f.isEmpty()) {
            try {
                freq = Math.round(Double.parseDouble(f) * 1e6);
            } catch (NumberFormatException e) {
                note(Tr.t("fréquence illisible (en MHz, ex. 145.500)"));
                return;
            }
        }
        int rxMode = 0xFF;
        if (rxModeSel > 0) rxMode = (rxModeSel - 1) | (narrowSw.isOn() ? 0x10 : 0);
        radio.setMode(kind, freq, rxMode);
        host.log(Tr.t("RT-950 : mode ") + name + (freq > 0 ? " " + freqText(freq) : "") + Tr.t(" demandé"));
    }

    private JComponent buildDec() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setOpaque(false);
        JPanel bar = new JPanel(new BorderLayout());
        bar.setOpaque(false);
        bar.add(Shack.label(Tr.t("Miroir du journal des décodeurs du poste (toutes les trames décodées)."),
                Shack.mono(12f), Shack.MUTED), BorderLayout.CENTER);
        Shack.Key clear = new Shack.Key(Tr.t("VIDER")).font(Shack.bold(11.5f));
        clear.setPreferredSize(new Dimension(90, 34));
        clear.addActionListener(e -> {
            decHistory.clear();
            decPane.setText("");
            decEntries = 0;
        });
        bar.add(clear, BorderLayout.EAST);
        JPanel top = column();
        bar.setAlignmentX(Component.LEFT_ALIGNMENT);
        top.add(bar);
        top.add(Box.createVerticalStrut(6));
        JPanel filt = rowFlow(6);
        String[] cats = new String[1 + Rt950.KINDS.length];
        cats[0] = Tr.t("TOUT");
        System.arraycopy(Rt950.KINDS, 0, cats, 1, Rt950.KINDS.length);
        Shack.choice(filt, cats, 0, i -> {
            decFilter = i - 1;
            refilterDec();
        });
        top.add(filt);
        root.add(top, BorderLayout.NORTH);
        decPane = new JTextPane();
        decPane.setEditable(false);
        decPane.setFont(Shack.mono(12.5f));
        decPane.setBackground(Shack.WELL);
        decPane.setForeground(Shack.TEXT2);
        decPane.setBorder(new EmptyBorder(10, 12, 10, 12));
        root.add(wellOf(decPane), BorderLayout.CENTER);
        return root;
    }

    // ----------------------------------------------------- Pocsag et points GPS

    /** Une entree du journal des decodeurs, gardee pour le filtre par categorie. */
    private static final class DecRec {
        final String head;
        final Rt950.DecEntry e;

        DecRec(String head, Rt950.DecEntry e) {
            this.head = head;
            this.e = e;
        }
    }

    /** L'onglet POCSAG : les messages decodes par le poste, comme la version PC. */
    private JComponent buildPocsag() {
        Shack.Card card = new Shack.Card(16);
        card.setLayout(new BorderLayout());
        card.setBorder(new EmptyBorder(12, 2, 6, 2));
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.setBorder(new EmptyBorder(0, 14, 10, 16));
        head.add(Shack.label(Tr.t("MESSAGES REÇUS · DÉCODÉS PAR LE POSTE (POCSAG / FLEX)"),
                Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED), BorderLayout.WEST);
        JPanel he = new JPanel(new FlowLayout(FlowLayout.RIGHT, 10, 0));
        he.setOpaque(false);
        pocCount = Shack.label(Tr.t("0 message"), Shack.mono(11f), Shack.MUTED);
        he.add(pocCount);
        Shack.Key clear = new Shack.Key(Tr.t("VIDER")).font(Shack.bold(11f));
        clear.setPreferredSize(new Dimension(80, 30));
        clear.addActionListener(e -> {
            pocModel.clear();
            pocCount.setText(Tr.t("0 message"));
        });
        he.add(clear);
        head.add(he, BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);
        JTable table = new JTable(pocModel);
        Shack.styleTable(table, 0, 1, 3);
        int[] w = {86, 90, 84, 84, 70, 320};
        for (int i = 0; i < w.length; i++) {
            table.getColumnModel().getColumn(i).setPreferredWidth(w[i]);
            if (i < 5) table.getColumnModel().getColumn(i).setMinWidth(w[i]);
        }
        card.add(Shack.scroll(table), BorderLayout.CENTER);
        return card;
    }

    /* Les lignes POCSAG du poste : titre "RIC 0001234  F3" (ou "CAP ..." en FLEX),
     * ligne grise "POCSAG 1200 alpha" (ou "FLEX 1600/2 ..."), puis le texte. */
    private static final Pattern POC_TITLE = Pattern.compile("^(?:RIC|CAP)\\s+(\\d+)(?:\\s+F(\\d))?");
    private static final Pattern POC_DIM = Pattern.compile("^(POCSAG|FLEX)\\s+(\\d+)(?:/\\d+)?\\s*(.*)$");

    /** Range une trame POCSAG decodee dans le tableau de l'onglet POCSAG. */
    private void feedPocsag(Rt950.DecEntry e) {
        String ric = "", func = "", baud = "", type = "";
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < e.lines.size(); i++) {
            String l = e.lines.get(i).trim();
            int color = e.colors.get(i)[0];
            if (color == 1) {                       // DL_TITLE
                Matcher m = POC_TITLE.matcher(l);
                if (m.find()) {
                    ric = m.group(1);
                    if (m.group(2) != null) func = "F" + m.group(2);
                }
            } else if (color == 5) {                // DL_DIM : protocole, debit, type
                Matcher m = POC_DIM.matcher(l);
                if (m.find()) {
                    baud = m.group(2) + " bd" + ("FLEX".equals(m.group(1)) ? " FLEX" : "");
                    type = m.group(3);
                }
            } else {                                // le message (ou "tone only")
                if (body.length() > 0) body.append(' ');
                body.append(l);
            }
        }
        if (ric.isEmpty() && body.length() == 0) return;
        pocModel.add(tf.format(new Date()), ric, func, baud, type, body.toString());
        host.pocsag(ric, func, baud, type, body.toString());
        int n = pocModel.getRowCount();
        pocCount.setText(n + Tr.t(n > 1 ? " messages" : " message"));
    }

    /** Messages POCSAG déjà reçus par le poste, du plus ancien au plus récent (réécriture réseau « forcewrite »). */
    java.util.List<String[]> storedPocsag() {
        java.util.List<String[]> out = new java.util.ArrayList<>();
        for (int i = pocModel.getRowCount() - 1; i >= 0; i--)
            out.add(new String[]{String.valueOf(pocModel.getValueAt(i, 0)), String.valueOf(pocModel.getValueAt(i, 1)),
                    String.valueOf(pocModel.getValueAt(i, 2)), String.valueOf(pocModel.getValueAt(i, 3)),
                    String.valueOf(pocModel.getValueAt(i, 4)), String.valueOf(pocModel.getValueAt(i, 5))});
        return out;
    }

    /** La couleur d'epingle de MapPanel la plus proche de la categorie du poste. */
    private static int mapKind(int cat) {
        if (cat == 0) return MapPanel.KIND_SARSAT;
        if (cat == 3) return MapPanel.KIND_SONDE;
        return MapPanel.KIND_APRS;
    }

    /* Les formats de position du firmware : "48.85340 2.29450" (sondes, APRS, marine,
     * declog_fmtDeg) et "Lat 48.85340 N" / "Lon 2.29450 W" (SARSAT, sarsat_decoder.c). */
    private static final Pattern POS_PAIR = Pattern.compile("^(-?\\d{1,3}\\.\\d{3,})\\s+(-?\\d{1,3}\\.\\d{3,})$");
    private static final Pattern POS_LAT = Pattern.compile("^Lat\\s+(-?\\d+(?:\\.\\d+)?)\\s*([NS])");
    private static final Pattern POS_LON = Pattern.compile("^Lon\\s+(-?\\d+(?:\\.\\d+)?)\\s*([EW])");

    /** Cherche une position GPS dans les lignes d'une entree ; null si aucune. */
    private static double[] decPos(Rt950.DecEntry e) {
        Double la = null, lo = null;
        for (String raw : e.lines) {
            String l = raw.trim();
            Matcher m = POS_PAIR.matcher(l);
            if (m.matches()) {
                la = Double.parseDouble(m.group(1));
                lo = Double.parseDouble(m.group(2));
                break;
            }
            m = POS_LAT.matcher(l);
            if (m.find()) {
                double v = Math.abs(Double.parseDouble(m.group(1)));
                la = m.group(2).equals("S") ? -v : v;
                continue;
            }
            m = POS_LON.matcher(l);
            if (m.find()) {
                double v = Math.abs(Double.parseDouble(m.group(1)));
                lo = m.group(2).equals("W") ? -v : v;
            }
        }
        if (la == null || lo == null) return null;
        if ((Math.abs(la) > 90) || (Math.abs(lo) > 180) || (la == 0 && lo == 0)) return null;
        return new double[]{la, lo};
    }

    /** Pose sur la carte commune les trames decodees qui portent une position
     *  (SARSAT, sondes, AIS), en source RT-950 (la touche RT-950 de la CARTE les filtre). */
    private void feedMap(Rt950.DecEntry e) {
        if ((e.kind != 0) && (e.kind != 3) && (e.kind != 6)) return;  // SARSAT, SONDE, MARINE
        double[] ll = decPos(e);
        if (ll == null) return;
        String title = Rt950.KINDS[e.kind];
        for (int i = 0; i < e.lines.size(); i++) {
            if (e.colors.get(i)[0] == 1) {              // DL_TITLE
                title = e.lines.get(i);
                break;
            }
        }
        String sub = Rt950.KINDS[e.kind] + (e.rssi != 0 ? "  " + e.rssi + " dBm" : "");
        char symC = (e.kind == 0) ? '!' : (e.kind == 3) ? 'O' : 's';
        map.put("950D:" + e.key, mapKind(e.kind), title, sub, String.join("\n", e.lines),
                ll[0], ll[1], '/', symC, System.currentTimeMillis(), 1);
    }

    private JComponent buildAprs() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setOpaque(false);
        JPanel top = column();
        ackLbl = Shack.label(Tr.t("rien d'envoyé"), Shack.mono(12.5f), Shack.AMBER);
        JPanel ack = rowFlow(0);
        ack.add(ackLbl);
        ack.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        top.add(ack);
        top.add(Box.createVerticalStrut(6));

        Shack.Card send = new Shack.Card(14);
        send.setLayout(new BoxLayout(send, BoxLayout.Y_AXIS));
        JPanel l1 = rowFlow(8);
        l1.add(Shack.label(Tr.t("À"), Shack.mono(12f), Shack.MUTED));
        msgTo = Shack.field("", 8);
        l1.add(msgTo);
        l1.add(Shack.label(Tr.t("Message"), Shack.mono(12f), Shack.MUTED));
        msgText = Shack.field("", 36);
        l1.add(msgText);
        Shack.Key sendKey = new Shack.Key(Tr.t("ENVOYER")).primary().font(Shack.bold(11.5f));
        sendKey.setPreferredSize(new Dimension(110, 34));
        sendKey.addActionListener(e -> sendMsg());
        l1.add(sendKey);
        l1.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        send.add(l1);
        send.add(Box.createVerticalStrut(6));
        JPanel l2 = rowFlow(8);
        l2.add(Shack.label(Tr.t("Report 121,5 — signal (0 = pas entendue)"), Shack.mono(12f), Shack.MUTED));
        rptSig = new JComboBox<>(new String[]{"0", "1", "2", "3", "4", "5", "6", "7", "8", "9"});
        rptSig.setSelectedIndex(5);
        l2.add(rptSig);
        l2.add(Shack.label(Tr.t("cap °"), Shack.mono(12f), Shack.MUTED));
        rptDir = Shack.field("0", 4);
        l2.add(rptDir);
        Shack.Key rpt = new Shack.Key(Tr.t("ENVOYER LE REPORT")).font(Shack.bold(11.5f));
        rpt.setPreferredSize(new Dimension(170, 34));
        rpt.addActionListener(e -> {
            int dir = 0;
            try { dir = Integer.parseInt(rptDir.getText().trim()); } catch (NumberFormatException ignore) { }
            radio.sendReport(rptSig.getSelectedIndex(), dir);
        });
        l2.add(rpt);
        Shack.Key sar = new Shack.Key(Tr.t("REPORT BALISE 406")).font(Shack.bold(11.5f));
        sar.setPreferredSize(new Dimension(170, 34));
        sar.setToolTipText(Tr.t("Report de la dernière balise 406 décodée par le poste"));
        sar.addActionListener(e -> radio.sendSarsat());
        l2.add(sar);
        l2.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        send.add(l2);
        send.setAlignmentX(Component.LEFT_ALIGNMENT);
        send.setMaximumSize(new Dimension(Integer.MAX_VALUE, 110));
        top.add(send);
        root.add(top, BorderLayout.NORTH);

        JPanel center = new JPanel(new GridLayout(3, 1, 0, 8));
        center.setOpaque(false);
        JTable msgTable = new JTable(msgModel);
        Shack.styleTable(msgTable, 0, 1, 2);
        int[] mw = {80, 100, 60, 500};
        for (int i = 0; i < mw.length; i++) msgTable.getColumnModel().getColumn(i).setPreferredWidth(mw[i]);
        center.add(titled(Tr.t("MESSAGES REÇUS (adressés au poste)"), msgTable));
        JTable stnTable = new JTable(stnModel);
        Shack.styleTable(stnTable, 0, 2, 3, 4, 5);
        stnTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] sw = {100, 150, 90, 100, 60, 110, 55, 260};
        for (int i = 0; i < sw.length; i++) stnTable.getColumnModel().getColumn(i).setPreferredWidth(sw[i]);
        center.add(titled(Tr.t("STATIONS ENTENDUES"), stnTable));
        trafficArea = new JTextArea();
        trafficArea.setEditable(false);
        trafficArea.setFont(Shack.mono(12f));
        trafficArea.setBackground(Shack.WELL);
        trafficArea.setForeground(Shack.TEXT2);
        trafficArea.setBorder(new EmptyBorder(8, 10, 8, 10));
        center.add(titled(Tr.t("TRAFIC APRS DÉCODÉ"), trafficArea));
        root.add(center, BorderLayout.CENTER);
        return root;
    }

    private static JComponent titled(String title, Component inner) {
        JPanel p = new JPanel(new BorderLayout(0, 4));
        p.setOpaque(false);
        p.add(Shack.label(title, Shack.tracked(Shack.mono(10f), 0.14f), Shack.MUTED), BorderLayout.NORTH);
        p.add(wellOf(inner), BorderLayout.CENTER);
        return p;
    }

    private void sendMsg() {
        String to = msgTo.getText().trim(), text = msgText.getText().trim();
        if (to.isEmpty() || text.isEmpty()) {
            note(Tr.t("destinataire et texte, s'il vous plaît"));
            return;
        }
        radio.sendMessage(to, text);
        msgText.setText("");
    }

    private JComponent buildSstv() {
        JPanel root = new JPanel(new BorderLayout(14, 0));
        root.setOpaque(false);
        JPanel leftCol = column();
        sstvInfo = Shack.label(Tr.t("l'image que le poste reçoit apparaîtra ici"), Shack.mono(12f), Shack.MUTED);
        JPanel head = rowFlow(0);
        head.add(sstvInfo);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 26));
        leftCol.add(head);
        leftCol.add(Box.createVerticalStrut(6));
        sstvView = new JComponent() {
            @Override public Dimension getPreferredSize() { return new Dimension(324, 260); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = Shack.smooth(g0);
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, getWidth(), getHeight());
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(sstvImg, 2, 2, 320, 256, null);
                g.setColor(Shack.EDGE);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            }
        };
        sstvView.setAlignmentX(Component.LEFT_ALIGNMENT);
        sstvView.setMaximumSize(new Dimension(324, 260));
        leftCol.add(sstvView);
        leftCol.add(Box.createVerticalGlue());
        root.add(leftCol, BorderLayout.CENTER);

        JPanel rightCol = column();
        rightCol.add(left(Shack.section(Tr.t("Émettre la photo stockée dans le poste"))));
        Shack.Card tx = new Shack.Card(14);
        tx.setLayout(new BoxLayout(tx, BoxLayout.Y_AXIS));
        tx.add(left(Shack.label(Tr.t("Mode"), Shack.mono(12f), Shack.MUTED)));
        sstvMode = new JComboBox<>(Rt950.SSTV_MODES);
        sstvMode.setSelectedIndex(3);   // PD120
        sstvMode.setMaximumSize(new Dimension(180, 30));
        tx.add(left(sstvMode));
        tx.add(Box.createVerticalStrut(8));
        Shack.Key emit = new Shack.Key(Tr.t("ÉMETTRE")).primary().font(Shack.bold(12f));
        emit.setPreferredSize(new Dimension(150, 38));
        emit.setMaximumSize(new Dimension(150, 38));
        emit.addActionListener(e -> radio.sstvTx(sstvMode.getSelectedIndex()));
        tx.add(left(emit));
        tx.add(Box.createVerticalStrut(6));
        Shack.Key stopK = new Shack.Key(Tr.t("ARRÊTER")).font(Shack.bold(12f));
        stopK.setPreferredSize(new Dimension(150, 38));
        stopK.setMaximumSize(new Dimension(150, 38));
        stopK.addActionListener(e -> radio.sstvTx(0xFF));
        tx.add(left(stopK));
        tx.add(Box.createVerticalStrut(8));
        sstvTxLbl = Shack.label(" ", Shack.mono(11.5f), Shack.CYAN);
        tx.add(left(sstvTxLbl));
        tx.setAlignmentX(Component.LEFT_ALIGNMENT);
        tx.setMaximumSize(new Dimension(230, 230));
        rightCol.add(tx);
        rightCol.add(Box.createVerticalGlue());
        root.add(rightCol, BorderLayout.EAST);
        return root;
    }

    private JComponent buildPhoto() {
        JPanel root = column();
        root.add(left(Shack.label(
                Tr.t("La photo est cadrée au format du poste, en JPEG de base, puis envoyée dans sa mémoire pour l'émission SSTV."),
                Shack.mono(12f), Shack.MUTED)));
        root.add(Box.createVerticalStrut(8));
        JPanel l1 = rowFlow(10);
        Shack.Key pick = new Shack.Key(Tr.t("CHOISIR UNE PHOTO…")).font(Shack.bold(11.5f));
        pick.setPreferredSize(new Dimension(180, 36));
        pick.addActionListener(e -> pickPhoto());
        l1.add(pick);
        photoLbl = Shack.label(Tr.t("aucune photo choisie"), Shack.mono(12f), Shack.TEXT2);
        l1.add(photoLbl);
        l1.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        root.add(l1);
        JPanel l2 = rowFlow(10);
        JPanel defs = new JPanel(new GridLayout(1, 2, 6, 0));
        defs.setOpaque(false);
        defKeys = Shack.choice(defs, new String[]{DEFINITIONS[0][0], DEFINITIONS[1][0]}, 0, m -> { defSel = m; reprepare(); });
        for (Shack.Key k : defKeys) k.setPreferredSize(new Dimension(240, 34));
        l2.add(defs);
        l2.add(Shack.label(Tr.t("Qualité JPEG"), Shack.mono(12f), Shack.MUTED));
        quality = new JSlider(10, 95, 85);
        quality.setOpaque(false);
        quality.setPreferredSize(new Dimension(180, 30));
        quality.addChangeListener(e -> { if (!quality.getValueIsAdjusting()) reprepare(); });
        l2.add(quality);
        l2.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        root.add(l2);
        root.add(Box.createVerticalStrut(6));
        JPanel l3 = rowFlow(10);
        photoSend = new Shack.Key(Tr.t("ENVOYER AU POSTE")).primary().font(Shack.bold(12f));
        photoSend.setPreferredSize(new Dimension(180, 38));
        photoSend.setEnabled(false);
        photoSend.addActionListener(e -> {
            byte[] d = photoJpeg;
            if (d == null) return;
            xferBar.setMaximum(d.length);
            xferBar.setValue(0);
            xferLbl.setText(Tr.t("envoi…"));
            radio.sendPicture(d);
        });
        l3.add(photoSend);
        Shack.Key abort = new Shack.Key(Tr.t("ABANDONNER")).font(Shack.bold(12f));
        abort.setPreferredSize(new Dimension(140, 38));
        abort.addActionListener(e -> radio.abortPicture());
        l3.add(abort);
        xferBar = new JProgressBar();
        xferBar.setPreferredSize(new Dimension(280, 18));
        l3.add(xferBar);
        l3.setMaximumSize(new Dimension(Integer.MAX_VALUE, 44));
        root.add(l3);
        xferLbl = Shack.label(" ", Shack.mono(12f), Shack.TEXT2);
        root.add(left(xferLbl));
        root.add(Box.createVerticalStrut(8));
        photoPreview = new JComponent() {
            @Override public Dimension getPreferredSize() { return new Dimension(324, 254); }
            @Override protected void paintComponent(Graphics g0) {
                Graphics2D g = Shack.smooth(g0);
                g.setColor(Color.BLACK);
                g.fillRect(0, 0, getWidth(), getHeight());
                BufferedImage img = photoPrepared;
                if (img != null) {
                    g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                    int w = 320, h = w * img.getHeight() / img.getWidth();
                    if (h > 250) { h = 250; w = h * img.getWidth() / img.getHeight(); }
                    g.drawImage(img, 2, 2, w, h, null);
                }
                g.setColor(Shack.EDGE);
                g.drawRect(0, 0, getWidth() - 1, getHeight() - 1);
            }
        };
        photoPreview.setAlignmentX(Component.LEFT_ALIGNMENT);
        photoPreview.setMaximumSize(new Dimension(324, 254));
        root.add(photoPreview);
        root.add(Box.createVerticalGlue());
        return root;
    }

    private void pickPhoto() {
        java.awt.Window w = SwingUtilities.getWindowAncestor(views.get("PHOTO"));
        FileDialog fd = new FileDialog(w instanceof java.awt.Frame ? (java.awt.Frame) w : null,
                Tr.t("La photo à envoyer"), FileDialog.LOAD);
        fd.setFile("*.jpg;*.jpeg;*.png;*.bmp;*.gif");
        fd.setVisible(true);
        if (fd.getFile() == null) return;
        File f = new File(fd.getDirectory(), fd.getFile());
        try {
            BufferedImage img = ImageIO.read(f);
            if (img == null) throw new IOException(Tr.t("format d'image non reconnu"));
            photoSrc = img;
        } catch (IOException e) {
            note(Tr.t("photo illisible : ") + e.getMessage());
            return;
        }
        photoLbl.setText(f.getName());
        reprepare();
    }

    /** La photo au format du poste : cadre centre aux proportions voulues, JPEG de base. */
    private void reprepare() {
        BufferedImage src = photoSrc;
        if (src == null) return;
        int w = Integer.parseInt(DEFINITIONS[defSel][1]), h = Integer.parseInt(DEFINITIONS[defSel][2]);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        double want = w / (double) h, have = src.getWidth() / (double) src.getHeight();
        int cw = have > want ? (int) Math.round(src.getHeight() * want) : src.getWidth();
        int chh = have > want ? src.getHeight() : (int) Math.round(src.getWidth() / want);
        int cx = (src.getWidth() - cw) / 2, cy = (src.getHeight() - chh) / 2;
        g.drawImage(src, 0, 0, w, h, cx, cy, cx + cw, cy + chh, null);
        g.dispose();
        photoPrepared = out;
        try {
            // reduite jusqu'a tenir dans la place du poste (~120 Ko) ; la taille exacte est
            // verifiee par le poste au debut du transfert (HELLO)
            int q = quality.getValue();
            byte[] d;
            while (true) {
                d = jpeg(out, q / 100f);
                if (d.length <= 120_000 || q <= 10) break;
                q = Math.max(10, q - 10);
            }
            photoJpeg = d;
            photoLbl.setText(photoLbl.getText().split(" — ")[0] + " — " + d.length / 1024 + Tr.t(" Ko (qualité ") + q + ")");
            photoSend.setEnabled(true);
        } catch (IOException e) {
            note(Tr.t("compression JPEG impossible : ") + e.getMessage());
        }
        photoPreview.repaint();
    }

    /** JPEG de base (non progressif), le seul que le poste decode. */
    static byte[] jpeg(BufferedImage img, float q) throws IOException {
        ImageWriter w = ImageIO.getImageWritersByFormatName("jpeg").next();
        ImageWriteParam p = w.getDefaultWriteParam();
        p.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        p.setCompressionQuality(Math.max(0.1f, Math.min(0.95f, q)));
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MemoryCacheImageOutputStream mos = new MemoryCacheImageOutputStream(out);
        w.setOutput(mos);
        w.write(null, new IIOImage(img, null, null), p);
        mos.flush();
        w.dispose();
        return out.toByteArray();
    }

    private JComponent buildCanaux() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setOpaque(false);
        JPanel bar = rowFlow(8);
        Shack.Key refresh = new Shack.Key(Tr.t("RELIRE LA LISTE")).font(Shack.bold(11.5f));
        refresh.setPreferredSize(new Dimension(150, 36));
        refresh.addActionListener(e -> {
            chanModel.clear();
            radio.refreshChannels();
        });
        bar.add(refresh);
        Shack.Key add = new Shack.Key(Tr.t("NOUVEAU CANAL")).font(Shack.bold(11.5f));
        add.setPreferredSize(new Dimension(150, 36));
        add.addActionListener(e -> editChannel(null));
        bar.add(add);
        Shack.Key del = new Shack.Key(Tr.t("SUPPRIMER")).font(Shack.bold(11.5f));
        del.setPreferredSize(new Dimension(120, 36));
        del.addActionListener(e -> deleteSelected());
        bar.add(del);
        chanLbl = Shack.label(Tr.t("liste pas encore lue"), Shack.mono(12f), Shack.MUTED);
        bar.add(chanLbl);
        root.add(bar, BorderLayout.NORTH);
        chanTable = new JTable(chanModel);
        Shack.styleTable(chanTable, 0, 2, 3, 7);
        chanTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] cw = {55, 170, 110, 110, 90, 80, 120, 150};
        for (int i = 0; i < cw.length; i++) chanTable.getColumnModel().getColumn(i).setPreferredWidth(cw[i]);
        chanTable.setToolTipText(Tr.t("Double-clic : modifier le canal"));
        chanTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int r = chanTable.getSelectedRow();
                if (e.getClickCount() == 2 && r >= 0)
                    editChannel(chanModel.get(chanTable.convertRowIndexToModel(r)));
            }
        });
        root.add(wellOf(chanTable), BorderLayout.CENTER);
        return root;
    }

    private void deleteSelected() {
        int r = chanTable.getSelectedRow();
        if (r < 0) return;
        Rt950.Channel c = chanModel.get(chanTable.convertRowIndexToModel(r));
        if (c.pos == Rt950.CHAN_APRS) {
            note(Tr.t("le canal APRS ne se supprime pas"));
            return;
        }
        if (JOptionPane.showConfirmDialog(chanTable, Tr.t("Supprimer le canal ") + c.pos + " (" + c.name + ") ?",
                Tr.t("Canaux"), JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION)
            radio.deleteChannel(c.pos);
    }

    private void editChannel(Rt950.Channel orig) {
        final Rt950.Channel c = orig == null ? new Rt950.Channel() : orig;
        java.awt.Window owner = SwingUtilities.getWindowAncestor(views.get("CANAUX"));
        JDialog dlg = new JDialog(owner, Tr.t("Canal ") + (c.pos == Rt950.CHAN_NEW ? Tr.t("nouveau")
                : c.pos == Rt950.CHAN_APRS ? "APRS" : String.valueOf(c.pos)),
                java.awt.Dialog.ModalityType.APPLICATION_MODAL);
        JPanel p = new JPanel(new GridLayout(0, 2, 8, 6));
        p.setBackground(Shack.BG);
        p.setBorder(new EmptyBorder(14, 16, 14, 16));
        JTextField name = Shack.field(c.name, 14);
        JTextField rx = Shack.field(freqText(c.rxHz), 10);
        JTextField tx = Shack.field(freqText(c.txHz), 10);
        JComboBox<String> power = new JComboBox<>(new String[]{Tr.t("bas"), Tr.t("moyen"), Tr.t("haut")});
        power.setSelectedIndex(c.powerMw >= 5000 ? 2 : c.powerMw >= 2500 ? 1 : 0);
        Shack.Switch wide = new Shack.Switch(Tr.t("25 kHz (sinon 12,5)"), c.wide);
        Shack.Switch rxOnly = new Shack.Switch(Tr.t("réception seule"), c.rxOnly);
        Shack.Switch disc = new Shack.Switch(Tr.t("discriminateur (DISC)"), c.disc);
        Shack.Switch am = new Shack.Switch("AM", c.am);
        String[] tones = new String[Rt950.CTCSS.length + 1];
        tones[0] = Tr.t("aucun");
        for (int i = 0; i < Rt950.CTCSS.length; i++) tones[i + 1] = String.format(Locale.ROOT, "%.1f Hz", Rt950.CTCSS[i] / 10.0);
        JComboBox<String> rxTone = new JComboBox<>(tones);
        rxTone.setSelectedIndex(c.rxTone + 1);
        JComboBox<String> txTone = new JComboBox<>(tones);
        txTone.setSelectedIndex(c.txTone + 1);
        JTextField rxDcs = Shack.field(String.valueOf(c.rxDcs), 5);
        JTextField txDcs = Shack.field(String.valueOf(c.txDcs), 5);
        p.add(lbl(Tr.t("Nom"))); p.add(name);
        p.add(lbl("RX (MHz)")); p.add(rx);
        p.add(lbl("TX (MHz)")); p.add(tx);
        p.add(lbl(Tr.t("Puissance"))); p.add(power);
        p.add(lbl("")); p.add(wide);
        p.add(lbl("")); p.add(rxOnly);
        p.add(lbl("")); p.add(disc);
        p.add(lbl("")); p.add(am);
        p.add(lbl(Tr.t("Ton RX"))); p.add(rxTone);
        p.add(lbl(Tr.t("Ton TX"))); p.add(txTone);
        p.add(lbl(Tr.t("DCS RX (0 aucun, 1-104 N, 105-208 I)"))); p.add(rxDcs);
        p.add(lbl(Tr.t("DCS TX"))); p.add(txDcs);
        Shack.Key save = new Shack.Key(Tr.t("ENREGISTRER")).primary().font(Shack.bold(12f));
        save.setPreferredSize(new Dimension(140, 36));
        save.addActionListener(e -> {
            try {
                Rt950.Channel out = new Rt950.Channel();
                out.pos = c.pos;
                out.mode = c.mode;
                out.name = name.getText().trim();
                if (out.name.length() > 16) out.name = out.name.substring(0, 16);
                out.rxHz = Math.round(Double.parseDouble(rx.getText().trim().replace(',', '.')) * 1e6);
                out.txHz = Math.round(Double.parseDouble(tx.getText().trim().replace(',', '.')) * 1e6);
                out.powerMw = power.getSelectedIndex() == 2 ? 5000 : power.getSelectedIndex() == 1 ? 2500 : 1000;
                out.wide = wide.isOn();
                out.rxOnly = rxOnly.isOn();
                out.disc = disc.isOn();
                out.am = am.isOn();
                out.rxTone = rxTone.getSelectedIndex() - 1;
                out.txTone = txTone.getSelectedIndex() - 1;
                out.rxDcs = Math.max(0, Math.min(208, Integer.parseInt(rxDcs.getText().trim())));
                out.txDcs = Math.max(0, Math.min(208, Integer.parseInt(txDcs.getText().trim())));
                radio.saveChannel(out);
                dlg.dispose();
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(dlg, Tr.t("Fréquence ou DCS illisible."), Tr.t("Canal"), JOptionPane.WARNING_MESSAGE);
            }
        });
        Shack.Key cancel = new Shack.Key(Tr.t("ANNULER")).font(Shack.bold(12f));
        cancel.setPreferredSize(new Dimension(110, 36));
        cancel.addActionListener(e -> dlg.dispose());
        JPanel btns = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        btns.setOpaque(false);
        btns.add(cancel);
        btns.add(save);
        JPanel rootP = new JPanel(new BorderLayout(0, 10));
        rootP.setBackground(Shack.BG);
        rootP.add(p, BorderLayout.CENTER);
        rootP.add(btns, BorderLayout.SOUTH);
        rootP.setBorder(new EmptyBorder(0, 0, 12, 10));
        dlg.setContentPane(rootP);
        dlg.pack();
        dlg.setLocationRelativeTo(owner);
        dlg.setVisible(true);
    }

    private static JLabel lbl(String text) { return Shack.label(text, Shack.mono(12f), Shack.MUTED); }

    private static String freqText(long hz) { return String.format(Locale.ROOT, "%.5f", hz / 1e6); }

    private void note(String text) {
        noteLbl.setText(text == null || text.isEmpty() ? " " : text);
    }

    // ------------------------------------------------------------------ Evenements de la session (fil de la liaison)

    // ------------------------------------------------------------------ Vue HF (FT8, CW / RTTY)

    private JComponent buildHf() {
        JPanel root = new JPanel(new BorderLayout(0, 8));
        root.setOpaque(false);
        hfStateLbl = Shack.label(Tr.t("récepteur HF du poste (RT-950 → Modes → HF) : FT8, CW, RTTY"), Shack.mono(12f), Shack.MUTED);
        JPanel head = rowFlow(8);
        head.add(hfStateLbl);
        Shack.Key clr = new Shack.Key(Tr.t("EFFACER")).font(Shack.bold(11.5f));
        clr.setPreferredSize(new Dimension(110, 32));
        clr.addActionListener(e -> { ft8Model.clear(); hfBuf.setLength(0); hfTextArea.setText(""); });
        head.add(clr);
        head.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        root.add(head, BorderLayout.NORTH);

        ft8Table = new JTable(ft8Model);
        Shack.styleTable(ft8Table, 1, 2);            // dB et Hz en chiffres mono
        ft8Table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] cw = {70, 50, 70, 360};
        for (int i = 0; i < cw.length; i++) ft8Table.getColumnModel().getColumn(i).setPreferredWidth(cw[i]);

        hfTextArea = new JTextArea();
        hfTextArea.setEditable(false);
        hfTextArea.setLineWrap(true);
        hfTextArea.setWrapStyleWord(true);
        hfTextArea.setFont(Shack.mono(13f));
        hfTextArea.setBackground(Shack.WELL);
        hfTextArea.setForeground(Shack.TEXT);
        hfTextArea.setBorder(new EmptyBorder(10, 12, 10, 12));

        JSplitPane split = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                titled(Tr.t("MESSAGES FT8 (carré locator → carte, case FT8)"), ft8Table),
                titled(Tr.t("TEXTE CW / RTTY"), hfTextArea));
        split.setOpaque(false);
        split.setBorder(null);
        split.setResizeWeight(0.6);
        split.setDividerSize(8);
        root.add(split, BorderLayout.CENTER);
        return root;
    }

    // ------------------------------------------------------------------ Vue SAT (table des satellites)

    private JComponent buildSat() {
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setOpaque(false);
        Shack.Card card = new Shack.Card(18);
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.add(left(Shack.label(Tr.t("SATELLITES DU POSTE"), Shack.tracked(Shack.mono(10f), 0.16f), Shack.MUTED)));
        card.add(left(Shack.label(Tr.t("Coche les satellites, mets les TLE à jour, puis envoie la sélection au poste"), Shack.mono(13f), Shack.TEXT)));
        card.add(left(Shack.label(Tr.t("RT-950 (64 max) : son écran Satellites les suit et corrige le Doppler."), Shack.mono(13f), Shack.TEXT2)));
        satInfo = Shack.label(" ", Shack.mono(12f), Shack.AMBER);
        card.add(left(satInfo));
        root.add(card, BorderLayout.NORTH);

        satModel = new SatModel();
        satTable = new JTable(satModel);
        Shack.styleTable(satTable, 3);               // colonne Âge TLE en chiffres mono
        satTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] cw = {40, 220, 150, 90, 90};
        for (int i = 0; i < cw.length; i++) satTable.getColumnModel().getColumn(i).setPreferredWidth(cw[i]);
        satTable.getColumnModel().getColumn(0).setMaxWidth(44);
        root.add(titled(Tr.t("SATELLITES EXPLOITABLES (TLE + descente connue)"), satTable), BorderLayout.CENTER);

        JPanel south = column();
        JPanel bar = rowFlow(8);
        satRefresh = new Shack.Key(Tr.t("METTRE À JOUR LES TLE")).font(Shack.bold(11.5f));
        satRefresh.setPreferredSize(new Dimension(210, 36));
        satRefresh.addActionListener(e -> refreshTle());
        bar.add(satRefresh);
        Shack.Key allK = new Shack.Key(Tr.t("TOUT")).font(Shack.bold(11.5f));
        allK.setPreferredSize(new Dimension(80, 36));
        allK.addActionListener(e -> satModel.selectAll(true));
        bar.add(allK);
        Shack.Key noneK = new Shack.Key(Tr.t("RIEN")).font(Shack.bold(11.5f));
        noneK.setPreferredSize(new Dimension(80, 36));
        noneK.addActionListener(e -> satModel.selectAll(false));
        bar.add(noneK);
        satSend = new Shack.Key(Tr.t("ENVOYER LA SÉLECTION")).font(Shack.bold(12.5f));
        satSend.setPreferredSize(new Dimension(220, 36));
        satSend.addActionListener(e -> sendSatellites());
        bar.add(satSend);
        bar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        south.add(bar);
        south.add(Box.createVerticalStrut(8));
        satBar = new JProgressBar();
        satBar.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        satBar.setAlignmentX(Component.LEFT_ALIGNMENT);
        south.add(satBar);
        satXferLbl = Shack.label(" ", Shack.mono(12f), Shack.TEXT2);
        south.add(left(satXferLbl));
        root.add(south, BorderLayout.SOUTH);

        reloadSats();
        return root;
    }

    /** Recharge la liste des satellites exploitables (TLE + descente) en conservant la sélection. */
    private void reloadSats() {
        if (satModel != null) satModel.setSats(SatTable.pick(host.satellites()));
    }

    /** Met à jour les TLE (serveur Benshi + CelesTrak) en tâche de fond, puis recharge la liste. */
    private void refreshTle() {
        satRefresh.setEnabled(false);
        satXferLbl.setText(Tr.t("mise à jour des TLE…"));
        new Thread(() -> {
            String m = host.refreshSatellites();
            SwingUtilities.invokeLater(() -> {
                reloadSats();
                satRefresh.setEnabled(true);
                satXferLbl.setText(m == null || m.isEmpty() ? Tr.t("TLE à jour") : m);
            });
        }, "htmod-sat-tle").start();
    }

    private void sendSatellites() {
        java.util.List<SatCatalog.Sat> sel = satModel == null ? new ArrayList<>() : satModel.selected();
        if (sel.isEmpty()) { note(Tr.t("coche au moins un satellite à envoyer")); return; }
        if (!radio.isConnected()) { note(Tr.t("connectez d'abord le poste (carte RADIO)")); return; }
        if (sel.size() > SatTable.MAX_SATS) sel = sel.subList(0, SatTable.MAX_SATS);
        byte[] table = SatTable.build(sel, System.currentTimeMillis() / 1000);
        satXfer = true;
        satSend.setEnabled(false);
        satXferLbl.setText(String.format(Tr.t("envoi de %d satellite(s)…"), sel.size()));
        radio.sendSatTable(table);
    }

    /** Âge du TLE en jours (époque de la ligne 1), -1 si illisible. */
    private static double tleAgeDays(String l1) {
        try {
            int yy = Integer.parseInt(l1.substring(18, 20).trim());
            int year = yy < 57 ? 2000 + yy : 1900 + yy;
            double doy = Double.parseDouble(l1.substring(20, 32).trim());
            long epochMs = java.time.LocalDate.of(year, 1, 1).toEpochDay() * 86400_000L
                    + Math.round((doy - 1.0) * 86400_000.0);
            return (System.currentTimeMillis() - epochMs) / 86400_000.0;
        } catch (RuntimeException e) { return -1; }
    }

    /** Table cochable des satellites exploitables ; la sélection (par n° NORAD) survit au rechargement. */
    private static final class SatModel extends AbstractTableModel {
        private final String[] cols = {"✓", Tr.t("Satellite"), Tr.t("Descente"), Tr.t("Âge TLE"), Tr.t("Source")};
        private final List<SatCatalog.Sat> sats = new ArrayList<>();
        private final java.util.Set<Integer> sel = new java.util.HashSet<>();
        private boolean first = true;

        void setSats(List<SatCatalog.Sat> list) {
            if (first) { first = false; for (SatCatalog.Sat s : list) sel.add(s.norad); }  // tout coché au départ
            sats.clear();
            sats.addAll(list);
            fireTableDataChanged();
        }

        void selectAll(boolean on) {
            sel.clear();
            if (on) for (SatCatalog.Sat s : sats) sel.add(s.norad);
            fireTableDataChanged();
        }

        java.util.List<SatCatalog.Sat> selected() {
            java.util.List<SatCatalog.Sat> out = new ArrayList<>();
            for (SatCatalog.Sat s : sats) if (sel.contains(s.norad)) out.add(s);
            return out;
        }

        @Override public int getRowCount() { return sats.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Class<?> getColumnClass(int c) { return c == 0 ? Boolean.class : String.class; }
        @Override public boolean isCellEditable(int r, int c) { return c == 0; }

        @Override public Object getValueAt(int r, int c) {
            SatCatalog.Sat s = sats.get(r);
            switch (c) {
                case 0: return sel.contains(s.norad);
                case 1: return s.name;
                case 2:
                    for (SatCatalog.Rf rf : s.rf) if (rf.downHz > 0) return SatCatalog.mhz(rf.downHz) + " MHz";
                    return "—";
                case 3:
                    double d = tleAgeDays(s.tle1);
                    return d < 0 ? "?" : String.format(Locale.ROOT, "%.1f j", d);
                default: return s.source;
            }
        }

        @Override public void setValueAt(Object v, int r, int c) {
            if (c != 0) return;
            SatCatalog.Sat s = sats.get(r);
            if (Boolean.TRUE.equals(v)) sel.add(s.norad); else sel.remove(s.norad);
            fireTableCellUpdated(r, c);
        }
    }

    /** Un message FT8 par ligne (le plus recent en tete). */
    private static final class Ft8Model extends AbstractTableModel {
        private final String[] cols = {Tr.t("Heure"), "dB", "Hz", Tr.t("Message")};
        private final SimpleDateFormat tf2 = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);
        private final List<Object[]> rows = new ArrayList<>();

        void add(Rt950.Ft8Msg m) {
            rows.add(0, new Object[]{tf2.format(new Date(m.at)), m.snr, m.hz, m.text});
            if (rows.size() > 500) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        void clear() { rows.clear(); fireTableDataChanged(); }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    // ------------------------------------------------------------------ Recepteur HF : reponses du poste

    @Override public void onHf(Rt950.HfState hf, List<Rt950.Ft8Msg> fresh, String add) {
        SwingUtilities.invokeLater(() -> {
            if (hfStateLbl != null) {
                String s = hf.open ? Tr.t("écran HF ouvert") : Tr.t("écran HF fermé");
                s += "   " + hf.decName();
                if (hf.mode > 0) s += " · " + hf.modeName();
                if (hf.hz > 0) s += " · " + freqText(hf.hz) + " MHz";
                if (hf.dec == 1 && hf.clock > 0) s += hf.clock == 2 ? Tr.t(" · horloge GPS") : Tr.t(" · horloge manuelle");
                if (!hf.status.isEmpty()) s += "   " + hf.status;
                hfStateLbl.setText(s);
            }
            for (Rt950.Ft8Msg m : fresh) {
                ft8Model.add(m);
                String[] cg = m.grid();
                if (cg != null) {
                    double[] ll = Rt950.gridCenter(cg[1]);
                    map.put("950F:" + cg[0], MapPanel.KIND_FT8, cg[0], "FT8 " + m.snr + " dB · " + cg[1],
                            m.text, ll[0], ll[1], '/', '8', System.currentTimeMillis(), 1);
                }
            }
            if (add != null && !add.isEmpty() && hfTextArea != null) {
                hfBuf.append(add);
                if (hfBuf.length() > 8000) hfBuf.delete(0, hfBuf.length() - 8000);
                hfTextArea.setText(hfBuf.toString());
                hfTextArea.setCaretPosition(hfTextArea.getDocument().getLength());
            }
        });
    }

    @Override public void onLink(String state, String detail) {
        SwingUtilities.invokeLater(() -> {
            switch (state) {
                case "connected":
                    host.linkChanged(true, "RT-950 · " + ("115200".equals(detail) ? "115200 Bd" : "BLE"));
                    break;
                case "searching":
                    host.linkChanged(false, Tr.t("RECHERCHE…"));
                    break;
                case "lost":
                    host.linkChanged(false, Tr.t("PERDU, NOUVEL ESSAI…"));
                    stateBig.setText(Tr.t("liaison perdue : ") + detail);
                    break;
                default:
                    host.linkChanged(false, Tr.t("HORS LIGNE"));
            }
        });
    }

    @Override public void onLog(String line) {
        SwingUtilities.invokeLater(() -> {
            logArea.insert(tf.format(new Date()) + "  " + line + "\n", 0);
            int max = 30_000;
            if (logArea.getDocument().getLength() > max)
                logArea.replaceRange("", max, logArea.getDocument().getLength());
            host.log("RT-950 : " + line);
        });
    }

    @Override public void onStatus(Rt950.Status s) {
        SwingUtilities.invokeLater(() -> {
            String model = s.model == 2 ? "RT-950 Pro" : "RD-55 Pro";
            String kind = s.kind < Rt950.KINDS.length ? Rt950.KINDS[s.kind] : "FM";
            String extra = "";
            if (s.kind >= Rt950.KINDS.length && s.rxMode != 0xFF) {
                extra = " " + new String[]{"FM", "DISC", "AM", "?"}[s.rxMode & 3]
                        + ((s.rxMode & 0x10) != 0 ? Tr.t(" étroit") : "");
            }
            stateBig.setText(model + "   " + freqText(s.freqHz) + " MHz");
            stateSub.setText(s.rssi + " dBm   " + kind + extra + (s.decoderOn ? Tr.t("   décodeur en marche") : ""));
            String sstv = "";
            switch (s.sstvState) {
                case 1: sstv = Tr.t("SSTV : émission en cours, ") + s.sstvPct + " %"; break;
                case 2: sstv = Tr.t("SSTV : image envoyée"); break;
                case 3: sstv = Tr.t("SSTV : émission arrêtée"); break;
                case 4: sstv = Tr.t("SSTV : émission interdite ici"); break;
                case 5: sstv = Tr.t("SSTV : échec (audio ou mémoire)"); break;
                default: break;
            }
            if (s.sstvTx && s.sstvState != 1) sstv = Tr.t("SSTV sur l'antenne, ") + s.sstvPct + " %";
            stateSstv.setText(sstv.isEmpty() ? " " : sstv);
            if (sstvTxLbl != null) sstvTxLbl.setText(sstv.isEmpty() ? " " : sstv);
            if (satInfo != null) {
                if (s.sats < 0) satInfo.setText(Tr.t("le poste ne gère pas la table des satellites (firmware plus ancien)"));
                else if (s.sats == 0) satInfo.setText(Tr.t("aucun satellite dans le poste pour l'instant"));
                else satInfo.setText(String.format(Tr.t("le poste a %d satellite(s)"), s.sats)
                        + (s.satMade > 0 ? Tr.t(" · table du ") + new SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.ROOT).format(new Date(s.satMade * 1000L)) : ""));
            }
        });
    }

    @Override public void onPanel(Rt950.Panel p) {
        SwingUtilities.invokeLater(() -> {
            String status = p.status == 2 ? Tr.t("ÉMISSION") : p.status == 1 ? Tr.t("réception") : Tr.t("veille");
            panelLbl.setText(status + "   " + String.format(Locale.ROOT, "%.2f", p.vbat / 1000.0) + " V (" + p.charge
                    + " %)   " + p.rssi + " dBm   SQL " + p.sql
                    + Tr.t("   pas ") + String.format(Locale.ROOT, "%.4g", p.stepHz / 1000.0) + " kHz"
                    + (p.dual ? Tr.t("   double veille") : ""));
            String[] modes = {"FM", "AM", "DISC", "DEC"};
            for (int i = 0; i < 3; i++) {
                Rt950.Vfo v = p.vfo[i];
                boolean active = i == p.active;
                vfoName[i].setText("VFO " + "ABC".charAt(i) + (active ? Tr.t("  ◀ EN SERVICE") : ""));
                vfoName[i].setForeground(active ? Shack.AMBER : Shack.MUTED);
                vfoFreq[i].setText(freqText(v.rxHz));
                vfoFreq[i].setForeground(active ? Shack.TEXT : Shack.TEXT2);
                StringBuilder sb = new StringBuilder(v.mode < 4 ? modes[v.mode] : "?");
                if (v.txOffHz != 0) sb.append(' ').append(String.format(Locale.ROOT, "%+.0f kHz", v.txOffHz / 1000.0));
                sb.append(v.wide ? "  25k" : "  12,5k").append("  ").append(v.power);
                if (v.memory) sb.append("  MEM ").append(v.chan);
                if (v.aprs) sb.append("  APRS");
                if (!v.name.isEmpty()) sb.append("  ").append(v.name);
                vfoSub[i].setText(sb.toString());
            }
        });
    }

    @Override public void onDec(Rt950.DecEntry e) {
        SwingUtilities.invokeLater(() -> {
            StringBuilder head = new StringBuilder(tf.format(new Date()));
            head.append("  ").append(e.kind < Rt950.KINDS.length ? Rt950.KINDS[e.kind] : "?");
            if (e.rssi != 0) head.append(Tr.t("  reçu ")).append(e.rssi).append(" dBm");
            if (e.count > 1) head.append("  ×").append(e.count);
            if (e.geo) head.append("  ").append(e.brg).append("° ")
                    .append(e.dist >= 1000 ? String.format(Locale.ROOT, "%.1f km", e.dist / 1000.0) : e.dist + " m");
            DecRec r = new DecRec(head.toString(), e);
            decHistory.add(0, r);
            if (decHistory.size() > 300) decHistory.subList(300, decHistory.size()).clear();
            if ((decFilter < 0) || (e.kind == decFilter)) renderDec(r);
            feedMap(e);
            if (e.kind == 2) feedPocsag(e);     // POCSAG : aussi dans son onglet
        });
    }

    /** Insere une entree en tete du journal (la plus recente d'abord). */
    private void renderDec(DecRec r) {
        StyledDocument doc = decPane.getStyledDocument();
        try {
            // les lignes sont inserees en tete, l'entree la plus recente d'abord
            for (int i = r.e.lines.size() - 1; i >= 0; i--) {
                SimpleAttributeSet at = new SimpleAttributeSet();
                int color = r.e.colors.get(i)[0];
                StyleConstants.setForeground(at, color >= 0 && color < DL_COLORS.length ? DL_COLORS[color] : Shack.TEXT2);
                doc.insertString(0, "    " + r.e.lines.get(i) + "\n", at);
            }
            SimpleAttributeSet hat = new SimpleAttributeSet();
            StyleConstants.setForeground(hat, Shack.AMBER);
            doc.insertString(0, r.head + "\n", hat);
            decPane.setCaretPosition(0);
            if (++decEntries > 300) {       // on taille par le bas
                int len = doc.getLength();
                if (len > 120_000) doc.remove(100_000, len - 100_000);
                decEntries = 200;
            }
        } catch (Exception ignore) {
        }
    }

    /** Reconstruit le journal selon le filtre, la plus recente en tete. */
    private void refilterDec() {
        decPane.setText("");
        decEntries = 0;
        for (int i = decHistory.size() - 1; i >= 0; i--) {
            DecRec r = decHistory.get(i);
            if ((decFilter < 0) || (r.e.kind == decFilter)) renderDec(r);
        }
    }

    @Override public void onTraffic(String line) {
        SwingUtilities.invokeLater(() -> {
            trafficArea.insert(tf.format(new Date()) + "  " + line + "\n", 0);
            if (trafficArea.getDocument().getLength() > 20_000)
                trafficArea.replaceRange("", 15_000, trafficArea.getDocument().getLength());
            // "src KIND contenu" : la station est garantie dans la liste (le trafic est fiable)
            if (!line.contains(">")) {
                String[] parts = line.split(" ", 3);
                if (parts.length >= 1 && !parts[0].trim().isEmpty()) {
                    String kind = parts.length > 1 ? parts[1] : "";
                    String content = parts.length > 2 ? parts[2].trim() : "";
                    boolean tlm = kind.equals("TLM") || content.startsWith("T#");
                    stnModel.traffic(parts[0].trim(), tlm ? "" : content);
                }
            }
        });
    }

    @Override public void onAck(int state, int kind, int seq, int tries, String to) {
        SwingUtilities.invokeLater(() -> {
            switch (state) {
                case 1: ackLbl.setText(String.format(Locale.ROOT, Tr.t("n°%02d envoyé %d/3 → %s, attente d'ack"), seq, tries, to)); break;
                case 2: ackLbl.setText(String.format(Locale.ROOT, Tr.t("n°%02d ACQUITTÉ par %s"), seq, to)); break;
                case 3: ackLbl.setText(String.format(Locale.ROOT, Tr.t("n°%02d sans ack (%s)"), seq, to)); break;
                default: ackLbl.setText(Tr.t("rien d'envoyé"));
            }
        });
    }

    @Override public void onMsg(String src, String no, String text) {
        SwingUtilities.invokeLater(() -> msgModel.add(tf.format(new Date()), src, no, text));
    }

    @Override public void onStation(Rt950.Station s) {
        SwingUtilities.invokeLater(() -> {
            stnModel.update(s);
            if (s.hasPos) {
                StringBuilder sub = new StringBuilder();
                if (s.course >= 0) sub.append(s.course).append("° ");
                if (s.speed >= 0) sub.append(s.speed).append(" km/h ");
                if (s.alt != null) sub.append(s.alt).append(" m");
                String subS = sub.toString().trim();
                map.put("950A:" + s.src, MapPanel.KIND_APRS, s.src, subS,
                        s.via, s.lat, s.lon, s.symT, s.symC, System.currentTimeMillis(), 1);
                host.aprsStation(s.src, s.lat, s.lon, s.symT, s.symC, subS, s.via);
            }
        });
    }

    @Override public void onNote(String text) {
        SwingUtilities.invokeLater(() -> note(text));
    }

    @Override public void onImgInfo(int state, String mode, int srcLine, int srcHeight, int images) {
        SwingUtilities.invokeLater(() -> {
            String text = state == 2 ? Tr.t("image complète") : state == 1 ? Tr.t("réception en cours") : Tr.t("pas d'image");
            if (!mode.isEmpty()) text += "  " + mode;
            if (state == 1 && srcHeight > 0) text += Tr.t("  ligne ") + srcLine + " / " + srcHeight;
            if (images > 0) text += "  (" + images + Tr.t(" image(s) reçue(s))");
            sstvInfo.setText(text);
            if (state == 2) {                       // image complète : copie envoyée à la collecte réseau
                BufferedImage copy = new BufferedImage(160, 128, BufferedImage.TYPE_INT_RGB);
                copy.createGraphics().drawImage(sstvImg, 0, 0, null);
                host.sstvImage(mode, copy);
            }
        });
    }

    @Override public void onImgRow(int row, byte[] pix) {
        SwingUtilities.invokeLater(() -> {
            for (int i = 0; i < 160; i++) {         // RGB332 (RRRGGGBB) -> RGB
                int v = pix[i] & 0xFF;
                int r = ((v >> 5) & 7) * 255 / 7;
                int g = ((v >> 2) & 7) * 255 / 7;
                int b = (v & 3) * 255 / 3;
                sstvImg.setRGB(i, row, (r << 16) | (g << 8) | b);
            }
            sstvView.repaint();
        });
    }

    @Override public void onChanCount(int count, int max) {
        SwingUtilities.invokeLater(() -> {
            chanCount = count;
            chanMax = max;
            chanModel.clear();
            chanLbl.setText(count + Tr.t(" canal(aux) sur ") + max + Tr.t(", plus le canal APRS — lecture…"));
        });
    }

    @Override public void onChan(Rt950.Channel c) {
        SwingUtilities.invokeLater(() -> chanModel.put(c));
    }

    @Override public void onChanLoading(boolean loading) {
        SwingUtilities.invokeLater(() -> {
            if (!loading && chanCount >= 0)
                chanLbl.setText(chanCount + Tr.t(" canal(aux) sur ") + chanMax + Tr.t(", plus le canal APRS"));
        });
    }

    @Override public void onChanNote(String noteText) {
        SwingUtilities.invokeLater(() -> {
            if (!noteText.isEmpty()) {
                note(noteText);
                JOptionPane.showMessageDialog(chanTable, noteText, Tr.t("Canaux"), JOptionPane.WARNING_MESSAGE);
            }
        });
    }

    @Override public void onXfer(String what, long done, long total, String err) {
        SwingUtilities.invokeLater(() -> {
            boolean sat = satXfer;                       // table des satellites, sinon photo SSTV
            JLabel lbl = sat ? satXferLbl : xferLbl;
            JProgressBar bar = sat ? satBar : xferBar;
            switch (what) {
                case "begin":
                    lbl.setText(sat ? Tr.t("le poste fait de la place…") : Tr.t("le poste efface la place…"));
                    bar.setMaximum((int) total);
                    break;
                case "progress":
                    bar.setMaximum((int) total);
                    bar.setValue((int) done);
                    lbl.setText(done * 100 / Math.max(1, total) + " %  (" + done + " / " + total + Tr.t(" octets)"));
                    break;
                case "done":
                    bar.setValue(bar.getMaximum());
                    lbl.setText(sat ? Tr.t("table des satellites enregistrée par le poste (") + done + Tr.t(" octets)")
                                    : Tr.t("image enregistrée et vérifiée par le poste (") + done + Tr.t(" octets)"));
                    if (sat) { satXfer = false; satSend.setEnabled(true); }
                    break;
                default:
                    lbl.setText(Tr.t("échec : ") + err);
                    if (sat) { satXfer = false; satSend.setEnabled(true); }
            }
        });
    }

    // ------------------------------------------------------------------ Modeles des tableaux

    /** Les messages POCSAG / FLEX decodes par le poste (memes colonnes que l'onglet PC). */
    private static final class PocModel extends AbstractTableModel {
        private static final String[] COLS = {Tr.t("Heure"), "RIC", Tr.t("Fonction"),
                Tr.t("Débit"), Tr.t("Type"), Tr.t("Message")};
        private final List<Object[]> rows = new ArrayList<>();

        void add(String time, String ric, String func, String baud, String type, String body) {
            rows.add(0, new Object[]{time, ric, func, baud, type, body.replace('\n', ' ')});
            if (rows.size() > 2000) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        void clear() {
            rows.clear();
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int c) { return COLS[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    private static final class MsgModel extends AbstractTableModel {
        private final String[] cols = {Tr.t("Heure"), Tr.t("De"), Tr.t("N°"), Tr.t("Texte")};
        private final List<String[]> rows = new ArrayList<>();

        void add(String time, String src, String no, String text) {
            // une repetition du meme message (reessais de l'expediteur) : pas de nouvelle ligne
            for (String[] r : rows)
                if (r[1].equals(src) && r[3].equals(text) && (no.isEmpty() || r[2].equals(no))) return;
            rows.add(0, new String[]{time, src, no, text});
            if (rows.size() > 100) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    private static final class StnModel extends AbstractTableModel {
        private final String[] cols = {Tr.t("Indicatif"), Tr.t("Position"), Tr.t("Dist"), Tr.t("Route"),
                Tr.t("Alt"), Tr.t("Via"), Tr.t("Trames"), Tr.t("Texte")};

        private static final class Row {
            Rt950.Station s = new Rt950.Station();
            int frames;
            String text = "";
        }

        private final List<Row> rows = new ArrayList<>();

        private Row find(String src) {
            for (Row r : rows) if (r.s.src.equals(src)) return r;
            return null;
        }

        /** Trame STNRX : la geometrie ; une trame sans position n'ecrase pas la position connue. */
        void update(Rt950.Station s) {
            Row r = find(s.src);
            if (r == null) {
                r = new Row();
                rows.add(0, r);
            } else {
                if (!s.hasPos && r.s.hasPos) {
                    if (!s.via.isEmpty()) r.s.via = s.via;
                    rows.remove(r);
                    rows.add(0, r);
                    fireTableDataChanged();
                    return;
                }
                rows.remove(r);
                rows.add(0, r);
            }
            r.s = s;
            if (rows.size() > 200) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        /** Ligne du Trafic : compteur de trames et texte (le STNRX ne les porte pas). */
        void traffic(String src, String text) {
            Row r = find(src);
            if (r == null) {
                r = new Row();
                r.s.src = src;
                rows.add(0, r);
            }
            r.frames++;
            if (!text.isEmpty()) r.text = text;
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override public Object getValueAt(int ri, int c) {
            Row r = rows.get(ri);
            Rt950.Station s = r.s;
            switch (c) {
                case 0: return s.src;
                case 1: return s.hasPos ? String.format(Locale.ROOT, "%.4f %.4f", s.lat, s.lon) : "";
                case 2: {
                    if (s.dist == null) return "";
                    String d = s.dist >= 1000 ? String.format(Locale.ROOT, "%.1f km", s.dist / 1000.0) : s.dist + " m";
                    return s.brg != null ? d + " " + s.brg + "°" : d;
                }
                case 3: {
                    String out = "";
                    if (s.course >= 0) out = s.course + "°";
                    if (s.speed >= 0) out += (out.isEmpty() ? "" : " ") + s.speed + " km/h";
                    return out;
                }
                case 4: return s.alt != null ? s.alt + " m" : "";
                case 5: return s.via;
                case 6: return r.frames == 0 ? "" : String.valueOf(r.frames);
                default: return r.text;
            }
        }
    }

    private final class ChanModel extends AbstractTableModel {
        private final String[] cols = {Tr.t("N°"), Tr.t("Nom"), "RX", "TX", Tr.t("Puissance"),
                Tr.t("Largeur"), Tr.t("Options"), Tr.t("Tons")};
        private final List<Rt950.Channel> rows = new ArrayList<>();

        void clear() {
            rows.clear();
            fireTableDataChanged();
        }

        Rt950.Channel get(int i) { return rows.get(i); }

        void put(Rt950.Channel c) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).pos == c.pos) {
                    rows.set(i, c);
                    fireTableRowsUpdated(i, i);
                    return;
                }
            }
            int at = rows.size();
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).pos > c.pos) { at = i; break; }
            }
            rows.add(at, c);
            fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return cols.length; }
        @Override public String getColumnName(int c) { return cols[c]; }

        @Override public Object getValueAt(int ri, int c) {
            Rt950.Channel ch = rows.get(ri);
            switch (c) {
                case 0: return ch.pos == Rt950.CHAN_APRS ? "APRS" : String.valueOf(ch.pos);
                case 1: return ch.name;
                case 2: return freqText(ch.rxHz);
                case 3: return freqText(ch.txHz);
                case 4: return ch.powerMw >= 5000 ? Tr.t("haut") : ch.powerMw >= 2500 ? Tr.t("moyen")
                        : ch.powerMw <= 1000 ? Tr.t("bas") : ch.powerMw + " mW";
                case 5: return ch.wide ? "25 kHz" : "12,5";
                case 6: {
                    StringBuilder sb = new StringBuilder();
                    if (ch.rxOnly) sb.append(Tr.t("RX seul "));
                    if (ch.disc) sb.append("DISC ");
                    if (ch.am) sb.append("AM");
                    return sb.toString().trim();
                }
                default: {
                    StringBuilder sb = new StringBuilder();
                    if (ch.rxTone >= 0) sb.append("rx ").append(String.format(Locale.ROOT, "%.1f ", Rt950.CTCSS[ch.rxTone] / 10.0));
                    if (ch.txTone >= 0) sb.append("tx ").append(String.format(Locale.ROOT, "%.1f ", Rt950.CTCSS[ch.txTone] / 10.0));
                    if (ch.rxDcs != 0) sb.append("rxDCS ").append(ch.rxDcs).append(' ');
                    if (ch.txDcs != 0) sb.append("txDCS ").append(ch.txDcs);
                    return sb.toString().trim();
                }
            }
        }
    }
}
