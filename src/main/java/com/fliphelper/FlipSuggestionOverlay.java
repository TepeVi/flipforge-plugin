package com.fliphelper;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.widgets.InterfaceID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.input.MouseAdapter;
import net.runelite.client.input.MouseManager;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/** Piirtää chat-ruudun syöttökehotteeseen yhden sinisen vihjerivin ("Paina [E] ..."). Klikkaus rivillä täyttää arvon. */
@Slf4j
public class FlipSuggestionOverlay extends Overlay
{
    private static final Color HINT_COLOR = new Color(30, 60, 255);
    /** Vihjeen vasen reuna chat-ruudun reunasta (Copilotin punaiset rivit alkavat samasta kohdasta). */
    private static final int HINT_LEFT_OFFSET = 8;
    /** Vihjeen yläreunan etäisyys chat-ruudun yläreunasta (Copilotin kaksi riviä ovat tämän yläpuolella). */
    private static final int HINT_TOP_OFFSET = 44;

    private final Client client;
    private final FlippingHelperPlugin plugin;
    private final MouseManager mouseManager;

    private volatile Rectangle lastBounds = new Rectangle();

    private final MouseAdapter clickAdapter = new MouseAdapter()
    {
        @Override
        public MouseEvent mousePressed(MouseEvent e)
        {
            if (e.getButton() == MouseEvent.BUTTON1 && isInsideHint(e.getPoint()))
            {
                log.debug("Vihjerivi klikattu kohdassa ({}, {})", e.getPoint().x, e.getPoint().y);
                plugin.injectActiveValueToChatInput();
                e.consume();
            }
            return e;
        }
    };

    @Inject
    public FlipSuggestionOverlay(Client client, FlippingHelperPlugin plugin, MouseManager mouseManager)
    {
        this.client = client;
        this.plugin = plugin;
        this.mouseManager = mouseManager;
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
    }

    private boolean isInsideHint(Point p)
    {
        Rectangle bounds = this.lastBounds;
        if (p == null || bounds == null || bounds.width <= 0 || bounds.height <= 0)
        {
            return false;
        }
        return bounds.contains(p);
    }

    public void registerMouse()
    {
        mouseManager.registerMouseListener(clickAdapter);
    }

    public void unregisterMouse()
    {
        mouseManager.unregisterMouseListener(clickAdapter);
    }

    @Override
    public Dimension render(Graphics2D graphics)
    {
        String text = plugin.getInputHint();
        Widget chatbox = client.getWidget(InterfaceID.CHATBOX, 0);
        if (text == null || chatbox == null || chatbox.isHidden())
        {
            this.lastBounds = new Rectangle();
            return null;
        }
        Rectangle bounds = chatbox.getBounds();
        if (bounds == null || bounds.width <= 0 || bounds.height <= 0)
        {
            this.lastBounds = new Rectangle();
            return null;
        }

        graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        graphics.setFont(FontManager.getRunescapeFont());
        FontMetrics fm = graphics.getFontMetrics();
        int width = fm.stringWidth(text);
        int x = bounds.x + HINT_LEFT_OFFSET; // samassa linjassa Copilotin punaisten rivien kanssa (vasen reuna)
        int y = bounds.y + HINT_TOP_OFFSET + fm.getAscent(); // omalla rivillään Copilotin rivien alapuolella

        graphics.setColor(Color.BLACK);
        graphics.drawString(text, x + 1, y + 1);
        graphics.setColor(HINT_COLOR);
        graphics.drawString(text, x, y);

        this.lastBounds = new Rectangle(x, y - fm.getAscent(), width, fm.getHeight());
        return null;
    }
}
