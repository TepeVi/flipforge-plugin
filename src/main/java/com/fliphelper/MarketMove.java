package com.fliphelper;

/** Arvioi, onko markkina liikkunut tarjouksen asettamisen jälkeen niin paljon, että tarjous kannattaa tarkistaa. */
public final class MarketMove
{
    private MarketMove()
    {
    }

    /** Suhteellinen muutos (esim. 0,04 = +4 %); 0 jos lähtötaso on tuntematon. */
    public static double change(double placedMid, double currentMid)
    {
        if (placedMid <= 0.0 || currentMid <= 0.0)
        {
            return 0.0;
        }
        return (currentMid - placedMid) / placedMid;
    }

    /**
     * @param thresholdPct raja prosentteina; 0 tai pienempi = pois käytöstä
     * @param ignoreRise   totta notkahdusostolle: hinnan nousu ei ole hätä (tarjous vain odottaa), vain romahdus on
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
