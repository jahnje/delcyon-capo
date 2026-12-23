package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import com.delcyon.capo.configuration.ConfigurationService.Rule;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WText;

/**
 * Whom a copy rule is for: one client, the clients with any of the checked tags, or every client.
 */
public class WAudienceChooser extends WContainerWidget implements ClientNames
{
    private static final String TAGGED = "the clients tagged (any of):";
    private static final String EVERYONE = "every client";
    private final WComboBox kind = new WComboBox();
    private final WContainerWidget tagBoxes = new WContainerWidget();
    private final List<WCheckBox> checks = new ArrayList<WCheckBox>();
    private final List<String> clients;
    private final List<Runnable> listeners = new ArrayList<Runnable>();

    /**
     * clients: the ones it can be for alone (the first is chosen at first; empty: tags or everyone); tags: every tag
     * there is; checked: the tags checked at first
     */
    public WAudienceChooser(List<String> clients, Collection<String> tags, Collection<String> checked)
    {
        setInline(true);
        this.clients = clients;
        for (String client : clients)
        {
            kind.addItem(nameOf(client));
        }
        if (tags.isEmpty() == false)
        {
            kind.addItem(TAGGED);
        }
        kind.addItem(EVERYONE);
        kind.changed().addListener(this, this::changed);
        addWidget(kind);
        tagBoxes.setInline(false);
        tagBoxes.setMargin(4, Side.Top);
        tagBoxes.setMargin(18, Side.Left);
        for (String tag : tags)
        {
            WCheckBox check = new WCheckBox(tag);
            check.setChecked(checked.contains(tag));
            check.setMargin(10, Side.Right);
            //changed() waits for the box to lose focus; these come with the click
            check.checked().addListener(this, this::changed);
            check.unChecked().addListener(this, this::changed);
            checks.add(check);
            tagBoxes.addWidget(check);
        }
        if (checks.isEmpty() == false)
        {
            WText hint = new WText(" - a client with any of them gets it", TextFormat.Plain);
            hint.setAttributeValue("style", "color: #6c757d; font-size: 12px;");
            tagBoxes.addWidget(hint);
        }
        addWidget(tagBoxes);
        changed();
    }

    /** told whenever the choice changes */
    public void onChange(Runnable listener)
    {
        listeners.add(listener);
    }

    private void changed()
    {
        tagBoxes.setHidden(TAGGED.equals(kind.getCurrentText().toString()) == false);
        listeners.forEach(Runnable::run);
    }

    public boolean isEveryClient()
    {
        return EVERYONE.equals(kind.getCurrentText().toString());
    }

    /** the client chosen alone, or null */
    public String getClient()
    {
        int index = kind.getCurrentIndex();
        return index >= 0 && index < clients.size() ? clients.get(index) : null;
    }

    /** the tags checked, when it's for tagged clients; else none */
    public List<String> getTags()
    {
        List<String> tags = new ArrayList<String>();
        if (TAGGED.equals(kind.getCurrentText().toString()))
        {
            for (WCheckBox check : checks)
            {
                if (check.isChecked())
                {
                    tags.add(check.getText().toString());
                }
            }
        }
        return tags;
    }

    /** for names: "" for every client, the client, or the tags joined with separator (el9+el10) */
    public String getAudience(String separator)
    {
        if (isEveryClient())
        {
            return "";
        }
        return getClient() != null ? getClient() : String.join(separator, getTags());
    }

    /** sets the rule's all, tags and clients; refuses tagged with no tag checked */
    public void applyTo(Rule rule)
    {
        rule.all = isEveryClient();
        rule.tags.clear();
        rule.clients.clear();
        if (getClient() != null)
        {
            rule.clients.add(getClient());
        }
        else if (rule.all == false)
        {
            if (getTags().isEmpty())
            {
                throw new IllegalArgumentException("Check at least one tag for whom it's for");
            }
            rule.tags.addAll(getTags());
        }
    }
}
