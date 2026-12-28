package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.WTable;

/**
 * Tables whose first row names their columns: drawn as a real header row (a &lt;thead&gt;), so every data table looks
 * the same and capo-tables.js makes it sortable, its columns movable, resizable and hideable.
 */
public interface HeadedTables
{
    /** a table whose first row is its header */
    default WTable headed()
    {
        WTable table = new WTable();
        table.setHeaderCount(1);
        return table;
    }

    /** its header row, in the look every data table has (sticky as the table scrolls) */
    default void header(WTable table, String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new eu.webtoolkit.jwt.WText(headers[column], eu.webtoolkit.jwt.TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1; white-space: nowrap;");
        }
    }

    /** a data row's cells: padded, striped */
    default void cells(WTable table, int row, int columns)
    {
        String cell = "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + (row % 2 == 0 ? "#f4f6f8" : "#ffffff") + "; vertical-align: top;";
        for (int column = 0; column < columns; column++)
        {
            table.getElementAt(row, column).setAttributeValue("style", cell);
        }
    }
}
