package com.fliphelper;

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

    /** Viimeisintä myyntikauppaa vanhempi kuin tämä (s) ei kelpaa myyntihinnan pohjaksi, jos tunnin keskiarvo on. */
    static final long STALE_HIGH_SECONDS = 15L * 60L;

    /**
     * Myyntihinnan pohja: viimeisin "high"-kauppa, paitsi jos se on vanha tai alempi kuin viimeisin "low"
     * (hiljainen pörssi, esim. hardcore-maailmat). Silloin käytetään tunnin keskiarvoa (-1 gp), vähintään low + 1.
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