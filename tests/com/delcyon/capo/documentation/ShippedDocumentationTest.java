package com.delcyon.capo.documentation;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** the shipped documentation hangs together: every page has its file, and every link inside goes somewhere */
public class ShippedDocumentationTest
{
    private static final Pattern LINK = Pattern.compile("\\]\\((page|element):([A-Za-z0-9._\\-]+)\\)");

    private String read(String name) throws Exception
    {
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream("defaults/documentation/" + name))
        {
            return inputStream == null ? null : new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private List<String> pages() throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        try (InputStream inputStream = getClass().getClassLoader().getResourceAsStream("defaults/documentation/documentation.xml"))
        {
            NodeList list = factory.newDocumentBuilder().parse(inputStream).getElementsByTagName("page");
            List<String> pages = new ArrayList<>();
            for (int index = 0; index < list.getLength(); index++)
            {
                pages.add(((Element) list.item(index)).getAttribute("name"));
            }
            return pages;
        }
    }

    @Test
    public void everyPageHasItsFile() throws Exception
    {
        for (String page : pages())
        {
            assertNotNull(page + ".md isn't shipped", read(page + ".md"));
        }
    }

    @Test
    public void everyLinkGoesSomewhere() throws Exception
    {
        List<String> pages = pages();
        List<String> files = new ArrayList<>();
        pages.forEach(page -> files.add(page + ".md"));
        for (String file : files)
        {
            String markdown = read(file);
            Matcher matcher = LINK.matcher(markdown);
            while (matcher.find())
            {
                if (matcher.group(1).equals("page"))
                {
                    assertTrue(file + " links to page " + matcher.group(2) + ", which isn't in documentation.xml", pages.contains(matcher.group(2)));
                }
                else
                {
                    assertNotNull(file + " links to element " + matcher.group(2) + ", which isn't described", read("elements/" + matcher.group(2) + ".md"));
                }
            }
            //capo:/path opens the tree there: a shipped place, or a shipped task's or test's file
            Matcher tree = java.util.regex.Pattern.compile("\\]\\(capo:(/[^)]*)\\)").matcher(markdown);
            while (tree.find())
            {
                String path = tree.group(1);
                boolean shipped = path.matches("/(tasks|compliance|configuration|clients|releases|integrity|documentation)/?")
                        || (path.startsWith("/tasks/") && new java.io.File("resources/defaults" + path).exists())
                        || (path.startsWith("/compliance/") && new java.io.File("resources/defaults/conformance" + path.substring("/compliance".length())).exists());
                assertTrue(file + " links to " + path + " in the tree, which capo doesn't ship", shipped);
            }
        }
    }

    @Test
    public void aPageShippedLaterJoinsAnOlderContentsAfterThePageBeforeIt() throws Exception
    {
        DocumentationService service = new DocumentationService();
        List<DocumentationService.Page> theirs = new ArrayList<>(List.of(new DocumentationService.Page("overview", "Overview", false), new DocumentationService.Page("mine", "Mine", false), new DocumentationService.Page("elements", "Elements", true)));
        List<DocumentationService.Page> shipped = List.of(new DocumentationService.Page("overview", "Overview", false), new DocumentationService.Page("tasks", "Tasks", false), new DocumentationService.Page("elements", "Elements", true), new DocumentationService.Page("developer", "Developer", false));
        List<String> names = new ArrayList<>();
        service.withNewPages(theirs, shipped).forEach(page -> names.add(page.name));
        org.junit.Assert.assertEquals(List.of("overview", "tasks", "mine", "elements", "developer"), names);
    }
}
