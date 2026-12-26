package com.fliphelper;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import net.runelite.api.widgets.WidgetItem;
import net.runelite.client.ui.overlay.WidgetItemOverlay;

/** Korostaa inventaariossa ne ostetut esineet, jotka pitäisi laittaa myyntiin (ei vielä myyntitarjousta). */
public class FlipInventoryOverlay extends WidgetItemOverlay
{
    private static final Color FILL = new Color(40, 200, 70, 70);
    private static final Color BORDER = new Color(60, 255, 100, 230);

    private final FlippingHelperPlugin plugin;

    public FlipInventoryOverlay(FlippingHelperPlugin plugin)
    {
        this.plugin = plugin;
        showOnInventory();
    }

    @Override
    public void renderItemOverlay(Graphics2D graphics, int itemId, WidgetItem widgetItem)
    {
        if (!plugin.shouldHighlightForSale(itemId))
        {
            return;
        }
        Rectangle b = widgetItem.getCanvasBounds();
        if (b == null || b.width <= 0)
        {
            return;
        }
        graphics.setColor(FILL);
        graphics.fillRect(b.x, b.y, b.width, b.height);
        graphics.setColor(BORDER);
        graphics.setStroke(new BasicStroke(2.0f));
        graphics.drawRect(b.x + 1, b.y + 1, b.width - 2, b.height - 2);
    }
}
