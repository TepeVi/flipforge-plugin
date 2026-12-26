package com.fliphelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class ProfitCalculator
{
    public static final double DEFAULT_TAX_RATE = 0.02;
    public static final long DEFAULT_MAX_TAX_PER_ITEM = 5_000_000L;

    private final Map<Integer, Long> totalBuyCostByItem = new HashMap<>();
    private final Map<Integer, Long> totalBuyQtyByItem = new HashMap<>();
    private long realizedCostBasis = 0L;

    /** Avoin positio: ostettu mutta ei vielä myyty. */
    public static final class OpenPosition
    {
        private final int itemId;
        private final long quantity;
        private final long totalCost;

        OpenPosition(int itemId, long quantity, long totalCost)
        {
            this.itemId = itemId;
            this.quantity = quantity;
            this.totalCost = totalCost;
        }

        public int getItemId()
        {
            return itemId;
        }

        public long getQuantity()
        {
            return quantity;
        }

        public long getTotalCost()
        {
            return totalCost;
        }
    }

    /** Hardcore-maailmojen pörssissä ei ole veroa. Asetetaan pluginista valitun talouden mukaan. */
    private static volatile boolean taxFree = false;

    public static void setTaxFree(boolean value)
    {
        taxFree = value;
    }

    public static long calculateTaxPerItem(long unitSellPrice)
    {
        if (unitSellPrice <= 0L || taxFree)
        {
            return 0L;
        }
        long rawTax = (long) Math.floor(unitSellPrice * DEFAULT_TAX_RATE);
        return Math.min(DEFAULT_MAX_TAX_PER_ITEM, Math.max(0L, rawTax));
    }

    public static long calculateTotalTax(long unitSellPrice, int quantity)
    {
        if (unitSellPrice <= 0L || quantity <= 0)
        {
            return 0L;
        }
        return calculateTaxPerItem(unitSellPrice) * (long) quantity;
    }

    public static long calculateNetUnitProfit(long unitBuyPrice, long unitSellPrice)
    {
        long taxPerItem = calculateTaxPerItem(unitSellPrice);
        return (unitSellPrice - taxPerItem) - unitBuyPrice;
    }

    public static double calculateRoiPct(long unitBuyPrice, long unitSellPrice)
    {
        if (unitBuyPrice <= 0L)
        {
            return 0.0;
        }
        return (calculateNetUnitProfit(unitBuyPrice, unitSellPrice) * 100.0) / (double) unitBuyPrice;
    }

    public void recordBuy(int itemId, int quantity, long unitPrice)
    {
        if (itemId <= 0 || quantity <= 0 || unitPrice <= 0L)
        {
            return;
        }
        long newCost = totalBuyCostByItem.getOrDefault(itemId, 0L) + (unitPrice * (long) quantity);
        long newQty = totalBuyQtyByItem.getOrDefault(itemId, 0L) + (long) quantity;
        totalBuyCostByItem.put(itemId, newCost);
        totalBuyQtyByItem.put(itemId, newQty);
    }

    /** Palauttaa tallennetun avoimen position (esim. uudelleenkäynnistyksen jälkeen). */
    public void restorePosition(int itemId, long quantity, long totalCost)
    {
        if (itemId <= 0 || quantity <= 0L || totalCost <= 0L)
        {
            return;
        }
        totalBuyQtyByItem.put(itemId, quantity);
        totalBuyCostByItem.put(itemId, totalCost);
    }

    /**
     * Pienentää avoimen position enintään määrään maxQty (keskihinta säilyy). Käytetään, kun esinettä ei oikeasti
     * enää omisteta (myyty muualla, käytetty tms.). Palauttaa true, jos jotain muuttui.
     */
    public boolean trimPosition(int itemId, long maxQty)
    {
        long qty = totalBuyQtyByItem.getOrDefault(itemId, 0L);
        if (qty <= 0L || qty <= maxQty)
        {
            return false;
        }
        if (maxQty <= 0L)
        {
            totalBuyQtyByItem.remove(itemId);
            totalBuyCostByItem.remove(itemId);
            return true;
        }
        long cost = totalBuyCostByItem.getOrDefault(itemId, 0L);
        totalBuyQtyByItem.put(itemId, maxQty);
        totalBuyCostByItem.put(itemId, Math.round((double) cost * maxQty / (double) qty));
        return true;
    }

    public long getAverageBuyPrice(int itemId)
    {
        long qty = totalBuyQtyByItem.getOrDefault(itemId, 0L);
        if (qty <= 0L)
        {
            return 0L;
        }
        long cost = totalBuyCostByItem.getOrDefault(itemId, 0L);
        return Math.max(1L, Math.round((double) cost / (double) qty));
    }

    public long recordSellAndGetProfit(int itemId, int quantitySold, long unitSellPrice)
    {
        if (itemId <= 0 || quantitySold <= 0 || unitSellPrice <= 0L)
        {
            return 0L;
        }

        long avgBuy = getAverageBuyPrice(itemId);
        if (avgBuy <= 0L)
        {
            // Ei tiedossa olevaa ostoa tässä istunnossa: koko myyntihintaa ei lasketa voitoksi.
            return 0L;
        }
        realizedCostBasis += avgBuy * (long) quantitySold;
        long taxPerItem = calculateTaxPerItem(unitSellPrice);
        long netProfit = ((unitSellPrice - taxPerItem) - avgBuy) * (long) quantitySold;

        long currentQty = totalBuyQtyByItem.getOrDefault(itemId, 0L);
        long currentCost = totalBuyCostByItem.getOrDefault(itemId, 0L);

        if (currentQty > 0L && avgBuy > 0L)
        {
            int consumedQty = (int) Math.min(currentQty, (long) quantitySold);
            long remainingQty = Math.max(0L, currentQty - (long) consumedQty);
            long remainingCost = Math.max(0L, currentCost - (avgBuy * (long) consumedQty));

            if (remainingQty == 0L)
            {
                totalBuyQtyByItem.remove(itemId);
                totalBuyCostByItem.remove(itemId);
            }
            else
            {
                totalBuyQtyByItem.put(itemId, remainingQty);
                totalBuyCostByItem.put(itemId, remainingCost);
            }
        }

        return netProfit;
    }

    /** Myytyjen kappaleiden ostohinta yhteensä (ROI:n nimittäjä). */
    public long getRealizedCostBasis()
    {
        return realizedCostBasis;
    }

    /** Nollaa realisoituneet luvut mutta säilyttää avoimet positiot. */
    public void resetRealized()
    {
        realizedCostBasis = 0L;
    }

    public List<OpenPosition> getOpenPositions()
    {
        List<OpenPosition> out = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : totalBuyQtyByItem.entrySet())
        {
            long qty = e.getValue();
            if (qty > 0L)
            {
                out.add(new OpenPosition(e.getKey(), qty, totalBuyCostByItem.getOrDefault(e.getKey(), 0L)));
            }
        }
        return out;
    }

    public void clear()
    {
        realizedCostBasis = 0L;
        totalBuyCostByItem.clear();
        totalBuyQtyByItem.clear();
    }
}