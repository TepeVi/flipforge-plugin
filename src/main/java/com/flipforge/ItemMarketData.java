package com.flipforge;

import lombok.Builder;
import lombok.Value;

@Value
@Builder
public class ItemMarketData
{
    int itemId;
    String name;
    int buyPrice;
    int sellPrice;
    long buyTime;
    long sellTime;
    int high1h;
    int low1h;
    long volume1h;
    int buyLimit;

    /** A last sell trade older than this (s) is not used as the sell price base if an hourly average exists. */
    static final long STALE_HIGH_SECONDS = 15L * 60L;

    /**
     * Sell price base: the latest "high" trade, unless it is old or lower than the latest "low"
     * (quiet market, e.g. hardcore worlds). Then the hourly average (-1 gp) is used, at least low + 1.
     */
    public int sellTarget(long nowEpochSeconds)
    {
        boolean stale = buyTime > 0L && nowEpochSeconds - buyTime > STALE_HIGH_SECONDS;
        boolean inverted = buyPrice > 0 && sellPrice > 0 && buyPrice <= sellPrice;
        if (high1h > 1 && (buyPrice <= 0 || stale || inverted))
        {
            int target = high1h - 1;
            return sellPrice > 0 ? Math.max(target, sellPrice + 1) : target;
        }
        return buyPrice > 0 ? buyPrice : sellPrice;
    }
}