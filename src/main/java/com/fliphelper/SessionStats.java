package com.fliphelper;

import java.util.List;
import java.util.Objects;

/** Paneelissa näytettävät istuntotilastot (muuttumaton). */
public final class SessionStats
{
    public static final SessionStats EMPTY = new SessionStats(0L, 0L, 0, 0.0, System.currentTimeMillis(), 0L, List.of());

    private final long profit;
    private final long unrealizedProfit;
    private final int flips;
    private final double roiPct;
    private final long sessionStartMillis;
    private final long portfolioValue;
    private final List<Holding> holdings;

    public SessionStats(long profit, long unrealizedProfit, int flips, double roiPct,
                        long sessionStartMillis, long portfolioValue, List<Holding> holdings)
    {
        this.profit = profit;
        this.unrealizedProfit = unrealizedProfit;
        this.flips = flips;
        this.roiPct = roiPct;
        this.sessionStartMillis = sessionStartMillis;
        this.portfolioValue = portfolioValue;
        this.holdings = List.copyOf(holdings);
    }

    public long getProfit()
    {
        return profit;
    }

    public long getUnrealizedProfit()
    {
        return unrealizedProfit;
    }

    public int getFlips()
    {
        return flips;
    }

    public double getRoiPct()
    {
        return roiPct;
    }

    public long getSessionStartMillis()
    {
        return sessionStartMillis;
    }

    public long getPortfolioValue()
    {
        return portfolioValue;
    }

    public List<Holding> getHoldings()
    {
        return holdings;
    }

    @Override
    public boolean equals(Object o)
    {
        if (this == o)
        {
            return true;
        }
        if (!(o instanceof SessionStats))
        {
            return false;
        }
        SessionStats s = (SessionStats) o;
        return profit == s.profit && unrealizedProfit == s.unrealizedProfit && flips == s.flips
                && Double.compare(roiPct, s.roiPct) == 0 && sessionStartMillis == s.sessionStartMillis
                && portfolioValue == s.portfolioValue && holdings.equals(s.holdings);
    }

    @Override
    public int hashCode()
    {
        return Objects.hash(profit, unrealizedProfit, flips, roiPct, sessionStartMillis, portfolioValue, holdings);
    }

    /** Yksi rivi omistuslistassa: avoin positio ja sen realisoimaton voitto. */
    public static final class Holding
    {
        private final long quantity;
        private final String name;
        private final long unrealizedProfit;

        public Holding(long quantity, String name, long unrealizedProfit)
        {
            this.quantity = quantity;
            this.name = name;
            this.unrealizedProfit = unrealizedProfit;
        }

        public long getQuantity()
        {
            return quantity;
        }

        public String getName()
        {
            return name;
        }

        public long getUnrealizedProfit()
        {
            return unrealizedProfit;
        }

        @Override
        public boolean equals(Object o)
        {
            if (this == o)
            {
                return true;
            }
            if (!(o instanceof Holding))
            {
                return false;
            }
            Holding h = (Holding) o;
            return quantity == h.quantity && unrealizedProfit == h.unrealizedProfit && Objects.equals(name, h.name);
        }

        @Override
        public int hashCode()
        {
            return Objects.hash(quantity, name, unrealizedProfit);
        }
    }
}
