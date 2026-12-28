package com.delcyon.capo.resources;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.w3c.dom.Element;

import com.delcyon.capo.server.OnDemandService;

/**
 * A client's SELinux, asked of the machine (client:selinux): whether it's enforcing now and at boot, its booleans, the
 * denials in its audit log (grouped, each group keeping its audit lines for audit2allow), and its policy modules.
 */
public class SelinuxService implements com.delcyon.capo.security.Secured
{
    /** how long asking may take: listing booleans with semanage, or searching a big audit log, can take a while */
    private static final long TIMEOUT = 3 * 60 * 1000L;

    private final OnDemandService onDemandService;

    private final com.delcyon.capo.configuration.ConfigurationService configurationService;

    public SelinuxService(OnDemandService onDemandService, com.delcyon.capo.configuration.ConfigurationService configurationService)
    {
        this.configurationService = configurationService;
        this.onDemandService = onDemandService;
    }

    // ===================================== status =====================================

    /** whether SELinux is on, how it's enforcing now and at boot */
    public static class Status
    {
        public boolean enabled;
        /** now: enforcing, permissive or disabled */
        public String mode = "";
        /** at boot (SELINUX= in /etc/selinux/config): enforcing, permissive or disabled */
        public String bootMode = "";
        /** SELINUXTYPE=: targeted, mls... */
        public String policyType = "";
        /** a relabel is waiting for the next boot (/.autorelabel) */
        public boolean relabel;
        /** the SELinux tools installed */
        public final List<String> tools = new ArrayList<String>();
        /** what sestatus says */
        public String sestatus = "";

        public boolean has(String tool)
        {
            return tools.contains(tool);
        }
    }

    public Status status(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Element answer = ask(clientID, "status", Map.of(), null);
        Status status = new Status();
        status.enabled = "true".equals(answer.getAttribute("enabled"));
        status.mode = answer.getAttribute("mode");
        status.bootMode = answer.getAttribute("bootMode");
        status.policyType = answer.getAttribute("policyType");
        status.relabel = "true".equals(answer.getAttribute("relabel"));
        for (String tool : answer.getAttribute("tools").split(","))
        {
            if (tool.isBlank() == false)
            {
                status.tools.add(tool.trim());
            }
        }
        status.sestatus = content(answer);
        return status;
    }

    // ===================================== booleans =====================================

    /** a boolean: on or off now, and by default ("" when the machine can't say - no semanage) */
    public static class SeBoolean
    {
        public final String name;
        public final boolean on;
        public final String byDefault;
        public final String description;

        public SeBoolean(String line)
        {
            String[] fields = line.split("\t", -1);
            if (fields.length < 4)
            {
                throw new IllegalArgumentException("Not a boolean line: " + line);
            }
            name = fields[0];
            on = "on".equals(fields[1]);
            byDefault = fields[2];
            description = fields[3];
        }

        /** changed from its default (false when the default isn't known) */
        public boolean isChanged()
        {
            return byDefault.isEmpty() == false && ("on".equals(byDefault) != on);
        }
    }

    public List<SeBoolean> booleans(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        List<SeBoolean> booleans = new ArrayList<SeBoolean>();
        for (String line : content(ask(clientID, "booleans", Map.of(), null)).split("\n"))
        {
            if (line.isBlank() == false)
            {
                booleans.add(new SeBoolean(line));
            }
        }
        return booleans;
    }

    // ===================================== denials =====================================

    /** what was denied, the same way, some number of times: its audit lines kept for audit2allow and audit2why */
    public static class Denial
    {
        /** the command (comm=) */
        public String command = "";
        /** the source and target types (the third field of scontext and tcontext: httpd_t, var_log_t) */
        public String source = "";
        public String target = "";
        public String targetClass = "";
        public String permissions = "";
        /** a path or name it was for (the first seen) */
        public String path = "";
        /** it was only logged: the domain (or the machine) is permissive */
        public boolean permissive;
        public int count;
        /** the last time, ms */
        public long last;
        public final List<String> lines = new ArrayList<String>();

        public String key()
        {
            return String.join("|", command, source, target, targetClass, permissions);
        }

        /** "httpd_t → var_log_t file { read open }" */
        public String describe()
        {
            return source + " \u2192 " + target + " " + targetClass + " { " + permissions + " }";
        }
    }

    /** an AVC line's parts */
    private static final Pattern AVC = Pattern.compile("avc:\\s+denied\\s+\\{\\s*([^}]*?)\\s*\\}");
    private static final Pattern TIME = Pattern.compile("msg=audit\\((\\d+)\\.\\d+:\\d+\\)");

    /** the denials since (boot, recent, today, yesterday, this-week, this-month), grouped: the most recent first */
    public List<Denial> denials(String clientID, String since) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return groupDenials(content(ask(clientID, "denials", Map.of("since", since), null)));
    }

    /** ausearch's output as groups of the same denial */
    public List<Denial> groupDenials(String audit)
    {
        Map<String, Denial> groups = new LinkedHashMap<String, Denial>();
        for (String line : audit.split("\n"))
        {
            Matcher avc = AVC.matcher(line);
            if (line.startsWith("type=") == false || avc.find() == false)
            {
                continue;
            }
            Denial denial = new Denial();
            denial.permissions = avc.group(1).trim().replaceAll("\\s+", " ");
            denial.command = field(line, "comm");
            denial.source = type(field(line, "scontext"));
            denial.target = type(field(line, "tcontext"));
            denial.targetClass = field(line, "tclass");
            denial.path = field(line, "path").isEmpty() ? field(line, "name") : field(line, "path");
            denial.permissive = "1".equals(field(line, "permissive"));
            Denial group = groups.computeIfAbsent(denial.key(), key -> denial);
            group.count++;
            group.lines.add(line);
            Matcher time = TIME.matcher(line);
            if (time.find())
            {
                group.last = Math.max(group.last, Long.parseLong(time.group(1)) * 1000);
            }
        }
        List<Denial> denials = new ArrayList<Denial>(groups.values());
        denials.sort((one, other) -> Long.compare(other.last, one.last));
        return denials;
    }

    /** name="value" or name=value in an audit line; "" when it isn't there */
    private String field(String line, String name)
    {
        Matcher matcher = Pattern.compile("(?:^|\\s)" + Pattern.quote(name) + "=(\"([^\"]*)\"|(\\S+))").matcher(line);
        if (matcher.find() == false)
        {
            return "";
        }
        return matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
    }

    /** system_u:system_r:httpd_t:s0 -> httpd_t */
    private String type(String context)
    {
        String[] parts = context.split(":");
        return parts.length >= 3 ? parts[2] : context;
    }

    /** the rules that would allow these denials (audit2allow; with a module name, as a module's .te) - only text */
    public String audit2allow(String clientID, List<Denial> denials, String moduleName) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Map<String, String> attributes = new LinkedHashMap<String, String>();
        if (moduleName != null && moduleName.isBlank() == false)
        {
            attributes.put("name", moduleName.trim());
        }
        return content(ask(clientID, "audit2allow", attributes, lines(denials)));
    }

    /** why each was denied, and whether a boolean would allow it (audit2why) */
    public String audit2why(String clientID, List<Denial> denials) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return content(ask(clientID, "audit2why", Map.of(), lines(denials)));
    }

    private String lines(List<Denial> denials)
    {
        StringBuilder lines = new StringBuilder();
        for (Denial denial : denials)
        {
            denial.lines.forEach(line -> lines.append(line).append("\n"));
        }
        return lines.toString();
    }

    // ===================================== modules =====================================

    /** a policy module installed: its priority (100 the distribution's, 400 one added locally), name, kind and whether it's enabled */
    public static class Module
    {
        public final String priority;
        public final String name;
        public final String kind;
        public final boolean enabled;

        public Module(String line)
        {
            String[] fields = line.split("\t", -1);
            if (fields.length < 4)
            {
                throw new IllegalArgumentException("Not a module line: " + line);
            }
            priority = fields[0];
            name = fields[1];
            kind = fields[2];
            enabled = "enabled".equals(fields[3]);
        }

        /** added on this machine, not the distribution's (priority above 100) */
        public boolean isLocal()
        {
            try
            {
                return Integer.parseInt(priority) > 100;
            }
            catch (NumberFormatException exception)
            {
                return false;
            }
        }
    }

    public List<Module> modules(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        List<Module> modules = new ArrayList<Module>();
        for (String line : content(ask(clientID, "modules", Map.of(), null)).split("\n"))
        {
            if (line.isBlank() == false)
            {
                modules.add(new Module(line));
            }
        }
        return modules;
    }

    // ===================================== the library =====================================

    /** where the modules' sources are kept in the configuration library: selinux/&lt;name&gt;.te, versioned */
    public static final String LIBRARY_FOLDER = "selinux/";
    /** module &lt;name&gt; &lt;version&gt;;  or, in the reference policy's style, policy_module(&lt;name&gt;, &lt;version&gt;) */
    private static final Pattern MODULE_LINE = Pattern.compile("(?m)^\\s*(?:module\\s+([A-Za-z][A-Za-z0-9_]*)\\s+([^;\\s]+)\\s*;|policy_module\\(\\s*([A-Za-z][A-Za-z0-9_]*)\\s*,\\s*([^)\\s]+)\\s*\\))");
    private static final int MAXIMUM_SOURCE = 1024 * 1024;

    /** a module's source in the library: its .te, and in the reference policy's style its .if and .fc (or null) */
    public static class LibraryModule
    {
        public final String name;
        /** what its module line says (1.0) */
        public final String version;
        public final String source;
        public final String interfaceSource;
        public final String fileContexts;

        LibraryModule(String name, String source)
        {
            this(name, source, null, null);
        }

        LibraryModule(String name, String source, String interfaceSource, String fileContexts)
        {
            this.name = name;
            this.source = source;
            this.interfaceSource = interfaceSource;
            this.fileContexts = fileContexts;
            Matcher matcher = MODULE_LINE.matcher(source);
            this.version = matcher.find() ? (matcher.group(2) != null ? matcher.group(2) : matcher.group(4)) : "";
        }

        /** policy_module(...), or a .if or .fc: built with the devel Makefile */
        public boolean isReferenceStyle()
        {
            Matcher matcher = MODULE_LINE.matcher(source);
            return (matcher.find() && matcher.group(3) != null) || interfaceSource != null || fileContexts != null;
        }

        /** its files' names: name.te, and name.if and name.fc when it has them */
        public String files()
        {
            return name + ".te" + (interfaceSource == null ? "" : ", .if") + (fileContexts == null ? "" : ", .fc");
        }

        /** its library file's name, and its path in the repository (for its versions) */
        public String file()
        {
            return LIBRARY_FOLDER + name + ".te";
        }
    }

    /** the library's modules, by name */
    public List<LibraryModule> library() throws Exception
    {
        List<LibraryModule> modules = new ArrayList<LibraryModule>();
        for (String file : configurationService.listLibrary())
        {
            if (file.startsWith(LIBRARY_FOLDER) && file.endsWith(".te") && file.indexOf('/', LIBRARY_FOLDER.length()) < 0)
            {
                modules.add(libraryModule(file.substring(LIBRARY_FOLDER.length(), file.length() - 3)));
            }
        }
        modules.sort(java.util.Comparator.comparing((LibraryModule one) -> one.name));
        return modules;
    }

    /** one of the library's modules, or null */
    public LibraryModule libraryModule(String name) throws Exception
    {
        byte[] content = configurationService.getLibraryFile(LIBRARY_FOLDER + moduleName(name) + ".te");
        return content == null ? null : new LibraryModule(name, new String(content, StandardCharsets.UTF_8), libraryText(name + ".if"), libraryText(name + ".fc"));
    }

    private String libraryText(String file) throws Exception
    {
        byte[] content = configurationService.getLibraryFile(LIBRARY_FOLDER + file);
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /** the module a .te declares: its name, or why it isn't one */
    public String declaredName(String source)
    {
        if (source == null || source.isBlank())
        {
            throw new IllegalArgumentException("No module source (.te) given");
        }
        Matcher matcher = MODULE_LINE.matcher(source);
        if (matcher.find() == false)
        {
            throw new IllegalArgumentException("It doesn't say which module it is: a .te starts with  module <name> <version>;  or  policy_module(<name>, <version>)");
        }
        return matcher.group(1) != null ? matcher.group(1) : matcher.group(3);
    }

    /**
     * saved in the library, each file changed as a new version (its name is the one its module line says); a .if or
     * .fc that's blank or null is left out - and taken out if it was there
     */
    public LibraryModule saveToLibrary(String name, String source, String interfaceSource, String fileContexts) throws Exception
    {
        String declared = declaredName(source);
        if (name != null && name.isEmpty() == false && declared.equals(name) == false)
        {
            throw new IllegalArgumentException("Its source says module " + declared + ", not " + name);
        }
        LibraryModule existing = libraryModule(declared);
        saveIfChanged(declared + ".te", existing == null ? null : existing.source, source);
        saveIfChanged(declared + ".if", existing == null ? null : existing.interfaceSource, interfaceSource);
        saveIfChanged(declared + ".fc", existing == null ? null : existing.fileContexts, fileContexts);
        return libraryModule(declared);
    }

    private void saveIfChanged(String file, String was, String now) throws Exception
    {
        boolean none = now == null || now.isBlank();
        if (none && was != null)
        {
            configurationService.deleteLibraryFile(LIBRARY_FOLDER + file);
        }
        else if (none == false && now.equals(was) == false)
        {
            configurationService.saveLibraryFile(LIBRARY_FOLDER + file, now.getBytes(StandardCharsets.UTF_8));
        }
    }

    /**
     * .te files read from a machine into the library: one (/root/wazuh_control.te), or every .te in a directory
     * (/root) - each one's result, "name: saved" or "file: couldn't ...", in order
     */
    public List<String> importToLibrary(String clientID, String path) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        if (path == null || path.startsWith("/") == false)
        {
            throw new IllegalArgumentException("Give the whole path on the machine: a .te (/root/mymodule.te) or a directory of them (/root)");
        }
        Element listing = onDemandService.list(clientID, path, TIMEOUT);
        if (listing.hasAttribute("refused"))
        {
            throw new IllegalStateException(path + ": refused - " + listing.getAttribute("refused"));
        }
        if ("false".equals(listing.getAttribute("exists")))
        {
            throw new IllegalArgumentException("There's no " + path + " on " + clientID);
        }
        List<String> files = new ArrayList<String>();
        java.util.Set<String> present = new java.util.HashSet<String>();
        if ("directory".equals(listing.getAttribute("type")))
        {
            org.w3c.dom.NodeList entries = listing.getElementsByTagName(com.delcyon.capo.controller.elements.ListElement.ENTRY);
            for (int index = 0; index < entries.getLength(); index++)
            {
                String name = ((Element) entries.item(index)).getAttribute("name");
                present.add(path.replaceAll("/+$", "") + "/" + name);
                if (name.endsWith(".te"))
                {
                    files.add(path.replaceAll("/+$", "") + "/" + name);
                }
            }
            if (files.isEmpty())
            {
                throw new IllegalArgumentException("There's no .te in " + path);
            }
            java.util.Collections.sort(files);
        }
        else
        {
            files.add(path);
        }
        List<String> said = new ArrayList<String>();
        for (String file : files)
        {
            try
            {
                String name = file.substring(file.lastIndexOf('/') + 1).replaceAll("\\.te$", "");
                LibraryModule before = name.matches("[A-Za-z][A-Za-z0-9_]*") ? libraryModule(name) : null;
                LibraryModule module = importOne(clientID, file, present);
                boolean same = before != null && before.source.equals(module.source) && java.util.Objects.equals(before.interfaceSource, module.interfaceSource) && java.util.Objects.equals(before.fileContexts, module.fileContexts);
                said.add(module.name + " " + module.version + ": " + (same ? "unchanged" : before == null ? "saved" : "saved as a new version") + " (from " + file + ", " + module.files() + ")");
            }
            catch (Exception exception)
            {
                said.add(file + ": couldn't - " + exception.getMessage());
            }
        }
        return said;
    }

    /** a .te, and its .if and .fc beside it (in present, when the directory was listed; asked for otherwise) */
    private LibraryModule importOne(String clientID, String path, java.util.Set<String> present) throws Exception
    {
        String base = path.endsWith(".te") ? path.substring(0, path.length() - 3) : path;
        String interfaceSource = sibling(clientID, base + ".if", present);
        String fileContexts = sibling(clientID, base + ".fc", present);
        byte[] content = onDemandService.read(clientID, path, MAXIMUM_SOURCE, TIMEOUT);
        if (content == null)
        {
            throw new IllegalArgumentException("There's no " + path + " on " + clientID);
        }
        return saveToLibrary(null, new String(content, StandardCharsets.UTF_8), interfaceSource, fileContexts);
    }

    private String sibling(String clientID, String path, java.util.Set<String> present) throws Exception
    {
        if (present.isEmpty() == false && present.contains(path) == false)
        {
            return null;
        }
        Element listing = onDemandService.list(clientID, path, TIMEOUT);
        if ("false".equals(listing.getAttribute("exists")) || listing.hasAttribute("refused"))
        {
            return null;
        }
        byte[] content = onDemandService.read(clientID, path, MAXIMUM_SOURCE, TIMEOUT);
        return content == null ? null : new String(content, StandardCharsets.UTF_8);
    }

    /** a module's source taken out of the library (machines it's installed on keep it) */
    public void deleteFromLibrary(String name) throws Exception
    {
        LibraryModule module = libraryModule(name);
        if (module == null)
        {
            throw new IllegalArgumentException("There's no module " + name + " in the library");
        }
        configurationService.deleteLibraryFile(LIBRARY_FOLDER + name + ".te");
        for (String file : List.of(name + ".if", name + ".fc"))
        {
            if (configurationService.getLibraryFile(LIBRARY_FOLDER + file) != null)
            {
                configurationService.deleteLibraryFile(LIBRARY_FOLDER + file);
            }
        }
    }

    /** the library's module built and installed on a machine */
    public Changed installFromLibrary(String clientID, String name) throws Exception
    {
        LibraryModule module = libraryModule(name);
        if (module == null)
        {
            throw new IllegalArgumentException("There's no module " + name + " in the library");
        }
        return buildModule(clientID, module.name, module.source, module.interfaceSource, module.fileContexts, true);
    }

    private String moduleName(String name)
    {
        if (name == null || name.matches("[A-Za-z][A-Za-z0-9_]*") == false)
        {
            throw new IllegalArgumentException("Not a module's name: " + name + " (letters, digits and _)");
        }
        return name;
    }

    // ===================================== changing =====================================

    /** how long a change may take: setsebool -P and installing a module rebuild the policy */
    private static final long CHANGE_TIMEOUT = 6 * 60 * 1000L;

    /** what a change did: its exit (0 worked) and what it said */
    public static class Changed
    {
        public final int exit;
        public final String output;

        Changed(Element answer, String output)
        {
            int code;
            try
            {
                code = Integer.parseInt(answer.getAttribute("exit"));
            }
            catch (NumberFormatException exception)
            {
                code = -1;
            }
            this.exit = code;
            this.output = output;
        }

        public boolean worked()
        {
            return exit == 0;
        }
    }

    /** enforcing or permissive now (setenforce), until the next boot */
    public Changed enforce(String clientID, String mode) throws Exception
    {
        return change(clientID, "enforce", Map.of("mode", mode), null);
    }

    /** enforcing, permissive or disabled from the next boot (/etc/selinux/config) */
    public Changed boot(String clientID, String mode) throws Exception
    {
        return change(clientID, "boot", Map.of("mode", mode), null);
    }

    /** a boolean on or off: now, and at boot too when persist (setsebool -P) */
    public Changed setBoolean(String clientID, String name, boolean on, boolean persist) throws Exception
    {
        return change(clientID, "boolean", Map.of("name", name, "value", on ? "on" : "off", "persist", persist + ""), null);
    }

    /** a module built on the client from its .te - installed (semodule -i) when install, else only seen to build */
    public Changed buildModule(String clientID, String name, String source, String interfaceSource, String fileContexts, boolean install) throws Exception
    {
        Map<String, String> attributes = new LinkedHashMap<String, String>();
        attributes.put("name", name);
        //its .if and .fc ride along, base64
        if (interfaceSource != null && interfaceSource.isBlank() == false)
        {
            attributes.put("interfaceSource", Base64.getEncoder().encodeToString(interfaceSource.getBytes(StandardCharsets.UTF_8)));
        }
        if (fileContexts != null && fileContexts.isBlank() == false)
        {
            attributes.put("fileContexts", Base64.getEncoder().encodeToString(fileContexts.getBytes(StandardCharsets.UTF_8)));
        }
        return change(clientID, install ? "module-install" : "module-build", attributes, source);
    }

    /** remove, enable or disable a module */
    public Changed module(String clientID, String action, String name) throws Exception
    {
        if (List.of("remove", "enable", "disable").contains(action) == false)
        {
            throw new IllegalArgumentException("A module is removed, enabled or disabled, not " + action);
        }
        return change(clientID, "module-" + action, Map.of("name", name), null);
    }

    private Changed change(String clientID, String action, Map<String, String> attributes, String input) throws Exception
    {
        require(com.delcyon.capo.security.Permission.SELINUX_CHANGE, clientID);
        Element answer = onDemandService.ask(clientID, session -> session.selinux(action, attributes, input), CHANGE_TIMEOUT);
        com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.INFO, "SELinux on " + clientID + ": " + action + " " + attributes + ", exit " + answer.getAttribute("exit"));
        return new Changed(answer, content(answer));
    }

    // ===================================== asking =====================================

    private Element ask(String clientID, String action, Map<String, String> attributes, String input) throws Exception
    {
        return onDemandService.ask(clientID, session -> session.selinux(action, attributes, input), TIMEOUT);
    }

    private String content(Element answer)
    {
        org.w3c.dom.Node content = answer.getElementsByTagName("content").item(0);
        return content == null || content.getTextContent().isBlank() ? "" : new String(Base64.getDecoder().decode(content.getTextContent().trim()), StandardCharsets.UTF_8);
    }
}
