package com.fliphelper;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.inject.Provides;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.KeyEvent;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.GrandExchangeOfferState;
import net.runelite.api.InventoryID;
import net.runelite.api.Item;
import net.runelite.api.ItemComposition;
import net.runelite.api.ItemContainer;
import net.runelite.api.ItemID;
import net.runelite.api.ScriptID;
import net.runelite.api.VarClientInt;
import net.runelite.api.VarClientStr;
import net.runelite.api.Player;
import net.runelite.api.WorldType;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.ClientTick;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.events.GrandExchangeSearched;
import net.runelite.api.events.ItemContainerChanged;
import net.runelite.api.events.MenuOptionClicked;
import net.runelite.api.events.VarClientIntChanged;
import net.runelite.api.events.VarClientStrChanged;
import net.runelite.api.widgets.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.input.KeyListener;
import net.runelite.client.input.KeyManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayManager;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.util.ImageUtil;

@Slf4j
@PluginDescriptor(
        name = "FlipForge",
        internalName = "flipforge",
        legacyDataDirectory = "flippinghelper",
        description = "Predictive Grand Exchange flipping helper with overlay, click-to-fill and E/Enter hotkey support",
        tags = {"ge", "grand exchange", "flipping", "market", "osrs"}
)
public class FlippingHelperPlugin extends Plugin implements KeyListener
{
    private static final String CONFIG_GROUP = "flippinghelper";
    /** Oletusasetukset-napin nollaamat asetukset (ei serverUrl eikä asennustunnistetta). */
    private static final String[] RESETTABLE_KEYS = {"budget", "minRoi", "maxResults", "filterMode",
            "useHistory", "minFillPct", "priceMarket", "showHighlights", "maxMovePct"};
    /** Ostotarjous, joka on asetettaessa vähintään tämän verran (1 %) markkinan low-hintaa alempana, on "notkahdustarjous". */
    private static final double DIP_OFFER_MIN_GAP = 0.01;
    /** Pelin "valittu GE-esine" -varp (CURRENT_GE_ITEM). */
    private static final int VARP_CURRENT_GE_ITEM = 1151;
    private static final int REFRESH_INTERVAL_SECONDS = 30;
    private static final double PRICE_DRIFT_THRESHOLD = 0.02;
    /**
     * Odotusaika peruutuskehotukselle kaupankäyntivolyymin (kauppaa tunnissa) mukaan. Pisteiden välissä
     * interpoloidaan logaritmisesti: vilkas esine 2 min, 100/h 3,5 min, 30/h 12,5 min, 10/h tai vähemmän 20 min.
     */
    private static final double[] CONFIRM_VOLUMES = {10.0, 30.0, 100.0, 500.0};
    private static final long[] CONFIRM_MS = {20L * 60_000L, 750_000L, 210_000L, 120_000L};

    static long adverseConfirmMs(long volumePerHour)
    {
        return interpolateMs(volumePerHour, CONFIRM_VOLUMES, CONFIRM_MS);
    }

    /**
     * Kuinka kauan tarjous saa olla kokonaan täyttymättä (0 kauppaa) ennen peruutuskehotusta, volyymin mukaan:
     * vilkas esine 10 min, 100/h 15 min, 30/h 22 min, 10/h tai vähemmän (tai ei dataa) 30 min.
     */
    private static final long[] STALE_MS = {30L * 60_000L, 22L * 60_000L, 15L * 60_000L, 10L * 60_000L};

    static long staleUnfilledMs(long volumePerHour)
    {
        return interpolateMs(volumePerHour, CONFIRM_VOLUMES, STALE_MS);
    }

    private static long interpolateMs(long volumePerHour, double[] volumes, long[] ms)
    {
        if (volumePerHour <= volumes[0])
        {
            return ms[0];
        }
        if (volumePerHour >= volumes[volumes.length - 1])
        {
            return ms[ms.length - 1];
        }
        for (int i = 0; i < volumes.length - 1; i++)
        {
            if (volumePerHour <= volumes[i + 1])
            {
                double lo = Math.log(volumes[i]);
                double hi = Math.log(volumes[i + 1]);
                double t = (Math.log(volumePerHour) - lo) / (hi - lo);
                return Math.round(ms[i] + t * (ms[i + 1] - ms[i]));
            }
        }
        return ms[0];
    }
    private static final int INPUT_TYPE_ITEM_SEARCH = 14;
    private static final Pattern ACTIVELY_TRADED_PATTERN =
            Pattern.compile("actively traded price:\\s*([0-9][0-9,._]*)", Pattern.CASE_INSENSITIVE);
    private static final Pattern REMAINING_LIMIT_PATTERN =
            Pattern.compile("remaining ge limit:\\s*([0-9][0-9,._]*)", Pattern.CASE_INSENSITIVE);

    @Inject
    private Client client;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private KeyManager keyManager;

    @Inject
    private ConfigManager configManager;

    @Inject
    private ScheduledExecutorService executorService;

    @Inject
    private FlippingConfig config;

    @Inject
    private okhttp3.OkHttpClient okHttpClient;

    private RemoteClient remoteClient;
    /** Totta vasta kun palvelin on hyväksynyt avaimen (tai viimeisestä hyväksynnästä on alle 24 h, eikä palvelin vastaa). */
    private volatile boolean keyValid = false;
    private volatile String playerName = null;
    private volatile long lastKeyCheckMs = 0L;
    private static final long KEY_RECHECK_MS = 10L * 60 * 1000;
    private volatile String clientId = "";

    @Inject
    private FlipSuggestionOverlay overlay;

    @Inject
    private net.runelite.client.ui.overlay.outline.ModelOutlineRenderer modelOutlineRenderer;

    /** Näkyvissä olevat GE-virkailijat (NpcSpawned/NpcDespawned), ei koko näkymän läpikäyntiä. */
    private final Set<net.runelite.api.NPC> geClerkNpcs = ConcurrentHashMap.newKeySet();
    private static final Set<Integer> GE_CLERK_IDS = Set.of(
            net.runelite.api.gameval.NpcID.GE_CLERK_1, net.runelite.api.gameval.NpcID.GE_CLERK_2,
            net.runelite.api.gameval.NpcID.GE_CLERK_3, net.runelite.api.gameval.NpcID.GE_CLERK_4);
    private Overlay clerkOverlay;

    @Inject
    private FlipLedger ledger;

    private volatile int lastHistoryVersion = -1;

    private volatile long suppressTypedUntil = 0L;

    @Getter
    private final ProfitCalculator profitCalculator = new ProfitCalculator();

    private FlippingPanel panel;
    private NavigationButton navButton;
    private ScheduledFuture<?> refreshTask;
    private Overlay cancelCrossOverlay;

    private volatile Map<Integer, ItemMarketData> latestMarketData = Map.of();
    private volatile List<FlipCandidate> latestCandidates = List.of();
    private final Map<Integer, TrackedOffer> trackedOffers = new ConcurrentHashMap<>();
    private final Map<Integer, Long> boughtItemCosts = new ConcurrentHashMap<>();
    private final Map<Integer, Long> boughtItemQuantities = new ConcurrentHashMap<>();
    private final Map<Integer, Integer> boughtItemSellPrices = new ConcurrentHashMap<>();
    /** Omistettujen esineiden myyntitavoite viime tuntien hintahistorian perusteella (ei vain hetkellisen wiki-hinnan). */
    private final Map<Integer, Integer> historySellTargets = new ConcurrentHashMap<>();
    /** 3 h high-hintojen 75 % kvantiili: jos hinta käy tätä kautta säännöllisesti, tappiolla ei kannata myydä. */
    private final Map<Integer, Integer> historyRecoveryHigh = new ConcurrentHashMap<>();
    private static final double NO_PANIC_QUANTILE = 0.75;
    private static final int NO_PANIC_POINTS = 36;     // 36 x 5 min = 3 h
    private static final int NO_PANIC_MIN_POINTS = 12; // vähintään 1 h dataa
    private static final int SELL_HISTORY_POINTS = 36; // 36 x 5 min = 3 h
    private static final double SELL_HISTORY_QUANTILE = 0.65;
    private static final double SELL_HISTORY_MAX_PREMIUM = 0.08;
    private static final int SELL_HISTORY_RECENT_POINTS = 12; // 12 x 5 min = 1 h
    private static final int SELL_HISTORY_MAX_ITEMS = 40; // historiahakuja enintään per päivitys
    // Hiljaisille esineille (alle tämän kpl/h) myyntitavoite 24 h mediaanista: backtestissä (main game, 4 h myyntiaika)
    // +2,2 % vs. markkina, kun 3 h sääntö antoi +0,8 %. Vilkkailla 3 h sääntö oli parempi.
    private static final long SELL_24H_MAX_VOLUME = 1000L;
    private static final int SELL_24H_POINTS = 288; // 288 x 5 min = 24 h
    private volatile Set<Integer> inventoryItemIds = Set.of();
    private final Map<Integer, Long> historyFetchedAt = new ConcurrentHashMap<>();
    private final Map<String, Integer> itemNameToIdCache = new ConcurrentHashMap<>();
    private volatile Set<Integer> cancelRecommendedSlots = Set.of();
    private volatile String chatPromptMode;
    private volatile long cachedInventoryCoins = 0L;
    private volatile int cachedRemainingLimit = 0;
    private volatile String lastSuggestionKey = null;
    private volatile String lastStatus = null;
    private volatile boolean tickStatusActive = false;
    private volatile SessionStats lastPushedStats = null;
    private volatile boolean paused = false;
    private volatile int horizonMinutes = 120;
    private volatile RiskFilter maxRisk = RiskFilter.HIGH;
    private volatile long minProfit = 0L;
    private volatile int geSlots = FlippingPanel.DEFAULT_GE_SLOTS;
    private volatile long sessionStartMillis = System.currentTimeMillis();
    private int statsTickCounter = 0;
    private volatile Set<Integer> heldItemIds = Set.of();
    private volatile String lastNotice = null;
    private volatile String lastSellHint = null;

    @Getter
    private volatile String inputHint = null;
    private final Set<Integer> blockedItemIds = ConcurrentHashMap.newKeySet();

    @Getter
    private volatile FlipCandidate activeCandidate;

    @Getter
    private volatile boolean sellingOffer;

    @Getter
    private volatile String activeInputMode = "NONE";

    @Getter
    private volatile String cancelRecommendation;
    /** GE-haku: ensimmäinen hakutulos ei ole ehdotettu esine -> Enter estetään, oikea tulos korostetaan. */
    private volatile boolean searchEnterBlocked = false;
    private volatile int searchTargetId = -1;
    private int searchGuardTicks = 0;
    /** Viimeisin nähty pankin sisältö (esine -> kpl, notet yhdistetty). Tyhjä kunnes pankki avataan. */
    private final Map<Integer, Long> bankCounts = new HashMap<>();
    private boolean bankSeen = false;
    /** Omistusten tarkistus odottaa seuraavaan tickiin, jotta pankki ja inventaario ovat ehtineet päivittyä. */
    private boolean reconcilePending = false;
    /** Ollaanko F2P-maailmassa (päivitetään joka tick). Silloin palvelin ei ehdota jäsenesineitä. */
    private volatile boolean f2pWorld = false;
    /** Valittu talous palvelimelle: "osrs" (main game) tai "osrs-hc" (hardcore-maailmat, ei veroa). */
    private volatile String activeGame = RemoteClient.GAME_MAIN;
    /** GE:n tarjousruudun korostukset (päivitetään joka tick): määrä-, hinta- tai vahvistusnappi. */
    private volatile Rectangle setupQtyHighlight = null;
    private volatile Rectangle setupPriceHighlight = null;
    private volatile Rectangle setupConfirmHighlight = null;
    /** Tarjousruudun tilarivi: mitä FlipForge näkee (näkyy ruudun yläreunassa). */
    private volatile String setupStatusText = null;
    private volatile Rectangle setupStatusAnchor = null;
    private int searchEmptyTicks = 0;
    private boolean searchFellBack = false;
    /** Inventaarion esineet (normalisoidut id:t), jotka pitäisi laittaa myyntiin: ostettu, ei vielä myyntitarjousta. */
    private volatile Set<Integer> sellHighlightIds = Set.of();
    private Overlay inventoryOverlay;

    @Getter
    private volatile long totalProfit = 0L;

    @Getter
    private volatile long lastProfit = 0L;

    @Getter
    private volatile int completedFlips = 0;

    private static class TrackedOffer
    {
        volatile int itemId;
        volatile boolean selling;
        volatile long price;
        volatile int totalQuantity;
        volatile int lastQuantitySold;
        /** Milloin tarjous nähtiin ensimmäisen kerran (tai sen hinta/puoli muuttui). */
        volatile long placedMillis;
        /** Ostotarjouksen syvyys markkinan low-hinnasta asetettaessa (0..1), -1 = tuntematon. */
        volatile double placedGapPct = -1.0;
        /** Markkinan keskihinta ((high+low)/2) tarjouksen asetushetkellä; 0 = tuntematon. */
        volatile double placedMid = 0.0;
        /** Milloin tarjous alkoi olla yhtäjaksoisesti väärällä puolella markkinaa; 0 = ei nyt. */
        volatile long adverseSinceMs = 0L;
        /** Viimeisin täyttö (osa tai kaikki); 0 = ei vielä. */
        volatile long lastFillMillis = 0L;
        /** Milloin tarjous jäi yhtäjaksoisesti markkinan taakse (muokkausehdotusta varten); 0 = ei nyt. */
        volatile long behindSinceMs = 0L;
        /** Tarjous asetettiin pluginin ollessa päällä (tunnetaan aloitusaika) -> lopputulos voidaan raportoida. */
        volatile boolean placedObserved = false;
        volatile boolean outcomeReported = false;
    }

    /** Valmiiksi tai peruutetuiksi päättyneet tarjoukset, jotka lähetetään seuraavan ehdotushaun mukana. */
    private final java.util.concurrent.ConcurrentLinkedQueue<JsonObject> pendingOutcomes =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final int MAX_PENDING_OUTCOMES = 100;

    /** Muokkausehdotus aktiiviselle tarjoukselle (näytetään paneelin ylimpänä ehdotuksena). */
    static final class ModifyAction
    {
        final int slot;
        final int itemId;
        final boolean selling;
        final long oldPrice;
        final long newPrice;
        final int remaining;
        /** Tappio yhteensä, jos myydään uudella hinnalla ostohinnan alle (0 = ei tappiota). */
        final long loss;
        final String name;

        ModifyAction(int slot, int itemId, boolean selling, long oldPrice, long newPrice, int remaining, long loss, String name)
        {
            this.slot = slot;
            this.itemId = itemId;
            this.selling = selling;
            this.oldPrice = oldPrice;
            this.newPrice = newPrice;
            this.remaining = remaining;
            this.loss = loss;
            this.name = name;
        }
    }

    // Muokkausehdotus (Copilotin tapaan): tarjous jää markkinasta vähintään tämän verran (0,3 %, väh. 1 gp) jälkeen.
    private static final double MODIFY_MIN_STEP = 0.003;
    // Tappiollinen myynti ehdotetaan maltillisemmin: vähintään 3 x säätöväli ja 30 min ilman täyttöä.
    private static final int LOSS_WAIT_ADJUST_MULT = 3;
    private static final long LOSS_MIN_WAIT_MS = 30L * 60_000L;
    private volatile List<ModifyAction> modifyActions = List.of();
    private volatile String lastModifyKey;

    @Provides
    FlippingConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(FlippingConfig.class);
    }

    @Override
    protected void startUp()
    {
        ensureClientId();
        loadLedger();
        loadSavedPreferences();
        sessionStartMillis = System.currentTimeMillis();
        panel = new FlippingPanel(new FlippingPanel.Listener()
        {
            @Override
            public void onRefresh()
            {
                refreshPricesAsync();
            }

            @Override
            public void onNext()
            {
                clientThread.invokeLater(FlippingHelperPlugin.this::cycleToNextCandidate);
            }

            @Override
            public void onBlock()
            {
                clientThread.invokeLater(FlippingHelperPlugin.this::blockActiveCandidate);
            }

            @Override
            public void onResetBlocked()
            {
                blockedItemIds.clear();
                clientThread.invokeLater(FlippingHelperPlugin.this::reselectCandidate);
            }

            @Override
            public void onPausedChanged(boolean value)
            {
                paused = value;
                clientThread.invokeLater(FlippingHelperPlugin.this::reselectCandidate);
            }

            @Override
            public void onHorizonChanged(int minutes)
            {
                horizonMinutes = minutes;
                configManager.setConfiguration(CONFIG_GROUP, "horizonMinutes", minutes);
                refreshPricesAsync();
            }

            @Override
            public void onRiskChanged(RiskFilter risk)
            {
                maxRisk = risk;
                configManager.setConfiguration(CONFIG_GROUP, "maxRisk", risk.name());
                refreshPricesAsync();
            }

            @Override
            public void onMinProfitChanged(long value)
            {
                minProfit = value;
                configManager.setConfiguration(CONFIG_GROUP, "minProfit", value);
                refreshPricesAsync();
            }

            @Override
            public void onGeSlotsChanged(int slots)
            {
                geSlots = slots;
                configManager.setConfiguration(CONFIG_GROUP, "geSlots", slots);
                refreshPricesAsync();
            }

            @Override
            public void onResetDefaults()
            {
                // Kaikki asetukset oletuksiin; asennustunniste ja palvelimen osoite (serverUrl) säilyvät.
                for (String k : RESETTABLE_KEYS)
                {
                    configManager.unsetConfiguration(CONFIG_GROUP, k);
                }
                horizonMinutes = FlippingPanel.DEFAULT_HORIZON;
                maxRisk = FlippingPanel.DEFAULT_RISK;
                minProfit = FlippingPanel.DEFAULT_MIN_PROFIT;
                geSlots = FlippingPanel.DEFAULT_GE_SLOTS;
                configManager.setConfiguration(CONFIG_GROUP, "geSlots", geSlots);
                configManager.setConfiguration(CONFIG_GROUP, "horizonMinutes", horizonMinutes);
                configManager.setConfiguration(CONFIG_GROUP, "maxRisk", maxRisk.name());
                configManager.setConfiguration(CONFIG_GROUP, "minProfit", minProfit);
                clientThread.invokeLater(FlippingHelperPlugin.this::updateActiveGame);
                refreshPricesAsync();
            }

            @Override
            public void onClearHistory()
            {
                ledger.clearHistory();
                persistLedger();
                pushStats();
            }

            @Override
            public void onResetSession()
            {
                clientThread.invokeLater(FlippingHelperPlugin.this::resetSession);
            }
        }, horizonMinutes, maxRisk, minProfit, geSlots);

        BufferedImage icon = loadPluginIcon();
        navButton = NavigationButton.builder()
                .tooltip("FlipForge")
                .icon(icon)
                .priority(5)
                .panel(panel)
                .build();

        cancelCrossOverlay = createCancelCrossOverlay();

        clientToolbar.addNavigation(navButton);
        overlayManager.add(overlay);
        overlayManager.add(cancelCrossOverlay);
        inventoryOverlay = new FlipInventoryOverlay(this);
        overlayManager.add(inventoryOverlay);
        clerkOverlay = new FlipClerkOverlay(this, modelOutlineRenderer);
        overlayManager.add(clerkOverlay);
        overlay.registerMouse();
        keyManager.registerKeyListener(this);

        verifyKeyAsync();
        refreshTask = executorService.scheduleWithFixedDelay(
                this::refreshPricesAsync,
                0,
                REFRESH_INTERVAL_SECONDS,
                TimeUnit.SECONDS
        );
    }

    @Override
    protected void shutDown()
    {
        if (refreshTask != null)
        {
            refreshTask.cancel(false);
            refreshTask = null;
        }

        keyManager.unregisterKeyListener(this);
        overlay.unregisterMouse();
        if (cancelCrossOverlay != null)
        {
            overlayManager.remove(cancelCrossOverlay);
            cancelCrossOverlay = null;
        }
        if (inventoryOverlay != null)
        {
            overlayManager.remove(inventoryOverlay);
            inventoryOverlay = null;
        }
        if (clerkOverlay != null)
        {
            overlayManager.remove(clerkOverlay);
            clerkOverlay = null;
        }
        geClerkNpcs.clear();
        overlayManager.remove(overlay);

        if (navButton != null)
        {
            clientToolbar.removeNavigation(navButton);
            navButton = null;
        }

        trackedOffers.clear();
        boughtItemCosts.clear();
        boughtItemQuantities.clear();
        boughtItemSellPrices.clear();
        historySellTargets.clear();
        historyRecoveryHigh.clear();
        itemNameToIdCache.clear();
        profitCalculator.clear();
        cancelRecommendedSlots = Set.of();
        latestCandidates = List.of();
        latestMarketData = Map.of();
        cancelRecommendation = null;
        sellHighlightIds = Set.of();
        chatPromptMode = null;
        cachedInventoryCoins = 0L;
        cachedRemainingLimit = 0;
        lastSuggestionKey = null;
        lastStatus = null;
        tickStatusActive = false;
        lastPushedStats = null;
        lastNotice = null;
        lastSellHint = null;
        inputHint = null;
        heldItemIds = Set.of();
        blockedItemIds.clear();
        totalProfit = 0L;
        lastProfit = 0L;
        completedFlips = 0;
        if (panel != null)
        {
            panel.dispose();
        }
        panel = null;
        activeCandidate = null;
        activeInputMode = "NONE";
    }

    private Overlay createCancelCrossOverlay()
    {
        Overlay cross = new Overlay()
        {
            @Override
            public Dimension render(Graphics2D graphics)
            {
                graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                drawSlotProfits(graphics);
                drawSearchTarget(graphics);
                drawOfferSetupHighlights(graphics);

                Set<Integer> slotsToCancel = cancelRecommendedSlots;
                if (slotsToCancel == null || slotsToCancel.isEmpty())
                {
                    return null;
                }

                for (Integer slot : slotsToCancel)
                {
                    Rectangle bounds = findGeSlotBounds(slot);
                    if (bounds == null || bounds.width <= 0 || bounds.height <= 0)
                    {
                        continue;
                    }

                    graphics.setColor(new Color(220, 35, 35, 65));
                    graphics.fillRect(bounds.x, bounds.y, bounds.width, bounds.height);

                    graphics.setColor(new Color(255, 60, 60, 235));
                    graphics.setStroke(new BasicStroke(3.0f));
                    graphics.drawRect(bounds.x + 1, bounds.y + 1, bounds.width - 2, bounds.height - 2);

                    int badgeSize = 24;
                    int bx = bounds.x + bounds.width - badgeSize - 6;
                    int by = bounds.y + 6;
                    graphics.setColor(new Color(185, 20, 20, 235));
                    graphics.fillOval(bx, by, badgeSize, badgeSize);
                    graphics.setColor(Color.WHITE);
                    graphics.setStroke(new BasicStroke(2.2f));
                    graphics.drawOval(bx, by, badgeSize, badgeSize);

                    graphics.setFont(new Font("SansSerif", Font.BOLD, 16));
                    String mark = "✕";
                    FontMetrics fm = graphics.getFontMetrics();
                    int tx = bx + (badgeSize - fm.stringWidth(mark)) / 2;
                    int ty = by + ((badgeSize - fm.getHeight()) / 2) + fm.getAscent();
                    graphics.drawString(mark, tx, ty);
                }

                return null;
            }
        };
        cross.setPosition(OverlayPosition.DYNAMIC);
        cross.setLayer(OverlayLayer.ABOVE_WIDGETS);
        return cross;
    }

    /**
     * Odotettu voitto/tappio per tarjous (verojen jälkeen). Myynti: koko tarjous ostohinnalla; osto: jos esine
     * myydään nykyiseen markkinahintaan (wikin ylin - 1). Null, jos ostohintaa tai markkinaa ei tunneta.
     */
    private long[] expectedOfferProfit(TrackedOffer offer)
    {
        if (offer == null || offer.itemId <= 0 || offer.price <= 0L || offer.totalQuantity <= 0)
        {
            return null;
        }
        long unitProfit;
        long costBasis;
        if (offer.selling)
        {
            long avgBuy = profitCalculator.getAverageBuyPrice(offer.itemId);
            if (avgBuy <= 0L)
            {
                return null;
            }
            unitProfit = computeNetSellProceeds(offer.price) - avgBuy;
            costBasis = avgBuy;
        }
        else
        {
            // Ensisijaisesti ehdotuksen oma myyntihinta (sama, jolla ehdotus laskettiin); muuten markkinan high-1.
            long sellPrice = 0L;
            List<FlipCandidate> cands = this.latestCandidates;
            if (cands != null)
            {
                for (FlipCandidate c : cands)
                {
                    if (c != null && c.getItemId() == offer.itemId && c.getRecommendedSellPrice() > 0)
                    {
                        sellPrice = c.getRecommendedSellPrice();
                        break;
                    }
                }
            }
            if (sellPrice <= 0L)
            {
                Map<Integer, ItemMarketData> marketMap = this.latestMarketData;
                ItemMarketData market = marketMap != null ? marketMap.get(offer.itemId) : null;
                if (market == null || market.getBuyPrice() <= 1)
                {
                    return null;
                }
                sellPrice = market.getBuyPrice() - 1L;
            }
            unitProfit = computeNetSellProceeds(sellPrice) - offer.price;
            costBasis = offer.price;
        }
        long total = unitProfit * (long) offer.totalQuantity;
        long roiTenths = costBasis > 0L ? Math.round(unitProfit * 1000.0 / costBasis) : 0L;
        return new long[]{total, roiTenths};
    }

    private void drawSlotProfits(Graphics2D graphics)
    {
        if (!keyValid || trackedOffers.isEmpty())
        {
            return;
        }
        graphics.setFont(FontManager.getRunescapeSmallFont());
        FontMetrics fm = graphics.getFontMetrics();
        for (Map.Entry<Integer, TrackedOffer> entry : trackedOffers.entrySet())
        {
            TrackedOffer offer = entry.getValue();
            long[] pl = expectedOfferProfit(offer);
            if (pl == null)
            {
                continue;
            }
            Rectangle bounds = findGeSlotBounds(entry.getKey());
            if (bounds == null || bounds.width <= 0 || bounds.height <= 0)
            {
                continue;
            }
            // Näytä voitto/tappio vain kun hiiri on slotin päällä.
            net.runelite.api.Point mouse = client.getMouseCanvasPosition();
            if (mouse == null || !bounds.contains(mouse.getX(), mouse.getY()))
            {
                continue;
            }
            String text = (offer.selling ? "" : "~") + (pl[0] >= 0L ? "+" : "") + FlippingPanel.formatGp(pl[0])
                    + String.format(Locale.US, " (%.1f%%)", pl[1] / 10.0);
            int textWidth = fm.stringWidth(text);
            int x = bounds.x + (bounds.width - textWidth) / 2;
            int y = bounds.y + (int) (bounds.height * 0.70);
            graphics.setColor(new Color(0, 0, 0, 150));
            graphics.fillRoundRect(x - 4, y - fm.getAscent() - 1, textWidth + 8, fm.getHeight() + 2, 6, 6);
            graphics.setColor(pl[0] >= 0L ? new Color(90, 230, 90) : new Color(255, 90, 90));
            graphics.drawString(text, x, y);
        }
    }

    private Rectangle findGeSlotBounds(int slot)
    {
        if (client == null || !client.isClientThread())
        {
            return null;
        }
        int targetChild = 7 + slot;
        Widget slotWidget = client.getWidget(InterfaceID.GRAND_EXCHANGE, targetChild);
        if (slotWidget != null && !slotWidget.isHidden())
        {
            Rectangle r = slotWidget.getBounds();
            if (r != null && r.width > 30 && r.height > 30)
            {
                return r;
            }
        }

        for (Widget w : getAllVisibleGeWidgets())
        {
            Rectangle b = w.getBounds();
            if (b != null && b.width >= 80 && b.width <= 260 && b.height >= 70 && b.height <= 160)
            {
                String txt = w.getText();
                if (txt != null && (txt.equalsIgnoreCase("Buy") || txt.equalsIgnoreCase("Sell")))
                {
                    return new Rectangle(b.x - 4, b.y - 4, 150, 105);
                }
            }
        }
        return null;
    }

    private BufferedImage loadPluginIcon()
    {
        try
        {
            BufferedImage loaded = ImageUtil.loadImageResource(getClass(), "/flip_icon.png");
            if (loaded != null)
            {
                return loaded;
            }
        }
        catch (Exception ignored)
        {
        }

        BufferedImage fallback = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = fallback.createGraphics();
        g.setColor(new Color(255, 190, 50));
        g.fillRoundRect(1, 1, 14, 14, 4, 4);
        g.setColor(Color.BLACK);
        g.drawString("F", 5, 12);
        g.dispose();
        return fallback;
    }

    private boolean isCandidateUsable(FlipCandidate candidate, long availableGold)
    {
        if (candidate == null || availableGold <= 0L || blockedItemIds.contains(candidate.getItemId()))
        {
            return false;
        }
        if (getFreeBuySlots() <= 0 || isItemBusy(candidate.getItemId()))
        {
            return false;
        }
        if (remainingBuyLimit(candidate.getItemId()) <= 0)
        {
            return false; // GE:n 4 h ostoraja täynnä
        }
        long buyPrice = candidate.getRecommendedBuyPrice();
        if (buyPrice <= 0L || buyPrice > availableGold)
        {
            return false;
        }
        if (buyPrice < 50L && candidate.getNetProfitPerItem() < 2)
        {
            return false; // halpa item (alle 50 gp): nettovoiton oltava vähintään 2 gp/kpl
        }
        int affordable = getAffordableQuantity(candidate);
        if (affordable <= 0)
        {
            return false;
        }
        long minP = minProfit;
        // Minimivoitto lasketaan siitä määrästä, jonka oikeasti voi ostaa (raha, slotit ja ostoraja huomioiden).
        return minP <= 0L || (long) candidate.getNetProfitPerItem() * affordable >= minP;
    }

    private List<FlipCandidate> filterUsableCandidates(List<FlipCandidate> candidates, long availableGold)
    {
        if (candidates == null || candidates.isEmpty() || availableGold <= 0L)
        {
            return List.of();
        }
        List<FlipCandidate> out = new ArrayList<>();
        for (FlipCandidate c : candidates)
        {
            if (isCandidateUsable(c, availableGold))
            {
                out.add(c);
            }
        }
        return out;
    }

    private FlipCandidate getTopCandidate()
    {
        if (paused)
        {
            this.activeCandidate = null;
            return null;
        }
        long availableGold = getAvailableGold();
        FlipCandidate current = this.activeCandidate;
        if (current != null && isCandidateUsable(current, availableGold))
        {
            return current;
        }
        List<FlipCandidate> usable = filterUsableCandidates(this.latestCandidates, availableGold);
        FlipCandidate top = usable.isEmpty() ? null : usable.get(0);
        this.activeCandidate = top;
        return top;
    }

    /** Statusrivin lisäys: montako ehdokasta palvelimen täyttömalli pudotti ja mikä on pääomaan suhteutettu voittoraja. */
    /**
     * Valitsee talouden asetuksen ja maailman mukaan. Vaihtuessa vanhat ehdotukset, käyrät ja myyntitavoitteet
     * hylätään (eri pörssi, eri hinnat) ja vero asetetaan (hardcore: ei veroa). Client-säie.
     */
    private void updateActiveGame()
    {
        PriceMarket pm = config.priceMarket();
        boolean hc = pm == PriceMarket.HARDCORE
                || (pm != PriceMarket.MAIN && client.getGameState() == GameState.LOGGED_IN
                    && client.getWorldType().contains(WorldType.HARDCORE_MAIN));
        String game = hc ? RemoteClient.GAME_HARDCORE : RemoteClient.GAME_MAIN;
        ProfitCalculator.setTaxFree(hc);
        if (!game.equals(activeGame))
        {
            activeGame = game;
            latestCandidates = List.of();
            latestMarketData = Map.of();
            chartCache.clear();
            historySellTargets.clear();
        historyRecoveryHigh.clear();
            historyFetchedAt.clear();
            refreshPricesAsync();
        }
    }

    private String filterNote(RemoteClient.SuggestResult remote)
    {
        StringBuilder sb = new StringBuilder();
        if (RemoteClient.GAME_HARDCORE.equals(activeGame))
        {
            sb.append(". Hardcore prices (no tax)");
        }
        if (remote.excluded > 0)
        {
            sb.append(". Skipped ").append(remote.excluded).append(" (buy limit reached / already in a slot)");
        }
        if (remote.membersRemoved > 0)
        {
            sb.append(sb.length() > 0 ? ", " : ". ").append("F2P: members items removed");
        }
        if (remote.fillDropped > 0)
        {
            sb.append(sb.length() > 0 ? ", f" : ". F").append("ill model removed ").append(remote.fillDropped);
        }
        if (remote.capitalFloor > 0L)
        {
            sb.append(sb.length() > 0 ? ", " : ". ").append("profit floor ").append(FlippingPanel.formatGp(remote.capitalFloor));
        }
        return sb.toString();
    }

    /** GE-haun tulosrivien esineet ylhäältä alas. Vain client-säie. */
    private List<Widget> searchResultIcons()
    {
        List<Widget> out = new ArrayList<>();
        if (client == null)
        {
            return out;
        }
        Set<Widget> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        for (int childId = 0; childId <= 80; childId++)
        {
            Widget w = client.getWidget(InterfaceID.CHATBOX, childId);
            if (w == null || w.isHidden())
            {
                continue;
            }
            for (Widget[] arr : new Widget[][]{w.getDynamicChildren(), w.getStaticChildren(), w.getChildren()})
            {
                if (arr == null)
                {
                    continue;
                }
                for (Widget c : arr)
                {
                    if (c != null && !c.isHidden() && c.getItemId() > 0 && seen.add(c))
                    {
                        out.add(c);
                    }
                }
            }
        }
        out.sort((a, b) ->
        {
            Rectangle ba = a.getBounds();
            Rectangle bb = b.getBounds();
            int ya = ba != null ? ba.y : 0;
            int yb = bb != null ? bb.y : 0;
            if (ya != yb)
            {
                return Integer.compare(ya, yb);
            }
            return Integer.compare(ba != null ? ba.x : 0, bb != null ? bb.x : 0);
        });
        return out;
    }

    /** Client-tick (20 ms välein, tarkistus ~100 ms): estää Enterin, jos haun ensimmäinen tulos on väärä esine. */
    @Subscribe
    public void onClientTick(ClientTick event)
    {
        if (!keyValid || !"SEARCH".equals(activeInputMode))
        {
            searchEnterBlocked = false;
            searchTargetId = -1;
            searchEmptyTicks = 0;
            searchFellBack = false;
            return;
        }
        if (++searchGuardTicks % 5 != 0)
        {
            return;
        }
        FlipCandidate top = getTopCandidate();
        List<Widget> results = searchResultIcons();
        // Jos koko nimellä (sulkeineen) ei löydy mitään ~1 s sisällä, kokeillaan perusnimeä ilman sulkeita.
        String typed = client.getVarcStrValue(VarClientStr.INPUT_TEXT);
        if (top != null && results.isEmpty() && typed != null && !typed.isBlank() && !searchFellBack)
        {
            if (++searchEmptyTicks >= 10)
            {
                String plain = cleanSearchName(top);
                if (!plain.isBlank() && !plain.equals(typed))
                {
                    client.setVarcStrValue(VarClientStr.INPUT_TEXT, plain);
                }
                searchFellBack = true;
                searchEmptyTicks = 0;
            }
        }
        else
        {
            searchEmptyTicks = 0;
        }
        if (top == null || results.isEmpty())
        {
            searchEnterBlocked = false;
            searchTargetId = -1;
            return;
        }
        int target = normalizeItemId(top.getItemId());
        searchTargetId = target;
        searchEnterBlocked = normalizeItemId(results.get(0).getItemId()) != target;
    }

    /** Overlay (client-säie): ehdotetun esineen rivi GE-haun tuloksissa tai null. */
    private Rectangle searchTargetBounds()
    {
        int target = searchTargetId;
        if (target <= 0 || !"SEARCH".equals(activeInputMode))
        {
            return null;
        }
        for (Widget w : searchResultIcons())
        {
            if (normalizeItemId(w.getItemId()) == target)
            {
                return w.getBounds();
            }
        }
        return null;
    }

    private void drawSearchTarget(Graphics2D graphics)
    {
        if (!keyValid)
        {
            return;
        }
        Rectangle b = searchTargetBounds();
        if (b == null || b.width <= 0 || b.height <= 0)
        {
            return;
        }
        graphics.setColor(new Color(60, 255, 100, 230));
        graphics.setStroke(new BasicStroke(3.0f));
        graphics.drawRect(b.x - 2, b.y - 2, b.width + 4, b.height + 4);
    }

    /** Itemin koko nimi sulkeineen (esim. "Divine ranging potion(4)", "Dragon bolts (e)"): tarkempi haku kuin pelkkä perusnimi. */
    private String fullSearchName(FlipCandidate candidate)
    {
        if (candidate == null)
        {
            return "";
        }
        if (client != null && client.isClientThread() && candidate.getItemId() > 0)
        {
            ItemComposition comp = client.getItemDefinition(candidate.getItemId());
            if (comp != null && comp.getName() != null && !comp.getName().isBlank()
                    && !comp.getName().trim().equalsIgnoreCase("null"))
            {
                return comp.getName().trim();
            }
        }
        String name = candidate.getName();
        return name == null ? "" : name.trim();
    }

    private String cleanSearchName(FlipCandidate candidate)
    {
        if (candidate == null)
        {
            return "";
        }
        if (client != null && client.isClientThread() && candidate.getItemId() > 0)
        {
            ItemComposition comp = client.getItemDefinition(candidate.getItemId());
            if (comp != null && comp.getName() != null && !comp.getName().isBlank())
            {
                String raw = comp.getName().trim();
                if (!raw.equalsIgnoreCase("null"))
                {
                    return raw.replaceAll("\\s*\\([^)]*\\)", "").trim();
                }
            }
        }
        String name = candidate.getName();
        if (name == null)
        {
            return "";
        }
        return name.replaceAll("\\s*\\([^)]*\\)", "").trim();
    }

    private String normalizeLooseName(String name)
    {
        if (name == null)
        {
            return "";
        }
        return name.replaceAll("\\s*\\([^)]*\\)", "").trim().toLowerCase(Locale.ROOT);
    }

    private void collectVisibleGeWidgets(Widget root, List<Widget> out)
    {
        if (root == null || root.isHidden())
        {
            return;
        }
        out.add(root);
        Widget[] dyn = root.getDynamicChildren();
        if (dyn != null)
        {
            for (Widget w : dyn)
            {
                if (w != null && !w.isHidden())
                {
                    out.add(w);
                }
            }
        }
        Widget[] nested = root.getNestedChildren();
        if (nested != null)
        {
            for (Widget w : nested)
            {
                if (w != null && !w.isHidden())
                {
                    collectVisibleGeWidgets(w, out);
                }
            }
        }
    }

    private List<Widget> getAllVisibleGeWidgets()
    {
        List<Widget> out = new ArrayList<>();
        if (client == null || !client.isClientThread())
        {
            return out;
        }
        for (int childId = 0; childId <= 200; childId++)
        {
            Widget w = client.getWidget(InterfaceID.GRAND_EXCHANGE, childId);
            if (w != null && !w.isHidden())
            {
                collectVisibleGeWidgets(w, out);
            }
        }
        return out;
    }

    private String detectSelectedGeItemName()
    {
        if (client == null || !client.isClientThread())
        {
            return null;
        }
        for (Widget w : getAllVisibleGeWidgets())
        {
            String txt = w.getText();
            if (txt == null || txt.isBlank())
            {
                continue;
            }
            String trimmed = txt.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if (lower.startsWith("buy offer")
                    || lower.startsWith("sell offer")
                    || lower.startsWith("choose an item")
                    || lower.startsWith("click the icon")
                    || lower.startsWith("grand exchange")
                    || lower.startsWith("quantity")
                    || lower.startsWith("price per item")
                    || lower.startsWith("confirm")
                    || lower.startsWith("history")
                    || lower.contains("buy limit")
                    || lower.contains("convenience fee")
                    || lower.contains("actively traded")
                    || lower.contains("i need another ingredient")
                    || lower.contains("small sweet smelling")
                    || lower.contains("coins")
                    || lower.contains("enter price")
                    || lower.contains("enter quantity")
                    || lower.equals("---")
                    || lower.matches("^[+-]?[\\d,.\\s]+[kmb]?(\\s*gp)?$"))
            {
                continue;
            }
            if (trimmed.length() >= 2 && trimmed.length() <= 60 && !trimmed.contains("."))
            {
                return trimmed;
            }
        }
        return null;
    }

    private int extractGeFallbackPrice()
    {
        if (client == null || !client.isClientThread())
        {
            return 0;
        }
        for (Widget w : getAllVisibleGeWidgets())
        {
            String txt = w.getText();
            if (txt == null || txt.isBlank())
            {
                continue;
            }
            Matcher m = ACTIVELY_TRADED_PATTERN.matcher(txt);
            if (m.find())
            {
                String digits = m.group(1).replaceAll("[^0-9]", "");
                if (!digits.isEmpty())
                {
                    try
                    {
                        return Integer.parseInt(digits);
                    }
                    catch (NumberFormatException ignored)
                    {
                    }
                }
            }
        }
        return 0;
    }

    private int extractGeRemainingLimit()
    {
        if (client == null || !client.isClientThread())
        {
            return 0;
        }
        for (int childId = 0; childId <= 140; childId++)
        {
            Widget w = client.getWidget(InterfaceID.CHATBOX, childId);
            if (w == null || w.isHidden() || w.getText() == null)
            {
                continue;
            }
            Matcher m = REMAINING_LIMIT_PATTERN.matcher(w.getText());
            if (m.find())
            {
                String digits = m.group(1).replaceAll("[^0-9]", "");
                if (!digits.isEmpty())
                {
                    try
                    {
                        return Integer.parseInt(digits);
                    }
                    catch (NumberFormatException ignored)
                    {
                    }
                }
            }
        }
        return 0;
    }

    private int findItemIdByExactOrLooseName(String geItemName)
    {
        if (geItemName == null || geItemName.isBlank() || client == null || !client.isClientThread())
        {
            return -1;
        }
        String targetExact = geItemName.trim().toLowerCase(Locale.ROOT);
        Integer cached = itemNameToIdCache.get(targetExact);
        if (cached != null)
        {
            return cached;
        }

        String targetLoose = normalizeLooseName(geItemName);
        int resolved = resolveItemIdUncached(targetExact, targetLoose);
        if (resolved > 0)
        {
            itemNameToIdCache.put(targetExact, resolved);
        }
        return resolved;
    }

    private int resolveItemIdUncached(String targetExact, String targetLoose)
    {
        List<FlipCandidate> all = this.latestCandidates;
        if (all != null)
        {
            for (FlipCandidate c : all)
            {
                if (c.getName() != null && c.getName().trim().toLowerCase(Locale.ROOT).equals(targetExact))
                {
                    return c.getItemId();
                }
            }
            for (FlipCandidate c : all)
            {
                if (c.getName() != null && normalizeLooseName(c.getName()).equals(targetLoose))
                {
                    return c.getItemId();
                }
            }
        }

        ItemContainer inv = client.getItemContainer(InventoryID.INVENTORY);
        if (inv != null)
        {
            for (Item item : inv.getItems())
            {
                if (item == null || item.getId() <= 0)
                {
                    continue;
                }
                ItemComposition comp = client.getItemDefinition(item.getId());
                if (comp != null && comp.getName() != null)
                {
                    String compName = comp.getName().trim().toLowerCase(Locale.ROOT);
                    if (compName.equals(targetExact) || normalizeLooseName(compName).equals(targetLoose))
                    {
                        return item.getId();
                    }
                }
            }
        }

        for (ItemMarketData market : latestMarketData.values())
        {
            if (market == null || market.getName() == null)
            {
                continue;
            }
            String marketName = market.getName().trim().toLowerCase(Locale.ROOT);
            if (marketName.equals(targetExact) || normalizeLooseName(marketName).equals(targetLoose))
            {
                return market.getItemId();
            }
        }
        return -1;
    }

    private int detectSelectedGeItemId()
    {
        if (client == null || !client.isClientThread())
        {
            return -1;
        }
        int id = client.getVarpValue(VARP_CURRENT_GE_ITEM);
        return id > 0 ? normalizeItemId(id) : -1;
    }

    private int normalizeItemId(int id)
    {
        if (client != null && client.isClientThread() && id > 0)
        {
            ItemComposition comp = client.getItemDefinition(id);
            if (comp != null && comp.getNote() != -1)
            {
                return comp.getLinkedNoteId();
            }
        }
        return id;
    }

    /**
     * Palauttaa ehdokkaan sille esineelle, jota GE:ssä juuri asetetaan. Jos esine tunnistetaan mutta se ei ole
     * ehdokkaiden joukossa, palautetaan null (EI koskaan toisen esineen hintaa/määrää).
     */
    private FlipCandidate resolveCandidateForCurrentGe(FlipCandidate fallback)
    {
        int geId = detectSelectedGeItemId();
        if (geId > 0 && isSettingUpOfferInGe())
        {
            return findCandidateByItemId(geId);
        }
        String geItemName = detectSelectedGeItemName();
        if (geItemName == null || geItemName.isBlank())
        {
            return (sellingOffer || isSettingUpOfferInGe()) ? null : fallback;
        }
        String targetExact = geItemName.trim().toLowerCase(Locale.ROOT);
        String targetLoose = normalizeLooseName(geItemName);

        List<FlipCandidate> all = this.latestCandidates;
        if (all != null)
        {
            for (FlipCandidate c : all)
            {
                if (c.getName() != null && c.getName().trim().toLowerCase(Locale.ROOT).equals(targetExact))
                {
                    return c;
                }
            }
            for (FlipCandidate c : all)
            {
                if (c.getName() != null && normalizeLooseName(c.getName()).equals(targetLoose))
                {
                    return c;
                }
            }
        }
        return null;
    }

    private int resolveBestSellPrice(int itemId, FlipCandidate candidate, String geItemName)
    {
        int resolvedId = itemId > 0 ? itemId : findItemIdByExactOrLooseName(geItemName);
        if (resolvedId > 0)
        {
            Integer saved = boughtItemSellPrices.get(resolvedId);
            FlipCandidate match = findCandidateByItemId(resolvedId);
            ItemMarketData market = latestMarketData.get(resolvedId);
            int current = 0;
            if (match != null && match.getRecommendedSellPrice() > 0)
            {
                current = match.getRecommendedSellPrice();
            }
            else if (market != null)
            {
                current = Math.max(0, market.sellTarget(System.currentTimeMillis() / 1000L));
            }
            // Katso taaksepäin: jos esine on viime tunteina käynyt säännöllisesti nykyistä ylempänä, myy sen mukaan.
            Integer histTarget = historySellTargets.get(resolvedId);
            if (histTarget != null && current > 0 && histTarget > current)
            {
                current = Math.min(histTarget, (int) Math.floor(current * (1.0 + SELL_HISTORY_MAX_PREMIUM)));
            }
            // Ei paniikkimyyntiä: jos hinta on 3 h aikana käynyt säännöllisesti ostohinnan (+ vero) yläpuolella,
            // myydään vähintään omaan hintaan ja odotetaan.
            long floor = noPanicFloor(resolvedId);
            if (floor > current && floor <= Integer.MAX_VALUE)
            {
                current = (int) floor;
            }
            // Ostohetkellä tallennettu myyntihinta kelpaa vain jos se ei ole selvästi nykyisen markkinan yläpuolella
            // (muuten tarjous ei täyty ja peruutussuositus ehdottaisi samaa hintaa uudestaan).
            if (saved != null && saved > 0 && (current <= 0 || saved <= current + priceTolerance(current)))
            {
                return saved;
            }
            if (current > 0)
            {
                return current;
            }
        }
        if (candidate != null && candidate.getRecommendedSellPrice() > 0)
        {
            return candidate.getRecommendedSellPrice();
        }
        return extractGeFallbackPrice();
    }

    private boolean isSettingUpOfferInGe()
    {
        if (client == null || !client.isClientThread())
        {
            return false;
        }
        for (Widget w : getAllVisibleGeWidgets())
        {
            if (w.getText() == null)
            {
                continue;
            }
            String lower = w.getText().toLowerCase(Locale.ROOT).trim();
            if (lower.startsWith("buy offer") || lower.startsWith("sell offer"))
            {
                return true;
            }
        }
        return false;
    }

    private void loadSavedPreferences()
    {
        Integer savedHorizon = configManager.getConfiguration(CONFIG_GROUP, "horizonMinutes", Integer.class);
        if (savedHorizon != null && savedHorizon > 0)
        {
            horizonMinutes = savedHorizon;
        }
        maxRisk = RiskFilter.parseOrDefault(configManager.getConfiguration(CONFIG_GROUP, "maxRisk"), RiskFilter.HIGH);
        Long savedMinProfit = configManager.getConfiguration(CONFIG_GROUP, "minProfit", Long.class);
        minProfit = savedMinProfit != null && savedMinProfit > 0L ? savedMinProfit : 0L;
        Integer savedSlots = configManager.getConfiguration(CONFIG_GROUP, "geSlots", Integer.class);
        geSlots = savedSlots != null && savedSlots >= 1 && savedSlots <= 8 ? savedSlots : FlippingPanel.DEFAULT_GE_SLOTS;
    }

    /** Valitsee aktiivisen ehdotuksen: säilyttää nykyisen, jos se on yhä käyttökelpoinen, muuten ensimmäinen. */
    private void applySelection(List<FlipCandidate> usable)
    {
        if (paused || usable.isEmpty())
        {
            this.activeCandidate = null;
            pushSuggestion(usable);
            return;
        }
        FlipCandidate current = this.activeCandidate;
        FlipCandidate keep = null;
        if (current != null)
        {
            for (FlipCandidate c : usable)
            {
                if (c.getItemId() == current.getItemId())
                {
                    keep = c;
                    break;
                }
            }
        }
        this.activeCandidate = keep != null ? keep : usable.get(0);
        pushSuggestion(usable);
    }

    /** Päivittää paneelin ehdotuskortin vain, kun jokin näkyvä asia on muuttunut. */
    private void pushSuggestion(List<FlipCandidate> usable)
    {
        FlippingPanel p = panel;
        if (p == null)
        {
            return;
        }
        FlipCandidate c = this.activeCandidate;
        int qty = c != null ? getAffordableQuantity(c) : 0;
        int index = 0;
        if (c != null)
        {
            for (int i = 0; i < usable.size(); i++)
            {
                if (usable.get(i).getItemId() == c.getItemId())
                {
                    index = i + 1;
                    break;
                }
            }
        }
        int total = usable.size();
        String key = c == null
                ? "none|" + paused + "|" + total
                : c.getItemId() + "|" + c.getRecommendedBuyPrice() + "|" + c.getRecommendedSellPrice()
                + "|" + qty + "|" + index + "|" + total + "|" + c.getConfidenceScore();
        if (key.equals(lastSuggestionKey))
        {
            return;
        }
        lastSuggestionKey = key;
        final int fIndex = index;
        SwingUtilities.invokeLater(() -> p.setSuggestion(c, qty, fIndex, total));
        updateChartAsync(c);
    }

    private volatile int chartItemId = -1;
    private final Map<Integer, Object[]> chartCache = new ConcurrentHashMap<>(); // itemId -> [haettu ms, List<PricePoint>]
    private static final long CHART_CACHE_MS = 5L * 60_000L;

    /** Hakee ehdotetun itemin historian palvelimelta (välimuistilla) ja päivittää paneelin hintakäyrän. */
    private void updateChartAsync(FlipCandidate c)
    {
        if (c == null || !keyValid)
        {
            chartItemId = -1;
            return;
        }
        final int itemId = c.getItemId();
        final long buy = c.getRecommendedBuyPrice();
        final long sell = c.getRecommendedSellPrice();
        Map<Integer, ItemMarketData> market = this.latestMarketData;
        ItemMarketData m = market != null ? market.get(itemId) : null;
        final long vol = m != null ? m.getVolume1h() : 0L;
        chartItemId = itemId;
        executorService.execute(() ->
        {
            try
            {
                Object[] hit = chartCache.get(itemId);
                @SuppressWarnings("unchecked")
                List<PricePoint> pts = (hit != null && System.currentTimeMillis() - (Long) hit[0] < CHART_CACHE_MS)
                        ? (List<PricePoint>) hit[1]
                        : null;
                if (pts == null)
                {
                    pts = remoteClient().fetchSeries(config.serverUrl(), clientId, itemId, activeGame);
                    chartCache.put(itemId, new Object[]{System.currentTimeMillis(), pts});
                }
                if (chartItemId != itemId)
                {
                    return; // valinta ehti vaihtua
                }
                final List<PricePoint> fp = pts;
                FlippingPanel pp = panel;
                if (pp != null)
                {
                    SwingUtilities.invokeLater(() -> pp.setChart(fp, buy, sell, vol));
                }
            }
            catch (java.io.IOException | RuntimeException ex)
            {
                log.debug("Hintakäyrän haku epäonnistui (esine {})", itemId, ex);
            }
        });
    }

    private void pushStatus(String text)
    {
        FlippingPanel p = panel;
        if (p == null || java.util.Objects.equals(text, lastStatus))
        {
            return;
        }
        lastStatus = text;
        SwingUtilities.invokeLater(() -> p.setStatus(text));
    }

    private List<FlipCandidate> currentUsable()
    {
        return filterUsableCandidates(this.latestCandidates, getAvailableGold());
    }

    private void reselectCandidate()
    {
        applySelection(currentUsable());
        if (paused)
        {
            pushStatus("Paused");
            tickStatusActive = true;
        }
    }

    private void cycleToNextCandidate()
    {
        List<FlipCandidate> usable = currentUsable();
        if (usable.isEmpty() || paused)
        {
            return;
        }
        FlipCandidate current = this.activeCandidate;
        int idx = -1;
        if (current != null)
        {
            for (int i = 0; i < usable.size(); i++)
            {
                if (usable.get(i).getItemId() == current.getItemId())
                {
                    idx = i;
                    break;
                }
            }
        }
        this.activeCandidate = usable.get((idx + 1) % usable.size());
        pushSuggestion(usable);
    }

    private void blockActiveCandidate()
    {
        FlipCandidate current = this.activeCandidate;
        if (current == null)
        {
            return;
        }
        blockedItemIds.add(current.getItemId());
        this.activeCandidate = null;
        applySelection(currentUsable());
    }

    /** Kirjanpidon tiedosto RuneLiten plugin-datakansiossa (vanha .runelite/flippinghelper siirtyy sinne itsestään). */
    private net.runelite.client.util.Filepath ledgerPath()
    {
        try
        {
            return getPluginDirectory().joinSegment("ledger.json");
        }
        catch (java.io.IOException | RuntimeException ex)
        {
            log.warn("FlipForge-datakansiota ei voitu avata, kirjanpitoa ei tallenneta", ex);
            return null;
        }
    }

    /** Lataa tallennetut positiot ja ostohinnat edelliseltä kerralta. */
    private void loadLedger()
    {
        ledger.load(ledgerPath());
        applyLedgerPositions();
    }

    /** Ottaa kirjanpidon avoimet positiot käyttöön (ostohinnat ym.). Client-säie tai käynnistys. */
    private void applyLedgerPositions()
    {
        for (FlipLedger.Position p : ledger.getPositions())
        {
            profitCalculator.restorePosition(p.getItemId(), p.getQuantity(), p.getTotalCost());
            long avg = profitCalculator.getAverageBuyPrice(p.getItemId());
            if (avg > 0L)
            {
                boughtItemCosts.put(p.getItemId(), avg);
                boughtItemQuantities.put(p.getItemId(), p.getQuantity());
            }
        }
    }

    // ---- kirjanpidon synkronointi palvelimelle (seuranta usealla koneella) ----
    private final java.util.concurrent.atomic.AtomicBoolean ledgerSyncing = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile long ledgerRemoteUpdated = 0L;
    private volatile long ledgerPushedLocalUpdated = 0L;
    private volatile long lastLedgerSyncMs = 0L;
    private volatile String ledgerInitialSyncPlayer = null;
    private static final long LEDGER_SYNC_INTERVAL_MS = 5L * 60_000L;

    /**
     * Hakee palvelimen kirjanpidon, yhdistää sen paikalliseen ja tallentaa tuloksen palvelimelle. Ensimmäisellä
     * kerralla hahmolle (initial) otetaan palvelimen positiot käyttöön, jos ne ovat uudempia kuin paikalliset.
     * Blokkaava: vain taustasäikeestä.
     */
    private void syncLedgerNow(boolean initial)
    {
        if (!keyValid || playerName == null || !ledgerSyncing.compareAndSet(false, true))
        {
            return;
        }
        try
        {
            lastLedgerSyncMs = System.currentTimeMillis();
            RemoteClient rc = remoteClient();
            String url = config.serverUrl();
            String key = clientId;
            RemoteClient.LedgerSnapshot snap = rc.fetchLedger(url, key);
            if (snap.ledger != null && (initial || snap.updated > ledgerRemoteUpdated))
            {
                boolean adopt = initial && snap.updated > ledger.getUpdated();
                ledger.mergeRemote(snap.ledger, adopt);
                if (adopt)
                {
                    clientThread.invokeLater(() ->
                    {
                        profitCalculator.clear();
                        boughtItemCosts.clear();
                        boughtItemQuantities.clear();
                        applyLedgerPositions();
                        pushStats();
                        refreshHoldings();
                    });
                }
                persistLocalOnly();
            }
            ledgerRemoteUpdated = snap.updated;
            long localUpdated = ledger.getUpdated();
            if (initial || localUpdated > ledgerPushedLocalUpdated)
            {
                ledgerRemoteUpdated = rc.pushLedger(url, key, ledgerRemoteUpdated, ledger.toJson());
                ledgerPushedLocalUpdated = localUpdated;
            }
        }
        catch (RemoteClient.ServerException ex)
        {
            if (ex.code == 409)
            {
                log.debug("Kirjanpidon synkronointi: palvelimella uudempi versio, yhdistetään seuraavalla kerralla");
                ledgerRemoteUpdated = 0L;
            }
            else
            {
                log.debug("Kirjanpidon synkronointi epäonnistui ({})", ex.code);
            }
        }
        catch (java.io.IOException | RuntimeException ex)
        {
            log.debug("Kirjanpidon synkronointi epäonnistui", ex);
        }
        finally
        {
            ledgerSyncing.set(false);
        }
    }

    /** Kutsutaan säännöllisesti (pricing-päivityksen yhteydessä): ensimmäinen synkronointi hahmolle, sitten tarvittaessa. */
    private void maybeSyncLedger()
    {
        if (!keyValid || playerName == null)
        {
            return;
        }
        if (!playerName.equals(ledgerInitialSyncPlayer))
        {
            ledgerInitialSyncPlayer = playerName;
            syncLedgerNow(true);
            return;
        }
        long now = System.currentTimeMillis();
        if (ledger.getUpdated() > ledgerPushedLocalUpdated || now - lastLedgerSyncMs > LEDGER_SYNC_INTERVAL_MS)
        {
            syncLedgerNow(false);
        }
    }

    private void persistLocalOnly()
    {
        ledger.save();
    }

    private void persistLedger()
    {
        executorService.execute(ledger::save);
    }

    private String itemDisplayName(int itemId)
    {
        Map<Integer, ItemMarketData> marketMap = this.latestMarketData;
        ItemMarketData m = marketMap != null ? marketMap.get(itemId) : null;
        if (m != null && m.getName() != null && !m.getName().isBlank())
        {
            return m.getName();
        }
        if (client != null && client.isClientThread())
        {
            ItemComposition comp = client.getItemDefinition(itemId);
            if (comp != null && comp.getName() != null && !comp.getName().isBlank())
            {
                return comp.getName();
            }
        }
        return "Item #" + itemId;
    }

    private void resetSession()
    {
        profitCalculator.resetRealized();
        totalProfit = 0L;
        lastProfit = 0L;
        completedFlips = 0;
        sessionStartMillis = System.currentTimeMillis();
        pushStats();
    }

    private SessionStats buildSessionStats()
    {
        Map<Integer, ItemMarketData> market = this.latestMarketData;
        long unrealized = 0L;
        long holdingsValue = 0L;
        List<SessionStats.Holding> lines = new ArrayList<>();
        for (ProfitCalculator.OpenPosition pos : profitCalculator.getOpenPositions())
        {
            ItemMarketData m = market != null ? market.get(pos.getItemId()) : null;
            long qty = pos.getQuantity();
            long unit = (m != null && m.getBuyPrice() > 0)
                    ? m.getBuyPrice()
                    : pos.getTotalCost() / Math.max(1L, qty);
            // Jos itemille on oma myyntitarjous, lasketaan se sillä hinnalla (sama luku kuin slotin päällä).
            for (TrackedOffer to : trackedOffers.values())
            {
                if (to != null && to.selling && to.itemId == pos.getItemId() && to.price > 0L)
                {
                    unit = to.price;
                    break;
                }
            }
            long net = (unit - ProfitCalculator.calculateTaxPerItem(unit)) * qty;
            long profit = net - pos.getTotalCost();
            unrealized += profit;
            holdingsValue += net;
            String name = (m != null && m.getName() != null) ? m.getName() : "Item #" + pos.getItemId();
            lines.add(new SessionStats.Holding(qty, name, profit));
        }
        lines.sort((a, b) -> Long.compare(Math.abs(b.getUnrealizedProfit()), Math.abs(a.getUnrealizedProfit())));
        if (lines.size() > 8)
        {
            lines = new ArrayList<>(lines.subList(0, 8));
        }
        long basis = profitCalculator.getRealizedCostBasis();
        double roi = basis > 0L ? (totalProfit * 100.0) / basis : 0.0;
        long portfolio = getInventoryCoins() + getLockedBuyGold() + holdingsValue;
        return new SessionStats(totalProfit, unrealized, completedFlips, roi, sessionStartMillis, portfolio, lines);
    }

    private void pushStats()
    {
        FlippingPanel p = panel;
        if (p == null)
        {
            return;
        }
        int historyVersion = ledger.getVersion();
        if (historyVersion != lastHistoryVersion)
        {
            lastHistoryVersion = historyVersion;
            List<FlipLedger.Entry> recent = ledger.recent(12);
            long historyTotal = ledger.totalProfit();
            int historyCount = ledger.size();
            int historyWins = ledger.wins();
            SwingUtilities.invokeLater(() -> p.setHistory(historyTotal, historyCount, historyWins, recent));
        }
        SessionStats stats = buildSessionStats();
        if (stats.equals(lastPushedStats))
        {
            return;
        }
        lastPushedStats = stats;
        SwingUtilities.invokeLater(() -> p.setStats(stats));
    }

    private boolean isCoinsItem(Item item)
    {
        if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
        {
            return false;
        }
        if (item.getId() == ItemID.COINS || item.getId() == 995)
        {
            return true;
        }
        if (client != null && client.isClientThread())
        {
            ItemComposition comp = client.getItemDefinition(item.getId());
            if (comp != null && comp.getName() != null)
            {
                return "coins".equalsIgnoreCase(comp.getName().trim());
            }
        }
        return false;
    }

    private long getInventoryCoins()
    {
        if (client == null || !client.isClientThread())
        {
            return cachedInventoryCoins;
        }
        ItemContainer inv = client.getItemContainer(InventoryID.INVENTORY);
        if (inv == null)
        {
            return cachedInventoryCoins;
        }
        long coins = 0L;
        for (Item item : inv.getItems())
        {
            if (isCoinsItem(item))
            {
                coins += item.getQuantity();
            }
        }
        cachedInventoryCoins = coins;
        return coins;
    }

    private long getLockedBuyGold()
    {
        long locked = 0L;
        for (TrackedOffer offer : trackedOffers.values())
        {
            if (!offer.selling && offer.price > 0)
            {
                int remaining = Math.max(0, offer.totalQuantity - offer.lastQuantitySold);
                locked += offer.price * (long) remaining;
            }
        }
        return locked;
    }

    public long getAvailableGold()
    {
        // Peli ottaa ostotarjouksiin sidotun rahan pois inventaariosta heti, joten sidottua rahaa
        // ei saa vähentää uudestaan (se tuplasi aiemmin lukitun summan ja pienensi käytettävää rahaa).
        return Math.max(0L, getInventoryCoins());
    }

    private int getGeSlotCount()
    {
        return Math.max(1, Math.min(f2pWorld ? 3 : 8, geSlots)); // ilmaismaailmassa enintään 3 GE-slottia
    }

    private int getFreeSlots()
    {
        return Math.max(0, getGeSlotCount() - trackedOffers.size());
    }

    private Set<Integer> offerItemIds()
    {
        Set<Integer> ids = new HashSet<>();
        for (TrackedOffer o : trackedOffers.values())
        {
            if (o.itemId > 0)
            {
                ids.add(o.itemId);
            }
        }
        return ids;
    }

    /**
     * Jäljellä oleva GE:n 4 h ostoraja: raja miinus tässä ikkunassa ostetut ja avointen ostotarjousten
     * täyttämättömät kappaleet. Integer.MAX_VALUE, jos rajaa ei tunneta.
     */
    private int remainingBuyLimit(int itemId)
    {
        Map<Integer, ItemMarketData> marketMap = this.latestMarketData;
        ItemMarketData market = marketMap != null ? marketMap.get(itemId) : null;
        int limit = market != null ? market.getBuyLimit() : 0;
        if (limit <= 0)
        {
            return Integer.MAX_VALUE;
        }
        long used = ledger.limitUsed(itemId, System.currentTimeMillis());
        for (TrackedOffer o : trackedOffers.values())
        {
            if (o.itemId == itemId && !o.selling)
            {
                used += Math.max(0, o.totalQuantity - o.lastQuantitySold);
            }
        }
        return (int) Math.max(0L, limit - used);
    }

    private boolean isItemBusy(int itemId)
    {
        return heldItemIds.contains(itemId) || offerItemIds().contains(itemId);
    }

    /** Inventaariossa olevat ostetut esineet, joille ei ole vielä myyntitarjousta: tarvitsevat pian slotin. */
    private List<Integer> getPendingSellItemIds()
    {
        Set<Integer> offered = offerItemIds();
        List<Integer> out = new ArrayList<>();
        for (Integer id : heldItemIds)
        {
            if (!offered.contains(id))
            {
                out.add(id);
            }
        }
        return out;
    }

    /** Vapaat slotit miinus myyntiä odottaville esineille varatut. */
    private int getFreeBuySlots()
    {
        return getFreeSlots() - getPendingSellItemIds().size();
    }

    /** Inventaarion määrä esineelle (nootatut mukaan lukien). Client-säie. */
    private long inventoryCount(int itemId)
    {
        if (itemId <= 0 || client == null || !client.isClientThread())
        {
            return 0L;
        }
        ItemContainer inv = client.getItemContainer(InventoryID.INVENTORY);
        if (inv == null)
        {
            return 0L;
        }
        long n = 0L;
        for (Item it : inv.getItems())
        {
            if (it != null && it.getId() > 0 && it.getQuantity() > 0 && normalizeItemId(it.getId()) == itemId)
            {
                n += it.getQuantity();
            }
        }
        return n;
    }

    private long getHeldQuantity(int itemId)
    {
        for (ProfitCalculator.OpenPosition pos : profitCalculator.getOpenPositions())
        {
            if (pos.getItemId() == itemId)
            {
                return pos.getQuantity();
            }
        }
        return 0L;
    }

    /** Päivittää listan ostetuista esineistä, jotka ovat inventaariossa (myös nootattuina). Client-säie. */
    @Subscribe
    public void onMenuOptionClicked(MenuOptionClicked event)
    {
        String opt = event.getMenuOption() != null ? event.getMenuOption().toLowerCase(Locale.ROOT) : "";
        if (opt.contains("enter price"))
        {
            chatPromptMode = "PRICE";
        }
        else if (opt.contains("enter quantity"))
        {
            chatPromptMode = "QUANTITY";
        }
    }

    @Subscribe
    public void onItemContainerChanged(ItemContainerChanged event)
    {
        if (event.getContainerId() == InventoryID.INVENTORY.getId())
        {
            // Myyntitavoitteet lasketaan myös inventaarion esineille (myös muulla työkalulla ostetuille).
            Map<Integer, Long> inv = new HashMap<>();
            countItems(event.getItemContainer(), inv);
            inv.remove(ItemID.COINS);
            inv.remove(995);
            inventoryItemIds = Set.copyOf(inv.keySet());
            return;
        }
        if (event.getContainerId() != InventoryID.BANK.getId())
        {
            return;
        }
        bankCounts.clear();
        countItems(event.getItemContainer(), bankCounts);
        bankSeen = true;
        reconcilePending = true;
    }

    private void countItems(ItemContainer container, Map<Integer, Long> out)
    {
        if (container == null)
        {
            return;
        }
        for (Item item : container.getItems())
        {
            if (item == null || item.getId() <= 0 || item.getQuantity() <= 0)
            {
                continue;
            }
            out.merge(normalizeItemId(item.getId()), (long) item.getQuantity(), Long::sum);
        }
    }

    /**
     * Omistusten automaattinen tarkistus: jos Omistukset-listassa on esinettä enemmän kuin pankissa, inventaariossa,
     * varusteissa ja GE-tarjouksissa yhteensä on, määrä lasketaan todelliseksi (tai rivi poistuu). Vain pienentää,
     * ei koskaan lisää. Toimii vasta kun pankki on avattu tässä istunnossa. Vain client-säie.
     */
    private void reconcileHoldings()
    {
        if (!bankSeen || client == null || !client.isClientThread())
        {
            return;
        }
        Map<Integer, Long> owned = new HashMap<>(bankCounts);
        countItems(client.getItemContainer(InventoryID.INVENTORY), owned);
        countItems(client.getItemContainer(InventoryID.EQUIPMENT), owned);
        GrandExchangeOffer[] offers = client.getGrandExchangeOffers();
        if (offers != null)
        {
            for (GrandExchangeOffer o : offers)
            {
                if (o == null || o.getItemId() <= 0 || o.getState() == GrandExchangeOfferState.EMPTY)
                {
                    continue;
                }
                GrandExchangeOfferState st = o.getState();
                boolean sell = st == GrandExchangeOfferState.SELLING || st == GrandExchangeOfferState.SOLD
                        || st == GrandExchangeOfferState.CANCELLED_SELL;
                // Myynti: myymättä olevat ovat vielä omia. Osto: ostetut ovat omia (tarjouksessa tai noudettavissa).
                long q = sell ? (long) o.getTotalQuantity() - o.getQuantitySold() : (long) o.getQuantitySold();
                if (q > 0L)
                {
                    owned.merge(normalizeItemId(o.getItemId()), q, Long::sum);
                }
            }
        }
        int trimmed = 0;
        for (ProfitCalculator.OpenPosition pos : profitCalculator.getOpenPositions())
        {
            long have = owned.getOrDefault(pos.getItemId(), 0L);
            if (profitCalculator.trimPosition(pos.getItemId(), have))
            {
                trimmed++;
            }
        }
        if (trimmed > 0)
        {
            ledger.setPositions(profitCalculator.getOpenPositions());
            persistLedger();
            pushStats();
            pushStatus("Holdings checked: removed " + trimmed + " rows (no longer held).");
        }
    }

    /** Esineet, joita ei voi nyt ostaa: estetyt, jo slotissa tai omistuksissa, 4 h ostoraja täynnä. Palvelin jättää ne pois. */
    private Set<Integer> excludedItemIds()
    {
        Set<Integer> out = new HashSet<>(blockedItemIds);
        out.addAll(offerItemIds());
        out.addAll(heldItemIds);
        for (Integer id : ledger.limitItemIds())
        {
            if (id != null && remainingBuyLimit(id) <= 0)
            {
                out.add(id);
            }
        }
        return out;
    }

    /**
     * GE:n tarjousruutu: korostaa määrän tai hinnan "..."-napin, jos arvo poikkeaa FlipForgen arvosta, ja
     * vahvistusnapin, kun molemmat ovat kohdallaan. Lasketaan kerran tickissä (ei joka frame). Client-säie.
     */
    private void updateOfferSetupHighlights()
    {
        Rectangle qtyR = null;
        Rectangle priceR = null;
        Rectangle confirmR = null;
        String status = null;
        Rectangle anchor = null;
        try
        {
            if (!keyValid)
            {
                return;
            }
            Widget setup = client.getWidget(net.runelite.api.gameval.InterfaceID.GeOffers.SETUP);
            Widget confirmW = client.getWidget(net.runelite.api.gameval.InterfaceID.GeOffers.SETUP_CONFIRM);
            boolean setupVisible = setup != null && !setup.isHidden();
            boolean confirmVisible = confirmW != null && !confirmW.isHidden();
            if (!setupVisible && !confirmVisible && !isSettingUpOfferInGe())
            {
                return;
            }
            anchor = setupVisible ? setup.getBounds() : (confirmVisible ? confirmW.getBounds() : null);
            int geId = detectSelectedGeItemId();
            if (geId <= 0)
            {
                status = "FlipForge: choose an item";
                return;
            }
            Integer wantQty = parseIntOrNull(computeValueFor(true));
            Integer wantPrice = parseIntOrNull(computeValueFor(false));
            if (wantQty == null && wantPrice == null)
            {
                status = findCandidateByItemId(geId) == null
                        ? "FlipForge: no suggestion for this item"
                        : "FlipForge: no values (coins / slots / buy limit?)";
                return;
            }
            int curQty = client.getVarbitValue(net.runelite.api.gameval.VarbitID.GE_NEWOFFER_QUANTITY);
            // Hinta-varp on nykyään long-tyyppinen: getVarpValue heittäisi IllegalArgumentExceptionin.
            long curPrice = client.getVarpLongValue(net.runelite.api.gameval.VarPlayerID.GE_NEWOFFER_PRICE);
            boolean qtyOk = wantQty == null || curQty == wantQty;
            boolean priceOk = wantPrice == null || curPrice == wantPrice;
            status = "FlipForge: " + (wantQty != null ? wantQty + " x " : "")
                    + (wantPrice != null ? gp(wantPrice) + " gp" : "?")
                    + (qtyOk && priceOk ? "  OK" : "");
            if (!qtyOk || !priceOk)
            {
                Rectangle[] btn = findSetupDotButtons();
                qtyR = qtyOk ? null : btn[0];
                priceR = priceOk ? null : btn[1];
                if ((!qtyOk && qtyR == null) || (!priceOk && priceR == null))
                {
                    status += "  (button not found)";
                }
            }
            if (qtyOk && priceOk && curQty > 0 && curPrice > 0 && confirmVisible)
            {
                confirmR = confirmW.getBounds();
            }
        }
        finally
        {
            setupQtyHighlight = qtyR;
            setupPriceHighlight = priceR;
            setupConfirmHighlight = confirmR;
            setupStatusText = status;
            setupStatusAnchor = anchor;
        }
    }

    /** Kaikki näkyvät widgetit annetun juuren alla (rekursiivisesti, enintään 8 tasoa). */
    private static void collectWidgets(Widget w, List<Widget> out, int depth)
    {
        if (w == null || w.isHidden() || depth > 8)
        {
            return;
        }
        out.add(w);
        for (Widget[] arr : new Widget[][]{w.getDynamicChildren(), w.getStaticChildren(), w.getNestedChildren()})
        {
            if (arr == null)
            {
                continue;
            }
            for (Widget c : arr)
            {
                collectWidgets(c, out, depth + 1);
            }
        }
    }

    /**
     * Tarjousruudun "..."-napit: [määrä, hinta]. Ensisijaisesti toiminnon nimen mukaan ("Enter quantity" / "Enter price"),
     * muuten "..."-tekstiset napit vasemmalta oikealle.
     */
    private Rectangle[] findSetupDotButtons()
    {
        Widget root = client.getWidget(net.runelite.api.gameval.InterfaceID.GeOffers.UNIVERSE);
        List<Widget> all = new ArrayList<>();
        collectWidgets(root, all, 0);
        Rectangle qty = null;
        Rectangle price = null;
        List<Widget> dots = new ArrayList<>();
        for (Widget c : all)
        {
            String[] actions = c.getActions();
            if (actions != null)
            {
                for (String a : actions)
                {
                    String l = a != null ? a.toLowerCase(Locale.ROOT) : "";
                    if (qty == null && l.contains("enter quantity"))
                    {
                        qty = c.getBounds();
                    }
                    else if (price == null && l.contains("enter price"))
                    {
                        price = c.getBounds();
                    }
                }
            }
            String t = c.getText();
            if (t != null && t.trim().equals("...") && c.getBounds() != null && c.getBounds().width > 0)
            {
                dots.add(c);
            }
        }
        if ((qty == null || price == null) && dots.size() >= 2)
        {
            dots.sort((x, y) -> Integer.compare(x.getBounds().x, y.getBounds().x));
            if (qty == null)
            {
                qty = dots.get(0).getBounds();
            }
            if (price == null)
            {
                price = dots.get(dots.size() - 1).getBounds();
            }
        }
        return new Rectangle[]{qty, price};
    }

    /** Lyhyt virhekuvaus tilariville: luokka, viesti ja ensimmäinen pluginin oma rivi (vianetsintää varten). */
    private static String describeError(Throwable ex)
    {
        StringBuilder sb = new StringBuilder(ex.getClass().getSimpleName());
        if (ex.getMessage() != null)
        {
            String m = ex.getMessage();
            sb.append(": ").append(m.length() > 40 ? m.substring(0, 40) : m);
        }
        StackTraceElement[] st = ex.getStackTrace();
        if (st.length > 0)
        {
            sb.append(" @").append(st[0].getMethodName()).append(':').append(st[0].getLineNumber());
        }
        for (StackTraceElement e : st)
        {
            if (e.getClassName().startsWith("com.fliphelper"))
            {
                sb.append(" < ").append(e.getMethodName()).append(':').append(e.getLineNumber());
                break;
            }
        }
        return sb.toString();
    }

    private static Integer parseIntOrNull(String s)
    {
        if (s == null)
        {
            return null;
        }
        try
        {
            return Integer.parseInt(s.trim());
        }
        catch (NumberFormatException e)
        {
            return null;
        }
    }

    private void drawOfferSetupHighlights(Graphics2D graphics)
    {
        // E-vihje näkyy jo chat-ruudussa, joten ylälaitaan vain tilarivi (ei kun hinta/määrä-kehote on auki).
        String st = inputHint != null ? null : setupStatusText;
        Rectangle an = setupStatusAnchor;
        if (st != null && an != null && an.width > 0)
        {
            graphics.setFont(FontManager.getRunescapeSmallFont());
            FontMetrics fm = graphics.getFontMetrics();
            int w = fm.stringWidth(st);
            int x = an.x + an.width - w - 8;
            int y = an.y + fm.getAscent() + 4;
            graphics.setColor(new Color(0, 0, 0, 180));
            graphics.fillRoundRect(x - 4, y - fm.getAscent() - 1, w + 8, fm.getHeight() + 2, 6, 6);
            graphics.setColor(st.endsWith("OK") ? new Color(90, 230, 90) : new Color(255, 220, 90));
            graphics.drawString(st, x, y);
        }
        Rectangle q = setupQtyHighlight;
        Rectangle p = setupPriceHighlight;
        Rectangle c = setupConfirmHighlight;
        graphics.setStroke(new BasicStroke(2.0f));
        for (Rectangle r : new Rectangle[]{q, p})
        {
            if (r != null && r.width > 0)
            {
                graphics.setColor(new Color(255, 200, 40, 70));
                graphics.fillRect(r.x, r.y, r.width, r.height);
                graphics.setColor(new Color(255, 200, 40, 230));
                graphics.drawRect(r.x - 1, r.y - 1, r.width + 2, r.height + 2);
                drawSetupLabel(graphics, r, "Click + [E]");
            }
        }
        if (c != null && c.width > 0)
        {
            graphics.setColor(new Color(60, 255, 100, 60));
            graphics.fillRect(c.x, c.y, c.width, c.height);
            graphics.setColor(new Color(60, 255, 100, 230));
            graphics.setStroke(new BasicStroke(3.0f));
            graphics.drawRect(c.x - 2, c.y - 2, c.width + 4, c.height + 4);
        }
    }

    private static void drawSetupLabel(Graphics2D graphics, Rectangle r, String text)
    {
        graphics.setFont(FontManager.getRunescapeSmallFont());
        FontMetrics fm = graphics.getFontMetrics();
        int w = fm.stringWidth(text);
        int x = r.x + (r.width - w) / 2;
        int y = r.y - 4;
        graphics.setColor(new Color(0, 0, 0, 170));
        graphics.fillRoundRect(x - 3, y - fm.getAscent(), w + 6, fm.getHeight(), 5, 5);
        graphics.setColor(new Color(255, 220, 90));
        graphics.drawString(text, x, y);
    }

    private void refreshHoldings()
    {
        if (client == null || !client.isClientThread())
        {
            return;
        }
        ItemContainer inv = client.getItemContainer(InventoryID.INVENTORY);
        Set<Integer> inInventory = new HashSet<>();
        if (inv != null)
        {
            for (Item item : inv.getItems())
            {
                if (item == null || item.getId() <= 0)
                {
                    continue;
                }
                int id = item.getId();
                ItemComposition comp = client.getItemDefinition(id);
                if (comp != null && comp.getNote() != -1)
                {
                    id = comp.getLinkedNoteId();
                }
                inInventory.add(id);
            }
        }
        Set<Integer> held = new HashSet<>();
        for (ProfitCalculator.OpenPosition pos : profitCalculator.getOpenPositions())
        {
            if (inInventory.contains(pos.getItemId()))
            {
                held.add(pos.getItemId());
            }
        }
        heldItemIds = Set.copyOf(held);
    }

    private String buildSellHint()
    {
        if (!keyValid)
        {
            return null;
        }
        ProfitCalculator.OpenPosition best = null;
        Set<Integer> offered = offerItemIds();
        for (ProfitCalculator.OpenPosition pos : profitCalculator.getOpenPositions())
        {
            if (heldItemIds.contains(pos.getItemId()) && !offered.contains(pos.getItemId())
                    && (best == null || pos.getTotalCost() > best.getTotalCost()))
            {
                best = pos;
            }
        }
        if (best == null)
        {
            return null;
        }
        int price = resolveBestSellPrice(best.getItemId(), null, null);
        ItemMarketData m = latestMarketData.get(best.getItemId());
        String name = (m != null && m.getName() != null) ? m.getName() : "Item #" + best.getItemId();
        return price > 0
                ? String.format(Locale.US, "Sell now: %,d × %s @ %,d gp", best.getQuantity(), name, price)
                : String.format(Locale.US, "Sell now: %,d × %s", best.getQuantity(), name);
    }

    private void pushNotice(String text)
    {
        FlippingPanel p = panel;
        if (p == null || java.util.Objects.equals(text, lastNotice))
        {
            return;
        }
        lastNotice = text;
        SwingUtilities.invokeLater(() -> p.setNotice(text));
    }

    private void pushSellHint(String text)
    {
        FlippingPanel p = panel;
        if (p == null || java.util.Objects.equals(text, lastSellHint))
        {
            return;
        }
        lastSellHint = text;
        SwingUtilities.invokeLater(() -> p.setSellHint(text));
    }

    private int getAffordableQuantity(FlipCandidate candidate)
    {
        if (candidate == null)
        {
            return 0;
        }
        long availableGold = getAvailableGold();
        long unitBuyPrice = candidate.getRecommendedBuyPrice();
        if (availableGold <= 0L || unitBuyPrice <= 0L || availableGold < unitBuyPrice)
        {
            return 0;
        }

        // Jaetaan kolikot vapaiden ostoslottien kesken, jotta kaikki slotit tulevat käyttöön.
        // Kallis esine (yli slotin osuuden) saa silti vähintään yhden kappaleen, jos siihen on varaa.
        long share = availableGold / Math.max(1, getFreeBuySlots());
        long maxByGoldLong = Math.max(1L, share / unitBuyPrice);

        int desired = Math.max(1, candidate.getQuantityToFlip());
        int remainingLimit = cachedRemainingLimit;
        if (remainingLimit > 0)
        {
            desired = Math.min(desired, remainingLimit);
        }
        desired = Math.min(desired, remainingBuyLimit(candidate.getItemId()));
        if (desired <= 0)
        {
            return 0;
        }

        int maxByGold = (int) Math.min(Integer.MAX_VALUE, maxByGoldLong);
        return Math.max(0, Math.min(desired, maxByGold));
    }

    private void ensureAffordableActiveCandidate()
    {
        if (client == null || !client.isClientThread() || sellingOffer || isSettingUpOfferInGe())
        {
            return;
        }

        if (paused)
        {
            this.activeCandidate = null;
            pushSuggestion(List.of());
            pushStatus("Paused");
            tickStatusActive = true;
            return;
        }

        long invCoins = getInventoryCoins();
        long availableGold = getAvailableGold();
        if (invCoins <= 0L || availableGold <= 0L)
        {
            this.activeCandidate = null;
            pushSuggestion(List.of());
            pushStatus("No coins (" + invCoins + " gp)");
            tickStatusActive = true;
            return;
        }
        if (getFreeBuySlots() <= 0)
        {
            this.activeCandidate = null;
            pushSuggestion(List.of());
            pushStatus(getFreeSlots() <= 0 ? "All GE slots in use" : "Slot reserved for selling");
            tickStatusActive = true;
            return;
        }

        List<FlipCandidate> usable = filterUsableCandidates(this.latestCandidates, availableGold);
        if (usable.isEmpty())
        {
            this.activeCandidate = null;
            pushSuggestion(usable);
            pushStatus("No suitable suggestion (" + availableGold + " gp)");
            tickStatusActive = true;
            return;
        }

        if (tickStatusActive)
        {
            tickStatusActive = false;
            pushStatus("");
        }
        applySelection(usable);
    }

    private FlipCandidate findCandidateByItemId(int itemId)
    {
        List<FlipCandidate> all = this.latestCandidates;
        if (all == null)
        {
            return null;
        }
        for (FlipCandidate c : all)
        {
            if (c.getItemId() == itemId)
            {
                return c;
            }
        }
        return null;
    }

    public List<FlipCandidate> getAdditionalBuySuggestions(int maxCount)
    {
        long availableGold = getAvailableGold();
        List<FlipCandidate> usable = filterUsableCandidates(this.latestCandidates, availableGold);
        if (usable.isEmpty() || maxCount <= 0)
        {
            return List.of();
        }
        List<FlipCandidate> suggestions = new ArrayList<>();
        for (FlipCandidate c : usable)
        {
            if (activeCandidate != null && c.getItemId() == activeCandidate.getItemId())
            {
                continue;
            }
            suggestions.add(c);
            if (suggestions.size() >= maxCount)
            {
                break;
            }
        }
        return suggestions;
    }

    private void detectOfferSideFromGe()
    {
        if (client == null || !client.isClientThread())
        {
            return;
        }
        for (Widget w : getAllVisibleGeWidgets())
        {
            String txt = w.getText();
            if (txt == null || txt.isBlank())
            {
                continue;
            }
            String lower = txt.toLowerCase(Locale.ROOT).trim();
            if (lower.startsWith("buy offer"))
            {
                sellingOffer = false;
                return;
            }
            if (lower.startsWith("sell offer"))
            {
                sellingOffer = true;
                return;
            }
        }
    }

    private boolean isSellingContext(FlipCandidate candidate)
    {
        detectOfferSideFromGe();
        if (isSettingUpOfferInGe())
        {
            // GE:n oma "Buy offer"/"Sell offer" ratkaisee puolen; aiempi osto ei tee ostonäkymästä myyntiä.
            return sellingOffer;
        }
        if (candidate != null && boughtItemCosts.containsKey(candidate.getItemId()))
        {
            return true;
        }
        return false;
    }

    /** Omistetun esineen keskiostohinta (säilyy kirjanpidossa uudelleenkirjautumisen yli); 0 = ei tiedossa. */
    private long costOf(int itemId)
    {
        long cost = profitCalculator.getAverageBuyPrice(itemId);
        if (cost <= 0L)
        {
            Long c = boughtItemCosts.get(itemId);
            cost = c != null ? c : 0L;
        }
        return cost;
    }

    /**
     * Pienin myyntihinta, jolla omistettu esine ei tuota tappiota, jos 3 h historian mukaan hinta käy sen yläpuolella
     * säännöllisesti (75 % kvantiili). 0 = ei tiedossa tai hinta ei ole käynyt siellä (tappiomyynti sallittu).
     */
    private long noPanicFloor(int itemId)
    {
        Integer recovery = historyRecoveryHigh.get(itemId);
        long cost = costOf(itemId);
        if (recovery == null || recovery <= 0 || cost <= 0L)
        {
            return 0L;
        }
        long breakEven = cost + ProfitCalculator.calculateTaxPerItem(cost);
        for (int i = 0; i < 10 && computeNetSellProceeds(breakEven) < cost; i++)
        {
            breakEven++;
        }
        return recovery >= breakEven ? breakEven : 0L;
    }

    private long computeNetSellProceeds(long sellPrice)
    {
        long tax = ProfitCalculator.calculateTaxPerItem(sellPrice); // hardcore-hinnoilla 0
        return Math.max(0L, sellPrice - tax);
    }

    /** Sallittu poikkeama gp:nä: vähintään 2 gp, jotta halvoilla esineillä (~100 gp) 2 % ei tarkoita yhtä tickiä. */
    private static long priceTolerance(long referencePrice)
    {
        return Math.max(2L, Math.round(referencePrice * PRICE_DRIFT_THRESHOLD));
    }

    private static double computeMid(ItemMarketData market)
    {
        if (market == null || market.getBuyPrice() <= 0L || market.getSellPrice() <= 0L)
        {
            return 0.0;
        }
        return (market.getBuyPrice() + market.getSellPrice()) / 2.0;
    }

    /**
     * Uusi hinta, jolla tarjouksen voi muokata (peruuta ja aseta uudelleen) markkinan mukaan: osto wikin low + 1,
     * myynti high - 1. Palauttaa 0, jos uudella hinnalla ei jäisi voittoa (silloin kannattaa vain peruuttaa).
     */
    private long suggestedModifyPrice(TrackedOffer offer, ItemMarketData market)
    {
        if (offer == null || market == null)
        {
            return 0L;
        }
        if (offer.selling)
        {
            long target = market.getBuyPrice() - 1L;
            if (target <= 0L)
            {
                return 0L;
            }
            long cost = costOf(offer.itemId);
            if (cost > 0L && computeNetSellProceeds(target) <= cost)
            {
                return 0L;
            }
            return target == offer.price ? 0L : target;
        }
        long target = market.getSellPrice() + 1L;
        long sellRef = market.getBuyPrice() - 1L;
        if (market.getSellPrice() <= 0L || sellRef <= target || computeNetSellProceeds(sellRef) <= target)
        {
            return 0L;
        }
        return target == offer.price ? 0L : target;
    }

    private double computePlacedGapPct(int itemId, long price)
    {
        Map<Integer, ItemMarketData> marketMap = this.latestMarketData;
        ItemMarketData market = marketMap != null ? marketMap.get(itemId) : null;
        if (market == null || market.getSellPrice() <= 0L)
        {
            return -1.0;
        }
        return Math.max(0.0, (market.getSellPrice() - price) / (double) market.getSellPrice());
    }

    /**
     * Copilotin tapainen muokkausehdotus: tarjous on jäänyt markkinasta jälkeen (osto alle low + 1, myynti yli
     * high - 1) eikä ole täyttynyt "Kuinka usein säädät tarjouksia" -aikaan. Voitollinen muokkaus ehdotetaan
     * säätövälin jälkeen; tappiollinen myynti vasta pidemmän odotuksen jälkeen. Osto, joka ei uudella hinnalla
     * enää kannata, jätetään peruutussuositukselle (null).
     */
    private ModifyAction computeModifyAction(int slot, TrackedOffer offer, ItemMarketData market, long now)
    {
        long ref = offer.selling ? market.getBuyPrice() : market.getSellPrice();
        if (ref <= 0L || offer.placedMillis <= 0L)
        {
            return null;
        }
        boolean dipOffer = !offer.selling && offer.placedGapPct >= DIP_OFFER_MIN_GAP;
        if (dipOffer)
        {
            return null; // notkahdustarjous odottaa tarkoituksella markkinan alla
        }
        long target = offer.selling ? ref - 1L : ref + 1L;
        long behindBy = offer.selling ? offer.price - target : target - offer.price;
        long step = Math.max(1L, Math.round(ref * MODIFY_MIN_STEP));
        if (target <= 0L || behindBy < step)
        {
            offer.behindSinceMs = 0L;
            return null;
        }
        if (offer.behindSinceMs == 0L)
        {
            offer.behindSinceMs = now;
        }
        long adjustMs = Math.max(5, horizonMinutes) * 60_000L;
        long sinceActivity = now - Math.max(offer.placedMillis, offer.lastFillMillis);
        long behindMs = now - offer.behindSinceMs;
        long confirmMs = Math.min(adjustMs, adverseConfirmMs(market.getVolume1h()));
        if (sinceActivity < adjustMs || behindMs < confirmMs)
        {
            return null;
        }
        int remaining = Math.max(0, offer.totalQuantity - offer.lastQuantitySold);
        if (remaining <= 0)
        {
            return null;
        }
        long loss = 0L;
        if (offer.selling)
        {
            long cost = costOf(offer.itemId);
            long net = computeNetSellProceeds(target);
            if (cost > 0L && net <= cost)
            {
                if (noPanicFloor(offer.itemId) > 0L)
                {
                    return null; // hinta käy 3 h aikana säännöllisesti omaan hintaan: odotetaan, ei tappiomyyntiä
                }
                long lossWait = Math.max(LOSS_WAIT_ADJUST_MULT * adjustMs, LOSS_MIN_WAIT_MS);
                if (sinceActivity < lossWait || behindMs < lossWait / 2L)
                {
                    return null;
                }
                loss = (cost - net) * remaining;
            }
        }
        else
        {
            long sellRef = market.getBuyPrice() - 1L;
            if (sellRef <= target || computeNetSellProceeds(sellRef) <= target)
            {
                return null; // osto ei enää kannata: peruutussuositus hoitaa
            }
        }
        return new ModifyAction(slot, offer.itemId, offer.selling, offer.price, target, remaining, loss, market.getName());
    }

    private static String gp(long v)
    {
        return String.format(Locale.ROOT, "%,d", v).replace(',', ' ');
    }

    private static String describeModify(ModifyAction m)
    {
        String head = m.loss > 0L ? "Sell at a loss" : (m.selling ? "Modify sell" : "Modify buy");
        return head + ": " + gp(m.remaining) + " x " + m.name + " " + gp(m.oldPrice) + " -> " + gp(m.newPrice) + " gp"
                + (m.loss > 0L ? " (loss " + gp(m.loss) + " gp)" : "") + " - slot " + (m.slot + 1);
    }

    /** Muokkausehdotus tälle esineelle ja puolelle, jos sellainen on. */
    private ModifyAction findModify(int itemId, boolean selling)
    {
        for (ModifyAction m : modifyActions)
        {
            if (m.itemId == itemId && m.selling == selling)
            {
                return m;
            }
        }
        return null;
    }

    /** Ylin muokkausehdotus paneelin ehdotuskorttiin (tai pois). */
    private void pushModify()
    {
        FlippingPanel p = panel;
        if (p == null)
        {
            return;
        }
        List<ModifyAction> list = modifyActions;
        ModifyAction m = list.isEmpty() ? null : list.get(0);
        String key = m == null ? "none" : m.slot + "|" + m.newPrice + "|" + m.remaining + "|" + m.loss + "|" + list.size();
        if (key.equals(lastModifyKey))
        {
            return;
        }
        lastModifyKey = key;
        if (m == null)
        {
            SwingUtilities.invokeLater(() -> p.setModifyAction(null, null, null));
            return;
        }
        String title = (m.loss > 0L ? "Sell at a loss " : (m.selling ? "Modify sell " : "Modify buy "))
                + gp(m.remaining) + " × " + m.name;
        String price = gp(m.oldPrice) + " → " + gp(m.newPrice) + " gp (slot " + (m.slot + 1) + ")";
        String detail = m.loss > 0L
                ? "Not filled for a long time: loss " + gp(m.loss) + " gp"
                : (m.selling ? "Market dropped below your price" : "Market rose above your price")
                + (list.size() > 1 ? " · modifications " + list.size() : "");
        SwingUtilities.invokeLater(() -> p.setModifyAction(title, price, detail));
    }

    private boolean isOfferUnprofitableOrStale(TrackedOffer offer, ItemMarketData market)
    {
        if (offer == null || offer.price <= 0L)
        {
            return false;
        }

        if (offer.selling)
        {
            long boughtCost = costOf(offer.itemId);
            if (boughtCost > 0L && computeNetSellProceeds(offer.price) <= boughtCost
                    && suggestedModifyPrice(offer, market) > 0L)
            {
                // Tappiollinen hinta, mutta markkinalla olisi voitollinen hinta -> kannattaa muokata.
                // Jos markkina itse on ostohinnan alla, peruutus ei auttaisi: ei huomautusta.
                return true;
            }
            // Myyntitarjous on selvästi markkinahintaa halvempi -> rahaa jää pöydälle.
            if (market != null && market.getBuyPrice() > 0
                    && market.getBuyPrice() - offer.price >= priceTolerance(market.getBuyPrice()))
            {
                return true;
            }
        }
        else if (market != null && market.getSellPrice() > 0)
        {
            long expectedSell = Math.max(market.getBuyPrice(), (long) Math.floor(market.getSellPrice() * 1.02));
            // Odotettu nettotuotto per kpl verottoman myynnin jälkeen. Jos se on miinuksella TAI lähellä nollaa
            // (alle 0,5 % ostohinnasta, vähintään 1 gp), osto ei enää kannata -> kehotetaan peruuttamaan/muokkaamaan.
            long expectedProfitEach = computeNetSellProceeds(expectedSell) - offer.price;
            long nearZero = Math.max(1L, Math.round(offer.price * 0.005));
            if (expectedProfitEach <= nearZero)
            {
                return true;
            }
        }

        return false;
    }

    private void updateSellHighlights()
    {
        sellHighlightIds = (keyValid && config.showHighlights()) ? Set.copyOf(getPendingSellItemIds()) : Set.of();
    }

    /** Overlay (client-säie): kuuluuko tämä inventaarion esine korostaa myytäväksi. */
    boolean shouldHighlightForSale(int itemId)
    {
        Set<Integer> ids = sellHighlightIds;
        return !ids.isEmpty() && ids.contains(normalizeItemId(itemId));
    }

    private void updateCancelRecommendations()
    {
        Map<Integer, ItemMarketData> marketMap = this.latestMarketData;
        if (!keyValid || marketMap == null || marketMap.isEmpty() || trackedOffers.isEmpty())
        {
            cancelRecommendedSlots = Set.of();
            cancelRecommendation = null;
            sellHighlightIds = Set.of();
            modifyActions = List.of();
            return;
        }

        Set<Integer> slots = new LinkedHashSet<>();
        List<String> reasons = new ArrayList<>();
        List<ModifyAction> modifies = new ArrayList<>();

        for (Map.Entry<Integer, TrackedOffer> entry : trackedOffers.entrySet())
        {
            int slot = entry.getKey();
            TrackedOffer offer = entry.getValue();
            if (offer == null || offer.itemId <= 0 || offer.price <= 0L)
            {
                continue;
            }
            if (offer.lastQuantitySold >= offer.totalQuantity)
            {
                continue;
            }

            ItemMarketData market = marketMap.get(offer.itemId);
            if (market == null)
            {
                continue;
            }

            long referencePrice = offer.selling ? market.getBuyPrice() : market.getSellPrice();
            if (referencePrice <= 0L)
            {
                continue;
            }

            ModifyAction mod = computeModifyAction(slot, offer, market, System.currentTimeMillis());
            if (mod != null)
            {
                slots.add(slot);
                modifies.add(mod);
                reasons.add(describeModify(mod));
                continue;
            }

            // Vain suunta, jossa tarjous ei enää täyty: osto jää markkinan "low"-hinnan alle,
            // myynti jää "high"-hinnan yläpuolelle. Tarjous markkinahintaa parempaan suuntaan täyttyy ja on ok.
            long gap = offer.selling ? offer.price - referencePrice : referencePrice - offer.price;
            long tolerance = priceTolerance(referencePrice);
            // Asetuksen raja (%): kuinka kaukana markkinan väärällä puolella tarjous saa olla, ennen kuin kehotetaan
            // tarkistamaan (tarjous ei täyty asetetulla hinnalla). 0 = vain pieni sietoraja.
            double userPct = config.maxMovePct();
            long cancelTolerance = userPct > 0.0
                    ? Math.max(tolerance, Math.round(referencePrice * userPct / 100.0))
                    : tolerance;
            boolean outOfMarket = gap >= cancelTolerance;
            if (offer.selling && outOfMarket)
            {
                // Myynti markkinan yläpuolella on tarkoituksella (historiasta laskettu tavoite): sallitaan se
                // eikä peruuteta ennen kuin "Kuinka usein säädät tarjouksia" -aika on kulunut.
                Integer histTarget = historySellTargets.get(offer.itemId);
                long allowed = Math.max(referencePrice, histTarget != null ? histTarget : 0L);
                allowed = Math.min(allowed, (long) Math.floor(referencePrice * (1.0 + SELL_HISTORY_MAX_PREMIUM)));
                allowed = Math.max(allowed, noPanicFloor(offer.itemId)); // odotetaan omaan hintaan (ei paniikkimyyntiä)
                long ageMs = System.currentTimeMillis() - offer.placedMillis;
                long graceMs = Math.max(10, horizonMinutes) * 60_000L;
                outOfMarket = offer.price > allowed + cancelTolerance && ageMs >= graceMs;
            }
            boolean dipOffer = !offer.selling && offer.placedGapPct >= DIP_OFFER_MIN_GAP;
            if (dipOffer)
            {
                // Notkahdustarjous on tarkoituksella markkinaa alempana ja odottaa notkahdusta: ei peruuteta
                // ennen kuin "Kuinka usein säädät tarjouksia" -aika on kulunut, ja silloinkin vain jos ero on
                // kasvanut asetushetken syvyydestä.
                long ageMs = System.currentTimeMillis() - offer.placedMillis;
                long graceMs = Math.max(10, horizonMinutes) * 60_000L;
                double accepted = offer.placedGapPct > 0.0 ? offer.placedGapPct : 0.08;
                outOfMarket = ageMs >= graceMs && gap >= Math.round(referencePrice * accepted) + tolerance;
            }
            boolean unprofitable = isOfferUnprofitableOrStale(offer, market);

            // Ei yhtään kauppaa liian pitkään (osto tai myynti): kehotetaan peruuttamaan/muokkaamaan. Raja riippuu
            // volyymista (10-30 min). Notkahdustarjous odottaa tarkoituksella, joten sille raja on vähintään
            // "Kuinka usein säädät tarjouksia" -aika.
            long staleLimitMs = staleUnfilledMs(market.getVolume1h());
            if (dipOffer)
            {
                staleLimitMs = Math.max(staleLimitMs, Math.max(10, horizonMinutes) * 60_000L);
            }
            long unfilledAgeMs = System.currentTimeMillis() - offer.placedMillis;
            boolean staleUnfilled = offer.placedMillis > 0L && offer.lastQuantitySold <= 0
                    && unfilledAgeMs >= staleLimitMs;

            // Vahvistus: yksittäinen kauppa ei riitä. Markkinan on pysyttävä tarjouksen väärällä puolella yhtäjaksoisesti,
            // jotta kehotus tulee (esim. useampi kauppa uudella hinnalla, ei vain ensimmäinen).
            long nowMs = System.currentTimeMillis();
            if (outOfMarket || unprofitable)
            {
                if (offer.adverseSinceMs == 0L)
                {
                    offer.adverseSinceMs = nowMs;
                }
                if (nowMs - offer.adverseSinceMs < adverseConfirmMs(market.getVolume1h()))
                {
                    outOfMarket = false;
                    unprofitable = false;
                }
            }
            else
            {
                offer.adverseSinceMs = 0L;
            }

            if (staleUnfilled && !(outOfMarket || unprofitable))
            {
                // Ei kauppoja, mutta hinta on yhä markkinahinnassa: odotetaan (ei peruutusta). Ehdotetaan vain
                // muokkausta, jos markkinahinta on oikeasti muuttunut.
                long newPriceStale = suggestedModifyPrice(offer, market);
                long minStep = Math.max(1L, Math.round(referencePrice * MODIFY_MIN_STEP));
                if (newPriceStale > 0L && Math.abs(newPriceStale - offer.price) >= minStep)
                {
                    slots.add(slot);
                    reasons.add("No trades for " + (unfilledAgeMs / 60_000L) + " min"
                            + String.format(Locale.US, " -> modify to %,d gp", newPriceStale) + " - "
                            + (offer.selling ? "Sell" : "Buy") + " slot " + (slot + 1) + " (" + market.getName() + ")");
                }
                continue;
            }

            if (outOfMarket || unprofitable)
            {
                log.debug("Peruutussuositus slotti {} ({}): hinta {}, viite {}, ero {}, sietoraja {}, kannattamaton {}",
                        slot + 1, market.getName(), offer.price, referencePrice, gap, tolerance, unprofitable);
                slots.add(slot);
                String sideText = offer.selling ? "Sell" : "Buy";
                String actionText = unprofitable ? "Cancel/modify (profit negative or near zero)"
                        : "Modify/cancel (offer won't fill: market " + (offer.selling ? "below" : "above") + " your price)";
                long newPrice = suggestedModifyPrice(offer, market);
                String fix = newPrice > 0L
                        ? String.format(Locale.US, " -> modify to %,d gp", newPrice)
                        : " -> cancel";
                reasons.add(actionText + fix + " - " + sideText + " slot " + (slot + 1) + " (" + market.getName() + ")");
            }
        }

        // Voitolliset muokkaukset ensin, tappiolliset viimeisenä.
        modifies.sort((a, b) -> Boolean.compare(a.loss > 0L, b.loss > 0L));
        modifyActions = List.copyOf(modifies);
        cancelRecommendedSlots = slots.isEmpty() ? Set.of() : Set.copyOf(slots);
        cancelRecommendation = reasons.isEmpty() ? null : String.join(", ", reasons);
    }

    private static String promptKindOf(String txt)
    {
        if (txt == null || txt.isEmpty())
        {
            return null;
        }
        String lower = txt.toLowerCase(Locale.ROOT);
        if (lower.contains("how many"))
        {
            return "QUANTITY";
        }
        if (lower.contains("set a price"))
        {
            return "PRICE";
        }
        return null;
    }

    /** Lukee chat-ruudun kehotteen ("How many do you wish to buy?" / "Set a price for each item:"). Client-säie. */
    private String detectChatPromptKind()
    {
        List<Widget> all = new ArrayList<>();
        for (int childId = 0; childId <= 80; childId++)
        {
            Widget w = client.getWidget(InterfaceID.CHATBOX, childId);
            if (w != null && !w.isHidden())
            {
                collectWidgets(w, all, 0);
            }
        }
        for (Widget w : all)
        {
            String kind = promptKindOf(w.getText());
            if (kind != null)
            {
                return kind;
            }
        }
        return null;
    }

    private void updateActiveInputMode()
    {
        if (client == null || !client.isClientThread())
        {
            return;
        }

        int varcType = client.getVarcIntValue(VarClientInt.INPUT_TYPE);
        if (varcType == INPUT_TYPE_ITEM_SEARCH)
        {
            activeInputMode = "SEARCH";
            return;
        }

        if (!isSettingUpOfferInGe())
        {
            chatPromptMode = null;
            activeInputMode = "NONE";
            return;
        }

        String detected = detectChatPromptKind();
        if (detected != null)
        {
            chatPromptMode = detected;
            activeInputMode = detected;
            return;
        }

        String prompt = chatPromptMode;
        // Klikatun "..."-napin muistama tila kelpaa vain, kun chatin syötekenttä on oikeasti auki.
        if (varcType != 0 && ("QUANTITY".equals(prompt) || "PRICE".equals(prompt)))
        {
            activeInputMode = prompt;
            return;
        }

        Widget chatbox = client.getWidget(InterfaceID.CHATBOX, 0);
        boolean promptVisible = chatbox != null && !chatbox.isHidden();
        activeInputMode = promptVisible ? "ACTIVE_INPUT" : "NONE";
    }

    /** Laskee arvon, jonka E-näppäin tai klikkaus syöttää chat-kenttään (määrä tai hinta). Client-säie. */
    private String computeValueToInsert()
    {
        if ("QUANTITY".equals(activeInputMode))
        {
            return computeValueFor(true);
        }
        return computeValueFor(false);
    }

    /** FlipForgen määrä (quantity = true) tai hinta GE:ssä valitulle esineelle. Client-säie. */
    private String computeValueFor(boolean quantityValue)
    {
        String geItemName = detectSelectedGeItemName();
        FlipCandidate candidate = resolveCandidateForCurrentGe(getTopCandidate());
        boolean selling = isSellingContext(candidate);
        int geId = detectSelectedGeItemId();
        int itemId = geId > 0
                ? geId
                : (candidate != null ? candidate.getItemId() : findItemIdByExactOrLooseName(geItemName));

        ModifyAction modify = findModify(itemId, selling);
        if (modify != null)
        {
            // Muokkaus: määrä pidetään (GE täyttää sen itse), hinta uuteen markkinahintaan.
            return quantityValue ? null : String.valueOf(modify.newPrice);
        }

        if (quantityValue)
        {
            int qty;
            if (selling)
            {
                // Seurattu omistus, mutta enintään inventaariossa oleva määrä (vain sen voi myydä nyt). Jos esinettä
                // ei seurata (esim. ostettu muulla työkalulla), käytetään inventaarion määrää.
                long held = getHeldQuantity(itemId);
                long inv = inventoryCount(itemId);
                long q = held > 0L ? (inv > 0L ? Math.min(held, inv) : held) : inv;
                qty = (int) Math.min(Integer.MAX_VALUE, q);
            }
            else
            {
                if (candidate == null)
                {
                    return null;
                }
                qty = getAffordableQuantity(candidate);
            }
            return qty > 0 ? String.valueOf(qty) : null;
        }

        int price;
        if (selling)
        {
            price = resolveBestSellPrice(itemId, candidate, geItemName);
        }
        else
        {
            if (candidate == null)
            {
                return null;
            }
            price = candidate.getRecommendedBuyPrice();
            long availableGold = getAvailableGold();
            if (availableGold <= 0L || price > availableGold)
            {
                return null;
            }
        }
        return price > 0 ? String.valueOf(price) : null;
    }

    public void injectActiveValueToChatInput()
    {
        if (client == null)
        {
            return;
        }
        clientThread.invokeLater(() -> {
            cachedRemainingLimit = extractGeRemainingLimit();
            String valueToInsert = computeValueToInsert();
            if (valueToInsert == null)
            {
                return;
            }
            client.setVarcStrValue(VarClientStr.INPUT_TEXT, valueToInsert);
            // Ilman rebuild-skriptiä pelin syötekenttä ei päivity näkyviin.
            client.runScript(ScriptID.CHAT_TEXT_INPUT_REBUILD, valueToInsert);
        });
    }

    /** Chat-ruutuun piirrettävä vihjerivi (korvaa vanhan overlay-laatikon). */
    private void refreshInputHint()
    {
        if (!keyValid)
        {
            inputHint = null;
            return;
        }
        String mode = activeInputMode;
        boolean quantity = "QUANTITY".equals(mode);
        if (!quantity && !"PRICE".equals(mode))
        {
            inputHint = null;
            return;
        }
        String value = computeValueToInsert();
        if (value == null)
        {
            inputHint = null;
            return;
        }
        inputHint = quantity
                ? "Press [E] to set FlipForge quantity: " + value
                : "Press [E] to set FlipForge price: " + value + " gp";
    }

    @Subscribe
    public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event)
    {
        GrandExchangeOffer offer = event.getOffer();
        if (offer == null)
        {
            return;
        }

        int slot = event.getSlot();
        int itemId = offer.getItemId();
        GrandExchangeOfferState state = offer.getState();

        if ((state == GrandExchangeOfferState.EMPTY || itemId <= 0) && client.getGameState() != GameState.LOGGED_IN)
        {
            // Kirjautuessa ja maailmaa vaihtaessa peli ilmoittaa ensin kaikki slotit tyhjiksi. Jos ne käsiteltäisiin,
            // jo kirjattu täyttö unohtuisi ja samat ostot laskettaisiin uudelleen (esim. 5 maailmanvaihtoa = 5x määrä).
            return;
        }
        if (state == GrandExchangeOfferState.EMPTY || itemId <= 0)
        {
            trackedOffers.remove(slot);
            ledger.clearSlot(slot);
            persistLedger();
            Set<Integer> updatedCancel = new HashSet<>(cancelRecommendedSlots);
            updatedCancel.remove(slot);
            cancelRecommendedSlots = updatedCancel.isEmpty() ? Set.of() : Set.copyOf(updatedCancel);
            updateCancelRecommendations();
            return;
        }

        boolean isSell = state == GrandExchangeOfferState.SELLING
                || state == GrandExchangeOfferState.SOLD
                || state == GrandExchangeOfferState.CANCELLED_SELL;

        TrackedOffer prev = trackedOffers.computeIfAbsent(slot, k -> new TrackedOffer());
        boolean resumed = false;
        if (prev.placedMillis == 0L)
        {
            // Kirjautumisen jälkeen slotit ilmoitetaan uudestaan: jatka edellisestä tallennetusta täyttömäärästä,
            // jotta samoja kauppoja ei lasketa kahdesti.
            FlipLedger.Slot snap = ledger.getSlot(slot);
            if (snap != null && snap.getItemId() == itemId && snap.isSelling() == isSell
                    && snap.getPrice() == offer.getPrice())
            {
                prev.itemId = itemId;
                prev.lastQuantitySold = snap.getSold();
                resumed = true;
            }
        }
        boolean fresh = prev.placedMillis == 0L || prev.itemId != itemId
                || prev.selling != isSell || prev.price != offer.getPrice();
        int prevSold = prev.itemId == itemId ? prev.lastQuantitySold : 0;
        int currentSold = Math.max(0, offer.getQuantitySold());
        int deltaSold = Math.max(0, currentSold - prevSold);

        prev.itemId = itemId;
        prev.selling = isSell;
        prev.price = offer.getPrice();
        prev.totalQuantity = offer.getTotalQuantity();
        prev.lastQuantitySold = currentSold;
        if (deltaSold > 0)
        {
            prev.lastFillMillis = System.currentTimeMillis();
        }
        if (fresh)
        {
            prev.placedMillis = System.currentTimeMillis();
            prev.adverseSinceMs = 0L;
            prev.behindSinceMs = 0L;
            prev.lastFillMillis = 0L;
            prev.placedGapPct = isSell ? -1.0 : computePlacedGapPct(itemId, offer.getPrice());
            prev.placedMid = computeMid(latestMarketData != null ? latestMarketData.get(itemId) : null);
            prev.placedObserved = !resumed && currentSold == 0
                    && (state == GrandExchangeOfferState.BUYING || state == GrandExchangeOfferState.SELLING);
            prev.outcomeReported = false;
        }
        queueOutcome(prev, state, currentSold);

        if (deltaSold > 0)
        {
            if (isSell)
            {
                long avgBuyBefore = profitCalculator.getAverageBuyPrice(itemId);
                long netFlipProfit = profitCalculator.recordSellAndGetProfit(itemId, deltaSold, offer.getPrice());
                if (avgBuyBefore > 0L)
                {
                    ledger.addEntry(new FlipLedger.Entry(System.currentTimeMillis(), itemId, itemDisplayName(itemId),
                            deltaSold, avgBuyBefore, offer.getPrice(), netFlipProfit));
                }
                lastProfit = netFlipProfit;
                totalProfit += netFlipProfit;
                if (currentSold >= offer.getTotalQuantity())
                {
                    completedFlips++;
                }
            }
            else
            {
                profitCalculator.recordBuy(itemId, deltaSold, offer.getPrice());
                ledger.recordLimitBuy(itemId, deltaSold, System.currentTimeMillis());
                boughtItemCosts.put(itemId, offer.getPrice());
                boughtItemQuantities.put(itemId, (long) currentSold);
                FlipCandidate match = findCandidateByItemId(itemId);
                if (match != null && match.getRecommendedSellPrice() > 0)
                {
                    boughtItemSellPrices.put(itemId, match.getRecommendedSellPrice());
                }
            }
        }

        ledger.setPositions(profitCalculator.getOpenPositions());
        ledger.setSlot(slot, itemId, isSell, offer.getPrice(), currentSold);
        persistLedger();

        updateCancelRecommendations();
    }

    @Subscribe
    public void onNpcSpawned(net.runelite.api.events.NpcSpawned event)
    {
        if (GE_CLERK_IDS.contains(event.getNpc().getId()))
        {
            geClerkNpcs.add(event.getNpc());
        }
    }

    @Subscribe
    public void onNpcDespawned(net.runelite.api.events.NpcDespawned event)
    {
        geClerkNpcs.remove(event.getNpc());
    }

    Set<net.runelite.api.NPC> geClerks()
    {
        return geClerkNpcs;
    }

    /** Korostetaanko GE-virkailijat: GE ei ole auki ja siellä on tehtävää. Client-säie (overlay). */
    boolean shouldHighlightClerks()
    {
        if (geClerkNpcs.isEmpty() || !keyValid || !config.showHighlights())
        {
            return false;
        }
        Widget ge = client.getWidget(net.runelite.api.gameval.InterfaceID.GeOffers.UNIVERSE);
        if (ge != null && !ge.isHidden())
        {
            return false;
        }
        if (!modifyActions.isEmpty() || !sellHighlightIds.isEmpty())
        {
            return true;
        }
        GrandExchangeOffer[] offers = client.getGrandExchangeOffers();
        if (offers != null)
        {
            for (GrandExchangeOffer o : offers)
            {
                if (o != null && (o.getState() == GrandExchangeOfferState.BOUGHT
                        || o.getState() == GrandExchangeOfferState.SOLD))
                {
                    return true; // noudettavaa
                }
            }
        }
        return activeCandidate != null && getFreeBuySlots() > 0 && !paused;
    }

    /** Tallentaa päättyneen tarjouksen lopputuloksen (anonyymi: esine, puoli, määrä, täytetty, kesto). */
    private void queueOutcome(TrackedOffer o, GrandExchangeOfferState state, int filled)
    {
        boolean done = state == GrandExchangeOfferState.BOUGHT || state == GrandExchangeOfferState.SOLD
                || state == GrandExchangeOfferState.CANCELLED_BUY || state == GrandExchangeOfferState.CANCELLED_SELL;
        if (!done || !o.placedObserved || o.outcomeReported || o.totalQuantity <= 0 || !config.enableServer())
        {
            return;
        }
        o.outcomeReported = true;
        JsonObject r = new JsonObject();
        r.addProperty("itemId", o.itemId);
        r.addProperty("sell", o.selling);
        r.addProperty("qty", o.totalQuantity);
        r.addProperty("filled", Math.min(filled, o.totalQuantity));
        r.addProperty("minutes", Math.round((System.currentTimeMillis() - o.placedMillis) / 6_000.0) / 10.0);
        r.addProperty("game", activeGame);
        if (pendingOutcomes.size() < MAX_PENDING_OUTCOMES)
        {
            pendingOutcomes.add(r);
        }
    }

    @Subscribe
    public void onGameTick(GameTick event)
    {
        Player localPlayer = client.getLocalPlayer();
        String currentName = localPlayer != null ? localPlayer.getName() : null;
        if (currentName != null && !currentName.equals(playerName))
        {
            playerName = currentName; // uusi hahmo (kirjautuminen tai tilin vaihto)
        }
        cachedRemainingLimit = extractGeRemainingLimit();
        getInventoryCoins();
        refreshHoldings();
        if (reconcilePending)
        {
            reconcilePending = false;
            reconcileHoldings();
        }
        boolean f2p = !client.getWorldType().contains(WorldType.MEMBERS);
        if (f2p != f2pWorld)
        {
            f2pWorld = f2p;
            latestCandidates = List.of();  // vanhat ehdotukset voivat olla jäsenesineitä
            refreshPricesAsync();
        }
        updateActiveGame();
        try
        {
            updateOfferSetupHighlights();
        }
        catch (RuntimeException ex)
        {
            log.debug("Tarjousruudun korostus epäonnistui", ex);
            setupQtyHighlight = null;
            setupPriceHighlight = null;
            setupConfirmHighlight = null;
            setupStatusText = "FlipForge: error " + describeError(ex);
        }
        detectOfferSideFromGe();
        ensureAffordableActiveCandidate();
        updateCancelRecommendations();
        updateSellHighlights();
        updateActiveInputMode();
        try
        {
            refreshInputHint();
        }
        catch (RuntimeException ex)
        {
            log.debug("E-vihjeen laskenta epäonnistui", ex);
            inputHint = null;
            setupStatusText = "FlipForge: E error " + describeError(ex);
        }
        pushNotice(cancelRecommendation);
        pushModify();
        if (++statsTickCounter % 5 == 0)
        {
            pushStats();
            pushSellHint(buildSellHint());
        }
    }

    @Subscribe
    public void onVarClientIntChanged(VarClientIntChanged event)
    {
        if (event.getIndex() == VarClientInt.INPUT_TYPE)
        {
            updateActiveInputMode();
        }
    }

    @Subscribe
    public void onVarClientStrChanged(VarClientStrChanged event)
    {
        if (event.getIndex() == VarClientStr.INPUT_TEXT && "SEARCH".equals(activeInputMode))
        {
            FlipCandidate top = getTopCandidate();
            if (top == null)
            {
                return;
            }
            String current = client.getVarcStrValue(VarClientStr.INPUT_TEXT);
            String desired = fullSearchName(top);
            searchEmptyTicks = 0;
            searchFellBack = false;
            if (current != null && current.isEmpty() && !desired.isBlank())
            {
                client.setVarcStrValue(VarClientStr.INPUT_TEXT, desired);
            }
        }
    }

    /**
     * GE-haku item-ID:n perusteella: kun hakukentässä on ehdotetun esineen nimi, tuloksiin asetetaan vain se esine
     * (ei esim. "Raw shark" / "Shark lure" haulla "Shark"). Muu hakuteksti toimii normaalisti.
     */
    @Subscribe
    public void onGrandExchangeSearched(GrandExchangeSearched event)
    {
        if (!keyValid || event.isConsumed())
        {
            return;
        }
        FlipCandidate top = getTopCandidate();
        if (top == null || top.getItemId() <= 0)
        {
            return;
        }
        String typed = client.getVarcStrValue(VarClientStr.INPUT_TEXT);
        if (typed == null || typed.isBlank())
        {
            return;
        }
        String t = typed.trim().toLowerCase(Locale.ROOT);
        String full = fullSearchName(top).trim().toLowerCase(Locale.ROOT);
        String plain = cleanSearchName(top).trim().toLowerCase(Locale.ROOT);
        if (!t.equals(full) && !t.equals(plain))
        {
            return;
        }
        int id = normalizeItemId(top.getItemId());
        if (id <= 0 || id > 0xFFFF)
        {
            return;
        }
        client.setGeSearchResultIds(new short[]{(short) id});
        client.setGeSearchResultCount(1);
        client.setGeSearchResultIndex(0);
        event.consume();
    }

    @Subscribe
    public void onChatMessage(ChatMessage event)
    {
        if (event.getType() == ChatMessageType.GAMEMESSAGE && event.getMessage() != null)
        {
            String lower = event.getMessage().toLowerCase(Locale.ROOT);
            if (lower.contains("how many") || lower.contains("enter quantity"))
            {
                chatPromptMode = "QUANTITY";
                updateActiveInputMode();
            }
            else if (lower.contains("set a price") || lower.contains("enter price"))
            {
                chatPromptMode = "PRICE";
                updateActiveInputMode();
            }
        }
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event)
    {
        if (!"flippinghelper".equals(event.getGroup()))
        {
            return;
        }
        if ("priceMarket".equals(event.getKey()))
        {
            clientThread.invokeLater(this::updateActiveGame);
            return;
        }
        if ("enableServer".equals(event.getKey()))
        {
            verifyKeyAsync();
            return;
        }
        if ("filterMode".equals(event.getKey())
                || "budget".equals(event.getKey())
                || "minRoi".equals(event.getKey())
                || "maxResults".equals(event.getKey()))
        {
            refreshPricesAsync();
        }
    }

    @Override
    public void keyPressed(KeyEvent e)
    {
        int keyCode = e.getKeyCode();
        if (keyCode != KeyEvent.VK_E && keyCode != KeyEvent.VK_ENTER)
        {
            return;
        }

        if ("SEARCH".equals(activeInputMode))
        {
            if (keyCode == KeyEvent.VK_ENTER && searchEnterBlocked)
            {
                // Haun ensimmäinen tulos on eri esine kuin ehdotus: ei valita väärää. Klikkaa vihreällä korostettua riviä.
                e.consume();
                pushStatus("The first search result is not the suggested item. Click the row highlighted in green.");
                return;
            }
            FlipCandidate candidate = getTopCandidate();
            if (candidate == null)
            {
                return;
            }
            clientThread.invokeLater(() -> {
                String desired = searchFellBack ? cleanSearchName(candidate) : fullSearchName(candidate);
                if (!desired.isBlank())
                {
                    client.setVarcStrValue(VarClientStr.INPUT_TEXT, desired);
                }
            });
            if (keyCode == KeyEvent.VK_E)
            {
                e.consume();
                suppressTypedUntil = System.currentTimeMillis() + 300L;
            }
            return;
        }

        // E toimii vain kun vihjerivi on näkyvissä (arvo laskettu client-säikeessä joka tick).
        if (keyCode == KeyEvent.VK_E && inputHint != null)
        {
            injectActiveValueToChatInput();
            e.consume();
            suppressTypedUntil = System.currentTimeMillis() + 300L;
        }
    }

    @Override
    public void keyReleased(KeyEvent e)
    {
    }

    @Override
    public void keyTyped(KeyEvent e)
    {
        char c = e.getKeyChar();
        if ((c == 'e' || c == 'E') && System.currentTimeMillis() < suppressTypedUntil)
        {
            e.consume();
        }
    }

    private static int quantileOf(List<Integer> sorted, double q)
    {
        double clamped = Math.max(0.0, Math.min(1.0, q));
        return sorted.get((int) Math.rint(clamped * (sorted.size() - 1)));
    }

    private RemoteClient remoteClient()
    {
        if (remoteClient == null)
        {
            remoteClient = new RemoteClient(okHttpClient);
        }
        return remoteClient;
    }

    /** Tarkistaa avaimen palvelimelta taustasäikeessä, päivittää paneelin tilan ja ajaa haun uudelleen. */
    private void verifyKeyAsync()
    {
        executorService.execute(() -> {
            checkKeyNow();
            refreshPricesAsync();
        });
    }

    /** Yhteystesti palvelimeen (blokkaava) ja tilan päivitys. Vain taustasäikeestä. Palvelimen ollessa
     * tavoittamattomissa käyttö sallitaan (haut kertovat virheen itse); vain palvelimen hylkäys lukitsee. */
    private void checkKeyNow()
    {
        lastKeyCheckMs = System.currentTimeMillis();
        if (!config.enableServer())
        {
            keyValid = false;
            FlippingPanel p = panel;
            if (p != null)
            {
                p.setKeyStatus("To get suggestions, enable: RuneLite settings → FlipForge → Use FlipForge server.", false);
            }
            return;
        }
        RemoteClient.KeyResult result = remoteClient().verify(config.serverUrl(), clientId);
        boolean ok = result.status != RemoteClient.KeyCheck.INVALID;
        String message = result.status == RemoteClient.KeyCheck.UNREACHABLE
                ? "Server not responding, retrying." : result.message;
        keyValid = ok;
        FlippingPanel p = panel;
        if (p != null)
        {
            p.setKeyStatus(message, result.status == RemoteClient.KeyCheck.OK);
        }
    }

    /** Luo asennukselle satunnaisen, anonyymin tunnisteen (ei hahmon nimeä) ja poistaa vanhat avainasetukset. */
    private void ensureClientId()
    {
        String id = configManager.getConfiguration(CONFIG_GROUP, "clientId");
        if (id == null || !id.matches("[0-9a-f]{32}"))
        {
            id = java.util.UUID.randomUUID().toString().replace("-", "");
            configManager.setConfiguration(CONFIG_GROUP, "clientId", id);
        }
        clientId = id;
        // Piilotetut asetukset ovat aina oletusarvoissa (vanhat tallennetut arvot pois).
        for (String k : RESETTABLE_KEYS)
        {
            configManager.unsetConfiguration(CONFIG_GROUP, k);
        }
        for (String old : new String[]{"apiKey", "keyOkUntil", "keyOkHash", "pricingMode"})
        {
            configManager.unsetConfiguration(CONFIG_GROUP, old);
        }
    }

    /** Tyhjentää kaikki ehdotukset ja vihjeet, kun palvelin hylkää yhteyden. */
    private void lockEverything()
    {
        latestCandidates = List.of();
        activeCandidate = null;
        cancelRecommendedSlots = Set.of();
        cancelRecommendation = null;
        sellHighlightIds = Set.of();
        inputHint = null;
        pushSuggestion(List.of());
        pushStatus(config.enableServer() ? "No connection to the FlipForge server."
                : "Server disabled (settings → Use FlipForge server).");
    }

    /** Hakee omistetuille esineille 3 h historian ja laskee myyntitavoitteen. Blokkaava: vain taustasäikeestä. */
    private void updateHistorySellTargets()
    {
        Set<Integer> ids = new java.util.LinkedHashSet<>();
        for (FlipLedger.Position p : ledger.getPositions())
        {
            if (p.getQuantity() > 0L)
            {
                ids.add(p.getItemId());
            }
        }
        ids.addAll(inventoryItemIds);
        int fetched = 0;
        long now = System.currentTimeMillis();
        for (int itemId : ids)
        {
            Long last = historyFetchedAt.get(itemId);
            if (last != null && now - last < CHART_CACHE_MS)
            {
                continue; // palvelin päivittää historian 5 min välein: turha hakea useammin
            }
            if (++fetched > SELL_HISTORY_MAX_ITEMS)
            {
                break;
            }
            historyFetchedAt.put(itemId, now);
            try
            {
                List<PricePoint> pts = remoteClient().fetchSeries(config.serverUrl(), clientId, itemId, activeGame);
                List<Integer> recentHighs = new ArrayList<>();
                for (PricePoint pt : pts.subList(Math.max(0, pts.size() - NO_PANIC_POINTS), pts.size()))
                {
                    if (pt.getAvgHigh() > 0)
                    {
                        recentHighs.add(pt.getAvgHigh());
                    }
                }
                if (recentHighs.size() >= NO_PANIC_MIN_POINTS)
                {
                    java.util.Collections.sort(recentHighs);
                    historyRecoveryHigh.put(itemId, quantileOf(recentHighs, NO_PANIC_QUANTILE));
                }
                else
                {
                    historyRecoveryHigh.remove(itemId);
                }
                ItemMarketData md = latestMarketData.get(itemId);
                if (md != null && md.getVolume1h() < SELL_24H_MAX_VOLUME)
                {
                    List<Integer> day = new ArrayList<>();
                    for (PricePoint pt : pts.subList(Math.max(0, pts.size() - SELL_24H_POINTS), pts.size()))
                    {
                        if (pt.getAvgHigh() > 0)
                        {
                            day.add(pt.getAvgHigh());
                        }
                    }
                    if (day.size() >= 24)
                    {
                        java.util.Collections.sort(day);
                        historySellTargets.put(itemId, quantileOf(day, 0.5));
                        continue;
                    }
                }
                List<PricePoint> win = pts.subList(Math.max(0, pts.size() - SELL_HISTORY_POINTS), pts.size());
                List<Integer> highs = new ArrayList<>();
                for (PricePoint pt : win)
                {
                    if (pt.getAvgHigh() > 0)
                    {
                        highs.add(pt.getAvgHigh());
                    }
                }
                if (highs.size() >= 6)
                {
                    // Viimeisen tunnin korkein: laskevassa markkinassa 3 h huiput eivät enää ole saavutettavissa.
                    int recentMax = 0;
                    for (int i = Math.max(0, highs.size() - SELL_HISTORY_RECENT_POINTS); i < highs.size(); i++)
                    {
                        recentMax = Math.max(recentMax, highs.get(i));
                    }
                    List<Integer> sorted = new ArrayList<>(highs);
                    java.util.Collections.sort(sorted);
                    historySellTargets.put(itemId, Math.min(quantileOf(sorted, SELL_HISTORY_QUANTILE), recentMax));
                }
            }
            catch (java.io.IOException ex)
            {
                log.debug("Myyntihistorian haku epäonnistui (esine {})", itemId, ex);
            }
        }
    }

    public void refreshPricesAsync()
    {
        if (!keyValid)
        {
            lockEverything();
            return;
        }
        pushStatus("Fetching market data...");
        tickStatusActive = false;

        long availableSnapshot = getAvailableGold();
        int horizon = horizonMinutes;
        RiskFilter risk = maxRisk;
        long minProfitSnap = minProfit;

        executorService.execute(() -> {
            try
            {
                if (System.currentTimeMillis() - lastKeyCheckMs > KEY_RECHECK_MS)
                {
                    checkKeyNow(); // yhteyden tarkistus
                    if (!keyValid)
                    {
                        lockEverything();
                        return;
                    }
                }
                Map<Integer, ItemMarketData> marketData = remoteClient().fetchMarket(config.serverUrl(), clientId, activeGame);
                this.latestMarketData = marketData;
                updateHistorySellTargets();
                maybeSyncLedger();
                // Hinnoittelu ja ehdokkaiden valinta tehdään palvelimella.
                JsonObject req = new JsonObject();
                long cfgBudget = config.budget();
                long budget = availableSnapshot > 0L
                        ? (cfgBudget > 0L ? Math.min(cfgBudget, availableSnapshot) : availableSnapshot)
                        : (cfgBudget > 0L ? cfgBudget : 10_000_000L);
                req.addProperty("budget", budget);
                req.addProperty("f2p", f2pWorld);
                req.addProperty("game", activeGame);
                JsonArray exclude = new JsonArray();
                for (Integer id : excludedItemIds())
                {
                    exclude.add(id);
                }
                req.add("exclude", exclude);
                req.addProperty("horizonMinutes", horizon);
                req.addProperty("risk", risk.name());
                req.addProperty("mode", "STAT"); // ainoa hinnoittelutapa (backtestissä paras)
                req.addProperty("minProfit", minProfitSnap);
                req.addProperty("minRoi", config.minRoi());
                req.addProperty("maxResults", config.maxResults());
                req.addProperty("useHistory", config.useHistory());
                req.addProperty("minFillProb", config.minFillPct() / 100.0);
                JsonArray outcomes = new JsonArray();
                JsonObject o;
                while (outcomes.size() < 50 && (o = pendingOutcomes.poll()) != null)
                {
                    outcomes.add(o);
                }
                if (outcomes.size() > 0)
                {
                    req.add("outcomes", outcomes);
                }
                RemoteClient.SuggestResult remote;
                try
                {
                    remote = remoteClient().suggest(config.serverUrl(), clientId, req);
                }
                catch (RemoteClient.ServerException ex)
                {
                    if (ex.code == 400 || ex.code == 401 || ex.code == 403)
                    {
                        keyValid = false;
                        FlippingPanel kp = panel;
                        if (kp != null)
                        {
                            kp.setKeyStatus(ex.serverMessage != null ? ex.serverMessage : "The server refused the connection. Update FlipForge.", false);
                        }
                        lockEverything();
                    }
                    else
                    {
                        pushStatus("Server not responding (" + ex.getMessage() + "), using previous suggestions.");
                    }
                    return;
                }
                catch (java.io.IOException ex)
                {
                    log.debug("Palvelinyhteys epäonnistui", ex);
                    pushStatus("Server not responding, using previous suggestions.");
                    return;
                }
                List<FlipCandidate> rawResults = remote.candidates;
                int analyzedCount = remote.analyzed;
                int historyTried = remote.historyTried;
                int historyOk = remote.historyOk;
                int removedByHistory = remote.removedByHistory;
                this.latestCandidates = rawResults;
                List<FlipCandidate> usableResults = filterUsableCandidates(rawResults, availableSnapshot);
                log.debug("Markkinarivejä: {}, analyysistä: {}, sopivia ({} gp): {}",
                        marketData != null ? marketData.size() : 0,
                        rawResults != null ? rawResults.size() : 0,
                        availableSnapshot,
                        usableResults.size());
                updateCancelRecommendations();
                applySelection(usableResults);
                int pricedCount = remote.priced;
                pushStatus(usableResults.isEmpty()
                        ? String.format(Locale.ROOT,
                                "No suitable suggestion (%d gp). Analyzed %d items%s, priced %d, history filter -%d, free buy slots %d%s",
                                availableSnapshot, analyzedCount,
                                historyTried > 0 ? ", history fetched " + historyOk + "/" + historyTried : "",
                                pricedCount, removedByHistory, getFreeBuySlots(),
                                minProfitSnap > 0L ? ", min profit " + FlippingPanel.formatGp(minProfitSnap) : "")
                                + filterNote(remote)
                        : "Updated (" + usableResults.size() + " suggestions"
                        + (remote.historyItems > 0 && config.useHistory() ? ", history " + remote.historyItems + " items" : "")
                        + ")" + filterNote(remote));
            }
            catch (RemoteClient.ServerException ex)
            {
                if (ex.code == 400 || ex.code == 401 || ex.code == 403)
                {
                    keyValid = false;
                    FlippingPanel kp = panel;
                    if (kp != null)
                    {
                        kp.setKeyStatus(ex.serverMessage != null ? ex.serverMessage : "The server refused the connection. Update FlipForge.", false);
                    }
                    lockEverything();
                }
                else
                {
                    pushStatus("Server not responding (" + ex.getMessage() + "), using previous data.");
                }
            }
            catch (Exception ex)
            {
                log.debug("Flip analysis failed", ex);
                pushStatus("Fetch error: " + ex.getMessage());
            }
        });
    }
}
