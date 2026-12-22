package com.delcyon.capo.webapp.widgets;

import java.util.List;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.documentation.DocumentationService;
import com.delcyon.capo.documentation.DocumentationService.ElementInfo;
import com.delcyon.capo.documentation.DocumentationService.Page;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.JSignal1;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WAnchor;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLink;
import eu.webtoolkit.jwt.WText;

/**
 * Documentation > Manual: Capo's documentation (the original Capo site's pages, kept in the repository under
 * documentation/) with its contents on the left, in the site's order, and the page on the right. The XML Element
 * Reference lists this build's elements, each with its namespaces and attributes from the code and its description.
 * Edit opens the page's file in the repository, where it's changed like any other.
 */
public class WDocumentation extends WContainerWidget
{
    private final MarkdownRenderer renderer = new MarkdownRenderer();
    private final WContainerWidget contents = new WContainerWidget();
    private final WContainerWidget body = new WContainerWidget();
    private final JSignal1<String> follow = new JSignal1<String>(this, "follow") { };
    /** page:&lt;name&gt; or element:&lt;name&gt; */
    private String current = null;
    /** a capo:/path link: the tree, opened there */
    private java.util.function.Consumer<String> openInTree;

    /** what a capo:/path link does: opens the tree at that path (/tasks, /conformance/tests/x.xml) */
    public void setOpenInTree(java.util.function.Consumer<String> openInTree)
    {
        this.openInTree = openInTree;
    }

    public WDocumentation()
    {
        setAttributeValue("style", "display: flex; height: 100%; min-height: 0;");
        contents.setAttributeValue("style", "flex: 0 0 240px; overflow-y: auto; padding: 14px 10px 14px 14px; border-right: 1px solid #e1e4e8; font-size: 13px;");
        body.setAttributeValue("style", "flex: 1 1 auto; overflow-y: auto; padding: 14px 22px; max-width: 980px;");
        addWidget(contents);
        addWidget(body);
        follow.addListener(this, (String target) -> {
            if (target.startsWith("capo:"))
            {
                if (openInTree != null)
                {
                    openInTree.accept(target.substring("capo:".length()));
                }
                return;
            }
            show(target);
        });
        //the page's links to other pages carry data-doc: follow them here rather than leaving the page
        doJavaScript("(function(){var b=" + body.getJsRef() + "; b.addEventListener('click',function(e){var a=e.target.closest?e.target.closest('a[data-doc]'):null; if(a){e.preventDefault(); var t=a.getAttribute('data-doc'); " + follow.createCall("t") + ";}});})();");
        try
        {
            List<Page> pages = service().contents();
            show(pages.isEmpty() ? "page:overview" : "page:" + pages.get(0).name);
        }
        catch (Exception exception)
        {
            failed(exception);
        }
    }

    private DocumentationService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getDocumentationService();
    }

    /** shows page:&lt;name&gt; or element:&lt;name&gt; */
    public void show(String target)
    {
        current = target;
        body.clear();
        try
        {
            String name = target.substring(target.indexOf(':') + 1);
            if (target.startsWith("element:"))
            {
                showElement(name);
            }
            else
            {
                Page page = service().flatten(service().contents()).stream().filter(candidate -> candidate.name.equals(name)).findFirst().orElse(null);
                if (page != null && page.elements)
                {
                    showElements(page);
                }
                else
                {
                    String markdown = service().page(name);
                    editLink(service().pageURI(name), markdown != null);
                    html(markdown == null ? "# " + renderer.escape(page == null ? name : page.title) + "\n\nThere's nothing on this page yet - Edit to write it." : markdown);
                }
            }
            showContents();
        }
        catch (Exception exception)
        {
            failed(exception);
        }
    }

    private void showElements(Page page) throws Exception
    {
        String markdown = service().page(page.name);
        editLink(service().pageURI(page.name), markdown != null);
        html(markdown == null ? "# " + page.title : markdown);
        String cell = "<td style=\"padding: 4px 10px 4px 6px; vertical-align: top;\">";
        StringBuilder table = new StringBuilder("<table style=\"margin-top: 10px; font-size: 13px; border-collapse: collapse; width: 100%;\"><thead><tr style=\"border-bottom: 2px solid #d0d7de; text-align: left;\"><th style=\"padding: 4px 6px;\">Element</th><th style=\"padding: 4px 6px;\">Runs on</th><th style=\"padding: 4px 6px;\">Attributes (required in bold)</th><th></th></tr></thead><tbody>");
        int row = 0;
        for (ElementInfo element : service().elements())
        {
            table.append("<tr style=\"background: ").append(row++ % 2 == 0 ? "#ffffff" : "#f6f8fa").append(";\">").append(cell).append("<a href=\"javascript:void(0)\" data-doc=\"element:").append(renderer.escape(element.name)).append("\">").append(renderer.escape(element.name)).append("</a></td>").append(cell)
                .append(renderer.escape(namespaces(element))).append("</td>").append(cell).append(attributes(element)).append("</td><td style=\"color: #6a737d; white-space: nowrap; padding: 4px 6px; vertical-align: top;\">")
                .append(service().elementDescription(element.name) == null ? "not described yet" : "").append("</td></tr>");
        }
        table.append("</tbody></table>");
        WText text = new WText(table.toString(), TextFormat.UnsafeXHTML);
        text.setInline(false);
        body.addWidget(text);
    }

    private void showElement(String name) throws Exception
    {
        ElementInfo element = service().element(name);
        String description = service().elementDescription(name);
        editLink(service().elementURI(name), description != null);
        StringBuilder html = new StringBuilder("<h2 style=\"font-size: 22px; margin: 0 0 6px 0;\">&lt;").append(renderer.escape(name)).append("/&gt;</h2>");
        if (element == null)
        {
            html.append("<p style=\"color: #8a5d00;\">This build has no ").append(renderer.escape(name)).append(" element.</p>");
        }
        else
        {
            html.append("<p style=\"color: #6a737d; margin: 0 0 10px 0;\">").append(element.runs ? "Runs on: " : "Read when a script loads, on: ").append(renderer.escape(namespaces(element)))
                .append(element.attributes.isEmpty() ? "" : " &#183; attributes: " + attributes(element)).append("</p>");
        }
        WText heading = new WText(html.toString(), TextFormat.UnsafeXHTML);
        heading.setInline(false);
        body.addWidget(heading);
        html(description == null ? "Not described yet - Edit to describe it." : description);
    }

    private String namespaces(ElementInfo element)
    {
        return element.namespaces.isEmpty() ? "either" : String.join(", ", element.namespaces);
    }

    /** an element's attributes, the required ones bold */
    private String attributes(ElementInfo element)
    {
        StringBuilder html = new StringBuilder();
        for (String attribute : element.attributes)
        {
            html.append(html.length() == 0 ? "" : ", ").append(element.required.contains(attribute) ? "<b>" + renderer.escape(attribute) + "</b>" : renderer.escape(attribute));
        }
        return html.toString();
    }

    private void html(String markdown)
    {
        WText text = new WText(renderer.render(markdown), TextFormat.UnsafeXHTML);
        text.setInline(false);
        body.addWidget(text);
    }

    /** Edit: opens the file in the repository (making it first, when the page hasn't one) */
    private void editLink(String uri, boolean exists)
    {
        WAnchor edit = new WAnchor(new WLink(""), "Edit");
        edit.setAttributeValue("style", "float: right; font-size: 12px; margin-left: 12px;");
        edit.setToolTip("Open " + uri.substring("repo:".length()) + " in the repository to change it");
        edit.clicked().addListener(this, () -> {
            try
            {
                if (exists == false)
                {
                    ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).requireEditPath(uri);
                    service().writeBytes(uri, ("Describe it here.\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                WApplication.getInstance().setInternalPath(uri.substring("repo:".length()), true);
            }
            catch (Exception exception)
            {
                failed(exception);
            }
        });
        body.addWidget(edit);
    }

    private void showContents() throws Exception
    {
        contents.clear();
        WText title = new WText("Capo", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-weight: bold; font-size: 15px; margin-bottom: 8px;");
        contents.addWidget(title);
        for (Page page : service().contents())
        {
            entry(page, 0);
        }
    }

    private void entry(Page page, int depth) throws Exception
    {
        link(page.title, "page:" + page.name, depth);
        for (Page child : page.children)
        {
            entry(child, depth + 1);
        }
        //the elements are listed under the reference while it, or one of them, is open
        if (page.elements && current != null && (current.equals("page:" + page.name) || current.startsWith("element:")))
        {
            for (ElementInfo element : service().elements())
            {
                link(element.name, "element:" + element.name, depth + 1);
            }
        }
    }

    private void link(String text, String target, int depth)
    {
        WAnchor anchor = new WAnchor(new WLink(""), text);
        boolean selected = target.equals(current);
        anchor.setAttributeValue("style", "display: block; padding: 2px 4px; margin-left: " + (depth * 14) + "px; border-radius: 3px; text-decoration: none;" + (selected ? " background: #257de0; color: #fff; font-weight: bold;" : ""));
        anchor.clicked().addListener(this, () -> show(target));
        contents.addWidget(anchor);
    }

    private void failed(Exception exception)
    {
        CapoApplication.logger.log(Level.WARNING, "couldn't show the documentation", exception);
        WText text = new WText("Couldn't show this: " + exception.getMessage(), TextFormat.Plain);
        text.setInline(false);
        body.addWidget(text);
    }
}
