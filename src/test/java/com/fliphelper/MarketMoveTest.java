package com.fliphelper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MarketMoveTest
{
    @Test
    public void flagsBigMovesInEitherDirection()
    {
        assertTrue(MarketMove.isExcessive(1000, 1050, 4, false));
        assertTrue(MarketMove.isExcessive(1000, 950, 4, false));
        assertFalse(MarketMove.isExcessive(1000, 1030, 4, false));
    }

    @Test
    public void dipBuyIgnoresRiseButNotCrash()
    {
        assertFalse(MarketMove.isExcessive(1000, 1100, 4, true));
        assertTrue(MarketMove.isExcessive(1000, 900, 4, true));
    }

    @Test
    public void disabledOrUnknownBaselineNeverFlags()
    {
        assertFalse(MarketMove.isExcessive(1000, 2000, 0, false));
        assertFalse(MarketMove.isExcessive(0, 2000, 4, false));
        assertEquals(0.0, MarketMove.change(0, 5), 0.0);
    }
}
