package com.delcyon.capo.webapp.widgets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MarkdownRendererTest
{
    private final MarkdownRenderer renderer = new MarkdownRenderer();

    @Test
    public void nestedListsCloseInOrder()
    {
        String html = renderer.render("- one\n  - one.a\n  - one.b\n- two\n\nafter");
        assertEquals("<ul style=\"margin: 4px 0 4px 0; padding-left: 22px;\"><li style=\"margin: 2px 0;\">one<ul style=\"margin: 4px 0 4px 0; padding-left: 22px;\"><li style=\"margin: 2px 0;\">one.a</li><li style=\"margin: 2px 0;\">one.b</li></ul></li><li style=\"margin: 2px 0;\">two</li></ul><p style=\"margin: 6px 0 8px 0; line-height: 1.45;\">after</p>", html);
    }

    @Test
    public void everythingIsEscaped()
    {
        String html = renderer.render("<script>alert(1)</script> `<server:copy/>` **<b>**\n\n```\n<server:group name=\"a\"/>\n```");
        assertFalse(html.contains("<script>"));
        assertTrue(html.contains("&lt;script&gt;"));
        assertTrue(html.contains("&lt;server:copy/&gt;</code>"));
        assertTrue(html.contains("&lt;server:group name=&quot;a&quot;/&gt;"));
    }

    @Test
    public void onlyDocumentationAndWebLinks()
    {
        String html = renderer.render("[var](element:var) [site](https://example.com/x) [bad](javascript:alert(1)) [q](page:x\" onclick=\"y)");
        assertTrue(html.contains("data-doc=\"element:var\">var</a>"));
        assertTrue(html.contains("href=\"https://example.com/x\" target=\"_blank\""));
        assertFalse(html.contains("javascript:alert"));
        assertFalse(html.contains("onclick=\""));
    }

    @Test
    public void headings()
    {
        assertTrue(renderer.render("# Title").startsWith("<h2 "));
        assertTrue(renderer.render("## Part").startsWith("<h3 "));
    }
}
