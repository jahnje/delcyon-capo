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
        action, manager, count, error, preview, refused, exit, term, by, truncated, id, status, javaReplaced, running, runningOld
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
            if ("status".equals(getAttributeValue(Attributes.action)))
            {
                com.delcyon.capo.client.ClientPackages changes = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPackages();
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
            StringBuffer output = new StringBuffer();
            int exit = ((com.delcyon.capo.client.CapoClient) CapoApplication.getApplication()).getPackages().run(List.of(yum, "-q", "check-update"), output);
            if (exit != 0 && exit != 100)
            {
                throw new IllegalStateException("yum check-update failed (" + exit + "): " + output);
            }
            for (String line : output.toString().split("\n"))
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
     * a query leaves out a repository it can't use (its key not imported, its mirror down) rather than failing - or,
     * before stdin was closed, waiting for good for someone to say whether to import its key
     */
    private static final String SKIP_UNUSABLE_REPOSITORIES = "--setopt=skip_if_unavailable=True";

    /**
     * Runs a fixed command, its output as text; a failure says what it wrote to stderr. It has nothing on stdin, so a
     * question (import this key?) is answered no at once instead of waiting; its output goes to files while it runs, so
     * it can't fill a pipe and stop, and it's stopped once it's taken TIMEOUT_SECONDS.
     */
    private String run(List<String> command) throws Exception
    {
        File output = File.createTempFile("capo-packages", ".out");
        File errors = File.createTempFile("capo-packages", ".err");
        try
        {
            Process process = new ProcessBuilder(command).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null"))).redirectOutput(output).redirectError(errors).start();
            if (process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) == false)
            {
                process.destroyForcibly();
                throw new IllegalStateException(command.get(0) + " took longer than " + TIMEOUT_SECONDS + " s");
            }
            if (process.exitValue() != 0)
            {
                throw new IllegalStateException(command.get(0) + " failed (" + process.exitValue() + "): " + java.nio.file.Files.readString(errors.toPath(), StandardCharsets.UTF_8).trim());
            }
            return java.nio.file.Files.readString(output.toPath(), StandardCharsets.UTF_8);
        }
        finally
        {
            output.delete();
            errors.delete();
        }
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:packages is used through OnDemandService, not in scripts");
    }
}
