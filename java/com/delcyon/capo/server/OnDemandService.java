package com.delcyon.capo.server;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;
import com.delcyon.capo.controller.elements.OnDemandElement;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.Action;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.State;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;
import com.delcyon.capo.resourcemanager.types.JcrResourceDescriptor;
import com.delcyon.capo.resourcemanager.types.Versionable;

/**
 * Lets anything on the server - the web UI, an API - ask a client for something now (list a directory, read a file)
 * rather than wait for the client's next check-in. Each client stands by between check-ins (its standby request runs
 * server:onDemand), and the work queued for it runs in that session, so it goes through the same remote file
 * handling, and the same client policy, as any script.
 */
public class OnDemandService implements com.delcyon.capo.security.Secured
{
    /** something to do with a client while it's standing by */
    public interface ClientWork<T>
    {
        T run(OnDemandElement session) throws Exception;
    }

    private final Map<String, LinkedBlockingDeque<Pending<?>>> queues = new ConcurrentHashMap<String, LinkedBlockingDeque<Pending<?>>>();
    /** client id -> number of standby sessions it has open right now */
    private final Map<String, Integer> standingBy = new ConcurrentHashMap<String, Integer>();
    /** client id -> when it last stood by (ms) */
    private final Map<String, Long> lastStandby = new ConcurrentHashMap<String, Long>();

    /**
     * Has a client do some work, waiting up to timeoutMillis for its answer. A client that isn't standing by right now
     * gets it when it next does (after its check-in, normally within seconds).
     */
    public <T> T ask(String clientID, ClientWork<T> asked, long timeoutMillis) throws Exception
    {
        //whoever asks has to be able to see the server; the work runs on the client's connection as them, so what it
        //does there (a write, a package change, a task) is checked against them too
        ClientWork<T> work = asked;
        com.delcyon.capo.security.SecurityService security = security();
        if (security != null)
        {
            security.require(com.delcyon.capo.security.Permission.VIEW, clientID);
            String actor = security.getActor();
            work = session -> security.as(actor, () -> asked.run(session));
        }
        Pending<T> pending = new Pending<T>(work);
        queue(clientID).put(pending);
        try
        {
            return pending.result.get(timeoutMillis, TimeUnit.MILLISECONDS);
        }
        catch (TimeoutException timeoutException)
        {
            queue(clientID).remove(pending);
            throw new TimeoutException(clientID + " didn't answer within " + timeoutMillis + " ms" + (isStandingBy(clientID) ? "" : " - it isn't connected"));
        }
        catch (ExecutionException executionException)
        {
            if (executionException.getCause() instanceof Exception)
            {
                throw (Exception) executionException.getCause();
            }
            throw executionException;
        }
    }

    /** a client:list of a path on the client: the path's details, and an entry per child for a directory */
    public Element list(String clientID, String path, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.list(path), timeoutMillis);
    }

    /** a file's content from the client, refused if it's bigger than maximumBytes */
    public byte[] read(String clientID, String path, long maximumBytes, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.read(path, maximumBytes), timeoutMillis);
    }

    /** the last tail bytes of a file of any size on the client (from a line's start) */
    public com.delcyon.capo.controller.elements.FileSearch.Found tail(String clientID, String path, long tail, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.readMore(path, tail, tail, 0, 0, null, false, 0, 0, null), timeoutMillis);
    }

    /** length bytes of a file of any size on the client, from offset (at most maximumBytes) */
    public com.delcyon.capo.controller.elements.FileSearch.Found part(String clientID, String path, long offset, long length, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.readMore(path, length, 0, offset, length, null, false, 0, 0, null), timeoutMillis);
    }

    /**
     * The lines matching pattern (a regular expression) in a file on the client, or in a directory's files matching
     * files (a glob; empty: all), newest first, .gz read through - with context lines, at most maxMatches matches and
     * maximumBytes of text
     */
    public com.delcyon.capo.controller.elements.FileSearch.Found search(String clientID, String path, String files, String pattern, boolean ignoreCase, int context, int maxMatches, long maximumBytes, long timeoutMillis) throws Exception
    {
        java.util.regex.Pattern.compile(pattern);
        return ask(clientID, session -> session.readMore(path, maximumBytes, 0, 0, 0, pattern, ignoreCase, context, maxMatches, files), timeoutMillis);
    }

    /** the files under directory (depth levels down) last written from from to to (ms), newest first: when, size, path a line each */
    public com.delcyon.capo.controller.elements.FileSearch.Found changed(String clientID, String directory, long from, long to, int depth, int most, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.readMore(directory, 1024 * 1024, 0, 0, 0, null, false, 0, most, null, from, to, depth), timeoutMillis);
    }

    /** restarts a client: it comes back on the same release (through its launcher or service) and checks in again */
    public void restart(String clientID, long timeoutMillis) throws Exception
    {
        ask(clientID, session -> session.restart(), timeoutMillis);
    }

    /** the largest file a push sends (bytes) */
    public static final long MAXIMUM_PUSH_BYTES = 10 * 1024 * 1024;

    /**
     * Pushes a file to a client - the repository's copy of one of its files, say - to the same path there. The client
     * writes it only where its policy allows; the old copy is kept in its capo directory's backups. Returns the
     * client's answer (entry: the file as it now is; backup).
     */
    public Element write(String clientID, String path, byte[] content, long timeoutMillis) throws Exception
    {
        return write(clientID, path, content, "", "", "", timeoutMillis);
    }

    /** as write, giving the file this owner, group and mode (octal); "" leaves each as the file had it */
    public Element write(String clientID, String path, byte[] content, String owner, String group, String mode, long timeoutMillis) throws Exception
    {
        return write(clientID, path, content, owner, group, mode, MAXIMUM_PUSH_BYTES, timeoutMillis);
    }

    /** as write, up to maximumBytes rather than a push's limit: a stored file put back (an AIDE database) */
    public Element write(String clientID, String path, byte[] content, String owner, String group, String mode, long maximumBytes, long timeoutMillis) throws Exception
    {
        if (content.length > maximumBytes)
        {
            throw new IllegalArgumentException("It's " + content.length + " bytes; this takes up to " + maximumBytes);
        }
        return ask(clientID, session -> session.write(path, content, owner, group, mode), timeoutMillis);
    }

    /**
     * Cleans up a file a client was given and isn't any more: moved into its backups (restore ""), or that backup put
     * back - only while it's the file with this sha256 (the one written)
     */
    public Element cleanUp(String clientID, String path, String sha256, String restore, long timeoutMillis) throws Exception
    {
        return ask(clientID, session -> session.cleanUp(path, sha256, restore), timeoutMillis);
    }

    /** the largest file import takes (bytes) */
    public static final long MAXIMUM_IMPORT_BYTES = 10 * 1024 * 1024;

    /**
     * Imports a text file from a client into the server's repository to be managed there: read on demand, stored under
     * the client's resources/ by its path (/etc/hostname -> clients/&lt;client&gt;/resources/etc/hostname), and checked
     * in as a new version. Anything that isn't text (UTF-8 without NUL bytes) is refused.
     * @param clientNode the client's node in the repository (clients/&lt;client&gt;), from the session doing the import
     * @return the stored file
     */
    public ResourceDescriptor importFile(String clientID, String path, ResourceDescriptor clientNode, long timeoutMillis) throws Exception
    {
        byte[] content = read(clientID, path, MAXIMUM_IMPORT_BYTES, timeoutMillis);
        if (isText(content) == false)
        {
            throw new IllegalArgumentException(path + " isn't a text file; only text files are imported");
        }
        ResourceDescriptor target = childOf(clientNode, CapoApplication.getConfiguration().getValue(PREFERENCE.RESOURCE_DIR));
        for (String name : path.split("/"))
        {
            if (name.isEmpty() == false)
            {
                target = childOf(target, repositoryName(name));
            }
        }
        if (target instanceof Versionable && ((Versionable) target).isVersioned())
        {
            ((Versionable) target).checkout();
            target.writeBlock(null, content);
            ((Versionable) target).checkin();
        }
        else
        {
            target.writeBlock(null, content);
            //the first version: as Track Versions does
            target.performAction(null, Action.CHECKOUT);
            target.performAction(null, Action.CHECKIN);
        }
        return target;
    }

    /**
     * A file's name as a node in the repository: a ':' there would be read as a namespace prefix (ifcfg-eth1:99, an
     * interface alias - "ifcfg-eth1: is not a registered namespace prefix"), so it's %3A. Names without one are as
     * they were, so nothing already kept moves.
     */
    public String repositoryName(String name)
    {
        return name.replace(":", "%3A");
    }

    /** a file's name from its node's in the repository: repositoryName's the other way */
    public String fileName(String repositoryName)
    {
        return repositoryName.replace("%3A", ":");
    }

    /** text: decodes as UTF-8 and has no NUL bytes */
    public boolean isText(byte[] content)
    {
        for (byte value : content)
        {
            if (value == 0)
            {
                return false;
            }
        }
        try
        {
            StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(content));
            return true;
        }
        catch (CharacterCodingException characterCodingException)
        {
            return false;
        }
    }

    /** a child node of a repository node, made (and its parent made a container) if it isn't there yet */
    private ResourceDescriptor childOf(ResourceDescriptor parent, String name) throws Exception
    {
        if (parent instanceof JcrResourceDescriptor && parent.getResourceMetaData(null).isContainer() == false)
        {
            parent.getResourceMetaData(null).setValue(ContentMetaData.Attributes.container.toString(), true + "");
        }
        ResourceDescriptor child = parent.getChildResourceDescriptor(null, name);
        if (child.getResourceMetaData(null).exists() == false)
        {
            child.performAction(null, Action.CREATE);
            parent.reset(State.OPEN);
        }
        return child;
    }

    /**
     * Runs the work queued for a client, for as long as its standby session lasts (until untilMillis). Called by
     * server:onDemand in the client's standby request.
     */
    public void serve(String clientID, OnDemandElement session, long untilMillis) throws InterruptedException
    {
        standingBy.merge(clientID, 1, Integer::sum);
        lastStandby.put(clientID, System.currentTimeMillis());
        try
        {
            long remaining = untilMillis - System.currentTimeMillis();
            while (remaining > 0)
            {
                Pending<?> pending = queue(clientID).poll(remaining, TimeUnit.MILLISECONDS);
                if (pending != null && pending.runOn(session) == false)
                {
                    //the session's connection is gone (the client restarted, say): its next session gets the work
                    CapoApplication.logger.log(Level.INFO, clientID + "'s standby connection is gone; its next session gets the request");
                    queue(clientID).putFirst(pending);
                    return;
                }
                remaining = untilMillis - System.currentTimeMillis();
            }
        }
        finally
        {
            standingBy.computeIfPresent(clientID, (id, count) -> count > 1 ? count - 1 : null);
            lastStandby.put(clientID, System.currentTimeMillis());
        }
    }

    public boolean isStandingBy(String clientID)
    {
        return standingBy.containsKey(clientID);
    }

    /** how long after its last standby session a client still counts as connected: it's between sessions, not gone */
    public static final long BETWEEN_SESSIONS_MILLIS = 2 * 60 * 1000L;

    /** standing by now, or was a moment ago and will be again (work for it waits for its next session) */
    public boolean isConnected(String clientID)
    {
        Long last = lastStandby.get(clientID);
        return isStandingBy(clientID) || (last != null && System.currentTimeMillis() - last < BETWEEN_SESSIONS_MILLIS);
    }

    /** the clients connected (isConnected) */
    public Set<String> getConnectedClientIDs()
    {
        TreeSet<String> connected = new TreeSet<String>(standingBy.keySet());
        for (String clientID : lastStandby.keySet())
        {
            if (isConnected(clientID))
            {
                connected.add(clientID);
            }
        }
        return connected;
    }

    /** the clients standing by right now */
    public Set<String> getStandingByClientIDs()
    {
        return Collections.unmodifiableSet(new TreeSet<String>(standingBy.keySet()));
    }

    /** when a client last stood by (ms), or null if it hasn't since the server started */
    public Long getLastStandby(String clientID)
    {
        return lastStandby.get(clientID);
    }

    private LinkedBlockingDeque<Pending<?>> queue(String clientID)
    {
        return queues.computeIfAbsent(clientID, id -> new LinkedBlockingDeque<Pending<?>>());
    }

    private static class Pending<T>
    {
        private final ClientWork<T> work;
        private final CompletableFuture<T> result = new CompletableFuture<T>();
        private int attempts = 0;

        Pending(ClientWork<T> work)
        {
            this.work = work;
        }

        /** false when the session's connection is gone and the work should go to the client's next session (once) */
        boolean runOn(OnDemandElement session)
        {
            if (result.isDone())
            {
                return true; //the asker gave up
            }
            try
            {
                result.complete(work.run(session));
            }
            catch (Exception exception)
            {
                if (attempts++ == 0 && isBrokenConnection(exception))
                {
                    return false;
                }
                CapoApplication.logger.log(Level.WARNING, "On-demand request failed: " + exception);
                result.completeExceptionally(exception);
            }
            return true;
        }

        /** a socket that was closed under the session, somewhere in the cause chain */
        private boolean isBrokenConnection(Throwable throwable)
        {
            for (Throwable cause = throwable; cause != null; cause = cause.getCause())
            {
                if (cause instanceof java.net.SocketException || cause instanceof java.io.EOFException)
                {
                    return true;
                }
            }
            return false;
        }
    }
}
