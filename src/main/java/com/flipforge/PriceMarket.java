package com.flipforge;

/** Which economy's prices to use: normal worlds or hardcore worlds (separate exchange, no tax). */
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
