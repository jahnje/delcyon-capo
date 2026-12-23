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
}
