package com.fliphelper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.BufferedReader;
import java.nio.file.StandardCopyOption;
import net.runelite.client.util.Filepath;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.inject.Singleton;
import lombok.extern.slf4j.Slf4j;

/**
 * Pysyvä kirjanpito: toteutuneet flipit (voitto/tappio-historia), avoimet positiot ostohintoineen sekä GE-slottien
 * viimeisin tila (jotta uudelleenkirjautuminen ei laske samoja kauppoja kahdesti). Tallentuu JSON-tiedostoon.
 */
@Slf4j
@Singleton
public class FlipLedger
{
    static final int MAX_ENTRIES = 1000;
    private static final long MERGE_WINDOW_MS = 3L * 60L * 60L * 1000L;

    /** Yksi toteutunut myynti (peräkkäiset osatäyttöt samalla hinnalla yhdistetään). */
    public static final class Entry
    {
        private final long time;
        private final int itemId;
        private final String name;
        private final int quantity;
        private final long buyPrice;
        private final long sellPrice;
        private final long profit;

        public Entry(long time, int itemId, String name, int quantity, long buyPrice, long sellPrice, long profit)
        {
            this.time = time;
            this.itemId = itemId;
            this.name = name;
            this.quantity = quantity;
            this.buyPrice = buyPrice;
            this.sellPrice = sellPrice;
            this.profit = profit;
        }

        public long getTime()
        {
            return time;
        }

        public int getItemId()
        {
            return itemId;
        }

        public String getName()
        {
            return name;
        }

        public int getQuantity()
        {
            return quantity;
        }

        public long getBuyPrice()
        {
            return buyPrice;
        }

        public long getSellPrice()
        {
            return sellPrice;
        }

        public long getProfit()
        {
            return profit;
        }
    }

    /** GE-slotin viimeksi nähty tila. */
    public static final class Slot
    {
        private final int itemId;
        private final boolean selling;
        private final long price;
        private final int sold;

        public Slot(int itemId, boolean selling, long price, int sold)
        {
            this.itemId = itemId;
            this.selling = selling;
            this.price = price;
            this.sold = sold;
        }

        public int getItemId()
        {
            return itemId;
        }

        public boolean isSelling()
        {
            return selling;
        }

        public long getPrice()
        {
            return price;
        }

        public int getSold()
        {
            return sold;
        }
    }

    /** Tallennettu avoin positio. */
    public static final class Position
    {
        private final int itemId;
        private final long quantity;
        private final long totalCost;

        public Position(int itemId, long quantity, long totalCost)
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

    private final List<Entry> history = new ArrayList<>();
    private final Map<Integer, Slot> slots = new HashMap<>();
    /** GE:n ostoraja: esine -> [aika, määrä] -parit (vain viimeiset 4 h merkitsevät). */
    private final Map<Integer, List<long[]>> limitBuys = new HashMap<>();
    public static final long LIMIT_WINDOW_MS = 4L * 60L * 60L * 1000L;
    private List<Position> positions = new ArrayList<>();
    private Filepath file;
    private int version = 0;
    /** Viimeisin paikallinen tallennusaika (ms). Synkronoinnissa verrataan palvelimen versioon. */
    private long updated = 0L;

    public synchronized int getVersion()
    {
        return version;
    }

    public synchronized long getUpdated()
    {
        return updated;
    }

    public synchronized void load(Filepath path)
    {
        this.file = path;
        history.clear();
        slots.clear();
        limitBuys.clear();
        positions = new ArrayList<>();
        updated = 0L;
        try
        {
            if (path != null && path.isFile())
            {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = path.openBufferedReader())
                {
                    char[] buf = new char[8192];
                    int n;
                    while ((n = r.read(buf)) > 0)
                    {
                        sb.append(buf, 0, n);
                    }
                }
                parseInto(sb.toString());
            }
        }
        catch (IOException | RuntimeException ex)
        {
            log.debug("Kirjanpidon luku epäonnistui", ex);
            history.clear();
            slots.clear();
            limitBuys.clear();
            positions = new ArrayList<>();
        }
        version++;
    }

    private void parseInto(String json)
    {
        JsonObject root = new JsonParser().parse(json).getAsJsonObject();
        if (root.has("updated"))
        {
            updated = root.get("updated").getAsLong();
        }
        if (root.has("history"))
        {
            for (JsonElement el : root.getAsJsonArray("history"))
            {
                JsonObject o = el.getAsJsonObject();
                history.add(new Entry(o.get("t").getAsLong(), o.get("id").getAsInt(),
                        o.has("n") ? o.get("n").getAsString() : "Item #" + o.get("id").getAsInt(),
                        o.get("q").getAsInt(), o.get("b").getAsLong(), o.get("s").getAsLong(), o.get("p").getAsLong()));
            }
        }
        if (root.has("slots"))
        {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("slots").entrySet())
            {
                JsonObject o = e.getValue().getAsJsonObject();
                slots.put(Integer.parseInt(e.getKey()), new Slot(o.get("id").getAsInt(), o.get("sell").getAsBoolean(),
                        o.get("price").getAsLong(), o.get("sold").getAsInt()));
            }
        }
        if (root.has("limitBuys"))
        {
            for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("limitBuys").entrySet())
            {
                List<long[]> list = new ArrayList<>();
                for (JsonElement pe : e.getValue().getAsJsonArray())
                {
                    JsonArray p = pe.getAsJsonArray();
                    list.add(new long[]{p.get(0).getAsLong(), p.get(1).getAsLong()});
                }
                limitBuys.put(Integer.parseInt(e.getKey()), list);
            }
        }
        if (root.has("positions"))
        {
            for (JsonElement el : root.getAsJsonArray("positions"))
            {
                JsonObject o = el.getAsJsonObject();
                positions.add(new Position(o.get("id").getAsInt(), o.get("q").getAsLong(), o.get("c").getAsLong()));
            }
        }
    }

    /** Koko kirjanpito JSON-muodossa (tiedostoon ja palvelimelle). */
    public synchronized JsonObject toJson()
    {
        JsonObject root = new JsonObject();
        JsonArray h = new JsonArray();
        for (Entry e : history)
        {
            JsonObject o = new JsonObject();
            o.addProperty("t", e.time);
            o.addProperty("id", e.itemId);
            o.addProperty("n", e.name);
            o.addProperty("q", e.quantity);
            o.addProperty("b", e.buyPrice);
            o.addProperty("s", e.sellPrice);
            o.addProperty("p", e.profit);
            h.add(o);
        }
        root.add("history", h);
        JsonObject sl = new JsonObject();
        for (Map.Entry<Integer, Slot> e : slots.entrySet())
        {
            JsonObject o = new JsonObject();
            o.addProperty("id", e.getValue().itemId);
            o.addProperty("sell", e.getValue().selling);
            o.addProperty("price", e.getValue().price);
            o.addProperty("sold", e.getValue().sold);
            sl.add(String.valueOf(e.getKey()), o);
        }
        root.add("slots", sl);
        JsonObject lb = new JsonObject();
        long now = System.currentTimeMillis();
        for (Map.Entry<Integer, List<long[]>> e : limitBuys.entrySet())
        {
            JsonArray arr = new JsonArray();
            for (long[] p : e.getValue())
            {
                if (now - p[0] < LIMIT_WINDOW_MS)
                {
                    JsonArray pair = new JsonArray();
                    pair.add(p[0]);
                    pair.add(p[1]);
                    arr.add(pair);
                }
            }
            if (arr.size() > 0)
            {
                lb.add(String.valueOf(e.getKey()), arr);
            }
        }
        root.add("limitBuys", lb);
        JsonArray pos = new JsonArray();
        for (Position p : positions)
        {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.itemId);
            o.addProperty("q", p.quantity);
            o.addProperty("c", p.totalCost);
            pos.add(o);
        }
        root.add("positions", pos);
        root.addProperty("updated", updated);
        return root;
    }

    public synchronized void save()
    {
        if (file == null)
        {
            return;
        }
        updated = System.currentTimeMillis();
        JsonObject root = toJson();
        try
        {
            Filepath dir = file.getParent();
            dir.createDirectories();
            Filepath tmp = dir.joinSegment(file.getFileName() + ".tmp");
            tmp.write(root.toString());
            tmp.moveTo(file, StandardCopyOption.REPLACE_EXISTING);
        }
        catch (IOException ex)
        {
            log.debug("Kirjanpidon tallennus epäonnistui", ex);
        }
    }

    /**
     * Yhdistää palvelimelta haetun kirjanpidon: toteutuneet flipit yhdistetään (ei kaksoiskappaleita). Jos
     * adoptState on tosi, myös avoimet positiot, GE-slotit ja ostorajat otetaan palvelimelta.
     */
    public synchronized void mergeRemote(JsonObject remote, boolean adoptState)
    {
        FlipLedger other = new FlipLedger();
        try
        {
            other.parseInto(remote.toString());
        }
        catch (RuntimeException ex)
        {
            log.debug("Palvelimen kirjanpito ei kelvannut", ex);
            return;
        }
        Map<String, Entry> merged = new HashMap<>();
        for (Entry e : history)
        {
            merged.put(entryKey(e), e);
        }
        for (Entry e : other.history)
        {
            merged.putIfAbsent(entryKey(e), e);
        }
        List<Entry> all = new ArrayList<>(merged.values());
        all.sort((a, b) -> Long.compare(a.time, b.time));
        while (all.size() > MAX_ENTRIES)
        {
            all.remove(0);
        }
        history.clear();
        history.addAll(all);
        if (adoptState)
        {
            slots.clear();
            slots.putAll(other.slots);
            limitBuys.clear();
            limitBuys.putAll(other.limitBuys);
            positions = new ArrayList<>(other.positions);
        }
        version++;
    }

    private static String entryKey(Entry e)
    {
        return e.time + "|" + e.itemId + "|" + e.quantity + "|" + e.buyPrice + "|" + e.sellPrice + "|" + e.profit;
    }

    public synchronized void addEntry(Entry e)
    {
        if (e == null || e.quantity <= 0)
        {
            return;
        }
        if (!history.isEmpty())
        {
            Entry last = history.get(history.size() - 1);
            if (last.itemId == e.itemId && last.sellPrice == e.sellPrice && last.buyPrice == e.buyPrice
                    && e.time - last.time < MERGE_WINDOW_MS)
            {
                history.set(history.size() - 1, new Entry(e.time, e.itemId, e.name,
                        last.quantity + e.quantity, e.buyPrice, e.sellPrice, last.profit + e.profit));
                version++;
                return;
            }
        }
        history.add(e);
        while (history.size() > MAX_ENTRIES)
        {
            history.remove(0);
        }
        version++;
    }

    public synchronized void clearHistory()
    {
        history.clear();
        version++;
    }

    /** Uusimmat ensin. */
    public synchronized List<Entry> recent(int max)
    {
        List<Entry> out = new ArrayList<>();
        for (int i = history.size() - 1; i >= 0 && out.size() < max; i--)
        {
            out.add(history.get(i));
        }
        return out;
    }

    public synchronized long totalProfit()
    {
        long sum = 0L;
        for (Entry e : history)
        {
            sum += e.profit;
        }
        return sum;
    }

    public synchronized int size()
    {
        return history.size();
    }

    public synchronized int wins()
    {
        int n = 0;
        for (Entry e : history)
        {
            if (e.profit > 0L)
            {
                n++;
            }
        }
        return n;
    }

    /** Kirjaa ostetut kappaleet GE:n 4 h ostorajaa varten. */
    public synchronized void recordLimitBuy(int itemId, long quantity, long timeMillis)
    {
        if (itemId <= 0 || quantity <= 0L)
        {
            return;
        }
        limitBuys.computeIfAbsent(itemId, k -> new ArrayList<>()).add(new long[]{timeMillis, quantity});
    }

    /**
     * Ostorajaa käytetty nykyisessä 4 h ikkunassa. Ikkuna alkaa ikkunan ensimmäisestä ostosta ja nollautuu
     * 4 h myöhemmin (kuten pelin oma ajastin).
     */
    /** Esineet, joilla on ostorajakirjauksia (ostoraja voi olla täynnä). */
    public synchronized java.util.Set<Integer> limitItemIds()
    {
        return new java.util.HashSet<>(limitBuys.keySet());
    }

    public synchronized long limitUsed(int itemId, long nowMillis)
    {
        List<long[]> list = limitBuys.get(itemId);
        if (list == null || list.isEmpty())
        {
            return 0L;
        }
        List<long[]> sorted = new ArrayList<>(list);
        sorted.sort((a, b) -> Long.compare(a[0], b[0]));
        long windowStart = -1L;
        long used = 0L;
        for (long[] p : sorted)
        {
            if (windowStart < 0L || p[0] - windowStart >= LIMIT_WINDOW_MS)
            {
                windowStart = p[0];
                used = 0L;
            }
            used += p[1];
        }
        return (windowStart >= 0L && nowMillis - windowStart < LIMIT_WINDOW_MS) ? used : 0L;
    }

    public synchronized void setSlot(int slot, int itemId, boolean selling, long price, int sold)
    {
        slots.put(slot, new Slot(itemId, selling, price, sold));
    }

    public synchronized void clearSlot(int slot)
    {
        slots.remove(slot);
    }

    public synchronized Slot getSlot(int slot)
    {
        return slots.get(slot);
    }

    public synchronized void setPositions(List<ProfitCalculator.OpenPosition> open)
    {
        List<Position> out = new ArrayList<>();
        for (ProfitCalculator.OpenPosition p : open)
        {
            out.add(new Position(p.getItemId(), p.getQuantity(), p.getTotalCost()));
        }
        positions = out;
    }

    public synchronized List<Position> getPositions()
    {
        return new ArrayList<>(positions);
    }
}
