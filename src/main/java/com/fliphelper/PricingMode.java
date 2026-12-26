package com.fliphelper;

/** Hinnoittelutapa: nopea (osto heti markkinahintaan), notkahdus (matala tarjous) tai tilasto (tunnin hintajakauman kvantiilit). */
public enum PricingMode
{
    QUICK("Nopea"),
    DIP("Notkahdus"),
    STAT("Tilasto");

    private final String label;

    PricingMode(String label)
    {
        this.label = label;
    }

    public String getLabel()
    {
        return label;
    }

    public static PricingMode parseOrDefault(String name, PricingMode fallback)
    {
        if (name == null)
        {
            return fallback;
        }
        try
        {
            return valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
        }
        catch (IllegalArgumentException ex)
        {
            return fallback;
        }
    }
}
