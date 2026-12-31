package com.delcyon.capo.controller.elements;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * The packages installed on the client, read with a fixed query - rpm -qa on RPM machines, dpkg-query on Debian
 * ones - as tab-separated lines: name, epoch, version, release, arch, vendor, install time (s), summary. Read-only and
 * always allowed: it's inventory, run with fixed arguments.
 * <pre>&lt;client:packages action="list"/&gt;   answers manager="rpm|dpkg", count, and a content child (base64)</pre>
 * Changing them - &lt;client:packages action="change" id="..." preview="true|false"&gt; with &lt;install&gt;,
 * &lt;upgrade&gt;, &lt;downgrade&gt; and &lt;remove&gt; children naming packages (name-version-release.arch, or name.arch to
 * remove) - starts dnf (yum where there's no dnf) or apt-get in the background (ClientPackages) and answers at once;
 * &lt;client:packages action="status" id="..."/&gt; then says running or done, the exit code, and what the package
 * manager has written so far. Needs the policy's packages permission; a preview asks what it would do and does nothing.
 * Finding what can be installed - &lt;client:packages action="available" term="htop" by="name|provides"/&gt; - asks the
 * package manager's repositories (dnf repoquery, yum, apt-cache) for packages whose name matches, or that provide a
 * file or capability; read-only and always allowed. It answers with lines: name, epoch, version, release, arch, repo,
 * summary.
 * Updates - &lt;client:packages action="updates"/&gt; - the newer versions the repositories have of installed packages
 * (dnf repoquery --upgrades, yum check-update, apt list --upgradable), in the same lines; read-only, always allowed.
 * Owners - &lt;client:packages action="owners"&gt;&lt;content&gt;base64 paths, one a line&lt;/content&gt;&lt;/client:packages&gt; - which
 * installed package each path is from, as the package database says; read-only, always allowed. It answers with lines:
 * path, package (name-epoch:version-release.arch), the package's header digest (SHA256HEADER, to check against the
 * package's signed header; empty from an rpm without it, such as RHEL 6's 4.8), the digest algorithm (8 sha256, 1 md5), the file's digest, mode (octal), user, group and
 * whether it's a config file (true/false). A path from more than one package has a line for each; one from none, none.
 * Files - &lt;client:packages action="files" have="fingerprint"/&gt; - every file every installed package has (rpm
 * only), for the server to keep: answers the fingerprint of what's installed and unchanged="true" when it's have, or
 * the size, sha256 and count of a gzipped dump of them (ClientPackages.packageFiles), fetched with fingerprint, offset
 * and length, a piece at a time; read-only, always allowed.
 * Locations - &lt;client:packages action="locations"&gt;&lt;content&gt;base64 packages (name-version-release.arch), one a
 * line&lt;/content&gt;&lt;/client:packages&gt; - where its repositories have those packages (dnf repoquery --location; yum's
 * repoquery, or yum's own python module where yum-utils isn't installed),
 * answering no to anything it asks; read-only. It answers with lines: package, url. One no repository has, none.
 * Old kernels - &lt;client:packages action="kernels"/&gt; - the install-only packages older than the newest installed
 * (dnf repoquery --installonly --latest-limit=-1), one per line, with running= (uname -r) and runningOld= when the
 * kernel running is one of them; read-only. A status also says javaReplaced= when a change updated the JDK this
 * client runs on.
 */
@ControlElementProvider(name="packages")
public class PackagesElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    /** what rpm writes for each package: the columns above */
    private static final String RPM_FORMAT = "%{NAME}\\t%{EPOCH}\\t%{VERSION}\\t%{RELEASE}\\t%{ARCH}\\t%{VENDOR}\\t%{INSTALLTIME}\\t%{SUMMARY}\\n";
    private static final String DPKG_FORMAT = "${Package}\\t${Version}\\t${Architecture}\\t${db:Status-Abbrev}\\t${binary:Summary}\\n";
    private static final long TIMEOUT_SECONDS = 600;

    public enum Attributes
    {
        action, manager, count, error, preview, refused, exit, term, by, truncated, id, status, javaReplaced, running, runningOld,
        /** action="files": the fingerprint the server has (have), the dump's (fingerprint), a piece of it (offset, length), and its size, sha256 and whether it's unchanged */
        have, fingerprint, offset, length, size, sha256, unchanged,
        /** the package manager is asking something: the question, the lines before it, and the id to answer it by */
        question, questionDetail, questionId,
        /** action="answer": what to answer the question with this id */
        reply
    }

    /** a query's process held for an answer, picked up again by run once it's answered */
    private com.delcyon.capo.client.ClientPackages.HeldQuery resumed;

    /** the package manager is asking something; the query is held (by id) and the server is told the question */
    private class Asking extends Exception
    {
        private static final long serialVersionUID = 1L;
        final String id;
        final String question;
        final String detail;

        Asking(String id, String question, String detail)
        {
            super(question);
            this.id = id;
            this.question = question;
            this.detail = detail;
        }
    }

    private com.delcyon.capo.client.ClientPackages clientPackages()
    {
        return ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPackages();
    }

    private static final String[] supportedNamespaces = {CapoApplication.CLIENT_NAMESPACE_URI};

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[]{Attributes.action};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element packagesElement = getControlElementDeclaration();
        Element content = packagesElement.getOwnerDocument().createElement(CONTENT);
        try
        {
            if ("change".equals(getAttributeValue(Attributes.action)))
            {
                change(packagesElement, content);
                packagesElement.appendChild(content);
                removeRequests(packagesElement);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("answer".equals(getAttributeValue(Attributes.action)))
            {
                String id = packagesElement.getAttribute(Attributes.id.toString());
                String reply = packagesElement.getAttribute(Attributes.reply.toString());
                com.delcyon.capo.client.ClientPackages.HeldQuery held = clientPackages().takeHeld(id);
                if (held == null)
                {
                    //a change's question: its command is waiting for it
                    clientPackages().answerChange(id, reply);
                    packagesElement.setAttribute(Attributes.status.toString(), "answered");
                    packagesElement.appendChild(content);
                    return (Element) packagesElement.cloneNode(true);
                }
                //a query's: answered, and the query it was part of carried on - answered as that query
                held.process.answer(reply);
                resumed = held;
                packagesElement.removeAttribute(Attributes.id.toString());
                packagesElement.removeAttribute(Attributes.reply.toString());
                org.w3c.dom.NamedNodeMap attributes = held.request.getAttributes();
                for (int index = 0; index < attributes.getLength(); index++)
                {
                    packagesElement.setAttribute(attributes.item(index).getNodeName(), attributes.item(index).getNodeValue());
                }
                return processClientSideElement();
            }
            if ("status".equals(getAttributeValue(Attributes.action)))
            {
                com.delcyon.capo.client.ClientPackages changes = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPackages();
                String[] asking = changes.getQuestion();
                if (asking != null)
                {
                    packagesElement.setAttribute(Attributes.questionId.toString(), asking[0]);
                    packagesElement.setAttribute(Attributes.question.toString(), asking[1]);
                    packagesElement.setAttribute(Attributes.questionDetail.toString(), asking[2] == null ? "" : asking[2]);
                }
                packagesElement.setAttribute(Attributes.status.toString(), changes.getStatus(packagesElement.getAttribute(Attributes.id.toString())).toString());
                packagesElement.setAttribute(Attributes.exit.toString(), changes.getExit() + "");
                packagesElement.setAttribute(Attributes.manager.toString(), changes.getManager());
                packagesElement.setAttribute(Attributes.javaReplaced.toString(), changes.isJavaReplaced() + "");
                content.setTextContent(Base64.getEncoder().encodeToString(changes.getOutput().getBytes(StandardCharsets.UTF_8)));
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("kernels".equals(getAttributeValue(Attributes.action)))
            {
                oldKernels(packagesElement, content);
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("updates".equals(getAttributeValue(Attributes.action)))
            {
                updates(packagesElement, content);
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("locations".equals(getAttributeValue(Attributes.action)))
            {
                locations(packagesElement, content);
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("files".equals(getAttributeValue(Attributes.action)))
            {
                java.io.File directory = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getSnapshots().getDirectory();
                String fingerprint = getAttributeValue(Attributes.fingerprint);
                if (fingerprint != null && fingerprint.isEmpty() == false)
                {
                    long offset = Long.parseLong(getAttributeValue(Attributes.offset));
                    int length = (int) Math.min(Long.parseLong(getAttributeValue(Attributes.length)), 4L * 1024 * 1024);
                    content.setTextContent(Base64.getEncoder().encodeToString(clientPackages().readPackageFiles(directory, fingerprint, offset, length)));
                }
                else
                {
                    String have = getAttributeValue(Attributes.have);
                    com.delcyon.capo.client.ClientPackages.PackageFilesDump dump = clientPackages().packageFiles(directory, have == null ? "" : have);
                    packagesElement.setAttribute(Attributes.manager.toString(), "rpm");
                    packagesElement.setAttribute(Attributes.fingerprint.toString(), dump.fingerprint());
                    packagesElement.setAttribute(Attributes.unchanged.toString(), (dump.file() == null) + "");
                    packagesElement.setAttribute(Attributes.size.toString(), dump.size() + "");
                    packagesElement.setAttribute(Attributes.sha256.toString(), dump.sha256());
                    packagesElement.setAttribute(Attributes.count.toString(), dump.count() + "");
                }
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("owners".equals(getAttributeValue(Attributes.action)))
            {
                owners(packagesElement, content);
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("available".equals(getAttributeValue(Attributes.action)))
            {
                available(packagesElement, content);
                packagesElement.appendChild(content);
                return (Element) packagesElement.cloneNode(true);
            }
            if ("list".equals(getAttributeValue(Attributes.action)) == false)
            {
                throw new IllegalArgumentException("unknown package action " + getAttributeValue(Attributes.action));
            }
            StringBuilder lines = new StringBuilder();
            String rpm = executable("/usr/bin/rpm", "/bin/rpm");
            String dpkgQuery = executable("/usr/bin/dpkg-query", "/bin/dpkg-query");
            int count = 0;
            if (rpm != null)
            {
                packagesElement.setAttribute(Attributes.manager.toString(), "rpm");
                for (String line : run(List.of(rpm, "-qa", "--qf", RPM_FORMAT)).split("\n"))
                {
                    //the GPG keys rpm keeps as packages aren't software
                    if (line.isBlank() || line.startsWith("gpg-pubkey\t"))
                    {
                        continue;
                    }
                    lines.append(line.replace("(none)", "")).append('\n');
                    count++;
                }
            }
            else if (dpkgQuery != null)
            {
                packagesElement.setAttribute(Attributes.manager.toString(), "dpkg");
                for (String line : run(List.of(dpkgQuery, "-W", "-f", DPKG_FORMAT)).split("\n"))
                {
                    String[] fields = line.split("\t", -1);
                    //installed ones only ("ii")
                    if (fields.length < 5 || fields[3].startsWith("ii") == false)
                    {
                        continue;
                    }
                    lines.append(String.join("\t", fields[0], "", fields[1], "", fields[2], "", "0", fields[4])).append('\n');
                    count++;
                }
            }
            else
            {
                throw new IllegalStateException("there's no rpm or dpkg-query on this machine");
            }
            packagesElement.setAttribute(Attributes.count.toString(), count + "");
            content.setTextContent(Base64.getEncoder().encodeToString(lines.toString().getBytes(StandardCharsets.UTF_8)));
        }
        catch (Asking asking)
        {
            //no content yet: the server puts the question to a person and answers it (action="answer", the id)
            packagesElement.setAttribute(Attributes.questionId.toString(), asking.id);
            packagesElement.setAttribute(Attributes.question.toString(), asking.question);
            packagesElement.setAttribute(Attributes.questionDetail.toString(), asking.detail == null ? "" : asking.detail);
            //an empty content: the server takes an answer with nothing in it as no answer
            packagesElement.appendChild(content);
            return (Element) packagesElement.cloneNode(true);
        }
        catch (Exception exception)
        {
            packagesElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        packagesElement.appendChild(content);
        return (Element) packagesElement.cloneNode(true);
    }

    // ===================================== changing them =====================================

    /** a package as the server names it: no spaces, and nothing that could be read as an option */
    private static final java.util.regex.Pattern PACKAGE = java.util.regex.Pattern.compile("[A-Za-z0-9_+][A-Za-z0-9._+:~=-]*");

    private void change(Element packagesElement, Element content) throws Exception
    {
        com.delcyon.capo.client.ClientPolicy policy = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPolicy();
        if (policy.isAllowed(com.delcyon.capo.client.ClientPolicy.Permission.packages) == false)
        {
            packagesElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow package changes - <packages enabled=\"false\"/> in " + policy.getPolicyFile());
            return;
        }
        boolean preview = "true".equals(packagesElement.getAttribute(Attributes.preview.toString()));
        java.util.Map<String, List<String>> requested = new java.util.LinkedHashMap<String, List<String>>();
        for (String kind : List.of("install", "upgrade", "downgrade", "remove"))
        {
            List<String> names = new java.util.ArrayList<String>();
            org.w3c.dom.NodeList nodes = packagesElement.getElementsByTagName(kind);
            for (int index = 0; index < nodes.getLength(); index++)
            {
                String name = nodes.item(index).getTextContent().trim();
                if (PACKAGE.matcher(name).matches() == false)
                {
                    throw new IllegalArgumentException("not a package name: " + name);
                }
                names.add(name);
            }
            if (names.isEmpty() == false)
            {
                requested.put(kind, names);
            }
        }
        String dnf = executable("/usr/bin/dnf", "/bin/dnf");
        String yum = executable("/usr/bin/yum", "/bin/yum");
        String aptGet = executable("/usr/bin/apt-get", "/bin/apt-get");
        String manager;
        if (dnf != null || yum != null)
        {
            manager = dnf != null ? "dnf" : "yum";
        }
        else if (aptGet != null)
        {
            manager = "apt-get";
        }
        else
        {
            throw new IllegalStateException("there's no dnf, yum or apt-get on this machine");
        }
        List<List<String>> commands = new java.util.ArrayList<List<String>>();
        for (java.util.Map.Entry<String, List<String>> request : requested.entrySet())
        {
            List<String> command = new java.util.ArrayList<String>();
            if (manager.equals("apt-get"))
            {
                command.add(aptGet);
                command.add(preview ? "-s" : "-y");
                if (request.getKey().equals("remove"))
                {
                    command.add("remove");
                }
                else
                {
                    command.add("--allow-downgrades");
                    command.add("install");
                }
            }
            else
            {
                command.add(dnf != null ? dnf : yum);
                command.add(preview ? "--assumeno" : "-y");
                //upgrading to a given version is installing it
                command.add(request.getKey().equals("upgrade") ? "install" : request.getKey());
            }
            command.addAll(request.getValue());
            commands.add(command);
        }
        String id = packagesElement.getAttribute(Attributes.id.toString());
        if (id.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("a change needs an id");
        }
        //in the background: it can take minutes, and this connection answers everything else
        ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPackages().start(id, manager, preview, commands);
        packagesElement.setAttribute(Attributes.manager.toString(), manager);
        packagesElement.setAttribute(Attributes.status.toString(), "running");
    }

    // ===================================== what can be installed =====================================

    /** the most packages a search answers with */
    private static final int MAXIMUM_AVAILABLE = 500;
    /** what a search may look for: a name or part of one, a path, a capability */
    private static final java.util.regex.Pattern TERM = java.util.regex.Pattern.compile("[A-Za-z0-9_+./*()-][A-Za-z0-9_+./*:()-]*");

    private void available(Element packagesElement, Element content) throws Exception
    {
        String term = packagesElement.getAttribute(Attributes.term.toString()).trim();
        boolean provides = "provides".equals(packagesElement.getAttribute(Attributes.by.toString()));
        if (TERM.matcher(term).matches() == false || term.startsWith("-"))
        {
            throw new IllegalArgumentException("search for a name, a path or a capability (letters, digits and . _ + - / * : ( )): " + term);
        }
        String dnf = executable("/usr/bin/dnf", "/bin/dnf");
        String yum = executable("/usr/bin/yum", "/bin/yum");
        String repoquery = executable("/usr/bin/repoquery", "/bin/repoquery");
        String aptCache = executable("/usr/bin/apt-cache", "/bin/apt-cache");
        List<String> lines = new java.util.ArrayList<String>();
        String format = "%{name}\t%{epoch}\t%{version}\t%{release}\t%{arch}\t%{repoid}\t%{summary}\n";
        String glob = provides || term.contains("*") ? term : "*" + term + "*";
        if (dnf != null || (yum != null && repoquery != null))
        {
            List<String> command = new java.util.ArrayList<String>();
            if (dnf != null)
            {
                command.addAll(List.of(dnf, "-q", SKIP_UNUSABLE_REPOSITORIES, "repoquery", "--available", "--latest-limit=1", "--qf", format));
            }
            else
            {
                command.addAll(List.of(repoquery, "-q", "--qf", format.replace("%{repoid}", "%{repo}")));
            }
            if (provides)
            {
                command.add("--whatprovides");
            }
            command.add(glob);
            packagesElement.setAttribute(Attributes.manager.toString(), dnf != null ? "dnf" : "yum");
            for (String line : run(command).split("\n"))
            {
                if (line.isBlank() == false && line.contains("\t"))
                {
                    lines.add(line.replace("(none)", ""));
                }
            }
        }
        else if (yum != null)
        {
            //no repoquery: yum list's columns are name.arch, [epoch:]version-release, repo
            packagesElement.setAttribute(Attributes.manager.toString(), "yum");
            List<String> command = provides ? List.of(yum, "-q", "provides", term) : List.of(yum, "-q", "list", "available", glob);
            for (String line : run(command).split("\n"))
            {
                String[] columns = line.trim().split("\\s+");
                if (columns.length == 3 && columns[0].contains(".") && columns[1].contains("-"))
                {
                    String name = columns[0].substring(0, columns[0].lastIndexOf('.'));
                    String arch = columns[0].substring(columns[0].lastIndexOf('.') + 1);
                    String evr = columns[1];
                    String epoch = evr.contains(":") ? evr.substring(0, evr.indexOf(':')) : "";
                    String versionRelease = evr.contains(":") ? evr.substring(evr.indexOf(':') + 1) : evr;
                    lines.add(String.join("\t", name, epoch, versionRelease.substring(0, versionRelease.lastIndexOf('-')), versionRelease.substring(versionRelease.lastIndexOf('-') + 1), arch, columns[2], ""));
                }
            }
        }
        else if (aptCache != null)
        {
            //apt-cache search: "name - summary"; the version installed is apt's choice
            packagesElement.setAttribute(Attributes.manager.toString(), "apt");
            List<String> command = provides ? List.of(aptCache, "search", "--", term) : List.of(aptCache, "search", "--names-only", "--", term.replace("*", ""));
            for (String line : run(command).split("\n"))
            {
                int dash = line.indexOf(" - ");
                if (dash > 0)
                {
                    lines.add(String.join("\t", line.substring(0, dash), "", "", "", "", "", line.substring(dash + 3)));
                }
            }
        }
        else
        {
            throw new IllegalStateException("there's no dnf, yum or apt-cache on this machine");
        }
        if (lines.size() > MAXIMUM_AVAILABLE)
        {
            packagesElement.setAttribute(Attributes.truncated.toString(), "true");
            lines = lines.subList(0, MAXIMUM_AVAILABLE);
        }
        packagesElement.setAttribute(Attributes.count.toString(), lines.size() + "");
        content.setTextContent(Base64.getEncoder().encodeToString(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)));
    }

    /** the newer versions the repositories have of what's installed */
    private void updates(Element packagesElement, Element content) throws Exception
    {
        String dnf = executable("/usr/bin/dnf", "/bin/dnf");
        String yum = executable("/usr/bin/yum", "/bin/yum");
        String apt = executable("/usr/bin/apt", "/bin/apt");
        List<String> lines = new java.util.ArrayList<String>();
        if (dnf != null)
        {
            packagesElement.setAttribute(Attributes.manager.toString(), "dnf");
            for (String line : run(List.of(dnf, "-q", SKIP_UNUSABLE_REPOSITORIES, "repoquery", "--upgrades", "--latest-limit=1", "--qf", "%{name}\t%{epoch}\t%{version}\t%{release}\t%{arch}\t%{repoid}\t%{summary}\n")).split("\n"))
            {
                if (line.isBlank() == false && line.contains("\t"))
                {
                    lines.add(line.replace("(none)", ""));
                }
            }
        }
        else if (yum != null)
        {
            //check-update ends 100 when there are updates, which isn't a failure
            packagesElement.setAttribute(Attributes.manager.toString(), "yum");
            for (String line : run(List.of(yum, "-q", "check-update"), 100).split("\n"))
            {
                String[] columns = line.trim().split("\\s+");
                if (columns.length == 3 && columns[0].contains(".") && columns[1].contains("-"))
                {
                    String evr = columns[1];
                    String epoch = evr.contains(":") ? evr.substring(0, evr.indexOf(':')) : "";
                    String versionRelease = evr.contains(":") ? evr.substring(evr.indexOf(':') + 1) : evr;
                    lines.add(String.join("\t", columns[0].substring(0, columns[0].lastIndexOf('.')), epoch, versionRelease.substring(0, versionRelease.lastIndexOf('-')), versionRelease.substring(versionRelease.lastIndexOf('-') + 1),
                            columns[0].substring(columns[0].lastIndexOf('.') + 1), columns[2], ""));
                }
            }
        }
        else if (apt != null)
        {
            //"name/suite version arch [upgradable from: old]"
            packagesElement.setAttribute(Attributes.manager.toString(), "apt");
            for (String line : run(List.of(apt, "list", "--upgradable")).split("\n"))
            {
                String[] columns = line.split("\\s+");
                if (columns.length >= 3 && columns[0].contains("/"))
                {
                    lines.add(String.join("\t", columns[0].substring(0, columns[0].indexOf('/')), "", columns[1], "", columns[2], columns[0].substring(columns[0].indexOf('/') + 1), ""));
                }
            }
        }
        else
        {
            throw new IllegalStateException("there's no dnf, yum or apt on this machine");
        }
        packagesElement.setAttribute(Attributes.count.toString(), lines.size() + "");
        content.setTextContent(Base64.getEncoder().encodeToString(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)));
    }

    /**
     * The kernels (and the other install-only packages kept in several versions) older than the newest installed - what
     * dnf repoquery --installonly --latest-limit=-1 names - and the kernel running, with whether it's one of them.
     * dnf only.
     */
    private void oldKernels(Element packagesElement, Element content) throws Exception
    {
        String dnf = executable("/usr/bin/dnf", "/bin/dnf");
        if (dnf == null)
        {
            throw new IllegalStateException("finding old kernels needs dnf");
        }
        String running = System.getProperty("os.version", "");
        packagesElement.setAttribute(Attributes.manager.toString(), "dnf");
        packagesElement.setAttribute(Attributes.running.toString(), running);
        List<String> old = new java.util.ArrayList<String>();
        boolean runningOld = false;
        for (String line : run(List.of(dnf, "-q", SKIP_UNUSABLE_REPOSITORIES, "repoquery", "--installonly", "--latest-limit=-1")).split("\n"))
        {
            line = line.trim();
            if (line.isEmpty() || PACKAGE.matcher(line).matches() == false)
            {
                continue;
            }
            old.add(line);
            //kernel-core-0:6.12.0-211.34.1.el10_2.x86_64 holds the release uname -r gives: 6.12.0-211.34.1.el10_2.x86_64
            if (running.isEmpty() == false && line.endsWith(running))
            {
                runningOld = true;
            }
        }
        packagesElement.setAttribute(Attributes.runningOld.toString(), runningOld + "");
        packagesElement.setAttribute(Attributes.count.toString(), old.size() + "");
        content.setTextContent(Base64.getEncoder().encodeToString(String.join("\n", old).getBytes(StandardCharsets.UTF_8)));
    }

    /** the package names asked for aren't sent back */
    private void removeRequests(Element packagesElement)
    {
        for (String kind : List.of("install", "upgrade", "downgrade", "remove"))
        {
            org.w3c.dom.NodeList nodes = packagesElement.getElementsByTagName(kind);
            for (int index = nodes.getLength() - 1; index >= 0; index--)
            {
                nodes.item(index).getParentNode().removeChild(nodes.item(index));
            }
        }
    }

    /** the package names a location is asked for: name-[epoch:]version-release.arch */
    private static final java.util.regex.Pattern NEVRA = java.util.regex.Pattern.compile("[A-Za-z0-9_+][A-Za-z0-9._+~^-]*-([0-9]+:)?[A-Za-z0-9._+~^]+-[A-Za-z0-9._+~^]+\\.[A-Za-z0-9_]+");

    /**
     * Where the repositories have these packages (content: base64, one a line): dnf repoquery --location, so the server
     * can fetch and check each one's signed header. Answers no to any question (a repository's key to import).
     */
    private void locations(Element packagesElement, Element content) throws Exception
    {
        Element asked = (Element) packagesElement.getElementsByTagName(CONTENT).item(0);
        String text = asked == null ? "" : new String(Base64.getDecoder().decode(asked.getTextContent().trim()), StandardCharsets.UTF_8);
        if (asked != null)
        {
            packagesElement.removeChild(asked);
        }
        //the file a repository has it in -> the name asked (the file leaves out an epoch)
        java.util.Map<String, String> wanted = new java.util.LinkedHashMap<String, String>();
        for (String nevra : text.split("\n"))
        {
            nevra = nevra.trim();
            if (NEVRA.matcher(nevra).matches())
            {
                wanted.put(nevra.replaceFirst("-[0-9]+:", "-"), nevra);
            }
        }
        String dnf = executable("/usr/bin/dnf", "/bin/dnf");
        String yum = executable("/usr/bin/yum", "/bin/yum");
        String repoquery = executable("/usr/bin/repoquery", "/bin/repoquery");
        //without yum-utils, yum's own module (it's how repoquery does it)
        String python = repoquery != null ? null : executable("/usr/bin/python2", "/usr/bin/python");
        if (dnf == null && (yum == null || (repoquery == null && python == null)))
        {
            throw new IllegalStateException("there's no dnf (or yum, with its repoquery or python) on this machine");
        }
        packagesElement.setAttribute(Attributes.manager.toString(), dnf != null ? "dnf" : "yum");
        StringBuilder lines = new StringBuilder();
        java.util.Set<String> found = new java.util.HashSet<String>();
        List<String> names = new java.util.ArrayList<String>(wanted.values());
        for (int start = 0; start < names.size(); start += OWNERS_PER_COMMAND)
        {
            List<String> command = new java.util.ArrayList<String>();
            if (dnf != null)
            {
                command.addAll(List.of(dnf, "-q", "--assumeno", SKIP_UNUSABLE_REPOSITORIES, "repoquery", "--location", "--"));
            }
            else if (repoquery != null)
            {
                command.addAll(List.of(repoquery, "-q", "--location"));
            }
            else
            {
                command.addAll(List.of(python, "-c", YUM_LOCATIONS));
            }
            command.addAll(names.subList(start, Math.min(names.size(), start + OWNERS_PER_COMMAND)));
            for (String line : run(command, java.util.stream.IntStream.range(1, 256).toArray()).split("\n"))
            {
                String url = line.trim();
                String file = url.replaceAll("^.*/", "").replaceAll("\\.rpm$", "");
                if (url.contains("://") && wanted.containsKey(file) && found.add(file))
                {
                    lines.append(wanted.get(file)).append('\t').append(url).append('\n');
                }
            }
        }
        packagesElement.setAttribute(Attributes.count.toString(), found.size() + "");
        content.setTextContent(Base64.getEncoder().encodeToString(lines.toString().getBytes(StandardCharsets.UTF_8)));
    }

    /** at most this many paths to an rpm command line */
    private static final int OWNERS_PER_COMMAND = 400;
    /** a package as rpm -q takes it, from tags every rpm has (rpm 4.8, RHEL 6's, has no NEVRA or NVRA) */
    private static final String RPM_NVRA = "%{NAME}-%{VERSION}-%{RELEASE}.%{ARCH}";
    /**
     * the files of the packages asked about: name, the package (name, epoch - "(none)" if it hasn't one - version,
     * release, arch), its header digest, digest algorithm, digest, mode, user, group, flags. {header} and {algorithm} are
     * the tags this rpm has for those, or nothing.
     */
    private static final String RPM_FILES_FORMAT = "[%{FILENAMES}\\t%{=NAME}\\t%{=EPOCH}\\t%{=VERSION}\\t%{=RELEASE}\\t%{=ARCH}\\t{header}\\t{algorithm}\\t%{FILEDIGESTS}\\t%{FILEMODES:octal}\\t%{FILEUSERNAME}\\t%{FILEGROUPNAME}\\t%{FILEFLAGS}\\n]";
    /** finds the repositories' copies with yum's own module, where yum-utils' repoquery isn't installed (RHEL 6) */
    private static final String YUM_LOCATIONS = String.join("\n",
            "import sys",
            "import yum",
            "base = yum.YumBase()",
            "base.preconf.debuglevel = 0",
            "base.preconf.errorlevel = 0",
            "base.conf.skip_if_unavailable = True",
            "wanted = set(sys.argv[1:])",
            "for p in base.pkgSack.returnPackages():",
            "    if '%s-%s-%s.%s' % (p.name, p.version, p.release, p.arch) in wanted:",
            "        sys.stdout.write(p.remote_url + '\\n')");

    /**
     * The format for the files of packages, with the tags this rpm has: a query naming one it doesn't know fails
     * whole, so an older rpm (4.8 has no SHA256HEADER) leaves that field empty - the server then goes by the package's
     * signature alone - and one before 4.6 has only md5 digests.
     */
    private String rpmFilesFormat(String rpm) throws Exception
    {
        java.util.Set<String> tags = new java.util.HashSet<String>(java.util.Arrays.asList(run(List.of(rpm, "--querytags")).toUpperCase().split("\\s+")));
        return RPM_FILES_FORMAT.replace("{header}", tags.contains("SHA256HEADER") ? "%{=SHA256HEADER}" : "")
                .replace("{algorithm}", tags.contains("FILEDIGESTALGO") ? "%{=FILEDIGESTALGO}" : "1");
    }

    /**
     * Which packages the paths (content: base64, one a line) are from. Two steps, so the answer only holds the paths
     * asked about: rpm -qf names the packages, then their file lists (rpm -q) give each path's digest, mode and owner
     * as installed. A path is also matched by its directory's real path (/lib64/x is /usr/lib64/x in the package).
     */
    private void owners(Element packagesElement, Element content) throws Exception
    {
        Element asked = (Element) packagesElement.getElementsByTagName(CONTENT).item(0);
        String text = asked == null ? "" : new String(Base64.getDecoder().decode(asked.getTextContent().trim()), StandardCharsets.UTF_8);
        //the path as the package would name it -> the path asked about
        java.util.Map<String, String> wanted = new java.util.LinkedHashMap<String, String>();
        for (String path : text.split("\n"))
        {
            if (path.startsWith("/") == false)
            {
                continue;
            }
            wanted.put(path, path);
            try
            {
                File file = new File(path);
                File parent = file.getParentFile();
                if (parent != null)
                {
                    String real = new File(parent.getCanonicalFile(), file.getName()).getPath();
                    wanted.putIfAbsent(real, path);
                }
            }
            catch (java.io.IOException unreadable)
            {
                //just as asked
            }
        }
        if (asked != null)
        {
            packagesElement.removeChild(asked);
        }
        String rpm = executable("/usr/bin/rpm", "/bin/rpm");
        String dpkgQuery = executable("/usr/bin/dpkg-query", "/bin/dpkg-query");
        StringBuilder lines = new StringBuilder();
        int count = 0;
        int[] anyExit = java.util.stream.IntStream.range(1, 256).toArray();
        List<String> paths = new java.util.ArrayList<String>(new java.util.LinkedHashSet<String>(wanted.values()));
        if (rpm != null)
        {
            packagesElement.setAttribute(Attributes.manager.toString(), "rpm");
            java.util.Set<String> packages = new java.util.TreeSet<String>();
            for (int start = 0; start < paths.size(); start += OWNERS_PER_COMMAND)
            {
                List<String> command = new java.util.ArrayList<String>(List.of(rpm, "-qf", "--qf", RPM_NVRA + "\n", "--"));
                command.addAll(paths.subList(start, Math.min(paths.size(), start + OWNERS_PER_COMMAND)));
                //rpm's exit is how many weren't owned
                for (String line : run(command, anyExit).split("\n"))
                {
                    if (line.isBlank() == false && line.contains(" ") == false)
                    {
                        packages.add(line.trim());
                    }
                }
            }
            List<String> named = new java.util.ArrayList<String>(packages);
            java.util.Set<String> seen = new java.util.HashSet<String>();
            String filesFormat = named.isEmpty() ? "" : rpmFilesFormat(rpm);
            for (int start = 0; start < named.size(); start += OWNERS_PER_COMMAND)
            {
                List<String> command = new java.util.ArrayList<String>(List.of(rpm, "-q", "--qf", filesFormat, "--"));
                command.addAll(named.subList(start, Math.min(named.size(), start + OWNERS_PER_COMMAND)));
                for (String line : run(command, anyExit).split("\n"))
                {
                    String[] fields = line.split("\t", -1);
                    if (fields.length < 13 || wanted.containsKey(fields[0]) == false)
                    {
                        continue;
                    }
                    String path = wanted.get(fields[0]);
                    //name-epoch:version-release.arch, as rpm's NEVRA (no epoch if it hasn't one)
                    String epoch = fields[2].matches("[0-9]+") ? fields[2] + ":" : "";
                    String nevra = fields[1] + "-" + epoch + fields[3] + "-" + fields[4] + "." + fields[5];
                    if (seen.add(path + "\t" + nevra) == false)
                    {
                        continue;
                    }
                    String header = fields[6].equals("(none)") ? "" : fields[6];
                    long flags = fields[12].matches("[0-9]+") ? Long.parseLong(fields[12]) : 0;
                    String mode = fields[9].length() > 4 ? fields[9].substring(fields[9].length() - 4) : fields[9];
                    lines.append(String.join("\t", path, nevra, header, fields[7], fields[8], mode, fields[10], fields[11], ((flags & 1) != 0) + "")).append('\n');
                    count++;
                }
            }
        }
        else if (dpkgQuery != null)
        {
            //dpkg names a path's package; its digests are md5 lists, not checked here
            packagesElement.setAttribute(Attributes.manager.toString(), "dpkg");
            for (int start = 0; start < paths.size(); start += OWNERS_PER_COMMAND)
            {
                List<String> command = new java.util.ArrayList<String>(List.of(dpkgQuery, "-S", "--"));
                command.addAll(paths.subList(start, Math.min(paths.size(), start + OWNERS_PER_COMMAND)));
                for (String line : run(command, anyExit).split("\n"))
                {
                    int colon = line.indexOf(": ");
                    if (colon <= 0 || wanted.containsKey(line.substring(colon + 2)) == false)
                    {
                        continue;
                    }
                    for (String name : line.substring(0, colon).split(", "))
                    {
                        lines.append(String.join("\t", wanted.get(line.substring(colon + 2)), name.trim(), "", "", "", "", "", "", "false")).append('\n');
                        count++;
                    }
                }
            }
        }
        else
        {
            throw new IllegalStateException("there's no rpm or dpkg-query on this machine");
        }
        packagesElement.setAttribute(Attributes.count.toString(), count + "");
        content.setTextContent(Base64.getEncoder().encodeToString(lines.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private String executable(String... candidates)
    {
        for (String candidate : candidates)
        {
            if (new File(candidate).canExecute())
            {
                return candidate;
            }
        }
        return null;
    }

    /**
     * a query leaves out a repository it can't use (its key not imported - the person asked said no - or its mirror
     * down) rather than failing
     */
    private static final String SKIP_UNUSABLE_REPOSITORIES = "--setopt=skip_if_unavailable=True";

    /**
     * Runs a fixed command, its output as text; a failure says what it wrote to stderr (an exit in alsoFine isn't one).
     * If it asks something (import this repository's key?) the query is held and the server told the question
     * (Asking); once it's answered the query runs again, and this picks the same process up where it was.
     */
    private String run(List<String> command, int... alsoFine) throws Exception
    {
        com.delcyon.capo.client.PromptingProcess process;
        StringBuffer output;
        StringBuffer errors;
        if (resumed != null && resumed.process.getCommand().equals(command))
        {
            process = resumed.process;
            output = resumed.output;
            errors = resumed.errors;
            resumed = null;
        }
        else
        {
            output = new StringBuffer();
            errors = new StringBuffer();
            clientPackages().letHeldGo(command.get(0));
            process = new com.delcyon.capo.client.PromptingProcess(command, output, errors, 0);
        }
        com.delcyon.capo.client.PromptingProcess.Outcome outcome = process.await(TIMEOUT_SECONDS * 1000);
        if (outcome.finished == false)
        {
            String id = clientPackages().hold(new com.delcyon.capo.client.ClientPackages.HeldQuery(process, output, errors, (Element) getControlElementDeclaration().cloneNode(true)));
            throw new Asking(id, outcome.question, outcome.detail);
        }
        boolean fine = outcome.exit == 0;
        for (int exit : alsoFine)
        {
            fine = fine || outcome.exit == exit;
        }
        if (fine == false)
        {
            throw new IllegalStateException(command.get(0) + " failed (" + outcome.exit + "): " + errors.toString().trim());
        }
        return output.toString();
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:packages is used through OnDemandService, not in scripts");
    }
}
