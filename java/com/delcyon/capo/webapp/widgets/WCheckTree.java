package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WText;

/**
 * A tree of check boxes where ticking a branch picks all of it: what's under it shows ticked and greyed (the branch
 * covers it, those added later too), and a branch with only some of what's under it picked shows part ticked. A branch
 * is picked only by ticking it - ticking each thing under it one by one isn't the branch. The same id may be in more
 * than one place (a server under each of its tags): its boxes go together. Branches open and close with +/-.
 */
public class WCheckTree extends WContainerWidget
{
    /** a box in the tree; one that can't be picked is a heading for what's under it */
    public static class Node
    {
        public final String id;
        public final String label;
        public final String description;
        public final boolean pickable;
        public final List<Node> children = new ArrayList<Node>();
        /** its tooltip, if it says more than its description */
        public String tip;
        /** open to start with */
        public boolean open;

        public Node(String id, String label, String description, boolean pickable)
        {
            this.id = id;
            this.label = label;
            this.description = description;
            this.pickable = pickable;
        }

        public Node add(Node child)
        {
            children.add(child);
            return child;
        }

        /** this and everything under it */
        List<Node> all()
        {
            List<Node> all = new ArrayList<Node>();
            all.add(this);
            children.forEach(child -> all.addAll(child.all()));
            return all;
        }
    }

    /** one place a node is shown: its box, and the nodes above it there */
    private static class Place
    {
        Node node;
        WCheckBox box;
        List<Node> above;
    }

    private final Set<String> picked = new LinkedHashSet<String>();
    private final Map<String, List<Place>> places = new LinkedHashMap<String, List<Place>>();
    private final List<Node> top;
    private Runnable onChange;

    public WCheckTree(List<Node> top, Set<String> picked)
    {
        this.top = top;
        this.picked.addAll(picked);
        addStyleClass("capo-check-tree");
        WApplication application = WApplication.getInstance();
        if (application != null && application.getStyleSheet().isDefined("capo-check-tree") == false)
        {
            //the tree on the left's look: a line down each branch, and one across to each box
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-children", "margin-left: 7px; padding-left: 14px; border-left: 1px solid #c8ccd0;", "capo-check-tree");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-row", "position: relative; padding: 1px 0; white-space: nowrap;");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-children > .capo-tree-node > .capo-tree-row::before", "content: ''; position: absolute; left: -14px; top: 11px; width: 12px; border-top: 1px solid #c8ccd0;");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-toggle", "display: inline-block; width: 16px; text-align: center; cursor: pointer; color: #555; font-family: monospace; user-select: none;");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-leaf", "display: inline-block; width: 16px;");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-about", "color: #888; font-size: 12px; margin-left: 6px;");
            application.getStyleSheet().addRule(".capo-check-tree .capo-tree-heading", "font-weight: bold;");
            application.getStyleSheet().addRule(".capo-check-tree label", "margin: 0; font-weight: normal;");
        }
        for (Node node : top)
        {
            addWidget(draw(node, new ArrayList<Node>()));
        }
        showStates();
    }

    /** told after each change */
    public void setOnChange(Runnable onChange)
    {
        this.onChange = onChange;
    }

    /** what's picked: branches as themselves, nothing under a picked branch */
    public Set<String> getPicked()
    {
        return new LinkedHashSet<String>(picked);
    }

    private WContainerWidget draw(Node node, List<Node> above)
    {
        WContainerWidget container = new WContainerWidget();
        container.addStyleClass("capo-tree-node");
        WContainerWidget row = new WContainerWidget();
        row.addStyleClass("capo-tree-row");
        container.addWidget(row);
        WContainerWidget children = new WContainerWidget();
        children.addStyleClass("capo-tree-children");
        if (node.children.isEmpty())
        {
            row.addWidget(styled(new WText("", TextFormat.Plain), "capo-tree-leaf"));
        }
        else
        {
            boolean open = node.open || node.all().stream().skip(1).anyMatch(below -> picked.contains(below.id));
            WText toggle = new WText(open ? "&minus;" : "+", TextFormat.UnsafeXHTML);
            toggle.addStyleClass("capo-tree-toggle");
            toggle.setToolTip("Open or close " + node.label);
            toggle.clicked().addListener(this, () -> {
                children.setHidden(children.isHidden() == false);
                toggle.setText(children.isHidden() ? "+" : "&minus;");
            });
            row.addWidget(toggle);
            children.setHidden(open == false);
        }
        if (node.pickable)
        {
            WCheckBox box = new WCheckBox(node.label);
            box.setToolTip(node.tip == null ? node.description : node.tip);
            box.checked().addListener(this, () -> pick(node.id, true));
            box.unChecked().addListener(this, () -> pick(node.id, false));
            row.addWidget(box);
            Place place = new Place();
            place.node = node;
            place.box = box;
            place.above = new ArrayList<Node>(above);
            places.computeIfAbsent(node.id, id -> new ArrayList<Place>()).add(place);
        }
        else
        {
            row.addWidget(styled(new WText(node.label, TextFormat.Plain), "capo-tree-heading"));
        }
        if (node.description != null && node.description.isEmpty() == false)
        {
            row.addWidget(styled(new WText(node.description, TextFormat.Plain), "capo-tree-about"));
        }
        if (node.children.isEmpty() == false)
        {
            List<Node> below = new ArrayList<Node>(above);
            below.add(node);
            for (Node child : node.children)
            {
                children.addWidget(draw(child, below));
            }
            container.addWidget(children);
        }
        return container;
    }

    private void pick(String id, boolean pick)
    {
        if (pick)
        {
            picked.add(id);
            //the branch covers them now
            for (Place place : places.getOrDefault(id, List.of()))
            {
                place.node.all().stream().skip(1).forEach(below -> picked.remove(below.id));
            }
        }
        else
        {
            picked.remove(id);
        }
        showStates();
        if (onChange != null)
        {
            onChange.run();
        }
    }

    /** each box: ticked (picked), ticked and greyed (a branch above it, anywhere it's shown, is picked), part ticked, or not */
    private void showStates()
    {
        for (Map.Entry<String, List<Place>> entry : places.entrySet())
        {
            String coveredBy = null;
            boolean somePickedBelow = false;
            for (Place place : entry.getValue())
            {
                for (Node above : place.above)
                {
                    if (picked.contains(above.id))
                    {
                        coveredBy = above.label;
                    }
                }
                somePickedBelow |= place.node.all().stream().skip(1).anyMatch(below -> picked.contains(below.id));
            }
            for (Place place : entry.getValue())
            {
                boolean part = false;
                if (coveredBy != null)
                {
                    place.box.setChecked(true);
                    place.box.setDisabled(true);
                    place.box.setToolTip((place.node.tip == null ? place.node.description : place.node.tip) + "\n(given by " + coveredBy + ", ticked above it)");
                }
                else
                {
                    place.box.setDisabled(false);
                    place.box.setToolTip(place.node.tip == null ? place.node.description : place.node.tip);
                    place.box.setChecked(picked.contains(entry.getKey()));
                    part = picked.contains(entry.getKey()) == false && somePickedBelow;
                }
                //part ticked: the browser's own look for it (a dash), set on the box itself
                place.box.toggleStyleClass("capo-tree-part", part);
                doJavaScript("(function(){var w=" + place.box.getJsRef() + "; if (!w) return; var i=w.tagName==='INPUT'?w:w.querySelector('input'); if (i) i.indeterminate=" + part + ";})();");
            }
        }
    }

    private WText styled(WText text, String styleClass)
    {
        text.addStyleClass(styleClass);
        return text;
    }

    public List<Node> getTop()
    {
        return top;
    }
}
