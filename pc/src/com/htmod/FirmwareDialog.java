/*
 * HTMOD Windows : fenetre « Mise a jour du firmware » (Reglages et outils) : choix du fichier firmware
 * Qualcomm (.bin APPUHDR2), test sans risque de la liaison, envoi au poste par FirmwareUpdate (protocole
 * GAIA VM Upgrade de l'appli officielle), progression, annulation et validation du nouveau firmware.
 */
package com.htmod;

import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Window;
import java.io.File;
import java.util.function.Consumer;
import java.util.prefs.Preferences;

import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import javax.swing.SwingUtilities;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;
import javax.swing.filechooser.FileNameExtensionFilter;

final class FirmwareDialog {
    private FirmwareDialog() {}

    private static JDialog open; // une seule fenetre a la fois

    static void show(Window owner, Radio radio, Preferences prefs, Consumer<String> log) {
        if (open != null) { open.toFront(); return; }
        JDialog d = new JDialog(owner, Tr.t("Mise à jour du firmware du poste"));
        open = d;
        d.setModal(false);
        d.setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        JPanel p = new JPanel();
        p.setBackground(Shack.BG);
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(new EmptyBorder(16, 18, 14, 18));

        p.add(left(Shack.label(Tr.t("MISE À JOUR DU FIRMWARE"), Shack.tracked(Shack.mono(10f), 0.14f), Shack.MUTED)));
        JLabel help = new JLabel(Tr.t("<html><body style='width:470px'>Même méthode que l'appli officielle : le fichier est envoyé ")
                + Tr.t("par la liaison Bluetooth (protocole Qualcomm GAIA « VM Upgrade »), le poste l'écrit dans sa seconde mémoire, ")
                + Tr.t("le vérifie, redémarre dessus, puis vous demande de le valider. Tant qu'il n'est pas validé, le poste peut revenir ")
                + Tr.t("à l'ancien firmware. Une coupure pendant l'envoi n'est pas grave : l'envoi reprend à la reconnexion.<br><br>")
                + Tr.t("<b>Avant de commencer :</b> poste bien chargé (plus de 50 %), près du PC, sans autre appli connectée. ")
                + Tr.t("Choisissez un firmware prévu pour <b>ce modèle</b> : le poste refuse ceux d'une autre variante. ")
                + Tr.t("Un firmware modifié vous engage : en cas de problème, l'appli officielle permet de remettre le firmware d'origine.</body></html>"));
        help.setFont(Shack.body(12f));
        help.setForeground(Shack.MUTED);
        help.setBorder(new EmptyBorder(6, 2, 10, 0));
        p.add(left(help));

        JLabel file = Shack.label(Tr.t("Aucun fichier choisi"), Shack.mono(12f), Shack.TEXT2);
        JLabel info = Shack.label(" ", Shack.mono(11.5f), Shack.MUTED);
        Shack.Key choose = new Shack.Key(Tr.t("CHOISIR UN FIRMWARE…")).font(Shack.bold(11.5f));
        p.add(left(row(choose)));
        p.add(left(pad(file)));
        p.add(left(pad(info)));

        JLabel link = Shack.label(" ", Shack.mono(11.5f), Shack.MUTED);
        p.add(left(pad(link)));

        JProgressBar bar = new JProgressBar(0, 1000);
        bar.setStringPainted(true);
        bar.setString("");
        bar.setForeground(Shack.AMBER);
        bar.setBackground(Shack.BG);
        bar.setBorderPainted(false);
        bar.setPreferredSize(new Dimension(480, 16));
        p.add(left(fill(bar)));
        JLabel stepLbl = Shack.label(" ", Shack.mono(12f), Shack.TEXT2);
        stepLbl.setBorder(new EmptyBorder(6, 2, 4, 0));
        p.add(left(stepLbl));

        Shack.Key test = new Shack.Key(Tr.t("TESTER LA LIAISON")).font(Shack.bold(12f));
        Shack.Key flash = new Shack.Key(Tr.t("FLASHER LE POSTE")).primary().font(Shack.bold(12f));
        Shack.Key abort = new Shack.Key(Tr.t("ANNULER LA MISE À JOUR")).font(Shack.bold(12f));
        Shack.Key close = new Shack.Key(Tr.t("FERMER")).font(Shack.bold(12f));
        abort.setVisible(false);
        JPanel br = new JPanel(new FlowLayout(FlowLayout.RIGHT, 8, 8));
        br.setOpaque(false);
        br.add(test);
        br.add(abort);
        br.add(close);
        br.add(flash);
        p.add(left(br));

        FirmwareUpdate.Image[] image = {null};
        FirmwareUpdate[] job = {null};

        Runnable refresh = () -> {
            boolean busy = job[0] != null && job[0].active();
            boolean on = radio.isRunning();
            link.setText(!on ? Tr.t("Poste non connecté : connectez-le d'abord (SE CONNECTER)")
                    : radio.isBle() ? Tr.t("Poste connecté en BLE : la mise à jour demande le Bluetooth classique")
                    : Tr.t("Poste connecté (Bluetooth classique)"));
            link.setForeground(!on || radio.isBle() ? Shack.AMBER : Shack.GREEN);
            choose.setEnabled(!busy);
            test.setEnabled(!busy && on && !radio.isBle());
            flash.setEnabled(!busy && on && !radio.isBle() && image[0] != null);
            abort.setVisible(busy);
            close.setText(busy ? Tr.t("RÉDUIRE") : Tr.t("FERMER"));
        };
        javax.swing.Timer tick = new javax.swing.Timer(1000, e -> refresh.run());
        tick.start();

        choose.addActionListener(e -> {
            JFileChooser fc = new JFileChooser(prefs.get("fwDir", System.getProperty("user.home")));
            fc.setDialogTitle(Tr.t("Firmware à envoyer au poste"));
            fc.setFileFilter(new FileNameExtensionFilter(Tr.t("Firmware Qualcomm (*.bin, *.firmware)"), "bin", "firmware"));
            if (fc.showOpenDialog(d) != JFileChooser.APPROVE_OPTION) return;
            File f = fc.getSelectedFile();
            prefs.put("fwDir", f.getParent() == null ? "" : f.getParent());
            try {
                image[0] = FirmwareUpdate.Image.load(f);
                FirmwareUpdate.Image im = image[0];
                file.setText(f.getName());
                file.setForeground(Shack.TEXT);
                info.setText(String.format(Tr.t("variante %s · %d partition(s) · %,d octets · MD5 %s"),
                        im.variant.isEmpty() ? "?" : im.variant, im.partitions, im.data.length, im.md5Hex()));
                info.setForeground(Shack.MUTED);
            } catch (Exception ex) {
                image[0] = null;
                file.setText(f.getName());
                file.setForeground(Shack.RED);
                info.setText(Tr.t("Fichier refusé : ") + ex.getMessage());
                info.setForeground(Shack.RED);
            }
            refresh.run();
            d.pack();
        });

        FirmwareUpdate.Listener ui = new FirmwareUpdate.Listener() {
            @Override public void onStep(String text) {
                SwingUtilities.invokeLater(() -> { stepLbl.setText(text); stepLbl.setForeground(Shack.TEXT2); });
            }

            @Override public void onProgress(double pct) {
                SwingUtilities.invokeLater(() -> {
                    bar.setValue((int) Math.round(pct * 10));
                    bar.setString(String.format("%.1f %%", pct));
                });
            }

            @Override public void onLog(String text) { log.accept(text); }

            @Override public void onAskCommit() {
                SwingUtilities.invokeLater(() -> {
                    FirmwareUpdate j = job[0];
                    if (j == null) return;
                    Object[] opts = {Tr.t("GARDER LE NOUVEAU FIRMWARE"), Tr.t("REVENIR À L'ANCIEN")};
                    int r = JOptionPane.showOptionDialog(d,
                            Tr.t("Le poste a redémarré sur le nouveau firmware.\nVérifiez qu'il fonctionne (écran, touches, réception), puis validez.\nSans validation, il reviendra à l'ancien firmware."),
                            Tr.t("Valider le nouveau firmware"), JOptionPane.YES_NO_OPTION, JOptionPane.QUESTION_MESSAGE, null, opts, opts[0]);
                    j.commit(r == 0);
                });
            }

            @Override public void onFinished(boolean ok, String message) {
                SwingUtilities.invokeLater(() -> {
                    stepLbl.setText(message);
                    stepLbl.setForeground(ok ? Shack.GREEN : Shack.RED);
                    refresh.run();
                });
            }
        };

        Runnable detach = () -> {
            if (job[0] != null) {
                radio.setFirmwareUpdate(null);
                job[0].close();
                job[0] = null;
            }
        };
        java.util.function.Supplier<FirmwareUpdate> attach = () -> {
            detach.run();
            FirmwareUpdate j = new FirmwareUpdate(image[0], radio::sendGaia, ui);
            job[0] = j;
            radio.setFirmwareUpdate(j);
            return j;
        };

        test.addActionListener(e -> {
            if (image[0] == null) {
                // le test n'a pas besoin de fichier : image vide factice non envoyee
                try {
                    FirmwareUpdate j = new FirmwareUpdate(new FirmwareUpdate.Image("test", probeImage()), radio::sendGaia, ui);
                    detach.run();
                    job[0] = j;
                    radio.setFirmwareUpdate(j);
                    j.probe();
                } catch (Exception ex) {
                    stepLbl.setText(ex.getMessage());
                }
            } else {
                attach.get().probe();
            }
            refresh.run();
        });

        flash.addActionListener(e -> {
            FirmwareUpdate.Image im = image[0];
            if (im == null) return;
            String msg = String.format(Tr.t("Envoyer %s (variante %s) au poste ?\n\nNe l'éteignez pas et gardez-le près du PC pendant l'envoi (plusieurs minutes). Le poste redémarrera, puis HTMod vous demandera de valider le nouveau firmware."),
                    im.name, im.variant.isEmpty() ? "?" : im.variant);
            if (JOptionPane.showConfirmDialog(d, msg, Tr.t("Flasher le poste"), JOptionPane.OK_CANCEL_OPTION,
                    JOptionPane.WARNING_MESSAGE) != JOptionPane.OK_OPTION) return;
            bar.setValue(0);
            bar.setString("0.0 %");
            attach.get().start();
            refresh.run();
        });

        abort.addActionListener(e -> {
            FirmwareUpdate j = job[0];
            if (j == null) return;
            if (JOptionPane.showConfirmDialog(d, Tr.t("Annuler la mise à jour ? Le poste garde son firmware actuel."),
                    Tr.t("Annuler"), JOptionPane.YES_NO_OPTION) == JOptionPane.YES_OPTION) j.abort();
        });

        Runnable doClose = () -> {
            if (job[0] != null && job[0].active()) { d.setVisible(false); return; } // la mise a jour continue
            tick.stop();
            detach.run();
            open = null;
            d.dispose();
        };
        close.addActionListener(e -> doClose.run());
        d.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosing(java.awt.event.WindowEvent e) { doClose.run(); }
        });
        // fenetre reduite pendant une mise a jour : on la rouvre pour la validation ou le resultat
        javax.swing.Timer reopen = new javax.swing.Timer(500, e -> {
            if (!d.isVisible() && open == d && (job[0] == null || !job[0].active()
                    || job[0].state() == FirmwareUpdate.State.COMMIT)) d.setVisible(true);
        });
        reopen.start();
        d.addWindowListener(new java.awt.event.WindowAdapter() {
            @Override public void windowClosed(java.awt.event.WindowEvent e) { reopen.stop(); }
        });

        d.setContentPane(p);
        refresh.run();
        d.pack();
        d.setLocationRelativeTo(owner);
        d.setVisible(true);
    }

    /** Plus petit conteneur APPUHDR2 valide : sert seulement d'objet pour le test de liaison (rien n'est envoye). */
    private static byte[] probeImage() {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        section(o, "APPUHDR2", "TESTTEST".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        section(o, "PARTDATA", new byte[4]);
        section(o, "APPUPFTR", new byte[0x80]);
        return o.toByteArray();
    }

    private static void section(java.io.ByteArrayOutputStream o, String tag, byte[] body) {
        o.writeBytes(tag.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        o.write(body.length >>> 24);
        o.write(body.length >>> 16);
        o.write(body.length >>> 8);
        o.write(body.length);
        o.writeBytes(body);
    }

    private static JComponent left(JComponent c) {
        c.setAlignmentX(Component.LEFT_ALIGNMENT);
        return c;
    }

    private static JComponent fill(JComponent c) {
        c.setMaximumSize(new Dimension(Integer.MAX_VALUE, 18));
        return c;
    }

    private static JComponent pad(JComponent c) {
        c.setBorder(new EmptyBorder(2, 2, 2, 0));
        return c;
    }

    private static JPanel row(JComponent... cs) {
        JPanel r = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 4));
        r.setOpaque(false);
        for (JComponent c : cs) r.add(c);
        return r;
    }
}
