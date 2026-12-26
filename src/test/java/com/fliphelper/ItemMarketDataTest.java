package com.fliphelper;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class ItemMarketDataTest
{
    private static ItemMarketData md(int high, long highTime, int low, int high1h)
    {
        return ItemMarketData.builder().itemId(1).name("x").buyPrice(high).buyTime(highTime)
                .sellPrice(low).sellTime(highTime).high1h(high1h).low1h(low).volume1h(100).buyLimit(0).build();
    }

    @Test
    public void freshHighIsUsed()
    {
        assertEquals(175, md(175, 1000, 170, 190).sellTarget(1060));
    }

    @Test
    public void staleOrInvertedHighFallsBackToHourAverage()
    {
        // Hardcore Revenant ether: high 145 (23 min vanha) < low 160, tunnin keskiarvo 190
        assertEquals(189, md(145, 1000, 160, 190).sellTarget(1000 + 23 * 60));
        assertEquals(189, md(145, 1000, 160, 190).sellTarget(1010)); // nurinkurinen, vaikka tuore
        assertEquals(171, md(150, 1000, 170, 150).sellTarget(5000)); // keskiarvo alle low -> low + 1
    }
}
