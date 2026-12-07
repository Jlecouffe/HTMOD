/*
 * HTMOD Windows : onglet MÉTÉO 433 (equivalent de la tuile Android « Sonde météo domestique ») : derniere mesure de
 * chaque capteur 433 MHz entendu (une carte par capteur), etat du decodage et reglage du poste.
 */
package com.htmod;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridLayout;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.border.EmptyBorder;

final class Meteo433Panel extends JPanel {
    private final Map<String, Decoders.Detection> last = new LinkedHashMap<>();
    private final JPanel grid = new JPanel(new GridLayout(0, 3, 12, 12));
    private final JLabel empty = Shack.label(Tr.t("Aucun capteur reçu pour l'instant."), Shack.body(13f), Shack.MUTED);
    private final Shack.Chip state = new Shack.Chip();
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm:ss", Locale.ROOT);

    Meteo433Panel() {
        super(new BorderLayout(0, 12));
        setOpaque(false);
        JPanel head = new JPanel(new BorderLayout());
        head.setOpaque(false);
        head.add(Shack.label(Tr.t("SONDES MÉTÉO DOMESTIQUES 433 MHz"), Shack.tracked(Shack.mono(11f), 0.16f), Shack.MUTED), BorderLayout.WEST);
        JPanel st = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.RIGHT, 0, 0));
        st.setOpaque(false);
        st.add(state);
        head.add(st, BorderLayout.EAST);
        add(head, BorderLayout.NORTH);

        grid.setOpaque(false);
        JPanel body = new JPanel();
        body.setOpaque(false);
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        empty.setAlignmentX(Component.LEFT_ALIGNMENT);
        empty.setBorder(new EmptyBorder(4, 4, 8, 0));
        body.add(empty);
        grid.setAlignmentX(Component.LEFT_ALIGNMENT);
        body.add(grid);
        body.add(Box.createVerticalStrut(14));
        Shack.Card help = new Shack.Card(16);
        help.setLayout(new BorderLayout(0, 6));
        help.setBorder(new EmptyBorder(12, 16, 12, 16));
        help.add(Shack.label(Tr.t("RÉGLAGE DU POSTE"), Shack.tracked(Shack.mono(10.5f), 0.16f), Shack.MUTED), BorderLayout.NORTH);
        JLabel txt = new JLabel("<html><body style='width:760px'>"
                + esc(Tr.t("1. Mettez le poste en AM sur la fréquence du capteur (433,92 MHz en général) et nommez le canal « 433 » ou « Météo » : le décodage démarre tout seul.")) + "<br>"
                + esc(Tr.t("2. Les capteurs dérivent souvent de 20 à 100 kHz : repérez leur salve avec le BANDSCOPE et réglez le canal sur cette fréquence.")) + "<br>"
                + esc(Tr.t("3. Squelch au plus bas : un capteur émet une courte salve toutes les 30 à 60 secondes.")) + "<br><br>"
                + esc(Tr.t("Capteurs reconnus : Oregon Scientific, Hideki / TFA / Cresta, Nexus, Rubicson, Solight, Prologue, ThermoPro, inFactory, Esperanza, Auriol, Alecto, Fine Offset / Telldus, LaCrosse TX141, Ambient F007TH. Les capteurs à modulation FSK ne sont pas reçus en AM."))
                + "</body></html>");
        txt.setFont(Shack.body(12.5f));
        txt.setForeground(Shack.TEXT2);
        help.add(txt, BorderLayout.CENTER);
        help.setAlignmentX(Component.LEFT_ALIGNMENT);
        help.setMaximumSize(new Dimension(Integer.MAX_VALUE, help.getPreferredSize().height));
        body.add(help);
        body.add(Box.createVerticalGlue());
        JPanel wrap = new JPanel(new BorderLayout());
        wrap.setOpaque(false);
        wrap.add(body, BorderLayout.NORTH);
        add(Shack.scroll(wrap), BorderLayout.CENTER);
        setActive(false, false);
    }

    private static String esc(String s) { return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;"); }

    /** Etat du decodage : actif (canal « 433 » / « Météo »), ou bloque par un mode force SARSAT / sonde. */
    void setActive(boolean active, boolean forcedOther) {
        if (active) state.set(Tr.t("DÉCODAGE SONDES MÉTÉO 433 MHz"), Shack.AMBER, Shack.TEXT);
        else if (forcedOther) state.set(Tr.t("MODE FORCÉ ACTIF : REMETTEZ AUTO"), Shack.RED, Shack.TEXT);
        else state.set(Tr.t("EN ATTENTE D'UN CANAL « 433 » OU « MÉTÉO »"), Shack.MUTED, Shack.TEXT2);
    }

    /** Nouvelle mesure (fil Swing). */
    void add(Decoders.Detection d) {
        last.remove(d.id);
        Map<String, Decoders.Detection> m = new LinkedHashMap<>();
        m.put(d.id, d); // le plus recent en tete
        m.putAll(last);
        last.clear();
        last.putAll(m);
        rebuild();
    }

    void clear() {
        last.clear();
        rebuild();
    }

    private void rebuild() {
        grid.removeAll();
        for (Decoders.Detection d : last.values()) grid.add(card(d));
        empty.setVisible(last.isEmpty());
        grid.revalidate();
        grid.repaint();
    }

    private JComponent card(Decoders.Detection d) {
        Shack.Card c = new Shack.Card(14);
        c.setLayout(new BorderLayout(0, 4));
        c.setBorder(new EmptyBorder(10, 14, 12, 14));
        JPanel top = new JPanel(new BorderLayout(8, 0));
        top.setOpaque(false);
        top.add(Shack.label(d.id == null ? "" : d.id, Shack.bold(13f), Shack.AMBER), BorderLayout.CENTER);
        top.add(Shack.label(tf.format(new Date(d.receivedMs)) + (d.count > 1 ? "  ×" + d.count : ""), Shack.mono(11f), Shack.MUTED), BorderLayout.EAST);
        c.add(top, BorderLayout.NORTH);
        JLabel v = Shack.label(d.text == null ? "" : d.text, Shack.display(26f), Shack.TEXT);
        v.setBorder(BorderFactory.createEmptyBorder(2, 0, 0, 0));
        c.add(v, BorderLayout.CENTER);
        return c;
    }

    int count() { return last.size(); }
}
