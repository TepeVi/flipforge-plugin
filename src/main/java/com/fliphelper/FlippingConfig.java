package com.fliphelper;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.Range;

@ConfigGroup("flippinghelper")
public interface FlippingConfig extends Config
{
    @ConfigItem(
            keyName = "budget",
            name = "Käytettävissä oleva potti (gp)",
            description = "Maksimipääoma, jota käytetään flippaukseen. 0 = kaikki inventaarion kulta",
            position = 1
    )
    default long budget()
    {
        return 0L;
    }

    @ConfigItem(
            keyName = "minRoi",
            name = "Minimi ROI (%)",
            description = "Minimi tuottoprosentti verojen jälkeen",
            position = 2
    )
    default double minRoi()
    {
        return 0.0;
    }

    @ConfigItem(
            keyName = "maxResults",
            name = "Näytettävien tulosten määrä",
            description = "Kuinka monta parasta ehdotusta haetaan",
            position = 3
    )
    @Range(min = 1, max = 100)
    default int maxResults()
    {
        return 25;
    }

    @ConfigItem(
            keyName = "filterMode",
            name = "Suodatin",
            description = "Aktiivinen flippaustila",
            position = 4
    )
    default FlipFilterMode filterMode()
    {
        return FlipFilterMode.ACTIVE;
    }

    @ConfigItem(
            keyName = "geSlots",
            name = "GE-slotit käytössä",
            description = "Montako Grand Exchange -slottia käytät (ilmaispelaaja 3, jäsen 8)",
            position = 5
    )
    default int geSlots()
    {
        return 8;
    }

    @ConfigItem(
            keyName = "useHistory",
            name = "Käytä hintahistoriaa",
            description = "Ohita esineet, joilla oma historiatesti (export_history.py) on ollut tappiollinen",
            position = 6
    )
    default boolean useHistory()
    {
        return true;
    }

    @ConfigItem(
            keyName = "minFillPct",
            name = "Täyttötodennäköisyys (%)",
            description = "Ehdotettu määrä rajataan siihen, joka historian mukaan täyttyy valitussa ajassa (Kuinka usein säädät tarjouksia) vähintään tällä todennäköisyydellä, sekä ostossa että myynnissä. 0 = pois käytöstä",
            position = 8
    )
    @Range(min = 0, max = 95)
    default int minFillPct()
    {
        return 60;
    }

    @ConfigItem(
            keyName = "priceMarket",
            name = "Hinnat",
            description = "Automaattinen: hardcore-maailmassa hardcore-hinnat (oma pörssi, ei GE-veroa), muuten main game -hinnat. Voit myös valita itse.",
            position = 8
    )
    default PriceMarket priceMarket()
    {
        return PriceMarket.AUTO;
    }

    @ConfigItem(
            keyName = "showHighlights",
            name = "Korostukset",
            description = "Korosta inventaarion myytävät esineet vihreällä ja näytä ruudulla ilmoitus, mitä pitää peruuttaa tai myydä",
            position = 9
    )
    default boolean showHighlights()
    {
        return true;
    }

    @ConfigItem(
            keyName = "maxMovePct",
            name = "Peruutussuositus: raja (%)",
            description = "Suosittele tarjouksen tarkistusta vasta, kun tarjous ei enää täyty asetetulla hinnalla: markkina on näin monta prosenttia hintasi väärällä puolella (0 = vain pieni sietoraja)",
            position = 10
    )
    @Range(min = 0, max = 50)
    default int maxMovePct()
    {
        return 2;
    }

    @ConfigItem(
            keyName = "serverUrl",
            name = "Palvelimen osoite",
            description = "Palvelimen osoite (ei näy asetuksissa)",
            position = 13,
            hidden = true
    )
    default String serverUrl()
    {
        return "https://api.flipforge.fyi";
    }

    @ConfigItem(
            keyName = "apiKey",
            name = "Palvelimen avain",
            description = "Palvelimen ylläpitäjältä saatu avain (ff_...)",
            position = 14,
            secret = true,
            hidden = true
    )
    default String apiKey()
    {
        return "";
    }
}
