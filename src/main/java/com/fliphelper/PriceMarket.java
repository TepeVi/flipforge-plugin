package com.fliphelper;

/** Minkä talouden hinnoilla ehdotetaan: tavalliset maailmat vai hardcore-maailmat (oma pörssi, ei veroa). */
public enum PriceMarket
{
    AUTO("Automatic (by world)"),
    MAIN("Main game"),
    HARDCORE("Hardcore");

    private final String label;

    PriceMarket(String label)
    {
        this.label = label;
    }

    @Override
    public String toString()
    {
        return label;
    }
}
