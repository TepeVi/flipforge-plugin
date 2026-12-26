package com.fliphelper;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import net.runelite.api.NPC;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.outline.ModelOutlineRenderer;

/** Ääriviiva Grand Exchangen virkailijoille, kun GE:ssä on jotain tehtävää (osto, myynti, muokkaus, nouto). */
public class FlipClerkOverlay extends Overlay
{
    private static final Color OUTLINE = new Color(40, 160, 255);

    private final FlippingHelperPlugin plugin;
    private final ModelOutlineRenderer outlineRenderer;

    FlipClerkOverlay(FlippingHelperPlugin plugin, ModelOutlineRenderer outlineRenderer)
    {
        this.plugin = plugin;
        this.outlineRenderer = outlineRenderer;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_SCENE);
    }

    @Override
    public Dimension render(Graphics2D graphics)
    {
        if (!plugin.shouldHighlightClerks())
        {
            return null;
        }
        for (NPC npc : plugin.geClerks())
        {
            outlineRenderer.drawOutline(npc, 3, OUTLINE, 4);
        }
        return null;
    }
}
