package com.fliphelper;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JPanel;
import net.runelite.client.ui.ColorScheme;

/**
 * Pieni hintakäyrä ehdotetulle itemille: tunnin 5 min -pisteet (vihreä = ylin/myyntipuoli, punainen = alin/ostopuoli)
 * sekä ehdotetun osto- ja myyntihinnan vaakaviivat. Alla yksi tilastorivi.
 */
final class PriceChart extends JPanel
{
    private static final int POINTS = 72; // 6 h
    private static final Color HIGH = new Color(80, 220, 100);
    private static final Color LOW = new Color(235, 75, 75);
    private static final Color BUY = new Color(90, 180, 255);
    private static final Color SELL = new Color(255, 190, 50);

    private List<PricePoint> points = new ArrayList<>();
    private long buyPrice;
    private long sellPrice;
    private String statsText = "";

    PriceChart()
    {
        setOpaque(false);
        setPreferredSize(new Dimension(100, 96));
        setMinimumSize(new Dimension(100, 96));
        setMaximumSize(new Dimension(Integer.MAX_VALUE, 96));
    }

    void setData(List<PricePoint> pts, long buy, long sell, long volume1h)
    {
        List<PricePoint> win = new ArrayList<>();
        if (pts != null)
        {
            for (int i = Math.max(0, pts.size() - POINTS); i < pts.size(); i++)
            {
                win.add(pts.get(i));
            }
        }
        this.points = win;
        this.buyPrice = buy;
        this.sellPrice = sell;
        long lo = Long.MAX_VALUE;
        long hi = 0L;
        for (PricePoint p : win)
        {
            if (p.getAvgLow() > 0)
            {
                lo = Math.min(lo, p.getAvgLow());
            }
            if (p.getAvgHigh() > 0)
            {
                hi = Math.max(hi, p.getAvgHigh());
            }
        }
        this.statsText = (lo == Long.MAX_VALUE || hi == 0L)
                ? ""
                : "6 h: alin " + compact(lo) + " · ylin " + compact(hi) + " · " + volume1h + " kauppaa/h";
        repaint();
    }

    void clear()
    {
        setData(null, 0, 0, 0);
    }

    static String compact(long v)
    {
        if (v >= 10_000_000L)
        {
            return String.format(java.util.Locale.ROOT, "%.1fM", v / 1_000_000.0);
        }
        if (v >= 1_000_000L)
        {
            return String.format(java.util.Locale.ROOT, "%.2fM", v / 1_000_000.0);
        }
        if (v >= 10_000L)
        {
            return String.format(java.util.Locale.ROOT, "%.1fK", v / 1000.0);
        }
        return Long.toString(v);
    }

    @Override
    protected void paintComponent(Graphics g)
    {
        super.paintComponent(g);
        if (points.size() < 2)
        {
            return;
        }
        Graphics2D g2 = (Graphics2D) g.create();
        try
        {
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            int textH = 14;
            int ch = h - textH - 2;
            g2.setColor(ColorScheme.DARKER_GRAY_COLOR);
            g2.fillRect(0, 0, w, ch);
            g2.setColor(ColorScheme.MEDIUM_GRAY_COLOR);
            g2.drawRect(0, 0, w - 1, ch - 1);

            long lo = Long.MAX_VALUE;
            long hi = 0L;
            for (PricePoint p : points)
            {
                if (p.getAvgLow() > 0)
                {
                    lo = Math.min(lo, p.getAvgLow());
                }
                if (p.getAvgHigh() > 0)
                {
                    hi = Math.max(hi, p.getAvgHigh());
                }
            }
            if (buyPrice > 0)
            {
                lo = Math.min(lo, buyPrice);
            }
            if (sellPrice > 0)
            {
                hi = Math.max(hi, sellPrice);
            }
            if (lo == Long.MAX_VALUE || hi <= lo)
            {
                return;
            }
            double pad = (hi - lo) * 0.08;
            double min = lo - pad;
            double max = hi + pad;
            int n = points.size();

            drawLevel(g2, buyPrice, min, max, w, ch, BUY);
            drawLevel(g2, sellPrice, min, max, w, ch, SELL);
            drawSeries(g2, true, min, max, w, ch, n, HIGH);
            drawSeries(g2, false, min, max, w, ch, n, LOW);

            g2.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 9));
            g2.setColor(ColorScheme.LIGHT_GRAY_COLOR);
            FontMetrics fm = g2.getFontMetrics();
            g2.drawString(statsText, 0, h - (textH - fm.getAscent()) / 2 - 2);
        }
        finally
        {
            g2.dispose();
        }
    }

    private static int yOf(double v, double min, double max, int ch)
    {
        return (int) Math.round((ch - 3) - (v - min) / (max - min) * (ch - 6)) + 1;
    }

    private void drawLevel(Graphics2D g2, long price, double min, double max, int w, int ch, Color color)
    {
        if (price <= 0)
        {
            return;
        }
        int y = yOf(price, min, max, ch);
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[]{4f, 3f}, 0f));
        g2.drawLine(1, y, w - 2, y);
    }

    private void drawSeries(Graphics2D g2, boolean high, double min, double max, int w, int ch, int n, Color color)
    {
        Path2D path = new Path2D.Double();
        boolean started = false;
        for (int i = 0; i < n; i++)
        {
            PricePoint p = points.get(i);
            int v = high ? p.getAvgHigh() : p.getAvgLow();
            if (v <= 0)
            {
                continue;
            }
            double x = 2 + (w - 4) * (i / (double) (n - 1));
            double y = yOf(v, min, max, ch);
            if (!started)
            {
                path.moveTo(x, y);
                started = true;
            }
            else
            {
                path.lineTo(x, y);
            }
        }
        g2.setColor(color);
        g2.setStroke(new BasicStroke(1.4f));
        g2.draw(path);
    }
}
