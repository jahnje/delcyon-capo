package com.delcyon.capo.server;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.jcr.Session;
import javax.jcr.observation.Event;
import javax.jcr.observation.EventIterator;
import javax.jcr.observation.EventListener;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.jackrabbit.CapoJcrServer;

/**
 * Tells the open pages what changed in the repository - whoever changed it: a service, a client checking in, someone
 * saving in the editor. One listener on its own session hears every saved change; they're gathered for a moment and
 * handed to each subscriber together, so a page refreshes once for a burst of writes rather than once for each.
 */
public class RepositoryChanges
{
    /** how long changes are gathered before they're handed on */
    private static final long GATHER_MILLIS = 700;

    /**
     * writes that are only a heartbeat, nothing a page shows changing: each check-in's lastConnectTime (status.xml), and
     * the task manager's bookkeeping every few seconds (task-status.xml)
     */
    private static final Pattern HEARTBEAT = Pattern.compile("^(/clients/[^/]+)?/(status\\.xml|tasks/task-status\\.xml|health/system\\.xml)$");

    /** a client's own nodes: clients/&lt;id&gt;, integrity/clients/&lt;id&gt; (and clients/by-tag/&lt;tag&gt;/&lt;id&gt;) */
    private static final Pattern CLIENT_PATH = Pattern.compile("^/(?:integrity/)?clients/(?:by-tag/[^/]+/)?([^/]+)(?:/.*)?$");

    /** what changed in one gathering: the nodes' paths (a property's change is its node's), and whose saves they were */
    public static class Changes
    {
        private final Set<String> paths;
        /** path to the tags of the sessions that saved it (a page tags its own; services' saves have none) */
        private final java.util.Map<String, Set<String>> savedBy;

        Changes(java.util.Map<String, Set<String>> savedBy)
        {
            this.savedBy = savedBy;
            this.paths = Collections.unmodifiableSet(savedBy.keySet());
        }

        /** whether path was changed by anyone but the page tagged mine - a service, a client, another page */
        public boolean changedElsewhere(String path, String mine)
        {
            Set<String> by = savedBy.get(path);
            if (by == null)
            {
                return false;
            }
            for (String tag : by)
            {
                if (tag == null || tag.equals(mine) == false)
                {
                    return true;
                }
            }
            return false;
        }

        /** the changed nodes' repository paths, /clients/capo.client.6/update.xml say */
        public Set<String> getPaths()
        {
            return paths;
        }

        /** whether anything at or under one of these paths (/releases, /configuration...) changed */
        public boolean touches(String... prefixes)
        {
            for (String path : paths)
            {
                for (String prefix : prefixes)
                {
                    if (path.equals(prefix) || path.startsWith(prefix.endsWith("/") ? prefix : prefix + "/"))
                    {
                        return true;
                    }
                }
            }
            return false;
        }

        /** the clients whose own nodes changed */
        public Set<String> getClients()
        {
            Set<String> clients = new LinkedHashSet<String>();
            for (String path : paths)
            {
                Matcher matcher = CLIENT_PATH.matcher(path);
                if (matcher.matches() && matcher.group(1).startsWith("by-") == false)
                {
                    clients.add(matcher.group(1));
                }
            }
            return clients;
        }

        /** whether this client's own nodes changed */
        public boolean touchesClient(String clientID)
        {
            return clientID != null && getClients().contains(clientID);
        }

        @Override
        public String toString()
        {
            return paths.toString();
        }
    }

    private final List<Consumer<Changes>> subscribers = new CopyOnWriteArrayList<Consumer<Changes>>();
    private final java.util.Map<String, Set<String>> gathered = new java.util.LinkedHashMap<String, Set<String>>();
    private final ScheduledExecutorService handOn = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "repository changes");
        thread.setDaemon(true);
        return thread;
    });
    private Session session;
    private boolean handingOnSoon;

    /**
     * Has subscriber told of each gathering of changes (on this class's own thread: take the page's update lock to
     * change it). Returns what stops it.
     */
    public synchronized Runnable subscribe(Consumer<Changes> subscriber)
    {
        listen();
        subscribers.add(subscriber);
        return () -> subscribers.remove(subscriber);
    }

    /** starts listening, the first time it's needed (the repository is up by then) */
    private void listen()
    {
        if (session != null)
        {
            return;
        }
        try
        {
            session = CapoJcrServer.createSession();
            int types = Event.NODE_ADDED | Event.NODE_REMOVED | Event.NODE_MOVED | Event.PROPERTY_ADDED | Event.PROPERTY_CHANGED | Event.PROPERTY_REMOVED;
            session.getWorkspace().getObservationManager().addEventListener(this::heard, types, "/", true, null, null, false);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't listen for repository changes; pages won't refresh by themselves", exception);
            session = null;
        }
    }

    private void heard(EventIterator events)
    {
        List<String[]> paths = new ArrayList<String[]>();
        while (events.hasNext())
        {
            Event event = events.nextEvent();
            try
            {
                boolean property = event.getType() == Event.PROPERTY_ADDED || event.getType() == Event.PROPERTY_CHANGED || event.getType() == Event.PROPERTY_REMOVED;
                String path = event.getPath();
                if (property)
                {
                    path = path.substring(0, Math.max(1, path.lastIndexOf('/')));
                }
                //a file's content is its jcr:content child: the file changed
                path = path.replaceAll("/jcr:content(/.*)?$", "");
                String tag = null;
                try
                {
                    tag = event.getUserData();
                }
                catch (Exception exception)
                {
                    //untagged
                }
                if (HEARTBEAT.matcher(path).matches() == false)
                {
                    paths.add(new String[] { path.isEmpty() ? "/" : path, tag });
                }
            }
            catch (Exception exception)
            {
                //no path: nothing to tell
            }
        }
        if (paths.isEmpty())
        {
            return;
        }
        synchronized (gathered)
        {
            for (String[] path : paths)
            {
                gathered.computeIfAbsent(path[0], key -> new java.util.HashSet<String>()).add(path[1]);
            }
            if (handingOnSoon == false)
            {
                handingOnSoon = true;
                handOn.schedule(this::handOn, GATHER_MILLIS, TimeUnit.MILLISECONDS);
            }
        }
    }

    private void handOn()
    {
        Changes changes;
        synchronized (gathered)
        {
            changes = new Changes(new java.util.LinkedHashMap<String, Set<String>>(gathered));
            gathered.clear();
            handingOnSoon = false;
        }
        CapoApplication.logger.log(Level.FINE, "Repository changes: " + changes);
        for (Consumer<Changes> subscriber : subscribers)
        {
            try
            {
                subscriber.accept(changes);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "A page couldn't take in repository changes", exception);
            }
        }
    }
}
