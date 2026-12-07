/*
 * HTMOD Windows : calque « couverture APRS » de la carte.
 *  - Relie les stations APRS les plus eloignees (enveloppe convexe) pour montrer l'etendue couverte.
 *  - Met en evidence la plus grande portee (les deux stations les plus distantes) et affiche le nombre
 *    de stations, cette portee maximale (km) et la surface approximative de l'enveloppe (km2).
 */
package com.htmod;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.awt.geom.Point2D;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class CoverageLayer implements MapPanel.Overlay {
    private final MapPanel map;
    private volatile boolean on;

    CoverageLayer(MapPanel map) { this.map = map; }

    boolean isOn() { return on; }

    void setOn(boolean v) { on = v; map.repaint(); }

    @Override
    public void paint(Graphics2D g, MapPanel m) {
        if (!on) return;
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

        // une enveloppe par radio, chacune dans la couleur de ses epingles
        Color c660 = m.isNight() ? new Color(90, 220, 255) : new Color(0, 130, 190);
        int row = 0;
        if (m.sourceShown(0)) paintOne(g, m, 0, "RT-660", c660, row++);
        if (m.sourceShown(1)) paintOne(g, m, 1, "RT-950", Shack.AMBER, row);
    }

    private void paintOne(Graphics2D g, MapPanel m, int source, String radio, Color line, int row) {
        List<double[]> pts = m.pointsOfKind(MapPanel.KIND_APRS, source);
        if (pts.size() < 2) { legend(g, radio, line, pts.size(), 0, 0, row); return; }

        // Projection ecran de chaque station (l'enveloppe est calculee dans le plan de la carte).
        List<Point2D.Double> sp = new ArrayList<>(pts.size());
        for (double[] p : pts) sp.add(m.toScreen(p[0], p[1]));
        int[] hull = hullIndices(sp);

        // Polygone de l'enveloppe.
        Path2D p = new Path2D.Double();
        for (int i = 0; i < hull.length; i++) {
            Point2D.Double c = sp.get(hull[i]);
            if (i == 0) p.moveTo(c.x, c.y); else p.lineTo(c.x, c.y);
        }
        if (hull.length >= 3) p.closePath();

        g.setColor(Shack.alpha(line, 45));
        if (hull.length >= 3) g.fill(p);
        g.setColor(Shack.alpha(line, 230));
        g.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10f, new float[]{10f, 6f}, 0f));
        g.draw(p);

        // Sommets de l'enveloppe.
        for (int idx : hull) {
            Point2D.Double c = sp.get(idx);
            int x = (int) Math.round(c.x), y = (int) Math.round(c.y);
            g.setColor(Shack.BG);
            g.fillOval(x - 5, y - 5, 10, 10);
            g.setColor(line);
            g.fillOval(x - 3, y - 3, 6, 6);
        }

        // Plus grande portee : les deux stations les plus eloignees (sur l'enveloppe).
        double maxKm = 0;
        int a = -1, b = -1;
        for (int i = 0; i < hull.length; i++)
            for (int j = i + 1; j < hull.length; j++) {
                double[] pi = pts.get(hull[i]), pj = pts.get(hull[j]);
                double d = km(pi[0], pi[1], pj[0], pj[1]);
                if (d > maxKm) { maxKm = d; a = hull[i]; b = hull[j]; }
            }
        if (a >= 0) {
            Point2D.Double ca = sp.get(a), cb = sp.get(b);
            g.setColor(Shack.alpha(Shack.BG, 150));
            g.setStroke(new BasicStroke(5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double(ca.x, ca.y, cb.x, cb.y));
            g.setColor(line);
            g.setStroke(new BasicStroke(2.5f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g.draw(new java.awt.geom.Line2D.Double(ca.x, ca.y, cb.x, cb.y));
            String t = String.format(Locale.ROOT, "%.0f km", maxKm);
            g.setFont(Shack.monoBold(11f));
            FontMetrics fm = g.getFontMetrics();
            int mx = (int) Math.round((ca.x + cb.x) / 2), my = (int) Math.round((ca.y + cb.y) / 2);
            int tw = fm.stringWidth(t) + 10;
            g.setColor(Shack.alpha(Shack.BG, 210));
            g.fillRoundRect(mx - tw / 2, my - 9, tw, 18, 8, 8);
            g.setColor(line);
            g.drawString(t, mx - tw / 2 + 5, my + 4);
        }

        legend(g, radio, line, pts.size(), maxKm, areaKm2(pts, hull), row);
    }

    private void legend(Graphics2D g, String radio, Color line, int n, double maxKm, double areaKm2, int row) {
        String s = n < 2 ? String.format(Locale.ROOT, Tr.t("COUVERTURE APRS %s · au moins 2 stations requises"), radio)
                : String.format(Locale.ROOT, Tr.t("COUVERTURE APRS %s · %d stations · portée max %.0f km · ~%s km²"),
                        radio, n, maxKm, group(areaKm2));
        g.setFont(Shack.mono(11f));
        FontMetrics fm = g.getFontMetrics();
        int tw = fm.stringWidth(s), x = 12, y = 52 + row * 28, w = tw + 34; // sous la barre de recherche d'indicatif
        g.setColor(Shack.alpha(Shack.BG, 210));
        g.fillRoundRect(x, y, w, 24, 10, 10);
        g.setColor(line);                       // pastille de la couleur de cette radio
        g.fillOval(x + 10, y + 8, 8, 8);
        g.setColor(Shack.TEXT2);
        g.drawString(s, x + 24, y + 16);
    }

    private static String group(double v) {
        long n = Math.round(v);
        String s = Long.toString(n);
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (i > 0 && (s.length() - i) % 3 == 0) b.append(' ');
            b.append(s.charAt(i));
        }
        return b.toString();
    }

    /** Surface de l'enveloppe en km2 (projection equirectangulaire autour de la latitude moyenne). */
    private static double areaKm2(List<double[]> pts, int[] hull) {
        if (hull.length < 3) return 0;
        double lat0 = 0;
        for (int idx : hull) lat0 += pts.get(idx)[0];
        lat0 /= hull.length;
        double kx = 111.320 * Math.cos(Math.toRadians(lat0)), ky = 110.574;
        double area = 0;
        for (int i = 0; i < hull.length; i++) {
            double[] p1 = pts.get(hull[i]), p2 = pts.get(hull[(i + 1) % hull.length]);
            double x1 = p1[1] * kx, y1 = p1[0] * ky, x2 = p2[1] * kx, y2 = p2[0] * ky;
            area += x1 * y2 - x2 * y1;
        }
        return Math.abs(area) / 2;
    }

    /** Distance orthodromique (km). */
    static double km(double la1, double lo1, double la2, double lo2) {
        double R = 6371.0088;
        double dla = Math.toRadians(la2 - la1), dlo = Math.toRadians(lo2 - lo1);
        double s = Math.sin(dla / 2) * Math.sin(dla / 2)
                + Math.cos(Math.toRadians(la1)) * Math.cos(Math.toRadians(la2)) * Math.sin(dlo / 2) * Math.sin(dlo / 2);
        return 2 * R * Math.asin(Math.min(1, Math.sqrt(s)));
    }

    /** Enveloppe convexe (chaine monotone d'Andrew) ; indices dans l'ordre du contour. */
    private static int[] hullIndices(List<Point2D.Double> p) {
        int n = p.size();
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, (i, j) -> p.get(i).x != p.get(j).x
                ? Double.compare(p.get(i).x, p.get(j).x) : Double.compare(p.get(i).y, p.get(j).y));
        int[] h = new int[2 * n];
        int k = 0;
        for (int ii = 0; ii < n; ii++) {
            int i = idx[ii];
            while (k >= 2 && cross(p.get(h[k - 2]), p.get(h[k - 1]), p.get(i)) <= 0) k--;
            h[k++] = i;
        }
        int lower = k + 1;
        for (int ii = n - 2; ii >= 0; ii--) {
            int i = idx[ii];
            while (k >= lower && cross(p.get(h[k - 2]), p.get(h[k - 1]), p.get(i)) <= 0) k--;
            h[k++] = i;
        }
        return Arrays.copyOf(h, Math.max(1, k - 1)); // le dernier point est le premier : on l'enleve
    }

    private static double cross(Point2D.Double o, Point2D.Double a, Point2D.Double b) {
        return (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x);
    }
}
