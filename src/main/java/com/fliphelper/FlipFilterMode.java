package com.fliphelper;

public enum FlipFilterMode
{
    ACTIVE("Active");

    private final String label;

    FlipFilterMode(String label)
    {
        this.label = label;
    }

    @Override
    public String toString()
    {
        return label;
    }
}