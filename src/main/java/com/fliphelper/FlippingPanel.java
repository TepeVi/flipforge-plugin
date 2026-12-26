package com.fliphelper;

import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.GridLayout;
import java.awt.Insets;
import java.awt.RenderingHints;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.geom.Arc2D;
import java.awt.geom.Path2D;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JPasswordField;
import javax.swing.Timer;
import javax.swing.border.EmptyBorder;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.PluginPanel;

/**
 * Sivupaneeli: yksi ehdotus kerrallaan, asetukset (säätöväli, riski) ja istuntotilastot.
 * Kaikki metodit kutsutaan Swing-säikeessä.
 */
public class FlippingPanel extends PluginPanel
{
    /** Paneelin toiminnot, jotka plugin toteuttaa. */
    public interface Listener
    {
        void onRefresh();

        void onNext();

        void onBlock();

        void onResetBlocked();

        void onPausedChanged(boolean paused);

        void onPricingModeChanged(PricingMode mode);

        void onHorizonChanged(int minutes);

        void onRiskChanged(RiskFilter risk);

        void onResetSession();

        void onClearHistory();

        void onKeySubmitted(String key);

        void onMinProfitChanged(long minProfit);

        void onResetDefaults();
    }

    // Oletusasetukset (Oletusasetukset-nappi): tilastohinnoittelu (backtest: 1 h Tilasto paras), 30 min, korkea riski, ei minimivoittoa.
    public static final PricingMode DEFAULT_MODE = PricingMode.STAT;
    public static final int DEFAULT_HORIZON = 30;
    public static final RiskFilter DEFAULT_RISK = RiskFilter.HIGH;
    public static final long DEFAULT_MIN_PROFIT = 0L;

    private static final long[] MIN_PROFIT_VALUES = {0L, 10_000L, 50_000L, 100_000L, 200_000L, 500_000L};
    private static final String[] MIN_PROFIT_LABELS = {"Ei", "10k", "50k", "100k", "200k", "500k+"};
    private final List<JButton> profitButtons = new ArrayList<>();
    private long minProfit;
    private static final int[] HORIZON_MINUTES = {5, 10, 15, 30, 120, 480, 1440};
    private static final String[] HORIZON_LABELS = {"5m", "10m", "15m", "30m", "2h", "8h", "24h"};

    private static final Color GREEN = new Color(80, 220, 100);
    private static final Color RED = new Color(235, 75, 75);
    private static final Color ORANGE = new Color(255, 190, 50);
    private static final Color BLUE = new Color(90, 180, 255);
    private static final Color SEGMENT_OFF = new Color(55, 55, 55);

    private static final Locale FI = new Locale("fi", "FI");
    private final NumberFormat nf = NumberFormat.getIntegerInstance(FI);

    private final Listener listener;

    private final JLabel titleLabel = new JLabel(" ");
    private final JLabel priceLabel = new JLabel(" ");
    private final JLabel profitLabel = new JLabel(" ");
    private final JLabel detailLabel = new JLabel(" ");
    private final JLabel statusLabel = new JLabel(" ");
    private final JLabel noticeLabel = new JLabel(" ");
    private final JLabel sellHintLabel = new JLabel(" ");
    private final PriceChart priceChart = new PriceChart();

    private final JLabel profitValue = new JLabel("0 gp");
    private final JLabel unrealizedValue = new JLabel("0");
    private final JLabel flipsValue = new JLabel("0");
    private final JLabel roiValue = new JLabel("0 %");
    private final JLabel timeValue = new JLabel("00:00:00");
    private final JLabel hourlyValue = new JLabel("0 gp/h");
    private final JLabel portfolioValue = new JLabel("0 gp");
    private final JPanel holdingsBox = new JPanel();
    private final JPanel historyBox = new JPanel();
    private final JLabel historySummary = new JLabel(" ");

    private final List<JButton> horizonButtons = new ArrayList<>();
    private final List<JButton> riskButtons = new ArrayList<>();
    private final List<JButton> modeButtons = new ArrayList<>();
    private final IconButton pauseButton = new IconButton(IconButton.Kind.PAUSE, "Tauko: lopeta ehdotukset");

    private int horizonMinutes;
    private RiskFilter risk;
    private PricingMode pricingMode;
    private boolean paused = false;
    private SessionStats stats = SessionStats.EMPTY;
    private final Timer clockTimer;

    public FlippingPanel(Listener listener, int initialHorizonMinutes, RiskFilter initialRisk, PricingMode initialMode,
                         long initialMinProfit)
    {
        this.minProfit = initialMinProfit;
        this.listener = listener;
        this.horizonMinutes = initialHorizonMinutes;
        this.risk = initialRisk != null ? initialRisk : RiskFilter.HIGH;
        this.pricingMode = initialMode != null ? initialMode : DEFAULT_MODE;

        setLayout(new BorderLayout());
        setBackground(ColorScheme.DARK_GRAY_COLOR);

        JPanel content = new JPanel();
        content.setLayout(new BoxLayout(content, BoxLayout.Y_AXIS));
        content.setBackground(ColorScheme.DARK_GRAY_COLOR);

        content.add(buildKeyBox());
        content.add(gap(6));
        content.add(buildSuggestionCard());
        content.add(gap(6));
        content.add(buildActionRow());
        content.add(gap(8));
        content.add(buildSettings());
        content.add(gap(8));
        content.add(buildSession());
        content.add(gap(6));
        content.add(buildHoldings());
        content.add(gap(6));
        content.add(buildHistory());

        add(content, BorderLayout.NORTH);

        setSuggestion(null, 0, 0, 0);
        setStats(SessionStats.EMPTY);

        clockTimer = new Timer(1000, e -> refreshClock());
        clockTimer.start();
    }

    /** Pysäyttää kellon; kutsutaan pluginin sammuessa. */
    public void dispose()
    {
        clockTimer.stop();
    }

    // ---------------------------------------------------------------- rakenne

    private final JPasswordField keyField = new JPasswordField();
    private final JLabel keyStatusLabel = new JLabel(" ");

    private JPanel buildKeyBox()
    {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(ColorScheme.DARK_GRAY_COLOR);
        box.setAlignmentX(LEFT_ALIGNMENT);

        JLabel title = new JLabel("Avain");
        style(title, Font.PLAIN, 11, Color.WHITE);
        box.add(title);
        box.add(gap(3));

        keyField.setAlignmentX(LEFT_ALIGNMENT);
        keyField.setToolTipText("Palvelimen ylläpitäjältä saatu avain (ff_...)");
        box.add(keyField);
        box.add(gap(3));

        JButton accept = new JButton("Hyväksy avain");
        accept.setAlignmentX(LEFT_ALIGNMENT);
        accept.setFocusable(false);
        Runnable submit = () -> {
            String typed = new String(keyField.getPassword()).trim();
            keyField.setText("");
            listener.onKeySubmitted(typed);
        };
        accept.addActionListener(e -> submit.run());
        keyField.addActionListener(e -> submit.run());
        box.add(accept);
        box.add(gap(3));

        style(keyStatusLabel, Font.PLAIN, 11, Color.LIGHT_GRAY);
        keyStatusLabel.setText("Tarkistetaan avainta...");
        box.add(keyStatusLabel);
        return box;
    }

    /** Näyttää avaimen tilan (kelvollinen / virheellinen / puuttuu). Kutsu mistä tahansa säikeestä. */
    public void setKeyStatus(String text, boolean ok)
    {
        javax.swing.SwingUtilities.invokeLater(() -> {
            keyStatusLabel.setForeground(ok ? GREEN : ORANGE);
            keyStatusLabel.setText("<html><div style='width:150px'>" + escape(text) + "</div></html>");
        });
    }

    private JPanel buildSuggestionCard()
    {
        JPanel card = new JPanel();
        card.setLayout(new BoxLayout(card, BoxLayout.Y_AXIS));
        card.setBackground(ColorScheme.DARKER_GRAY_COLOR);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ColorScheme.MEDIUM_GRAY_COLOR),
                new EmptyBorder(8, 8, 8, 8)));
        card.setAlignmentX(LEFT_ALIGNMENT);

        style(titleLabel, Font.BOLD, 12, Color.WHITE);
        style(priceLabel, Font.PLAIN, 11, ColorScheme.LIGHT_GRAY_COLOR);
        style(profitLabel, Font.BOLD, 12, GREEN);
        style(detailLabel, Font.PLAIN, 10, BLUE);
        style(statusLabel, Font.PLAIN, 10, ColorScheme.LIGHT_GRAY_COLOR);

        style(noticeLabel, Font.BOLD, 10, RED);
        style(sellHintLabel, Font.BOLD, 11, ORANGE);
        noticeLabel.setVisible(false);
        sellHintLabel.setVisible(false);

        card.add(sellHintLabel);
        card.add(titleLabel);
        card.add(gap(2));
        card.add(priceLabel);
        card.add(gap(4));
        card.add(profitLabel);
        card.add(gap(2));
        card.add(detailLabel);
        card.add(gap(4));
        priceChart.setAlignmentX(LEFT_ALIGNMENT);
        card.add(priceChart);
        card.add(gap(4));
        card.add(statusLabel);
        card.add(noticeLabel);
        return card;
    }

    private JPanel buildActionRow()
    {
        JPanel row = new JPanel(new FlowLayout(FlowLayout.CENTER, 8, 0));
        row.setBackground(ColorScheme.DARK_GRAY_COLOR);
        row.setAlignmentX(LEFT_ALIGNMENT);

        IconButton refresh = new IconButton(IconButton.Kind.REFRESH, "Päivitä markkinadata");
        refresh.addActionListener(e -> listener.onRefresh());

        pauseButton.addActionListener(e -> {
            paused = !paused;
            pauseButton.setKind(paused ? IconButton.Kind.PLAY : IconButton.Kind.PAUSE);
            pauseButton.setToolTipText(paused ? "Jatka ehdotuksia" : "Tauko: lopeta ehdotukset");
            listener.onPausedChanged(paused);
        });

        IconButton next = new IconButton(IconButton.Kind.NEXT, "Seuraava ehdotus");
        next.addActionListener(e -> listener.onNext());

        IconButton block = new IconButton(IconButton.Kind.BLOCK, "Estä tämä esine (Palauta estetyt -napista takaisin)");
        block.addActionListener(e -> listener.onBlock());

        row.add(refresh);
        row.add(pauseButton);
        row.add(next);
        row.add(block);
        return row;
    }

    private JPanel buildSettings()
    {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(ColorScheme.DARK_GRAY_COLOR);
        box.setAlignmentX(LEFT_ALIGNMENT);

        JLabel modeTitle = new JLabel("Hinnoittelu");
        style(modeTitle, Font.PLAIN, 11, Color.WHITE);
        box.add(modeTitle);
        box.add(gap(3));

        JPanel modeRow = new JPanel(new GridLayout(1, PricingMode.values().length, 2, 0));
        modeRow.setBackground(ColorScheme.DARK_GRAY_COLOR);
        modeRow.setAlignmentX(LEFT_ALIGNMENT);
        for (PricingMode m : PricingMode.values())
        {
            JButton b = segment(m.getLabel());
            b.setToolTipText(m == PricingMode.QUICK
                    ? "Osto heti markkinahintaan (täyttyy nopeasti, pienempi marginaali)"
                    : m == PricingMode.DIP
                    ? "Matala tarjous tasolle, jolla hinta on käynyt toistuvasti (suurempi marginaali, täyttyy harvemmin)"
                    : "Hinnat viimeisen tunnin jakaumasta asetuksissa valituilla kvantiileilla (oletus osto 55 / myynti 45)");
            b.addActionListener(e -> {
                pricingMode = m;
                styleSegments();
                listener.onPricingModeChanged(m);
            });
            modeButtons.add(b);
            modeRow.add(b);
        }
        box.add(modeRow);
        box.add(gap(6));

        JLabel horizonTitle = new JLabel("Kuinka usein säädät tarjouksia?");
        style(horizonTitle, Font.PLAIN, 11, Color.WHITE);
        box.add(horizonTitle);
        box.add(gap(3));

        JPanel horizonRow = new JPanel(new GridLayout(1, HORIZON_LABELS.length, 2, 0));
        horizonRow.setBackground(ColorScheme.DARK_GRAY_COLOR);
        horizonRow.setAlignmentX(LEFT_ALIGNMENT);
        for (int i = 0; i < HORIZON_LABELS.length; i++)
        {
            int minutes = HORIZON_MINUTES[i];
            JButton b = segment(HORIZON_LABELS[i]);
            b.addActionListener(e -> {
                horizonMinutes = minutes;
                styleSegments();
                listener.onHorizonChanged(minutes);
            });
            horizonButtons.add(b);
            horizonRow.add(b);
        }
        box.add(horizonRow);
        box.add(gap(6));

        JLabel riskTitle = new JLabel("Riskitaso (enintään)");
        style(riskTitle, Font.PLAIN, 11, Color.WHITE);
        box.add(riskTitle);
        box.add(gap(3));

        JPanel riskRow = new JPanel(new GridLayout(1, RiskFilter.values().length, 2, 0));
        riskRow.setBackground(ColorScheme.DARK_GRAY_COLOR);
        riskRow.setAlignmentX(LEFT_ALIGNMENT);
        for (RiskFilter r : RiskFilter.values())
        {
            JButton b = segment(r.getLabel());
            b.addActionListener(e -> {
                risk = r;
                styleSegments();
                listener.onRiskChanged(r);
            });
            riskButtons.add(b);
            riskRow.add(b);
        }
        box.add(riskRow);
        box.add(gap(6));

        JLabel profitTitle = new JLabel("Minimivoitto / flippi");
        style(profitTitle, Font.PLAIN, 11, Color.WHITE);
        box.add(profitTitle);
        box.add(gap(3));

        JPanel profitRow = new JPanel(new GridLayout(1, MIN_PROFIT_LABELS.length, 2, 0));
        profitRow.setBackground(ColorScheme.DARK_GRAY_COLOR);
        profitRow.setAlignmentX(LEFT_ALIGNMENT);
        for (int i = 0; i < MIN_PROFIT_LABELS.length; i++)
        {
            long value = MIN_PROFIT_VALUES[i];
            JButton b = segment(MIN_PROFIT_LABELS[i]);
            b.setToolTipText(value == 0L ? "Ei vähimmäisvoittoa"
                    : "Näytä vain ehdotukset, joissa odotettu voitto on vähintään " + nf.format(value) + " gp");
            b.addActionListener(e -> {
                minProfit = value;
                styleSegments();
                listener.onMinProfitChanged(value);
            });
            profitButtons.add(b);
            profitRow.add(b);
        }
        box.add(profitRow);
        box.add(gap(4));

        JButton defaults = linkButton("Oletusasetukset");
        defaults.setToolTipText("Palauttaa kaikki asetukset oletuksiin (avain säilyy)");
        defaults.addActionListener(e -> {
            int ok = javax.swing.JOptionPane.showConfirmDialog(this,
                    "Palautetaanko kaikki FlipForgen asetukset oletuksiin? Avain säilyy.",
                    "FlipForge", javax.swing.JOptionPane.OK_CANCEL_OPTION);
            if (ok != javax.swing.JOptionPane.OK_OPTION)
            {
                return;
            }
            pricingMode = DEFAULT_MODE;
            horizonMinutes = DEFAULT_HORIZON;
            risk = DEFAULT_RISK;
            minProfit = DEFAULT_MIN_PROFIT;
            styleSegments();
            listener.onResetDefaults();
        });
        JPanel defaultsRow = new JPanel(new BorderLayout());
        defaultsRow.setBackground(ColorScheme.DARK_GRAY_COLOR);
        defaultsRow.setAlignmentX(LEFT_ALIGNMENT);
        defaultsRow.add(defaults, BorderLayout.EAST);
        box.add(defaultsRow);

        styleSegments();
        return box;
    }

    private JPanel buildSession()
    {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(ColorScheme.DARKER_GRAY_COLOR);
        box.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(ColorScheme.MEDIUM_GRAY_COLOR),
                new EmptyBorder(6, 8, 6, 8)));
        box.setAlignmentX(LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(ColorScheme.DARKER_GRAY_COLOR);
        JLabel title = new JLabel("Istunto");
        style(title, Font.BOLD, 11, ColorScheme.LIGHT_GRAY_COLOR);
        JButton reset = linkButton("Nollaa istunto");
        reset.addActionListener(e -> listener.onResetSession());
        header.add(title, BorderLayout.WEST);
        header.add(reset, BorderLayout.EAST);
        header.setAlignmentX(LEFT_ALIGNMENT);
        box.add(header);
        box.add(gap(4));

        JPanel profitRow = new JPanel(new BorderLayout());
        profitRow.setBackground(ColorScheme.DARKER_GRAY_COLOR);
        JLabel profitCaption = new JLabel("Voitto:");
        style(profitCaption, Font.PLAIN, 11, ColorScheme.LIGHT_GRAY_COLOR);
        style(profitValue, Font.BOLD, 16, GREEN);
        profitRow.add(profitCaption, BorderLayout.WEST);
        profitRow.add(profitValue, BorderLayout.EAST);
        profitRow.setAlignmentX(LEFT_ALIGNMENT);
        box.add(profitRow);
        box.add(gap(4));

        box.add(statRow("Avoin voitto", unrealizedValue));
        box.add(statRow("Flippejä tehty", flipsValue));
        box.add(statRow("ROI", roiValue));
        box.add(statRow("Kesto", timeValue));
        box.add(statRow("Voitto / h", hourlyValue));
        box.add(statRow("Salkun arvo", portfolioValue));
        return box;
    }

    private JPanel buildHoldings()
    {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(ColorScheme.DARK_GRAY_COLOR);
        box.setAlignmentX(LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(ColorScheme.DARK_GRAY_COLOR);
        JLabel title = new JLabel("Omistukset");
        style(title, Font.BOLD, 11, ColorScheme.LIGHT_GRAY_COLOR);
        JButton unblock = linkButton("Palauta estetyt");
        unblock.addActionListener(e -> listener.onResetBlocked());
        header.add(title, BorderLayout.WEST);
        header.add(unblock, BorderLayout.EAST);
        header.setAlignmentX(LEFT_ALIGNMENT);
        box.add(header);
        box.add(gap(3));

        holdingsBox.setLayout(new BoxLayout(holdingsBox, BoxLayout.Y_AXIS));
        holdingsBox.setBackground(ColorScheme.DARK_GRAY_COLOR);
        holdingsBox.setAlignmentX(LEFT_ALIGNMENT);
        box.add(holdingsBox);
        return box;
    }

    private JPanel buildHistory()
    {
        JPanel box = new JPanel();
        box.setLayout(new BoxLayout(box, BoxLayout.Y_AXIS));
        box.setBackground(ColorScheme.DARK_GRAY_COLOR);
        box.setAlignmentX(LEFT_ALIGNMENT);

        JPanel header = new JPanel(new BorderLayout());
        header.setBackground(ColorScheme.DARK_GRAY_COLOR);
        JLabel title = new JLabel("Historia");
        style(title, Font.BOLD, 11, ColorScheme.LIGHT_GRAY_COLOR);
        JButton clear = linkButton("Tyhjennä");
        clear.addActionListener(e -> listener.onClearHistory());
        header.add(title, BorderLayout.WEST);
        header.add(clear, BorderLayout.EAST);
        header.setAlignmentX(LEFT_ALIGNMENT);
        box.add(header);
        box.add(gap(3));

        style(historySummary, Font.PLAIN, 10, Color.WHITE);
        historySummary.setAlignmentX(LEFT_ALIGNMENT);
        box.add(historySummary);
        box.add(gap(3));

        historyBox.setLayout(new BoxLayout(historyBox, BoxLayout.Y_AXIS));
        historyBox.setBackground(ColorScheme.DARK_GRAY_COLOR);
        historyBox.setAlignmentX(LEFT_ALIGNMENT);
        box.add(historyBox);
        return box;
    }

    /** Pysyvä voitto/tappio-historia (säilyy istuntojen yli). */
    public void setHistory(long totalProfit, int count, int wins, List<FlipLedger.Entry> recent)
    {
        if (count == 0)
        {
            historySummary.setText("Ei vielä tallennettuja flippejä");
            historySummary.setForeground(ColorScheme.LIGHT_GRAY_COLOR);
        }
        else
        {
            historySummary.setText(String.format(FI, "Yhteensä %s gp · %d flippiä · %d %% voitollisia",
                    formatGp(totalProfit), count, Math.round(100.0 * wins / count)));
            historySummary.setForeground(totalProfit >= 0 ? GREEN : RED);
        }
        historyBox.removeAll();
        java.text.SimpleDateFormat df = new java.text.SimpleDateFormat("dd.MM. HH:mm");
        for (FlipLedger.Entry e : recent)
        {
            JPanel row = new JPanel(new BorderLayout());
            row.setBackground(ColorScheme.DARK_GRAY_COLOR);
            JLabel name = new JLabel(nf.format(e.getQuantity()) + " × " + e.getName());
            style(name, Font.PLAIN, 10, Color.WHITE);
            JLabel value = new JLabel(formatGp(e.getProfit()));
            style(value, Font.PLAIN, 10, e.getProfit() >= 0 ? GREEN : RED);
            row.add(name, BorderLayout.CENTER);
            row.add(value, BorderLayout.EAST);
            row.setToolTipText(df.format(new java.util.Date(e.getTime())) + " · osto "
                    + nf.format(e.getBuyPrice()) + " → myynti " + nf.format(e.getSellPrice()) + " gp");
            row.setAlignmentX(LEFT_ALIGNMENT);
            historyBox.add(row);
        }
        historyBox.revalidate();
        historyBox.repaint();
        revalidate();
    }

    private JPanel statRow(String caption, JLabel value)
    {
        JPanel row = new JPanel(new BorderLayout());
        row.setBackground(ColorScheme.DARKER_GRAY_COLOR);
        JLabel c = new JLabel(caption);
        style(c, Font.PLAIN, 10, ColorScheme.LIGHT_GRAY_COLOR);
        style(value, Font.PLAIN, 10, Color.WHITE);
        row.add(c, BorderLayout.WEST);
        row.add(value, BorderLayout.EAST);
        row.setAlignmentX(LEFT_ALIGNMENT);
        row.setBorder(new EmptyBorder(1, 0, 1, 0));
        return row;
    }

    // ------------------------------------------------------------- päivitykset

    /**
     * @param candidate ehdotus tai null
     * @param quantity  oikeasti ostettava määrä (kultarajoitukset huomioitu)
     * @param index     ehdotuksen järjestysnumero (1-alkuinen)
     * @param total     ehdotuksia yhteensä
     */
    public void setSuggestion(FlipCandidate candidate, int quantity, int index, int total)
    {
        lastCandidate = candidate;
        lastQuantity = quantity;
        lastIndex = index;
        lastTotal = total;
        if (modifyTitle != null)
        {
            titleLabel.setForeground(MODIFY_COLOR);
            titleLabel.setText("<html>" + escape(modifyTitle) + "</html>");
            priceLabel.setText(modifyPrice);
            profitLabel.setText(" ");
            detailLabel.setText(modifyDetail);
            detailLabel.setToolTipText(null);
            return;
        }
        titleLabel.setForeground(Color.WHITE);
        if (candidate == null)
        {
            titleLabel.setText(paused ? "Tauolla" : "Ei ehdotusta");
            priceLabel.setText(" ");
            profitLabel.setText(" ");
            detailLabel.setText(" ");
            priceChart.clear();
            return;
        }

        long totalProfit = (long) candidate.getNetProfitPerItem() * Math.max(1, quantity);
        titleLabel.setText("<html>Osta " + nf.format(quantity) + " × " + escape(candidate.getName()) + "</html>");
        priceLabel.setText("hintaan " + nf.format(candidate.getRecommendedBuyPrice())
                + " gp, myy " + nf.format(candidate.getRecommendedSellPrice()) + " gp");
        profitLabel.setText("+" + formatGp(totalProfit) + " · ~" + formatMinutes(candidate.getEstimatedFillMinutes()));
        String trend = candidate.getPredictedTrend();
        String dip = trend != null && trend.startsWith("Notkahdus") ? " · notkahdus"
                : trend != null && trend.startsWith("Tilasto") ? " · tilasto" : "";
        String fill = candidate.getPBuy() > 0.0
                ? String.format(FI, " · täyttyy %d %% / %s", Math.round(candidate.getPBuy() * 100.0), formatMinutes(horizonMinutes))
                : "";
        detailLabel.setText(String.format(FI, "Riski %s · ROI %.1f %%%s%s",
                riskText(candidate.getRiskLevel()), candidate.getRoiPercentage(), dip, fill));
        detailLabel.setToolTipText("Ehdotus " + index + "/" + total + ", luottamus " + candidate.getConfidenceScore());
    }

    private static final Color MODIFY_COLOR = new Color(255, 190, 60);
    private FlipCandidate lastCandidate;
    private int lastQuantity;
    private int lastIndex;
    private int lastTotal;
    private String modifyTitle;
    private String modifyPrice;
    private String modifyDetail;

    /** Muokkausehdotus ehdotuskortin paikalle (Copilotin tapaan); null palauttaa osto-ehdotuksen. */
    public void setModifyAction(String title, String price, String detail)
    {
        modifyTitle = title;
        modifyPrice = price != null ? price : " ";
        modifyDetail = detail != null ? detail : " ";
        setSuggestion(lastCandidate, lastQuantity, lastIndex, lastTotal);
    }

    /** Päivittää ehdotuksen hintakäyrän (5 min -historia) ja tilastorivin. */
    public void setChart(List<PricePoint> points, long buyPrice, long sellPrice, long volume1h)
    {
        priceChart.setData(points, buyPrice, sellPrice, volume1h);
    }

    /** Punainen huomautus (esim. peruutussuositus); null piilottaa. */
    public void setNotice(String text)
    {
        boolean show = text != null && !text.isBlank();
        noticeLabel.setText(show ? "<html><div style='width:150px'>" + escape(text) + "</div></html>" : " ");
        noticeLabel.setVisible(show);
        revalidate();
    }

    /** Oranssi myyntivihje (ostettu esine odottaa myyntiä); null piilottaa. */
    public void setSellHint(String text)
    {
        boolean show = text != null && !text.isBlank();
        sellHintLabel.setText(show ? "<html><div style='width:150px'>" + escape(text) + "</div></html>" : " ");
        sellHintLabel.setVisible(show);
        revalidate();
    }

    public void setStatus(String text)
    {
        statusLabel.setText(text == null || text.isBlank() ? " "
                : "<html><div style='width:150px'>" + escape(text) + "</div></html>");
    }

    public void setStats(SessionStats newStats)
    {
        this.stats = newStats != null ? newStats : SessionStats.EMPTY;
        profitValue.setText(formatGp(stats.getProfit()) + " gp");
        profitValue.setForeground(stats.getProfit() >= 0 ? GREEN : RED);
        unrealizedValue.setText(formatGp(stats.getUnrealizedProfit()) + " gp");
        unrealizedValue.setForeground(stats.getUnrealizedProfit() >= 0 ? GREEN : RED);
        flipsValue.setText(nf.format(stats.getFlips()));
        roiValue.setText(String.format(FI, "%.2f %%", stats.getRoiPct()));
        portfolioValue.setText(formatGp(stats.getPortfolioValue()) + " gp");
        refreshClock();

        holdingsBox.removeAll();
        List<SessionStats.Holding> holdings = stats.getHoldings();
        if (holdings.isEmpty())
        {
            JLabel none = new JLabel("Ei avoimia positioita");
            style(none, Font.PLAIN, 10, ColorScheme.LIGHT_GRAY_COLOR);
            none.setAlignmentX(LEFT_ALIGNMENT);
            holdingsBox.add(none);
        }
        for (SessionStats.Holding h : holdings)
        {
            JPanel row = new JPanel(new BorderLayout());
            row.setBackground(ColorScheme.DARK_GRAY_COLOR);
            JLabel name = new JLabel(nf.format(h.getQuantity()) + " × " + h.getName());
            style(name, Font.PLAIN, 10, Color.WHITE);
            JLabel value = new JLabel(formatGp(h.getUnrealizedProfit()));
            style(value, Font.PLAIN, 10, h.getUnrealizedProfit() >= 0 ? GREEN : RED);
            row.add(name, BorderLayout.CENTER);
            row.add(value, BorderLayout.EAST);
            row.setAlignmentX(LEFT_ALIGNMENT);
            holdingsBox.add(row);
        }
        holdingsBox.revalidate();
        holdingsBox.repaint();
    }

    private void refreshClock()
    {
        long elapsedMs = Math.max(0L, System.currentTimeMillis() - stats.getSessionStartMillis());
        long secs = elapsedMs / 1000L;
        timeValue.setText(String.format("%02d:%02d:%02d", secs / 3600, (secs / 60) % 60, secs % 60));
        long hourly = elapsedMs >= 60_000L
                ? Math.round(stats.getProfit() * 3_600_000.0 / elapsedMs)
                : 0L;
        hourlyValue.setText(formatGp(hourly) + " gp/h");
    }

    // ---------------------------------------------------------------- apurit

    private void styleSegments()
    {
        for (int i = 0; i < horizonButtons.size(); i++)
        {
            paintSegment(horizonButtons.get(i), HORIZON_MINUTES[i] == horizonMinutes, ORANGE);
        }
        for (int i = 0; i < profitButtons.size(); i++)
        {
            paintSegment(profitButtons.get(i), MIN_PROFIT_VALUES[i] == minProfit, GREEN);
        }
        PricingMode[] modes = PricingMode.values();
        for (int i = 0; i < modeButtons.size(); i++)
        {
            paintSegment(modeButtons.get(i), modes[i] == pricingMode, BLUE);
        }
        RiskFilter[] values = RiskFilter.values();
        for (int i = 0; i < riskButtons.size(); i++)
        {
            Color on = values[i] == RiskFilter.LOW ? GREEN : values[i] == RiskFilter.MEDIUM ? ORANGE : RED;
            paintSegment(riskButtons.get(i), values[i] == risk, on);
        }
    }

    private static void paintSegment(JButton b, boolean active, Color activeColor)
    {
        b.setBackground(active ? activeColor : SEGMENT_OFF);
        b.setForeground(active ? Color.BLACK : Color.WHITE);
    }

    private static JButton segment(String text)
    {
        JButton b = new JButton(text);
        b.setFont(new Font("SansSerif", Font.BOLD, 10));
        b.setFocusPainted(false);
        b.setMargin(new Insets(2, 2, 2, 2));
        b.setOpaque(true);
        b.setBorder(BorderFactory.createEmptyBorder(3, 2, 3, 2));
        return b;
    }

    private static JButton linkButton(String text)
    {
        JButton b = new JButton(text);
        b.setFont(new Font("SansSerif", Font.PLAIN, 10));
        b.setForeground(BLUE);
        b.setFocusPainted(false);
        b.setBorderPainted(false);
        b.setContentAreaFilled(false);
        b.setMargin(new Insets(0, 0, 0, 0));
        return b;
    }

    private static void style(JLabel l, int fontStyle, int size, Color color)
    {
        l.setFont(new Font("SansSerif", fontStyle, size));
        l.setForeground(color);
        l.setAlignmentX(LEFT_ALIGNMENT);
    }

    private static Box.Filler gap(int h)
    {
        return new Box.Filler(new Dimension(0, h), new Dimension(0, h), new Dimension(Short.MAX_VALUE, h));
    }

    private static String escape(String s)
    {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static String riskText(String riskLevel)
    {
        if ("Low".equals(riskLevel))
        {
            return "matala";
        }
        if ("Medium".equals(riskLevel))
        {
            return "kesk.";
        }
        return "korkea";
    }

    static String formatMinutes(int minutes)
    {
        if (minutes < 90)
        {
            return minutes + " min";
        }
        return String.format(FI, "%.1f h", minutes / 60.0);
    }

    static String formatGp(long value)
    {
        long abs = Math.abs(value);
        String sign = value < 0 ? "-" : "";
        if (abs >= 1_000_000_000L)
        {
            return sign + String.format(FI, "%.2f", abs / 1_000_000_000.0) + "B";
        }
        if (abs >= 1_000_000L)
        {
            return sign + String.format(FI, "%.2f", abs / 1_000_000.0) + "M";
        }
        if (abs >= 10_000L)
        {
            return sign + String.format(FI, "%.1f", abs / 1_000.0) + "K";
        }
        return sign + NumberFormat.getIntegerInstance(FI).format(abs);
    }

    // ------------------------------------------------------------- ikonipainike

    /** Pieni vektoripiirretty ikonipainike (ei riipu fontin symboleista). */
    private static final class IconButton extends JButton
    {
        enum Kind
        {
            REFRESH, PAUSE, PLAY, NEXT, BLOCK
        }

        private Kind kind;

        IconButton(Kind kind, String tooltip)
        {
            this.kind = kind;
            setToolTipText(tooltip);
            setPreferredSize(new Dimension(34, 28));
            setFocusPainted(false);
            setContentAreaFilled(false);
            setBorder(BorderFactory.createLineBorder(ColorScheme.MEDIUM_GRAY_COLOR));
            setOpaque(false);
        }

        void setKind(Kind kind)
        {
            this.kind = kind;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g)
        {
            Graphics2D g2 = (Graphics2D) g.create();
            g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth();
            int h = getHeight();
            g2.setColor(getModel().isRollover() || getModel().isPressed()
                    ? new Color(70, 70, 70) : ColorScheme.DARKER_GRAY_COLOR);
            g2.fillRect(0, 0, w, h);

            int cx = w / 2;
            int cy = h / 2;
            Color c = kind == Kind.BLOCK ? RED : Color.WHITE;
            g2.setColor(c);
            g2.setStroke(new BasicStroke(2f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));

            switch (kind)
            {
                case PAUSE:
                    g2.fillRect(cx - 5, cy - 6, 4, 12);
                    g2.fillRect(cx + 1, cy - 6, 4, 12);
                    break;
                case PLAY:
                    triangle(g2, cx - 4, cy, 10);
                    break;
                case NEXT:
                    triangle(g2, cx - 8, cy, 8);
                    triangle(g2, cx, cy, 8);
                    break;
                case BLOCK:
                    g2.drawOval(cx - 7, cy - 7, 14, 14);
                    g2.drawLine(cx - 5, cy + 5, cx + 5, cy - 5);
                    break;
                case REFRESH:
                    g2.draw(new Arc2D.Double(cx - 7, cy - 7, 14, 14, 40, 280, Arc2D.OPEN));
                    Path2D head = new Path2D.Double();
                    head.moveTo(cx + 5, cy - 9);
                    head.lineTo(cx + 8, cy - 3);
                    head.lineTo(cx + 2, cy - 4);
                    head.closePath();
                    g2.fill(head);
                    break;
                default:
                    break;
            }
            g2.dispose();
        }

        private static void triangle(Graphics2D g2, int x, int cy, int size)
        {
            Path2D p = new Path2D.Double();
            p.moveTo(x, cy - size / 2.0 - 2);
            p.lineTo(x + size, cy);
            p.lineTo(x, cy + size / 2.0 + 2);
            p.closePath();
            g2.fill(p);
        }
    }
}
