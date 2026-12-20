package com.delcyon.capo.documentation;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.ControlElement;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Capo's documentation, kept in the repository (documentation/): the pages of the original Capo site, in its order
 * and tree (documentation.xml lists them), each a markdown file, and the XML Element Reference - made from this
 * build's elements (their names, namespaces and attributes come from the code) with elements/&lt;name&gt;.md
 * describing each. What ships is copied in the first time, and any page missing later; pages there are never
 * overwritten, so they can be edited.
 */
public class DocumentationService implements RepositoryDocuments
{
    public static final String DOCUMENTATION = "repo:/documentation";
    public static final String ELEMENTS = DOCUMENTATION + "/elements";
    public static final String CONTENTS = "documentation.xml";
    private static final String SHIPPED = "defaults/documentation/";
    /** read when a script is loaded rather than run, so it isn't an element provider, but is documented as one */
    private static final Set<String> LOAD_TIME_ELEMENTS = Set.of("include");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._\\-]+");

    /** a page: its file is &lt;name&gt;.md; the element reference has elements' pages for children */
    public static class Page
    {
        public final String name;
        public final String title;
        public final boolean elements;
        public final List<Page> children = new ArrayList<>();

        Page(String name, String title, boolean elements)
        {
            this.name = name;
            this.title = title;
            this.elements = elements;
        }
    }

    /** an element, as this build has it */
    public static class ElementInfo
    {
        public final String name;
        /** server, client, or both */
        public final List<String> namespaces = new ArrayList<>();
        public final List<String> attributes = new ArrayList<>();
        public final List<String> required = new ArrayList<>();
        /** false for one only documented (include): it's read when a script loads */
        public final boolean runs;

        ElementInfo(String name, boolean runs)
        {
            this.name = name;
            this.runs = runs;
        }
    }

    /** makes /documentation, copying in the shipped pages it hasn't got */
    public void ensureDocumentationNode() throws Exception
    {
        node(DOCUMENTATION);
        node(ELEMENTS);
        shipIfMissing(CONTENTS, DOCUMENTATION + "/" + CONTENTS);
        for (Page page : flatten(contents()))
        {
            if (page.elements == false)
            {
                shipIfMissing(page.name + ".md", DOCUMENTATION + "/" + page.name + ".md");
            }
        }
        shipIfMissing("elements.md", DOCUMENTATION + "/elements.md");
        for (ElementInfo element : elements())
        {
            shipIfMissing("elements/" + element.name + ".md", ELEMENTS + "/" + element.name + ".md");
        }
    }

    private void shipIfMissing(String shipped, String uri) throws Exception
    {
        if (exists(uri))
        {
            return;
        }
        try (InputStream inputStream = DocumentationService.class.getClassLoader().getResourceAsStream(SHIPPED + shipped))
        {
            if (inputStream != null)
            {
                writeBytes(uri, inputStream.readAllBytes());
            }
        }
    }

    /**
     * the pages, in order: the repository's documentation.xml, else the shipped one - and a top level page shipped
     * since the repository's was made (one it doesn't name anywhere) after the shipped page before it
     */
    public List<Page> contents() throws Exception
    {
        List<Page> shipped;
        try (InputStream inputStream = DocumentationService.class.getClassLoader().getResourceAsStream(SHIPPED + CONTENTS))
        {
            shipped = pages(CapoApplication.getDocumentBuilder().parse(inputStream).getDocumentElement());
        }
        Document document = exists(DOCUMENTATION + "/" + CONTENTS) ? readDocument(DOCUMENTATION + "/" + CONTENTS) : null;
        if (document == null)
        {
            return shipped;
        }
        List<Page> pages = pages(document.getDocumentElement());
        return withNewPages(pages, shipped);
    }

    /** pages, with each top level page of shipped it doesn't name added after the shipped page before it */
    List<Page> withNewPages(List<Page> pages, List<Page> shipped)
    {
        java.util.Set<String> named = new java.util.HashSet<>();
        flatten(pages).forEach(page -> named.add(page.name));
        List<Page> merged = new ArrayList<>(pages);
        for (int index = 0; index < shipped.size(); index++)
        {
            Page page = shipped.get(index);
            if (named.contains(page.name))
            {
                continue;
            }
            int at = merged.size();
            for (int before = index - 1; before >= 0; before--)
            {
                String previous = shipped.get(before).name;
                int found = -1;
                for (int position = 0; position < merged.size(); position++)
                {
                    found = merged.get(position).name.equals(previous) ? position : found;
                }
                if (found >= 0)
                {
                    at = found + 1;
                    break;
                }
            }
            merged.add(at, page);
            named.add(page.name);
        }
        return merged;
    }

    private List<Page> pages(Element parent)
    {
        List<Page> pages = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element element && element.getLocalName() != null && element.getLocalName().equals("page") && NAME.matcher(element.getAttribute("name")).matches())
            {
                Page page = new Page(element.getAttribute("name"), element.getAttribute("title").isEmpty() ? element.getAttribute("name") : element.getAttribute("title"), element.getAttribute("elements").equals("true"));
                page.children.addAll(pages(element));
                pages.add(page);
            }
        }
        return pages;
    }

    public List<Page> flatten(List<Page> pages)
    {
        List<Page> all = new ArrayList<>();
        for (Page page : pages)
        {
            all.add(page);
            all.addAll(flatten(page.children));
        }
        return all;
    }

    /** a page's markdown, or null when there's no such page */
    public String page(String name) throws Exception
    {
        return markdown(DOCUMENTATION + "/" + name + ".md", name + ".md");
    }

    /** an element's description, or null when it hasn't one */
    public String elementDescription(String name) throws Exception
    {
        return markdown(ELEMENTS + "/" + name + ".md", "elements/" + name + ".md");
    }

    /** where a page's file is, to edit it */
    public String pageURI(String name)
    {
        return DOCUMENTATION + "/" + name + ".md";
    }

    public String elementURI(String name)
    {
        return ELEMENTS + "/" + name + ".md";
    }

    private String markdown(String uri, String shipped) throws Exception
    {
        if (NAME.matcher(shipped.replace("/", "")).matches() == false)
        {
            return null;
        }
        byte[] content = exists(uri) ? readBytes(uri) : null;
        if (content == null)
        {
            try (InputStream inputStream = DocumentationService.class.getClassLoader().getResourceAsStream(SHIPPED + shipped))
            {
                content = inputStream == null ? null : inputStream.readAllBytes();
            }
        }
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /** this build's elements, by name: what the code has, with their namespaces and attributes */
    public List<ElementInfo> elements()
    {
        TreeMap<String, ElementInfo> elements = new TreeMap<>();
        Set<String> providers = CapoApplication.getAnnotationMap().get(ControlElementProvider.class.getCanonicalName());
        for (String className : providers == null ? Set.<String>of() : providers)
        {
            try
            {
                Class<?> providerClass = Class.forName(className);
                ControlElementProvider provider = providerClass.getAnnotation(ControlElementProvider.class);
                ElementInfo element = new ElementInfo(provider.name(), true);
                if (ControlElement.class.isAssignableFrom(providerClass))
                {
                    ControlElement instance = (ControlElement) providerClass.getDeclaredConstructor().newInstance();
                    for (String namespace : instance.getSupportedNamespaces() == null ? new String[0] : instance.getSupportedNamespaces())
                    {
                        element.namespaces.add(CapoApplication.CLIENT_NAMESPACE_URI.equals(namespace) ? "client" : CapoApplication.SERVER_NAMESPACE_URI.equals(namespace) ? "server" : namespace);
                    }
                    Arrays.stream(instance.getAttributes() == null ? new Enum[0] : instance.getAttributes()).map(Enum::name).forEach(element.attributes::add);
                    Arrays.stream(instance.getRequiredAttributes() == null ? new Enum[0] : instance.getRequiredAttributes()).map(Enum::name).forEach(element.required::add);
                }
                elements.put(element.name, element);
            }
            catch (Throwable throwable)
            {
                CapoApplication.logger.log(Level.FINE, "couldn't describe the element in " + className, throwable);
            }
        }
        for (String name : LOAD_TIME_ELEMENTS)
        {
            ElementInfo element = new ElementInfo(name, false);
            element.namespaces.add("server");
            element.attributes.add("src");
            element.required.add("src");
            elements.putIfAbsent(name, element);
        }
        return new ArrayList<>(elements.values());
    }

    public ElementInfo element(String name)
    {
        return elements().stream().filter(element -> element.name.equals(name)).findFirst().orElse(null);
    }
}
