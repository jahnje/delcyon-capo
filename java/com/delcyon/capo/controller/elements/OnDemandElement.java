package com.delcyon.capo.controller.elements;

import java.util.Base64;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.controller.AbstractControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.server.CapoServer;

/**
 * Keeps a client's standby request open and runs the work the server has queued for that client
 * (OnDemandService), for up to duration ms. The standby script is just:
 * <pre>&lt;server:onDemand duration="${standbyDuration}"/&gt;</pre>
 * The work uses this element's session with the client: list sends it a client:list, read a client:read - and the
 * client's policy applies to both.
 */
@ControlElementProvider(name="onDemand")
public class OnDemandElement extends AbstractControl
{
    /** ms a standby lasts when the request doesn't say */
    public static final long DEFAULT_DURATION = 25000;
    /** the longest a standby may hold a server thread (ms) */
    public static final long MAXIMUM_DURATION = 600000;

    private enum Attributes
    {
        duration
    }

    private static final String[] supportedNamespaces = {CapoApplication.SERVER_NAMESPACE_URI};

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[]{};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        String clientID = getParentGroup().getVarValue("clientID");
        if (clientID == null || clientID.isEmpty())
        {
            CapoApplication.logger.log(Level.WARNING, "A standby request without a logged-in client; ignoring it");
            return null;
        }
        long duration = DEFAULT_DURATION;
        try
        {
            duration = Math.min(Long.parseLong(getAttributeValue(Attributes.duration)), MAXIMUM_DURATION);
        }
        catch (NumberFormatException numberFormatException)
        {
            //no duration, or not a number: the default
        }
        ((CapoServer) CapoApplication.getApplication()).getOnDemandService().serve(clientID, this, System.currentTimeMillis() + duration);
        return null;
    }

    /**
     * Sends a request to the client, if whoever's acting may make it there: reading (list, read, scan, check, facts,
     * package lists) needs View; a write, Manage configuration (the capo client's own config/policy.xml, Manage the
     * client's policy); a package change, an answer to its question or a reboot, Manage packages; a restart, Manage the
     * capo client; starting a task, the task's own right. Anything else is for admins.
     */
    private Element send(Element request) throws Exception
    {
        if (CapoApplication.getApplication() instanceof CapoServer server)
        {
            com.delcyon.capo.security.SecurityService security = server.getSecurityService();
            String clientID = getParentGroup().getVarValue("clientID");
            String action = request.getAttribute("action");
            switch (request.getLocalName())
            {
                case "list", "read", "scan", "snapshot", "check", "facts" -> security.require(Permission.VIEW, clientID);
                case "write" -> security.require(request.getAttribute("path").endsWith("/config/policy.xml") ? Permission.CLIENT_POLICY : Permission.CONFIGURATION_PUSH, clientID);
                case "restart" -> security.require(Permission.CLIENT_RELEASE, clientID);
                case "reboot" -> security.require("check".equals(action) ? Permission.VIEW : Permission.PACKAGES_REBOOT, clientID);
                case "packages" -> security.require("change".equals(action) || "answer".equals(action) ? Permission.PACKAGES_CHANGE : Permission.VIEW, clientID);
                case "services" -> security.require(ServicesElement.CHANGES.contains(action) ? Permission.SERVICES_CONTROL : Permission.VIEW, clientID);
                case "selinux" -> {
                    security.require(SelinuxElement.READS.contains(action) ? Permission.VIEW : Permission.SELINUX_CHANGE, clientID);
                }
                case "runTask" -> {
                    if ("start".equals(action))
                    {
                        security.requireTask(request.getAttribute("name"), "read-only".equals(request.getAttribute("kind")), clientID);
                    }
                    else
                    {
                        security.require(Permission.VIEW, clientID);
                    }
                }
                default -> security.requireAdmin("send " + request.getLocalName() + " to " + clientID);
            }
        }
        return getControllerClientRequestProcessor().sendServerSideClientElement(request);
    }

    /** the client's client:list of a path: its details, and an entry per child for a directory */
    public Element list(String path) throws Exception
    {
        Element listElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:list");
        listElement.setAttribute("path", path);
        Element answer = send(listElement);
        if (answer == null)
        {
            throw new Exception("The client didn't answer the listing of " + path);
        }
        if ("list".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "list").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client's answer to the listing of " + path + " had no listing in it");
        }
        return answer;
    }

    /**
     * A file's content from the client, sent back on this session's own connection (client:read). The client refuses a
     * never-read, missing, non-file or too-big file without reading it.
     */
    public byte[] read(String path, long maximumBytes) throws Exception
    {
        Element readElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:read");
        readElement.setAttribute("path", path);
        readElement.setAttribute("maximumBytes", maximumBytes + "");
        Element answer = send(readElement);
        if (answer != null && "read".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "read").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the read of " + path);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        Element content = (Element) answer.getElementsByTagName("content").item(0);
        return Base64.getDecoder().decode(content == null ? "" : content.getTextContent().trim());
    }

    /**
     * Part of a file of any size (tail: its last bytes; else length from offset), or a search (pattern set: the
     * matching lines, with context, in the file or a directory's files matching files) - client:read's newer kinds, at
     * most maximumBytes back. A client too old for them says so.
     */
    public FileSearch.Found readMore(String path, long maximumBytes, long tail, long offset, long length, String pattern, boolean ignoreCase, int context, int maxMatches, String files) throws Exception
    {
        return readMore(path, maximumBytes, tail, offset, length, pattern, ignoreCase, context, maxMatches, files, 0, 0, 0);
    }

    /** changedFrom &gt; 0: the files under the directory path last written from changedFrom to changedTo (ms), depth levels down */
    public FileSearch.Found readMore(String path, long maximumBytes, long tail, long offset, long length, String pattern, boolean ignoreCase, int context, int maxMatches, String files, long changedFrom, long changedTo, int depth) throws Exception
    {
        Element readElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:read");
        readElement.setAttribute("path", path);
        readElement.setAttribute("maximumBytes", maximumBytes + "");
        if (changedFrom > 0)
        {
            readElement.setAttribute("changedFrom", changedFrom + "");
            readElement.setAttribute("changedTo", changedTo + "");
            readElement.setAttribute("depth", depth + "");
            readElement.setAttribute("maxMatches", maxMatches + "");
        }
        else if (pattern != null && pattern.isEmpty() == false)
        {
            readElement.setAttribute("pattern", pattern);
            readElement.setAttribute("ignoreCase", ignoreCase + "");
            readElement.setAttribute("context", context + "");
            readElement.setAttribute("maxMatches", maxMatches + "");
            readElement.setAttribute("files", files == null ? "" : files);
        }
        else if (tail > 0)
        {
            readElement.setAttribute("tail", tail + "");
        }
        else
        {
            readElement.setAttribute("offset", offset + "");
            readElement.setAttribute("length", length + "");
        }
        Element answer = send(readElement);
        if (answer != null && "read".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "read").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the read of " + path);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        if (answer.hasAttribute("mode") == false)
        {
            throw new UnsupportedOperationException("This client's release reads whole files only - a newer one reads part of a file, or searches it");
        }
        FileSearch.Found found = new FileSearch.Found();
        Element content = (Element) answer.getElementsByTagName("content").item(0);
        found.text.append(new String(Base64.getDecoder().decode(content == null ? "" : content.getTextContent().trim()), java.nio.charset.StandardCharsets.UTF_8));
        found.size = answer.hasAttribute("size") ? Long.parseLong(answer.getAttribute("size")) : 0;
        found.offset = answer.hasAttribute("offset") ? Long.parseLong(answer.getAttribute("offset")) : 0;
        found.matches = answer.hasAttribute("matches") ? Integer.parseInt(answer.getAttribute("matches")) : 0;
        found.filesSearched = answer.hasAttribute("searched") ? Integer.parseInt(answer.getAttribute("searched")) : 0;
        found.truncated = "true".equals(answer.getAttribute("truncated"));
        if (answer.getAttribute("skipped").isEmpty() == false)
        {
            found.skipped.addAll(java.util.List.of(answer.getAttribute("skipped").split(" \\| ")));
        }
        return found;
    }

    /**
     * An integrity scan on the client (client:scan): action start (with the policy), status, fetch (offset, length) or
     * keep. Returns the client's answer: status, entries, size, sha256, error, and a content child (base64) for a fetch.
     */
    public Element scan(String id, String action, Element policy, long offset, int length) throws Exception
    {
        Element scanElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:scan");
        scanElement.setAttribute("id", id);
        scanElement.setAttribute("action", action);
        if (action.equals("fetch"))
        {
            scanElement.setAttribute("offset", offset + "");
            scanElement.setAttribute("length", length + "");
        }
        if (policy != null)
        {
            scanElement.appendChild(scanElement.getOwnerDocument().importNode(policy, true));
        }
        Element answer = send(scanElement);
        if (answer != null && "scan".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "scan").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the scan " + action + " of " + id);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        return answer;
    }

    /**
     * Writes a file on the client (client:write): only where its policy allows, the old copy kept. Returns the client's
     * answer: entry (the file as it now is, a scan line) and backup, or refused / error.
     */
    public Element write(String path, byte[] content, String owner, String group, String mode) throws Exception
    {
        Element writeElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:write");
        writeElement.setAttribute("path", path);
        //only when given: an older client refuses attributes it doesn't know
        if (owner.isEmpty() == false)
        {
            writeElement.setAttribute("owner", owner);
        }
        if (group.isEmpty() == false)
        {
            writeElement.setAttribute("group", group);
        }
        if (mode.isEmpty() == false)
        {
            writeElement.setAttribute("mode", mode);
        }
        writeElement.setAttribute("sha256", java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content)));
        Element contentElement = writeElement.getOwnerDocument().createElement("content");
        contentElement.setTextContent(Base64.getEncoder().encodeToString(content));
        writeElement.appendChild(contentElement);
        Element answer = send(writeElement);
        if (answer != null && "write".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "write").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the write of " + path);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /**
     * Cleans up a file the server no longer manages (client:write remove / restore): moved into the client's backups, or
     * the backup given put back - only while it's still the file with this sha256. Returns the client's answer (backup:
     * where its copy went; entry after a restore; missing when it was already gone), or refused / error.
     */
    public Element cleanUp(String path, String sha256, String restore) throws Exception
    {
        Element writeElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:write");
        writeElement.setAttribute("path", path);
        writeElement.setAttribute("sha256", sha256);
        if (restore.isEmpty())
        {
            writeElement.setAttribute("remove", "true");
        }
        else
        {
            writeElement.setAttribute("restore", restore);
        }
        Element answer = send(writeElement);
        if (answer != null && "write".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "write").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the clean-up of " + path);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            //an older client takes it for a write with nothing in it, and refuses that
            throw new IllegalArgumentException(answer.getAttribute("error").contains("damaged") ? "the client's release can't clean up files - update it (0.1.18.49 or later)" : answer.getAttribute("error"));
        }
        return answer;
    }

    /** asks the client to restart (client:restart): it does unless its policy's selfUpdate is off */
    public Element restart() throws Exception
    {
        Element restartElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:restart");
        Element answer = send(restartElement);
        if (answer != null && answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        return answer;
    }

    /**
     * A snapshot of one path on the client, now (client:snapshot), taken in the background there: action start (with
     * the policy to take it with), status, fetch (length bytes from offset, base64 in content), cancel or discard.
     * Returns the client's answer. A client from before this takes the whole snapshot on start and answers it with no
     * status - its content is the snapshot.
     */
    public Element snapshot(String id, String action, Element policy, long offset, int length) throws Exception
    {
        Element snapshotElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:snapshot");
        snapshotElement.setAttribute("id", id);
        snapshotElement.setAttribute("action", action);
        //for a client from before: no limit
        snapshotElement.setAttribute("maximumEntries", Long.MAX_VALUE + "");
        if (action.equals("fetch"))
        {
            snapshotElement.setAttribute("offset", offset + "");
            snapshotElement.setAttribute("length", length + "");
        }
        if (policy != null)
        {
            snapshotElement.appendChild(snapshotElement.getOwnerDocument().importNode(policy, true));
        }
        Element answer = send(snapshotElement);
        if (answer != null && "snapshot".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "snapshot").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the snapshot " + action);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        return answer;
    }

    /** the client's installed packages (client:packages action="list"): manager, count and the list's lines */
    public Element packages(String action) throws Exception
    {
        return packages(action, null, false, java.util.Map.of());
    }

    /** how a package change the client is running in the background is going (client:packages action="status") */
    public Element packageStatus(String id) throws Exception
    {
        return packages("status", id, false, java.util.Map.of());
    }

    /**
     * client:packages: "list", "status" of a change (by id), or "change" (started in the background, by id) - kind (install, upgrade, downgrade, remove) -> package names, run or (preview)
     * only asked about. Returns the client's answer (content: the list, or what the package manager wrote).
     */
    public Element packages(String action, String id, boolean preview, java.util.Map<String, java.util.List<String>> changes) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", action);
        if (id != null)
        {
            packagesElement.setAttribute("id", id);
        }
        if (action.equals("change"))
        {
            packagesElement.setAttribute("preview", preview + "");
            for (java.util.Map.Entry<String, java.util.List<String>> change : changes.entrySet())
            {
                for (String name : change.getValue())
                {
                    Element named = packagesElement.getOwnerDocument().createElement(change.getKey());
                    named.setTextContent(name);
                    packagesElement.appendChild(named);
                }
            }
        }
        Element answer = send(packagesElement);
        if (answer != null && "packages".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "packages").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the package " + action);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /**
     * runs conformance checks on the client: each child of checks (file, package, service, process, command, filled
     * in) comes back with its result, observed and message
     */
    public Element check(Element checks) throws Exception
    {
        Element checkElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:check");
        for (org.w3c.dom.Node child = checks.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element)
            {
                checkElement.appendChild(checkElement.getOwnerDocument().importNode(child, true));
            }
        }
        Element answer = send(checkElement);
        if (answer != null && "check".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "check").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the checks (a release from before compliance checks? update it)");
        }
        if (answer.hasAttribute("refused"))
        {
            //a release from before conformance checks takes client:check for a command
            throw new SecurityException("its release doesn't do compliance checks yet - update it (" + answer.getAttribute("refused") + ")");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /**
     * a task (client:runTask): action start (with the task's name and its filled-in steps), status, cancel (by id) or
     * policy. Returns the client's answer, denied set when its policy doesn't allow the task.
     */
    public Element runTask(String action, String id, String name, java.util.List<Element> steps) throws Exception
    {
        return runTask(action, id, name, null, steps);
    }

    /** runTask, saying the task's kind (read-only or functional), which a client's policy may allow or deny */
    public Element runTask(String action, String id, String name, String kind, java.util.List<Element> steps) throws Exception
    {
        Element runTask = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:runTask");
        runTask.setAttribute("action", action);
        if (id != null)
        {
            runTask.setAttribute("id", id);
        }
        if (name != null)
        {
            runTask.setAttribute("name", name);
        }
        if (kind != null)
        {
            runTask.setAttribute("kind", kind);
        }
        for (Element step : steps == null ? java.util.List.<Element>of() : steps)
        {
            runTask.appendChild(runTask.getOwnerDocument().importNode(step, true));
        }
        Element answer = send(runTask);
        if (answer != null && "runTask".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "runTask").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer (a release from before tasks? update it)");
        }
        if (answer.hasAttribute("refused"))
        {
            //a release from before tasks takes client:runTask for a bare command and refuses it as one, whatever its
            //policy says about tasks - it's the release, not the policy
            throw new SecurityException("its release is from before tasks: it refuses one as a bare command (\"" + answer.getAttribute("refused") + "\"), whatever its policy allows - update it to a release with tasks (0.1.18.34 or later)");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /** what the machine is and how it's doing: the client's facts element (system, memory, interface, disk) */
    public Element facts() throws Exception
    {
        Element factsElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:facts");
        Element answer = send(factsElement);
        if (answer != null && "facts".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "facts").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer (a release from before facts? update it)");
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException("its release doesn't report facts yet - update it");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /** the machine: whether it needs a reboot (action "check"), or reboot it ("now"); the client's answer */
    public Element reboot(String action) throws Exception
    {
        Element rebootElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:reboot");
        rebootElement.setAttribute("action", action);
        Element answer = send(rebootElement);
        if (answer != null && "reboot".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "reboot").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the reboot " + action);
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /** the machine's services (client:services): "list" them, or a service's "status", or start, stop, restart, reload, enable or disable it */
    public Element services(String action, String name) throws Exception
    {
        return services(action, name, java.util.Map.of());
    }

    /** a services action with more said (a journal's since, until, lines, grep) */
    public Element services(String action, String name, java.util.Map<String, String> more) throws Exception
    {
        Element servicesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:services");
        servicesElement.setAttribute("action", action);
        if (name != null)
        {
            servicesElement.setAttribute("name", name);
        }
        more.forEach((key, value) -> {
            if (value != null && value.isEmpty() == false)
            {
                servicesElement.setAttribute(key, value);
            }
        });
        Element answer = send(servicesElement);
        if (answer != null && "services".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "services").item(0);
        }
        if (answer == null)
        {
            throw new IllegalStateException("its release doesn't list services yet - update it");
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /**
     * the machine's SELinux (client:selinux): status, booleans, denials, modules, or audit2allow / audit2why of the audit
     * lines given (input, sent as its content). attributes: its others (since, name).
     */
    public Element selinux(String action, java.util.Map<String, String> attributes, String input) throws Exception
    {
        Element selinuxElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:selinux");
        selinuxElement.setAttribute("action", action);
        for (java.util.Map.Entry<String, String> attribute : attributes.entrySet())
        {
            if (attribute.getValue() != null)
            {
                selinuxElement.setAttribute(attribute.getKey(), attribute.getValue());
            }
        }
        if (input != null)
        {
            Element content = selinuxElement.getOwnerDocument().createElement("content");
            content.setTextContent(java.util.Base64.getEncoder().encodeToString(input.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            selinuxElement.appendChild(content);
        }
        Element answer = send(selinuxElement);
        if (answer != null && "selinux".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "selinux").item(0);
        }
        if (answer == null)
        {
            throw new IllegalStateException("its release doesn't do SELinux yet - update it");
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /** what the client's repositories offer (client:packages action="available"): by name, or by what it provides */
    public Element availablePackages(String term, boolean provides) throws Exception
    {
        return packageQuery("available", term, provides);
    }

    /** the newer versions the client's repositories have of its installed packages (client:packages action="updates") */
    public Element packageUpdates() throws Exception
    {
        return packageQuery("updates", null, false);
    }

    /**
     * every file of every installed package (client:packages action="files"): with fingerprint "", whether what's
     * installed is still have (unchanged="true") or else the fingerprint, size, sha256 and count of a dump of them; with
     * a fingerprint, a piece of that dump (offset, length) as base64 content. rpm only.
     */
    public Element packageFiles(String have, String fingerprint, long offset, int length) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", "files");
        packagesElement.setAttribute("have", have);
        packagesElement.setAttribute("fingerprint", fingerprint);
        packagesElement.setAttribute("offset", offset + "");
        packagesElement.setAttribute("length", length + "");
        Element answer = send(packagesElement);
        if (answer != null && "packages".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "packages").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer with its packages' files");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /**
     * which installed packages these paths are from (client:packages action="owners"): lines of path, package, header
     * digest, digest algorithm, digest, mode, user, group, config
     */
    public Element packageOwners(java.util.Collection<String> paths) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", "owners");
        Element content = packagesElement.getOwnerDocument().createElement("content");
        content.setTextContent(java.util.Base64.getEncoder().encodeToString(String.join("\n", paths).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        packagesElement.appendChild(content);
        Element answer = send(packagesElement);
        if (answer != null && "packages".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "packages").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer which packages its files are from");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }

    /** where the client's repositories have these packages (client:packages action="locations"): lines of package, url */
    public Element packageLocations(java.util.Collection<String> packages) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", "locations");
        Element content = packagesElement.getOwnerDocument().createElement("content");
        content.setTextContent(java.util.Base64.getEncoder().encodeToString(String.join("\n", packages).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        packagesElement.appendChild(content);
        Element answer = send(packagesElement);
        if (answer != null && "packages".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "packages").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't say where its packages come from");
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        if (answer.hasAttribute("questionId"))
        {
            throw new IllegalStateException("its package manager asked: " + answer.getAttribute("question"));
        }
        return answer;
    }

    /** the old kernels the client could remove, and the one it's running (client:packages action="kernels") */
    public Element oldKernels() throws Exception
    {
        return packageQuery("kernels", null, false);
    }

    /**
     * answers the question a package query or change asked (its questionId): a query's answer is the query's, or its
     * next question; a change's just says it was answered
     */
    public Element packageAnswer(String questionId, String reply) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", "answer");
        packagesElement.setAttribute("id", questionId);
        packagesElement.setAttribute("reply", reply);
        return checkedPackagesAnswer(send(packagesElement));
    }

    private Element packageQuery(String action, String term, boolean provides) throws Exception
    {
        Element packagesElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:packages");
        packagesElement.setAttribute("action", action);
        if (term != null)
        {
            packagesElement.setAttribute("term", term);
            packagesElement.setAttribute("by", provides ? "provides" : "name");
        }
        return checkedPackagesAnswer(send(packagesElement));
    }

    /** the client's client:packages answer, or what it refused or failed at as an exception */
    private Element checkedPackagesAnswer(Element answer) throws Exception
    {
        if (answer != null && "packages".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "packages").item(0);
        }
        if (answer == null)
        {
            throw new Exception("The client didn't answer the package search");
        }
        if (answer.hasAttribute("refused"))
        {
            throw new SecurityException(answer.getAttribute("refused"));
        }
        if (answer.hasAttribute("error"))
        {
            throw new IllegalArgumentException(answer.getAttribute("error"));
        }
        return answer;
    }
}
