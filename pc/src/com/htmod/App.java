/*
 * HTMOD Windows : fenetre principale, habillage « shack de nuit » de Radtel Tools.
 * Se connecte au poste (RT-660 en BLE + RFCOMM, UV-PRO / VR-N76... en RFCOMM) via btbridge.exe,
 * recoit l'audio et :
 *  - decode les balises SARSAT 406 et les radiosondes quand le canal en reception s'appelle
 *    "SARSAT" ou "Radiosonde" (ou si un mode est force) ;
 *  - decode l'APRS en permanence : paquets du TNC du poste + demodulateur AFSK 1200 logiciel ;
 *  - place tout sur une carte OpenStreetMap, affiche le waterfall, notifie dans Windows.
 */
package com.htmod;

import java.awt.AWTException;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Cursor;
import java.awt.Desktop;
import java.awt.Dimension;
import java.awt.FileDialog;
import java.awt.FlowLayout;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Image;
import java.awt.SystemTray;
import java.awt.TrayIcon;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.prefs.Preferences;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import javax.swing.Box;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.JCheckBox;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JComboBox;
import javax.swing.DefaultListModel;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JLayeredPane;
import javax.swing.JList;
import javax.swing.JMenuItem;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JProgressBar;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.JSplitPane;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import javax.swing.table.AbstractTableModel;

public final class App implements Radio.Listener, Decoders.Listener {
    static final String VERSION = "5.5";

    private final Preferences prefs = Preferences.userRoot().node("htmod");
    private final File bridgeExe;
    private final File outDir;
    private final Radio radio;
    private final Decoders decoders;
    private final Afsk1200 afsk;

    private JFrame frame;
    private Shack.Chip linkChip, modeChip;
    private JLabel modelLbl, statusLbl, channelLbl, deviceLbl;
    private Shack.Key connectKey, autoKey, sarsatKey, sondeKey;
    /** Bascule d'ecoute APRS / POCSAG (un seul canal, double veille coupee). */
    private Shack.Key[] listenKeys;
    private Shack.Switch listenSw, wavSw, muteAprsSw, webSw;
    private final JLabel webInfo = new JLabel();
    private final Shack.Key fwKey = new Shack.Key(Tr.t("AUTORISER DANS LE PARE-FEU")).font(Shack.bold(11.5f));
    private WebServer web;
    private final AprsMute aprsMute = new AprsMute(Decoders.SAMPLE_RATE), webMute = new AprsMute(Decoders.SAMPLE_RATE);
    private Bandscope bandscope;
    private PocsagPanel pocsag;
    private SstvPanel sstv;
    private AprsTxPanel aprsTx;
    private KissPanel kiss;
    private Shack.Key[] connModeKeys;
    private int connMode;
    // Profils de connexion : postes enregistres (type + cible + nom + couleur + Utiliser)
    private JPanel profilesRow;
    private final java.util.List<Profile> profiles = new ArrayList<>();
    private Color linkColor = Shack.CYAN; // couleur de la pastille de liaison (profil affiche, sinon cyan)
    // profil connecte sur chaque type de liaison (0 = Benshi, 1 = TNC COM, 2 = RT-950) ; plusieurs types a la fois
    private final java.util.Map<Integer, Profile> connectedByType = new java.util.HashMap<>();
    private Profile shownProfile; // profil dont on affiche le detail (spectre / onglets)
    /** RD-55 Pro / RT-950 Pro (firmware Sarsat) : liaison btlink et ses vues dediees. */
    private Rt950 rt950;
    private Rt950Panel rt950Panel;
    private final Map<String, Component> tabStruts = new HashMap<>();
    private VfoPanel vfo;
    private SatPanel sats;
    private Transmitter transmitter;
    private volatile boolean sweeping;
    private Counter aprsCount, sondeCount, sarsatCount;
    private SpectrumStrip spectrum;
    private WaterfallPanel waterfall;
    private MapPanel map;
    private InfoCard info;
    private JTextArea logArea;
    private final DetectionModel detections = new DetectionModel();
    /** Onglet MÉTÉO 433 : sondes meteo domestiques (hors du tableau DÉCODAGES). */
    private final Meteo433Panel meteo433 = new Meteo433Panel();
    private final AprsModel aprsModel = new AprsModel();
    private JLabel aprsHeader;
    /** Tuile « messages reçus » de l'onglet APRS (miroir de celle du RT-950). */
    private final AprsMsgModel aprsMsgModel = new AprsMsgModel();
    private JLabel aprsMsgHeader;
    /** Liste noire d'indicatifs de base (ON0ABT, …) ignorés dans tout l'APRS (trafic, messages, carte). */
    private final java.util.Set<String> aprsIgnore = new java.util.TreeSet<>();
    private JLabel aprsIgnoreLbl;
    /** Télémétrie APRS : définitions par station (PARM/UNIT/EQNS) et décodage des trames « T# ». */
    private final Telemetry telemetry = new Telemetry();
    private CardLayout views;
    private JPanel viewHost;
    private final Map<String, Shack.Key> tabs = new HashMap<>();
    private TrayIcon tray;
    private Decoders.Detection lastNotified;

    private List<Radio.Device> devices = new ArrayList<>();
    private Radio.Device device;
    private volatile String channelName = "";
    private volatile boolean userDisconnect = true;
    private Timer reconnectTimer;
    private SourceDataLine speaker;
    private volatile long lastPlayMs;
    private final Map<String, Long> aprsSeen = new HashMap<>();
    /** Envoi des messages POCSAG recus vers un groupe WhatsApp (Options > WHATSAPP). */
    private final WhatsApp whatsapp;
    private final JLabel waLbl = new JLabel();
    /** Version RÉSEAU : collecte des décodages de toutes les radios vers une base MySQL/MariaDB. */
    private Net net;

    public static void main(String[] args) {
        System.setProperty("awt.useSystemAAFontSettings", "on");
        Tr.lang(); // langue choisie avant toute creation de composant Swing
        SwingUtilities.invokeLater(() -> {
            Shack.install();
            App app = new App();
            BootSplash.show(VERSION, new String[]{Tr.t("Pont Bluetooth"), Tr.t("Décodeur SBC"), Tr.t("Balises SARSAT 406"), Tr.t("Radiosondes"),
                    "APRS · AFSK 1200", Tr.t("Carte OpenStreetMap"), Tr.t("Prêt")}, 1800, app::show);
        });
    }

    private App() {
        bridgeExe = findExe("btbridge.exe");
        outDir = new File(new File(System.getProperty("user.home"), "Documents"), "HTMod");
        decoders = new Decoders(outDir, this);
        radio = new Radio(bridgeExe, this);
        rt950 = new Rt950(bridgeExe);
        afsk = new Afsk1200(Decoders.SAMPLE_RATE, f -> onAx25(f, "audio"));
        // session WhatsApp hors de Documents (souvent synchronise par OneDrive) : ce sont les cles du compte
        String local = System.getenv("LOCALAPPDATA");
        whatsapp = new WhatsApp(findExe("wabridge.exe"),
                new File(local != null ? new File(local, "HTMod") : new File(outDir, ".prive"), "whatsapp"), this::log);
        net = new Net(this::log);
    }

    /** btbridge.exe est livre a cote de l'application (dossier app\ de jpackage, ou dossier courant). */
    private static File findExe(String name) {
        // Linux : les ponts s'appellent btbridge / wabridge, sans extension.
        if (name.endsWith(".exe") && !System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win"))
            name = name.substring(0, name.length() - 4);
        List<File> candidates = new ArrayList<>();
        try {
            File jar = new File(App.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            File dir = jar.isFile() ? jar.getParentFile() : jar;
            candidates.add(new File(dir, name));
            candidates.add(new File(dir.getParentFile(), name));
        } catch (Exception ignore) {
        }
        candidates.add(new File(name));
        for (File f : candidates) if (f.isFile()) return f;
        return candidates.get(0);
    }

    // ------------------------------------------------------------------ Construction de l'interface

    private void show() {
        frame = new JFrame(Tr.t("HTMod RÉSEAU – SARSAT, radiosondes & APRS (collecte MySQL)"));
        frame.setIconImages(Logo.windowImages());
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { quit(); }
        });
        JPanel root = new JPanel(new BorderLayout());
        root.setBackground(Shack.BG);
        root.add(topBar(), BorderLayout.NORTH);
        root.add(sideColumn(), BorderLayout.WEST);
        root.add(mainArea(), BorderLayout.CENTER);
        frame.setContentPane(root);
        frame.setMinimumSize(new Dimension(1000, 680));
        frame.setSize(1360, 860);
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        setupTray();
        applyWeb();
        updateLink(false, Tr.t("HORS LIGNE"));
        updateMode();
        log("HTMod " + VERSION + Tr.t(" – résultats dans ") + outDir.getAbsolutePath());

        // Version RÉSEAU : les décodages insérés par les AUTRES radios sont lus dans la base et
        // injectés dans les catégories (CARTE pour l'APRS, onglet POCSAG, galerie SSTV).
        net.startPolling(new Net.Receiver() {
            @Override public void netAprs(String radio, long time, String call, String type, Double lat, Double lon,
                                          String symbol, String info2, String tnc2) {
                SwingUtilities.invokeLater(() -> {
                    log(Tr.t("RÉSEAU APRS (") + radio + ") : " + call
                            + (info2 == null || info2.isEmpty() ? "" : " – " + info2.replace('\n', ' ')));
                    if (lat != null && lon != null) {
                        char st = symbol != null && symbol.length() >= 1 ? symbol.charAt(0) : '/';
                        char sc = symbol != null && symbol.length() >= 2 ? symbol.charAt(1) : '>';
                        map.put("NET:" + call, MapPanel.KIND_APRS, call, info2 == null ? "" : info2,
                                Tr.t("Reçu par ") + radio + (tnc2 == null ? "" : "\n" + tnc2), lat, lon, st, sc, time);
                        refreshCounters();
                    }
                });
            }
            @Override public void netPocsag(String radio, long time, String ric, String func, String baud,
                                            String type, String message) {
                SwingUtilities.invokeLater(() -> {
                    pocsag.addNetwork(time, ric, func, baud, type, message, radio);
                    log(Tr.t("RÉSEAU POCSAG (") + radio + ") : RIC " + ric
                            + (message == null || message.isEmpty() ? "" : " : " + message.replace('\n', ' ')));
                });
            }
            @Override public void netSstv(String radio, long time, String mode, byte[] png, boolean complete) {
                if (png == null) return;
                try {
                    java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
                    if (img == null) return;
                    SwingUtilities.invokeLater(() -> {
                        sstv.addNetwork(mode, img, radio, time);
                        log(Tr.t("RÉSEAU SSTV (") + radio + ") : " + (mode == null ? "image" : mode));
                    });
                } catch (Exception ignore) { }
            }
        });
        if (!bridgeExe.isFile()) log(Tr.t("ATTENTION : btbridge.exe introuvable (") + bridgeExe.getAbsolutePath() + ")");
        refreshDevices(false);
        restoreAprs();
        restoreRt950();
        new Timer(1000, e -> refreshCounters()).start();
    }

    private JComponent topBar() {
        JPanel bar = new JPanel();
        bar.setOpaque(false);
        bar.setLayout(new BoxLayout(bar, BoxLayout.X_AXIS));
        bar.setBorder(new EmptyBorder(12, 20, 6, 18));
        JComponent logo = new JComponent() {
            @Override protected void paintComponent(Graphics g) { Logo.paint((Graphics2D) g, 0, 0, 32); }
        };
        Dimension ld = new Dimension(32, 32);
        logo.setPreferredSize(ld);
        logo.setMaximumSize(ld);
        bar.add(logo);
        bar.add(Box.createHorizontalStrut(12));
        bar.add(new Brand());
        bar.add(Box.createHorizontalStrut(16));
        JLabel sub = Shack.label(Tr.t("SARSAT · RADIOSONDES · APRS"), Shack.tracked(Shack.mono(11f), 0.12f), Shack.MUTED);
        bar.add(sub);
        bar.add(Box.createHorizontalGlue());
        Shack.Key lang = new Shack.Key(Tr.lang().toUpperCase(Locale.ROOT)).icon(Flags.keyIcon(Tr.lang()), Shack.TEXT2).font(Shack.bold(12f));
        lang.setToolTipText(Tr.t("Changer la langue"));
        fix(lang, 78, 44);
        lang.setMaximumSize(new Dimension(78, 44));
        lang.addActionListener(e -> languageMenu().show(lang, 0, lang.getHeight()));
        bar.add(lang);
        bar.add(Box.createHorizontalStrut(8));
        Shack.Key settings = new Shack.Key("").icon(Shack.SLIDERS, Shack.TEXT2);
        settings.setToolTipText(Tr.t("Réglages et outils"));
        fix(settings, 44, 44);
        settings.setMaximumSize(new Dimension(44, 44));
        settings.addActionListener(e -> settingsMenu().show(settings, 0, settings.getHeight()));
        bar.add(settings);
        return bar;
    }

    private JComponent sideColumn() {
        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));
        col.setBorder(new EmptyBorder(6, 18, 18, 12));

        // Carte RADIO : modele, etat de liaison, spectre, poste + connexion
        Shack.Card radioCard = new Shack.Card(18);
        radioCard.setLayout(new BoxLayout(radioCard, BoxLayout.Y_AXIS));
        JPanel top = row();
        JPanel title = new JPanel();
        title.setOpaque(false);
        title.setLayout(new BoxLayout(title, BoxLayout.Y_AXIS));
        title.add(Shack.label("RADIO", Shack.tracked(Shack.mono(10f), 0.16f), Shack.MUTED));
        modelLbl = Shack.label(Tr.t("Aucun poste"), Shack.display(22f), Shack.TEXT);
        title.add(modelLbl);
        top.add(title, BorderLayout.CENTER);
        linkChip = new Shack.Chip();
        JPanel chipWrap = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 6));
        chipWrap.setOpaque(false);
        chipWrap.add(linkChip);
        top.add(chipWrap, BorderLayout.EAST);
        radioCard.add(top);
        radioCard.add(Box.createVerticalStrut(12));
        Shack.Well specWell = new Shack.Well(10);
        specWell.setLayout(new BorderLayout());
        specWell.setBorder(new EmptyBorder(1, 1, 1, 1));
        spectrum = new SpectrumStrip();
        specWell.add(spectrum);
        fix(specWell, 296, 52);
        specWell.setAlignmentX(Component.LEFT_ALIGNMENT);
        radioCard.add(specWell);
        radioCard.add(Box.createVerticalStrut(10));
        JPanel bottom = row();
        // Plus de bouton SE CONNECTER ni de boutons BLUETOOTH / PORT COM : la liaison passe entierement par
        // les profils de connexion (pastilles ci-dessous, clic droit = Se connecter / Basculer / Utiliser).
        deviceLbl = Shack.label(Tr.t("Aucune liaison"), Shack.mono(12f), Shack.AMBER);
        bottom.add(deviceLbl, BorderLayout.CENTER);
        connectKey = new Shack.Key(Tr.t("SE CONNECTER")); // conserve pour l'etat interne, non affiche
        radioCard.add(bottom);
        radioCard.add(Box.createVerticalStrut(8));

        // Profils de connexion : pastilles colorees cliquables (charger + connecter) + bouton Nouveau
        profilesRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        profilesRow.setOpaque(false);
        profilesRow.setAlignmentX(Component.LEFT_ALIGNMENT);
        profilesRow.setBorder(new EmptyBorder(6, 0, 0, 0));
        profilesRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 120));
        radioCard.add(profilesRow);
        loadProfiles();
        rebuildProfilesRow();

        kiss = new KissPanel(bridgeExe, new KissPanel.Host() {
            @Override public void frame(byte[] f) { onAx25(f, "KISS"); }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void kissStatus(String text, boolean on) {
                if (connMode != 1) return;
                statusLbl.setText(text);
                linkChip.set(on ? "KISS · " + kiss.port() : kiss.isActive() ? Tr.t("OUVERTURE…") : Tr.t("HORS LIGNE"), on ? linkColor : Shack.MUTED,
                        on ? Shack.TEXT2 : Shack.MUTED);
                connectKey.setText(on || kiss.isActive() ? Tr.t("DÉCONNECTER") : Tr.t("SE CONNECTER"));
            }
        });
        kiss.setAlignmentX(Component.LEFT_ALIGNMENT);
        kiss.setBorder(new EmptyBorder(8, 0, 0, 0));
        radioCard.add(kiss);
        statusLbl = Shack.label(Tr.t("Déconnecté"), Shack.mono(11f), Shack.MUTED);
        statusLbl.setBorder(new EmptyBorder(8, 2, 0, 0));
        JPanel st = row();
        st.add(statusLbl);
        radioCard.add(st);
        add(col, radioCard);
        connMode = -1;
        setConnMode(0); // affichage par defaut : carte / Benshi ; la connexion se fait via les profils

        // Reception
        col.add(left(Shack.section(Tr.t("Réception"))));
        Shack.Card rx = new Shack.Card(16);
        rx.setLayout(new BoxLayout(rx, BoxLayout.Y_AXIS));
        JPanel r1 = row();
        r1.add(Shack.label(Tr.t("CANAL"), Shack.tracked(Shack.mono(10f), 0.16f), Shack.MUTED), BorderLayout.WEST);
        rx.add(r1);
        JPanel r2 = row();
        channelLbl = Shack.label("–", Shack.display(26f), Shack.TEXT);
        r2.add(channelLbl, BorderLayout.CENTER);
        rx.add(r2);
        rx.add(Box.createVerticalStrut(8));
        JPanel r3 = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        r3.setOpaque(false);
        r3.setAlignmentX(Component.LEFT_ALIGNMENT);
        modeChip = new Shack.Chip();
        r3.add(modeChip);
        rx.add(r3);
        rx.add(Box.createVerticalStrut(10));
        JPanel r4 = new JPanel(new GridLayout(1, 2, 8, 0));
        r4.setOpaque(false);
        r4.setAlignmentX(Component.LEFT_ALIGNMENT);
        listenKeys = Shack.choice(r4, new String[]{"APRS", "POCSAG"}, -1, this::switchListen);
        listenKeys[0].setToolTipText(Tr.t("Écouter seulement le canal APRS (coupe le POCSAG et la double veille)"));
        listenKeys[1].setToolTipText(Tr.t("Écouter seulement le canal POCSAG (coupe l'APRS et la double veille)"));
        r4.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        rx.add(r4);
        add(col, rx);

        // Mode de decodage
        col.add(left(Shack.section(Tr.t("Décodage SARSAT / sondes"))));
        JPanel modes = new JPanel(new GridLayout(1, 3, 8, 0));
        modes.setOpaque(false);
        autoKey = new Shack.Key("AUTO").font(Shack.bold(12f));
        sarsatKey = new Shack.Key("SARSAT").font(Shack.bold(12f)).selectedColor(Shack.RED);
        sondeKey = new Shack.Key(Tr.t("SONDE")).font(Shack.bold(12f)).selectedColor(Shack.GREEN);
        autoKey.setToolTipText(Tr.t("Décode quand le canal en réception s'appelle SARSAT ou Radiosonde"));
        sarsatKey.setToolTipText(Tr.t("Décoder l'audio en SARSAT quel que soit le canal"));
        sondeKey.setToolTipText(Tr.t("Décoder l'audio en radiosonde quel que soit le canal"));
        autoKey.addActionListener(e -> setForced(Decoders.MODE_NONE));
        sarsatKey.addActionListener(e -> setForced(Decoders.MODE_SARSAT));
        sondeKey.addActionListener(e -> setForced(Decoders.MODE_SONDE));
        modes.add(autoKey); modes.add(sarsatKey); modes.add(sondeKey);
        fix(modes, 328, 44);
        add(col, modes);
        decoders.forcedMode = prefs.getInt("forcedMode", Decoders.MODE_NONE);

        // Options
        col.add(left(Shack.section(Tr.t("Options"))));
        Shack.Card opts = new Shack.Card(16);
        opts.setLayout(new BoxLayout(opts, BoxLayout.Y_AXIS));
        opts.setBorder(new EmptyBorder(8, 16, 8, 14));
        listenSw = new Shack.Switch(Tr.t("Écouter sur le PC"), prefs.getBoolean("listen", false));
        listenSw.addActionListener(e -> { prefs.putBoolean("listen", listenSw.isOn()); if (!listenSw.isOn()) closeSpeaker(); });
        // une sortie audio Windows privee de donnees rejoue son tampon en boucle : on la ferme des que le flux s'arrete
        new Timer(200, e -> { if (System.currentTimeMillis() - lastPlayMs > 400) closeSpeaker(); }).start();
        wavSw = new Shack.Switch(Tr.t("Enregistrer les WAV"), prefs.getBoolean("saveWav", true));
        decoders.saveWav = wavSw.isOn();
        wavSw.addActionListener(e -> { decoders.saveWav = wavSw.isOn(); prefs.putBoolean("saveWav", wavSw.isOn()); });
        muteAprsSw = new Shack.Switch(Tr.t("Couper le son des trames APRS"), prefs.getBoolean("muteAprs", true));
        muteAprsSw.addActionListener(e -> prefs.putBoolean("muteAprs", muteAprsSw.isOn()));
        muteAprsSw.setToolTipText(Tr.t("Les trames restent reçues et décodées ; seul le haut-parleur du PC est coupé pendant la trame"));
        webSw = new Shack.Switch(Tr.t("Serveur web (réseau local)"), prefs.getBoolean("webOn", false));
        webSw.setToolTipText(Tr.t("Toute l'application dans un navigateur du réseau local (PC, tablette, téléphone)"));
        webSw.addActionListener(e -> { prefs.putBoolean("webOn", webSw.isOn()); applyWeb(); });
        for (Shack.Switch s : new Shack.Switch[]{listenSw, muteAprsSw, wavSw, webSw}) {
            s.setAlignmentX(Component.LEFT_ALIGNMENT);
            s.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
            opts.add(s);
        }
        webInfo.setAlignmentX(Component.LEFT_ALIGNMENT);
        webInfo.setFont(Shack.mono(11.5f));
        webInfo.setForeground(Shack.CYAN);
        webInfo.setBorder(new EmptyBorder(2, 2, 6, 0));
        opts.add(webInfo);
        fwKey.setToolTipText(Tr.t("Autoriser les connexions du réseau local vers HTMod (Windows demande confirmation)"));
        fwKey.setAlignmentX(Component.LEFT_ALIGNMENT);
        fwKey.setPreferredSize(new Dimension(260, 36));
        fwKey.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        fwKey.setVisible(false);
        fwKey.addActionListener(e -> { fwKey.setEnabled(false); Firewall.add(bridgeExe, this::log, () -> SwingUtilities.invokeLater(() -> { fwKey.setEnabled(true); checkFirewall(); })); });
        opts.add(fwKey);
        // Messages POCSAG vers un groupe WhatsApp (pont gratuit wabridge.exe)
        Shack.Key waKey = new Shack.Key(Tr.t("MESSAGES POCSAG → WHATSAPP…")).font(Shack.bold(11.5f));
        waKey.setToolTipText(Tr.t("Envoyer chaque message POCSAG reçu vers un groupe WhatsApp"));
        waKey.setAlignmentX(Component.LEFT_ALIGNMENT);
        waKey.setPreferredSize(new Dimension(260, 36));
        waKey.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        waKey.addActionListener(e -> WhatsAppDialog.show(frame, whatsapp, this::refreshWhatsApp));
        opts.add(Box.createVerticalStrut(6));
        opts.add(waKey);
        waLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        waLbl.setFont(Shack.mono(11.5f));
        waLbl.setBorder(new EmptyBorder(4, 2, 4, 0));
        opts.add(waLbl);
        refreshWhatsApp();
        new Timer(5000, e -> refreshWhatsApp()).start();
        // Mises a jour (Releases GitHub)
        updateLbl.setAlignmentX(Component.LEFT_ALIGNMENT);
        updateLbl.setFont(Shack.mono(11.5f));
        updateLbl.setForeground(Shack.MUTED);
        updateLbl.setBorder(new EmptyBorder(8, 2, 4, 0));
        setUpdateStatus(Tr.t("Version ") + VERSION, Shack.MUTED);
        opts.add(updateLbl);
        updateKey.setAlignmentX(Component.LEFT_ALIGNMENT);
        updateKey.setPreferredSize(new Dimension(260, 36));
        updateKey.setMaximumSize(new Dimension(Integer.MAX_VALUE, 36));
        updateKey.addActionListener(e -> {
            Updater.Release r = availableUpdate;
            if (r != null) offerUpdate(r);
            else checkUpdate(true);
        });
        opts.add(updateKey);
        Shack.Switch autoUpd = new Shack.Switch(Tr.t("Vérifier les mises à jour au démarrage"), prefs.getBoolean("autoUpdate", true));
        autoUpd.addActionListener(e -> prefs.putBoolean("autoUpdate", autoUpd.isOn()));
        autoUpd.setAlignmentX(Component.LEFT_ALIGNMENT);
        autoUpd.setMaximumSize(new Dimension(Integer.MAX_VALUE, 34));
        opts.add(autoUpd);
        Timer autoCheck = new Timer(15_000, e -> { if (prefs.getBoolean("autoUpdate", true)) checkUpdate(false); });
        autoCheck.setDelay(24 * 3600_000); // apres la premiere verification (15 s), une fois par jour
        autoCheck.start();
        add(col, opts);

        // Compteurs
        col.add(left(Shack.section(Tr.t("Station"))));
        JPanel counts = new JPanel(new GridLayout(1, 3, 8, 0));
        counts.setOpaque(false);
        aprsCount = new Counter("APRS", Shack.CYAN);
        sondeCount = new Counter(Tr.t("SONDES"), Shack.GREEN);
        sarsatCount = new Counter("SARSAT", Shack.RED);
        counts.add(aprsCount); counts.add(sondeCount); counts.add(sarsatCount);
        fix(counts, 328, 78);
        add(col, counts);
        col.add(Box.createVerticalGlue());

        JScrollPane sp = Shack.scroll(col);
        sp.setOpaque(false);
        sp.getViewport().setOpaque(false);
        sp.setPreferredSize(new Dimension(372, 100));
        sp.setHorizontalScrollBarPolicy(JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        return sp;
    }

    private JComponent mainArea() {
        JPanel main = new JPanel(new BorderLayout());
        main.setOpaque(false);
        main.setBorder(new EmptyBorder(6, 6, 18, 20));

        // WrapFlow : replie les onglets sur plusieurs lignes visibles quand la fenetre retrecit
        JPanel tabBar = new JPanel(new Shack.WrapFlow(FlowLayout.LEFT, 0, 4));
        tabBar.setOpaque(false);
        tabBar.setBorder(new EmptyBorder(0, 0, 6, 0));
        views = new CardLayout();
        viewHost = new JPanel(views);
        viewHost.setOpaque(false);

        // Carte
        map = new MapPanel(new File(outDir, "tiles"));
        map.logSink = this::log;
        map.me = this::myPosition;
        info = new InfoCard();
        map.setOnSelect(m -> SwingUtilities.invokeLater(() -> info.show(m)));
        addView(tabBar, "CARTE", Shack.PIN, mapView());

        // APRS
        loadIgnore();
        JTable aprsTable = new JTable(aprsModel);
        Shack.styleTable(aprsTable, 0, 1, 3);
        aprsTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] aw = {96, 130, 110, 180, 560};
        for (int i = 0; i < aw.length; i++) aprsTable.getColumnModel().getColumn(i).setPreferredWidth(aw[i]);
        aprsTable.getColumnModel().getColumn(0).setMinWidth(90);
        aprsTable.setToolTipText(Tr.t("Double-clic : voir la station sur la carte"));
        aprsTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int r = aprsTable.getSelectedRow();
                if (r < 0) return;
                AprsRow row = aprsModel.get(aprsTable.convertRowIndexToModel(r));
                aprsTable.setToolTipText(row.tnc2);
                if (e.getClickCount() == 2 && row.hasPos) { selectTab("CARTE"); map.focus(row.mapKey); }
            }
        });
        aprsHeader = Shack.label(Tr.t("0 paquet"), Shack.mono(11f), Shack.MUTED);
        installIgnorePopup(aprsTable, v -> aprsModel.get(aprsTable.convertRowIndexToModel(v)).name);
        aprsTx = new AprsTxPanel(new AprsTxPanel.Host() {
            @Override public Radio radio() { return radio; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void sent(byte[] f) { onAx25(f, Tr.t("ÉMIS")); }
        });
        // Tuile « messages reçus » (comme le RT-950) : les messages APRS texte entendus.
        JTable aprsMsgTable = new JTable(aprsMsgModel);
        Shack.styleTable(aprsMsgTable, 0, 1, 2, 3);
        aprsMsgTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] mw = {96, 130, 130, 55, 480};
        for (int i = 0; i < mw.length; i++) aprsMsgTable.getColumnModel().getColumn(i).setPreferredWidth(mw[i]);
        aprsMsgHeader = Shack.label(Tr.t("0 message"), Shack.mono(11f), Shack.MUTED);
        installIgnorePopup(aprsMsgTable, v -> (String) aprsMsgModel.getValueAt(aprsMsgTable.convertRowIndexToModel(v), 1));
        JSplitPane aprsSplit = new JSplitPane(JSplitPane.VERTICAL_SPLIT,
                tableView(Tr.t("TRAFIC APRS"), aprsHeader, aprsTable),
                tableView(Tr.t("MESSAGES REÇUS"), aprsMsgHeader, aprsMsgTable));
        aprsSplit.setOpaque(false);
        aprsSplit.setBorder(null);
        aprsSplit.setDividerSize(10);
        aprsSplit.setResizeWeight(0.68);
        // Barre : gestion de la liste noire d'indicatifs (clic droit sur une ligne = ajout rapide).
        JPanel aprsBar = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        aprsBar.setOpaque(false);
        aprsBar.setBorder(new EmptyBorder(0, 2, 8, 0));
        Shack.Key ignoreKey = new Shack.Key(Tr.t("INDICATIFS IGNORÉS…")).font(Shack.bold(11.5f));
        ignoreKey.setPreferredSize(new Dimension(190, 32));
        ignoreKey.setToolTipText(Tr.t("Indicatifs à ne plus décoder ni afficher (clic droit sur une ligne pour en ajouter un)"));
        ignoreKey.addActionListener(e -> editIgnoreList());
        aprsBar.add(ignoreKey);
        aprsIgnoreLbl = Shack.label("", Shack.mono(11f), Shack.MUTED);
        aprsBar.add(aprsIgnoreLbl);
        aprsIgnoreLbl.setText(aprsIgnore.isEmpty() ? Tr.t("aucun indicatif ignoré") : aprsIgnore.size() + Tr.t(" ignoré(s)"));
        JPanel aprsView = new JPanel(new BorderLayout(14, 0));
        aprsView.setOpaque(false);
        aprsView.add(aprsBar, BorderLayout.NORTH);
        aprsView.add(aprsSplit, BorderLayout.CENTER);
        aprsView.add(aprsTx, BorderLayout.EAST);
        addView(tabBar, "APRS", Shack.LIST, aprsView);

        // Decodages SARSAT / sondes
        JTable detTable = new JTable(detections);
        Shack.styleTable(detTable, 0, 2, 3, 4);
        detTable.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        int[] dw = {150, 90, 170, 90, 90, 520};
        for (int i = 0; i < dw.length; i++) detTable.getColumnModel().getColumn(i).setPreferredWidth(dw[i]);
        detTable.setToolTipText(Tr.t("Double-clic : voir la position sur la carte"));
        detTable.addMouseListener(new MouseAdapter() {
            @Override public void mouseClicked(MouseEvent e) {
                int r = detTable.getSelectedRow();
                if (e.getClickCount() == 2 && r >= 0) {
                    Decoders.Detection d = detections.get(detTable.convertRowIndexToModel(r));
                    if (d.hasPos) { selectTab("CARTE"); map.focus(mapKey(d)); }
                }
            }
        });
        addView(tabBar, "DÉCODAGES", Shack.TARGET, tableView(Tr.t("SARSAT & RADIOSONDES"), Shack.label("", Shack.mono(11f), Shack.MUTED), detTable));
        addView(tabBar, "MÉTÉO 433", Shack.THERMO, meteo433);

        // Spectre audio : calcule en coulisse pour le mini-spectre de la carte RADIO
        waterfall = new WaterfallPanel();
        waterfall.onColumn = spectrum::push;

        // Bandscope : balayage du poste autour de la frequence du canal
        bandscope = new Bandscope(new Bandscope.Host() {
            @Override public Radio radio() { return radio; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void sweeping(boolean on) {
                sweeping = on;
                SwingUtilities.invokeLater(App.this::updateMode);
            }
        });
        addView(tabBar, "BANDSCOPE", Shack.BARS, bandscope);

        // POCSAG (reception permanente + emission) et VFO (double veille, changement de frequence)
        transmitter = new Transmitter(radio);
        pocsag = new PocsagPanel(new PocsagPanel.Host() {
            @Override public Radio radio() { return radio; }
            @Override public Transmitter transmitter() { return transmitter; }
            @Override public boolean sweeping() { return sweeping; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void notify(String title, String text) {
                if (tray != null) SwingUtilities.invokeLater(() -> tray.displayMessage(title, text, TrayIcon.MessageType.INFO));
            }
            @Override public void csv(String type, String id, String details) { decoders.logExternal(type, id, details); }
            @Override public void saveWav(String prefix, short[] pcm, int n) { decoders.saveWavExternal(prefix, pcm, n); }
            @Override public void forward(Pocsag.Message m, String type, String body, String time) {
                whatsapp.pocsag(m, type, body, time);
                if (net != null) net.insertPocsag(radioLabel(), System.currentTimeMillis(),
                        String.valueOf(m.address), "F" + m.function, m.baud + " bd" + (m.afsk ? " AFSK" : ""), type, body);
            }
        });
        addView(tabBar, "POCSAG", Shack.PAGER, pocsag);
        sstv = new SstvPanel(new SstvPanel.Host() {
            @Override public Radio radio() { return radio; }
            @Override public Transmitter transmitter() { return transmitter; }
            @Override public boolean sweeping() { return sweeping; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void notify(String title, String text) {
                if (tray != null) SwingUtilities.invokeLater(() -> tray.displayMessage(title, text, TrayIcon.MessageType.INFO));
            }
            @Override public void csv(String type, String id, String details) { decoders.logExternal(type, id, details); }
            @Override public void image(String mode, java.awt.image.BufferedImage img, boolean complete) {
                if (net != null) net.insertSstv(radioLabel(), System.currentTimeMillis(), mode, null,
                        pngBytes(img), img.getWidth(), img.getHeight(), complete);
            }
        }, outDir);
        addView(tabBar, "SSTV", Shack.PICTURE, sstv);
        vfo = new VfoPanel(new VfoPanel.Host() {
            @Override public Radio radio() { return radio; }
            @Override public Transmitter transmitter() { return transmitter; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void stopSweep() {
                bandscope.cancelForManualTune();
                SwingUtilities.invokeLater(bandscope::refreshCenter);
            }
        });
        addView(tabBar, "VFO", Shack.AB, vfo);

        // Satellites : carte de suivi (serveur Benshi + SatNOGS + CelesTrak + perso), filtre SSTV, Doppler
        sats = new SatPanel(new SatPanel.Host() {
            @Override public Radio radio() { return radio; }
            @Override public void log(String s) { App.this.log(s); }
            @Override public void stopSweep() { bandscope.cancelForManualTune(); }
        }, outDir);
        addView(tabBar, "SATELLITES", Shack.GLOBE, sats);

        // Journal
        logArea = new JTextArea();
        logArea.setEditable(false);
        logArea.setFont(Shack.mono(12.5f));
        logArea.setBackground(Shack.WELL);
        logArea.setForeground(Shack.TEXT2);
        logArea.setBorder(new EmptyBorder(10, 12, 10, 12));
        Shack.Well logWell = new Shack.Well(14);
        logWell.setLayout(new BorderLayout());
        logWell.setBorder(new EmptyBorder(2, 2, 2, 2));
        logWell.add(Shack.scroll(logArea));
        // Ligne de commande (version réseau) : « forcewrite » réécrit dans la base les décodages déjà reçus.
        JPanel journal = new JPanel(new BorderLayout(0, 8));
        journal.setOpaque(false);
        journal.add(logWell, BorderLayout.CENTER);
        JPanel cmdBar = new JPanel(new BorderLayout(6, 0));
        cmdBar.setOpaque(false);
        cmdBar.add(Shack.label(">", Shack.monoBold(15f), Shack.CYAN), BorderLayout.WEST);
        JTextField cmdField = Shack.field("", 48);
        cmdField.setToolTipText(Tr.t("Commandes : forcewrite (écrire dans la base ce qui est déjà reçu), help"));
        cmdField.addActionListener(e -> { String c = cmdField.getText().trim(); cmdField.setText(""); runCommand(c); });
        cmdBar.add(cmdField, BorderLayout.CENTER);
        journal.add(cmdBar, BorderLayout.SOUTH);
        addView(tabBar, "JOURNAL", Shack.WAVE, journal);
        addView(tabBar, "RÉSEAU", Shack.GLOBE, new NetPanel(net, frame, outDir));

        // RD-55 Pro / RT-950 Pro (firmware Sarsat) : ses propres catégories, montrées seules
        // quand ce poste est choisi dans la carte RADIO (miroir de son appli Android)
        rt950Panel = new Rt950Panel(rt950, map, new Rt950Panel.Host() {
            @Override public void log(String s) { App.this.log(s); }
            @Override public void linkChanged(boolean connected, String chipText) {
                if (connMode != 2) return;
                linkChip.set(chipText, connected ? linkColor : Shack.MUTED, connected ? Shack.TEXT2 : Shack.MUTED);
                statusLbl.setText(connected ? Tr.t("Connecté au poste") : chipText);
                connectKey.setText(rt950.isRunning() ? Tr.t("DÉCONNECTER") : Tr.t("SE CONNECTER"));
            }
            @Override public void aprsStation(String src, double lat, double lon, char symT, char symC, String sub, String via) {
                logRt950Station(src, lat, lon, symT, symC, sub, via);
                if (net != null) net.insertAprs("RT-950", System.currentTimeMillis(), src, null, Tr.t("Station"),
                        lat, lon, "" + symT + symC, sub, via);
            }
            @Override public void pocsag(String ric, String func, String baud, String type, String message) {
                if (net != null) net.insertPocsag("RT-950", System.currentTimeMillis(), ric, func, baud, type, message);
            }
            @Override public void sstvImage(String mode, java.awt.image.BufferedImage img) {
                if (net != null) net.insertSstv("RT-950", System.currentTimeMillis(), mode, null,
                        pngBytes(img), img.getWidth(), img.getHeight(), true);
            }
            @Override public java.util.List<SatCatalog.Sat> satellites() {
                return sats != null ? sats.catalogSats() : new java.util.ArrayList<>();
            }
            @Override public String refreshSatellites() {
                return sats != null ? sats.refreshCatalog() : "";
            }
        });
        rt950.setListener(rt950Panel);
        addView(tabBar, "950ETAT", Tr.t("ÉTAT"), Shack.WAVE, rt950Panel.view("ETAT"));
        addView(tabBar, "950ECRAN", Tr.t("ÉCRAN"), Shack.AB, rt950Panel.view("ECRAN"));
        addView(tabBar, "950DEC", Tr.t("DÉCODEURS"), Shack.TARGET, rt950Panel.view("DEC"));
        addView(tabBar, "950APRS", "APRS", Shack.LIST, rt950Panel.view("APRS"));
        addView(tabBar, "950POCSAG", "POCSAG", Shack.PAGER, rt950Panel.view("POCSAG"));
        addView(tabBar, "950SSTV", "SSTV", Shack.PICTURE, rt950Panel.view("SSTV"));
        addView(tabBar, "950PHOTO", Tr.t("PHOTO"), Shack.PICTURE, rt950Panel.view("PHOTO"));
        addView(tabBar, "950CANAUX", Tr.t("CANAUX"), Shack.BARS, rt950Panel.view("CANAUX"));
        addView(tabBar, "950HF", "HF", Shack.WAVE, rt950Panel.view("HF"));
        addView(tabBar, "950SAT", Tr.t("SAT"), Shack.GLOBE, rt950Panel.view("SAT"));

        main.add(tabBar, BorderLayout.NORTH);
        main.add(viewHost, BorderLayout.CENTER);
        showRt950Tabs(connMode == 2);
        return main;
    }

    private void addView(JPanel tabBar, String name, Shack.Icon icon, JComponent view) {
        addView(tabBar, name, Tr.t(name), icon, view);
    }

    private void addView(JPanel tabBar, String name, String label, Shack.Icon icon, JComponent view) {
        Shack.Key k = new Shack.Key(label).icon(icon, Shack.TEXT2).font(Shack.tracked(Shack.bold(11f), 0.04f));
        k.setPreferredSize(new Dimension(k.getPreferredSize().width - 4, 40));
        k.addActionListener(e -> selectTab(name));
        tabs.put(name, k);
        tabBar.add(k);
        Component strut = Box.createHorizontalStrut(5);
        tabBar.add(strut);
        tabStruts.put(name, strut);
        viewHost.add(view, name);
    }

    private void selectTab(String name) {
        if (!tabs.containsKey(name)) name = connMode == 2 ? "950ETAT" : "CARTE";
        for (Map.Entry<String, Shack.Key> e : tabs.entrySet()) e.getValue().setSelected(e.getKey().equals(name));
        views.show(viewHost, name);
        prefs.put("tab", name);
        // l'écran et l'image SSTV du RT-950 ne sont tirés que quand leur vue est visible
        if (rt950Panel != null) rt950Panel.viewShown(name.startsWith("950") ? name.substring(3) : "");
    }

    private JComponent mapView() {
        Shack.Well well = new Shack.Well(14);
        well.setLayout(new BorderLayout());
        well.setBorder(new EmptyBorder(1, 1, 1, 1));
        // Barre de recherche d'indicatif (haut gauche) : isole toutes les SSID d'un indicatif (F4DVK -> -2, -3, -4…)
        JTextField callSearch = new JTextField();
        callSearch.setFont(Shack.mono(13f));
        callSearch.setBackground(Shack.WELL);
        callSearch.setForeground(Shack.TEXT);
        callSearch.setCaretColor(Shack.TEXT);
        callSearch.setBorder(new EmptyBorder(3, 4, 3, 4));
        callSearch.setToolTipText(Tr.t("Isoler un indicatif : tape F4DVK pour n'afficher que F4DVK, F4DVK-2, -3, -4… (vide = tout)"));
        callSearch.getDocument().addDocumentListener(new javax.swing.event.DocumentListener() {
            private void upd() { map.setCallFilter(callSearch.getText()); }
            @Override public void insertUpdate(javax.swing.event.DocumentEvent e) { upd(); }
            @Override public void removeUpdate(javax.swing.event.DocumentEvent e) { upd(); }
            @Override public void changedUpdate(javax.swing.event.DocumentEvent e) { upd(); }
        });
        Shack.Key searchClear = new Shack.Key("×").font(Shack.bold(15f));
        searchClear.setPreferredSize(new Dimension(26, 26));
        searchClear.setToolTipText(Tr.t("Effacer le filtre"));
        searchClear.addActionListener(e -> callSearch.setText(""));
        JPanel searchBox = new JPanel(new BorderLayout(4, 0));
        searchBox.setBackground(Shack.CARD_BOT);
        searchBox.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Shack.EDGE, 1), new EmptyBorder(3, 8, 3, 4)));
        searchBox.add(Shack.label("INDICATIF", Shack.tracked(Shack.mono(10f), 0.12f), Shack.MUTED), BorderLayout.WEST);
        searchBox.add(callSearch, BorderLayout.CENTER);
        searchBox.add(searchClear, BorderLayout.EAST);

        JLayeredPane layers = new JLayeredPane() {
            @Override public void doLayout() {
                int w = getWidth(), h = getHeight();
                map.setBounds(0, 0, w, h);
                int x = w - 12;
                for (Component c : getComponentsInLayer(JLayeredPane.PALETTE_LAYER)) {
                    Dimension d = c.getPreferredSize();
                    x -= d.width;
                    c.setBounds(x, 12, d.width, d.height);
                    x -= 8;
                }
                searchBox.setBounds(12, 12, Math.min(230, Math.max(140, w - 24)), 32);
                Dimension d = info.getPreferredSize();
                info.setBounds(12, h - d.height - 34, Math.min(d.width, w - 24), d.height);
            }
        };
        layers.add(map, JLayeredPane.DEFAULT_LAYER);
        Shack.Key plus = smallKey("+", Tr.t("Zoom avant"));
        plus.addActionListener(e -> map.zoomIn());
        Shack.Key minus = smallKey("−", Tr.t("Zoom arrière"));
        minus.addActionListener(e -> map.zoomOut());
        Shack.Key fit = smallKey("", Tr.t("Cadrer toutes les positions")).icon(Shack.TARGET, Shack.TEXT2);
        fit.addActionListener(e -> map.fitAll());
        Shack.Key night = smallKey(Tr.t("NUIT"), Tr.t("Carte en couleurs inversées (mode nuit)"));
        night.setPreferredSize(new Dimension(70, 42));
        night.setSelected(map.isNight());
        night.addActionListener(e -> { map.setNight(!map.isNight()); night.setSelected(map.isNight()); });
        Shack.Key topo = smallKey("TOPO", Tr.t("Fond OpenTopoMap (relief)"));
        topo.setPreferredSize(new Dimension(70, 42));
        topo.setSelected(map.isTopo());
        topo.addActionListener(e -> { map.setTopo(!map.isTopo()); topo.setSelected(map.isTopo()); });
        WindLayer wind = new WindLayer(map, this::log);
        map.setUnderlay(wind);
        Shack.Key windKey = smallKey(Tr.t("VENT"), Tr.t("Vent animé (Open-Meteo, 10 m)"));
        windKey.setPreferredSize(new Dimension(70, 42));
        windKey.addActionListener(e -> {
            wind.setOn(!wind.isOn());
            windKey.setSelected(wind.isOn());
            prefs.putBoolean("mapWind", wind.isOn());
        });
        if (prefs.getBoolean("mapWind", false)) { wind.setOn(true); windKey.setSelected(true); }
        CoverageLayer cov = new CoverageLayer(map);
        map.setCoverage(cov);
        Shack.Key covKey = smallKey(Tr.t("COUV"), Tr.t("Couverture APRS (enveloppe des stations les plus éloignées)"));
        covKey.setPreferredSize(new Dimension(70, 42));
        covKey.addActionListener(e -> {
            cov.setOn(!cov.isOn());
            covKey.setSelected(cov.isOn());
            prefs.putBoolean("mapCoverage", cov.isOn());
        });
        if (prefs.getBoolean("mapCoverage", false)) { cov.setOn(true); covKey.setSelected(true); }
        // stations FT8 entendues par le RT-950 (epingles violettes), case a cote de COUV
        Shack.Key ft8Key = smallKey(Tr.t("FT8"), Tr.t("Stations FT8 entendues par le poste RT-950 (carré locator → carte)"));
        ft8Key.setPreferredSize(new Dimension(70, 42));
        ft8Key.addActionListener(e -> {
            map.setFt8Shown(!map.ft8Shown());
            ft8Key.setSelected(map.ft8Shown());
            prefs.putBoolean("mapFt8", map.ft8Shown());
        });
        if (prefs.getBoolean("mapFt8", false)) { map.setFt8Shown(true); ft8Key.setSelected(true); }
        // filtres a cocher par radio : points et couverture du RT-660, du RT-950, ou des deux
        Shack.Key k660 = smallKey("RT-660", Tr.t("Afficher les points entendus par le RT-660 (Benshi) et les décodeurs du PC"));
        Shack.Key k950 = smallKey("RT-950", Tr.t("Afficher les points entendus par le poste RT-950 Pro (épingles ambre)"));
        k660.setPreferredSize(new Dimension(84, 42));
        k950.setPreferredSize(new Dimension(84, 42));
        k660.setSelected(prefs.getBoolean("mapSrc660", true));
        k950.setSelected(prefs.getBoolean("mapSrc950", true));
        map.setSourceShown(0, k660.isSelected());
        map.setSourceShown(1, k950.isSelected());
        k660.addActionListener(e -> {
            k660.setSelected(!k660.isSelected());
            map.setSourceShown(0, k660.isSelected());
            prefs.putBoolean("mapSrc660", k660.isSelected());
        });
        k950.addActionListener(e -> {
            k950.setSelected(!k950.isSelected());
            map.setSourceShown(1, k950.isSelected());
            prefs.putBoolean("mapSrc950", k950.isSelected());
        });
        // de droite a gauche
        for (Shack.Key k : new Shack.Key[]{plus, minus, fit, night, topo, windKey, covKey, ft8Key, k950, k660}) layers.add(k, JLayeredPane.PALETTE_LAYER);
        layers.add(searchBox, JLayeredPane.MODAL_LAYER);
        layers.add(info, JLayeredPane.MODAL_LAYER);
        well.add(layers);
        return well;
    }

    private Shack.Key smallKey(String t, String tip) {
        Shack.Key k = new Shack.Key(t).font(Shack.bold(15f));
        k.setToolTipText(tip);
        k.setPreferredSize(new Dimension(44, 42));
        return k;
    }

    private JComponent tableView(String title, JLabel right, JTable table) {
        Shack.Card card = new Shack.Card(16);
        card.setLayout(new BorderLayout());
        card.setBorder(new EmptyBorder(12, 2, 6, 2));
        JPanel head = row();
        head.setBorder(new EmptyBorder(0, 14, 10, 16));
        head.add(Shack.label(title, Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED), BorderLayout.WEST);
        head.add(right, BorderLayout.EAST);
        card.add(head, BorderLayout.NORTH);
        card.add(Shack.scroll(table), BorderLayout.CENTER);
        return card;
    }

    private static JPanel row() {
        JPanel p = new JPanel(new BorderLayout());
        p.setOpaque(false);
        p.setAlignmentX(Component.LEFT_ALIGNMENT);
        return p;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static void add(JPanel col, JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        col.add(c);
    }

    private static void fix(JComponent c, int w, int h) {
        Dimension d = new Dimension(w, h);
        c.setPreferredSize(d);
        c.setMinimumSize(d);
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, h));
    }

    // ------------------------------------------------------------------ Menus

    private JPopupMenu settingsMenu() {
        JPopupMenu m = new JPopupMenu();
        m.add(item(Tr.t("Décoder un WAV SARSAT…"), () -> decodeWav(Decoders.MODE_SARSAT)));
        m.add(item(Tr.t("Décoder un WAV radiosonde…"), () -> decodeWav(Decoders.MODE_SONDE)));
        m.add(item(Tr.t("Décoder un WAV sonde météo 433…"), () -> decodeWav(Decoders.MODE_METEO433)));
        m.add(item(Tr.t("Décoder un WAV APRS…"), () -> decodeWav(-1)));
        m.add(item(Tr.t("Décoder un WAV POCSAG…"), () -> decodeWav(-2)));
        m.addSeparator();
        m.add(item(Tr.t("Ouvrir le dossier des résultats"), () -> {
            try {
                outDir.mkdirs();
                Desktop.getDesktop().open(outDir);
            } catch (Exception ex) {
                log(Tr.t("Ouverture du dossier impossible : ") + ex.getMessage());
            }
        }));
        m.add(item(Tr.t("Effacer la carte et les tableaux"), () -> {
            map.clear();
            aprsModel.clear();
            detections.clear();
            meteo433.clear();
            refreshCounters();
        }));
        JCheckBoxMenuItem tnc = new JCheckBoxMenuItem(Tr.t("APRS : démodulateur logiciel en plus du TNC"), prefs.getBoolean("swAprs", true));
        tnc.addActionListener(e -> prefs.putBoolean("swAprs", tnc.isSelected()));
        m.add(tnc);
        m.addSeparator();
        m.add(item(Tr.t("Mise à jour du firmware du poste…"), () -> FirmwareDialog.show(frame, radio, prefs, this::log)));
        m.addSeparator();
        m.add(item(Tr.t("Mode d'emploi"), this::help));
        m.add(item(Tr.t("Quitter"), this::quit));
        return m;
    }

    private JPopupMenu languageMenu() {
        JPopupMenu m = new JPopupMenu();
        for (String[] l : Tr.LANGS) {
            JMenuItem i = item(l[1], () -> changeLanguage(l[0]));
            i.setIcon(Flags.menuIcon(l[0]));
            if (l[0].equals(Tr.lang())) i.setForeground(Shack.AMBER);
            m.add(i);
        }
        return m;
    }

    private void changeLanguage(String code) {
        if (code.equals(Tr.lang())) return;
        if (Updater.installedExe() != null && JOptionPane.showConfirmDialog(frame, Tr.t("HTMod va redémarrer pour appliquer la langue (la liaison avec le poste sera rouverte).\nContinuer ?"),
                "HTMod", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE) != JOptionPane.OK_OPTION) return;
        String msg = applyLanguage(code);
        if (msg != null) JOptionPane.showMessageDialog(frame, msg, "HTMod", JOptionPane.INFORMATION_MESSAGE);
    }

    /** Enregistre la langue et relance HTMod (la table des textes est lue au demarrage) ; renvoie un message, ou null si la relance est lancee. */
    private String applyLanguage(String code) {
        if (!Tr.known(code)) return Tr.t("Langue inconnue.");
        if (code.equals(Tr.lang())) return null;
        if (transmitter != null && transmitter.isBusy()) return Tr.t("Une émission est en cours : réessayez une fois terminée.");
        Tr.save(code);
        File exe = Updater.installedExe();
        if (exe == null) return Tr.t("La langue sera appliquée au prochain démarrage de HTMod.");
        prefs.putBoolean("reconnect", connMode == 0 && (radio.isRunning() || reconnectTimer != null));
        log(Tr.t("HTMod redémarre…"));
        new Thread(() -> {
            try {
                Updater.relaunch(exe);
                SwingUtilities.invokeLater(this::quit);
            } catch (Exception ex) {
                log(Tr.t("Redémarrage impossible : relancez HTMod pour appliquer la langue."));
                prefs.remove("reconnect");
            }
        }, "htmod-relance").start();
        return null;
    }

    private static JMenuItem item(String text, Runnable r) {
        JMenuItem i = new JMenuItem(text);
        i.setBorder(new EmptyBorder(7, 10, 7, 18));
        i.addActionListener(e -> r.run());
        return i;
    }

    private JPopupMenu devicesMenu() {
        JPopupMenu m = new JPopupMenu();
        if (devices.isEmpty()) {
            JMenuItem none = new JMenuItem(Tr.t("Aucun appareil appairé dans Windows"));
            none.setEnabled(false);
            m.add(none);
        }
        for (Radio.Device d : devices) {
            JMenuItem i = item(d.name + "   " + d.mac, () -> selectDevice(d));
            if (device != null && d.mac.equals(device.mac)) i.setForeground(Shack.AMBER);
            m.add(i);
        }
        m.addSeparator();
        m.add(item(Tr.t("Rechercher et appairer un poste…"), this::scanAndPair));
        m.add(item(Tr.t("Actualiser la liste"), () -> refreshDevices(true)));
        m.add(item(Tr.t("Ouvrir les paramètres Bluetooth de Windows"), () -> {
            try { Desktop.getDesktop().browse(new URI("ms-settings:bluetooth")); } catch (Exception ignore) {}
        }));
        return m;
    }

    /** Recherche les postes Bluetooth a proximite, puis propose d'appairer un poste non encore appaire. */
    private void scanAndPair() {
        log(Tr.t("Recherche de postes Bluetooth à proximité… (~10 s ; allumez le poste et mettez-le en mode appairage)"));
        new Thread(() -> {
            final List<Radio.Device> found;
            try {
                found = Radio.scanDevices(bridgeExe);
            } catch (Exception e) {
                log(Tr.t("Recherche Bluetooth impossible : ") + e.getMessage());
                return;
            }
            List<Radio.Device> fresh = new ArrayList<>();
            for (Radio.Device d : found) if (!d.paired) fresh.add(d);
            SwingUtilities.invokeLater(() -> {
                if (fresh.isEmpty()) {
                    String msg = found.isEmpty()
                            ? Tr.t("Aucun appareil Bluetooth détecté. Vérifiez que le Bluetooth est activé et que le poste est en mode appairage.")
                            : Tr.t("Aucun nouveau poste : tous les appareils détectés sont déjà appairés.");
                    log(msg);
                    JOptionPane.showMessageDialog(frame, msg, Tr.t("Appairage Bluetooth"), JOptionPane.INFORMATION_MESSAGE);
                    return;
                }
                Radio.Device[] arr = fresh.toArray(new Radio.Device[0]);
                Radio.Device choice = (Radio.Device) JOptionPane.showInputDialog(frame,
                        Tr.t("Postes détectés à proximité. Choisissez celui à appairer :"),
                        Tr.t("Appairage Bluetooth"), JOptionPane.QUESTION_MESSAGE, null, arr, arr[0]);
                if (choice != null) pairSelected(choice);
            });
        }, "htmod-scan").start();
    }

    private void pairSelected(Radio.Device d) {
        log(Tr.t("Appairage de ") + d.name + " (" + d.mac + ")…");
        new Thread(() -> {
            final String res;
            try {
                res = Radio.pairDevice(bridgeExe, d.mac);
            } catch (Exception e) {
                log(Tr.t("Appairage impossible : ") + e.getMessage());
                return;
            }
            SwingUtilities.invokeLater(() -> {
                if (res.startsWith("OK")) {
                    log(Tr.t("Poste appairé : ") + d.name);
                    prefs.put("mac", d.mac);
                    refreshDevices(true);
                    selectDevice(d);
                } else {
                    log(Tr.t("Échec de l'appairage : ") + res);
                    JOptionPane.showMessageDialog(frame,
                            Tr.t("Échec de l'appairage de ") + d.name + " : " + res
                                    + Tr.t("\n\nVérifiez que le poste est allumé et en mode appairage, puis réessayez."),
                            Tr.t("Appairage Bluetooth"), JOptionPane.WARNING_MESSAGE);
                }
            });
        }, "htmod-pair").start();
    }

    private void help() {
        JOptionPane.showMessageDialog(frame,
                Tr.t("1. Appairez le poste (une seule fois) : Poste › Rechercher et appairer un poste, ou Paramètres Windows > Bluetooth.\n")
                        + Tr.t("2. Coupez le Bluetooth du téléphone : le poste n'accepte qu'une connexion.\n")
                        + Tr.t("3. Choisissez le poste (Poste ›) et cliquez sur SE CONNECTER.\n")
                        + Tr.t("   RT-660 : commandes en BLE et audio en Bluetooth classique, comme Radtel Tools.\n")
                        + Tr.t("4. SARSAT / radiosondes : canal nommé SARSAT ou Radiosonde, ou mode forcé.\n")
                        + Tr.t("   APRS : toujours actif (TNC du poste + démodulateur logiciel).\n")
                        + Tr.t("5. BANDSCOPE : le poste balaie ±100 kHz à ±1 MHz autour du canal (S-mètre à chaque pas,\n")
                        + Tr.t("   rien n'est écrit en mémoire). Double-clic pour écouter une fréquence. Pendant le\n")
                        + Tr.t("   balayage, le poste n'écoute plus le canal : SARSAT et sondes sont en pause.\n")
                        + Tr.t("6. POCSAG : décodage permanent ; émission (radioamateurs, bandes 2 m / 70 cm) depuis l'onglet.\n")
                        + Tr.t("7. VFO : double veille (écoute des 2 VFO) et accord sur une fréquence libre.\n\n")
                        + Tr.t("Carte : glisser pour déplacer, molette pour zoomer, clic sur une épingle.\n")
                        + Tr.t("Résultats (CSV, WAV, journal APRS, tuiles) : ") + outDir.getAbsolutePath(),
                "HTMod " + VERSION, JOptionPane.INFORMATION_MESSAGE);
    }

    // ------------------------------------------------------------------ Actions

    private void setForced(int mode) {
        decoders.forcedMode = mode;
        prefs.putInt("forcedMode", mode);
        updateMode();
    }

    private void updateMode() {
        int f = decoders.forcedMode;
        autoKey.setSelected(f == Decoders.MODE_NONE);
        sarsatKey.setSelected(f == Decoders.MODE_SARSAT);
        sondeKey.setSelected(f == Decoders.MODE_SONDE);
        int m = decoders.effectiveMode(channelName);
        meteo433.setActive(m == Decoders.MODE_METEO433 && !sweeping,
                f != Decoders.MODE_NONE && Decoders.modeFor(channelName) == Decoders.MODE_METEO433);
        if (sweeping) modeChip.set(Tr.t("BALAYAGE BANDSCOPE · DÉCODAGES EN PAUSE"), Shack.AMBER, Shack.TEXT);
        else if (m == Decoders.MODE_NONE) modeChip.set(Tr.t("APRS SEUL · SARSAT/SONDES EN ATTENTE"), Shack.CYAN, Shack.TEXT2);
        else if (m == Decoders.MODE_SARSAT) modeChip.set(Tr.t("DÉCODAGE SARSAT") + (f != 0 ? Tr.t(" (FORCÉ)") : ""), Shack.RED, Shack.TEXT);
        else if (m == Decoders.MODE_METEO433) modeChip.set(Tr.t("DÉCODAGE SONDES MÉTÉO 433 MHz"), Shack.AMBER, Shack.TEXT);
        else modeChip.set(Tr.t("DÉCODAGE RADIOSONDE") + (f != 0 ? Tr.t(" (FORCÉ)") : ""), Shack.GREEN, Shack.TEXT);
    }

    private void updateLink(boolean on, String text) {
        linkChip.set(text, on ? linkColor : Shack.MUTED, on ? Shack.TEXT2 : Shack.MUTED);
        connectKey.setText(on || reconnectTimer != null || radio.isRunning() ? Tr.t("DÉCONNECTER") : Tr.t("SE CONNECTER"));
    }

    private void selectDevice(Radio.Device d) {
        device = d;
        prefs.put("mac", d.mac);
        if (connMode == 0) modelLbl.setText(d.name);    // les autres modes gardent leur titre
        deviceLbl.setText(d.mac + "  ›");
    }

    private void refreshDevices(boolean verbose) {
        new Thread(() -> {
            try {
                List<Radio.Device> list = Radio.pairedDevices(bridgeExe);
                SwingUtilities.invokeLater(() -> {
                    devices = list;
                    String last = prefs.get("mac", "");
                    Radio.Device sel = null;
                    for (Radio.Device d : list) {
                        if (d.mac.equals(last)) sel = d;
                        else if (sel == null && looksLikeRadio(d.name)) sel = d;
                    }
                    if (sel != null) selectDevice(sel);
                    if (prefs.getBoolean("reconnect", false)) { // relance pour changer de langue : on rouvre la liaison
                        prefs.remove("reconnect");
                        if (connMode == 0 && device != null && !radio.isRunning()) toggleConnect();
                    }
                    if (list.isEmpty()) log(Tr.t("Aucun appareil Bluetooth appairé : appairez le poste dans les paramètres Windows."));
                    else if (verbose) log(list.size() + Tr.t(" appareil(s) Bluetooth appairé(s)"));
                });
            } catch (Exception e) {
                log(Tr.t("Liste Bluetooth impossible : ") + e.getMessage());
            }
        }, "htmod-list").start();
    }

    private static boolean looksLikeRadio(String n) {
        String s = n.toUpperCase(Locale.ROOT);
        return s.contains("UV-PRO") || s.contains("UV-50") || s.contains("VR-N") || s.contains("GA-5") || s.contains("RT-660")
                || s.contains("DB50");
    }

    // ------------------------------------------------------------------ Profils de connexion

    /** Profil de connexion : un poste enregistre. type : 0 = Benshi (Bluetooth), 1 = TNC KISS (port COM), 2 = RT-950 / RD-55.
     *  target = adresse MAC (Benshi/RT-950) ou nom de port COM (TNC KISS). use = alimente la carte/APRS/POCSAG en arriere-plan. */
    private static final class Profile {
        final String name, target;
        final int color;   // RGB
        final int type;    // 0 = Benshi, 1 = TNC KISS (port COM), 2 = RT-950 / RD-55
        boolean use = true;
        Profile(String name, String target, int color, int type, boolean use) {
            this.name = name; this.target = target; this.color = color; this.type = type; this.use = use;
        }
    }

    private void loadProfiles() {
        profiles.clear();
        for (String line : prefs.get("profiles", "").split("\n")) {
            if (line.isEmpty()) continue;
            String[] f = line.split("\t", -1);
            if (f.length >= 4) try {
                boolean use = f.length < 5 || !"0".equals(f[4]);
                profiles.add(new Profile(f[0], f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]), use));
            } catch (NumberFormatException ignore) {}
        }
    }

    private void saveProfiles() {
        StringBuilder sb = new StringBuilder();
        for (Profile p : profiles) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(p.name.replace('\t', ' ').replace('\n', ' ')).append('\t').append(p.target)
              .append('\t').append(p.color).append('\t').append(p.type).append('\t').append(p.use ? 1 : 0);
        }
        prefs.put("profiles", sb.toString());
    }

    private static String typeLabel(int type) {
        return type == 1 ? Tr.t("TNC KISS (port COM)") : type == 2 ? "RT-950 / RD-55" : "Benshi (Bluetooth)";
    }

    /** (Re)construit la rangee de pastilles : bouton « Nouveau » + une pastille par profil (état connecté / affiché). */
    private void rebuildProfilesRow() {
        profilesRow.removeAll();
        Shack.Key add = new Shack.Key(Tr.t("+ NOUVEAU")).radius(10).font(Shack.bold(11f));
        add.setPreferredSize(new Dimension(108, 30));
        add.setToolTipText(Tr.t("Enregistrer un poste comme profil, puis clic droit : Se connecter / Basculer / Utiliser"));
        add.addActionListener(e -> newProfileDialog());
        profilesRow.add(add);
        for (Profile p : profiles) {
            Color c = new Color(p.color);
            boolean connected = connectedByType.get(p.type) == p; // profil actif sur sa liaison
            boolean shown = p == shownProfile;
            String label = (connected ? "● " : "○ ") + p.name;
            Shack.Key chip = new Shack.Key(label).radius(10).font(Shack.bold(11f)).selectedColor(c);
            chip.setSelected(connected || shown);
            chip.setPreferredSize(new Dimension(Math.max(74, label.length() * 8 + 26), 30));
            chip.setToolTipText(typeLabel(p.type) + (p.target.isEmpty() ? "" : " · " + p.target)
                    + (connected ? Tr.t(" · connecté") : "") + (p.use ? Tr.t(" · utilisé") : Tr.t(" · non utilisé"))
                    + Tr.t("  (clic = afficher · clic droit = menu)"));
            chip.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (SwingUtilities.isRightMouseButton(e)) profileMenu(p, chip, e.getX(), e.getY());
                    else basculer(p);
                }
            });
            profilesRow.add(chip);
        }
        profilesRow.revalidate();
        profilesRow.repaint();
    }

    /** Menu clic droit d'un profil : Se connecter / Déconnecter, Basculer, Utiliser oui/non, Supprimer. */
    private void profileMenu(Profile p, Component invoker, int x, int y) {
        boolean connected = connectedByType.get(p.type) == p;
        JPopupMenu m = new JPopupMenu();
        m.add(item(connected ? Tr.t("Déconnecter") : Tr.t("Se connecter"),
                () -> { if (connected) disconnectProfile(p); else connectProfile(p); }));
        m.add(item(Tr.t("Basculer (afficher ce poste)"), () -> basculer(p)));
        m.add(item(p.use ? Tr.t("Utiliser : oui  →  passer à non") : Tr.t("Utiliser : non  →  passer à oui"),
                () -> { p.use = !p.use; saveProfiles(); rebuildProfilesRow(); }));
        m.addSeparator();
        m.add(item(Tr.t("Supprimer « ") + p.name + " »", () -> {
            disconnectProfile(p);
            profiles.remove(p);
            saveProfiles();
            rebuildProfilesRow();
        }));
        m.show(invoker, x, y);
    }

    /** Connecte le profil (liaison de son type). Un seul profil par type à la fois (étape 1). */
    private void connectProfile(Profile p) {
        Profile prev = connectedByType.get(p.type);
        if (prev != null && prev != p) disconnectProfile(prev);
        linkColor = new Color(p.color);
        connectedByType.put(p.type, p);
        if (p.type == 2) {
            if (rt950.isRunning()) rt950.stop();
            if (p.target != null && !p.target.isEmpty()) rt950.start(p.target); else rt950.start();
        } else if (p.type == 1) {
            String err = kiss.connect(p.target);
            if (err != null) { JOptionPane.showMessageDialog(frame, err, "TNC KISS", JOptionPane.WARNING_MESSAGE); connectedByType.remove(1); }
            else prefs.putBoolean("kissOn", true);
        } else {
            if (radio.isRunning() || reconnectTimer != null) { userDisconnect = true; stopReconnect(); radio.disconnect(); }
            selectDevice(new Radio.Device(p.target, p.name));
            userDisconnect = false;
            doConnect(p.target);
        }
        log(Tr.t("Profil connecté : ") + p.name + " (" + typeLabel(p.type) + ")");
        basculer(p);
        rebuildProfilesRow();
    }

    /** Déconnecte le profil (liaison de son type) s'il est bien celui connecté sur ce type. */
    private void disconnectProfile(Profile p) {
        if (connectedByType.get(p.type) != p) return;
        if (p.type == 2) rt950.stop();
        else if (p.type == 1) { kiss.disconnect(); prefs.putBoolean("kissOn", false); }
        else { userDisconnect = true; stopReconnect(); radio.disconnect(); }
        connectedByType.remove(p.type);
        log(Tr.t("Profil déconnecté : ") + p.name);
        refreshShownStatus();
        rebuildProfilesRow();
    }

    /** Affiche le détail de ce profil (onglets / spectre de son type) sans toucher aux autres liaisons. */
    private void basculer(Profile p) {
        shownProfile = p;
        setConnMode(p.type);
        rebuildProfilesRow();
    }

    /** Fenetre « Nouveau » : liste des appareils (appaires Windows + scan BLE ~8 s), nom, mode, couleur. */
    private void newProfileDialog() {
        JDialog dlg = new JDialog(frame, Tr.t("Nouveau profil de connexion"), true);
        JPanel content = new JPanel(new BorderLayout(8, 8));
        content.setBackground(Shack.BG);
        content.setBorder(new EmptyBorder(12, 12, 12, 12));

        JLabel scanLbl = Shack.label(Tr.t("Appareils appairés + recherche BLE (~8 s)…"), Shack.mono(12f), Shack.MUTED);
        content.add(scanLbl, BorderLayout.NORTH);

        DefaultListModel<Radio.Device> model = new DefaultListModel<>();
        JList<Radio.Device> list = new JList<>(model);
        list.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        list.setBackground(Shack.WELL);
        list.setForeground(Shack.TEXT);
        list.setFont(Shack.mono(12f));
        JScrollPane sp = new JScrollPane(list);
        sp.setPreferredSize(new Dimension(380, 180));
        content.add(sp, BorderLayout.CENTER);

        JPanel south = new JPanel();
        south.setOpaque(false);
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));

        JPanel nameRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        nameRow.setOpaque(false);
        nameRow.add(Shack.label(Tr.t("Nom :"), Shack.mono(12f), Shack.MUTED));
        JTextField nameField = new JTextField(14);
        nameRow.add(nameField);
        south.add(nameRow);

        JPanel modeRow2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        modeRow2.setOpaque(false);
        JCheckBox rt950Check = new JCheckBox(Tr.t("RT-950 / RD-55 (BLE WX_UART2BLE)"));
        rt950Check.setOpaque(false);
        rt950Check.setForeground(Shack.TEXT2);
        rt950Check.setFont(Shack.body(12f));
        rt950Check.setToolTipText(Tr.t("Cocher pour un RD-55 Pro / RT-950 Pro : liaison BLE dédiée (handshake WX_UART2BLE), pas du Bluetooth classique"));
        JCheckBox comCheck = new JCheckBox(Tr.t("TNC KISS (port COM)"));
        comCheck.setOpaque(false);
        comCheck.setForeground(Shack.TEXT2);
        comCheck.setFont(Shack.body(12f));
        comCheck.setToolTipText(Tr.t("Cocher pour un TNC KISS externe / dongle sur port série, au lieu d'un appareil Bluetooth"));
        JComboBox<String> comBox = new JComboBox<>();
        comBox.setFont(Shack.body(12f));
        comBox.setEnabled(false);
        modeRow2.add(rt950Check);
        modeRow2.add(comCheck);
        modeRow2.add(comBox);
        south.add(modeRow2);
        // exclusivite des deux cases + activation du selecteur de port
        rt950Check.addActionListener(ev -> { if (rt950Check.isSelected()) comCheck.setSelected(false); comBox.setEnabled(comCheck.isSelected()); });
        comCheck.addActionListener(ev -> { if (comCheck.isSelected()) rt950Check.setSelected(false); comBox.setEnabled(comCheck.isSelected()); });

        JPanel colorRow = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 2));
        colorRow.setOpaque(false);
        colorRow.add(Shack.label(Tr.t("Couleur :"), Shack.mono(12f), Shack.MUTED));
        final Color[] palette = {Shack.CYAN, Shack.GREEN, Shack.AMBER, Shack.RED,
                new Color(0xB794F6), new Color(0x63B3ED), new Color(0xF687B3), Shack.TEXT};
        final Color[] chosen = {Shack.CYAN};
        final boolean[] locked = {true};   // vrai pendant le compte a rebours : aucune saisie
        final java.util.List<JPanel> swatches = new ArrayList<>();
        for (final Color c : palette) {
            JPanel sw = new JPanel();
            sw.setPreferredSize(new Dimension(26, 26));
            sw.setBackground(c);
            sw.setBorder(BorderFactory.createLineBorder(c.equals(chosen[0]) ? Shack.TEXT : Shack.EDGE, c.equals(chosen[0]) ? 2 : 1));
            sw.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            sw.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) {
                    if (locked[0]) return;
                    chosen[0] = c;
                    for (int i = 0; i < swatches.size(); i++) {
                        Color cc = palette[i];
                        swatches.get(i).setBorder(BorderFactory.createLineBorder(cc.equals(chosen[0]) ? Shack.TEXT : Shack.EDGE, cc.equals(chosen[0]) ? 2 : 1));
                    }
                }
            });
            swatches.add(sw);
            colorRow.add(sw);
        }
        south.add(colorRow);

        JPanel btnRow = new JPanel(new FlowLayout(FlowLayout.RIGHT, 6, 2));
        btnRow.setOpaque(false);
        Shack.Key cancel = new Shack.Key(Tr.t("ANNULER")).radius(10).font(Shack.bold(11f));
        cancel.setPreferredSize(new Dimension(96, 32));
        cancel.addActionListener(e -> dlg.dispose());
        Shack.Key save = new Shack.Key(Tr.t("ENREGISTRER")).primary().radius(10).font(Shack.bold(11f));
        save.setPreferredSize(new Dimension(130, 32));
        btnRow.add(cancel);
        btnRow.add(save);
        south.add(btnRow);

        JLabel disclaimer = new JLabel("<html><div style='width:360px'>" + Tr.t("Compatibles uniquement : postes à firmware "
                + "<b>Benshi</b> (VR-N79, RT-660, RY…) et <b>RT-950 Pro</b> en firmware <b>MultiRX</b>.") + "</div></html>");
        disclaimer.setForeground(Shack.MUTED);
        disclaimer.setFont(Shack.mono(11f));
        disclaimer.setBorder(new EmptyBorder(8, 2, 0, 2));
        south.add(disclaimer);
        content.add(south, BorderLayout.SOUTH);

        list.addListSelectionListener(e -> {
            Radio.Device d = list.getSelectedValue();
            if (d != null) {
                nameField.setText(d.name);
                if (d.name != null && d.name.toUpperCase(Locale.ROOT).contains("WX_UART2BLE")) rt950Check.setSelected(true);
            }
        });

        save.addActionListener(e -> {
            boolean rt = rt950Check.isSelected(), com = comCheck.isSelected();
            int type = com ? 1 : rt ? 2 : 0;
            Radio.Device d = list.getSelectedValue();
            String target;
            String nm = nameField.getText().trim();
            if (type == 1) {                       // TNC KISS : port COM
                target = comBox.getSelectedItem() == null ? "" : comBox.getSelectedItem().toString();
                if (target.isEmpty()) { JOptionPane.showMessageDialog(dlg, Tr.t("Choisis un port COM.")); return; }
                if (nm.isEmpty()) nm = "TNC " + target;
            } else if (type == 2) {                // RT-950 : recherche par nom, appareil facultatif
                target = d != null ? d.mac : "";
                if (nm.isEmpty()) nm = d != null ? d.name : "RT-950";
            } else {                               // Benshi : appareil obligatoire
                if (d == null) { JOptionPane.showMessageDialog(dlg, Tr.t("Choisis un appareil dans la liste (ou coche RT-950 / TNC KISS).")); return; }
                target = d.mac;
                if (nm.isEmpty()) nm = d.name;
            }
            profiles.add(new Profile(nm, target, chosen[0].getRGB(), type, true));
            saveProfiles();
            rebuildProfilesRow();
            dlg.dispose();
        });

        // Pendant le scan (~8 s), on bloque toute saisie et on affiche un compte a rebours de 9 s.
        list.setEnabled(false);
        nameField.setEnabled(false);
        rt950Check.setEnabled(false);
        comCheck.setEnabled(false);
        save.setEnabled(false);
        final int[] left = {9};
        scanLbl.setText(Tr.t("Recherche des appareils… ") + left[0] + " s");
        Timer countdown = new Timer(1000, null);
        countdown.addActionListener(ev -> {
            left[0]--;
            if (left[0] > 0) {
                scanLbl.setText(Tr.t("Recherche des appareils… ") + left[0] + " s");
            } else {
                countdown.stop();
                locked[0] = false;
                list.setEnabled(true);
                nameField.setEnabled(true);
                rt950Check.setEnabled(true);
                comCheck.setEnabled(true);
                save.setEnabled(true);
                scanLbl.setText(Tr.t("Choisis un poste (ou coche RT-950 / TNC KISS), nomme-le et choisis la couleur :"));
            }
        });
        countdown.setInitialDelay(1000);
        countdown.start();

        new Thread(() -> {
            try {
                java.util.List<String> ports = KissTnc.ports(bridgeExe);
                SwingUtilities.invokeLater(() -> { for (String pt : ports) comBox.addItem(pt); });
            } catch (Exception ignore) {}
            try {
                for (Radio.Device d : Radio.pairedDevices(bridgeExe)) {
                    final Radio.Device dd = d;
                    SwingUtilities.invokeLater(() -> model.addElement(dd));
                }
            } catch (Exception ignore) {}
            try {
                for (Radio.Device d : Radio.scanBleDevices(bridgeExe)) {
                    final Radio.Device dd = d;
                    SwingUtilities.invokeLater(() -> {
                        for (int i = 0; i < model.size(); i++) if (model.get(i).mac.equalsIgnoreCase(dd.mac)) return;
                        model.addElement(dd);
                    });
                }
            } catch (Exception ignore) {}
        }, "htmod-profile-scan").start();

        dlg.setContentPane(content);
        dlg.pack();
        dlg.setLocationRelativeTo(frame);
        dlg.setVisible(true);
    }

    /** Affiche le DÉTAIL d'un type de liaison (0 = Benshi, 1 = TNC KISS, 2 = RT-950) : onglets, spectre, canal.
     *  Ne (dé)connecte RIEN — la connexion est gérée par les profils. Appelé par « Basculer ». */
    private void setConnMode(int m) {
        connMode = m;
        prefs.putInt("connMode", m);
        if (connModeKeys != null) for (int i = 0; i < connModeKeys.length; i++) connModeKeys[i].setSelected(i == m);
        kiss.setVisible(m == 1);
        if (m == 1) kiss.refreshPorts();
        showRt950Tabs(m == 2);
        refreshShownStatus();
        if (modelLbl.getParent() != null) modelLbl.getParent().revalidate();
        if (kiss.getParent() != null) { kiss.getParent().revalidate(); kiss.getParent().repaint(); }
    }

    /** Vrai si la liaison de ce type (0 Benshi, 1 KISS, 2 RT-950) est active. */
    private boolean isTypeConnected(int type) {
        return type == 1 ? kiss.isActive() : type == 2 ? rt950.isConnected() : radio.isRunning();
    }

    /** Met à jour le haut de la carte (titre, pastille, résumé) selon le type affiché et son état. */
    private void refreshShownStatus() {
        Profile p = shownProfile;
        linkColor = p != null ? new Color(p.color) : Shack.CYAN;
        boolean on = isTypeConnected(connMode);
        String title = p != null ? p.name : connMode == 1 ? "TNC KISS" : connMode == 2 ? "RT-950 / RD-55"
                : (device != null ? device.name : Tr.t("Aucun poste"));
        modelLbl.setText(title);
        deviceLbl.setText(connectionSummary());
        linkChip.set(on ? (p != null ? p.name : Tr.t("LIÉ")) : Tr.t("HORS LIGNE"),
                on ? linkColor : Shack.MUTED, on ? Shack.TEXT2 : Shack.MUTED);
        connectKey.setText(on ? Tr.t("DÉCONNECTER") : Tr.t("SE CONNECTER"));
    }

    /** Résumé des liaisons actives, pour la ligne d'état de la carte. */
    private String connectionSummary() {
        java.util.List<String> on = new ArrayList<>();
        for (Map.Entry<Integer, Profile> e : connectedByType.entrySet())
            if (isTypeConnected(e.getKey())) on.add(e.getValue().name);
        return on.isEmpty() ? Tr.t("Aucune liaison") : on.size() + Tr.t(" liaison(s) : ") + String.join(", ", on);
    }

    /** Vrai si les décodages de ce type doivent alimenter les vues partagées (profil « Utiliser », ou type affiché). */
    private boolean feedsShared(int type) {
        if (type == connMode) return true;                 // le type affiché alimente toujours
        Profile p = connectedByType.get(type);
        return p == null || p.use;                         // pas de profil (décodeurs PC libres) ou « Utiliser = oui »
    }

    private static int originType(String origin) {
        return "KISS".equals(origin) ? 1 : 0;              // audio / TNC / ÉMIS = Benshi (type 0)
    }

    /** Le RT-950 est choisi : seules ses catégories sont montrées (État, Écran, Décodeurs, APRS, SSTV, Photo, Canaux). */
    /** Onglets visibles dans les deux modes d'affichage (660/PC et RT-950). */
    private static boolean isCommonTab(String key) {
        return "CARTE".equals(key) || "JOURNAL".equals(key) || "RÉSEAU".equals(key);
    }

    private void showRt950Tabs(boolean rt) {
        if (tabs.isEmpty()) return;             // appelé une première fois avant la construction des onglets
        for (Map.Entry<String, Shack.Key> e : tabs.entrySet()) {
            boolean is950 = e.getKey().startsWith("950");
            // CARTE, JOURNAL et RÉSEAU sont communs aux deux modes (la collecte réseau vaut aussi pour le RT-950)
            boolean common = isCommonTab(e.getKey());
            boolean show = rt ? (is950 || common) : !is950;
            e.getValue().setVisible(show);
            Component s = tabStruts.get(e.getKey());
            if (s != null) s.setVisible(show);
        }
        String cur = prefs.get("tab", rt ? "950ETAT" : "CARTE");
        boolean allowed = rt ? (cur.startsWith("950") || isCommonTab(cur)) : !cur.startsWith("950");
        if (!allowed) cur = rt ? "950ETAT" : "CARTE";
        selectTab(cur);
        viewHost.getParent().revalidate();
        viewHost.getParent().repaint();
    }

    private void toggleConnect() {
        if (connMode == 2) {
            if (rt950.isRunning()) {
                rt950.stop();
                statusLbl.setText(Tr.t("Déconnecté"));
                linkChip.set(Tr.t("HORS LIGNE"), Shack.MUTED, Shack.MUTED);
                connectKey.setText(Tr.t("SE CONNECTER"));
            } else {
                rt950.start();
                connectKey.setText(Tr.t("DÉCONNECTER"));
                statusLbl.setText(Tr.t("Recherche du poste (Service → BT → ON)…"));
            }
            return;
        }
        if (connMode == 1) {
            if (kiss.isActive()) { kiss.disconnect(); prefs.putBoolean("kissOn", false); return; }
            String err = kiss.connect();
            if (err != null) JOptionPane.showMessageDialog(frame, err, "TNC KISS", JOptionPane.WARNING_MESSAGE);
            else { prefs.putBoolean("kissOn", true); connectKey.setText(Tr.t("DÉCONNECTER")); }
            return;
        }
        if (radio.isRunning() || reconnectTimer != null) {
            userDisconnect = true;
            stopReconnect();
            radio.disconnect();
            onStatus(Tr.t("Déconnecté"));
            updateLink(false, Tr.t("HORS LIGNE"));
            return;
        }
        if (device == null) {
            devicesMenu().show(deviceLbl, 0, deviceLbl.getHeight());
            return;
        }
        userDisconnect = false;
        doConnect(device.mac);
    }

    private void doConnect(String mac) {
        try {
            radio.connect(mac);
            updateLink(false, Tr.t("CONNEXION…"));
        } catch (Exception e) {
            log(Tr.t("Connexion impossible : ") + e.getMessage());
        }
    }

    private void stopReconnect() {
        if (reconnectTimer != null) { reconnectTimer.stop(); reconnectTimer = null; }
    }

    private void decodeWav(int mode) {
        FileDialog fd = new FileDialog(frame, Tr.t("Choisir un fichier WAV"), FileDialog.LOAD);
        fd.setDirectory(prefs.get("wavDir", outDir.getAbsolutePath()));
        fd.setFile("*.wav");
        fd.setVisible(true);
        if (fd.getFile() == null) return;
        File f = new File(fd.getDirectory(), fd.getFile());
        prefs.put("wavDir", f.getParent());
        String err = decodeWavFile(f, mode);
        if (err != null) JOptionPane.showMessageDialog(frame, err);
    }

    /** Decode un fichier WAV (SARSAT, sonde, APRS = -1, POCSAG = -2) ; renvoie un message d'erreur ou null. */
    private String decodeWavFile(File f, int mode) {
        try {
            Wav w = Wav.read(f);
            log(Tr.t("Fichier ") + f.getName() + " : " + w.pcm.length + Tr.t(" échantillons à ") + w.rate + Tr.t(" Hz, décodage ")
                    + (mode == -2 ? "POCSAG" : mode < 0 ? "APRS" : Decoders.modeName(mode)) + "…");
            if (w.rate == Decoders.SAMPLE_RATE) waterfall.feed(w.pcm, 0, Math.min(w.pcm.length, Decoders.SAMPLE_RATE * 8));
            if (mode == -2) {
                pocsag.decodeFile(w.pcm, w.rate);
            } else if (mode < 0) {
                new Thread(() -> {
                    int[] n = {0};
                    Afsk1200 dec = new Afsk1200(w.rate, fr -> { n[0]++; onAx25(fr, "fichier"); });
                    dec.process(w.pcm, 0, w.pcm.length);
                    log(Tr.t("Fichier : ") + n[0] + Tr.t(" trame(s) AX.25"));
                }, "htmod-aprs-file").start();
            } else {
                decoders.decodeFile(mode, w.pcm, w.rate);
            }
            return null;
        } catch (Exception e) {
            return Tr.t("Lecture impossible : ") + e.getMessage();
        }
    }

    // ------------------------------------------------------------------ Mises a jour

    private final Updater updater = new Updater();
    private final JLabel updateLbl = new JLabel();
    private final Shack.Key updateKey = new Shack.Key(Tr.t("RECHERCHER UNE MISE À JOUR")).font(Shack.bold(11.5f));
    private volatile Updater.Release availableUpdate;
    private volatile String updateStatus = "";
    private volatile boolean updateBusy, updateOffered;

    private void setUpdateStatus(String s, Color c) {
        updateStatus = s;
        updateLbl.setText(s);
        updateLbl.setForeground(c);
    }

    /** Interroge GitHub ; manual = clic sur le bouton (messages d'erreur et « a jour » affiches). */
    private void checkUpdate(boolean manual) {
        if (updateBusy) return;
        updateBusy = true;
        if (manual) setUpdateStatus(Tr.t("Recherche d'une mise à jour…"), Shack.MUTED);
        new Thread(() -> {
            try {
                Updater.Release r = updater.latest();
                SwingUtilities.invokeLater(() -> {
                    if (Updater.newer(r)) {
                        availableUpdate = r;
                        setUpdateStatus(Tr.t("Version ") + r.version + Tr.t(" disponible (installée : ") + VERSION + ")", Shack.AMBER);
                        updateKey.setText(Tr.t("INSTALLER LA VERSION ") + r.version);
                        log(Tr.t("Mise à jour : version ") + r.version + Tr.t(" disponible"));
                        if (manual || !updateOffered) { updateOffered = true; offerUpdate(r); }
                    } else {
                        setUpdateStatus(Tr.t("Version ") + VERSION + Tr.t(" · à jour"), Shack.GREEN);
                        if (manual) JOptionPane.showMessageDialog(frame, "HTMod " + VERSION + Tr.t(" est la dernière version."), Tr.t("Mise à jour"),
                                JOptionPane.INFORMATION_MESSAGE);
                    }
                });
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                log(Tr.t("Mise à jour : vérification impossible (") + m + ")");
                SwingUtilities.invokeLater(() -> {
                    setUpdateStatus(Tr.t("Version ") + VERSION + Tr.t(" · vérification impossible"), Shack.MUTED);
                    if (manual) JOptionPane.showMessageDialog(frame, Tr.t("Vérification impossible : ") + m, Tr.t("Mise à jour"), JOptionPane.WARNING_MESSAGE);
                });
            } finally {
                updateBusy = false;
            }
        }, "htmod-maj").start();
    }

    private void offerUpdate(Updater.Release r) {
        JTextArea notes = new JTextArea(r.notes.isEmpty() ? Tr.t("(pas de notes de version)") : r.notes, 12, 52);
        notes.setEditable(false);
        notes.setLineWrap(true);
        notes.setWrapStyleWord(true);
        notes.setFont(Shack.body(12.5f));
        notes.setBorder(new EmptyBorder(8, 10, 8, 10));
        JPanel p = new JPanel(new BorderLayout(0, 10));
        p.setOpaque(false);
        p.add(Shack.label("HTMod " + r.version + Tr.t(" est disponible (installée : ") + VERSION + ").", Shack.body(13.5f), Shack.TEXT), BorderLayout.NORTH);
        p.add(Shack.scroll(notes), BorderLayout.CENTER);
        String[] opts = {Tr.t("METTRE À JOUR"), Tr.t("PLUS TARD")};
        int c = JOptionPane.showOptionDialog(frame, p, Tr.t("Mise à jour de HTMod"), JOptionPane.DEFAULT_OPTION, JOptionPane.INFORMATION_MESSAGE,
                null, opts, opts[0]);
        if (c == 0) installUpdate(r);
    }

    private void installUpdate(Updater.Release r) {
        File exe = Updater.installedExe();
        if (exe == null) { // lance depuis les sources : pas d'installation a remplacer
            try { Desktop.getDesktop().browse(URI.create(r.page)); } catch (Exception ignore) {}
            JOptionPane.showMessageDialog(frame, Tr.t("HTMod n'est pas lancé depuis une installation : téléchargez la version ") + r.version
                    + Tr.t(" sur\n") + r.page, Tr.t("Mise à jour"), JOptionPane.INFORMATION_MESSAGE);
            return;
        }
        if (transmitter != null && transmitter.isBusy()) {
            JOptionPane.showMessageDialog(frame, Tr.t("Une émission est en cours : réessayez une fois terminée."), Tr.t("Mise à jour"), JOptionPane.WARNING_MESSAGE);
            return;
        }
        JDialog d = new JDialog(frame, Tr.t("Mise à jour de HTMod"), false);
        JProgressBar bar = new JProgressBar(0, 100);
        bar.setStringPainted(true);
        bar.setString(Tr.t("Téléchargement de la version ") + r.version + "…");
        bar.setForeground(Shack.AMBER);
        bar.setBackground(Shack.WELL);
        JPanel p = new JPanel(new BorderLayout());
        p.setBackground(Shack.BG);
        p.setBorder(new EmptyBorder(18, 18, 18, 18));
        p.add(bar);
        d.setContentPane(p);
        d.setSize(440, 100);
        d.setLocationRelativeTo(frame);
        d.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
        d.setVisible(true);
        updateKey.setEnabled(false);
        log(Tr.t("Mise à jour : téléchargement de la version ") + r.version);
        new Thread(() -> {
            try {
                File setup = updater.download(r, pct -> SwingUtilities.invokeLater(() -> {
                    bar.setValue(pct);
                    bar.setString(Tr.t("Téléchargement de la version ") + r.version + " : " + pct + " %");
                }));
                log(Tr.t("Mise à jour : installateur vérifié (SHA-256), installation puis redémarrage de HTMod"));
                SwingUtilities.invokeLater(() -> bar.setString(Tr.t("Installation… HTMod va redémarrer")));
                Updater.install(setup, exe);
                log(Tr.t("Mise à jour : installateur lancé (journal : ") + new File(setup.getParentFile(), "installation.log") + ")");
                Thread.sleep(800);
                SwingUtilities.invokeLater(this::quit);
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                log(Tr.t("Mise à jour impossible : ") + m);
                SwingUtilities.invokeLater(() -> {
                    d.dispose();
                    updateKey.setEnabled(true);
                    JOptionPane.showMessageDialog(frame, Tr.t("Mise à jour impossible : ") + m, Tr.t("Mise à jour"), JOptionPane.WARNING_MESSAGE);
                });
            }
        }, "htmod-maj-installation").start();
    }

    private void quit() {
        userDisconnect = true;
        if (transmitter != null && transmitter.isBusy()) {
            transmitter.cancel();
            try { Thread.sleep(300); } catch (InterruptedException ignore) {}
        }
        radio.disconnect();
        if (rt950 != null) rt950.stop();
        if (kiss != null) kiss.tnc().disconnect();
        if (tray != null) SystemTray.getSystemTray().remove(tray);
        System.exit(0);
    }

    private void refreshWhatsApp() {
        String s = whatsapp.status();
        waLbl.setText(s);
        waLbl.setForeground(!whatsapp.enabled() ? Shack.MUTED : !whatsapp.complete() || whatsapp.hasError() ? Shack.RED : Shack.GREEN);
    }

    private void refreshCounters() {
        aprsCount.set(map.count(MapPanel.KIND_APRS));
        sondeCount.set(map.count(MapPanel.KIND_SONDE));
        sarsatCount.set(map.count(MapPanel.KIND_SARSAT));
    }

    // ------------------------------------------------------------------ APRS

    /** Trame AX.25 venue du TNC du poste, du demodulateur logiciel ou d'un fichier. */
    private void onAx25(byte[] frame, String origin) {
        // profil « Utiliser = non » et non affiché : on n'injecte pas ses trames dans les vues partagées
        if (!"fichier".equals(origin) && !feedsShared(originType(origin))) return;
        Ax25 p = Ax25.parse(frame);
        if (p == null || !p.isUi()) return;
        long now = System.currentTimeMillis();
        String key = p.src + ">" + p.dst + ":" + p.info;
        synchronized (aprsSeen) {
            Long t = aprsSeen.get(key);
            if (t != null && now - t < 30_000 && !"fichier".equals(origin)) return; // doublon (relais, TNC + logiciel)
            aprsSeen.put(key, now);
            if (aprsSeen.size() > 2000) {
                Iterator<Map.Entry<String, Long>> it = aprsSeen.entrySet().iterator();
                while (it.hasNext()) if (now - it.next().getValue() > 60_000) it.remove();
            }
        }
        Aprs.Report r = Aprs.parse(p);
        if (isIgnored(r)) return;                   // indicatif en liste noire : ni journal, ni vues, ni carte
        applyTelemetry(r);
        logAprs(origin, r.tnc2);
        showReport(r, origin, now);
        if (net != null && !"fichier".equals(origin) && !Tr.t("ÉMIS").equals(origin))
            net.insertAprs(radioLabel(), now, r.name, r.addressee, r.type,
                    r.hasPos ? r.lat : null, r.hasPos ? r.lon : null,
                    "" + r.symTable + r.symCode, r.summary(), r.tnc2);
        if (r.message != null && !Tr.t("Accusé").equals(r.type) && !Telemetry.isDefinition(r.message)) {
            // numéro de message éventuel en fin de texte (« …{27 »)
            String body = r.message, no = "";
            int brace = body.lastIndexOf('{');
            if (brace >= 0 && brace >= body.length() - 6) {
                no = body.substring(brace + 1);
                body = body.substring(0, brace);
            }
            final String fBody = body, fNo = no;
            final String time = new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(now));
            SwingUtilities.invokeLater(() -> {
                aprsMsgModel.add(time, r.source, r.addressee, fNo, fBody);
                int n = aprsMsgModel.getRowCount();
                aprsMsgHeader.setText(n + Tr.t(n > 1 ? " messages" : " message"));
            });
            if (tray != null) {
                String title = "APRS " + r.source + " → " + r.addressee;
                SwingUtilities.invokeLater(() -> tray.displayMessage(title, r.message, TrayIcon.MessageType.INFO));
            }
        }
    }

    /** Encode une image en PNG (pour le stockage réseau SSTV) ; null si échec. */
    static byte[] pngBytes(java.awt.image.BufferedImage img) {
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            javax.imageio.ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (Exception e) {
            return null;
        }
    }

    /** Nom de la radio source (pour la colonne « radio » de la base réseau) : profil connecté, sinon poste. */
    private String radioLabel() {
        Profile p = connectedByType.get(0);
        if (p != null) return p.name;
        if (device != null) return device.name;
        return "RADIO";
    }

    // ------------------------------------------------------------------ Ligne de commande du JOURNAL (version réseau)

    private void runCommand(String c) {
        if (c.isEmpty()) return;
        log("> " + c);
        switch (c.toLowerCase(Locale.ROOT)) {
            case "help": case "?":
                log(Tr.t("Commandes : forcewrite = écrire dans la base les APRS/POCSAG/SSTV déjà reçus ; help."));
                break;
            case "forcewrite": case "fw":
                forceWrite();
                break;
            default:
                log(Tr.t("Commande inconnue : ") + c + Tr.t("  (tapez « help »)"));
        }
    }

    /** Réécrit dans la base de données tout ce qui est déjà connu (stations APRS de la carte, messages POCSAG
     *  des deux radios, images SSTV enregistrées sur le disque). Utile après avoir activé la collecte en retard. */
    private void forceWrite() {
        if (net == null || !net.enabled()) {
            log(Tr.t("forcewrite : activez d'abord la collecte réseau (onglet RÉSEAU)."));
            return;
        }
        new Thread(() -> {
            int a = 0, p = 0, s = 0;
            for (MapPanel.Marker m : map.aprsMarkers()) {
                String radio = m.source == 1 ? "RT-950" : "RT-660/PC";
                net.insertAprs(radio, m.time, m.title, null, Tr.t("Station"),
                        m.lat, m.lon, "" + m.symTable + m.symCode, m.subtitle, m.details);
                a++;
            }
            for (String[] r : pocsag.storedMessages()) {
                net.insertPocsag("RT-660/PC", System.currentTimeMillis(), r[1], r[2], r[3], r[4], r[5]);
                p++;
            }
            if (rt950Panel != null) for (String[] r : rt950Panel.storedPocsag()) {
                net.insertPocsag("RT-950", System.currentTimeMillis(), r[1], r[2], r[3], r[4], r[5]);
                p++;
            }
            s = forceWriteSstv();
            final int fa = a, fp = p, fs = s;
            log(Tr.t("forcewrite : ") + fa + Tr.t(" APRS, ") + fp + Tr.t(" POCSAG, ") + fs
                    + Tr.t(" SSTV mis en file vers la base."));
        }, "htmod-forcewrite").start();
    }

    /** Réécrit les images SSTV déjà enregistrées (dossier « sstv » des résultats) ; renvoie le nombre traité. */
    private int forceWriteSstv() {
        File d = new File(outDir, "sstv");
        File[] files = d.listFiles((dir, n) -> n.toLowerCase(Locale.ROOT).endsWith(".png"));
        if (files == null) return 0;
        int n = 0;
        SimpleDateFormat stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT);
        for (File f : files) {
            try {
                java.awt.image.BufferedImage img = javax.imageio.ImageIO.read(f);
                if (img == null) continue;
                byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
                String name = f.getName();
                boolean complete = !name.contains("_partiel");
                String mode = "";
                long t = f.lastModified();
                int us = name.indexOf('_');
                if (us > 0) {
                    mode = name.substring(us + 1).replace(".png", "").replace("_partiel", "");
                    try { t = stamp.parse(name.substring(0, us)).getTime(); } catch (Exception ignore) { }
                }
                net.insertSstv("RT-660/PC", t, mode, null, bytes, img.getWidth(), img.getHeight(), complete);
                n++;
            } catch (Exception ignore) {
            }
        }
        return n;
    }

    /** Télémétrie : enregistre les définitions reçues et, pour une trame « T# », remplace le texte brut
     *  par les valeurs décodées (n° · nom valeur unité · …). Sans effet sur les autres trames. */
    private void applyTelemetry(Aprs.Report r) {
        if (r.message != null && Telemetry.isDefinition(r.message)) {
            String owner = r.addressee != null && !r.addressee.isEmpty() ? r.addressee : r.source;
            telemetry.define(owner, r.message);
        }
        if (Tr.t("Télémétrie").equals(r.type)) {
            String dec = telemetry.decode(r.source, r.comment);
            if (dec != null) r.comment = dec;
        }
    }

    // ---- Liste noire d'indicatifs (ignorés dans tout l'APRS) ----

    /** Indicatif de base (SSID retirée), en majuscules : ON0ABT-2 -> ON0ABT. */
    private static String baseCall(String s) {
        if (s == null) return "";
        String t = s.trim().toUpperCase(Locale.ROOT);
        int d = t.indexOf('-');
        return d < 0 ? t : t.substring(0, d);
    }

    /** Vrai si l'émetteur ou l'objet de cette trame est en liste noire. */
    private boolean isIgnored(Aprs.Report r) {
        if (aprsIgnore.isEmpty()) return false;
        return aprsIgnore.contains(baseCall(r.name)) || aprsIgnore.contains(baseCall(r.source));
    }

    /** Lit la liste noire depuis les préférences (indicatifs séparés par des virgules). */
    private void loadIgnore() {
        aprsIgnore.clear();
        for (String s : prefs.get("aprsIgnore", "").split("[,\\s]+")) {
            String b = baseCall(s);
            if (!b.isEmpty()) aprsIgnore.add(b);
        }
    }

    private void saveIgnore() {
        prefs.put("aprsIgnore", String.join(",", aprsIgnore));
        if (aprsIgnoreLbl != null)
            aprsIgnoreLbl.setText(aprsIgnore.isEmpty() ? Tr.t("aucun indicatif ignoré")
                    : aprsIgnore.size() + Tr.t(" ignoré(s)"));
    }

    /** Ajoute un indicatif à la liste noire et retire tout de suite ses traces (carte, tableaux). */
    private void ignoreCall(String call) {
        String b = baseCall(call);
        if (b.isEmpty() || !aprsIgnore.add(b)) return;
        saveIgnore();
        map.removeByCall(b);
        aprsModel.removeCall(b);
        aprsMsgModel.removeCall(b);
        int n = aprsMsgModel.getRowCount();
        if (aprsMsgHeader != null) aprsMsgHeader.setText(n + Tr.t(n > 1 ? " messages" : " message"));
        refreshCounters();
        log(Tr.t("APRS : indicatif ignoré : ") + b);
    }

    /** Installe un menu clic droit « Ignorer l'indicatif … » sur une table APRS. */
    private void installIgnorePopup(JTable table, java.util.function.IntFunction<String> callOfView) {
        table.addMouseListener(new MouseAdapter() {
            @Override public void mousePressed(MouseEvent e) { maybe(e); }
            @Override public void mouseReleased(MouseEvent e) { maybe(e); }
            private void maybe(MouseEvent e) {
                if (!e.isPopupTrigger()) return;
                int row = table.rowAtPoint(e.getPoint());
                if (row < 0) return;
                table.setRowSelectionInterval(row, row);
                String b = baseCall(callOfView.apply(row));
                JPopupMenu m = new JPopupMenu();
                if (!b.isEmpty()) {
                    JMenuItem it = new JMenuItem(Tr.t("Ignorer l'indicatif ") + b);
                    it.addActionListener(a -> ignoreCall(b));
                    m.add(it);
                }
                JMenuItem mg = new JMenuItem(Tr.t("Indicatifs ignorés…"));
                mg.addActionListener(a -> editIgnoreList());
                m.add(mg);
                m.show(table, e.getX(), e.getY());
            }
        });
    }

    /** Fenêtre de gestion de la liste noire (dans l'onglet APRS). */
    private void editIgnoreList() {
        JTextArea area = new JTextArea(String.join("\n", aprsIgnore), 10, 20);
        area.setFont(Shack.mono(13f));
        JPanel p = new JPanel(new BorderLayout(0, 8));
        p.setBorder(new EmptyBorder(12, 12, 12, 12));
        p.add(new JLabel("<html>" + Tr.t("Indicatifs à ignorer dans tout l'APRS (trafic, messages, carte).<br>"
                + "Un indicatif par ligne, SSID ignorée (ON0ABT masque ON0ABT-2, -3…).") + "</html>"), BorderLayout.NORTH);
        p.add(new JScrollPane(area), BorderLayout.CENTER);
        int ok = JOptionPane.showConfirmDialog(frame, p, Tr.t("Indicatifs ignorés"),
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
        if (ok != JOptionPane.OK_OPTION) return;
        aprsIgnore.clear();
        for (String s : area.getText().split("[,\\s]+")) {
            String b = baseCall(s);
            if (!b.isEmpty()) aprsIgnore.add(b);
        }
        saveIgnore();
        for (String b : aprsIgnore) { map.removeByCall(b); aprsModel.removeCall(b); aprsMsgModel.removeCall(b); }
        int n = aprsMsgModel.getRowCount();
        if (aprsMsgHeader != null) aprsMsgHeader.setText(n + Tr.t(n > 1 ? " messages" : " message"));
        refreshCounters();
    }

    /**
     * Stations des dernieres 24 h relues dans aprs.txt au demarrage : la carte et le tableau APRS (et la
     * page web) ne repartent pas de zero a chaque lancement.
     */
    private void restoreAprs() {
        File f = new File(outDir, "aprs.txt");
        if (!f.isFile()) return;
        new Thread(() -> {
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                long len = raf.length(), from = Math.max(0, len - 3_000_000);
                raf.seek(from);
                byte[] b = new byte[(int) (len - from)];
                raf.readFully(b);
                String[] lines = new String(b, StandardCharsets.UTF_8).split("\r?\n");
                long limit = System.currentTimeMillis() - 24 * 3600_000L;
                SimpleDateFormat utc = utcFormat();
                List<Object[]> ok = new ArrayList<>();
                for (int i = from > 0 ? 1 : 0; i < lines.length; i++) { // premiere ligne peut etre coupee
                    String l = lines[i];
                    int lb = l.indexOf(" ["), rb = l.indexOf("] ");
                    if (l.length() < 22 || lb != 19 || rb < 0) continue;
                    long t;
                    try { t = utc.parse(l.substring(0, 19)).getTime(); } catch (Exception e) { continue; }
                    if (t < limit) continue;
                    String origin = l.substring(lb + 2, rb), tnc2 = l.substring(rb + 2);
                    int gt = tnc2.indexOf('>'), colon = tnc2.indexOf(':');
                    if (gt <= 0 || colon <= gt) continue;
                    String src = tnc2.substring(0, gt), path = tnc2.substring(gt + 1, colon);
                    int comma = path.indexOf(',');
                    Aprs.Report r = Aprs.parse(src, comma < 0 ? path : path.substring(0, comma), tnc2.substring(colon + 1), 0);
                    r.tnc2 = tnc2;
                    ok.add(new Object[]{r, origin, t});
                }
                for (Object[] o : ok) {
                    Aprs.Report r = (Aprs.Report) o[0];
                    if (isIgnored(r)) continue;
                    applyTelemetry(r);
                    showReport(r, (String) o[1], (Long) o[2]);
                }
                if (!ok.isEmpty()) log("APRS : " + ok.size() + Tr.t(" trame(s) des dernières 24 h rechargée(s) depuis aprs.txt"));
            } catch (Exception e) {
                log(Tr.t("APRS : relecture de aprs.txt impossible (") + e.getMessage() + ")");
            }
        }, "htmod-aprs-restauration").start();
    }

    /** Ajoute une trame decodee au tableau APRS et, si elle a une position, a la carte. */
    private void showReport(Aprs.Report r, String origin, long now) {
        AprsRow row = new AprsRow();
        row.time = now;
        row.name = r.name;
        row.via = r.name.equals(r.source) ? "" : r.source;
        row.type = r.type;
        row.hasPos = r.hasPos;
        row.pos = r.hasPos ? Aprs.fmtPos(r.lat, r.lon) : "";
        row.info = r.summary();
        row.tnc2 = r.tnc2;
        row.origin = origin;
        row.mapKey = "A:" + r.name;
        SwingUtilities.invokeLater(() -> {
            aprsModel.add(row);
            if (r.hasPos && !r.killed) {
                String sub = r.symbolName() + (row.via.isEmpty() ? "" : Tr.t(" · par ") + row.via) + " · " + r.type;
                StringBuilder det = new StringBuilder(Aprs.fmtPos(r.lat, r.lon));
                String s = r.summary();
                if (!s.isEmpty()) det.append("\n").append(s);
                det.append("\n").append(r.tnc2);
                map.put(row.mapKey, MapPanel.KIND_APRS, r.name, sub, det.toString(), r.lat, r.lon, r.symTable, r.symCode, now);
            }
            aprsHeader.setText(aprsModel.getRowCount() + Tr.t(" paquet(s) · ") + map.count(MapPanel.KIND_APRS) + Tr.t(" station(s) sur la carte"));
            refreshCounters();
        });
    }

    private final SimpleDateFormat utcFmt = utcFormat();

    private static SimpleDateFormat utcFormat() {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f;
    }

    private synchronized void logAprs(String origin, String tnc2) {
        outDir.mkdirs();
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(outDir, "aprs.txt"), true), StandardCharsets.UTF_8)) {
            w.write(utcFmt.format(new Date()) + " [" + origin + "] " + tnc2 + "\r\n");
        } catch (IOException e) {
            log(Tr.t("Journal APRS : ") + e.getMessage());
        }
    }

    /** Enregistre une station APRS entendue par le RT-950 (fichier à part, séparé par tabulations) afin
     *  que ses épingles reviennent sur la carte au redémarrage, comme les stations du 660/PC. */
    private synchronized void logRt950Station(String src, double lat, double lon, char symT, char symC, String sub, String via) {
        if (isIgnored(aprs950Report(src))) return;
        outDir.mkdirs();
        String s = sub == null ? "" : sub.replace('\t', ' ').replace('\n', ' ');
        String v = via == null ? "" : via.replace('\t', ' ').replace('\n', ' ');
        try (Writer w = new OutputStreamWriter(new FileOutputStream(new File(outDir, "aprs950.txt"), true), StandardCharsets.UTF_8)) {
            w.write(utcFmt.format(new Date()) + "\t" + src + "\t" + lat + "\t" + lon + "\t"
                    + symT + symC + "\t" + s + "\t" + v + "\r\n");
        } catch (IOException e) {
            log(Tr.t("Journal APRS : ") + e.getMessage());
        }
    }

    /** Petit rapport factice pour réutiliser isIgnored() sur un indicatif RT-950. */
    private static Aprs.Report aprs950Report(String src) {
        Aprs.Report r = new Aprs.Report();
        r.name = src;
        r.source = src;
        return r;
    }

    /** Recharge au démarrage les stations APRS du RT-950 des dernières 24 h (source 1 sur la carte). */
    private void restoreRt950() {
        File f = new File(outDir, "aprs950.txt");
        if (!f.isFile()) return;
        new Thread(() -> {
            try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
                long len = raf.length(), from = Math.max(0, len - 2_000_000);
                raf.seek(from);
                byte[] b = new byte[(int) (len - from)];
                raf.readFully(b);
                String[] lines = new String(b, StandardCharsets.UTF_8).split("\r?\n");
                long limit = System.currentTimeMillis() - 24 * 3600_000L;
                SimpleDateFormat utc = utcFormat();
                // la plus récente l'emporte : on garde la dernière ligne par indicatif
                Map<String, Object[]> last = new java.util.LinkedHashMap<>();
                for (int i = from > 0 ? 1 : 0; i < lines.length; i++) {
                    String[] c = lines[i].split("\t", -1);
                    if (c.length < 7) continue;
                    long t;
                    try { t = utc.parse(c[0]).getTime(); } catch (Exception e) { continue; }
                    if (t < limit) continue;
                    String src = c[1];
                    if (isIgnored(aprs950Report(src))) continue;
                    double lat, lon;
                    try { lat = Double.parseDouble(c[2]); lon = Double.parseDouble(c[3]); } catch (NumberFormatException e) { continue; }
                    char symT = c[4].length() > 0 ? c[4].charAt(0) : '/';
                    char symC = c[4].length() > 1 ? c[4].charAt(1) : ' ';
                    last.put(src, new Object[]{src, c[5], c[6], lat, lon, symT, symC, t});
                }
                SwingUtilities.invokeLater(() -> {
                    for (Object[] o : last.values())
                        map.put("950A:" + o[0], MapPanel.KIND_APRS, (String) o[0], (String) o[1], (String) o[2],
                                (Double) o[3], (Double) o[4], (Character) o[5], (Character) o[6], (Long) o[7], 1);
                    refreshCounters();
                    if (!last.isEmpty()) log("APRS : " + last.size() + Tr.t(" station(s) RT-950 des dernières 24 h rechargée(s)"));
                });
            } catch (Exception e) {
                log(Tr.t("APRS : relecture des stations RT-950 impossible (") + e.getMessage() + ")");
            }
        }, "htmod-aprs950-restauration").start();
    }

    // ------------------------------------------------------------------ Notifications Windows

    private void setupTray() {
        if (!SystemTray.isSupported()) return;
        tray = new TrayIcon(icon(16), "HTMod");
        tray.setImageAutoSize(true);
        tray.addActionListener(e -> {
            Decoders.Detection d = lastNotified;
            frame.setVisible(true);
            frame.setState(JFrame.NORMAL);
            frame.toFront();
            if (d != null && d.hasPos) { selectTab("CARTE"); map.focus(mapKey(d)); }
        });
        try {
            SystemTray.getSystemTray().add(tray);
        } catch (AWTException e) {
            tray = null;
        }
    }

    static Image icon(int size) { return Logo.image(size); }

    private static String mapKey(Decoders.Detection d) {
        if ("SARSAT".equals(d.kind)) return "S:" + d.id;
        return "R:" + (d.id != null && !d.id.isEmpty() ? d.id : d.kind);
    }

    private void openMapWeb(double lat, double lon) {
        String url = "https://www.openstreetmap.org/?mlat=" + Decoders.fmt(lat, 6) + "&mlon=" + Decoders.fmt(lon, 6)
                + "#map=13/" + Decoders.fmt(lat, 6) + "/" + Decoders.fmt(lon, 6);
        try {
            Desktop.getDesktop().browse(new URI(url));
        } catch (Exception e) {
            log(Tr.t("Ouverture de la carte impossible : ") + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ Rappels Radio / Decoders

    @Override
    public void onStatus(String text) {
        SwingUtilities.invokeLater(() -> {
            statusLbl.setText(text);
            if (text.startsWith(Tr.t("Connecté")) || text.startsWith(Tr.t("Commandes ouvertes"))) {
                stopReconnect();
                updateLink(true, Tr.t("CONNECTÉ"));
            }
        });
    }

    @Override
    public void onLog(String text) { log(text); }

    @Override
    public void onChannel(String name, boolean receiving) {
        channelName = name == null ? "" : name;
        SwingUtilities.invokeLater(() -> {
            channelLbl.setText(channelName.isEmpty() ? "?" : channelName);
            channelLbl.setForeground(receiving ? Shack.CYAN : Shack.TEXT);
            updateMode();
            refreshListen();
        });
        if (bandscope != null) bandscope.refreshCenter();
        if (vfo != null) vfo.refreshSoon();
    }

    @Override
    public void onAudio(short[] pcm, int len) {
        dispatchAudio(pcm, len);
    }

    /** Circuit de l'audio recu du poste : decodeurs, web, haut-parleur. */
    private void dispatchAudio(short[] pcm, int len) {
        waterfall.feed(pcm, 0, len);
        if (!sweeping) { // en balayage, l'audio vient de frequences voisines
            decoders.feed(channelName, pcm, 0, len);
            pocsag.feed(pcm, len);
            sstv.feed(pcm, len);
        }
        if (prefs.getBoolean("swAprs", true)) afsk.process(pcm, 0, len);
        WebServer ws = web;
        if (ws != null && ws.isRunning()) // meme coupure des trames APRS que pour le haut-parleur du PC
            ws.audio(muteAprsSw.isOn() ? webMute.filter(pcm, len, AprsMute.aprsChannel(channelName, radio.currentRxHz())) : pcm, len);
        if (listenSw.isOn()) {
            // le decodage ci-dessus a deja recu l'audio intact : on ne coupe que le haut-parleur
            if (muteAprsSw.isOn()) play(aprsMute.filter(pcm, len, AprsMute.aprsChannel(channelName, radio.currentRxHz())), len);
            else play(pcm, len);
        }
    }

    @Override
    public void onAudioEnd() { closeSpeaker(); }

    @Override
    public void onTncFrame(byte[] f) { onAx25(f, "TNC"); }

    @Override
    public void onHtStatus(int rssi, boolean squelchOpen) {
        if (bandscope != null) bandscope.onHtStatus(rssi, squelchOpen);
        if (vfo != null) vfo.refreshSoon();
    }

    @Override
    public void onSettings(boolean dualWatch, int channelA, int channelB) {
        if (vfo != null) vfo.refreshSoon();
        SwingUtilities.invokeLater(this::refreshListen);
    }

    /** Touches APRS / POCSAG : allumee selon le canal ecoute seul (aucune en double veille ou sur un autre canal). */
    private void refreshListen() {
        if (listenKeys == null) return;
        int m = radio.isRunning() ? radio.listenMode(prefs.getInt("pocsagCh", -1)) : -1;
        for (int i = 0; i < listenKeys.length; i++) listenKeys[i].setSelected(i == m);
    }

    private void rememberPocsag(Radio r, int ch) {
        prefs.putInt("pocsagCh", ch);
        prefs.put("pocsagChName", r.channelName(ch));
    }

    /** Bascule APRS (0) / POCSAG (1) : ecoute du seul canal choisi, l'autre est coupe. */
    private void switchListen(int i) {
        Radio r = radio;
        String err = null;
        if (!r.isRunning()) err = Tr.t("Connectez d'abord le poste.");
        else {
            int cur = r.channelA(), ch;
            if (i == 0) {
                ch = r.findAprsChannel();
                if (ch < 0) err = Tr.t("Aucun canal nommé « APRS » dans le groupe actuel du poste.");
                else if (cur >= 0 && cur != ch && !Radio.isAprsName(r.channelName(cur))) rememberPocsag(r, cur); // pour revenir
            } else {
                ch = r.findPocsagChannel(prefs.getInt("pocsagCh", -1), prefs.get("pocsagChName", ""));
                if (ch < 0) err = Tr.t("Aucun canal POCSAG connu : nommez un canal « POCSAG » dans le poste, ou mettez une fois le VFO A sur votre canal POCSAG.");
                else rememberPocsag(r, ch);
            }
            if (err == null) {
                bandscope.cancelForManualTune();
                if (!r.listenOnly(ch)) err = Tr.t("Réglages du poste pas encore lus.");
            }
        }
        if (err != null) JOptionPane.showMessageDialog(frame, err, "HTMod", JOptionPane.WARNING_MESSAGE);
        refreshListen();
    }

    @Override
    public void onChannelsChanged() {
        if (vfo != null) vfo.channelsChanged();
        if (aprsTx != null) SwingUtilities.invokeLater(aprsTx::refresh);
    }

    @Override
    public void onAprsSettings() { if (aprsTx != null) SwingUtilities.invokeLater(aprsTx::refresh); }

    @Override
    public void onTncSent(boolean ok) { if (aprsTx != null) aprsTx.onSent(ok); }

    @Override
    public void onDisconnected() {
        if (bandscope != null) bandscope.onDisconnected();
        if (sats != null) sats.onDisconnected();
        if (aprsTx != null) aprsTx.onDisconnected();
        SwingUtilities.invokeLater(() -> {
            channelLbl.setText("–");
            channelLbl.setForeground(Shack.TEXT);
            channelName = "";
            updateMode();
            refreshListen();
            if (!userDisconnect && reconnectTimer == null) {
                log(Tr.t("Liaison perdue, nouvel essai toutes les 15 s (DÉCONNECTER pour arrêter)."));
                reconnectTimer = new Timer(15000, e -> {
                    if (radio.isRunning() || userDisconnect) return;
                    String mac = prefs.get("mac", "");
                    if (!mac.isEmpty()) doConnect(mac);
                });
                reconnectTimer.start();
            }
            updateLink(false, reconnectTimer != null ? Tr.t("NOUVEL ESSAI…") : Tr.t("HORS LIGNE"));
        });
        closeSpeaker();
    }

    @Override
    public void onDetection(Decoders.Detection d) {
        SwingUtilities.invokeLater(() -> {
            if (Decoders.KIND_METEO433.equals(d.kind)) meteo433.add(d); // onglet dedie
            else detections.add(d);
            if (d.hasPos) {
                int kind = "SARSAT".equals(d.kind) ? MapPanel.KIND_SARSAT : MapPanel.KIND_SONDE;
                String title = "SARSAT".equals(d.kind) ? d.id : (d.id != null && !d.id.isEmpty() ? d.id.replace("IDa:", "") : d.kind);
                map.put(mapKey(d), kind, title, d.title, d.text, d.lat, d.lon, '/', 'O');
            }
            refreshCounters();
            // sondes meteo 433 : une mesure toutes les 30 a 60 s par capteur -> notification au premier passage seulement
            boolean quiet = Decoders.KIND_METEO433.equals(d.kind) && d.count > 1;
            if (tray != null && !quiet) {
                lastNotified = d;
                tray.displayMessage(d.title, d.text, d.alert ? TrayIcon.MessageType.WARNING : TrayIcon.MessageType.INFO);
            }
        });
    }

    private final SimpleDateFormat logTime = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    /** Dernieres lignes du journal, pour l'interface web. */
    private final java.util.ArrayDeque<String> webLog = new java.util.ArrayDeque<>();

    private void log(String s) {
        String line = logTime.format(new Date()) + "  " + s + "\n";
        synchronized (webLog) {
            webLog.addLast(line.substring(0, line.length() - 1));
            while (webLog.size() > 400) webLog.removeFirst();
        }
        SwingUtilities.invokeLater(() -> {
            if (logArea == null) return;
            logArea.append(line);
            if (logArea.getDocument().getLength() > 400_000) logArea.replaceRange("", 0, 100_000);
            logArea.setCaretPosition(logArea.getDocument().getLength());
        });
    }

    // ------------------------------------------------------------------ Ecoute

    /** Reserve avant de jouer (octets) : l'audio Bluetooth arrive par rafales, sans elle le son hache. */
    private static final int SPEAKER_PREBUF = Decoders.SAMPLE_RATE * 2 * 200 / 1000;
    /** Retard maximal (octets) : au-dela un paquet est saute (horloges du poste et du PC un peu differentes). */
    private static final int SPEAKER_MAXLAT = Decoders.SAMPLE_RATE * 2 * 450 / 1000;
    private boolean speakerRunning;

    private synchronized void play(short[] pcm, int len) {
        try {
            if (speaker == null) {
                AudioFormat fmt = new AudioFormat(Decoders.SAMPLE_RATE, 16, 1, true, false);
                speaker = AudioSystem.getSourceDataLine(fmt);
                speaker.open(fmt, Decoders.SAMPLE_RATE * 2); // 1 s de tampon (16 bits mono)
                speakerRunning = false; // demarre une fois la reserve constituee
            }
            byte[] b = new byte[len * 2];
            for (int i = 0; i < len; i++) { b[2 * i] = (byte) pcm[i]; b[2 * i + 1] = (byte) (pcm[i] >> 8); }
            int queued = speaker.getBufferSize() - speaker.available();
            if (speakerRunning && queued <= 0) { speaker.stop(); speakerRunning = false; } // tampon vide : nouvelle reserve
            if (queued + b.length <= SPEAKER_MAXLAT) speaker.write(b, 0, b.length); // trop en retard : on saute
            if (!speakerRunning && queued + b.length >= SPEAKER_PREBUF) { speaker.start(); speakerRunning = true; }
            lastPlayMs = System.currentTimeMillis();
        } catch (Exception e) {
            log(Tr.t("Sortie audio impossible : ") + e.getMessage());
            SwingUtilities.invokeLater(() -> listenSw.setOn(false));
            prefs.putBoolean("listen", false);
        }
    }

    // ------------------------------------------------------------------ Interface web : etat et commandes

    /** Pont entre l'application et la page web (toujours appele sur le fil Swing, sauf mention). */
    private final class WebBackend implements WebServer.Backend {
        private final SimpleDateFormat dt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

        @Override
        public Map<String, Object> snapshot(boolean slow) {
            Map<String, Object> s = new java.util.LinkedHashMap<>();
            List<Object> devs = new ArrayList<>();
            for (Radio.Device d : devices) devs.add(Json.obj("name", d.name, "mac", d.mac));
            s.put("radio", Json.obj("model", modelLbl.getText(), "device", deviceLbl.getText(), "devices", devs,
                    "mac", device == null ? "" : device.mac, "link", linkChip.text(), "linkDot", linkChip.dot(), "linkFg", linkChip.fg(),
                    "connectKey", connectKey.getText(), "status", statusLbl.getText(), "channel", channelLbl.getText(),
                    "channelColor", channelLbl.getForeground(), "mode", modeChip.text(), "modeDot", modeChip.dot(), "modeFg", modeChip.fg(),
                    "forced", decoders.forcedMode, "running", radio.isRunning(),
                    "connMode", connMode, "kissPort", kiss.port().isEmpty() ? "" : kiss.port() + " · " + kiss.baud() + Tr.t(" bauds")));
            s.put("options", Json.obj("listen", listenSw.isOn(), "muteAprs", muteAprsSw.isOn(), "wav", wavSw.isOn(), "web", webSw.isOn(),
                    "swAprs", prefs.getBoolean("swAprs", true), "night", map.webNight(), "topo", map.webTopo(),
                    "wind", prefs.getBoolean("mapWind", false), "outDir", outDir.getAbsolutePath(), "version", VERSION,
                    "lang", Tr.lang(), "update", updateStatus, "updateColor", updateLbl.getForeground()));
            s.put("counters", new int[]{map.count(MapPanel.KIND_APRS), map.count(MapPanel.KIND_SONDE), map.count(MapPanel.KIND_SARSAT)});
            float[] sp;
            synchronized (spectrum.v) { sp = spectrum.v.clone(); }
            s.put("spec", sp);
            List<Object> ar = new ArrayList<>();
            for (int i = 0; i < Math.min(300, aprsModel.rows.size()); i++) {
                AprsRow a = aprsModel.rows.get(i);
                ar.add(new Object[]{aprsModel.getValueAt(i, 0), aprsModel.getValueAt(i, 1), aprsModel.getValueAt(i, 2), a.pos,
                    aprsModel.getValueAt(i, 4), a.tnc2, a.hasPos ? a.mapKey : null});
            }
            s.put("aprs", Json.obj("rows", ar, "header", aprsHeader.getText()));
            List<Object> dr = new ArrayList<>();
            for (int i = 0; i < Math.min(300, detections.rows.size()); i++) {
                Decoders.Detection d = detections.rows.get(i);
                Object[] row = new Object[7];
                for (int c = 0; c < 6; c++) row[c] = detections.getValueAt(i, c);
                row[6] = d.hasPos ? mapKey(d) : null;
                dr.add(row);
            }
            s.put("det", dr);
            s.put("markers", map.webMarkers());
            synchronized (webLog) { s.put("log", new ArrayList<>(webLog)); }
            s.put("bs", bandscope.web());
            s.put("pocsag", pocsag.web());
            s.put("aprsTx", aprsTx.web());
            s.put("sstv", sstv.web());
            s.put("vfo", vfo.web());
            if (slow) s.put("sats", sats.web());
            return s;
        }

        @Override
        public Object command(String a, Map<String, String> p) {
            int dot = a.indexOf('.');
            if (dot > 0) {
                String panel = a.substring(0, dot), act = a.substring(dot + 1);
                switch (panel) {
                    case "bs": bandscope.webCmd(act, p); return null;
                    case "pocsag": return pocsag.webCmd(act, p);
                    case "aprs": return aprsTx.webCmd(act, p);
                    case "sstv": return sstv.webCmd(act, p);
                    case "vfo": return vfo.webCmd(act, p);
                    case "sats": return sats.webCmd(act, p);
                    default: return Tr.t("Commande inconnue : ") + a;
                }
            }
            switch (a) {
                case "connect":
                    if (connMode == 1) {
                        if (kiss.isActive()) { kiss.disconnect(); prefs.putBoolean("kissOn", false); return null; }
                        String err = kiss.connect();
                        if (err == null) prefs.putBoolean("kissOn", true);
                        return err;
                    }
                    if (!radio.isRunning() && reconnectTimer == null && device == null) return Tr.t("Choisissez d'abord le poste (liste des appareils).");
                    toggleConnect();
                    return null;
                case "device":
                    for (Radio.Device d : devices) if (d.mac.equals(p.get("mac"))) selectDevice(d);
                    return null;
                case "devices": refreshDevices(true); return null;
                case "connMode": {
                    int m = "1".equals(p.get("v")) ? 1 : 0;
                    setConnMode(m);
                    return null;
                }
                case "language": return applyLanguage(p.getOrDefault("v", ""));
                case "updateCheck": checkUpdate(false); return null; // l'installation se fait sur le PC
                case "forced": setForced(Integer.parseInt(p.get("v"))); return null;
                case "option": {
                    boolean on = "1".equals(p.get("on"));
                    switch (p.getOrDefault("name", "")) {
                        case "listen": listenSw.setOn(on); prefs.putBoolean("listen", on); if (!on) closeSpeaker(); break;
                        case "muteAprs": muteAprsSw.setOn(on); prefs.putBoolean("muteAprs", on); break;
                        case "wav": wavSw.setOn(on); decoders.saveWav = on; prefs.putBoolean("saveWav", on); break;
                        case "swAprs": prefs.putBoolean("swAprs", on); break;
                        case "web": webSw.setOn(on); prefs.putBoolean("webOn", on); SwingUtilities.invokeLater(App.this::applyWeb); break;
                        default: break;
                    }
                    return null;
                }
                case "clear":
                    map.clear();
                    aprsModel.clear();
                    detections.clear();
                    meteo433.clear();
                    refreshCounters();
                    aprsHeader.setText(Tr.t("0 paquet"));
                    return null;
                default: return Tr.t("Commande inconnue : ") + a;
            }
        }

        @Override
        public Object commandOffEdt(String a, Map<String, String> p) {
            if ("sats.fetchTle".equals(a)) return sats.webCmd("fetchTle", p); // reseau : hors du fil Swing
            return WebServer.Backend.NOT_HANDLED;
        }

        @Override
        public byte[] tile(boolean topo, boolean night, int z, int x, int y) { return map.webTile(topo, night, z, x, y); }

        @Override
        public BufferedImage image(String which, String name) {
            switch (which) {
                case "rx": return sstv.webRxImage();
                case "tx": return sstv.webTxImage();
                default: {
                    File f = sstv.webFile(name);
                    try { return f == null ? null : javax.imageio.ImageIO.read(f); } catch (IOException e) { return null; }
                }
            }
        }

        @Override
        public String upload(String what, Map<String, String> p, byte[] data) {
            if ("sstv".equals(what)) {
                String[] r = {null};
                try { SwingUtilities.invokeAndWait(() -> r[0] = sstv.webUpload(data)); } catch (Exception e) { return e.getMessage(); }
                return r[0];
            }
            if ("wav".equals(what)) {
                try {
                    File tmp = File.createTempFile("htmod-web-", ".wav");
                    tmp.deleteOnExit();
                    java.nio.file.Files.write(tmp.toPath(), data);
                    return decodeWavFile(tmp, Integer.parseInt(p.getOrDefault("mode", "-1")));
                } catch (Exception e) {
                    return Tr.t("Fichier illisible : ") + e.getMessage();
                }
            }
            return Tr.t("Envoi inconnu");
        }
    }

    // ------------------------------------------------------------------ Serveur web

    /** Demarre ou arrete le serveur web selon l'interrupteur ; affiche adresses et code d'acces. */
    private void applyWeb() {
        if (webSw == null) return;
        if (webSw.isOn()) {
            String pin = prefs.get("webPin", "");
            if (pin.length() != 6) {
                pin = String.format(Locale.ROOT, "%06d", new java.security.SecureRandom().nextInt(1_000_000));
                prefs.put("webPin", pin);
            }
            if (web == null) web = new WebServer(frame, new WebBackend(), pin, this::log);
            try {
                // port deja pris (Steam occupe souvent 8080) : on essaie les 9 suivants
                int base = prefs.getInt("webPort", 8080);
                java.io.IOException last = null;
                for (int port = base; port < base + 10 && !web.isRunning(); port++) {
                    try { web.start(port); } catch (java.io.IOException ex) { last = ex; }
                }
                if (!web.isRunning()) throw last != null ? last : new java.io.IOException(Tr.t("aucun port libre"));
                webInfo.setText("<html>" + String.join("<br>", web.urls()) + Tr.t("<br>code d'accès : <b>") + pin + "</b></html>");
                webInfo.setForeground(Shack.CYAN);
                checkFirewall(); // touche AUTORISER DANS LE PARE-FEU si la regle manque (rien d'automatique)
            } catch (Exception e) {
                log(Tr.t("Serveur web impossible sur le port ") + prefs.getInt("webPort", 8080) + " : " + e.getMessage());
                webInfo.setText(Tr.t("Port ") + prefs.getInt("webPort", 8080) + Tr.t(" indisponible"));
                webInfo.setForeground(Shack.RED);
            }
        } else {
            if (web != null) web.stop();
            webInfo.setText("");
            fwKey.setVisible(false);
        }
        webInfo.revalidate();
    }

    /** Verifie (lecture seule) la regle du pare-feu et propose la touche si elle manque. */
    private void checkFirewall() {
        new Thread(() -> {
            boolean ok = Firewall.exists();
            SwingUtilities.invokeLater(() -> {
                fwKey.setVisible(!ok && webSw.isOn());
                fwKey.getParent().revalidate();
            });
        }, "htmod-parefeu-verif").start();
    }

    private synchronized void closeSpeaker() {
        if (speaker != null) { speaker.stop(); speaker.flush(); speaker.close(); speaker = null; speakerRunning = false; }
    }

    // ------------------------------------------------------------------ Petits composants

    /** Marque « HT » + « MOD » ambre (comme RADTEL + TOOLS). */
    private static final class Brand extends JComponent {
        Brand() { setPreferredSize(new Dimension(100, 32)); setMaximumSize(new Dimension(100, 32)); }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Shack.smooth(g0);
            g.setFont(Shack.tracked(Shack.display(25f), 0.06f));
            FontMetrics fm = g.getFontMetrics();
            int y = (getHeight() - fm.getHeight()) / 2 + fm.getAscent();
            g.setColor(Shack.TEXT);
            g.drawString("HT", 0, y);
            g.setColor(Shack.AMBER);
            g.drawString("MOD", fm.stringWidth("HT") + 1, y);
            g.dispose();
        }
    }

    private static final class IconView extends JComponent {
        private final Shack.Icon icon;
        private final Color color;
        private final int size;

        IconView(Shack.Icon icon, Color color, int size) {
            this.icon = icon;
            this.color = color;
            this.size = size;
            Dimension d = new Dimension(size, size);
            setPreferredSize(d);
            setMaximumSize(d);
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Shack.smooth(g0);
            icon.paint(g, 0, 0, size, color);
            g.dispose();
        }
    }

    /** Petite touche compteur : nombre en grand, libelle mono. */
    private static final class Counter extends JComponent {
        private final String label;
        private final Color color;
        private int value;

        Counter(String label, Color color) { this.label = label; this.color = color; }

        void set(int v) { if (v != value) { value = v; repaint(); } }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Shack.smooth(g0);
            int w = getWidth(), h = getHeight() - 4;
            Shack.paintShadow(g, 0, 0, w, h, 14, 4);
            Shack.paintKey(g, 0, 0, w, h, 14, Shack.KEY_TOP, Shack.KEY_BOT);
            g.setFont(Shack.display(26f));
            FontMetrics fm = g.getFontMetrics();
            String v = String.valueOf(value);
            g.setColor(value > 0 ? color : Shack.MUTED);
            g.drawString(v, (w - fm.stringWidth(v)) / 2, 36);
            g.setFont(Shack.tracked(Shack.mono(10f), 0.14f));
            fm = g.getFontMetrics();
            g.setColor(Shack.MUTED);
            g.drawString(label, (w - fm.stringWidth(label)) / 2, h - 12);
            g.dispose();
        }
    }

    /** Spectre audio en direct (cyan, rempli) avec repere ambre sur le pic, comme SpectrumView. */
    private static final class SpectrumStrip extends JComponent {
        private final float[] v = new float[100];
        private long last;

        SpectrumStrip() {
            new Timer(60, e -> {
                if (System.currentTimeMillis() - last > 400) {
                    for (int i = 0; i < v.length; i++) v[i] *= 0.85f;
                }
                repaint();
            }).start();
        }

        void push(float[] col) {
            synchronized (v) {
                for (int i = 0; i < v.length && i < col.length; i++) v[i] = v[i] * 0.55f + col[i] * 0.45f;
            }
            last = System.currentTimeMillis();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            Graphics2D g = Shack.smooth(g0);
            int w = getWidth(), h = getHeight();
            float base = h * 0.88f;
            float[] s;
            synchronized (v) { s = v.clone(); }
            long t = System.currentTimeMillis();
            Path2D line = new Path2D.Float(), area = new Path2D.Float();
            int peak = 0;
            for (int i = 0; i < s.length; i++) if (s[i] > s[peak]) peak = i;
            for (int i = 0; i < s.length; i++) {
                float x = i / (float) (s.length - 1) * w;
                float noise = h * 0.03f * (float) Math.abs(Math.sin(x * 0.11f + t / 110.0));
                float y = base - noise - s[i] * h * 0.78f;
                if (i == 0) { line.moveTo(x, y); area.moveTo(x, h); area.lineTo(x, y); }
                else { line.lineTo(x, y); area.lineTo(x, y); }
            }
            area.lineTo(w, h);
            area.closePath();
            g.setColor(Shack.alpha(Shack.CYAN, 36));
            g.fill(area);
            g.setColor(Shack.CYAN);
            g.setStroke(new BasicStroke(1.4f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(line);
            if (s[peak] > 0.15f) {
                float px = peak / (float) (s.length - 1) * w;
                g.setColor(Shack.AMBER);
                g.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, new float[]{4f, 6f}, 0f));
                g.drawLine(Math.round(px), 0, Math.round(px), h);
                g.setFont(Shack.mono(10f));
                String f = String.format(Locale.ROOT, "%.1f kHz", peak * 16.0 / (s.length - 1));
                int tx = Math.min(Math.round(px) + 5, w - g.getFontMetrics().stringWidth(f) - 4);
                g.drawString(f, tx, 12);
            }
            g.dispose();
        }
    }

    /** Fiche de l'epingle selectionnee, en surimpression sur la carte. */
    /** Ma position pour la carte : GPS du poste, sinon position d'observation (onglet Satellites) ; null si aucune. */
    private double[] myPosition() {
        Radio r = radio;
        if (r != null && r.gpsLocked() && !Double.isNaN(r.gpsLat())) return new double[]{r.gpsLat(), r.gpsLon()};
        try {
            double lat = Double.parseDouble(prefs.get("obsLat", "")), lon = Double.parseDouble(prefs.get("obsLon", ""));
            if (Math.abs(lat) <= 90 && Math.abs(lon) <= 180) return new double[]{lat, lon};
        } catch (NumberFormatException ignore) {
        }
        return null;
    }

    private final class InfoCard extends Shack.Card {
        private final JLabel title = Shack.label("", Shack.display(20f), Shack.TEXT);
        private final JLabel sub = Shack.label("", Shack.mono(11f), Shack.MUTED);
        private final JTextArea details = new JTextArea();
        private MapPanel.Marker marker;

        InfoCard() {
            super(16);
            setLayout(new BorderLayout(0, 6));
            setBorder(new EmptyBorder(12, 16, 10, 14));
            JPanel head = new JPanel(new BorderLayout());
            head.setOpaque(false);
            head.add(title, BorderLayout.NORTH);
            head.add(sub, BorderLayout.SOUTH);
            add(head, BorderLayout.NORTH);
            details.setEditable(false);
            details.setOpaque(false);
            details.setLineWrap(true);
            details.setWrapStyleWord(true);
            details.setFont(Shack.mono(11.5f));
            details.setForeground(Shack.TEXT2);
            add(details, BorderLayout.CENTER);
            JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            actions.setOpaque(false);
            JLabel web = Shack.label(Tr.t("Ouvrir sur OpenStreetMap ›"), Shack.mono(11.5f), Shack.AMBER);
            web.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            web.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { if (marker != null) openMapWeb(marker.lat, marker.lon); }
            });
            actions.add(web);
            JLabel close = Shack.label(Tr.t("     Fermer ×"), Shack.mono(11.5f), Shack.MUTED);
            close.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
            close.addMouseListener(new MouseAdapter() {
                @Override public void mouseClicked(MouseEvent e) { InfoCard.this.setVisible(false); }
            });
            actions.add(close);
            add(actions, BorderLayout.SOUTH);
            setVisible(false);
        }

        void show(MapPanel.Marker m) {
            marker = m;
            if (m == null) { setVisible(false); return; }
            title.setText(m.title);
            title.setForeground(MapPanel.markerColor(m.source, m.kind));
            sub.setText(m.subtitle + "  ·  " + logTime.format(new Date(m.time)));
            String rt = map.routeText(m);
            details.setText(rt == null ? m.details : rt + "\n" + m.details);
            setVisible(true);
            if (getParent() != null) getParent().doLayout();
            revalidate();
            repaint();
        }

        @Override
        public Dimension getPreferredSize() {
            details.setSize(380, Short.MAX_VALUE);
            int dh = details.getPreferredSize().height;
            return new Dimension(420, 92 + Math.min(dh, 160));
        }
    }

    // ------------------------------------------------------------------ Tableaux

    private static final class AprsRow {
        long time;
        String name, via, type, pos, info, tnc2, origin, mapKey;
        boolean hasPos;
    }

    private static final class AprsModel extends AbstractTableModel {
        private static final String[] COLS = {Tr.t("Heure"), Tr.t("Indicatif"), Tr.t("Type"), Tr.t("Position"), Tr.t("Informations")};
        private final List<AprsRow> rows = new ArrayList<>();
        private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

        void add(AprsRow r) {
            rows.add(0, r);
            if (rows.size() > 3000) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        void clear() { rows.clear(); fireTableDataChanged(); }

        /** Retire les lignes d'un indicatif de base (liste noire). */
        void removeCall(String base) {
            boolean changed = rows.removeIf(a -> baseCall(a.name).equals(base) || baseCall(a.via).equals(base));
            if (changed) fireTableDataChanged();
        }

        AprsRow get(int i) { return rows.get(i); }
        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int c) { return COLS[c]; }

        @Override
        public Object getValueAt(int r, int c) {
            AprsRow a = rows.get(r);
            switch (c) {
                case 0: return tf.format(new Date(a.time));
                case 1: return a.name + (a.via.isEmpty() ? "" : "  (" + a.via + ")");
                case 2: return a.type + ("TNC".equals(a.origin) ? "" : " ·");
                case 3: return a.pos;
                default: return a.info.isEmpty() ? a.tnc2 : a.info;
            }
        }
    }

    /** Les messages APRS texte entendus (miroir de la tuile du RT-950, avec en plus le destinataire). */
    private static final class AprsMsgModel extends AbstractTableModel {
        private static final String[] COLS = {Tr.t("Heure"), Tr.t("De"), Tr.t("À"), Tr.t("N°"), Tr.t("Texte")};
        private final List<String[]> rows = new ArrayList<>();

        void add(String time, String src, String to, String no, String text) {
            // une répétition du même message (réessais de l'expéditeur) : pas de nouvelle ligne
            for (String[] r : rows)
                if (r[1].equals(src) && r[2].equals(to) && r[4].equals(text) && (no.isEmpty() || r[3].equals(no))) return;
            rows.add(0, new String[]{time, src, to, no, text});
            if (rows.size() > 200) rows.remove(rows.size() - 1);
            fireTableDataChanged();
        }

        /** Retire les messages d'un indicatif de base (liste noire). */
        void removeCall(String base) {
            boolean changed = rows.removeIf(r -> baseCall(r[1]).equals(base));
            if (changed) fireTableDataChanged();
        }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int c) { return COLS[c]; }
        @Override public Object getValueAt(int r, int c) { return rows.get(r)[c]; }
    }

    private static final class DetectionModel extends AbstractTableModel {
        private static final String[] COLS = {Tr.t("Reçu (local)"), Tr.t("Type"), Tr.t("Identifiant"), Tr.t("Latitude"), Tr.t("Longitude"), Tr.t("Détails")};
        private final List<Decoders.Detection> rows = new ArrayList<>();
        private final SimpleDateFormat tf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

        void add(Decoders.Detection d) {
            rows.add(0, d);
            fireTableRowsInserted(0, 0);
        }

        void clear() {
            rows.clear();
            fireTableDataChanged();
        }

        Decoders.Detection get(int i) { return rows.get(i); }

        @Override public int getRowCount() { return rows.size(); }
        @Override public int getColumnCount() { return COLS.length; }
        @Override public String getColumnName(int c) { return COLS[c]; }

        @Override
        public Object getValueAt(int r, int c) {
            Decoders.Detection d = rows.get(r);
            switch (c) {
                case 0: return tf.format(new Date(d.receivedMs));
                case 1: return d.kind;
                case 2: return (d.id == null ? "" : d.id) + (d.count > 1 ? " ×" + d.count : "");
                case 3: return d.hasPos ? Decoders.fmt(d.lat, 5) : "";
                case 4: return d.hasPos ? Decoders.fmt(d.lon, 5) : "";
                default: return d.text.replace('\n', ' ').replace("  ", " ");
            }
        }
    }
}
