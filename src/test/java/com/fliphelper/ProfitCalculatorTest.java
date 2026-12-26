package com.fliphelper;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ProfitCalculatorTest
{
    @Test
    public void sellWithoutRecordedBuyIsNotCountedAsProfit()
    {
        ProfitCalculator c = new ProfitCalculator();
        assertEquals(0L, c.recordSellAndGetProfit(1, 10, 100));
        assertEquals(0L, c.getRealizedCostBasis());
    }

    @Test
    public void profitUsesAverageCostAndTax()
    {
        ProfitCalculator c = new ProfitCalculator();
        c.recordBuy(1, 10, 100);
        // myynti 110: vero floor(2.2)=2 -> (110-2-100)*5 = 40
        assertEquals(40L, c.recordSellAndGetProfit(1, 5, 110));
        assertEquals(500L, c.getRealizedCostBasis());
        assertEquals(1, c.getOpenPositions().size());
        assertEquals(5L, c.getOpenPositions().get(0).getQuantity());
        assertEquals(500L, c.getOpenPositions().get(0).getTotalCost());
    }

    @Test
    public void resetRealizedKeepsOpenPositions()
    {
        ProfitCalculator c = new ProfitCalculator();
        c.recordBuy(1, 10, 100);
        c.recordSellAndGetProfit(1, 5, 110);
        c.resetRealized();
        assertEquals(0L, c.getRealizedCostBasis());
        assertEquals(1, c.getOpenPositions().size());
    }

    @Test
    public void trimPositionReducesKeepsAverageAndRemoves()
    {
        ProfitCalculator c = new ProfitCalculator();
        c.recordBuy(1, 10, 100);
        assertEquals(false, c.trimPosition(1, 10));  // on jo oikein
        assertEquals(false, c.trimPosition(1, 50));  // ei koskaan lisää
        assertEquals(true, c.trimPosition(1, 4));
        assertEquals(4L, c.getOpenPositions().get(0).getQuantity());
        assertEquals(400L, c.getOpenPositions().get(0).getTotalCost());
        assertEquals(100L, c.getAverageBuyPrice(1));
        assertEquals(true, c.trimPosition(1, 0));
        assertEquals(0, c.getOpenPositions().size());
        assertEquals(false, c.trimPosition(2, 0));   // ei positiota
    }
}
