package com.fliphelper;

/** Suurin sallittu riskitaso ehdotuksille. */
public enum RiskFilter
{
    LOW("Matala"),
    MEDIUM("Kesk."),
    HIGH("Korkea");

    private final String label;

    RiskFilter(String label)
    {
        this.label = label;
    }

    public String getLabel()
    {
        return label;
    }

    /** @param riskLabel Palvelimen riskiluokka: "Low", "Medium" tai "High". */
    public boolean allows(String riskLabel)
    {
        if (this == HIGH)
        {
            return true;
        }
        if ("Low".equals(riskLabel))
        {
            return true;
        }
        return this == MEDIUM && "Medium".equals(riskLabel);
    }

    public static RiskFilter parseOrDefault(String name, RiskFilter fallback)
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
