package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WText;

/** a status said in a small coloured chip - always in words, the colour only helps */
public interface Chips
{
    /** look: what it says, its background, its colour */
    default WText chip(String[] look)
    {
        WText chip = new WText(look[0], TextFormat.Plain);
        chip.setAttributeValue("style", "font-size: 11px; padding: 1px 6px; border-radius: 3px; background: " + look[1] + "; color: " + look[2] + "; white-space: nowrap;");
        return chip;
    }

    /** how broad a way is next to what was asked: tighter, as-asked, wider */
    default WText badge(String breadth)
    {
        String[] look = switch (breadth)
        {
            case "tighter" -> new String[] { "tighter", "#dff0d8", "#3c763d" };
            case "wider" -> new String[] { "wider", "#fcf8e3", "#8a6d3b" };
            default -> new String[] { "as asked", "#eeeeee", "#555555" };
        };
        WText badge = chip(look);
        badge.setMargin(6, eu.webtoolkit.jwt.Side.Left);
        return badge;
    }
}
