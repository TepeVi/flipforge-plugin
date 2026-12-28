package com.flipforge;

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
        description = "Smart Grand Exchange flipping helper - 100% free. Buy/sell suggestions, profit tracking and GE highlights",
        tags = {"ge", "grand exchange", "flipping", "market", "osrs"}
)
public class FlipForgePlugin extends Plugin implements KeyListener
{
    static final String CONFIG_GROUP = "flipforge";
    /** Old config group: values are moved to the new group on startup (users' settings are not reset). */
    private static final String LEGACY_CONFIG_GROUP = "flippinghelper";
    /** Settings reset by the Reset to defaults button (not serverUrl or the install ID). */
    private static final String[] RESETTABLE_KEYS = {"budget", "minRoi", "maxResults", "filterMode",
            "useHistory", "minFillPct", "priceMarket", "showHighlights", "maxMovePct"};
    /** A buy offer placed at least this much (1 %) below the market low price is a "dip offer". */
    private static final double DIP_OFFER_MIN_GAP = 0.01;
    /** The game's "selected GE item" varp (CURRENT_GE_ITEM). */
    private static final int VARP_CURRENT_GE_ITEM = 1151;
    private static final int REFRESH_INTERVAL_SECONDS = 30;
    private static final double PRICE_DRIFT_THRESHOLD = 0.02;
    /**
     * Wait time before a modify/cancel prompt, by trading volume (trades per hour). Interpolated
     * logarithmically between points: busy item 2 min, 100/h 3.5 min, 30/h 12.5 min, 10/h or less 20 min.
     */
    private static final double[] CONFIRM_VOLUMES = {10.0, 30.0, 100.0, 500.0};
    private static final long[] CONFIRM_MS = {20L * 60_000L, 750_000L, 210_000L, 120_000L};

    static long adverseConfirmMs(long volumePerHour)
    {
        return interpolateMs(volumePerHour, CONFIRM_VOLUMES, CONFIRM_MS);
    }

    /**
     * How long an offer may stay completely unfilled (0 trades) before a prompt, by volume:
     * busy item 10 min, 100/h 15 min, 30/h 22 min, 10/h or less (or no data) 30 min.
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
    private FlipForgeConfig config;

    @Inject
    private okhttp3.OkHttpClient okHttpClient;

    private RemoteClient remoteClient;
    /** True when the server connection is enabled and the server has not refused it. */
    private volatile boolean keyValid = false;
    private volatile String playerName = null;
    private volatile long lastKeyCheckMs = 0L;
    private static final long KEY_RECHECK_MS = 10L * 60 * 1000;
    private volatile String clientId = "";

    @Inject
    private FlipSuggestionOverlay overlay;

    @Inject
    private net.runelite.client.ui.overlay.outline.ModelOutlineRenderer modelOutlineRenderer;

    /** Visible GE clerks (NpcSpawned/NpcDespawned), no scene scanning. */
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
    /** Sell target for owned items from recent price history (not just the momentary wiki price). */
    private final Map<Integer, Integer> historySellTargets = new ConcurrentHashMap<>();
    /** 75 % quantile of 3 h high prices: if the price regularly reaches this, selling at a loss is not worth it. */
    private final Map<Integer, Integer> historyRecoveryHigh = new ConcurrentHashMap<>();
    private static final double NO_PANIC_QUANTILE = 0.75;
    private static final int NO_PANIC_POINTS = 36;     // 36 x 5 min = 3 h
    private static final int NO_PANIC_MIN_POINTS = 12; // at least 1 h of data
    private static final int SELL_HISTORY_POINTS = 36; // 36 x 5 min = 3 h
    private static final double SELL_HISTORY_QUANTILE = 0.65;
    private static final double SELL_HISTORY_MAX_PREMIUM = 0.08;
    private static final int SELL_HISTORY_RECENT_POINTS = 12; // 12 x 5 min = 1 h
    private static final int SELL_HISTORY_MAX_ITEMS = 40; // max history fetches per update
    // For quiet items (below this many per hour) the sell target is the 24 h median: in a backtest (main game, 4 h to sell)
    // +2.2 % vs. market, while the 3 h rule gave +0.8 %. For busy items the 3 h rule was better.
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
    /** GE search: if the first result is not the suggested item, Enter is blocked and the right result is highlighted. */
    private volatile boolean searchEnterBlocked = false;
    private volatile int searchTargetId = -1;
    private int searchGuardTicks = 0;
    /** Last seen bank contents (item -> quantity, notes merged). Empty until the bank is opened. */
    private final Map<Integer, Long> bankCounts = new HashMap<>();
    private boolean bankSeen = false;
    /** Holdings check waits until the next tick so the bank and inventory have updated. */
    private boolean reconcilePending = false;
    /** Whether we are on a F2P world (updated every tick). Then the server does not suggest members items. */
    private volatile boolean f2pWorld = false;
    /** Economy sent to the server: "osrs" (main game) or "osrs-hc" (hardcore worlds, no tax). */
    private volatile String activeGame = RemoteClient.GAME_MAIN;
    /** GE offer setup highlights (updated every tick): quantity, price or confirm button. */
    private volatile Rectangle setupQtyHighlight = null;
    private volatile Rectangle setupPriceHighlight = null;
    private volatile Rectangle setupConfirmHighlight = null;
    /** Offer setup status line: what FlipForge sees (shown at the top of the window). */
    private volatile String setupStatusText = null;
    private volatile Rectangle setupStatusAnchor = null;
    /** Inventory items (normalized ids) that should be put up for sale: bought, no sell offer yet. */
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
        /** When the offer was first seen (or its price/side changed). */
        volatile long placedMillis;
        /** Depth of a buy offer below the market low price when placed (0..1), -1 = unknown. */
        volatile double placedGapPct = -1.0;
        /** Market mid price ((high+low)/2) when the offer was placed; 0 = unknown. */
        volatile double placedMid = 0.0;
        /** Since when the offer has been continuously on the wrong side of the market; 0 = not now. */
        volatile long adverseSinceMs = 0L;
        /** Last fill (partial or full); 0 = none yet. */
        volatile long lastFillMillis = 0L;
        /** Since when the offer has been continuously behind the market (for modify suggestions); 0 = not now. */
        volatile long behindSinceMs = 0L;
        /** The offer was placed while the plugin was running (start time known) -> its outcome can be reported. */
        volatile boolean placedObserved = false;
        volatile boolean outcomeReported = false;
    }

    /** Offers that finished (completed or cancelled), sent with the next suggestion request. */
    private final java.util.concurrent.ConcurrentLinkedQueue<JsonObject> pendingOutcomes =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    private static final int MAX_PENDING_OUTCOMES = 100;

    /** Modify suggestion for an active offer (shown as the top suggestion in the panel). */
    static final class ModifyAction
    {
        final int slot;
        final int itemId;
        final boolean selling;
        final long oldPrice;
        final long newPrice;
        final int remaining;
        /** Total loss if sold at the new price below the buy price (0 = no loss). */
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

    // Modify suggestion: the offer is behind the market by at least this much (0.3 %, min 1 gp).
    private static final double MODIFY_MIN_STEP = 0.003;
    // Selling at a loss is suggested more cautiously: at least 3 x the adjust interval and 30 min without fills.
    private static final int LOSS_WAIT_ADJUST_MULT = 3;
    private static final long LOSS_MIN_WAIT_MS = 30L * 60_000L;
    private volatile List<ModifyAction> modifyActions = List.of();
    private volatile String lastModifyKey;

    @Provides
    FlipForgeConfig provideConfig(ConfigManager configManager)
    {
        return configManager.getConfig(FlipForgeConfig.class);
    }

    @Override
    protected void startUp()
    {
        migrateConfigGroup();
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
                clientThread.invokeLater(FlipForgePlugin.this::cycleToNextCandidate);
            }

            @Override
            public void onBlock()
            {
                clientThread.invokeLater(FlipForgePlugin.this::blockActiveCandidate);
            }

            @Override
            public void onResetBlocked()
            {
                blockedItemIds.clear();
                clientThread.invokeLater(FlipForgePlugin.this::reselectCandidate);
            }

            @Override
            public void onPausedChanged(boolean value)
            {
                paused = value;
                clientThread.invokeLater(FlipForgePlugin.this::reselectCandidate);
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
                // All settings to defaults; the install ID and server URL (serverUrl) are kept.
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
                clientThread.invokeLater(FlipForgePlugin.this::updateActiveGame);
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
                clientThread.invokeLater(FlipForgePlugin.this::resetSession);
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
     * Expected profit/loss per offer (after tax). Sell: whole offer at the buy price; buy: if the item
     * is sold at the current market price (wiki high - 1). Null if the buy price or market is unknown.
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
            // Primarily the suggestion's own sell price (the one the suggestion was calculated with); otherwise market high - 1.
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
            // Show profit/loss only when the mouse is over the slot.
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
            return false; // GE 4 h buy limit reached
        }
        long buyPrice = candidate.getRecommendedBuyPrice();
        if (buyPrice <= 0L || buyPrice > availableGold)
        {
            return false;
        }
        if (buyPrice < 50L && candidate.getNetProfitPerItem() < 2)
        {
            return false; // cheap item (below 50 gp): net profit must be at least 2 gp each
        }
        int affordable = getAffordableQuantity(candidate);
        if (affordable <= 0)
        {
            return false;
        }
        long minP = minProfit;
        // Minimum profit is based on the quantity that can actually be bought (coins, slots and buy limit).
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

    /** Status line suffix: how many candidates the server's fill model removed and the capital-based profit floor. */
    /**
     * Selects the economy from the setting and the world. When it changes, old suggestions, charts and sell targets
     * are discarded (different exchange, different prices) and the tax is set (hardcore: no tax). Client thread.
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

    /** Items of the GE search result rows from top to bottom. Client thread only. */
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

    /** Client tick (every 20 ms, checked ~100 ms): blocks Enter if the first search result is the wrong item. */
    @Subscribe
    public void onClientTick(ClientTick event)
    {
        if (!keyValid || !"SEARCH".equals(activeInputMode))
        {
            searchEnterBlocked = false;
            searchTargetId = -1;
            return;
        }
        if (++searchGuardTicks % 5 != 0)
        {
            return;
        }
        FlipCandidate top = getTopCandidate();
        List<Widget> results = searchResultIcons();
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

    /** Overlay (client thread): the suggested item's row in the GE search results, or null. */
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

    /** Full item name with brackets (e.g. "Divine ranging potion(4)", "Dragon bolts (e)"): more exact than the base name. */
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
     * Returns the candidate for the item currently being set up in the GE. If the item is recognized but is not
     * among the candidates, returns null (NEVER another item's price/quantity).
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
            // Look back: if the item has regularly traded higher in recent hours, sell accordingly.
            Integer histTarget = historySellTargets.get(resolvedId);
            if (histTarget != null && current > 0 && histTarget > current)
            {
                current = Math.min(histTarget, (int) Math.floor(current * (1.0 + SELL_HISTORY_MAX_PREMIUM)));
            }
            // No panic selling: if the price has regularly been above the buy price (+ tax) in the last 3 h,
            // sell at least at break-even and wait.
            long floor = noPanicFloor(resolvedId);
            if (floor > current && floor <= Integer.MAX_VALUE)
            {
                current = (int) floor;
            }
            // The sell price saved at buy time is used only if it is not clearly above the current market
            // (otherwise the offer would not fill and the modify suggestion would propose the same price again).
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

    /** Selects the active suggestion: keeps the current one if it is still usable, otherwise the first. */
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

    /** Updates the panel's suggestion card only when something visible has changed. */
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
    private final Map<Integer, Object[]> chartCache = new ConcurrentHashMap<>(); // itemId -> [fetched ms, List<PricePoint>]
    private static final long CHART_CACHE_MS = 5L * 60_000L;

    /** Fetches the suggested item's history from the server (cached) and updates the panel's price chart. */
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
                    return; // the selection has changed meanwhile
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
                log.debug("Price chart fetch failed (item {})", itemId, ex);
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

    /** Flip log file in RuneLite's plugin data folder (the old .runelite/flippinghelper folder is moved there automatically). */
    private net.runelite.client.util.Filepath ledgerPath()
    {
        try
        {
            return getPluginDirectory().joinSegment("ledger.json");
        }
        catch (java.io.IOException | RuntimeException ex)
        {
            log.warn("Could not open the FlipForge data folder, flip log will not be saved", ex);
            return null;
        }
    }

    /** Loads saved positions and buy prices from the previous session. */
    private void loadLedger()
    {
        ledger.load(ledgerPath());
        applyLedgerPositions();
    }

    /** Applies the open positions from the flip log (buy prices etc.). Client thread or startup. */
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

    // ---- flip log sync to the server (tracking across several computers) ----
    private final java.util.concurrent.atomic.AtomicBoolean ledgerSyncing = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile long ledgerRemoteUpdated = 0L;
    private volatile long ledgerPushedLocalUpdated = 0L;
    private volatile long lastLedgerSyncMs = 0L;
    private volatile String ledgerInitialSyncPlayer = null;
    private static final long LEDGER_SYNC_INTERVAL_MS = 5L * 60_000L;

    /**
     * Fetches the server's flip log, merges it with the local one and saves the result to the server. On the first
     * sync (initial) the server's positions are used if they are newer than the local ones.
     * Blocking: background thread only.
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
                log.debug("Flip log sync: server has a newer version, merging next time");
                ledgerRemoteUpdated = 0L;
            }
            else
            {
                log.debug("Flip log sync failed ({})", ex.code);
            }
        }
        catch (java.io.IOException | RuntimeException ex)
        {
            log.debug("Flip log sync failed", ex);
        }
        finally
        {
            ledgerSyncing.set(false);
        }
    }

    /** Called regularly (with the pricing update): the first sync, then when needed. */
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
            // If the item has its own sell offer, calculate with that price (same figure as shown on the slot).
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
        // The game removes coins tied up in buy offers from the inventory immediately, so tied-up coins
        // must not be subtracted again (that doubled the locked amount and reduced the usable coins).
        return Math.max(0L, getInventoryCoins());
    }

    private int getGeSlotCount()
    {
        return Math.max(1, Math.min(f2pWorld ? 3 : 8, geSlots)); // at most 3 GE slots on free-to-play worlds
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
     * Remaining GE 4 h buy limit: the limit minus items bought in this window and the unfilled
     * quantity of open buy offers. Integer.MAX_VALUE if the limit is unknown.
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

    /** Bought items in the inventory with no sell offer yet: they will soon need a slot. */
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

    /** Free slots minus those reserved for items waiting to be sold. */
    private int getFreeBuySlots()
    {
        return getFreeSlots() - getPendingSellItemIds().size();
    }

    /** Inventory quantity of an item (noted included). Client thread. */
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

    /** Updates the list of bought items in the inventory (noted too). Client thread. */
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
            // Sell targets are also calculated for inventory items (including ones bought with another tool).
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
     * Automatic holdings check: if the Holdings list has more of an item than the bank, inventory,
     * equipment and GE offers hold together, the quantity is set to the real amount (or the row is removed). Only
     * decreases, never increases. Works only after the bank has been opened this session. Client thread only.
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
                // Sell: unsold items are still owned. Buy: bought items are owned (in the offer or ready to collect).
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

    /** Items that cannot be bought now: blocked, already in a slot or held, 4 h buy limit reached. The server skips them. */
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
     * GE offer setup: highlights the quantity or price "..." button if the value differs from FlipForge's, and
     * the confirm button when both are right. Calculated once per tick (not every frame). Client thread.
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
            // The price varp is now a long: getVarpValue would throw IllegalArgumentException.
            long curPrice = client.getVarpLongValue(net.runelite.api.gameval.VarPlayerID.GE_NEWOFFER_PRICE);
            boolean marketOnly = !isSellingContext(null) && findCandidateByItemId(geId) == null
                    && findModify(geId, false) == null;
            boolean qtyOk = wantQty == null || curQty == wantQty;
            boolean priceOk = wantPrice == null || curPrice == wantPrice;
            status = "FlipForge: " + (wantQty != null ? wantQty + " x " : "")
                    + (wantPrice != null ? gp(wantPrice) + " gp" : "?")
                    + (marketOnly ? " (market price)" : "")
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

    /** All visible widgets under the given root (recursively, at most 8 levels). */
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
     * The offer setup "..." buttons: [quantity, price]. Primarily by action name ("Enter quantity" / "Enter price"),
     * otherwise the "..." buttons from left to right.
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

    /** Short error description for the status line: class, message and the plugin's first stack frame (for debugging). */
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
            if (e.getClassName().startsWith("com.flipforge"))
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
        // The E hint is already shown in the chatbox, so only the status line at the top (not when the price/quantity prompt is open).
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

        // Split coins between the free buy slots so all slots get used.
        // An expensive item (above the slot's share) still gets at least one, if affordable.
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
            // The GE's own "Buy offer"/"Sell offer" decides the side; an earlier buy does not turn a buy screen into a sell.
            return sellingOffer;
        }
        if (candidate != null && boughtItemCosts.containsKey(candidate.getItemId()))
        {
            return true;
        }
        return false;
    }

    /** Market buy price for any item (wiki low + 1, or low if the spread is tiny); 0 = unknown. */
    private long marketBuyPrice(int itemId)
    {
        Map<Integer, ItemMarketData> m = latestMarketData;
        ItemMarketData md = m != null && itemId > 0 ? m.get(itemId) : null;
        if (md == null || md.getSellPrice() <= 0L)
        {
            return 0L;
        }
        long low = md.getSellPrice();
        long high = md.getBuyPrice();
        long price = high - low >= 3L ? low + 1L : low;
        if (price >= NUDGE_MIN_PRICE && high > price)
        {
            // Expensive items: a small random premium (0.005-0.02 %, stable per install and item for 30 min)
            // gets ahead of the "+1 gp" offers. Never above the market high price.
            long bucket = System.currentTimeMillis() / (30L * 60_000L);
            int h = java.util.Objects.hash(clientId, itemId, bucket);
            double u = (h & 0x7fffffff) / (double) Integer.MAX_VALUE;
            long nudge = (long) (price * (0.00005 + 0.00015 * u));
            price = Math.min(price + nudge, high - 1L);
        }
        return price;
    }

    private static final long NUDGE_MIN_PRICE = 1_000_000L;

    /** Average buy price of an owned item (kept in the flip log across logins); 0 = unknown. */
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
     * Lowest sell price at which an owned item makes no loss, if the 3 h history shows the price regularly above it
     * (75 % quantile). 0 = unknown or the price has not been there (selling at a loss allowed).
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
        long tax = ProfitCalculator.calculateTaxPerItem(sellPrice); // 0 with hardcore prices
        return Math.max(0L, sellPrice - tax);
    }

    /** Allowed deviation in gp: at least 2 gp so that 2 % on cheap items (~100 gp) is not a single tick. */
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
     * New price to modify the offer to (cancel and place again) according to the market: buy at wiki low + 1,
     * sell at high - 1. Returns 0 if the new price would leave no profit (then cancelling is the only option).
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
     * Modify suggestion: the offer has fallen behind the market (buy below low + 1, sell above
     * high - 1) and has not filled within the "How often do you adjust offers" time. A profitable modify is suggested
     * after the adjust interval; selling at a loss only after a longer wait. A buy that is no longer
     * profitable at the new price is left to the cancel suggestion (null).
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
            return null; // a dip offer intentionally waits below the market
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
                    return null; // the price regularly reaches break-even within 3 h: wait, no selling at a loss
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
                return null; // the buy is no longer profitable: handled by the cancel suggestion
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

    /** Modify suggestion for this item and side, if any. */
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

    /** Top modify suggestion to the panel's suggestion card (or clears it). */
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
                // Loss-making price, but the market would allow a profitable price -> worth modifying.
                // If the market itself is below the buy price, cancelling would not help: no notice.
                return true;
            }
            // The sell offer is clearly below the market price -> money left on the table.
            if (market != null && market.getBuyPrice() > 0
                    && market.getBuyPrice() - offer.price >= priceTolerance(market.getBuyPrice()))
            {
                return true;
            }
        }
        else if (market != null && market.getSellPrice() > 0)
        {
            long expectedSell = Math.max(market.getBuyPrice(), (long) Math.floor(market.getSellPrice() * 1.02));
            // Expected net profit per item after tax. If it is negative OR close to zero
            // (below 0.5 % of the buy price, at least 1 gp), the buy is no longer worth it -> suggest cancel/modify.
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

    /** Overlay (client thread): whether this inventory item should be highlighted for sale. */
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

            // Only the direction where the offer no longer fills: buy below the market "low" price,
            // sell above the "high" price. An offer on the better side of the market fills and is fine.
            long gap = offer.selling ? offer.price - referencePrice : referencePrice - offer.price;
            long tolerance = priceTolerance(referencePrice);
            // Setting threshold (%): how far on the wrong side of the market the offer may be before
            // suggesting a check (the offer will not fill at its price). 0 = small tolerance only.
            double userPct = config.maxMovePct();
            long cancelTolerance = userPct > 0.0
                    ? Math.max(tolerance, Math.round(referencePrice * userPct / 100.0))
                    : tolerance;
            boolean outOfMarket = gap >= cancelTolerance;
            if (offer.selling && outOfMarket)
            {
                // Selling above the market is intentional (target from history): allowed, and not
                // cancelled before the "How often do you adjust offers" time has passed.
                Integer histTarget = historySellTargets.get(offer.itemId);
                long allowed = Math.max(referencePrice, histTarget != null ? histTarget : 0L);
                allowed = Math.min(allowed, (long) Math.floor(referencePrice * (1.0 + SELL_HISTORY_MAX_PREMIUM)));
                allowed = Math.max(allowed, noPanicFloor(offer.itemId)); // wait for break-even (no panic selling)
                long ageMs = System.currentTimeMillis() - offer.placedMillis;
                long graceMs = Math.max(10, horizonMinutes) * 60_000L;
                outOfMarket = offer.price > allowed + cancelTolerance && ageMs >= graceMs;
            }
            boolean dipOffer = !offer.selling && offer.placedGapPct >= DIP_OFFER_MIN_GAP;
            if (dipOffer)
            {
                // A dip offer is intentionally below the market and waits for a dip: not cancelled
                // before the "How often do you adjust offers" time has passed, and even then only if the gap has
                // grown from the depth at placement.
                long ageMs = System.currentTimeMillis() - offer.placedMillis;
                long graceMs = Math.max(10, horizonMinutes) * 60_000L;
                double accepted = offer.placedGapPct > 0.0 ? offer.placedGapPct : 0.08;
                outOfMarket = ageMs >= graceMs && gap >= Math.round(referencePrice * accepted) + tolerance;
            }
            boolean unprofitable = isOfferUnprofitableOrStale(offer, market);

            // No trades for too long (buy or sell): suggest cancel/modify. The limit depends on
            // volume (10-30 min). A dip offer waits intentionally, so its limit is at least the
            // "How often do you adjust offers" time.
            long staleLimitMs = staleUnfilledMs(market.getVolume1h());
            if (dipOffer)
            {
                staleLimitMs = Math.max(staleLimitMs, Math.max(10, horizonMinutes) * 60_000L);
            }
            long unfilledAgeMs = System.currentTimeMillis() - offer.placedMillis;
            boolean staleUnfilled = offer.placedMillis > 0L && offer.lastQuantitySold <= 0
                    && unfilledAgeMs >= staleLimitMs;

            // Confirmation: one trade is not enough. The market must stay on the wrong side of the offer continuously
            // before a prompt (e.g. several trades at the new price, not just the first).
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
                // No trades, but the price is still at the market price: wait (no cancel). Only suggest
                // a modify if the market price has actually changed.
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
                log.debug("Modify suggestion slot {} ({}): price {}, reference {}, gap {}, tolerance {}, unprofitable {}",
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

        // Profitable modifications first, loss-making ones last.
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

    /** Reads the chatbox prompt ("How many do you wish to buy?" / "Set a price for each item:"). Client thread. */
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
        // The state remembered from the clicked "..." button is valid only while the chat input is actually open.
        if (varcType != 0 && ("QUANTITY".equals(prompt) || "PRICE".equals(prompt)))
        {
            activeInputMode = prompt;
            return;
        }

        Widget chatbox = client.getWidget(InterfaceID.CHATBOX, 0);
        boolean promptVisible = chatbox != null && !chatbox.isHidden();
        activeInputMode = promptVisible ? "ACTIVE_INPUT" : "NONE";
    }

    /** Calculates the value the E key or a click enters into the chat input (quantity or price). Client thread. */
    private String computeValueToInsert()
    {
        if ("QUANTITY".equals(activeInputMode))
        {
            return computeValueFor(true);
        }
        return computeValueFor(false);
    }

    /** FlipForge's quantity (quantity = true) or price for the item selected in the GE. Client thread. */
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
            // Modify: the quantity is kept (the GE fills it in), price to the new market price.
            return quantityValue ? null : String.valueOf(modify.newPrice);
        }

        if (quantityValue)
        {
            int qty;
            if (selling)
            {
                // Tracked holding, but at most the quantity in the inventory (only that can be sold now). If the item
                // is not tracked (e.g. bought with another tool), the inventory quantity is used.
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
                // Not a FlipForge suggestion: still show the market buy price (wiki low + 1).
                long mp = marketBuyPrice(itemId);
                return mp > 0L && mp <= Integer.MAX_VALUE ? String.valueOf(mp) : null;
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
            // Without the rebuild script the game's input field does not update visibly.
            client.runScript(ScriptID.CHAT_TEXT_INPUT_REBUILD, valueToInsert);
        });
    }

    /** Hint line drawn in the chatbox. */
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
            // When logging in and hopping worlds the game first reports all slots as empty. If they were handled,
            // already recorded fills would be forgotten and the same buys counted again (e.g. 5 hops = 5x quantity).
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
            // After login the slots are reported again: continue from the last saved filled quantity
            // so the same trades are not counted twice.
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

    /** Whether to highlight the GE clerks: the GE is not open and there is something to do. Client thread (overlay). */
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
                    return true; // something to collect
                }
            }
        }
        return activeCandidate != null && getFreeBuySlots() > 0 && !paused;
    }

    /**
     * GE open: the suggested item is shown as the search's "Show last searched" item (a local client value only,
     * not sent to the server). The user selects it by clicking; nothing is typed into the search field.
     */
    private void showSuggestionAsLastSearched()
    {
        if (!keyValid || paused)
        {
            return;
        }
        Widget ge = client.getWidget(net.runelite.api.gameval.InterfaceID.GeOffers.UNIVERSE);
        if (ge == null || ge.isHidden())
        {
            return;
        }
        FlipCandidate top = getTopCandidate();
        int target = top != null ? normalizeItemId(top.getItemId()) : -1;
        if (target > 0 && client.getVarpValue(net.runelite.api.gameval.VarPlayerID.GE_LAST_SEARCHED) != target)
        {
            client.setVarpValue(net.runelite.api.gameval.VarPlayerID.GE_LAST_SEARCHED, target);
        }
    }

    /** Saves the outcome of a finished offer (anonymous: item, side, quantity, filled, duration). */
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
            playerName = currentName; // new character (login or account switch)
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
            latestCandidates = List.of();  // old suggestions may be members items
            refreshPricesAsync();
        }
        updateActiveGame();
        showSuggestionAsLastSearched();
        try
        {
            updateOfferSetupHighlights();
        }
        catch (RuntimeException ex)
        {
            log.debug("Offer setup highlight failed", ex);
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
            log.debug("E hint calculation failed", ex);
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

    /**
     * GE search: with an empty search or one matching the suggestion, the results are set to just the suggested item
     * (RuneLite's GrandExchangeSearched, no automatic typing). Other searches work normally.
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
        // The suggestion is shown as the only result when the search field is empty or the text the user typed matches
        // the suggested item's name. Nothing is typed into the search field.
        String typed = client.getVarcStrValue(VarClientStr.INPUT_TEXT);
        String t = typed == null ? "" : typed.trim().toLowerCase(Locale.ROOT);
        String full = fullSearchName(top).trim().toLowerCase(Locale.ROOT);
        if (!t.isEmpty() && !full.startsWith(t) && !full.contains(" " + t))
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
        if (!CONFIG_GROUP.equals(event.getGroup()))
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
                // The first search result is a different item than the suggestion: do not select the wrong one. Click the row highlighted in green.
                e.consume();
                pushStatus("The first search result is not the suggested item. Click the row highlighted in green.");
                return;
            }
            return; // nothing is typed in the search: the suggestion is shown in the results (onGrandExchangeSearched)
        }

        // E works only when the hint line is visible (value calculated on the client thread every tick).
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

    /** Checks the server connection on a background thread, updates the panel status and refreshes. */
    private void verifyKeyAsync()
    {
        executorService.execute(() -> {
            checkKeyNow();
            refreshPricesAsync();
        });
    }

    /** Connection test to the server (blocking) and status update. Background thread only. If the server is
     * unreachable, use is allowed (requests report their own errors); only a refusal by the server locks. */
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

    /** Moves settings from the old group "flippinghelper" to the group "flipforge" (once). */
    private void migrateConfigGroup()
    {
        String prefix = LEGACY_CONFIG_GROUP + ".";
        for (String full : configManager.getConfigurationKeys(prefix))
        {
            if (!full.startsWith(prefix))
            {
                continue;
            }
            String key = full.substring(prefix.length());
            String value = configManager.getConfiguration(LEGACY_CONFIG_GROUP, key);
            if (value != null && configManager.getConfiguration(CONFIG_GROUP, key) == null)
            {
                configManager.setConfiguration(CONFIG_GROUP, key, value);
            }
            configManager.unsetConfiguration(LEGACY_CONFIG_GROUP, key);
        }
    }

    /** Creates a random, anonymous install ID (not the character name) and removes the old key settings. */
    private void ensureClientId()
    {
        String id = configManager.getConfiguration(CONFIG_GROUP, "clientId");
        if (id == null || !id.matches("[0-9a-f]{32}"))
        {
            id = java.util.UUID.randomUUID().toString().replace("-", "");
            configManager.setConfiguration(CONFIG_GROUP, "clientId", id);
        }
        clientId = id;
        // Hidden settings always use their defaults (old saved values removed).
        for (String k : RESETTABLE_KEYS)
        {
            configManager.unsetConfiguration(CONFIG_GROUP, k);
        }
        for (String old : new String[]{"apiKey", "keyOkUntil", "keyOkHash", "pricingMode"})
        {
            configManager.unsetConfiguration(CONFIG_GROUP, old);
        }
    }

    /** Clears all suggestions and hints when the server refuses the connection. */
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

    /** Fetches 3 h history for owned items and calculates sell targets. Blocking: background thread only. */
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
                continue; // the server updates history every 5 min: no point fetching more often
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
                    // Highest in the last hour: in a falling market the 3 h peaks are no longer reachable.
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
                log.debug("Sell history fetch failed (item {})", itemId, ex);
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
                    checkKeyNow(); // connection check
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
                // Pricing and candidate selection are done on the server.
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
                req.addProperty("mode", "STAT"); // the only pricing mode (best in the backtest)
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
                    log.debug("Server request failed", ex);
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
                log.debug("Market rows: {}, analyzed: {}, suitable ({} gp): {}",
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
