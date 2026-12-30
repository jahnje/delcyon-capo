package com.delcyon.capo.webapp.widgets;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.tickets.TicketService;
import com.delcyon.capo.tickets.TicketService.Ticket;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WDialog;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;

/**
 * Chores > New ticket…: a ticket opened from wherever you are, about what's shown there. The client (or tag) and the
 * item looked at (a file, a service, a package) come from the page's path and its address, which the ticket keeps as
 * where it was opened from. One text, as in FeatureBase: its first line or sentence is its title.
 */
public class WQuickTicket extends WDialog implements ClientNames
{
    /** a client's page, or a client under a tag: /clients/capo.client.4, /clients/by-tag/el9/capo.client.4 */
    private static final Pattern CLIENT_PATH = Pattern.compile("^/clients/(?:by-tag/[^/]+/)?(capo\\.client\\.\\d+)(?:/.*)?$");
    /** a tag's page: /clients/by-tag/el9 */
    private static final Pattern TAG_PATH = Pattern.compile("^/clients/by-tag/([^/]+)/?$");
    /** the tabs whose item is something on the client a ticket can be about */
    private static final java.util.List<String> ITEM_TABS = java.util.List.of("Files", "Services", "Packages", "Integrity", "Compare", "Configuration", "Compliance", "SELinux", "Run");

    private final CapoWebApplication application;
    private final String client;
    private final String tag;
    private final String about;
    private final String page;

    public WQuickTicket(CapoWebApplication application)
    {
        super("New ticket");
        this.application = application;
        String path = application.getInternalPath() == null ? "" : application.getInternalPath();
        Map<String, String> location = application.location();
        Matcher clientPath = CLIENT_PATH.matcher(path);
        Matcher tagPath = TAG_PATH.matcher(path);
        client = clientPath.matches() ? clientPath.group(1) : "";
        tag = client.isEmpty() && tagPath.matches() ? tagPath.group(1) : "";
        String item = location.getOrDefault("item", "");
        about = client.isEmpty() == false && ITEM_TABS.contains(location.getOrDefault("tab", "")) ? item : "";
        //a ticket's own page isn't somewhere to go back to
        page = path.startsWith("/tickets") ? "" : application.address();
        setClosable(true);
        setResizable(true);
        rejectWhenEscapePressed(true);
        fill();
    }

    private TicketService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getTicketService();
    }

    /** what it'll be about: "Alma10Draft-UEFI-Testing: fwupd", "tag el9", or "" */
    private String context()
    {
        if (client.isEmpty() == false)
        {
            return nameOf(client) + (about.isEmpty() ? "" : ": " + about);
        }
        return tag.isEmpty() ? "" : "tag " + tag;
    }

    private void fill()
    {
        WContainerWidget contents = getContents();
        contents.clear();
        contents.setWidth(new WLength(600));
        WTextArea text = new WTextArea();
        text.setPlaceholderText("what's wrong, or what's to be done - its first line or sentence is its title");
        text.setRows(6);
        text.setWidth(new WLength(570));
        contents.addWidget(text);
        WContainerWidget line = new WContainerWidget();
        line.setMargin(6, eu.webtoolkit.jwt.Side.Top);
        line.addWidget(new WText("Priority ", TextFormat.Plain));
        WComboBox priority = new WComboBox();
        TicketService.PRIORITIES.forEach(priority::addItem);
        priority.setCurrentIndex(TicketService.PRIORITIES.indexOf("normal"));
        priority.setAttributeValue("style", "width: auto; display: inline-block;");
        line.addWidget(priority);
        contents.addWidget(line);
        WCheckBox keep = new WCheckBox();
        String context = context();
        if (context.isEmpty() == false || page.isEmpty() == false)
        {
            keep.setText((context.isEmpty() ? "" : "About " + context + " - ") + (page.isEmpty() ? "" : "opened from " + page));
            keep.setChecked(true);
            keep.setToolTip("Unticked, it's about nothing in particular (change it on the ticket later)");
            keep.setInline(false);
            keep.setMargin(6, eu.webtoolkit.jwt.Side.Top);
            contents.addWidget(keep);
        }
        WText said = new WText("", TextFormat.Plain);
        said.setInline(false);
        contents.addWidget(said);
        WPushButton open = new WPushButton("Open the ticket");
        open.addStyleClass("btn-primary");
        open.clicked().addListener(this, () -> {
            try
            {
                Ticket ticket = new Ticket();
                ticket.description = text.getText();
                ticket.priority = priority.getCurrentText().toString();
                if (keep.isChecked())
                {
                    ticket.client = client;
                    ticket.tag = tag;
                    ticket.about = about;
                    ticket.page = page;
                }
                Ticket opened = service().open(ticket, application.getUserName());
                application.logAction("Opened ticket " + opened.id + ": " + opened.title);
                opened(opened);
            }
            catch (Exception exception)
            {
                said.setText("Couldn't open it: " + exception.getMessage());
                said.setAttributeValue("style", "color: #a94442; margin-top: 4px;");
            }
        });
        getFooter().clear();
        getFooter().addWidget(open);
        WPushButton cancel = new WPushButton("Cancel");
        cancel.clicked().addListener(this, this::reject);
        getFooter().addWidget(cancel);
        text.setFocus();
    }

    /** says it's opened, with a link to it */
    private void opened(Ticket ticket)
    {
        WContainerWidget contents = getContents();
        contents.clear();
        WText done = new WText("Opened " + ticket.id + ": " + ticket.title, TextFormat.Plain);
        done.setInline(false);
        done.setAttributeValue("style", "color: #3c763d; margin-bottom: 6px;");
        contents.addWidget(done);
        eu.webtoolkit.jwt.WAnchor link = new eu.webtoolkit.jwt.WAnchor(new eu.webtoolkit.jwt.WLink("/tickets?tab=Tickets&item=" + ticket.id), "Go to " + ticket.id);
        contents.addWidget(link);
        getFooter().clear();
        WPushButton close = new WPushButton("Close");
        close.clicked().addListener(this, this::accept);
        getFooter().addWidget(close);
    }
}
