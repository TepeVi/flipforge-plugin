package com.flipforge;

/** Estimates whether the market has moved enough since an offer was placed that the offer should be checked. */
public final class MarketMove
{
    private MarketMove()
    {
    }

    /** Relative change (e.g. 0.04 = +4 %); 0 if the starting level is unknown. */
    public static double change(double placedMid, double currentMid)
    {
        if (placedMid <= 0.0 || currentMid <= 0.0)
        {
            return 0.0;
        }
        return (currentMid - placedMid) / placedMid;
    }

    /**
     * @param thresholdPct threshold in percent; 0 or less = disabled
     * @param ignoreRise   true for a dip buy: a price rise is not a problem (the offer just waits), only a crash is
     */
    public static boolean isExcessive(double placedMid, double currentMid, double thresholdPct, boolean ignoreRise)
    {
        if (thresholdPct <= 0.0)
        {
            return false;
        }
        double change = change(placedMid, currentMid);
        if (ignoreRise && change > 0.0)
        {
            return false;
        }
        return Math.abs(change) * 100.0 >= thresholdPct;
    }
}
