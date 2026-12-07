/*
 * HTMod RÉSEAU : l'onglet RÉSEAU. Saisie du serveur MySQL / MariaDB (adresse, port, base, utilisateur,
 * mot de passe) et du nom de table, génération du SQL de création des tables (à importer dans phpMyAdmin),
 * test de la connexion et interrupteur d'activation de la collecte. Les décodages de toutes les radios
 * connectées sont ensuite insérés en direct (voir Net.java).
 *
 * En dessous, « RÉCEPTIONS DU RÉSEAU » LIT la base : les dernières lignes APRS / POCSAG / SSTV insérées
 * par toutes les radios du réseau, rafraîchies toutes les 10 s (quand l'onglet est affiché) ou au bouton
 * RAFRAÎCHIR ; double-clic sur une ligne SSTV pour voir l'image stockée.
 */
package com.htmod;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Frame;
import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.border.EmptyBorder;

final class NetPanel extends JPanel {
    private final Net net;
    private final Frame owner;
    private final File outDir;

    private final JTextField hostField = Shack.field("", 22);
    private final JTextField portField = Shack.field("3306", 6);
    private final JTextField baseField = Shack.field("", 16);
    private final JTextField userField = Shack.field("", 16);
    private final JPasswordField passField = new JPasswordField(16);
    private final JTextField tableField = Shack.field("htmod", 16);
    private final Shack.Switch onSw;
    private final JLabel status;

    // --- Lecture de la base : « Réceptions du réseau » ---
    private static final String[] KINDS = {"aprs", "pocsag", "sstv"};
    private static final String[][] COLS = {
        {"heure", "radio", "indicatif", "type", "position", "info"},
        {"heure", "radio", "ric", "fonction", "débit", "type", "message"},
        {"heure", "radio", "mode", "taille", "état"},
    };
    private int kind;                                     // 0 = APRS, 1 = POCSAG, 2 = SSTV
    private final javax.swing.table.DefaultTableModel rowsModel =
            new javax.swing.table.DefaultTableModel(COLS[0], 0) {
                @Override public boolean isCellEditable(int r, int c) { return false; }
            };
    private final javax.swing.JTable rowsTable = new javax.swing.JTable(rowsModel);
    private final java.util.List<Long> rowIds = new java.util.ArrayList<>();   // id SQL de chaque ligne affichée
    private final JLabel rowsInfo = Shack.label(" ", Shack.mono(11.5f), Shack.MUTED);
    private final javax.swing.Timer refreshTimer = new javax.swing.Timer(10_000, e -> refreshRows(false));
    private volatile boolean reading;                     // une seule lecture à la fois

    NetPanel(Net net, Frame owner, File outDir) {
        super(new BorderLayout(0, 10));
        this.net = net;
        this.owner = owner;
        this.outDir = outDir;
        setOpaque(false);

        hostField.setText(net.host());
        portField.setText(String.valueOf(net.port()));
        baseField.setText(net.base());
        userField.setText(net.user());
        passField.setText(net.pass());
        passField.setFont(Shack.body(13f));
        tableField.setText(net.rawTable());
        onSw = new Shack.Switch(Tr.t("Collecte réseau active"), net.enabled());

        JPanel col = new JPanel();
        col.setOpaque(false);
        col.setLayout(new BoxLayout(col, BoxLayout.Y_AXIS));

        col.add(left(Shack.label(Tr.t("STOCKAGE RÉSEAU (MySQL / MariaDB · phpMyAdmin)"),
                Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED)));
        col.add(Box.createVerticalStrut(4));
        col.add(left(Shack.label(Tr.t("Les décodages de toutes les radios connectées (APRS, POCSAG, images SSTV) "
                + "sont enregistrés dans la base."), Shack.mono(12f), Shack.TEXT2)));
        col.add(Box.createVerticalStrut(12));

        Shack.Card form = new Shack.Card(16);
        form.setLayout(new BoxLayout(form, BoxLayout.Y_AXIS));
        form.add(field(Tr.t("Adresse du serveur"), hostField, Tr.t("nom d'hôte ou IP, ex. 192.168.1.20 ou monserveur.fr")));
        form.add(field(Tr.t("Port"), portField, "3306"));
        form.add(field(Tr.t("Base de données"), baseField, Tr.t("nom de la base déjà créée dans phpMyAdmin")));
        form.add(field(Tr.t("Utilisateur"), userField, null));
        form.add(field(Tr.t("Mot de passe"), passField, null));
        form.add(field(Tr.t("Nom de table"), tableField, Tr.t("préfixe : crée <nom>_aprs, <nom>_pocsag, <nom>_sstv")));
        form.setAlignmentX(Component.LEFT_ALIGNMENT);
        col.add(form);
        col.add(Box.createVerticalStrut(12));

        JPanel btns = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        btns.setOpaque(false);
        btns.setAlignmentX(Component.LEFT_ALIGNMENT);
        btns.setMaximumSize(new Dimension(Integer.MAX_VALUE, 46));
        Shack.Key sqlKey = new Shack.Key(Tr.t("GÉNÉRER LE SQL (CRÉATION)")).font(Shack.bold(12f));
        sqlKey.setPreferredSize(new Dimension(240, 38));
        sqlKey.addActionListener(e -> showSql());
        btns.add(sqlKey);
        Shack.Key testKey = new Shack.Key(Tr.t("TESTER LA CONNEXION")).font(Shack.bold(12f));
        testKey.setPreferredSize(new Dimension(210, 38));
        testKey.addActionListener(e -> testConn());
        btns.add(testKey);
        col.add(btns);
        col.add(Box.createVerticalStrut(10));

        onSw.setAlignmentX(Component.LEFT_ALIGNMENT);
        onSw.addActionListener(e -> {
            apply();
            net.setEnabled(onSw.isOn());
            refreshStatus();
        });
        col.add(left(onSw));
        col.add(Box.createVerticalStrut(8));
        status = Shack.label(" ", Shack.mono(12f), Shack.MUTED);
        col.add(left(status));

        add(col, BorderLayout.NORTH);
        add(viewer(), BorderLayout.CENTER);
        refreshStatus();

        // Rafraîchissement automatique quand l'onglet est affiché (et première lecture à l'ouverture).
        addHierarchyListener(e -> {
            if (isShowing()) { refreshTimer.start(); refreshRows(false); }
            else refreshTimer.stop();
        });
    }

    /** La vue « Réceptions du réseau » : lecture des dernières lignes de la base (toutes les radios). */
    private JComponent viewer() {
        JPanel wrap = new JPanel(new BorderLayout(0, 6));
        wrap.setOpaque(false);
        wrap.setBorder(new EmptyBorder(14, 0, 0, 0));

        JPanel head = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 0));
        head.setOpaque(false);
        head.add(Shack.label(Tr.t("RÉCEPTIONS DU RÉSEAU (toutes les radios)"),
                Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED));
        Shack.choice(head, new String[]{"APRS", "POCSAG", "SSTV"}, 0, i -> {
            kind = i;
            rowsModel.setDataVector(new Object[0][], COLS[kind]);
            rowIds.clear();
            refreshRows(true);
        });
        Shack.Key refreshKey = new Shack.Key(Tr.t("RAFRAÎCHIR")).font(Shack.bold(11.5f));
        refreshKey.setPreferredSize(new Dimension(130, 32));
        refreshKey.addActionListener(e -> refreshRows(true));
        head.add(refreshKey);
        head.add(rowsInfo);
        wrap.add(head, BorderLayout.NORTH);

        Shack.styleTable(rowsTable, 0, 2);
        rowsTable.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override public void mouseClicked(java.awt.event.MouseEvent e) {
                if (e.getClickCount() == 2 && kind == 2) showSstv(rowsTable.rowAtPoint(e.getPoint()));
            }
        });
        wrap.add(Shack.scroll(rowsTable), BorderLayout.CENTER);
        return wrap;
    }

    /** Relit les dernières lignes de la base (fil de travail) et remplit le tableau (fil graphique). */
    private void refreshRows(boolean manual) {
        if (reading) return;
        if (net.host().isEmpty() || net.base().isEmpty()) {
            if (manual) rowsInfo.setText(Tr.t("Renseignez le serveur et la base."));
            return;
        }
        reading = true;
        if (manual) rowsInfo.setText(Tr.t("Lecture…"));
        final int k = kind;
        new Thread(() -> {
            try {
                java.util.List<Object[]> rows = net.readRows(KINDS[k], 200);
                SwingUtilities.invokeLater(() -> {
                    if (k != kind) return;                       // l'utilisateur a changé de vue entre-temps
                    java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("dd/MM HH:mm:ss");
                    rowIds.clear();
                    Object[][] data = new Object[rows.size()][];
                    for (int i = 0; i < rows.size(); i++) {
                        Object[] r = rows.get(i);
                        rowIds.add(((Number) r[0]).longValue());
                        String when = r[1] instanceof java.util.Date ? df.format((java.util.Date) r[1]) : String.valueOf(r[1]);
                        if (k == 0) {                            // aprs : id,recu,radio,indicatif,type,lat,lon,info
                            String pos = r[5] != null && r[6] != null
                                    ? String.format(java.util.Locale.ROOT, "%.5f, %.5f",
                                            ((Number) r[5]).doubleValue(), ((Number) r[6]).doubleValue()) : "";
                            data[i] = new Object[]{when, s(r[2]), s(r[3]), s(r[4]), pos, s(r[7])};
                        } else if (k == 1) {                     // pocsag : id,recu,radio,ric,fonction,debit,type,message
                            data[i] = new Object[]{when, s(r[2]), s(r[3]), s(r[4]), s(r[5]), s(r[6]),
                                    s(r[7]).replace('\n', ' ')};
                        } else {                                 // sstv : id,recu,radio,mode,largeur,hauteur,complete
                            boolean ok = r[6] instanceof Number && ((Number) r[6]).intValue() != 0;
                            data[i] = new Object[]{when, s(r[2]), s(r[3]), s(r[4]) + "×" + s(r[5]),
                                    ok ? Tr.t("complète") : Tr.t("partielle")};
                        }
                    }
                    rowsModel.setDataVector(data, COLS[k]);
                    rowsInfo.setText(rows.size() + Tr.t(" ligne(s) · ") + df.format(new java.util.Date())
                            + (k == 2 ? Tr.t("  (double-clic : voir l'image)") : ""));
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> rowsInfo.setText(Tr.t("Lecture impossible : ") + e.getMessage()));
            } finally {
                reading = false;
            }
        }, "htmod-net-read").start();
    }

    private static String s(Object o) { return o == null ? "" : String.valueOf(o); }

    /** Double-clic sur une ligne SSTV : charge l'image depuis la base et l'affiche (agrandie ×3). */
    private void showSstv(int viewRow) {
        if (viewRow < 0 || viewRow >= rowIds.size()) return;
        long id = rowIds.get(rowsTable.convertRowIndexToModel(viewRow));
        new Thread(() -> {
            try {
                byte[] png = net.readSstvImage(id);
                java.awt.image.BufferedImage img = png == null ? null
                        : javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
                SwingUtilities.invokeLater(() -> {
                    if (img == null) { rowsInfo.setText(Tr.t("Pas d'image stockée pour cette ligne.")); return; }
                    JDialog dlg = new JDialog(owner, "SSTV · " + id, java.awt.Dialog.ModalityType.MODELESS);
                    JLabel pic = new JLabel(new javax.swing.ImageIcon(
                            img.getScaledInstance(img.getWidth() * 3, img.getHeight() * 3, java.awt.Image.SCALE_SMOOTH)));
                    pic.setBorder(new EmptyBorder(10, 10, 10, 10));
                    dlg.setContentPane(pic);
                    dlg.pack();
                    dlg.setLocationRelativeTo(owner);
                    dlg.setVisible(true);
                });
            } catch (Exception e) {
                SwingUtilities.invokeLater(() -> rowsInfo.setText(Tr.t("Lecture impossible : ") + e.getMessage()));
            }
        }, "htmod-net-img").start();
    }

    /** Lit les champs dans Net (et les persiste). */
    private void apply() {
        net.setHost(hostField.getText());
        try { net.setPort(Integer.parseInt(portField.getText().trim())); } catch (NumberFormatException ignore) { }
        net.setBase(baseField.getText());
        net.setUser(userField.getText());
        net.setPass(new String(passField.getPassword()));
        net.setTable(tableField.getText());
    }

    private void refreshStatus() {
        if (net.enabled())
            status.setText(Tr.t("Collecte active → ") + net.host() + "/" + net.base() + "  (tables « " + net.table() + "_* »)");
        else
            status.setText(Tr.t("Collecte arrêtée. Importez d'abord le SQL dans phpMyAdmin, puis activez."));
    }

    private void testConn() {
        apply();
        status.setText(Tr.t("Test en cours…"));
        new Thread(() -> {
            String err = net.test();
            SwingUtilities.invokeLater(() -> status.setText(err == null
                    ? Tr.t("Connexion OK : serveur joignable et identifiants acceptés.")
                    : Tr.t("Connexion : ") + err));
        }, "htmod-net-test").start();
    }

    private void showSql() {
        apply();
        String sql = net.createSql();
        JTextArea area = new JTextArea(sql, 22, 72);
        area.setEditable(false);
        area.setFont(Shack.mono(12.5f));
        area.setCaretPosition(0);
        JDialog dlg = new JDialog(owner, Tr.t("SQL de création des tables"), java.awt.Dialog.ModalityType.MODELESS);
        JPanel root = new JPanel(new BorderLayout(0, 10));
        root.setBorder(new EmptyBorder(12, 12, 12, 12));
        root.add(new JLabel("<html>" + Tr.t("Copiez ce SQL dans phpMyAdmin (onglet <b>SQL</b> de votre base), ou enregistrez-le "
                + "en fichier .sql puis <b>Importer</b>.") + "</html>"), BorderLayout.NORTH);
        root.add(new JScrollPane(area), BorderLayout.CENTER);
        JPanel bar = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 0));
        Shack.Key save = new Shack.Key(Tr.t("ENREGISTRER .SQL…")).primary().font(Shack.bold(12f));
        save.setPreferredSize(new Dimension(190, 36));
        save.addActionListener(e -> saveSql(sql));
        Shack.Key close = new Shack.Key(Tr.t("FERMER")).font(Shack.bold(12f));
        close.setPreferredSize(new Dimension(110, 36));
        close.addActionListener(e -> dlg.dispose());
        bar.add(save);
        bar.add(close);
        root.add(bar, BorderLayout.SOUTH);
        dlg.setContentPane(root);
        dlg.pack();
        dlg.setLocationRelativeTo(owner);
        dlg.setVisible(true);
    }

    private void saveSql(String sql) {
        outDir.mkdirs();
        File f = new File(outDir, net.table() + "_reseau.sql");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
            w.write(sql);
            status.setText(Tr.t("SQL enregistré : ") + f.getAbsolutePath());
        } catch (Exception e) {
            status.setText(Tr.t("Enregistrement impossible : ") + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ petits helpers de mise en page

    private JComponent field(String label, JComponent input, String hint) {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        row.setOpaque(false);
        row.setAlignmentX(Component.LEFT_ALIGNMENT);
        JLabel l = Shack.label(label, Shack.mono(12.5f), Shack.MUTED);
        l.setPreferredSize(new Dimension(150, 24));
        row.add(l);
        row.add(input);
        if (hint != null) row.add(Shack.label(hint, Shack.mono(11.5f), Shack.MUTED));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 40));
        return row;
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }
}
