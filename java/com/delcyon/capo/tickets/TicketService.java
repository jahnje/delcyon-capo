package com.delcyon.capo.tickets;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Tickets: outstanding issues, each about a client (and, if it likes, something on it - a file, a service, a package),
 * a tag, or nothing in particular, in a state (new - not started -, open - being worked on -, waiting, resolved, closed;
 * the first three are active) and assigned to a user or a
 * role. Each is kept in the repository as tickets/T-&lt;n&gt;.xml with its history - who opened it, every comment, state
 * change, reassignment and edit, by whom and when. Searched by words (all of them, "a phrase" whole) in its title,
 * description, comments, what it's about and who has it, and by field:value (state:, priority:, assigned:, client:,
 * tag:, by:).
 */
public class TicketService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String TICKETS = "repo:/tickets";
    /** a ticket's states, in order: new (not started), open (being worked on), waiting - those are active - then the
     * two that are done */
    public static final List<String> STATES = List.of("new", "open", "waiting", "resolved", "closed");
    /** what a search's state can be besides one of STATES: the active ones (new, open, waiting - the default), or all */
    public static final String ACTIVE = "active";
    /** how long a title taken from a description is at most */
    public static final int SUMMARY = 100;
    public static final List<String> PRIORITIES = List.of("low", "normal", "high", "urgent");
    private static final Pattern ID = Pattern.compile("T-(\\d+)");

    /** one entry in a ticket's history */
    public static class Entry
    {
        public long time;
        public String by = "";
        /** opened, comment, state, assigned, edited */
        public String kind = "";
        public String text = "";
    }

    public static class Ticket
    {
        public String id = "";
        public String title = "";
        public String description = "";
        public String state = "new";
        public String priority = "normal";
        /** the client it's about ("" for none) */
        public String client = "";
        /** the tag it's about ("" for none) */
        public String tag = "";
        /** what on the client, or anything else it's about: a path, a service, a package ("" for the client itself) */
        public String about = "";
        /** the page it was opened from - its address, /clients/capo.client.4?tab=Services&item=fwupd - or "" */
        public String page = "";
        public String assignedUser = "";
        public String assignedRole = "";
        public String openedBy = "";
        public long opened;
        public long changed;
        public final List<Entry> history = new ArrayList<Entry>();

        /** new, open or waiting: neither resolved nor closed */
        public boolean isActive()
        {
            return state.equals("resolved") == false && state.equals("closed") == false;
        }

        /** who has it: "pat", "role ops", "pat (ops)" or "" */
        public String assignee()
        {
            if (assignedUser.isEmpty())
            {
                return assignedRole.isEmpty() ? "" : "role " + assignedRole;
            }
            return assignedRole.isEmpty() ? assignedUser : assignedUser + " (" + assignedRole + ")";
        }

        /** its number, for sorting: T-12 is 12 */
        public int number()
        {
            Matcher matcher = ID.matcher(id);
            return matcher.matches() ? Integer.parseInt(matcher.group(1)) : 0;
        }
    }

    /** what a search asks for, beyond its words */
    public static class Query
    {
        /** words, "phrases" and field:value */
        public String text = "";
        /** active (new, open or waiting), all, or one state */
        public String state = ACTIVE;
        /** about this client - or, with withItsTags, one of its tags */
        public String client = "";
        public boolean withItsTags;
        /** about this tag - or, with withItsClients, one of its clients */
        public String tag = "";
        public boolean withItsClients;
        /** assigned to this user, or one of their roles */
        public String assignedTo = "";
        /** most recently changed first (the default), else by number, newest first */
        public boolean byChange = true;
    }

    private final ReleaseService releaseService;
    /** every ticket, read once and kept: they change only through here */
    private final Map<String, Ticket> tickets = new ConcurrentHashMap<String, Ticket>();
    private volatile boolean loaded;

    public TicketService(ReleaseService releaseService)
    {
        this.releaseService = releaseService;
    }

    /** the tickets node, so the tree has it */
    public void start() throws Exception
    {
        node(TICKETS);
    }

    // ===================================== reading =====================================

    private synchronized void load() throws Exception
    {
        if (loaded)
        {
            return;
        }
        for (String name : childNames(TICKETS))
        {
            if (name.endsWith(".xml") == false)
            {
                continue;
            }
            try
            {
                Document document = readDocument(TICKETS + "/" + name);
                if (document != null)
                {
                    Ticket ticket = fromXML(document.getDocumentElement());
                    tickets.put(ticket.id, ticket);
                }
            }
            catch (Exception unreadable)
            {
                CapoApplication.logger.log(java.util.logging.Level.WARNING, "Ticket " + name + " can't be read", unreadable);
            }
        }
        loaded = true;
    }

    /** a ticket, or null */
    public Ticket get(String id) throws Exception
    {
        require(Permission.TICKETS_VIEW, null);
        load();
        return tickets.get(id);
    }

    /** the tickets a query finds */
    public List<Ticket> search(Query query) throws Exception
    {
        require(Permission.TICKETS_VIEW, null);
        load();
        Searched searched = parse(query.text);
        Set<String> clientTags = new LinkedHashSet<String>();
        if (query.client.isEmpty() == false && query.withItsTags)
        {
            clientTags.addAll(releaseService.getTags(query.client));
        }
        Set<String> tagClients = new LinkedHashSet<String>();
        if (query.tag.isEmpty() == false && query.withItsClients)
        {
            tagClients.addAll(releaseService.clientsTagged(query.tag));
        }
        Set<String> roles = rolesOf(query.assignedTo);
        List<Ticket> found = new ArrayList<Ticket>();
        for (Ticket ticket : tickets.values())
        {
            if (query.state.equals(ACTIVE) ? ticket.isActive() == false : query.state.equals("all") == false && query.state.isEmpty() == false && ticket.state.equals(query.state) == false)
            {
                continue;
            }
            if (query.client.isEmpty() == false && ticket.client.equals(query.client) == false && (ticket.tag.isEmpty() || clientTags.contains(ticket.tag) == false))
            {
                continue;
            }
            if (query.tag.isEmpty() == false && ticket.tag.equals(query.tag) == false && (ticket.client.isEmpty() || tagClients.contains(ticket.client) == false))
            {
                continue;
            }
            if (query.assignedTo.isEmpty() == false && ticket.assignedUser.equals(query.assignedTo) == false && (ticket.assignedUser.isEmpty() == false || roles.contains(ticket.assignedRole) == false))
            {
                continue;
            }
            if (searched.matches(ticket, this))
            {
                found.add(ticket);
            }
        }
        found.sort(query.byChange ? Comparator.comparingLong((Ticket ticket) -> ticket.changed).reversed() : Comparator.comparingInt(Ticket::number).reversed());
        return found;
    }

    /** a user's roles, for "assigned to them or a role of theirs" */
    private Set<String> rolesOf(String user)
    {
        com.delcyon.capo.security.SecurityService security = security();
        if (user.isEmpty() || security == null || security.getUser(user) == null)
        {
            return Set.of();
        }
        return security.getUser(user).roles;
    }

    /** a client's hostname, for searching by it */
    public String hostname(String clientID)
    {
        try
        {
            String hostname = releaseService.getHostname(clientID);
            return hostname == null ? "" : hostname;
        }
        catch (Exception unknown)
        {
            return "";
        }
    }

    // ===================================== text search =====================================

    /** a search's text taken apart: words and phrases, and field:value pairs */
    public static class Searched
    {
        public final List<String> words = new ArrayList<String>();
        /** field, value */
        public final List<String[]> fields = new ArrayList<String[]>();

        public boolean matches(Ticket ticket, TicketService service)
        {
            for (String[] field : fields)
            {
                String value = field[1];
                boolean fits = switch (field[0])
                {
                    case "state" -> value.equals(ACTIVE) ? ticket.isActive() : ticket.state.toLowerCase(Locale.ROOT).startsWith(value);
                    case "priority" -> ticket.priority.toLowerCase(Locale.ROOT).startsWith(value);
                    case "assigned", "assignee" -> value.equals("none") ? ticket.assignedUser.isEmpty() && ticket.assignedRole.isEmpty() : ticket.assignedUser.toLowerCase(Locale.ROOT).contains(value) || ticket.assignedRole.toLowerCase(Locale.ROOT).contains(value);
                    case "client" -> ticket.client.toLowerCase(Locale.ROOT).contains(value) || service.hostname(ticket.client).toLowerCase(Locale.ROOT).contains(value);
                    case "tag" -> ticket.tag.toLowerCase(Locale.ROOT).equals(value);
                    case "by", "opened" -> ticket.openedBy.toLowerCase(Locale.ROOT).contains(value);
                    case "id" -> ticket.id.equalsIgnoreCase(value);
                    default -> true;
                };
                if (fits == false)
                {
                    return false;
                }
            }
            if (words.isEmpty())
            {
                return true;
            }
            String text = service.haystack(ticket);
            return words.stream().allMatch(text::contains);
        }
    }

    private static final Pattern TERM = Pattern.compile("(\\w+):(\"[^\"]*\"|\\S+)|\"([^\"]*)\"|(\\S+)");
    private static final Set<String> FIELDS = Set.of("state", "priority", "assigned", "assignee", "client", "tag", "by", "opened", "id");

    /** words, "a phrase" and field:value (state:waiting, assigned:pat, client:gateway, tag:el9, priority:high, by:pat, id:T-3) */
    public Searched parse(String text)
    {
        Searched searched = new Searched();
        Matcher matcher = TERM.matcher(text == null ? "" : text.toLowerCase(Locale.ROOT));
        while (matcher.find())
        {
            if (matcher.group(1) != null && FIELDS.contains(matcher.group(1)))
            {
                searched.fields.add(new String[] { matcher.group(1), matcher.group(2).replace("\"", "") });
            }
            else if (matcher.group(1) != null)
            {
                //not a field: the words as they were
                searched.words.add(matcher.group().replace("\"", ""));
            }
            else if (matcher.group(3) != null)
            {
                if (matcher.group(3).isBlank() == false)
                {
                    searched.words.add(matcher.group(3));
                }
            }
            else
            {
                searched.words.add(matcher.group(4));
            }
        }
        return searched;
    }

    /** everything a ticket's words are looked for in, lower case */
    String haystack(Ticket ticket)
    {
        StringBuilder text = new StringBuilder();
        for (String part : List.of(ticket.id, ticket.title, ticket.description, ticket.about, ticket.client, hostname(ticket.client), ticket.tag, ticket.assignedUser, ticket.assignedRole, ticket.openedBy, ticket.state, ticket.priority))
        {
            text.append(part).append('\n');
        }
        for (Entry entry : ticket.history)
        {
            text.append(entry.text).append(' ').append(entry.by).append('\n');
        }
        return text.toString().toLowerCase(Locale.ROOT);
    }

    // ===================================== changing =====================================

    /** opens a ticket: its title, and whatever else it was given; its id, who opened it and when are given here */
    /** the first bit of a text, as a title: its first line, to its first sentence's end, at most SUMMARY characters (cut
     * at a word, with an ellipsis) */
    public String summary(String text)
    {
        String line = text == null ? "" : text.strip().lines().map(String::strip).filter(one -> one.isEmpty() == false).findFirst().orElse("");
        Matcher end = Pattern.compile("[.?!](\\s|$)").matcher(line);
        if (end.find() && end.start() > 0)
        {
            line = line.substring(0, end.start() + 1);
        }
        if (line.length() > SUMMARY)
        {
            int space = line.lastIndexOf(' ', SUMMARY - 1);
            line = line.substring(0, space > SUMMARY / 2 ? space : SUMMARY - 1).strip() + "\u2026";
        }
        return line;
    }

    public synchronized Ticket open(Ticket ticket, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        load();
        check(ticket);
        int next = tickets.values().stream().mapToInt(Ticket::number).max().orElse(0) + 1;
        for (String name : childNames(TICKETS))
        {
            Matcher matcher = Pattern.compile("T-(\\d+)\\.xml").matcher(name);
            if (matcher.matches())
            {
                next = Math.max(next, Integer.parseInt(matcher.group(1)) + 1);
            }
        }
        ticket.id = "T-" + next;
        ticket.openedBy = by;
        ticket.opened = System.currentTimeMillis();
        ticket.history.clear();
        add(ticket, by, "opened", ticket.assignee().isEmpty() ? "" : "assigned to " + ticket.assignee());
        save(ticket);
        return ticket;
    }

    public synchronized Ticket comment(String id, String text, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        if (text == null || text.isBlank())
        {
            throw new IllegalArgumentException("A comment needs something in it");
        }
        Ticket ticket = existing(id);
        add(ticket, by, "comment", text.strip());
        save(ticket);
        return ticket;
    }

    /** a new state, with a note (or none) */
    public synchronized Ticket setState(String id, String state, String note, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        if (STATES.contains(state) == false)
        {
            throw new IllegalArgumentException("A ticket's state is one of " + String.join(", ", STATES));
        }
        Ticket ticket = existing(id);
        if (ticket.state.equals(state) == false)
        {
            String was = ticket.state;
            ticket.state = state;
            add(ticket, by, "state", was + " \u2192 " + state + (note == null || note.isBlank() ? "" : ": " + note.strip()));
            save(ticket);
        }
        return ticket;
    }

    /** assigned to a user, a role, both ("pat, of ops") or no one */
    public synchronized Ticket assign(String id, String user, String role, String note, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        Ticket ticket = existing(id);
        String was = ticket.assignee();
        ticket.assignedUser = user == null ? "" : user.trim();
        ticket.assignedRole = role == null ? "" : role.trim();
        check(ticket);
        if (was.equals(ticket.assignee()) == false)
        {
            add(ticket, by, "assigned", (was.isEmpty() ? "no one" : was) + " \u2192 " + (ticket.assignee().isEmpty() ? "no one" : ticket.assignee()) + (note == null || note.isBlank() ? "" : ": " + note.strip()));
            save(ticket);
        }
        return ticket;
    }

    /** what a batch does to each ticket: null leaves that as it is */
    public static class Change
    {
        /** a new state, or null */
        public String state;
        /** a new priority, or null */
        public String priority;
        /** a new assigned user ("" for none), or null to keep each one's */
        public String user;
        /** a new assigned role ("" for none), or null to keep each one's */
        public String role;
        /** a comment on each, or "" */
        public String comment = "";

        public boolean isEmpty()
        {
            return state == null && priority == null && user == null && role == null && (comment == null || comment.isBlank());
        }
    }

    /**
     * Several tickets at once: a state, a priority, an assignee and a comment, each said in each one's history as when
     * done to one. Every ticket and value is checked first, so a bad one changes none.
     */
    public synchronized List<Ticket> batch(List<String> ids, Change change, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        if (ids == null || ids.isEmpty())
        {
            throw new IllegalArgumentException("No tickets given");
        }
        if (change == null || change.isEmpty())
        {
            throw new IllegalArgumentException("Nothing to change: give a state, priority, assignee or comment");
        }
        if (change.state != null && STATES.contains(change.state) == false)
        {
            throw new IllegalArgumentException("A ticket's state is one of " + String.join(", ", STATES));
        }
        if (change.priority != null && PRIORITIES.contains(change.priority) == false)
        {
            throw new IllegalArgumentException("A ticket's priority is one of " + String.join(", ", PRIORITIES));
        }
        List<Ticket> checked = new ArrayList<Ticket>();
        for (String id : new java.util.LinkedHashSet<String>(ids))
        {
            Ticket ticket = existing(id);
            if (change.user != null || change.role != null)
            {
                Ticket assigned = copy(ticket);
                assigned.assignedUser = change.user == null ? ticket.assignedUser : change.user.trim();
                assigned.assignedRole = change.role == null ? ticket.assignedRole : change.role.trim();
                check(assigned);
            }
            checked.add(ticket);
        }
        String comment = change.comment == null ? "" : change.comment.strip();
        List<Ticket> done = new ArrayList<Ticket>();
        for (Ticket ticket : checked)
        {
            if (comment.isEmpty() == false)
            {
                comment(ticket.id, comment, by);
            }
            if (change.state != null)
            {
                setState(ticket.id, change.state, "", by);
            }
            if (change.user != null || change.role != null)
            {
                Ticket now = existing(ticket.id);
                assign(ticket.id, change.user == null ? now.assignedUser : change.user, change.role == null ? now.assignedRole : change.role, "", by);
            }
            if (change.priority != null)
            {
                Ticket now = copy(existing(ticket.id));
                now.priority = change.priority;
                edit(ticket.id, now, by);
            }
            done.add(existing(ticket.id));
        }
        return done;
    }

    /** its title, description, priority, and what it's about: each change said in its history */
    public synchronized Ticket edit(String id, Ticket changed, String by) throws Exception
    {
        require(Permission.TICKETS_CHANGE, null);
        Ticket ticket = existing(id);
        List<String> said = new ArrayList<String>();
        if (changed.title.strip().equals(ticket.title) == false)
        {
            said.add("title was \"" + ticket.title + "\"");
        }
        if (changed.description.strip().equals(ticket.description) == false)
        {
            said.add("description changed");
        }
        for (String[] field : new String[][] { { "priority", ticket.priority, changed.priority }, { "client", ticket.client, changed.client }, { "tag", ticket.tag, changed.tag }, { "about", ticket.about, changed.about } })
        {
            if (field[1].equals(field[2].trim()) == false)
            {
                said.add(field[0] + " " + (field[1].isEmpty() ? "none" : field[1]) + " \u2192 " + (field[2].isBlank() ? "none" : field[2].trim()));
            }
        }
        if (said.isEmpty())
        {
            return ticket;
        }
        Ticket edited = copy(ticket);
        edited.title = changed.title.strip();
        edited.description = changed.description.strip();
        edited.priority = changed.priority.trim();
        edited.client = changed.client.trim();
        edited.tag = changed.tag.trim();
        edited.about = changed.about.trim();
        check(edited);
        add(edited, by, "edited", String.join("; ", said));
        save(edited);
        return edited;
    }

    private Ticket existing(String id) throws Exception
    {
        load();
        Ticket ticket = tickets.get(id);
        if (ticket == null)
        {
            throw new IllegalArgumentException("There's no ticket " + id);
        }
        return copy(ticket);
    }

    /** what a ticket has to be: a title, a known state and priority, a known user and role */
    private void check(Ticket ticket)
    {
        ticket.title = ticket.title == null ? "" : ticket.title.strip();
        ticket.description = ticket.description == null ? "" : ticket.description.strip();
        //as in FeatureBase: one text, its first bit the summary
        if (ticket.title.isEmpty())
        {
            ticket.title = summary(ticket.description);
        }
        if (ticket.title.isEmpty())
        {
            throw new IllegalArgumentException("A ticket needs something said about it");
        }
        if (STATES.contains(ticket.state) == false)
        {
            throw new IllegalArgumentException("A ticket's state is one of " + String.join(", ", STATES));
        }
        if (PRIORITIES.contains(ticket.priority) == false)
        {
            throw new IllegalArgumentException("A ticket's priority is one of " + String.join(", ", PRIORITIES));
        }
        com.delcyon.capo.security.SecurityService security = security();
        if (security != null && ticket.assignedUser.isEmpty() == false && security.getUser(ticket.assignedUser) == null)
        {
            throw new IllegalArgumentException("There's no user " + ticket.assignedUser);
        }
        if (security != null && ticket.assignedRole.isEmpty() == false && security.getRole(ticket.assignedRole) == null)
        {
            throw new IllegalArgumentException("There's no role " + ticket.assignedRole);
        }
    }

    private void add(Ticket ticket, String by, String kind, String text)
    {
        Entry entry = new Entry();
        entry.time = System.currentTimeMillis();
        entry.by = by == null ? "" : by;
        entry.kind = kind;
        entry.text = text == null ? "" : text;
        ticket.history.add(entry);
        ticket.changed = entry.time;
    }

    private void save(Ticket ticket) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        document.appendChild(toXML(ticket, document));
        writeDocument(TICKETS + "/" + ticket.id + ".xml", document);
        tickets.put(ticket.id, ticket);
        CapoApplication.logger.log(java.util.logging.Level.INFO, "Ticket " + ticket.id + " (" + ticket.title + "): " + ticket.history.get(ticket.history.size() - 1).kind + " by " + ticket.history.get(ticket.history.size() - 1).by);
    }

    private Ticket copy(Ticket ticket) throws Exception
    {
        return fromXML(toXML(ticket, CapoApplication.getDocumentBuilder().newDocument()));
    }

    // ===================================== XML =====================================

    public Element toXML(Ticket ticket, Document document)
    {
        Element root = document.createElement("ticket");
        root.setAttribute("id", ticket.id);
        root.setAttribute("state", ticket.state);
        root.setAttribute("priority", ticket.priority);
        root.setAttribute("client", ticket.client);
        root.setAttribute("tag", ticket.tag);
        root.setAttribute("about", ticket.about);
        if (ticket.page.isEmpty() == false)
        {
            root.setAttribute("page", ticket.page);
        }
        root.setAttribute("assignedUser", ticket.assignedUser);
        root.setAttribute("assignedRole", ticket.assignedRole);
        root.setAttribute("openedBy", ticket.openedBy);
        root.setAttribute("opened", ticket.opened + "");
        root.setAttribute("changed", ticket.changed + "");
        Element title = document.createElement("title");
        title.setTextContent(ticket.title);
        root.appendChild(title);
        Element description = document.createElement("description");
        description.setTextContent(ticket.description);
        root.appendChild(description);
        for (Entry entry : ticket.history)
        {
            Element element = document.createElement("entry");
            element.setAttribute("time", entry.time + "");
            element.setAttribute("by", entry.by);
            element.setAttribute("kind", entry.kind);
            element.setTextContent(entry.text);
            root.appendChild(element);
        }
        return root;
    }

    public Ticket fromXML(Element root)
    {
        Ticket ticket = new Ticket();
        ticket.id = root.getAttribute("id");
        //"in progress" was a state before "new" came: it is what "open" now means
        String state = root.getAttribute("state");
        ticket.state = state.isEmpty() || state.equals("in progress") ? "open" : state;
        ticket.priority = root.getAttribute("priority").isEmpty() ? "normal" : root.getAttribute("priority");
        ticket.client = root.getAttribute("client");
        ticket.tag = root.getAttribute("tag");
        ticket.about = root.getAttribute("about");
        ticket.page = root.getAttribute("page");
        ticket.assignedUser = root.getAttribute("assignedUser");
        ticket.assignedRole = root.getAttribute("assignedRole");
        ticket.openedBy = root.getAttribute("openedBy");
        ticket.opened = number(root.getAttribute("opened"));
        ticket.changed = number(root.getAttribute("changed"));
        NodeList children = root.getChildNodes();
        for (int index = 0; index < children.getLength(); index++)
        {
            Node child = children.item(index);
            if (child instanceof Element element)
            {
                switch (element.getTagName())
                {
                    case "title" -> ticket.title = element.getTextContent();
                    case "description" -> ticket.description = element.getTextContent();
                    case "entry" -> {
                        Entry entry = new Entry();
                        entry.time = number(element.getAttribute("time"));
                        entry.by = element.getAttribute("by");
                        entry.kind = element.getAttribute("kind");
                        entry.text = element.getTextContent();
                        ticket.history.add(entry);
                    }
                    default -> {
                    }
                }
            }
        }
        return ticket;
    }

    private long number(String text)
    {
        try
        {
            return text.isEmpty() ? 0 : Long.parseLong(text);
        }
        catch (NumberFormatException notANumber)
        {
            return 0;
        }
    }
}
