package com.fliphelper;

import java.util.Locale;

public final class GoldAmountParser
{
    private GoldAmountParser()
    {
    }

    public static long parseOrDefault(String text, long defaultValue)
    {
        if (text == null)
        {
            return defaultValue;
        }

        String cleaned = text.trim()
                .toLowerCase(Locale.ROOT)
                .replaceAll("[\\s_,gp]+$", "")
                .replace(",", ".");

        if (cleaned.isEmpty())
        {
            return defaultValue;
        }

        long multiplier = 1L;
        char last = cleaned.charAt(cleaned.length() - 1);
        if (last == 'k')
        {
            multiplier = 1_000L;
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        else if (last == 'm')
        {
            multiplier = 1_000_000L;
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }
        else if (last == 'b')
        {
            multiplier = 1_000_000_000L;
            cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        }

        if (cleaned.isEmpty())
        {
            return defaultValue;
        }

        try
        {
            double value = Double.parseDouble(cleaned);
            if (!Double.isFinite(value) || value < 0.0)
            {
                return defaultValue;
            }
            double scaled = value * (double) multiplier;
            if (scaled >= (double) Long.MAX_VALUE)
            {
                return Long.MAX_VALUE;
            }
            return Math.round(scaled);
        }
        catch (NumberFormatException ex)
        {
            return defaultValue;
        }
    }
}