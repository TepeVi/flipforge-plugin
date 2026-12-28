package com.flipforge;

/** One 5 min price point from the wiki timeseries data. */
public final class PricePoint
{
    private final int avgHigh;
    private final int avgLow;
    private final long highVol;
    private final long lowVol;

    public PricePoint(int avgHigh, int avgLow, long highVol, long lowVol)
    {
        this.avgHigh = avgHigh;
        this.avgLow = avgLow;
        this.highVol = highVol;
        this.lowVol = lowVol;
    }

    public int getAvgHigh()
    {
        return avgHigh;
    }

    public int getAvgLow()
    {
        return avgLow;
    }

    public long getHighVol()
    {
        return highVol;
    }

    public long getLowVol()
    {
        return lowVol;
    }
}
