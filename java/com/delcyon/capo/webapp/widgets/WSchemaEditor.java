package com.delcyon.capo.webapp.widgets;

import java.io.StringWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;

import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.schema.SchemaModel;
import com.delcyon.capo.schema.SchemaModel.AttributeDefinition;
import com.delcyon.capo.schema.SchemaModel.ChildDefinition;
import com.delcyon.capo.schema.SchemaModel.ElementDefinition;
import com.delcyon.capo.schema.SchemaModel.Kind;
import com.delcyon.capo.schema.SchemaModel.Problems;

import eu.webtoolkit.jwt.ContentLoading;
import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTabWidget;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;

/**
 * An editor for an XML document with a schema (a {@link SchemaModel}): an Edit tab laid out from the schema - a tree
 * of the document's elements beside a form for the selected one, with a widget per attribute suited to its type, help
 * from the schema's documentation, repeated small elements as editable table rows, and only what the schema allows
 * offered to add - and a Raw tab with the text and help for wherever the cursor is. Problems (types, required values,
 * co-occurrence rules) show on the element they're in as they're made; Save hands over the document's text.
 */
public class WSchemaEditor extends WContainerWidget
{
    private static final String NOT_SET = "(not set)";
    private static final String MUTED = "color: #6c757d;";
    private static final String PROBLEM = "color: #a94442;";

    private final SchemaModel schema;
    private Document document;
    private Problems problems = new Problems();
    private Element selected;
    private boolean unsaved = false;
    private final Set<Element> expanded = Collections.newSetFromMap(new IdentityHashMap<Element, Boolean>());
    private final Map<Element, WText> treeLabels = new IdentityHashMap<Element, WText>();
    private final Map<Element, WText> treeMarkers = new IdentityHashMap<Element, WText>();
    private Consumer<String> saveListener = text -> {};
    /** "element@attribute" -> values the host knows (policy names, say), offered beside the schema's own */
    private final Map<String, java.util.function.Supplier<List<String>>> extraSuggestions = new LinkedHashMap<String, java.util.function.Supplier<List<String>>>();

    private final WTabWidget tabs = new WTabWidget();
    //edit tab
    private final WContainerWidget editTab = new WContainerWidget();
    private final WText problemBadge = new WText("", TextFormat.Plain);
    private final WText unsavedText = new WText("", TextFormat.Plain);
    private final WText status = new WText("", TextFormat.Plain);
    private final WContainerWidget problemList = new WContainerWidget();
    private final WContainerWidget tree = new WContainerWidget();
    private final WContainerWidget detail = new WContainerWidget();
    //raw tab
    private final WContainerWidget rawTab = new WContainerWidget();
    private final WTextArea rawText = new WTextArea();
    private final WText rawHelp = new WText("", TextFormat.XHTML);
    private final WText rawStatus = new WText("", TextFormat.Plain);
    private String rawHelpPath;
    /** the tab the document was last synced to, so a tab change made in code and its event don't sync twice */
    private int syncedTab = 0;

    public WSchemaEditor(SchemaModel schema)
    {
        this.schema = schema;
        addWidget(tabs);
        buildEditTab();
        buildRawTab();
        tabs.addTab(editTab, "Edit", ContentLoading.Eager);
        tabs.addTab(rawTab, "Raw", ContentLoading.Eager);
        tabs.currentChanged().addListener(this, (Integer index) -> switchedTab(index));
    }

    /** loads a document's text; one that won't parse opens on the Raw tab, saying why */
    public void setText(String text)
    {
        rawText.setText(text);
        unsaved = false;
        status.setText("");
        rawStatus.setText("");
        rawHelpPath = null;
        showRawHelp(text, 0);
        if (loadDocument(text))
        {
            syncedTab = 0;
            tabs.setCurrentIndex(0);
        }
        else
        {
            syncedTab = 1;
            tabs.setCurrentIndex(1);
        }
    }

    /**
     * Hides the editor's own Edit / Raw tabs, for a host whose own tabs show one or the other (with showStructure and
     * showText).
     */
    public void setTabsHidden(boolean hidden)
    {
        if (hidden)
        {
            eu.webtoolkit.jwt.WApplication.getInstance().getStyleSheet().addRule(".capo-schema-notabs > ul, .capo-schema-notabs > .nav", "display: none;");
            tabs.addStyleClass("capo-schema-notabs");
        }
        else
        {
            tabs.removeStyleClass("capo-schema-notabs");
        }
    }

    /** shows the structure (the Edit tab), bringing over what was typed on the Raw one */
    public void showStructure()
    {
        tabs.setCurrentIndex(0);
        switchedTab(0);
    }

    /** shows the text (the Raw tab), with what was edited on the Edit one */
    public void showText()
    {
        tabs.setCurrentIndex(1);
        switchedTab(1);
    }

    /** the document's text as it stands, from whichever tab is showing */
    public String getText()
    {
        if (tabs.getCurrentIndex() == 1 || document == null)
        {
            return rawText.getText();
        }
        return serialize();
    }

    /** called with the document's text when Save is clicked */
    public void onSave(Consumer<String> saveListener)
    {
        this.saveListener = saveListener;
    }

    /**
     * Values to suggest for an attribute that only the host knows - the names of the base policies, say - asked for
     * each time the field is shown.
     */
    public void addSuggestions(String elementName, String attributeName, java.util.function.Supplier<List<String>> values)
    {
        extraSuggestions.put(elementName + "@" + attributeName, values);
    }

    /** what happened on Save, shown beside the buttons */
    public void setStatus(String text, boolean problem)
    {
        for (WText statusText : List.of(status, rawStatus))
        {
            statusText.setText(text);
            statusText.setAttributeValue("style", "font-weight: bold; white-space: pre-wrap; margin-left: 10px;" + (problem ? PROBLEM : " color: #3c763d;"));
        }
        if (problem == false)
        {
            unsaved = false;
            updateBadges();
        }
    }

    private void save()
    {
        if (busy.isBusy())
        {
            setStatus("Still " + doing + " - wait for that first.", true);
            return;
        }
        saveListener.accept(getText());
    }

    /** the Edit and Raw tabs' Save buttons: work after a save shows on the first, both wait for it */
    private final List<WPushButton> saveButtons = new java.util.ArrayList<>();
    /** work after a save (sending it somewhere), off the request, so the page says what it's doing */
    private final BusyButtons busy = new BusyButtons(text -> {});
    private String doing = "";

    /**
     * Slow work after a save - sending it to a client, say: the status says what's going on, with the seconds so far,
     * and Save waits, until done gets the answer (or failed the exception).
     */
    public <T> void afterSave(String doing, java.util.concurrent.Callable<T> work, Consumer<T> done, Consumer<Exception> failed)
    {
        this.doing = doing.substring(0, 1).toLowerCase() + doing.substring(1);
        long started = System.currentTimeMillis();
        //the save itself is done: only what follows it is under way
        unsaved = false;
        updateBadges();
        setWorking(doing + "...");
        saveButtons.forEach(button -> button.setDisabled(true));
        busy.run(saveButtons.get(0), doing, work, answer -> {
            saveButtons.forEach(button -> button.setDisabled(false));
            done.accept(answer);
        }, exception -> {
            saveButtons.forEach(button -> button.setDisabled(false));
            failed.accept(exception);
        }, () -> setWorking(doing + "... " + (System.currentTimeMillis() - started) / 1000 + " s"));
    }

    /** something under way after Save, in the status beside the buttons */
    private void setWorking(String text)
    {
        for (WText statusText : List.of(status, rawStatus))
        {
            statusText.setText(text);
            statusText.setAttributeValue("style", "font-weight: bold; white-space: pre-wrap; margin-left: 10px; color: #8a6d3b;");
        }
    }

    // ===================================== tabs =====================================

    private void switchedTab(int index)
    {
        if (index == syncedTab)
        {
            return;
        }
        syncedTab = index;
        if (index == 1 && document != null)
        {
            //edit -> raw: the text of what's been edited
            rawText.setText(serialize());
            rawHelpPath = null;
        }
        else if (index == 0)
        {
            //raw -> edit: what's been typed
            if (loadDocument(rawText.getText()) == false)
            {
                syncedTab = 1;
                tabs.setCurrentIndex(1);
            }
        }
    }

    /** parses text into the Edit tab; false (with the reason on the Raw tab) when it isn't well-formed */
    private boolean loadDocument(String text)
    {
        try
        {
            Document parsed = schema.parse(text);
            stripWhitespace(parsed.getDocumentElement());
            if (schema.definitionOf(parsed.getDocumentElement()) == null)
            {
                rawStatus.setText("The Edit tab doesn't know a <" + parsed.getDocumentElement().getNodeName() + "> document; edit it here.");
                rawStatus.setAttributeValue("style", "font-weight: bold; margin-left: 10px;" + PROBLEM);
                document = null;
                return false;
            }
            document = parsed;
            expanded.clear();
            expandByDefault(document.getDocumentElement(), 0);
            selected = document.getDocumentElement();
            revalidate();
            rebuildTree();
            showDetail();
            return true;
        }
        catch (Exception exception)
        {
            rawStatus.setText("It isn't well-formed XML, so it can only be edited here: " + exception.getMessage());
            rawStatus.setAttributeValue("style", "font-weight: bold; margin-left: 10px;" + PROBLEM);
            document = null;
            return false;
        }
    }

    /** formatting whitespace goes, so the text comes out evenly indented however much it's edited */
    private void stripWhitespace(Element element)
    {
        NodeList children = element.getChildNodes();
        for (int index = children.getLength() - 1; index >= 0; index--)
        {
            Node child = children.item(index);
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank())
            {
                element.removeChild(child);
            }
            else if (child instanceof Element)
            {
                stripWhitespace((Element) child);
            }
        }
    }

    private String serialize()
    {
        try
        {
            Transformer transformer = TransformerFactory.newDefaultInstance().newTransformer();
            transformer.setOutputProperty(OutputKeys.INDENT, "yes");
            transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
            transformer.setOutputProperty(OutputKeys.ENCODING, "UTF-8");
            StringWriter writer = new StringWriter();
            document.setXmlStandalone(true); //no standalone="no" in the declaration
            transformer.transform(new DOMSource(document), new StreamResult(writer));
            //the JDK puts the declaration and the root on one line
            return writer.toString().replaceFirst("\\?><", "?>\n<");
        }
        catch (Exception exception)
        {
            throw new IllegalStateException("Couldn't write the document out: " + exception.getMessage(), exception);
        }
    }

    // ===================================== the edit tab =====================================

    private void buildEditTab()
    {
        editTab.setMargin(8, Side.Top);
        WContainerWidget toolbar = new WContainerWidget();
        toolbar.setAttributeValue("style", "display: flex; align-items: center; gap: 10px; margin-bottom: 8px;");
        WPushButton saveButton = new WPushButton("Save");
        saveButton.addStyleClass("btn-primary");
        saveButton.clicked().addListener(this, this::save);
        saveButtons.add(saveButton);
        toolbar.addWidget(saveButton);
        problemBadge.clicked().addListener(this, () -> problemList.setHidden(problemList.isHidden() == false));
        toolbar.addWidget(problemBadge);
        unsavedText.setAttributeValue("style", MUTED + " font-style: italic;");
        toolbar.addWidget(unsavedText);
        toolbar.addWidget(status);
        editTab.addWidget(toolbar);
        problemList.setAttributeValue("style", "border: 1px solid #ebccd1; background: #f2dede; padding: 6px 10px; margin-bottom: 8px; max-height: 160px; overflow-y: auto;");
        problemList.setHidden(true);
        editTab.addWidget(problemList);

        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start;");
        tree.setAttributeValue("style", "flex: 0 0 30%; max-height: 640px; overflow: auto; border: 1px solid #ddd; padding: 6px 0; font-size: 13px;");
        detail.setAttributeValue("style", "flex: 1 1 auto; min-width: 0; max-height: 640px; overflow: auto; border: 1px solid #ddd; padding: 10px 14px;");
        row.addWidget(tree);
        row.addWidget(detail);
        editTab.addWidget(row);
    }

    private void expandByDefault(Element element, int depth)
    {
        ElementDefinition definition = schema.definitionOf(element);
        if (definition != null && definition.collapsed == false && depth < 3)
        {
            expanded.add(element);
        }
        for (Element child : elements(element))
        {
            expandByDefault(child, depth + 1);
        }
    }

    // ===================================== validation =====================================

    /** checks the whole document against the schema and shows where the problems are */
    private void revalidate()
    {
        problems = schema.validate(document);
        updateBadges();
        problemList.clear();
        for (String problem : problems.general)
        {
            problemList.addWidget(line(problem, PROBLEM));
        }
        collectProblems(document.getDocumentElement());
        for (Map.Entry<Element, WText> marker : treeMarkers.entrySet())
        {
            int count = problemsUnder(marker.getKey());
            marker.getValue().setText(count == 0 ? "" : " ● " + count);
        }
    }

    private void collectProblems(Element element)
    {
        for (String problem : problems.get(element))
        {
            WText item = new WText(labelOf(element) + ": " + problem, TextFormat.Plain);
            item.setInline(false);
            item.setAttributeValue("style", "cursor: pointer; " + PROBLEM);
            Element target = nodeFor(element);
            item.clicked().addListener(this, () -> select(target));
            problemList.addWidget(item);
        }
        for (Element child : elements(element))
        {
            collectProblems(child);
        }
    }

    private void updateBadges()
    {
        int count = problems.count();
        problemBadge.setText(count == 0 ? "✔ valid" : "⚠ " + count + (count == 1 ? " problem" : " problems") + " (show)");
        problemBadge.setAttributeValue("style", "font-weight: bold; cursor: pointer; " + (count == 0 ? "color: #3c763d;" : PROBLEM));
        unsavedText.setText(unsaved ? "unsaved changes" : "");
    }

    /** problems in an element and everything under it that the tree doesn't show separately */
    private int problemsUnder(Element element)
    {
        int count = problems.get(element).size();
        for (Element child : elements(element))
        {
            if (isRow(child))
            {
                count += problems.get(child).size();
            }
            else if (expanded.contains(element) == false)
            {
                count += problemsUnder(child);
            }
        }
        return count;
    }

    private void changed()
    {
        unsaved = true;
        status.setText("");
        revalidate();
    }

    // ===================================== the tree =====================================

    private void rebuildTree()
    {
        tree.clear();
        treeLabels.clear();
        treeMarkers.clear();
        addTreeNode(tree, document.getDocumentElement(), 0);
        revalidate();
    }

    private void addTreeNode(WContainerWidget parent, Element element, int depth)
    {
        ElementDefinition definition = schema.definitionOf(element);
        List<Element> nodeChildren = new ArrayList<Element>();
        for (Element child : elements(element))
        {
            if (isRow(child) == false)
            {
                nodeChildren.add(child);
            }
        }
        WContainerWidget rowWidget = new WContainerWidget();
        rowWidget.setAttributeValue("style", "padding: 2px 6px 2px " + (6 + depth * 16) + "px; cursor: pointer; white-space: nowrap;" + (element == selected ? " background: #d9edf7;" : ""));
        WText toggle = new WText(nodeChildren.isEmpty() ? "  " : expanded.contains(element) ? "−" : "+", TextFormat.Plain);
        toggle.setAttributeValue("style", "display: inline-block; width: 14px; font-family: monospace; font-weight: bold;");
        toggle.clicked().addListener(this, () -> {
            if (expanded.remove(element) == false)
            {
                expanded.add(element);
            }
            rebuildTree();
        });
        rowWidget.addWidget(toggle);
        WText name = new WText((definition == null ? element.getNodeName() : definition.name) + " ", TextFormat.Plain);
        name.setAttributeValue("style", MUTED + " font-size: 11px;");
        rowWidget.addWidget(name);
        WText label = new WText(labelText(element), TextFormat.Plain);
        rowWidget.addWidget(label);
        treeLabels.put(element, label);
        WText marker = new WText("", TextFormat.Plain);
        marker.setAttributeValue("style", PROBLEM + " font-weight: bold;");
        rowWidget.addWidget(marker);
        treeMarkers.put(element, marker);
        name.clicked().addListener(this, () -> select(element));
        label.clicked().addListener(this, () -> select(element));
        parent.addWidget(rowWidget);
        if (expanded.contains(element))
        {
            for (Element child : nodeChildren)
            {
                addTreeNode(parent, child, depth + 1);
            }
        }
    }

    /** the tree's text for an element: its label without the element's name */
    private String labelText(Element element)
    {
        ElementDefinition definition = schema.definitionOf(element);
        String label = definition == null ? "" : definition.label(element);
        if (definition != null && label.startsWith(definition.name))
        {
            label = label.substring(definition.name.length()).trim();
        }
        return label;
    }

    private String labelOf(Element element)
    {
        String label = labelText(element);
        return element.getNodeName() + (label.isEmpty() ? "" : " " + label);
    }

    private void select(Element element)
    {
        selected = element;
        //its ancestors open, so it shows
        for (Node node = element.getParentNode(); node instanceof Element; node = node.getParentNode())
        {
            expanded.add((Element) node);
        }
        rebuildTree();
        showDetail();
    }

    // ===================================== the detail =====================================

    private void showDetail()
    {
        detail.clear();
        if (selected == null)
        {
            return;
        }
        ElementDefinition definition = schema.definitionOf(selected);
        if (definition == null)
        {
            detail.addWidget(line("The schema doesn't describe <" + selected.getNodeName() + ">; edit it on the Raw tab.", PROBLEM));
            return;
        }
        detail.addWidget(breadcrumb());
        WText heading = new WText("<" + definition.name + "> " + labelText(selected), TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 17px; font-weight: bold; margin: 4px 0;");
        detail.addWidget(heading);
        if (definition.documentation.isEmpty() == false)
        {
            detail.addWidget(line(definition.documentation, MUTED));
        }
        for (SchemaModel.Assertion assertion : definition.assertions)
        {
            detail.addWidget(line("Rule: " + assertion.message, MUTED + " font-style: italic; font-size: 12px;"));
        }
        detail.addWidget(nodeActions());
        WContainerWidget problemBox = new WContainerWidget();
        for (String problem : elementProblems(selected))
        {
            problemBox.addWidget(line("⚠ " + problem, PROBLEM + " font-weight: bold;"));
        }
        detail.addWidget(problemBox);
        detail.addWidget(form(definition));
        for (ChildDefinition child : definition.children.values())
        {
            if ("row".equals(child.element.presentation))
            {
                detail.addWidget(rowTable(child));
            }
        }
        detail.addWidget(contents(definition));
    }

    private WContainerWidget breadcrumb()
    {
        WContainerWidget breadcrumb = new WContainerWidget();
        breadcrumb.setAttributeValue("style", "font-size: 12px; " + MUTED);
        List<Element> path = new ArrayList<Element>();
        for (Node node = selected; node instanceof Element; node = node.getParentNode())
        {
            path.add(0, (Element) node);
        }
        for (int index = 0; index < path.size(); index++)
        {
            Element element = path.get(index);
            WText crumb = new WText(labelOf(element), TextFormat.Plain);
            if (element != selected)
            {
                crumb.setAttributeValue("style", "cursor: pointer; color: #0b62a4;");
                crumb.clicked().addListener(this, () -> select(element));
            }
            breadcrumb.addWidget(crumb);
            if (index < path.size() - 1)
            {
                breadcrumb.addWidget(new WText(" › ", TextFormat.Plain));
            }
        }
        return breadcrumb;
    }

    /** move up / down, duplicate, delete (delete asks again by turning into a confirm button) */
    private WContainerWidget nodeActions()
    {
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 6px 0 10px 0;");
        if (selected == document.getDocumentElement())
        {
            return actions;
        }
        WPushButton up = small("↑ Move up");
        up.clicked().addListener(this, () -> move(selected, -1));
        WPushButton down = small("↓ Move down");
        down.clicked().addListener(this, () -> move(selected, 1));
        WPushButton duplicate = small("Duplicate");
        duplicate.clicked().addListener(this, () -> duplicate(selected));
        Element parent = (Element) selected.getParentNode();
        ElementDefinition parentDefinition = schema.definitionOf(parent);
        duplicate.setDisabled(parentDefinition == null || parentDefinition.canAdd(selected.getNodeName(), count(parent, selected.getNodeName())) == false);
        WPushButton delete = small("Delete");
        delete.clicked().addListener(this, () -> {
            if (delete.getText().toString().equals("Delete"))
            {
                delete.setText("Really delete " + labelOf(selected) + "?");
                delete.addStyleClass("btn-danger");
            }
            else
            {
                remove(selected);
            }
        });
        for (WPushButton button : List.of(up, down, duplicate, delete))
        {
            actions.addWidget(button);
        }
        return actions;
    }

    /** the selected element's attributes, grouped (ungrouped first) and ordered as the schema says */
    private WContainerWidget form(ElementDefinition definition)
    {
        WContainerWidget form = new WContainerWidget();
        String group = null;
        WContainerWidget groupBody = form;
        for (AttributeDefinition attribute : definition.getAttributesInOrder())
        {
            if (attribute.group.equals(group) == false && attribute.group.isEmpty() == false)
            {
                group = attribute.group;
                groupBody = collapsible(form, group, groupHasValues(definition, group));
            }
            groupBody.addWidget(field(selected, attribute));
        }
        return form;
    }

    private boolean groupHasValues(ElementDefinition definition, String group)
    {
        for (AttributeDefinition attribute : definition.attributes)
        {
            if (attribute.group.equals(group) && selected.hasAttribute(attribute.name))
            {
                return true;
            }
        }
        return false;
    }

    /** a heading with +/- that shows or hides what's under it */
    private WContainerWidget collapsible(WContainerWidget parent, String title, boolean open)
    {
        WText heading = new WText((open ? "− " : "+ ") + title, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; cursor: pointer; margin-top: 10px; border-bottom: 1px solid #eee;");
        WContainerWidget body = new WContainerWidget();
        body.setHidden(open == false);
        heading.clicked().addListener(this, () -> {
            body.setHidden(body.isHidden() == false);
            heading.setText((body.isHidden() ? "+ " : "− ") + title);
        });
        parent.addWidget(heading);
        parent.addWidget(body);
        return body;
    }

    /** one attribute: its label, a widget suited to its type, its problem as it's typed, and its help */
    private WContainerWidget field(Element element, AttributeDefinition attribute)
    {
        WContainerWidget field = new WContainerWidget();
        field.setAttributeValue("style", "margin: 8px 0;");
        WText label = new WText(attribute.label + (attribute.required ? " *" : ""), TextFormat.Plain);
        label.setInline(false);
        label.setAttributeValue("style", "font-weight: bold;");
        field.addWidget(label);
        WText error = new WText("", TextFormat.Plain);
        error.setInline(false);
        error.setAttributeValue("style", PROBLEM + " font-size: 12px;");
        field.addWidget(editor(element, attribute, error, false));
        field.addWidget(error);
        String help = attribute.documentation + (attribute.defaultValue.isEmpty() ? "" : " Default: " + attribute.defaultValue + ".");
        if (help.isBlank() == false)
        {
            field.addWidget(line(help, MUTED + " font-size: 12px;"));
        }
        List<String> suggestions = suggestionsFor(element, attribute);
        if (suggestions.isEmpty() == false && attribute.kind == Kind.STRING)
        {
            WContainerWidget chips = new WContainerWidget();
            chips.setAttributeValue("style", "font-size: 12px; " + MUTED);
            chips.addWidget(new WText("Suggestions: ", TextFormat.Plain));
            for (String suggestion : suggestions)
            {
                WText chip = new WText(suggestion, TextFormat.Plain);
                chip.setAttributeValue("style", "display: inline-block; border: 1px solid #ccc; border-radius: 10px; padding: 0 8px; margin: 2px; cursor: pointer; color: #0b62a4;");
                chip.clicked().addListener(this, () -> {
                    setAttribute(element, attribute, suggestion, error);
                    showDetail();
                });
                chips.addWidget(chip);
            }
            field.addWidget(chips);
        }
        return field;
    }

    /** the widget for an attribute's value: a list of choices, true/false, checkboxes for a list, or text */
    private WContainerWidget editor(Element element, AttributeDefinition attribute, WText error, boolean compact)
    {
        WContainerWidget holder = new WContainerWidget();
        String value = element.getAttribute(attribute.name);
        String widget = attribute.widget.isEmpty() ? (attribute.kind == Kind.ENUMERATION || attribute.kind == Kind.BOOLEAN ? "combo" : attribute.kind == Kind.LIST && attribute.values.isEmpty() == false ? "checkboxes" : attribute.kind == Kind.INTEGER ? "number" : "text") : attribute.widget;
        switch (widget)
        {
            case "combo":
            {
                WComboBox combo = new WComboBox();
                List<String> choices = new ArrayList<String>();
                choices.add(NOT_SET + (attribute.defaultValue.isEmpty() ? "" : " - " + attribute.defaultValue));
                choices.addAll(attribute.kind == Kind.BOOLEAN ? List.of("true", "false") : attribute.values.keySet());
                if (value.isEmpty() == false && choices.contains(value) == false)
                {
                    choices.add(value); //what's there now, though the schema doesn't allow it
                }
                for (String choice : choices)
                {
                    combo.addItem(choice);
                }
                combo.setCurrentIndex(value.isEmpty() ? 0 : choices.indexOf(value));
                combo.activated().addListener(this, (Integer index) -> {
                    setAttribute(element, attribute, index == 0 ? "" : choices.get(index), error);
                });
                holder.addWidget(combo);
                break;
            }
            case "checkboxes":
            {
                Set<String> chosen = new LinkedHashSet<String>(value.isBlank() ? List.of() : List.of(value.trim().split("\\s+")));
                holder.setAttributeValue("style", "display: flex; flex-wrap: wrap; gap: 4px 14px;");
                for (Map.Entry<String, String> choice : attribute.values.entrySet())
                {
                    WCheckBox checkBox = new WCheckBox(choice.getKey());
                    checkBox.setChecked(chosen.contains(choice.getKey()));
                    checkBox.setToolTip(choice.getValue());
                    eu.webtoolkit.jwt.Signal.Listener checkBoxToggled = () -> {
                        if (checkBox.isChecked())
                        {
                            chosen.add(choice.getKey());
                        }
                        else
                        {
                            chosen.remove(choice.getKey());
                        }
                        //in the schema's order
                        List<String> ordered = new ArrayList<String>();
                        for (String key : attribute.values.keySet())
                        {
                            if (chosen.contains(key))
                            {
                                ordered.add(key);
                            }
                        }
                        setAttribute(element, attribute, String.join(" ", ordered), error);
                    };
                    checkBox.checked().addListener(this, checkBoxToggled);
                    checkBox.unChecked().addListener(this, checkBoxToggled);
                    holder.addWidget(checkBox);
                }
                break;
            }
            case "textarea":
            {
                WTextArea area = new WTextArea(value);
                area.setRows(3);
                area.setAttributeValue("style", "width: 100%;");
                area.changed().addListener(this, () -> setAttribute(element, attribute, area.getText(), error));
                holder.addWidget(area);
                break;
            }
            default:
            {
                WLineEdit edit = new WLineEdit(value);
                edit.setPlaceholderText(attribute.placeholder.isEmpty() ? attribute.defaultValue : attribute.placeholder);
                edit.setAttributeValue("style", compact ? "width: 100%;" : widget.equals("number") ? "width: 140px;" : "width: 100%; max-width: 520px;");
                if (widget.equals("number"))
                {
                    edit.setAttributeValue("inputmode", "numeric");
                }
                //checked as it's typed; put into the document when it's done (enter or leaving the field)
                edit.keyWentUp().addListener(this, () -> showError(error, attribute.check(edit.getText())));
                edit.changed().addListener(this, () -> setAttribute(element, attribute, edit.getText(), error));
                holder.addWidget(edit);
                break;
            }
        }
        showError(error, attribute.check(value));
        return holder;
    }

    private void showError(WText error, String problem)
    {
        error.setText(problem == null ? "" : problem);
    }

    /** sets (or, for "", removes) an attribute and checks the document again */
    private void setAttribute(Element element, AttributeDefinition attribute, String value, WText error)
    {
        String trimmed = attribute.kind == Kind.STRING && attribute.widget.equals("textarea") ? value : value.trim();
        if (trimmed.equals(element.getAttribute(attribute.name)) && (trimmed.isEmpty() == element.hasAttribute(attribute.name) == false))
        {
            return;
        }
        if (trimmed.isEmpty())
        {
            element.removeAttributeNS(null, attribute.name);
        }
        else
        {
            element.setAttributeNS(null, attribute.name, trimmed); //namespace-aware, like the parsed ones
        }
        showError(error, attribute.check(trimmed));
        WText label = treeLabels.get(nodeFor(element));
        if (label != null)
        {
            label.setText(labelText(nodeFor(element)));
        }
        changed();
    }

    /** values to offer: the schema's own, and any its XPath finds in the document (criteria set names, say) */
    private List<String> suggestionsFor(Element element, AttributeDefinition attribute)
    {
        Set<String> suggestions = new LinkedHashSet<String>(attribute.suggestions);
        java.util.function.Supplier<List<String>> extra = extraSuggestions.get(element.getNodeName() + "@" + attribute.name);
        if (extra != null)
        {
            try
            {
                suggestions.addAll(extra.get());
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't get suggestions for " + attribute.name, exception);
            }
        }
        if (attribute.suggestFrom.isEmpty() == false)
        {
            try
            {
                NodeList found = (NodeList) XPathFactory.newDefaultInstance().newXPath().evaluate(attribute.suggestFrom, document, XPathConstants.NODESET);
                for (int index = 0; index < found.getLength(); index++)
                {
                    if (found.item(index).getTextContent().isBlank() == false)
                    {
                        suggestions.add(found.item(index).getTextContent().trim());
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't evaluate suggestFrom " + attribute.suggestFrom, exception);
            }
        }
        suggestions.remove(element.getAttribute(attribute.name));
        return new ArrayList<String>(suggestions);
    }

    // ===================================== rows: repeated small children as a table =====================================

    private WContainerWidget rowTable(ChildDefinition child)
    {
        WContainerWidget section = new WContainerWidget();
        List<Element> rows = new ArrayList<Element>();
        for (Element element : elements(selected))
        {
            if (element.getNodeName().equals(child.element.name))
            {
                rows.add(element);
            }
        }
        String title = plural(child.element.name) + " (" + rows.size() + ")";
        WContainerWidget body = collapsible(section, title, rows.isEmpty() == false || hasProblems(rows));
        String documentation = child.element.documentation;
        if (documentation.isEmpty() == false)
        {
            body.addWidget(line(documentation, MUTED + " font-size: 12px;"));
        }
        List<AttributeDefinition> columns = child.element.getAttributesInOrder();
        if (rows.isEmpty() == false)
        {
            WContainerWidget table = new WContainerWidget();
            table.setAttributeValue("style", "display: grid; grid-template-columns: " + "minmax(120px, 2fr) ".repeat(Math.min(1, columns.size())) + "minmax(90px, 1fr) ".repeat(Math.max(0, columns.size() - 1)) + "auto; gap: 4px 8px; align-items: start; margin: 6px 0;");
            for (AttributeDefinition column : columns)
            {
                WText header = new WText(column.label + (column.required ? " *" : ""), TextFormat.Plain);
                header.setAttributeValue("style", "font-weight: bold; font-size: 12px;");
                header.setToolTip(column.documentation);
                table.addWidget(header);
            }
            table.addWidget(new WText("", TextFormat.Plain));
            for (Element row : rows)
            {
                for (AttributeDefinition column : columns)
                {
                    WContainerWidget cell = new WContainerWidget();
                    WText error = new WText("", TextFormat.Plain);
                    error.setInline(false);
                    error.setAttributeValue("style", PROBLEM + " font-size: 11px;");
                    cell.addWidget(editor(row, column, error, true));
                    cell.addWidget(error);
                    table.addWidget(cell);
                }
                WContainerWidget rowActions = new WContainerWidget();
                rowActions.setAttributeValue("style", "white-space: nowrap;");
                WPushButton up = small("↑");
                up.setToolTip("Move up");
                up.clicked().addListener(this, () -> move(row, -1));
                WPushButton down = small("↓");
                down.setToolTip("Move down");
                down.clicked().addListener(this, () -> move(row, 1));
                WPushButton delete = small("✕");
                delete.setToolTip("Delete this " + child.element.name);
                delete.clicked().addListener(this, () -> remove(row));
                rowActions.addWidget(up);
                rowActions.addWidget(down);
                rowActions.addWidget(delete);
                table.addWidget(rowActions);
                for (String problem : elementProblems(row))
                {
                    WText rowProblem = new WText("⚠ " + problem, TextFormat.Plain);
                    rowProblem.setAttributeValue("style", PROBLEM + " font-size: 12px; grid-column: 1 / -1;");
                    table.addWidget(rowProblem);
                }
            }
            body.addWidget(table);
        }
        ElementDefinition definition = schema.definitionOf(selected);
        WPushButton add = small("+ Add " + child.element.name);
        add.setDisabled(definition.canAdd(child.element.name, rows.size()) == false);
        add.clicked().addListener(this, () -> add(selected, child.element, false));
        body.addWidget(add);
        return section;
    }

    private boolean hasProblems(List<Element> elements)
    {
        for (Element element : elements)
        {
            if (problems.get(element).isEmpty() == false)
            {
                return true;
            }
        }
        return false;
    }

    /** the children shown as nodes, to open, and what can be added (only what the schema allows here, how many) */
    private WContainerWidget contents(ElementDefinition definition)
    {
        WContainerWidget section = new WContainerWidget();
        List<ChildDefinition> nodeKinds = new ArrayList<ChildDefinition>();
        for (ChildDefinition child : definition.children.values())
        {
            if ("row".equals(child.element.presentation) == false)
            {
                nodeKinds.add(child);
            }
        }
        if (nodeKinds.isEmpty())
        {
            return section;
        }
        List<Element> nodes = new ArrayList<Element>();
        for (Element element : elements(selected))
        {
            if (isRow(element) == false)
            {
                nodes.add(element);
            }
        }
        WContainerWidget body = collapsible(section, "Contents (" + nodes.size() + ")", true);
        for (Element node : nodes)
        {
            WContainerWidget item = new WContainerWidget();
            item.setAttributeValue("style", "margin: 2px 0;");
            WText link = new WText(labelOf(node), TextFormat.Plain);
            link.setAttributeValue("style", "cursor: pointer; color: #0b62a4;");
            link.clicked().addListener(this, () -> select(node));
            item.addWidget(link);
            int count = problemsUnder(node);
            if (count > 0)
            {
                WText marker = new WText(" ⚠ " + count, TextFormat.Plain);
                marker.setAttributeValue("style", PROBLEM);
                item.addWidget(marker);
            }
            body.addWidget(item);
        }
        WContainerWidget adds = new WContainerWidget();
        adds.setAttributeValue("style", "margin-top: 8px;");
        adds.addWidget(new WText("Add: ", TextFormat.Plain));
        for (ChildDefinition child : nodeKinds)
        {
            WPushButton add = small("+ " + child.element.name);
            add.setToolTip(child.element.documentation);
            add.setDisabled(definition.canAdd(child.element.name, count(selected, child.element.name)) == false);
            add.clicked().addListener(this, () -> add(selected, child.element, true));
            adds.addWidget(add);
        }
        body.addWidget(adds);
        return section;
    }

    // ===================================== structure changes =====================================

    /** adds a child (with its required attributes, empty, for the form to ask for) after the last of its kind */
    private void add(Element parent, ElementDefinition childDefinition, boolean openIt)
    {
        //namespace-aware, as the parsed elements are, or the schema check doesn't know what it is
        Element child = document.createElementNS(null, childDefinition.name);
        for (AttributeDefinition attribute : childDefinition.attributes)
        {
            if (attribute.required)
            {
                child.setAttributeNS(null, attribute.name, "");
            }
        }
        Element last = null;
        for (Element sibling : elements(parent))
        {
            if (sibling.getNodeName().equals(childDefinition.name))
            {
                last = sibling;
            }
        }
        parent.insertBefore(child, last == null ? null : last.getNextSibling());
        expanded.add(parent);
        changed();
        if (openIt)
        {
            select(child);
        }
        else
        {
            rebuildTree();
            showDetail();
        }
    }

    private void remove(Element element)
    {
        Element parent = (Element) element.getParentNode();
        parent.removeChild(element);
        if (selected == element || isUnder(selected, element))
        {
            selected = parent;
        }
        changed();
        rebuildTree();
        showDetail();
    }

    /** swaps an element with its previous (-1) or next (1) sibling element */
    private void move(Element element, int direction)
    {
        Element parent = (Element) element.getParentNode();
        List<Element> siblings = elements(parent);
        int index = siblings.indexOf(element);
        int target = index + direction;
        if (target < 0 || target >= siblings.size())
        {
            return;
        }
        if (direction < 0)
        {
            parent.insertBefore(element, siblings.get(target));
        }
        else
        {
            parent.insertBefore(element, siblings.get(target).getNextSibling());
        }
        changed();
        rebuildTree();
        showDetail();
    }

    private void duplicate(Element element)
    {
        Element copy = (Element) element.cloneNode(true);
        element.getParentNode().insertBefore(copy, element.getNextSibling());
        changed();
        select(copy);
    }

    // ===================================== the raw tab =====================================

    private void buildRawTab()
    {
        rawTab.setMargin(8, Side.Top);
        WContainerWidget toolbar = new WContainerWidget();
        toolbar.setAttributeValue("style", "display: flex; align-items: center; gap: 10px; margin-bottom: 8px;");
        WPushButton saveButton = new WPushButton("Save");
        saveButton.addStyleClass("btn-primary");
        saveButton.clicked().addListener(this, this::save);
        saveButtons.add(saveButton);
        toolbar.addWidget(saveButton);
        eu.webtoolkit.jwt.WMemoryResource schemaFile = new eu.webtoolkit.jwt.WMemoryResource("application/xml");
        schemaFile.setData(schema.getBytes());
        schemaFile.suggestFileName("schema.xsd");
        toolbar.addWidget(new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink(schemaFile), "Download the schema (for an XML editor)"));
        toolbar.addWidget(rawStatus);
        rawTab.addWidget(toolbar);
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start;");
        rawText.setRows(32);
        rawText.setAttributeValue("style", "flex: 1 1 62%; min-width: 0; font-family: monospace; font-size: 12px; white-space: pre; overflow-wrap: normal; overflow-x: auto;");
        rawText.setAttributeValue("spellcheck", "false");
        rawText.keyWentUp().addListener(this, () -> showRawHelp(rawText.getText(), rawText.getCursorPosition()));
        rawText.clicked().addListener(this, () -> showRawHelp(rawText.getText(), rawText.getCursorPosition()));
        row.addWidget(rawText);
        WContainerWidget helpColumn = new WContainerWidget();
        helpColumn.setAttributeValue("style", "flex: 0 0 34%; max-height: 640px; overflow-y: auto; border: 1px solid #ddd; padding: 8px; font-size: 13px; box-sizing: border-box;");
        helpColumn.addWidget(rawHelp);
        row.addWidget(helpColumn);
        rawTab.addWidget(row);
    }

    private void showRawHelp(String text, int cursor)
    {
        List<String> path = schema.describedPathAt(text, cursor);
        ElementDefinition definition = schema.definitionAt(path);
        String pathText = String.join("/", path);
        if (definition == null || pathText.equals(rawHelpPath))
        {
            return;
        }
        rawHelpPath = pathText;
        StringBuilder html = new StringBuilder();
        html.append("<div style='color: #777;'>").append(escape(String.join(" › ", path))).append("</div>");
        html.append("<div style='font-family: monospace; font-weight: bold; font-size: 15px; margin: 4px 0;'>&lt;").append(escape(definition.name)).append("&gt;</div>");
        html.append("<div>").append(escape(definition.documentation)).append("</div>");
        if (definition.attributes.isEmpty() == false)
        {
            html.append("<div style='font-weight: bold; margin-top: 10px;'>Attributes</div>");
            for (AttributeDefinition attribute : definition.getAttributesInOrder())
            {
                html.append("<div style='margin-top: 6px;'><span style='font-family: monospace; font-weight: bold;'>").append(escape(attribute.name)).append("</span>");
                html.append(attribute.required ? " <span style='color: #a94442;'>(required)</span>" : "");
                html.append(attribute.defaultValue.isEmpty() ? "" : " <span style='color: #777;'>default " + escape(attribute.defaultValue) + "</span>");
                html.append("<div style='margin-left: 12px;'>").append(escape(attribute.documentation)).append("</div>");
                if (attribute.values.isEmpty() == false)
                {
                    html.append("<div style='margin-left: 12px;'>");
                    for (Map.Entry<String, String> value : attribute.values.entrySet())
                    {
                        html.append("<div><span style='font-family: monospace;'>").append(escape(value.getKey())).append("</span>").append(value.getValue().isEmpty() ? "" : " - " + escape(value.getValue())).append("</div>");
                    }
                    html.append("</div>");
                }
                else if (attribute.kind == Kind.BOOLEAN)
                {
                    html.append("<div style='margin-left: 12px; font-family: monospace;'>true | false</div>");
                }
                html.append("</div>");
            }
        }
        if (definition.assertions.isEmpty() == false)
        {
            html.append("<div style='font-weight: bold; margin-top: 10px;'>Rules</div>");
            for (SchemaModel.Assertion assertion : definition.assertions)
            {
                html.append("<div style='margin-top: 4px;'>").append(escape(assertion.message)).append("</div>");
            }
        }
        if (definition.children.isEmpty() == false)
        {
            html.append("<div style='font-weight: bold; margin-top: 10px;'>Can hold</div>");
            for (ChildDefinition child : definition.children.values())
            {
                String documentation = child.element.documentation;
                int end = documentation.indexOf(". ");
                html.append("<div style='margin-top: 4px;'><span style='font-family: monospace; font-weight: bold;'>&lt;").append(escape(child.element.name)).append("&gt;</span> ").append(escape(end < 0 ? documentation : documentation.substring(0, end + 1))).append("</div>");
            }
        }
        rawHelp.setText(html.toString());
    }

    // ===================================== small things =====================================

    /** an element's problems, less those already shown under one of its fields */
    private List<String> elementProblems(Element element)
    {
        ElementDefinition definition = schema.definitionOf(element);
        Set<String> fieldProblems = new LinkedHashSet<String>();
        if (definition != null)
        {
            for (AttributeDefinition attribute : definition.attributes)
            {
                String check = attribute.check(element.getAttribute(attribute.name));
                if (check != null)
                {
                    fieldProblems.add(check);
                }
            }
        }
        List<String> shown = new ArrayList<String>();
        for (String problem : problems.get(element))
        {
            if (fieldProblems.contains(problem) == false)
            {
                shown.add(problem);
            }
        }
        return shown;
    }

    /** a row element is shown in its parent's table, not as a node of its own */
    private boolean isRow(Element element)
    {
        ElementDefinition definition = schema.definitionOf(element);
        return definition != null && "row".equals(definition.presentation);
    }

    /** the tree node that shows an element: itself, or for a row its parent */
    private Element nodeFor(Element element)
    {
        Element node = element;
        while (isRow(node) && node.getParentNode() instanceof Element)
        {
            node = (Element) node.getParentNode();
        }
        return node;
    }

    private boolean isUnder(Element element, Element ancestor)
    {
        for (Node node = element; node != null; node = node.getParentNode())
        {
            if (node == ancestor)
            {
                return true;
            }
        }
        return false;
    }

    private List<Element> elements(Element parent)
    {
        List<Element> elements = new ArrayList<Element>();
        NodeList children = parent.getChildNodes();
        for (int index = 0; index < children.getLength(); index++)
        {
            if (children.item(index) instanceof Element)
            {
                elements.add((Element) children.item(index));
            }
        }
        return elements;
    }

    private int count(Element parent, String name)
    {
        int count = 0;
        for (Element element : elements(parent))
        {
            if (element.getNodeName().equals(name))
            {
                count++;
            }
        }
        return count;
    }

    /** "stop" -> "Stops", "removeExclude" -> "Remove excludes", "criteria" -> "Criteria" */
    private String plural(String name)
    {
        String spaced = name.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase();
        String plural = spaced.endsWith("criteria") ? spaced : spaced.endsWith("s") ? spaced + "es" : spaced + "s";
        return Character.toUpperCase(plural.charAt(0)) + plural.substring(1);
    }

    private WText line(String text, String style)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", style + " margin: 2px 0;");
        return line;
    }

    private WPushButton small(String text)
    {
        WPushButton button = new WPushButton(text);
        button.addStyleClass("btn-sm");
        button.setMargin(4, Side.Right);
        return button;
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
