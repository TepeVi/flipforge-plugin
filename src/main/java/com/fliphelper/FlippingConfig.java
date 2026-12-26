package com.fliphelper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup("flippinghelper")
public interface FlippingConfig extends Config
{
    @ConfigItem(
            keyName = "enableServer",
            name = "Use FlipForge server",
            description = "Suggestions are calculated on the FlipForge server. Your GE offers, coins, settings and a random anonymous install ID are sent (not your character name). Required for suggestions.",
            warning = "This feature submits your IP address to a 3rd-party server not controlled or verified by RuneLite developers",
            position = 0
    )
    default boolean enableServer()
    {
        return false;
    }

    @ConfigItem(
            keyName = "budget",
            name = "Budget (gp)",
            description = "Maximum capital to use for flipping. 0 = all coins in your inventory",
            position = 1
    )
    default long budget()
    {
        return 0L;
    }

    @ConfigItem(
            keyName = "minRoi",
            name = "Minimum ROI (%)",
            description = "Minimum return after GE tax",
            position = 2
    )
    default double minRoi()
    {
        return 0.0;
    }

    @ConfigItem(
            keyName = "maxResults",
            name = "Number of suggestions",
            description = "How many of the best suggestions to fetch",
            position = 3
    )
    @Range(min = 1, max = 100)
    default int maxResults()
    {
        return 25;
    }

    @ConfigItem(
            keyName = "filterMode",
            hidden = true,
            name = "Filter",
            description = "Flipping mode",
            position = 4
    )
    default FlipFilterMode filterMode()
    {
        return FlipFilterMode.ACTIVE;
    }

    @ConfigItem(
            keyName = "geSlots",
            name = "GE slots used",
            description = "How many Grand Exchange slots you use (free-to-play 3, member 8)",
            position = 5
    )
    default int geSlots()
    {
        return 8;
    }

    @ConfigItem(
            keyName = "useHistory",
            hidden = true,
            name = "Use price history",
            description = "Skip items that have been unprofitable in the historical backtest",
            position = 6
    )
    default boolean useHistory()
    {
        return true;
    }

    @ConfigItem(
            keyName = "minFillPct",
            name = "Fill probability (%)",
            description = "Limit the suggested quantity to what historically fills within your chosen time (How often do you adjust offers) with at least this probability, for both buying and selling. 0 = off",
            position = 8
    )
    @Range(min = 0, max = 95)
    default int minFillPct()
    {
        return 60;
    }

    @ConfigItem(
            keyName = "priceMarket",
            name = "Prices",
            description = "Automatic: hardcore prices on hardcore worlds (separate exchange, no GE tax), otherwise main game prices. You can also choose manually.",
            position = 8
    )
    default PriceMarket priceMarket()
    {
        return PriceMarket.AUTO;
    }

    @ConfigItem(
            keyName = "showHighlights",
            name = "Highlights",
            description = "Highlight items to sell in your inventory in green and show an on-screen notice of offers to modify or items to sell",
            position = 9
    )
    default boolean showHighlights()
    {
        return true;
    }

    @ConfigItem(
            keyName = "maxMovePct",
            name = "Modify suggestion threshold (%)",
            description = "Only suggest checking an offer once it can no longer fill at its price: the market is this many percent on the wrong side of your price (0 = small tolerance only)",
            position = 10
    )
    @Range(min = 0, max = 50)
    default int maxMovePct()
    {
        return 2;
    }

    @ConfigItem(
            keyName = "serverUrl",
            name = "Server URL",
            description = "Server URL (hidden)",
            position = 13,
            hidden = true
    )
    default String serverUrl()
    {
        return "https://api.flipforge.fyi";
    }
}
