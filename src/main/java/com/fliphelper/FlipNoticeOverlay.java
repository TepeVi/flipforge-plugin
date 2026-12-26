package com.fliphelper;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.util.List;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

/** Pieni ilmoitus ruudulla: mitä pitää peruuttaa/muokata ja mitä myydä (näkyy vaikka GE olisi kiinni). */
public class FlipNoticeOverlay extends OverlayPanel
{
    private final FlippingHelperPlugin plugin;

    public FlipNoticeOverlay(FlippingHelperPlugin plugin)
    {
        this.plugin = plugin;
        setPosition(OverlayPosition.TOP_LEFT);
    }

    @Override
    public Dimension render(Graphics2D graphics)
    {
        List<String> cancels = plugin.noticeCancelLines();
        List<String> sells = plugin.noticeSellLines();
        if (cancels.isEmpty() && sells.isEmpty())
        {
            return null;
        }
        panelComponent.getChildren().add(TitleComponent.builder().text("FlipForge").color(new Color(255, 190, 40)).build());
        for (String line : cancels)
        {
            panelComponent.getChildren().add(LineComponent.builder().left(line).leftColor(new Color(255, 90, 90)).build());
        }
        for (String line : sells)
        {
            panelComponent.getChildren().add(LineComponent.builder().left(line).leftColor(new Color(90, 255, 120)).build());
        }
        return super.render(graphics);
    }
}
