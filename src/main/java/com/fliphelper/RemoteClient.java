package com.fliphelper;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import okhttp3.MediaType;
import okhttp3.RequestBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * FlipForge-palvelimen asiakas: avaimen tarkistus ja ehdotusten haku.
 * Blokkaava: kutsu vain taustasäikeestä. Osoite ja avain tulevat asetuksista.
 */
final class RemoteClient
{
    private static final String USER_AGENT = "FlipForge RuneLite plugin";

    private final OkHttpClient http;

    RemoteClient(OkHttpClient http)
    {
        this.http = http;
    }

    enum KeyCheck
    {
        OK, INVALID, UNREACHABLE
    }

    static final class KeyResult
    {
        final KeyCheck status;
        final String message;

        KeyResult(KeyCheck status, String message)
        {
            this.status = status;
            this.message = message;
        }
    }

    /** Hahmon nimi otsakkeeseen (URL-koodattuna, jotta välilyönnit ja erikoismerkit kulkevat turvallisesti). */
    private static String encodePlayer(String player)
    {
        try
        {
            return java.net.URLEncoder.encode(player == null ? "" : player.trim(), "UTF-8").replace("+", "%20");
        }
        catch (java.io.UnsupportedEncodingException ex)
        {
            return "";
        }
    }

    /** Palvelimen virheviesti (JSON-kenttä "message"), tai tyhjä. */
    private static String errorMessage(Response response)
    {
        try
        {
            ResponseBody body = response.body();
            if (body != null)
            {
                JsonObject o = new JsonParser().parse(body.string()).getAsJsonObject();
                if (o.has("message") && !o.get("message").isJsonNull())
                {
                    return o.get("message").getAsString();
                }
            }
        }
        catch (IOException | RuntimeException ex)
        {
            // ei viestiä
        }
        return null;
    }

    /** Tarkistaa avaimen ja hahmon palvelimelta. Blokkaava: vain taustasäikeestä. */
    KeyResult verify(String baseUrl, String apiKey, String player)
    {
        String history = historyUrl(baseUrl);
        if (history == null || apiKey == null || apiKey.isBlank())
        {
            return new KeyResult(KeyCheck.INVALID, "Avain puuttuu. Syötä avain ja paina Hyväksy avain.");
        }
        String url = history.substring(0, history.length() - "/v1/history".length()) + "/v1/verify";
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("X-API-Key", apiKey.trim())
                .header("X-Player", encodePlayer(player))
                .build();
        try (Response response = http.newCall(request).execute())
        {
            int code = response.code();
            if (code == 200)
            {
                return new KeyResult(KeyCheck.OK, "Avain hyväksytty.");
            }
            if (code == 400 || code == 401 || code == 403)
            {
                String msg = errorMessage(response);
                return new KeyResult(KeyCheck.INVALID, msg != null ? msg : "Avain ei kelpaa.");
            }
            return new KeyResult(KeyCheck.UNREACHABLE, null);
        }
        catch (IOException | RuntimeException ex)
        {
            return new KeyResult(KeyCheck.UNREACHABLE, null);
        }
    }

    static String historyUrl(String baseUrl)
    {
        String base = baseUrl == null ? "" : baseUrl.trim();
        while (base.endsWith("/"))
        {
            base = base.substring(0, base.length() - 1);
        }
        return base.isEmpty() ? null : base + "/v1/history";
    }

    static final class ServerException extends IOException
    {
        final int code;
        final String serverMessage;

        ServerException(int code, String serverMessage)
        {
            super("HTTP " + code);
            this.code = code;
            this.serverMessage = serverMessage;
        }
    }

    static final class SuggestResult
    {
        List<FlipCandidate> candidates = new ArrayList<>();
        int analyzed;
        int priced;
        int removedByHistory;
        int historyTried;
        int historyOk;
        int historyItems;
        int fillDropped;
        int excluded;
        int membersRemoved;
        long capitalFloor;
    }

    /** Pyytää ehdotukset palvelimelta (hinnoittelu tehdään siellä). Blokkaava: vain taustasäikeestä. */
    SuggestResult suggest(String baseUrl, String apiKey, String player, JsonObject requestBody) throws IOException
    {
        String history = historyUrl(baseUrl);
        if (history == null || apiKey == null || apiKey.isBlank())
        {
            throw new ServerException(401, "Avain puuttuu.");
        }
        String url = history.substring(0, history.length() - "/v1/history".length()) + "/v1/suggest";
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("X-API-Key", apiKey.trim())
                .header("X-Player", encodePlayer(player))
                .post(RequestBody.create(MediaType.parse("application/json; charset=utf-8"), requestBody.toString()))
                .build();
        try (Response response = http.newCall(request).execute())
        {
            if (!response.isSuccessful())
            {
                throw new ServerException(response.code(), errorMessage(response));
            }
            ResponseBody body = response.body();
            if (body == null)
            {
                throw new IOException("tyhjä vastaus");
            }
            JsonObject root = new JsonParser().parse(body.string()).getAsJsonObject();
            SuggestResult out = new SuggestResult();
            JsonObject stats = root.has("stats") ? root.getAsJsonObject("stats") : new JsonObject();
            out.analyzed = intOf(stats, "analyzed");
            out.priced = intOf(stats, "priced");
            out.removedByHistory = intOf(stats, "removedByHistory");
            out.historyTried = intOf(stats, "historyTried");
            out.historyOk = intOf(stats, "historyOk");
            out.historyItems = intOf(stats, "historyItems");
            out.fillDropped = intOf(stats, "fillDropped");
            out.excluded = intOf(stats, "excluded");
            out.membersRemoved = intOf(stats, "membersRemoved");
            out.capitalFloor = stats.has("capitalFloor") && !stats.get("capitalFloor").isJsonNull()
                    ? stats.get("capitalFloor").getAsLong() : 0L;
            JsonArray arr = root.has("candidates") ? root.getAsJsonArray("candidates") : new JsonArray();
            for (JsonElement e : arr)
            {
                JsonObject o = e.getAsJsonObject();
                out.candidates.add(FlipCandidate.builder()
                        .itemId(o.get("itemId").getAsInt())
                        .name(o.has("name") && !o.get("name").isJsonNull() ? o.get("name").getAsString() : "Item")
                        .recommendedBuyPrice(o.get("recommendedBuyPrice").getAsInt())
                        .recommendedSellPrice(o.get("recommendedSellPrice").getAsInt())
                        .netProfitPerItem(o.get("netProfitPerItem").getAsInt())
                        .quantityToFlip(o.get("quantityToFlip").getAsInt())
                        .totalEstimatedProfit(o.get("totalEstimatedProfit").getAsLong())
                        .roiPercentage(o.get("roiPercentage").getAsDouble())
                        .predictedTrend(o.get("predictedTrend").getAsString())
                        .expectedPriceChangePct(o.get("expectedPriceChangePct").getAsDouble())
                        .estimatedFillMinutes(o.get("estimatedFillMinutes").getAsInt())
                        .riskLevel(o.get("riskLevel").getAsString())
                        .confidenceScore(o.get("confidenceScore").getAsInt())
                        .score(o.get("score").getAsDouble())
                        .pBuy(o.has("pBuy") ? o.get("pBuy").getAsDouble() : 0.0)
                        .pSell(o.has("pSell") ? o.get("pSell").getAsDouble() : 0.0)
                        .build());
            }
            return out;
        }
        catch (IllegalStateException | NullPointerException | ClassCastException ex)
        {
            throw new IOException("virheellinen vastaus", ex);
        }
    }

    private static String endpoint(String baseUrl, String path)
    {
        String history = historyUrl(baseUrl);
        if (history == null)
        {
            return null;
        }
        return history.substring(0, history.length() - "/v1/history".length()) + path;
    }

    /** Hakee JSON-vastauksen palvelimelta (GET, avain + hahmo otsakkeissa). Virhekoodit ServerExceptionina. */
    private JsonObject getJson(String baseUrl, String apiKey, String player, String path) throws IOException
    {
        String url = endpoint(baseUrl, path);
        if (url == null || apiKey == null || apiKey.isBlank())
        {
            throw new ServerException(401, "Avain puuttuu.");
        }
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("X-API-Key", apiKey.trim())
                .header("X-Player", encodePlayer(player))
                .build();
        try (Response response = http.newCall(request).execute())
        {
            if (!response.isSuccessful())
            {
                throw new ServerException(response.code(), errorMessage(response));
            }
            ResponseBody body = response.body();
            if (body == null)
            {
                throw new IOException("tyhjä vastaus");
            }
            return new JsonParser().parse(body.string()).getAsJsonObject();
        }
        catch (IllegalStateException | ClassCastException ex)
        {
            throw new IOException("virheellinen vastaus", ex);
        }
    }

    /**
     * Markkinakuva palvelimelta (ei Wikiä suoraan). Rivi: [nimi, buy(wikin high), sell(wikin low), buyTime, sellTime,
     * high1h, low1h, volume1h, limit]. Blokkaava: vain taustasäikeestä.
     */
    Map<Integer, ItemMarketData> fetchMarket(String baseUrl, String apiKey, String player, String game) throws IOException
    {
        JsonObject root = getJson(baseUrl, apiKey, player, "/v1/market" + gameQuery("?", game));
        if (!root.has("items") || !root.get("items").isJsonObject())
        {
            throw new IOException("virheellinen vastaus");
        }
        JsonObject items = root.getAsJsonObject("items");
        Map<Integer, ItemMarketData> out = new HashMap<>(items.size() * 2);
        try
        {
            for (Map.Entry<String, JsonElement> e : items.entrySet())
            {
                JsonArray r = e.getValue().getAsJsonArray();
                int id = Integer.parseInt(e.getKey());
                out.put(id, ItemMarketData.builder()
                        .itemId(id)
                        .name(r.get(0).getAsString())
                        .buyPrice(r.get(1).getAsInt())
                        .sellPrice(r.get(2).getAsInt())
                        .buyTime(r.get(3).getAsLong())
                        .sellTime(r.get(4).getAsLong())
                        .high1h(r.get(5).getAsInt())
                        .low1h(r.get(6).getAsInt())
                        .volume1h(Math.max(0L, r.get(7).getAsLong()))
                        .buyLimit(r.get(8).getAsInt())
                        .build());
            }
        }
        catch (RuntimeException ex)
        {
            throw new IOException("virheellinen vastaus", ex);
        }
        return out;
    }

    /** Tavallisille maailmoille ei lisätä mitään (sama osoite kuin ennen), hardcorelle "game=osrs-hc". */
    static String gameQuery(String sep, String game)
    {
        return GAME_HARDCORE.equals(game) ? sep + "game=" + GAME_HARDCORE : "";
    }

    static final String GAME_MAIN = "osrs";
    static final String GAME_HARDCORE = "osrs-hc";

    /** Itemin 5 min historia palvelimelta (palvelin hakee Wikistä välimuistilla). Blokkaava: vain taustasäikeestä. */
    List<PricePoint> fetchSeries(String baseUrl, String apiKey, String player, int itemId, String game) throws IOException
    {
        JsonObject root = getJson(baseUrl, apiKey, player, "/v1/series?id=" + itemId + gameQuery("&", game));
        List<PricePoint> out = new ArrayList<>();
        try
        {
            for (JsonElement e : root.getAsJsonArray("points"))
            {
                JsonArray r = e.getAsJsonArray();
                out.add(new PricePoint(r.get(0).getAsInt(), r.get(1).getAsInt(), r.get(2).getAsLong(), r.get(3).getAsLong()));
            }
        }
        catch (RuntimeException ex)
        {
            throw new IOException("virheellinen vastaus", ex);
        }
        return out;
    }

    static final class LedgerSnapshot
    {
        final long updated;
        final JsonObject ledger; // null, jos palvelimella ei ole vielä kirjanpitoa

        LedgerSnapshot(long updated, JsonObject ledger)
        {
            this.updated = updated;
            this.ledger = ledger;
        }
    }

    /** Hakee tallennetun kirjanpidon palvelimelta. Blokkaava: vain taustasäikeestä. */
    LedgerSnapshot fetchLedger(String baseUrl, String apiKey, String player) throws IOException
    {
        JsonObject root = getJson(baseUrl, apiKey, player, "/v1/ledger");
        long updated = root.has("updated") ? root.get("updated").getAsLong() : 0L;
        JsonObject ledger = root.has("ledger") && root.get("ledger").isJsonObject() ? root.getAsJsonObject("ledger") : null;
        return new LedgerSnapshot(updated, ledger);
    }

    /**
     * Tallentaa kirjanpidon palvelimelle. baseUpdated = viimeisin tunnettu palvelimen versio; jos palvelimella on
     * uudempi, vastaus on ServerException(409). Palauttaa uuden palvelinversion.
     */
    long pushLedger(String baseUrl, String apiKey, String player, long baseUpdated, JsonObject ledger) throws IOException
    {
        String url = endpoint(baseUrl, "/v1/ledger");
        if (url == null || apiKey == null || apiKey.isBlank())
        {
            throw new ServerException(401, "Avain puuttuu.");
        }
        JsonObject body = new JsonObject();
        body.addProperty("baseUpdated", baseUpdated);
        body.add("ledger", ledger);
        Request request = new Request.Builder().url(url)
                .header("User-Agent", USER_AGENT)
                .header("X-API-Key", apiKey.trim())
                .header("X-Player", encodePlayer(player))
                .post(RequestBody.create(MediaType.parse("application/json; charset=utf-8"), body.toString()))
                .build();
        try (Response response = http.newCall(request).execute())
        {
            if (!response.isSuccessful())
            {
                throw new ServerException(response.code(), errorMessage(response));
            }
            ResponseBody rb = response.body();
            if (rb == null)
            {
                throw new IOException("tyhjä vastaus");
            }
            return new JsonParser().parse(rb.string()).getAsJsonObject().get("updated").getAsLong();
        }
        catch (IllegalStateException | NullPointerException | ClassCastException ex)
        {
            throw new IOException("virheellinen vastaus", ex);
        }
    }

    private static int intOf(JsonObject o, String key)
    {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsInt() : 0;
    }
}
