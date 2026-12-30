package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import eu.webtoolkit.jwt.WCheckBox;
import java.util.Date;
import java.util.List;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.security.SecurityService;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.tickets.TicketService;
import com.delcyon.capo.tickets.TicketService.Entry;
import com.delcyon.capo.tickets.TicketService.Query;
import com.delcyon.capo.tickets.TicketService.Ticket;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;

/**
 * Tickets: the tree's tickets (all of them), a client's (about it, or a tag it has) or a tag's (about it, or one of
 * its clients). A search by words and field:value, the state (open by default) and whose; the list; a ticket opened
 * below it with its history, to comment on, move to another state, reassign or edit. Seeing them takes Tickets > View;
 * opening and changing them, Tickets > Open and change.
 */
public class WTicketsPanel extends WContainerWidget implements ClientNames, HeadedTables, NavLinks, Located
{
    private static final String TAB = "Tickets";
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText intro = new WText("", TextFormat.Plain);
    private final WLineEdit search = new WLineEdit();
    private final WComboBox state = new WComboBox();
    private final WComboBox whose = new WComboBox();
    private final WPushButton newTicket = new WPushButton("New ticket\u2026");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText count = new WText("", TextFormat.Plain);
    private final WContainerWidget tableBox = new WContainerWidget();
    /** changes the checked tickets at once */
    private final WContainerWidget batchBar = new WContainerWidget();
    /** the tickets checked in the list (those shown only) */
    private final java.util.Set<String> checked = new java.util.LinkedHashSet<String>();
    private final WText checkedCount = new WText("", TextFormat.Plain);
    private final WPushButton changeChecked = new WPushButton("Change the checked");
    private final WContainerWidget form = new WContainerWidget();
    private final WContainerWidget detail = new WContainerWidget();
    /** the client shown (its tickets and its tags'), or null */
    private String clientID;
    /** the tag shown (its tickets and its clients'), or null */
    private String tag;
    /** the ticket open below the list, or null */
    private String openID;

    public WTicketsPanel()
    {
        setMargin(12);
        setOverflow(eu.webtoolkit.jwt.Overflow.Auto);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; font-size: 120%;");
        addWidget(heading);
        intro.setInline(false);
        intro.setAttributeValue("style", "color: #666; margin: 4px 0 8px 0; max-width: 1100px;");
        addWidget(intro);
        WContainerWidget bar = new WContainerWidget();
        search.setPlaceholderText("words, \"a phrase\", state:waiting assigned:pat client:gateway tag:el9 priority:high by:pat");
        search.setWidth(new WLength(520));
        search.setToolTip("Every word has to be there (a \"quoted phrase\" whole) - in its title, description, comments, what it's about and who has it; field:value narrows by state, priority, assigned (a user or role; none), client (id or hostname), tag, by (who opened it) or id");
        search.enterPressed().addListener(this, this::showList);
        search.textInput().addListener(this, this::showList);
        state.addItem("Active (new, open or waiting)");
        state.addItem("All");
        TicketService.STATES.forEach(state::addItem);
        state.changed().addListener(this, this::showList);
        whose.addItem("Anyone's");
        whose.addItem("Mine (me, or a role of mine)");
        whose.changed().addListener(this, this::showList);
        newTicket.setToolTip("Open a ticket" + " - about this client, tag, or anything");
        newTicket.clicked().addListener(this, this::showForm);
        for (eu.webtoolkit.jwt.WWidget widget : List.of(search, state, whose, newTicket))
        {
            widget.setMargin(6, Side.Right);
            bar.addWidget(widget);
        }
        addWidget(bar);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0;");
        addWidget(message);
        form.setHidden(true);
        form.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin: 6px 0; max-width: 1100px;");
        addWidget(form);
        count.setInline(false);
        count.setAttributeValue("style", "color: #666; margin: 6px 0 4px 0;");
        addWidget(count);
        batchBar.setHidden(true);
        batchBar.setAttributeValue("style", "margin: 4px 0 6px 0;");
        addWidget(batchBar);
        //only the table scrolls
        tableBox.setAttributeValue("style", "max-height: 420px; overflow: auto; max-width: 1300px;");
        addWidget(tableBox);
        detail.setHidden(true);
        detail.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; margin-top: 10px; max-width: 1100px;");
        addWidget(detail);
    }

    private TicketService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getTicketService();
    }

    private SecurityService security()
    {
        try
        {
            return ((CapoServer) CapoApplication.getApplication()).getSecurityService();
        }
        catch (Exception exception)
        {
            throw new IllegalStateException("The server's security isn't there: " + exception.getMessage(), exception);
        }
    }

    private String me()
    {
        return WApplication.getInstance() instanceof CapoWebApplication application && application.getUserName() != null ? application.getUserName() : "";
    }

    private boolean mayChange()
    {
        return security().actorMay(Permission.TICKETS_CHANGE, null);
    }

    /** whether this page's user may see tickets: the tab shows only then */
    public boolean maySee()
    {
        try
        {
            return security().actorMay(Permission.TICKETS_VIEW, null);
        }
        catch (Exception exception)
        {
            return false;
        }
    }

    /** every ticket (null, null), a client's or a tag's */
    public void setScope(String clientID, String tag)
    {
        boolean changed = java.util.Objects.equals(clientID, this.clientID) == false || java.util.Objects.equals(tag, this.tag) == false;
        this.clientID = clientID;
        this.tag = tag;
        if (changed)
        {
            openID = null;
            form.setHidden(true);
            detail.setHidden(true);
            message.setText("");
        }
    }

    /** how many open tickets there are here: for the tab's name */
    public int openCount()
    {
        try
        {
            return service().search(query(TicketService.ACTIVE, "")).size();
        }
        catch (Exception exception)
        {
            return 0;
        }
    }

    public void load()
    {
        heading.setText(clientID != null ? "Tickets about " + nameOf(clientID) : tag != null ? "Tickets about tag " + tag : "Tickets");
        intro.setText((clientID != null ? "About it, something on it, or a tag it has. " : tag != null ? "About the tag, or one of its clients. " : "")
                + "A ticket is an outstanding issue: about a client (and something on it - a file, a service, a package), a tag, or anything; new (not started), open (being worked on), waiting, resolved or closed; assigned to a user, a role, or both. Each keeps its history: comments, state changes, reassignments and edits, by whom and when.");
        newTicket.setHidden(mayChange() == false);
        String asked = requested(TAB, "item");
        if (asked != null)
        {
            openID = asked;
        }
        showList();
        if (openID != null)
        {
            showTicket(openID);
        }
    }

    private Query query(String stateWanted, String text)
    {
        Query query = new Query();
        query.text = text;
        query.state = stateWanted;
        if (clientID != null)
        {
            query.client = clientID;
            query.withItsTags = true;
        }
        if (tag != null)
        {
            query.tag = tag;
            query.withItsClients = true;
        }
        return query;
    }

    private void showList()
    {
        tableBox.clear();
        try
        {
            int index = Math.max(0, state.getCurrentIndex());
            Query query = query(index == 0 ? TicketService.ACTIVE : index == 1 ? "all" : TicketService.STATES.get(index - 2), search.getText());
            if (whose.getCurrentIndex() == 1)
            {
                query.assignedTo = me();
            }
            List<Ticket> found = service().search(query);
            //what's checked is what's shown: a ticket the search or filter hides isn't changed
            checked.retainAll(found.stream().map(ticket -> ticket.id).toList());
            batchBar.setHidden(found.isEmpty() || mayChange() == false);
            if (batchBar.isHidden() == false && batchBar.getCount() == 0)
            {
                fillBatchBar();
            }
            countChecked();
            count.setText(found.isEmpty() ? "No " + (index == 0 ? "active " : "") + "tickets" + (index > 1 ? " " + state.getCurrentText() : "") + " here" + (search.getText().isBlank() ? "." : " match that.") : found.size() + " ticket" + (found.size() == 1 ? "" : "s") + ", most recently changed first.");
            if (found.isEmpty())
            {
                return;
            }
            WTable table = headed();
            table.addStyleClass("table table-condensed");
            boolean checks = mayChange();
            int first = checks ? 1 : 0;
            if (checks)
            {
                header(table, "", "Ticket", "Title", "State", "Priority", "About", "Assigned to", "Opened", "Changed");
            }
            else
            {
                header(table, "Ticket", "Title", "State", "Priority", "About", "Assigned to", "Opened", "Changed");
            }
            List<WCheckBox> boxes = new ArrayList<WCheckBox>();
            int row = 1;
            for (Ticket ticket : found)
            {
                if (checks)
                {
                    WCheckBox check = new WCheckBox();
                    check.setChecked(checked.contains(ticket.id));
                    check.setToolTip("Check " + ticket.id + " to change it with the others checked");
                    check.checked().addListener(this, () -> {
                        checked.add(ticket.id);
                        countChecked();
                    });
                    check.unChecked().addListener(this, () -> {
                        checked.remove(ticket.id);
                        countChecked();
                    });
                    boxes.add(check);
                    table.getElementAt(row, 0).addWidget(check);
                }
                table.getElementAt(row, first).addWidget(navLink(ticket.id, "Open " + ticket.id + " below", () -> showTicket(ticket.id)));
                table.getElementAt(row, first + 1).addWidget(new WText(ticket.title, TextFormat.Plain));
                WText stateText = new WText(ticket.state, TextFormat.Plain);
                stateText.setAttributeValue("style", stateStyle(ticket));
                table.getElementAt(row, first + 2).addWidget(stateText);
                WText priority = new WText(ticket.priority, TextFormat.Plain);
                priority.setAttributeValue("style", ticket.priority.equals("urgent") ? "color: #a94442; font-weight: bold;" : ticket.priority.equals("high") ? "color: #a94442;" : "");
                table.getElementAt(row, first + 3).addWidget(priority);
                table.getElementAt(row, first + 4).addWidget(new WText(about(ticket), TextFormat.Plain));
                table.getElementAt(row, first + 5).addWidget(new WText(ticket.assignee().isEmpty() ? "-" : ticket.assignee(), TextFormat.Plain));
                table.getElementAt(row, first + 6).addWidget(new WText(time(ticket.opened) + " " + ticket.openedBy, TextFormat.Plain));
                table.getElementAt(row, first + 7).addWidget(new WText(time(ticket.changed), TextFormat.Plain));
                cells(table, row, first + 8);
                row++;
            }
            if (checks)
            {
                WCheckBox all = new WCheckBox();
                all.setToolTip("Check every ticket shown");
                all.setChecked(checked.containsAll(found.stream().map(ticket -> ticket.id).toList()));
                all.checked().addListener(this, () -> {
                    found.forEach(ticket -> checked.add(ticket.id));
                    boxes.forEach(box -> box.setChecked(true));
                    countChecked();
                });
                all.unChecked().addListener(this, () -> {
                    found.forEach(ticket -> checked.remove(ticket.id));
                    boxes.forEach(box -> box.setChecked(false));
                    countChecked();
                });
                table.getElementAt(0, 0).addWidget(all);
            }
            tableBox.addWidget(table);
        }
        catch (Exception exception)
        {
            count.setText("Couldn't list the tickets: " + exception.getMessage());
        }
    }

    private void countChecked()
    {
        //the same width whatever the count, so the bar doesn't move under the pointer as tickets are checked
        checkedCount.setText("Checked: " + checked.size());
        changeChecked.setEnabled(checked.isEmpty() == false);
    }

    /** the bar that changes the checked tickets: a state, priority, assignee and comment - each left as is unless chosen; made once */
    private void fillBatchBar()
    {
        checkedCount.setMargin(6, Side.Right);
        checkedCount.setAttributeValue("style", "display: inline-block; min-width: 90px;");
        checkedCount.setToolTip("Check tickets in the list to change several at once");
        batchBar.addWidget(checkedCount);
        WComboBox newState = new WComboBox();
        newState.addItem("(state as is)");
        TicketService.STATES.forEach(newState::addItem);
        WComboBox newPriority = new WComboBox();
        newPriority.addItem("(priority as is)");
        TicketService.PRIORITIES.forEach(newPriority::addItem);
        WComboBox newUser = new WComboBox();
        newUser.addItem("(user as is)");
        newUser.addItem("(no user)");
        users().forEach(newUser::addItem);
        WComboBox newRole = new WComboBox();
        newRole.addItem("(role as is)");
        newRole.addItem("(no role)");
        roles().forEach(newRole::addItem);
        WLineEdit comment = new WLineEdit();
        comment.setPlaceholderText("a comment on each (optional)");
        comment.setWidth(new WLength(240));
        changeChecked.setToolTip("Sets what's chosen on every checked ticket, each change in its history");
        for (eu.webtoolkit.jwt.WWidget widget : List.of(newState, newPriority, newUser, newRole, comment, changeChecked))
        {
            widget.setMargin(6, Side.Right);
            widget.setAttributeValue("style", "width: auto; display: inline-block;" + (widget == comment ? " width: 240px;" : ""));
            batchBar.addWidget(widget);
        }
        changeChecked.clicked().addListener(this, () -> {
            TicketService.Change change = new TicketService.Change();
            change.state = newState.getCurrentIndex() <= 0 ? null : newState.getCurrentText().toString();
            change.priority = newPriority.getCurrentIndex() <= 0 ? null : newPriority.getCurrentText().toString();
            change.user = newUser.getCurrentIndex() <= 0 ? null : newUser.getCurrentIndex() == 1 ? "" : newUser.getCurrentText().toString();
            change.role = newRole.getCurrentIndex() <= 0 ? null : newRole.getCurrentIndex() == 1 ? "" : newRole.getCurrentText().toString();
            change.comment = comment.getText();
            if (checked.isEmpty())
            {
                say("Check the tickets to change first", false);
                return;
            }
            try
            {
                List<String> ids = new ArrayList<String>(checked);
                service().batch(ids, change, me());
                say("Changed " + String.join(", ", ids), true);
                comment.setText("");
                //they stay checked while they're shown; one the change took out of the list isn't checked any more
                showList();
                if (openID != null && ids.contains(openID))
                {
                    showTicket(openID);
                }
            }
            catch (Exception exception)
            {
                say("Couldn't change them: " + exception.getMessage(), false);
            }
        });
    }

    private String stateStyle(Ticket ticket)
    {
        return switch (ticket.state)
        {
            case "new" -> "color: #0b62a4; font-weight: bold;";
            case "open" -> "color: #3c763d; font-weight: bold;";
            case "waiting" -> "color: #8a6d3b; font-weight: bold;";
            default -> "color: #6c757d;";
        };
    }

    /** what it's about: "gateway.gal: /etc/postfix/main.cf", "tag el9", or "-" */
    private String about(Ticket ticket)
    {
        List<String> parts = new ArrayList<String>();
        if (ticket.client.isEmpty() == false)
        {
            parts.add(nameOf(ticket.client) + (ticket.about.isEmpty() ? "" : ": " + ticket.about));
        }
        else if (ticket.about.isEmpty() == false)
        {
            parts.add(ticket.about);
        }
        if (ticket.tag.isEmpty() == false)
        {
            parts.add("tag " + ticket.tag);
        }
        return parts.isEmpty() ? "-" : String.join(", ", parts);
    }

    private String time(long time)
    {
        return time == 0 ? "" : new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(time));
    }

    private void say(String text, boolean worked)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0; color: " + (worked ? "#3c763d" : "#a94442") + ";");
    }

    // ===================================== choosing =====================================

    /** clients to choose from: none, then those this user can see */
    private WClientCombo clientChooser(String chosen)
    {
        WClientCombo clients = new WClientCombo();
        clients.addClient("", "(no client)");
        try
        {
            for (String id : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients())
            {
                clients.addClient(id, "");
            }
        }
        catch (Exception exception)
        {
            //just none
        }
        clients.setClientID(chosen == null ? "" : chosen);
        return clients;
    }

    private WComboBox choice(List<String> items, String none, String chosen)
    {
        WComboBox box = new WComboBox();
        box.addItem(none);
        items.forEach(box::addItem);
        int index = items.indexOf(chosen == null ? "" : chosen);
        box.setCurrentIndex(index < 0 ? 0 : index + 1);
        return box;
    }

    private String chosen(WComboBox box)
    {
        return box.getCurrentIndex() <= 0 ? "" : box.getCurrentText().toString();
    }

    private List<String> tags()
    {
        try
        {
            return new ArrayList<String>(((CapoServer) CapoApplication.getApplication()).getReleaseService().listTags());
        }
        catch (Exception exception)
        {
            return List.of();
        }
    }

    private List<String> users()
    {
        List<String> names = new ArrayList<String>();
        security().listUsers().forEach(user -> names.add(user.name));
        return names;
    }

    private List<String> roles()
    {
        List<String> names = new ArrayList<String>();
        security().listRoles().forEach(role -> names.add(role.name));
        return names;
    }

    private WContainerWidget row(String label, eu.webtoolkit.jwt.WWidget... widgets)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Top);
        WText name = new WText(label, TextFormat.Plain);
        name.setAttributeValue("style", "display: inline-block; width: 110px; font-weight: 600;");
        row.addWidget(name);
        for (eu.webtoolkit.jwt.WWidget widget : widgets)
        {
            widget.setMargin(6, Side.Right);
            row.addWidget(widget);
        }
        return row;
    }

    // ===================================== a new one =====================================

    private void showForm()
    {
        form.clear();
        form.setHidden(false);
        form.addWidget(closeLink("Don't open one", () -> form.setHidden(true)));
        WText title = new WText("New ticket", TextFormat.Plain);
        title.setAttributeValue("style", "font-weight: bold;");
        form.addWidget(title);
        WTextArea description = new WTextArea();
        description.setPlaceholderText("what's wrong, or what's to be done - its first line or sentence is its title");
        description.setWidth(new WLength(600));
        description.setRows(5);
        WComboBox priority = new WComboBox();
        TicketService.PRIORITIES.forEach(priority::addItem);
        priority.setCurrentIndex(TicketService.PRIORITIES.indexOf("normal"));
        WClientCombo client = clientChooser(clientID);
        WLineEdit about = new WLineEdit();
        about.setPlaceholderText("on it: a path, a service, a package (optional)");
        about.setWidth(new WLength(340));
        WComboBox tagChoice = choice(tags(), "(no tag)", tag);
        WComboBox user = choice(users(), "(no user)", "");
        WComboBox role = choice(roles(), "(no role)", "");
        WPushButton open = new WPushButton("Open the ticket");
        open.addStyleClass("btn-primary");
        open.clicked().addListener(this, () -> {
            try
            {
                Ticket ticket = new Ticket();
                ticket.description = description.getText();
                ticket.priority = priority.getCurrentText().toString();
                ticket.client = client.getClientID() == null ? "" : client.getClientID();
                ticket.about = about.getText().trim();
                ticket.tag = chosen(tagChoice);
                ticket.assignedUser = chosen(user);
                ticket.assignedRole = chosen(role);
                Ticket opened = service().open(ticket, me());
                say("Opened " + opened.id + ": " + opened.title, true);
                form.setHidden(true);
                showList();
                showTicket(opened.id);
            }
            catch (Exception exception)
            {
                say("Couldn't open it: " + exception.getMessage(), false);
            }
        });
        form.addWidget(row("What", description));
        form.addWidget(row("Priority", priority));
        form.addWidget(row("Client", client, about));
        form.addWidget(row("Tag", tagChoice));
        form.addWidget(row("Assigned to", user, role));
        form.addWidget(row("", open));
        description.setFocus();
    }

    // ===================================== one =====================================

    private void showTicket(String id)
    {
        detail.clear();
        try
        {
            Ticket ticket = service().get(id);
            if (ticket == null)
            {
                detail.setHidden(true);
                openID = null;
                located("item", null);
                say("There's no ticket " + id, false);
                return;
            }
            openID = id;
            located("item", id);
            detail.setHidden(false);
            detail.addWidget(closeLink("Close " + id, () -> {
                detail.setHidden(true);
                openID = null;
                located("item", null);
            }));
            WText title = new WText(ticket.id + ": " + ticket.title, TextFormat.Plain);
            title.setInline(false);
            title.setAttributeValue("style", "font-weight: bold; font-size: 115%;");
            detail.addWidget(title);
            WText facts = new WText(ticket.state + " \u00b7 " + ticket.priority + " priority \u00b7 about " + about(ticket) + " \u00b7 assigned to " + (ticket.assignee().isEmpty() ? "no one" : ticket.assignee()) + " \u00b7 opened " + time(ticket.opened) + " by " + ticket.openedBy, TextFormat.Plain);
            facts.setInline(false);
            facts.setAttributeValue("style", "color: #555; margin: 4px 0;");
            detail.addWidget(facts);
            if (ticket.page.isEmpty() == false)
            {
                //back to where it was opened: a link, as navigation is
                WContainerWidget from = new WContainerWidget();
                from.setAttributeValue("style", "margin: 2px 0 4px 0; color: #555;");
                from.addWidget(new WText("Opened from ", TextFormat.Plain));
                eu.webtoolkit.jwt.WAnchor page = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink(ticket.page), ticket.page);
                page.setToolTip("The page it was opened from");
                from.addWidget(page);
                detail.addWidget(from);
            }
            if (ticket.description.isBlank() == false && ticket.description.strip().equals(ticket.title) == false)
            {
                WText description = new WText(ticket.description, TextFormat.Plain);
                description.setInline(false);
                description.setAttributeValue("style", "white-space: pre-wrap; background: #fff; border: 1px solid #e3e3e3; padding: 6px 8px; margin: 6px 0;");
                detail.addWidget(description);
            }
            WText historyTitle = new WText("History", TextFormat.Plain);
            historyTitle.setInline(false);
            historyTitle.setAttributeValue("style", "font-weight: 600; margin-top: 8px;");
            detail.addWidget(historyTitle);
            for (Entry entry : ticket.history)
            {
                WText line = new WText(time(entry.time) + "  " + entry.by + "  " + label(entry) + (entry.text.isEmpty() ? "" : ": " + entry.text), TextFormat.Plain);
                line.setInline(false);
                line.setAttributeValue("style", "white-space: pre-wrap; padding: 2px 0; border-bottom: 1px solid #eee;" + (entry.kind.equals("comment") ? "" : " color: #666;"));
                detail.addWidget(line);
            }
            if (mayChange())
            {
                actions(ticket);
            }
        }
        catch (Exception exception)
        {
            say("Couldn't show " + id + ": " + exception.getMessage(), false);
        }
    }

    private String label(Entry entry)
    {
        return switch (entry.kind)
        {
            case "opened" -> "opened it";
            case "comment" -> "said";
            case "state" -> "moved it";
            case "assigned" -> "reassigned it";
            case "edited" -> "edited it";
            default -> entry.kind;
        };
    }

    /** comment; another state; reassign; edit */
    private void actions(Ticket ticket)
    {
        WTextArea comment = new WTextArea();
        comment.setWidth(new WLength(600));
        comment.setRows(3);
        comment.setPlaceholderText("a comment, or a note for the state or reassignment");
        WPushButton say = new WPushButton("Comment");
        say.clicked().addListener(this, () -> change("Commented on", () -> service().comment(ticket.id, comment.getText(), me())));
        WComboBox newState = new WComboBox();
        TicketService.STATES.forEach(newState::addItem);
        newState.setCurrentIndex(TicketService.STATES.indexOf(ticket.state));
        WPushButton move = new WPushButton("Change state");
        move.setToolTip("To the state chosen, with the comment box as its note");
        move.clicked().addListener(this, () -> change("Moved", () -> service().setState(ticket.id, newState.getCurrentText().toString(), comment.getText(), me())));
        WComboBox user = choice(users(), "(no user)", ticket.assignedUser);
        WComboBox role = choice(roles(), "(no role)", ticket.assignedRole);
        WPushButton reassign = new WPushButton("Reassign");
        reassign.setToolTip("To the user and role chosen (either, both or no one), with the comment box as its note");
        reassign.clicked().addListener(this, () -> change("Reassigned", () -> service().assign(ticket.id, chosen(user), chosen(role), comment.getText(), me())));
        WPushButton take = new WPushButton("Take it");
        take.setToolTip("Assign it to me (" + me() + "), keeping its role - a new one is open from then");
        take.setHidden(me().equals(ticket.assignedUser));
        //taking a new ticket is starting on it: it's open from then
        take.clicked().addListener(this, () -> change("Took", () -> {
            Ticket taken = service().assign(ticket.id, me(), ticket.assignedRole, comment.getText(), me());
            return taken.state.equals("new") ? service().setState(ticket.id, "open", "", me()) : taken;
        }));
        detail.addWidget(row("", comment));
        detail.addWidget(row("", say));
        detail.addWidget(row("State", newState, move));
        detail.addWidget(row("Assigned to", user, role, reassign, take));
        WContainerWidget editBox = new WContainerWidget();
        editBox.setHidden(true);
        String editLabel = "Edit its title, description, priority or what it's about";
        WText[] editLink = new WText[1];
        editLink[0] = navLink("+ " + editLabel, "Change them; each change goes in its history", () -> {
            editBox.setHidden(editBox.isHidden() == false);
            editLink[0].setText((editBox.isHidden() ? "+ " : "\u2013 ") + editLabel);
        });
        WContainerWidget editRow = new WContainerWidget();
        editRow.setMargin(8, Side.Top);
        editRow.addWidget(editLink[0]);
        detail.addWidget(editRow);
        WLineEdit name = new WLineEdit(ticket.title);
        name.setWidth(new WLength(600));
        WTextArea description = new WTextArea(ticket.description);
        description.setWidth(new WLength(600));
        description.setRows(5);
        WComboBox priority = new WComboBox();
        TicketService.PRIORITIES.forEach(priority::addItem);
        priority.setCurrentIndex(Math.max(0, TicketService.PRIORITIES.indexOf(ticket.priority)));
        WClientCombo client = clientChooser(ticket.client);
        WLineEdit about = new WLineEdit(ticket.about);
        about.setPlaceholderText("on it: a path, a service, a package (optional)");
        about.setWidth(new WLength(340));
        WComboBox tagChoice = choice(tags(), "(no tag)", ticket.tag);
        WPushButton save = new WPushButton("Save");
        save.addStyleClass("btn-primary");
        save.clicked().addListener(this, () -> change("Edited", () -> {
            Ticket changed = new Ticket();
            changed.title = name.getText();
            changed.description = description.getText();
            changed.priority = priority.getCurrentText().toString();
            changed.client = client.getClientID() == null ? "" : client.getClientID();
            changed.about = about.getText();
            changed.tag = chosen(tagChoice);
            return service().edit(ticket.id, changed, me());
        }));
        editBox.addWidget(row("Title", name));
        editBox.addWidget(row("Description", description));
        editBox.addWidget(row("Priority", priority));
        editBox.addWidget(row("Client", client, about));
        editBox.addWidget(row("Tag", tagChoice));
        editBox.addWidget(row("", save));
        detail.addWidget(editBox);
    }

    private void change(String did, java.util.concurrent.Callable<Ticket> work)
    {
        try
        {
            Ticket ticket = work.call();
            say(did + " " + ticket.id, true);
            showList();
            showTicket(ticket.id);
        }
        catch (Exception exception)
        {
            say("Couldn't: " + exception.getMessage(), false);
        }
    }

    @Override
    public void reportLocation()
    {
        if (openID != null)
        {
            located("item", openID);
        }
    }
}
