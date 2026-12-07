/*
 * HTMod RÉSEAU : l'onglet RÉSEAU. Saisie du serveur MySQL / MariaDB (adresse, port, base, utilisateur,
 * mot de passe) et du nom de table, génération du SQL de création des tables (à importer dans phpMyAdmin),
 * test de la connexion et interrupteur d'activation de la collecte. Les décodages de toutes les radios
 * connectées sont ensuite insérés en direct (voir Net.java).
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
        col.add(Box.createVerticalGlue());

        add(col, BorderLayout.NORTH);
        refreshStatus();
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
