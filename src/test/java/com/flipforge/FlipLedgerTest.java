package com.flipforge;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.nio.file.Files;
import net.runelite.client.util.Filepath;
import java.util.List;
import org.junit.Test;

public class FlipLedgerTest
{
    @Test
    public void persistsHistorySlotsAndPositions() throws Exception
    {
        Filepath f = Filepath.Unchecked.getRooted(Files.createTempDirectory("ledger")).joinSegment("ledger.json");
        FlipLedger a = new FlipLedger();
        a.load(f);
        a.addEntry(new FlipLedger.Entry(1000L, 1, "Air rune", 100, 5, 6, 90));
        a.addEntry(new FlipLedger.Entry(2000L, 2, "Nature rune", 10, 140, 150, -20));
        a.setSlot(3, 2, false, 140, 4);
        ProfitCalculator pc = new ProfitCalculator();
        pc.recordBuy(7, 50, 100);
        a.setPositions(pc.getOpenPositions());
        a.save();

        FlipLedger b = new FlipLedger();
        b.load(f);
        assertEquals(2, b.size());
        assertEquals(70L, b.totalProfit());
        assertEquals(1, b.wins());
        assertEquals("Nature rune", b.recent(5).get(0).getName());
        assertEquals(4, b.getSlot(3).getSold());
        assertNull(b.getSlot(0));
        List<FlipLedger.Position> p = b.getPositions();
        assertEquals(1, p.size());
        assertEquals(5000L, p.get(0).getTotalCost());
        f.getParent().deleteRecursively();
    }

    @Test
    public void mergesPartialFillsAtSamePrice()
    {
        FlipLedger l = new FlipLedger();
        l.addEntry(new FlipLedger.Entry(1000L, 1, "X", 10, 5, 6, 8));
        l.addEntry(new FlipLedger.Entry(2000L, 1, "X", 5, 5, 6, 4));
        assertEquals(1, l.size());
        assertEquals(15, l.recent(1).get(0).getQuantity());
        assertEquals(12L, l.totalProfit());
    }

    @Test
    public void buyLimitWindowResetsFourHoursAfterFirstBuy() throws Exception
    {
        long h = 60L * 60L * 1000L;
        long t0 = System.currentTimeMillis() - 5 * h;
        FlipLedger l = new FlipLedger();
        l.recordLimitBuy(5, 6000, t0 + 3 * h);
        l.recordLimitBuy(5, 5000, t0 + 3 * h + 10 * 60_000L);
        long now = t0 + 4 * h;
        assertEquals(11000L, l.limitUsed(5, now));
        assertEquals(0L, l.limitUsed(5, t0 + 3 * h + 4 * h + 1));
        assertEquals(0L, l.limitUsed(99, now));
        // a new window starts only from the first purchase after the previous window has expired
        l.recordLimitBuy(5, 100, t0 + 3 * h + 5 * h);
        assertEquals(100L, l.limitUsed(5, t0 + 3 * h + 5 * h + 1000));

        Filepath f = Filepath.Unchecked.getRooted(Files.createTempDirectory("ledger")).joinSegment("ledger.json");
        FlipLedger a = new FlipLedger();
        a.load(f);
        long nowReal = System.currentTimeMillis();
        a.recordLimitBuy(7, 11000, nowReal - 60_000L);
        a.save();
        FlipLedger b = new FlipLedger();
        b.load(f);
        assertEquals(11000L, b.limitUsed(7, nowReal));
        f.getParent().deleteRecursively();
    }

    @Test
    public void missingFileGivesEmptyLedger() throws Exception
    {
        FlipLedger l = new FlipLedger();
        l.load(Filepath.Unchecked.getRooted(Files.createTempDirectory("x")).joinSegment("none.json"));
        assertEquals(0, l.size());
    }
}
