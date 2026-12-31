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
public class SelinuxService implements com.delcyon.capo.security.Secured, com.delcyon.capo.server.RepositoryDocuments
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
        keep(clientID, "status", null, status);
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
        /** set on the machine (setsebool -P, semanage -C), not as its policy comes */
        public final boolean local;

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
            local = fields.length > 4 && fields[4].equals("local");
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
        String listed = content(ask(clientID, "booleans", Map.of(), null));
        keep(clientID, "booleans", listed, null);
        for (String line : listed.split("\n"))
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

    /** the denials since (as denials), only what was denied at or after afterMs (0 all), grouped */
    public List<Denial> denials(String clientID, String since, long afterMs) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return groupDenials(content(ask(clientID, "denials", Map.of("since", since), null)), afterMs);
    }

    /** how many denials a client's audit log has had since a time: by the denied (scontext) domain, and in each by class */
    public static class DenialCount
    {
        /** when it was counted, and from when (ms) */
        public long checked;
        public long from;
        /** SELinux is on (enforcing or permissive); when it isn't, nothing's counted */
        public boolean selinux;
        /** enforcing, permissive or disabled */
        public String mode = "";
        public int total;
        /** of them, those only logged (the domain or machine permissive) */
        public int permissive;
        /** why it couldn't be counted, or "" */
        public String problem = "";
        /** domain (httpd_t) -> class (file, dir) -> count, the most denied first */
        public final Map<String, Map<String, Integer>> byDomain = new LinkedHashMap<String, Map<String, Integer>>();

        public int count(String domain)
        {
            return byDomain.getOrDefault(domain, Map.of()).values().stream().mapToInt(Integer::intValue).sum();
        }

        /** "httpd_t 8 (file 6, dir 2); sshd_t 1 (sock_file 1)" */
        public String describe()
        {
            List<String> parts = new ArrayList<String>();
            byDomain.forEach((domain, classes) -> {
                List<String> each = new ArrayList<String>();
                classes.forEach((kind, count) -> each.add(kind + " " + count));
                parts.add(domain + " " + count(domain) + " (" + String.join(", ", each) + ")");
            });
            return String.join("; ", parts);
        }
    }

    /** how far before a time ausearch has to look (its -ts keywords): the smallest that surely covers it */
    public String sinceKeyword(long from, long now)
    {
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        java.time.LocalDate today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
        //an hour's slack each way: a clock change, or the client's clock a little off the server's
        long slack = 60 * 60 * 1000L;
        if (from >= today.atStartOfDay(zone).toInstant().toEpochMilli() + slack)
        {
            return "today";
        }
        if (from >= today.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() + slack)
        {
            return "yesterday";
        }
        if (from >= today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli() + slack)
        {
            return "this-month";
        }
        return "boot";
    }

    /**
     * the denials since a time (ms) in its audit log, counted by domain and class; SELinux off, nothing's counted.
     * Only reads.
     */
    public DenialCount countDenials(String clientID, long from) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        DenialCount count = new DenialCount();
        count.checked = System.currentTimeMillis();
        count.from = from;
        Status status = status(clientID);
        count.mode = status.mode;
        count.selinux = status.enabled && "disabled".equals(status.mode) == false;
        if (count.selinux == false)
        {
            return count;
        }
        if (status.tools.contains("ausearch") == false)
        {
            count.problem = "ausearch isn't installed (audit)";
            return count;
        }
        Map<String, Map<String, Integer>> byDomain = new LinkedHashMap<String, Map<String, Integer>>();
        for (Denial denial : denials(clientID, sinceKeyword(from, count.checked), from))
        {
            count.total += denial.count;
            count.permissive += denial.permissive ? denial.count : 0;
            String domain = denial.source.isEmpty() ? "(unknown)" : denial.source;
            String kind = denial.targetClass.isEmpty() ? "(unknown)" : denial.targetClass;
            byDomain.computeIfAbsent(domain, key -> new LinkedHashMap<String, Integer>()).merge(kind, denial.count, Integer::sum);
        }
        //the most denied first, and in each the most denied class first
        byDomain.entrySet().stream().sorted((one, other) -> Integer.compare(sum(other.getValue()), sum(one.getValue()))).forEach(entry -> {
            Map<String, Integer> classes = new LinkedHashMap<String, Integer>();
            entry.getValue().entrySet().stream().sorted((one, other) -> Integer.compare(other.getValue(), one.getValue())).forEach(kind -> classes.put(kind.getKey(), kind.getValue()));
            count.byDomain.put(entry.getKey(), classes);
        });
        return count;
    }

    private int sum(Map<String, Integer> counts)
    {
        return counts.values().stream().mapToInt(Integer::intValue).sum();
    }

    /** ausearch's output as groups of the same denial */
    public List<Denial> groupDenials(String audit)
    {
        return groupDenials(audit, 0);
    }

    /** only what was denied at or after sinceMs (0 all) */
    public List<Denial> groupDenials(String audit, long sinceMs)
    {
        Map<String, Denial> groups = new LinkedHashMap<String, Denial>();
        for (String raw : audit.split("\n"))
        {
            //auditd with name_format set starts each line node=<host>
            String line = raw.startsWith("node=") && raw.indexOf(' ') > 0 ? raw.substring(raw.indexOf(' ') + 1) : raw;
            Matcher avc = AVC.matcher(line);
            if (line.startsWith("type=") == false || avc.find() == false)
            {
                continue;
            }
            Matcher when = TIME.matcher(line);
            if (sinceMs > 0 && (when.find() == false || Long.parseLong(when.group(1)) * 1000 < sinceMs / 1000 * 1000))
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
        /** when it was installed (ms; 0 not known - a client before 0.1.18.53) */
        public final long installed;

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
            long when = 0;
            try
            {
                when = fields.length > 4 ? Long.parseLong(fields[4].trim()) : 0;
            }
            catch (NumberFormatException exception)
            {
                //not known
            }
            installed = when;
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
        String listed = content(ask(clientID, "modules", Map.of(), null));
        keep(clientID, "modules", listed, null);
        for (String line : listed.split("\n"))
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
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        String declared = declaredName(source);
        if (name != null && name.isEmpty() == false && declared.equals(name) == false)
        {
            throw new IllegalArgumentException("Its source says module " + declared + ", not " + name);
        }
        LibraryModule existing = libraryModule(declared);
        //a changed module says it's newer: what's installed then says which it is
        if (existing != null && existing.source.equals(source) == false && existing.version.equals(new LibraryModule(declared, source).version))
        {
            source = new PolicyModule(declared, source, fileContexts).bumpedTe();
        }
        boolean changed = existing == null || existing.source.equals(source) == false || java.util.Objects.equals(blankAsNull(existing.interfaceSource), blankAsNull(interfaceSource)) == false || java.util.Objects.equals(blankAsNull(existing.fileContexts), blankAsNull(fileContexts)) == false;
        saveIfChanged(declared + ".te", existing == null ? null : existing.source, source);
        saveIfChanged(declared + ".if", existing == null ? null : existing.interfaceSource, interfaceSource);
        saveIfChanged(declared + ".fc", existing == null ? null : existing.fileContexts, fileContexts);
        LibraryModule saved = libraryModule(declared);
        if (changed)
        {
            logSave(saved, existing == null ? "made" : "saved");
        }
        return saved;
    }

    private String blankAsNull(String text)
    {
        return text == null || text.isBlank() ? null : text;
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
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        LibraryModule module = libraryModule(name);
        if (module == null)
        {
            throw new IllegalArgumentException("There's no module " + name + " in the library");
        }
        configurationService.deleteLibraryFile(LIBRARY_FOLDER + name + ".te");
        for (String file : List.of(name + ".if", name + ".fc", name + ".xml"))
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

    // ===================================== a module's workspace =====================================

    /** a library module beside the one installed on a client: built here as semodule -i would, compared as CIL */
    public static class Comparison
    {
        /** same, different, not-installed, build-failed, not-in-library */
        public String state = "";
        /** the library's version compared */
        public String version = "";
        public long at;
        /** CIL lines only the installed one has, and only the library's */
        public final List<String> onlyInstalled = new ArrayList<String>();
        public final List<String> onlyLibrary = new ArrayList<String>();
        /** what building it said, when it didn't build */
        public String output = "";

        public String describe()
        {
            return switch (state)
            {
                case "same" -> "installed, the same as the library's " + version;
                case "different" -> "installed, but not the library's " + version + " (" + onlyInstalled.size() + " lines only installed, " + onlyLibrary.size() + " only in the library's)";
                case "not-installed" -> "not installed";
                case "build-failed" -> "the library's " + version + " doesn't build there";
                default -> "not in the library";
            };
        }
    }

    /**
     * The library's module compared with the one installed on the client: built there (nothing installed), turned into
     * CIL, beside what semodule -E gives - so a module installed or changed by hand shows. Kept as its last comparison.
     */
    public Comparison compare(String clientID, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Comparison comparison = new Comparison();
        comparison.at = System.currentTimeMillis();
        LibraryModule module = libraryModule(moduleName(name));
        if (module == null)
        {
            comparison.state = "not-in-library";
            return comparison;
        }
        comparison.version = module.version;
        Map<String, String> attributes = new LinkedHashMap<String, String>();
        attributes.put("name", module.name);
        if (module.interfaceSource != null && module.interfaceSource.isBlank() == false)
        {
            attributes.put("interfaceSource", Base64.getEncoder().encodeToString(module.interfaceSource.getBytes(StandardCharsets.UTF_8)));
        }
        if (module.fileContexts != null && module.fileContexts.isBlank() == false)
        {
            attributes.put("fileContexts", Base64.getEncoder().encodeToString(module.fileContexts.getBytes(StandardCharsets.UTF_8)));
        }
        Element answer = onDemandService.ask(clientID, session -> session.selinux("module-compare", attributes, module.source), CHANGE_TIMEOUT);
        if (answer.getAttribute("error").isEmpty() == false)
        {
            throw new IllegalStateException(answer.getAttribute("error"));
        }
        parseComparison(content(answer), comparison);
        keepComparison(clientID, module.name, comparison);
        return comparison;
    }

    /** what the client's compare said: its first line the state, then -installed / +library lines */
    public void parseComparison(String said, Comparison comparison)
    {
        String[] lines = said.split("\n", -1);
        String first = lines.length == 0 ? "" : lines[0].trim();
        comparison.state = switch (first)
        {
            case "SAME" -> "same";
            case "DIFFERENT" -> "different";
            case "NOT-INSTALLED" -> "not-installed";
            default -> "build-failed";
        };
        for (int index = 1; index < lines.length; index++)
        {
            if (comparison.state.equals("different") && lines[index].startsWith("-"))
            {
                comparison.onlyInstalled.add(lines[index].substring(1));
            }
            else if (comparison.state.equals("different") && lines[index].startsWith("+"))
            {
                comparison.onlyLibrary.add(lines[index].substring(1));
            }
        }
        if (comparison.state.equals("build-failed"))
        {
            comparison.output = said.substring(Math.min(said.length(), first.length())).trim();
        }
    }

    private synchronized void keepComparison(String clientID, String name, Comparison comparison) throws Exception
    {
        org.w3c.dom.Document document = keptDocument(clientID);
        Element root = document.getDocumentElement();
        org.w3c.dom.NodeList compared = root.getElementsByTagName("compared");
        for (int index = compared.getLength() - 1; index >= 0; index--)
        {
            if (((Element) compared.item(index)).getAttribute("name").equals(name))
            {
                root.removeChild(compared.item(index));
            }
        }
        Element one = document.createElement("compared");
        one.setAttribute("name", name);
        one.setAttribute("state", comparison.state);
        one.setAttribute("version", comparison.version);
        one.setAttribute("at", comparison.at + "");
        one.setAttribute("differences", comparison.onlyInstalled.size() + comparison.onlyLibrary.size() + "");
        root.appendChild(one);
        writeDocument(keptURI(clientID), document);
    }

    /** a module's last comparison on a client, as kept (null: never compared) - asks the client nothing */
    public Comparison lastComparison(String clientID, String name) throws Exception
    {
        org.w3c.dom.NodeList compared = keptDocument(clientID).getDocumentElement().getElementsByTagName("compared");
        for (int index = 0; index < compared.getLength(); index++)
        {
            Element one = (Element) compared.item(index);
            if (one.getAttribute("name").equals(name))
            {
                Comparison comparison = new Comparison();
                comparison.state = one.getAttribute("state");
                comparison.version = one.getAttribute("version");
                comparison.at = Long.parseLong(one.getAttribute("at"));
                return comparison;
            }
        }
        return null;
    }

    /** an install or removal of a module on a client, through capo */
    public static class Install
    {
        public String what = "";
        public String version = "";
        public String hash = "";
        public long at;
        public String by = "";
    }

    /** a module's installs and removals on a client through capo, newest first */
    public List<Install> installs(String clientID, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        List<Install> installs = new ArrayList<Install>();
        org.w3c.dom.NodeList logged = keptDocument(clientID).getDocumentElement().getElementsByTagName("install");
        for (int index = logged.getLength() - 1; index >= 0; index--)
        {
            Element one = (Element) logged.item(index);
            if (one.getAttribute("name").equals(name))
            {
                Install install = new Install();
                install.what = one.getAttribute("what");
                install.version = one.getAttribute("version");
                install.hash = one.getAttribute("hash");
                install.at = Long.parseLong(one.getAttribute("at"));
                install.by = one.getAttribute("by");
                installs.add(install);
            }
        }
        return installs;
    }

    /** where a module is on each client this user may see: installed (as last read) and how it last compared */
    public static class Placement
    {
        public String clientID = "";
        public boolean installed;
        public long installedAt;
        /** the source capo installed it from is the library's now */
        public boolean libraryVersion;
        public Comparison comparison;
    }

    /** the clients a module is installed on (as last read), or capo installed it on, or it was compared on */
    public List<Placement> placements(String name, List<String> clientIDs) throws Exception
    {
        List<Placement> placements = new ArrayList<Placement>();
        LibraryModule library = libraryModule(name);
        String libraryHash = library == null ? null : sourceHash(library.source, library.interfaceSource, library.fileContexts);
        for (String clientID : clientIDs)
        {
            Kept kept = kept(clientID);
            Placement placement = new Placement();
            placement.clientID = clientID;
            if (kept.modules != null)
            {
                for (Module module : kept.modules)
                {
                    if (module.name.equals(name))
                    {
                        placement.installed = true;
                        placement.installedAt = module.installed;
                    }
                }
            }
            String from = kept.installed.get(name);
            placement.libraryVersion = from != null && from.equals(libraryHash);
            placement.comparison = lastComparison(clientID, name);
            if (placement.installed || from != null || placement.comparison != null)
            {
                placements.add(placement);
            }
        }
        return placements;
    }

    // ----- the services a module is for

    /** the services a library module is for (selinux/<name>.xml): those its domain is what they start in */
    public List<String> moduleServices(String name) throws Exception
    {
        List<String> services = new ArrayList<String>();
        byte[] content = configurationService.getLibraryFile(LIBRARY_FOLDER + moduleName(name) + ".xml");
        if (content == null)
        {
            return services;
        }
        org.w3c.dom.NodeList listed = com.delcyon.capo.CapoApplication.getDocumentBuilder().parse(new java.io.ByteArrayInputStream(content)).getElementsByTagName("service");
        for (int index = 0; index < listed.getLength(); index++)
        {
            services.add(((Element) listed.item(index)).getAttribute("name"));
        }
        return services;
    }

    /** what's known of narrower ways to allow denials, in the library (shipped once; edited, it's kept) */
    public static final String ADVICE = LIBRARY_FOLDER + "_advice.xml";
    private volatile boolean adviceShipped;

    /** the library's advice: put in from this build's the first time it's asked for */
    public SelinuxAdvice advice() throws Exception
    {
        if (adviceShipped == false)
        {
            String folder = configurationService.libraryURI(LIBRARY_FOLDER.replaceAll("/$", ""));
            node(folder);
            shipFiles(folder, "defaults/selinux", List.of("_advice.xml"));
            adviceShipped = true;
        }
        byte[] content = configurationService.getLibraryFile(ADVICE);
        if (content == null)
        {
            //deleted from the library: this build's
            try (java.io.InputStream inputStream = SelinuxService.class.getClassLoader().getResourceAsStream("defaults/selinux/_advice.xml"))
            {
                content = inputStream.readAllBytes();
            }
        }
        return new SelinuxAdvice(com.delcyon.capo.CapoApplication.getDocumentBuilder().parse(new java.io.ByteArrayInputStream(content)).getDocumentElement());
    }

    /** each client's programs found for commands (they change only with packages) */
    private final Map<String, Map<String, SelinuxAdvice.Program>> programs = new java.util.concurrent.ConcurrentHashMap<String, Map<String, SelinuxAdvice.Program>>();

    /** the programs for these commands on the client: path, label, the interface running each in its own domain - asked once a command */
    public Map<String, SelinuxAdvice.Program> programs(String clientID, java.util.Collection<String> commands) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Map<String, SelinuxAdvice.Program> known = programs.computeIfAbsent(clientID, key -> new java.util.concurrent.ConcurrentHashMap<String, SelinuxAdvice.Program>());
        List<String> asking = commands.stream().filter(command -> command.matches("[A-Za-z0-9._+-]+") && known.containsKey(command) == false).distinct().toList();
        if (asking.isEmpty() == false)
        {
            for (String line : content(ask(clientID, "programs", Map.of(), String.join("\n", asking) + "\n")).split("\n"))
            {
                if (line.isBlank() == false)
                {
                    SelinuxAdvice.Program program = new SelinuxAdvice.Program(line);
                    known.put(program.command, program);
                }
            }
            asking.forEach(command -> known.putIfAbsent(command, new SelinuxAdvice.Program(command)));
        }
        Map<String, SelinuxAdvice.Program> found = new LinkedHashMap<String, SelinuxAdvice.Program>();
        commands.forEach(command -> {
            if (known.containsKey(command))
            {
                found.put(command, known.get(command));
            }
        });
        return found;
    }

    /** narrower ways than an allow rule each for these denials (module: the one they'd go in, or null) */
    public SelinuxAdvice.Advice advise(String clientID, List<Denial> denials, PolicyModule module) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        java.util.Set<String> commands = new java.util.TreeSet<String>();
        denials.forEach(denial -> commands.add(denial.command));
        commands.remove("");
        return advice().advise(denials, programs(clientID, commands), module);
    }

    /** the library module for a service (one that says it's for it) or a domain (wazuh_control for wazuh_control_t); null if none */
    public String moduleFor(String unit, String domain) throws Exception
    {
        List<LibraryModule> modules = library();
        if (unit != null && unit.isEmpty() == false)
        {
            for (LibraryModule module : modules)
            {
                if (moduleServices(module.name).contains(unit))
                {
                    return module.name;
                }
            }
        }
        String named = domain != null && domain.endsWith("_t") ? domain.substring(0, domain.length() - 2) : null;
        return modules.stream().map(module -> module.name).filter(name -> name.equals(named)).findFirst().orElse(null);
    }

    /** the services a library module is for, saved beside it (a new version) */
    public void setModuleServices(String name, List<String> services) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_CONFIGURATION, null);
        if (libraryModule(moduleName(name)) == null)
        {
            throw new IllegalArgumentException("There's no " + name + " in the library");
        }
        StringBuilder xml = new StringBuilder("<module name=\"" + name + "\">\n");
        for (String service : new java.util.LinkedHashSet<String>(services))
        {
            if (service.matches("[A-Za-z0-9@._:-]+") == false)
            {
                throw new IllegalArgumentException("Not a service's name: " + service);
            }
            xml.append("\t<service name=\"").append(service).append("\"/>\n");
        }
        xml.append("</module>\n");
        configurationService.saveLibraryFile(LIBRARY_FOLDER + name + ".xml", xml.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** a library module's services restarted on a client, one by one: each one's result */
    public List<String> restartServices(String clientID, String name, ServicesService services) throws Exception
    {
        List<String> said = new ArrayList<String>();
        for (String service : moduleServices(name))
        {
            ServicesService.Result result = services.change(clientID, service, "restart");
            said.add(service + ": " + (result.exit == 0 ? "restarted" : "couldn't restart - " + result.output.trim()));
        }
        if (said.isEmpty())
        {
            throw new IllegalArgumentException(name + " isn't for any service yet: say which (Runs as)");
        }
        return said;
    }

    // ----- its history in the library

    /** a save of a library module: its version (what its module line says), the repository's version, when, by whom */
    public static class Saved
    {
        public String version = "";
        public String repositoryVersion = "";
        public long at;
        public String by = "";
        public String what = "";
    }

    private static final String SAVES = "repo:/configuration/selinux-saves.xml";

    private synchronized void logSave(LibraryModule module, String what) throws Exception
    {
        org.w3c.dom.Document document = readDocument(SAVES);
        if (document == null)
        {
            document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            document.appendChild(document.createElement("saves"));
        }
        Element one = document.createElement("saved");
        one.setAttribute("name", module.name);
        one.setAttribute("version", module.version);
        one.setAttribute("what", what);
        one.setAttribute("at", System.currentTimeMillis() + "");
        one.setAttribute("by", actor());
        document.getDocumentElement().appendChild(one);
        writeDocument(SAVES, document);
    }

    /**
     * A library module's versions, newest first: each .te version, the version its module line says, when, and who saved
     * it through capo (where that was logged)
     */
    public List<Saved> history(String name) throws Exception
    {
        List<Saved> history = new ArrayList<Saved>();
        List<Element> logged = new ArrayList<Element>();
        org.w3c.dom.Document saves = readDocument(SAVES);
        if (saves != null)
        {
            org.w3c.dom.NodeList all = saves.getElementsByTagName("saved");
            for (int index = 0; index < all.getLength(); index++)
            {
                if (((Element) all.item(index)).getAttribute("name").equals(name))
                {
                    logged.add((Element) all.item(index));
                }
            }
        }
        for (Map<String, String> version : configurationService.libraryVersions(LIBRARY_FOLDER + moduleName(name) + ".te"))
        {
            Saved saved = new Saved();
            saved.repositoryVersion = version.get("version");
            saved.at = parseVersionTime(version.get("when"));
            saved.what = "true".equals(version.get("current")) ? "current" : "";
            byte[] text = configurationService.getLibraryFileVersion(LIBRARY_FOLDER + name + ".te", saved.repositoryVersion);
            saved.version = text == null ? "" : new LibraryModule(name, new String(text, StandardCharsets.UTF_8)).version;
            //the log's save nearest after it was written (a few seconds)
            for (Element one : logged)
            {
                long at = Long.parseLong(one.getAttribute("at"));
                if (saved.at > 0 && Math.abs(at - saved.at) < 15000)
                {
                    saved.by = one.getAttribute("by");
                }
            }
            history.add(0, saved);
        }
        return history;
    }

    private long parseVersionTime(String when)
    {
        try
        {
            return new java.text.SimpleDateFormat("EEE MMM dd HH:mm:ss zzz yyyy", java.util.Locale.US).parse(when).getTime();
        }
        catch (Exception exception)
        {
            return 0;
        }
    }

    /**
     * a library module as it was at one of its .te versions: that .te, with the .if and .fc as they were then (the
     * newest version of each saved no later than it)
     */
    public LibraryModule libraryModuleAt(String name, String repositoryVersion) throws Exception
    {
        byte[] te = configurationService.getLibraryFileVersion(LIBRARY_FOLDER + moduleName(name) + ".te", repositoryVersion);
        if (te == null)
        {
            throw new IllegalArgumentException("No version " + repositoryVersion + " of " + name + ".te");
        }
        long at = 0;
        for (Map<String, String> version : configurationService.libraryVersions(LIBRARY_FOLDER + name + ".te"))
        {
            if (version.get("version").equals(repositoryVersion))
            {
                at = parseVersionTime(version.get("when"));
            }
        }
        return new LibraryModule(name, new String(te, StandardCharsets.UTF_8), textAt(name + ".if", at), textAt(name + ".fc", at));
    }

    private String textAt(String file, long at) throws Exception
    {
        String found = null;
        for (Map<String, String> version : configurationService.libraryVersions(LIBRARY_FOLDER + file))
        {
            if (parseVersionTime(version.get("when")) <= at + 1000)
            {
                byte[] text = configurationService.getLibraryFileVersion(LIBRARY_FOLDER + file, version.get("version"));
                found = text == null ? null : new String(text, StandardCharsets.UTF_8);
            }
        }
        return found;
    }

    // ===================================== kept: the last read of each, per client =====================================

    /** the last read of a client's SELinux: its status, booleans and modules (each when read), and which source capo installed each module from */
    public static class Kept
    {
        public Status status;
        public long statusRead;
        public List<SeBoolean> booleans;
        public long booleansRead;
        public List<Module> modules;
        public long modulesRead;
        /** module -&gt; the hash of the source capo installed it from */
        public final Map<String, String> installed = new LinkedHashMap<String, String>();
    }

    private String keptURI(String clientID)
    {
        if (clientID == null || clientID.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a client id: " + clientID);
        }
        return "repo:/clients/" + clientID + "/selinux.xml";
    }

    /** what was last read from a client (all null when nothing has been) */
    public synchronized Kept kept(String clientID) throws Exception
    {
        Kept kept = new Kept();
        org.w3c.dom.Document document = readDocument(keptURI(clientID));
        if (document == null)
        {
            return kept;
        }
        Element root = document.getDocumentElement();
        Element status = first(root, "status");
        if (status != null)
        {
            kept.status = new Status();
            kept.status.enabled = "true".equals(status.getAttribute("enabled"));
            kept.status.mode = status.getAttribute("mode");
            kept.status.bootMode = status.getAttribute("bootMode");
            kept.status.policyType = status.getAttribute("policyType");
            kept.status.relabel = "true".equals(status.getAttribute("relabel"));
            kept.statusRead = parseLong(status.getAttribute("read"));
        }
        Element booleans = first(root, "booleans");
        if (booleans != null)
        {
            kept.booleans = new ArrayList<SeBoolean>();
            for (String line : booleans.getTextContent().split("\n"))
            {
                if (line.isBlank() == false)
                {
                    kept.booleans.add(new SeBoolean(line));
                }
            }
            kept.booleansRead = parseLong(booleans.getAttribute("read"));
        }
        Element modules = first(root, "modules");
        if (modules != null)
        {
            kept.modules = new ArrayList<Module>();
            for (String line : modules.getTextContent().split("\n"))
            {
                if (line.isBlank() == false)
                {
                    kept.modules.add(new Module(line));
                }
            }
            kept.modulesRead = parseLong(modules.getAttribute("read"));
        }
        org.w3c.dom.NodeList installed = root.getElementsByTagName("installed");
        for (int index = 0; index < installed.getLength(); index++)
        {
            Element one = (Element) installed.item(index);
            kept.installed.put(one.getAttribute("name"), one.getAttribute("hash"));
        }
        return kept;
    }

    private long parseLong(String text)
    {
        try
        {
            return Long.parseLong(text);
        }
        catch (NumberFormatException exception)
        {
            return 0;
        }
    }

    private Element first(Element root, String name)
    {
        org.w3c.dom.NodeList found = root.getElementsByTagName(name);
        return found.getLength() == 0 ? null : (Element) found.item(0);
    }

    /** a read kept: status (as a Status), or booleans or modules (as listed) */
    private synchronized void keep(String clientID, String what, String listed, Status status)
    {
        try
        {
            org.w3c.dom.Document document = keptDocument(clientID);
            Element root = document.getDocumentElement();
            Element element = first(root, what);
            if (element == null)
            {
                element = document.createElement(what);
                root.appendChild(element);
            }
            element.setAttribute("read", System.currentTimeMillis() + "");
            if (status != null)
            {
                element.setAttribute("enabled", status.enabled + "");
                element.setAttribute("mode", status.mode);
                element.setAttribute("bootMode", status.bootMode);
                element.setAttribute("policyType", status.policyType);
                element.setAttribute("relabel", status.relabel + "");
            }
            else
            {
                element.setTextContent(listed);
            }
            writeDocument(keptURI(clientID), document);
        }
        catch (Exception exception)
        {
            //only what's shown without asking it again: the read itself worked
            com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.WARNING, "Couldn't keep " + clientID + "'s SELinux " + what, exception);
        }
    }

    /** which source capo installed a module from (null: it's been removed) */
    private void installed(String clientID, String name, String hash) throws Exception
    {
        installed(clientID, name, hash, "");
    }

    /** the most installs and removals of one module kept for a client */
    private static final int INSTALLS_KEPT = 40;

    /** which source capo installed a module from (null: it's been removed), and its version; logged with who did it */
    private synchronized void installed(String clientID, String name, String hash, String version) throws Exception
    {
        org.w3c.dom.Document document = keptDocument(clientID);
        Element root = document.getDocumentElement();
        org.w3c.dom.NodeList installed = root.getElementsByTagName("installed");
        for (int index = installed.getLength() - 1; index >= 0; index--)
        {
            if (((Element) installed.item(index)).getAttribute("name").equals(name))
            {
                root.removeChild(installed.item(index));
            }
        }
        if (hash != null)
        {
            Element one = document.createElement("installed");
            one.setAttribute("name", name);
            one.setAttribute("hash", hash);
            one.setAttribute("at", System.currentTimeMillis() + "");
            root.appendChild(one);
        }
        Element logged = document.createElement("install");
        logged.setAttribute("name", name);
        logged.setAttribute("what", hash == null ? "removed" : "installed");
        logged.setAttribute("version", version == null ? "" : version);
        logged.setAttribute("hash", hash == null ? "" : hash);
        logged.setAttribute("at", System.currentTimeMillis() + "");
        logged.setAttribute("by", actor());
        root.appendChild(logged);
        //only the newest of each module's
        List<Element> mine = new ArrayList<Element>();
        org.w3c.dom.NodeList installs = root.getElementsByTagName("install");
        for (int index = 0; index < installs.getLength(); index++)
        {
            if (((Element) installs.item(index)).getAttribute("name").equals(name))
            {
                mine.add((Element) installs.item(index));
            }
        }
        for (int index = 0; index < mine.size() - INSTALLS_KEPT; index++)
        {
            root.removeChild(mine.get(index));
        }
        writeDocument(keptURI(clientID), document);
    }

    /** who's acting, for a log: "capo" for the server itself */
    private String actor()
    {
        com.delcyon.capo.security.SecurityService security = security();
        String actor = security == null ? null : security.getActor();
        return actor == null || actor.isEmpty() ? "capo" : actor;
    }

    private org.w3c.dom.Document keptDocument(String clientID) throws Exception
    {
        org.w3c.dom.Document document = readDocument(keptURI(clientID));
        if (document == null)
        {
            document = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
            document.appendChild(document.createElement("selinux"));
        }
        return document;
    }

    /** a module's source, its .if and .fc together, as one hash */
    public String sourceHash(String source, String interfaceSource, String fileContexts) throws Exception
    {
        return hash(((source == null ? "" : source) + "\u0000" + (interfaceSource == null ? "" : interfaceSource) + "\u0000" + (fileContexts == null ? "" : fileContexts)).getBytes(StandardCharsets.UTF_8));
    }

    // ===================================== as its configuration policies say =====================================

    /** what a client's policies say about one setting of its SELinux, beside how it is (as last read) */
    public static class SettingStatus
    {
        public final com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux applied;
        /** how it is: "enforcing (at boot enforcing)", "on", "installed" */
        public String now = "";
        public boolean inPlace;
        /** why it can't be applied: not read yet, not in the library, takes a reboot */
        public String problem = "";
        public com.delcyon.capo.configuration.ConfigurationService.Update update = com.delcyon.capo.configuration.ConfigurationService.Update.manual;
        /** when what it's beside was read, ms */
        public long read;

        public SettingStatus(com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux applied)
        {
            this.applied = applied;
        }

        /** it can be applied: not so, and nothing in the way */
        public boolean isApplicable()
        {
            return inPlace == false && problem.isEmpty() && applied.tied.isEmpty();
        }
    }

    /** what a client's policies say about its SELinux, each beside how it is: read now (live), or as last read */
    public List<SettingStatus> policyStatus(String clientID, boolean live) throws Exception
    {
        List<com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux> applied = configurationService.selinuxAppliedFor(clientID);
        if (applied.isEmpty())
        {
            return new ArrayList<SettingStatus>();
        }
        if (live)
        {
            boolean modes = applied.stream().anyMatch(one -> one.wanted.kind.equals(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE));
            boolean booleans = applied.stream().anyMatch(one -> one.wanted.kind.equals(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN));
            boolean modules = applied.stream().anyMatch(one -> one.wanted.kind.equals(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE));
            if (modes)
            {
                status(clientID);
            }
            if (booleans)
            {
                booleans(clientID);
            }
            if (modules)
            {
                modules(clientID);
            }
        }
        return policyStatus(applied, kept(clientID));
    }

    /** the settings wanted, beside what was last read */
    public List<SettingStatus> policyStatus(List<com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux> applied, Kept kept) throws Exception
    {
        List<SettingStatus> statuses = new ArrayList<SettingStatus>();
        for (com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux one : applied)
        {
            SettingStatus status = new SettingStatus(one);
            status.update = configurationService.updateFor(one.wanted);
            compare(status, kept, one.wanted.kind.equals(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE) ? libraryModule(one.wanted.name) : null);
            statuses.add(status);
        }
        return statuses;
    }

    /** whether one setting is as its policy says, beside what was last read (a module: beside the library's, null when it's not there) */
    void compare(SettingStatus status, Kept kept, LibraryModule library) throws Exception
    {
        com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux one = status.applied;
        String wanted = one.wanted.value;
        switch (one.wanted.kind)
        {
            case com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE -> {
                if (kept.status == null)
                {
                    status.problem = "not read yet - its SELinux tab, or its configuration check";
                    break;
                }
                status.read = kept.statusRead;
                String now = kept.status.enabled ? kept.status.mode : "disabled";
                status.now = now + (kept.status.bootMode.equals(now) ? "" : " (at boot " + kept.status.bootMode + ")");
                status.inPlace = kept.status.bootMode.equals(wanted) && now.equals(wanted);
                if (status.inPlace == false && kept.status.bootMode.equals(wanted) && (kept.status.enabled == false || wanted.equals("disabled")))
                {
                    //at boot it's so; only a reboot changes whether it's on
                    status.problem = "it's " + wanted + " from the next boot - it takes a reboot" + (wanted.equals("disabled") ? "" : " (and a relabel)");
                }
            }
            case com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN -> {
                if (kept.booleans == null)
                {
                    status.problem = "not read yet - its SELinux tab, or its configuration check";
                    break;
                }
                status.read = kept.booleansRead;
                SeBoolean found = kept.booleans.stream().filter(seBoolean -> seBoolean.name.equals(one.wanted.name)).findFirst().orElse(null);
                if (found == null)
                {
                    status.problem = "it has no such boolean (a module adds it?)";
                    break;
                }
                String now = found.on ? "on" : "off";
                status.now = now + (found.byDefault.isEmpty() || found.byDefault.equals(now) ? "" : " (at boot " + found.byDefault + ")");
                status.inPlace = now.equals(wanted) && (found.byDefault.isEmpty() || found.byDefault.equals(wanted));
            }
            default -> {
                if (kept.modules == null)
                {
                    status.problem = "not read yet - its SELinux tab, or its configuration check";
                    break;
                }
                status.read = kept.modulesRead;
                Module found = kept.modules.stream().filter(module -> module.name.equals(one.wanted.name)).findFirst().orElse(null);
                if (wanted.equals("removed"))
                {
                    status.now = found == null ? "not installed" : "installed";
                    status.inPlace = found == null;
                    break;
                }
                String from = kept.installed.get(one.wanted.name);
                String libraryHash = library == null ? null : sourceHash(library.source, library.interfaceSource, library.fileContexts);
                status.now = found == null ? "not installed" : found.enabled == false ? "installed, disabled" : from == null ? "installed (not by capo: which version isn't known)" : from.equals(libraryHash) ? "installed, the library's " + library.version : "installed, not the library's version";
                status.inPlace = found != null && found.enabled && (from == null || from.equals(libraryHash));
                if (status.inPlace == false && library == null)
                {
                    status.problem = "there's no " + one.wanted.name + " in the library - Library: import or write it";
                }
            }
        }
    }

    /**
     * Puts a client's SELinux as its policies say, where it isn't (these settings, by kind:name; all of them for null),
     * one at a time; reads again after. Says what it did, a line a setting.
     */
    public List<String> applyPolicy(String clientID, java.util.Collection<String> keys) throws Exception
    {
        List<String> done = new ArrayList<String>();
        boolean modes = false;
        boolean booleans = false;
        boolean modules = false;
        Kept kept = kept(clientID);
        for (SettingStatus status : policyStatus(clientID, true))
        {
            com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted wanted = status.applied.wanted;
            if (status.isApplicable() == false || (keys != null && keys.contains(wanted.key()) == false))
            {
                continue;
            }
            try
            {
                Changed changed;
                switch (wanted.kind)
                {
                    case com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE -> {
                        modes = true;
                        changed = boot(clientID, wanted.value);
                        Status now = kept(clientID).status;
                        if (changed.worked() && now != null && now.enabled && wanted.value.equals("disabled") == false)
                        {
                            changed = enforce(clientID, wanted.value);
                        }
                    }
                    case com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN -> {
                        booleans = true;
                        changed = setBoolean(clientID, wanted.name, wanted.value.equals("on"), true);
                    }
                    default -> {
                        modules = true;
                        Module found = kept.modules == null ? null : kept.modules.stream().filter(module -> module.name.equals(wanted.name)).findFirst().orElse(null);
                        if (wanted.value.equals("removed"))
                        {
                            changed = module(clientID, "remove", wanted.name);
                        }
                        else
                        {
                            //disabled: enabled first; then installed again only when it isn't the library's version
                            changed = null;
                            if (found != null && found.enabled == false)
                            {
                                changed = module(clientID, "enable", wanted.name);
                            }
                            LibraryModule library = libraryModule(wanted.name);
                            String from = kept.installed.get(wanted.name);
                            boolean libraryVersion = found != null && (from == null || (library != null && from.equals(sourceHash(library.source, library.interfaceSource, library.fileContexts))));
                            if (changed == null || (changed.worked() && libraryVersion == false))
                            {
                                changed = installFromLibrary(clientID, wanted.name);
                            }
                        }
                    }
                }
                done.add(wanted.label() + ": " + (changed.worked() ? wanted.describe() : "couldn't be " + wanted.describe() + " (exit " + changed.exit + "): " + lastLine(changed.output)));
            }
            catch (Exception exception)
            {
                done.add(wanted.label() + ": couldn't be " + wanted.describe() + " - " + exception.getMessage());
            }
        }
        //read again, so what's shown is how it is now
        if (modes)
        {
            status(clientID);
        }
        if (booleans)
        {
            booleans(clientID);
        }
        if (modules)
        {
            modules(clientID);
        }
        return done;
    }

    private String lastLine(String output)
    {
        List<String> lines = output.lines().filter(line -> line.isBlank() == false).toList();
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1).trim();
    }

    /** the configuration check's part: settings whose mode isn't manual and aren't so, put so. Says what it did. */
    public String autoUpdate(String clientID)
    {
        try
        {
            List<com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux> applied = configurationService.selinuxAppliedFor(clientID);
            if (applied.isEmpty())
            {
                return "";
            }
            List<String> keys = new ArrayList<String>();
            for (SettingStatus status : policyStatus(clientID, true))
            {
                if (status.isApplicable() && status.update != com.delcyon.capo.configuration.ConfigurationService.Update.manual)
                {
                    keys.add(status.applied.wanted.key());
                }
            }
            if (keys.isEmpty())
            {
                return "";
            }
            List<String> done = applyPolicy(clientID, keys);
            com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.INFO, "Auto-update: " + clientID + "'s SELinux, as its configuration policies say: " + String.join("; ", done));
            return "SELinux " + String.join(", ", keys);
        }
        catch (Exception exception)
        {
            com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.WARNING, "Auto-update: couldn't put " + clientID + "'s SELinux as its policies say", exception);
            return "";
        }
    }

    /** what importing a client's SELinux did */
    public static class SelinuxImport
    {
        public final List<String> added = new ArrayList<String>();
        public final List<String> alreadySo = new ArrayList<String>();
        /** a policy that isn't its own says otherwise: left to that policy */
        public final List<String> otherwise = new ArrayList<String>();
        /** modules added on it that aren't in the library: their source is needed first */
        public final List<String> notInLibrary = new ArrayList<String>();

        public String describe()
        {
            return added.size() + " added to its own policy" + (added.isEmpty() ? "" : " (" + String.join(", ", added) + ")") + ", " + alreadySo.size() + " already in a policy" + (otherwise.isEmpty() ? "" : ", " + otherwise.size() + " left to a policy that says otherwise (" + String.join(", ", otherwise) + ")") + (notInLibrary.isEmpty() ? "" : "; not in the library, so not added: " + String.join(", ", notInLibrary) + " - import their source in Library");
        }
    }

    /**
     * Import SELinux: its mode at boot, the booleans set on it (not as its policy comes), and the modules added on it that
     * are in the library go into its own policy as they are - unless a policy already says the same, or one that isn't
     * its own says otherwise.
     */
    public SelinuxImport importToPolicy(String clientID) throws Exception
    {
        Status status = status(clientID);
        List<SeBoolean> booleans = booleans(clientID);
        List<Module> modules = modules(clientID);
        String own = configurationService.clientPolicyName(clientID);
        Map<String, com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux> applied = new LinkedHashMap<String, com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux>();
        configurationService.selinuxAppliedFor(clientID).forEach(one -> applied.put(one.wanted.key(), one));
        List<com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted> now = new ArrayList<com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted>();
        SelinuxImport result = new SelinuxImport();
        if (status.bootMode.isEmpty() == false)
        {
            now.add(new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODE, "mode", status.bootMode));
        }
        for (SeBoolean seBoolean : booleans)
        {
            if (seBoolean.local)
            {
                String atBoot = seBoolean.byDefault.isEmpty() ? (seBoolean.on ? "on" : "off") : seBoolean.byDefault;
                now.add(new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.BOOLEAN, seBoolean.name, atBoot));
            }
        }
        List<String> inLibrary = library().stream().map(one -> one.name).toList();
        for (Module module : modules)
        {
            if (module.isLocal() && module.enabled)
            {
                if (inLibrary.contains(module.name))
                {
                    now.add(new com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted(com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted.MODULE, module.name, "installed"));
                }
                else
                {
                    result.notInLibrary.add(module.name);
                }
            }
        }
        List<com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted> adding = new ArrayList<com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted>();
        for (com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted one : now)
        {
            com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux said = applied.get(one.key());
            if (said != null && said.wanted.value.equals(one.value))
            {
                result.alreadySo.add(one.label());
            }
            else if (said != null && said.wanted.policy.equals(own) == false)
            {
                result.otherwise.add(one.label());
            }
            else
            {
                adding.add(one);
                result.added.add(one.label() + " " + one.value);
            }
        }
        if (adding.isEmpty() == false)
        {
            configurationService.saveSelinux(own, adding);
        }
        com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.INFO, "Imported " + clientID + "'s SELinux: " + result.describe());
        return result;
    }

    /** says in a client's own policy what it should be (the SELinux tab's changes that last), unless that's what it gets already */
    public void sayInOwnPolicy(String clientID, com.delcyon.capo.configuration.ConfigurationService.SelinuxWanted wanted) throws Exception
    {
        for (com.delcyon.capo.configuration.ConfigurationService.AppliedSelinux one : configurationService.selinuxAppliedFor(clientID))
        {
            if (one.wanted.key().equals(wanted.key()) && one.wanted.value.equals(wanted.value) && one.wanted.policy.equals(configurationService.clientPolicyName(clientID)))
            {
                return;
            }
        }
        configurationService.saveSelinux(configurationService.clientPolicyName(clientID), List.of(wanted));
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
        Changed changed = change(clientID, install ? "module-install" : "module-build", attributes, source);
        if (install && changed.worked())
        {
            //which source it was, so it's known whether it's the library's
            installed(clientID, name, sourceHash(source, interfaceSource, fileContexts), new LibraryModule(name, source).version);
        }
        return changed;
    }

    /** remove, enable or disable a module */
    public Changed module(String clientID, String action, String name) throws Exception
    {
        if (List.of("remove", "enable", "disable").contains(action) == false)
        {
            throw new IllegalArgumentException("A module is removed, enabled or disabled, not " + action);
        }
        Changed changed = change(clientID, "module-" + action, Map.of("name", name), null);
        if (action.equals("remove") && changed.worked())
        {
            installed(clientID, name, null);
        }
        return changed;
    }

    private Changed change(String clientID, String action, Map<String, String> attributes, String input) throws Exception
    {
        require(com.delcyon.capo.security.Permission.SELINUX_CHANGE, clientID);
        Element answer = onDemandService.ask(clientID, session -> session.selinux(action, attributes, input), CHANGE_TIMEOUT);
        //a module or boolean changed: its policy's words may have too (only seeing a module builds changes nothing)
        if (action.equals("module-build") == false)
        {
            vocabularies.remove(clientID);
        }
        com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.INFO, "SELinux on " + clientID + ": " + action + " " + attributes + ", exit " + answer.getAttribute("exit"));
        return new Changed(answer, content(answer));
    }

    // ===================================== tracing =====================================

    /** what builds traces from what the client says */
    private final SelinuxTrace tracer = new SelinuxTrace();

    /** every process on it: pid, parent, SELinux context, cgroup, command; and its permissive domains */
    public SelinuxTrace.Processes processes(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return tracer.parseProcesses(content(ask(clientID, "processes", Map.of(), null)));
    }

    /** a systemd unit: its start command, main pid, cgroup; each program it starts, with its label and what the policy says */
    public SelinuxTrace.Unit unit(String clientID, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return tracer.parseUnit(content(ask(clientID, "unit", Map.of("name", name), null)));
    }

    /**
     * how a service (unit) or the processes in a domain got the domain they run in, from systemd on, with each domain's
     * denials since boot and the module said to be for it (wazuh_control for wazuh_control_t): installed here, in the
     * library
     */
    public SelinuxTrace.Trace trace(String clientID, String unitName, String domain) throws Exception
    {
        return trace(clientID, unitName, domain, "boot");
    }

    /** the choices of what denials a trace shows: since the service started, since its module was installed, today, since boot */
    public static final List<String> SINCE = List.of("started", "installed", "today", "boot");

    /**
     * a trace showing only what was denied since: the service last started (a trace of a domain: its module's install),
     * the domain's module was installed here, midnight, or boot - each falling back to the next when it isn't known
     */
    public SelinuxTrace.Trace trace(String clientID, String unitName, String domain, String since) throws Exception
    {
        if (SINCE.contains(since) == false)
        {
            throw new IllegalArgumentException("Since is one of " + String.join(", ", SINCE) + ": " + since);
        }
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        boolean byUnit = unitName != null && unitName.isBlank() == false;
        if (byUnit == false && (domain == null || domain.matches("[A-Za-z0-9_]+") == false))
        {
            throw new IllegalArgumentException("Say a service, or a domain (letters, digits and _: wazuh_control_t)");
        }
        SelinuxTrace.Unit unit = byUnit ? unit(clientID, unitName.trim()) : null;
        List<Module> installed = modules(clientID);
        String audit = content(ask(clientID, "denials", Map.of("since", "boot"), null));
        SelinuxTrace.Processes running = processes(clientID);
        //what each domain's module is, and when it went in
        SelinuxTrace.Trace all = tracer.trace(unit, byUnit ? null : domain, running, groupDenials(audit));
        long moduleMs = 0;
        String moduleName = "";
        for (String one : all.domains)
        {
            String name = one.endsWith("_t") ? one.substring(0, one.length() - 2) : one;
            for (Module module : installed)
            {
                if (module.name.equals(name) && module.installed > moduleMs)
                {
                    moduleMs = module.installed;
                    moduleName = name;
                }
            }
        }
        long startedMs = 0;
        try
        {
            startedMs = unit == null ? 0 : Long.parseLong(unit.shown.getOrDefault("StartedMs", "0").trim());
        }
        catch (NumberFormatException exception)
        {
            //not known
        }
        java.text.SimpleDateFormat at = new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        long sinceMs = 0;
        String said = "since boot";
        if (since.equals("started") && startedMs > 0)
        {
            sinceMs = startedMs;
            said = "since " + unit.id() + " started, " + at.format(new java.util.Date(startedMs)) + (moduleMs > 0 ? " (" + moduleName + " installed " + at.format(new java.util.Date(moduleMs)) + (moduleMs > startedMs ? " - after it started: restart it to see what the module changes" : "") + ")" : "");
        }
        else if ((since.equals("installed") || since.equals("started")) && moduleMs > 0)
        {
            sinceMs = moduleMs;
            said = "since " + moduleName + " was installed, " + at.format(new java.util.Date(moduleMs));
        }
        else if (since.equals("today"))
        {
            sinceMs = java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();
            said = "today";
        }
        else if (since.equals("boot") == false)
        {
            said = "since boot (when " + (since.equals("started") ? "it started" : "its module was installed") + " isn't known)";
        }
        SelinuxTrace.Trace trace = tracer.trace(unit, byUnit ? null : domain, running, groupDenials(audit, sinceMs), said);
        trace.sinceMs = sinceMs;
        trace.earlierKinds = all.denials.values().stream().mapToInt(counts -> counts[0]).sum() - trace.denials.values().stream().mapToInt(counts -> counts[0]).sum();
        java.util.Set<String> inLibrary = new java.util.HashSet<String>();
        library().forEach(one -> inLibrary.add(one.name));
        for (String one : trace.domains)
        {
            String name = one.endsWith("_t") ? one.substring(0, one.length() - 2) : one;
            Module module = installed.stream().filter(it -> it.name.equals(name)).reduce((first, second) -> second).orElse(null);
            if (module == null && inLibrary.contains(name) == false)
            {
                continue;
            }
            trace.modules.put(one, "module " + name + ": " + (module == null ? "not installed here" : "installed here (priority " + module.priority + ", " + (module.enabled ? "enabled" : "disabled") + ")") + "; " + (inLibrary.contains(name) ? "in the library" : "not in the library"));
        }
        return trace;
    }

    /** what audit2why says of a denial: allowed now (by the active policy), a missing allow rule, a boolean that would allow it */
    public static class Why
    {
        /** allowed, missing, boolean, or other */
        public String state = "other";
        /** the boolean that would allow it */
        public String booleanName = "";
        /** what it said */
        public String said = "";
    }

    /** audit2why on each denial (its last line): by the denial's key */
    public Map<String, Why> why(String clientID, List<Denial> denials) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        Map<String, String> byEvent = new LinkedHashMap<String, String>();
        StringBuilder input = new StringBuilder();
        for (Denial denial : denials)
        {
            if (denial.lines.isEmpty())
            {
                continue;
            }
            //audit2why says each line back as it was: one event can hold several denials
            String line = denial.lines.get(denial.lines.size() - 1).trim();
            if (line.startsWith("type=") && byEvent.putIfAbsent(line, denial.key()) == null)
            {
                input.append(line).append('\n');
            }
        }
        Map<String, Why> whys = new LinkedHashMap<String, Why>();
        if (byEvent.isEmpty())
        {
            return whys;
        }
        Element answer = ask(clientID, "audit2why", Map.of(), input.toString());
        String said = content(answer);
        if (said.isBlank() && answer.getAttribute("error").isEmpty() == false)
        {
            throw new IllegalStateException("audit2why: " + answer.getAttribute("error"));
        }
        //each denial's line, then "Was caused by:" and why
        String key = null;
        StringBuilder block = new StringBuilder();
        for (String line : (said + "\ntype=END msg=audit(0:0)").split("\n"))
        {
            if (line.startsWith("type="))
            {
                if (key != null)
                {
                    whys.put(key, readWhy(block.toString()));
                }
                key = byEvent.get(line.trim());
                block.setLength(0);
                continue;
            }
            block.append(line.trim()).append('\n');
        }
        return whys;
    }

    /** one denial's explanation, from what audit2why says after its line */
    public Why readWhy(String block)
    {
        Why why = new Why();
        why.said = block.replace("Was caused by:", "").trim().replaceAll("\\n+", " ");
        Matcher bool = Pattern.compile("The boolean (\\S+) was set incorrectly").matcher(block);
        if (block.contains("would be allowed by active policy"))
        {
            why.state = "allowed";
        }
        else if (bool.find())
        {
            why.state = "boolean";
            why.booleanName = bool.group(1);
        }
        else if (block.contains("Missing type enforcement (TE) allow rule"))
        {
            why.state = "missing";
        }
        return why;
    }

    /** a library module's sources as a model */
// ===================================== macros (the reference policy's interfaces) =====================================

    /** an interface call that would allow a denial, and how far it is from it (0: just what was asked; more grants more) */
    public static class Macro
    {
        public final String call;
        public final int distance;
        /** it allows on an attribute the target has (domain, port_type): it reaches every type with it */
        public final boolean broad;

        public Macro(String call, int distance)
        {
            this(call, distance, false);
        }

        /** the permissions it grants of those asked; empty: all of them */
        public final java.util.Set<String> grants = new java.util.TreeSet<String>();

        public Macro(String call, int distance, boolean broad)
        {
            this.call = call;
            this.distance = distance;
            this.broad = broad;
        }

        /** domain_read_all_domains_state(wazuh_control_t) -> domain_read_all_domains_state */
        public String name()
        {
            int at = call.indexOf('(');
            return at < 0 ? call : call.substring(0, at);
        }
    }

    /** the macros for some denials: by denial key, the closest first; why it couldn't be done, when it couldn't */
    public static class Macros
    {
        public final Map<String, List<Macro>> byDenial = new LinkedHashMap<String, List<Macro>>();
        public String problem = "";
        /** what couldn't be looked for, though the rest was */
        public String note = "";
        /** each target type's attributes (domain, port_type...) */
        public final Map<String, java.util.Set<String>> attributes = new LinkedHashMap<String, java.util.Set<String>>();
        /** how many types each attribute has */
        public final Map<String, Integer> sizes = new LinkedHashMap<String, Integer>();
    }

    /** an interface the reference policy has: its name, summary and parameters */
    public static class Interface
    {
        public final String name;
        public final String summary;
        public final List<String> params;
        /** a template: it declares types of its own (a domain's), not an access to call for one */
        public final boolean template;

        public Interface(String line)
        {
            String[] fields = line.split("\t", -1);
            name = fields[0];
            summary = fields.length > 1 ? fields[1] : "";
            params = fields.length > 2 && fields[2].isBlank() == false ? List.of(fields[2].split(",")) : List.of();
            //some are written as interfaces but say they're templates (portage_compile_domain: "Template for portage sandbox")
            template = fields.length > 3 && fields[3].trim().equals("template") || summary.toLowerCase().startsWith("template") || name.endsWith("_template");
        }
    }

    /** a client's interfaces, read once (they change with selinux-policy-devel) */
    private final Map<String, List<Interface>> interfaces = new java.util.concurrent.ConcurrentHashMap<String, List<Interface>>();

    /** the macros (audit2allow -R's matching) that would allow each of these denials */
    public Macros macros(String clientID, List<Denial> denials) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        StringBuilder input = new StringBuilder();
        for (Denial denial : denials)
        {
            if (denial.lines.isEmpty() == false)
            {
                input.append(denial.lines.get(denial.lines.size() - 1).trim()).append('\n');
            }
        }
        Macros macros = readMacros(content(ask(clientID, "macros", Map.of(), input.toString())), denials);
        //templates declare types of their own (a sandbox, a domain): not an access to call for one
        try
        {
            java.util.Set<String> templates = new java.util.HashSet<String>();
            interfaces(clientID).stream().filter(one -> one.template).forEach(one -> templates.add(one.name));
            macros.byDenial.values().forEach(found -> found.removeIf(macro -> templates.contains(macro.name())));
            macros.byDenial.values().removeIf(List::isEmpty);
        }
        catch (Exception exception)
        {
            //templates aren't known here: they stay
        }
        return macros;
    }

    /** the macros read's lines (AV, then its IF lines; ERROR) matched to the denials: the same source, target and class, its permissions among the AV's */
    public Macros readMacros(String text, List<Denial> denials)
    {
        Macros macros = new Macros();
        List<String[]> vectors = new ArrayList<String[]>();
        Map<String[], List<Macro>> found = new LinkedHashMap<String[], List<Macro>>();
        String[] vector = null;
        for (String line : text.split("\n"))
        {
            String[] fields = line.split("\t", -1);
            if (fields[0].equals("AV") && fields.length >= 5)
            {
                vector = fields;
                vectors.add(vector);
                found.put(vector, new ArrayList<Macro>());
            }
            else if ((fields[0].equals("IF") || fields[0].equals("ALL")) && fields.length >= 2 && vector != null)
            {
                int distance = 0;
                try
                {
                    distance = fields.length > 2 ? Integer.parseInt(fields[2].trim()) : 0;
                }
                catch (NumberFormatException exception)
                {
                    //not said
                }
                Macro macro = new Macro(fields[1].trim(), distance, fields[0].equals("ALL"));
                if (fields.length > 3 && fields[3].isBlank() == false)
                {
                    macro.grants.addAll(List.of(fields[3].trim().split("\\s+")));
                }
                found.get(vector).add(macro);
            }
            else if (fields[0].equals("ERROR") && fields.length >= 2 && macros.problem.isEmpty())
            {
                macros.problem = fields[1].trim();
            }
            else if (fields[0].equals("NOTE") && fields.length >= 2)
            {
                macros.note = fields[1].trim();
            }
            else if (fields[0].equals("TYPE") && fields.length >= 3)
            {
                macros.attributes.put(fields[1].trim(), new java.util.TreeSet<String>(fields[2].isBlank() ? List.of() : List.of(fields[2].trim().split("\\s+"))));
            }
            else if (fields[0].equals("ATTR") && fields.length >= 3)
            {
                try
                {
                    macros.sizes.put(fields[1].trim(), Integer.parseInt(fields[2].trim()));
                }
                catch (NumberFormatException exception)
                {
                    //not known
                }
            }
        }
        for (Denial denial : denials)
        {
            java.util.Set<String> asked = new java.util.HashSet<String>(List.of(denial.permissions.split("\\s+")));
            for (String[] one : vectors)
            {
                if (one[1].equals(denial.source) && one[2].equals(denial.target) && one[3].equals(denial.targetClass) && List.of(one[4].split("\\s+")).containsAll(asked))
                {
                    //those granting what this one asked: a macro for some of the target's permissions may not grant this one's
                    List<Macro> fitting = found.get(one).stream().filter(macro -> macro.grants.isEmpty() || macro.grants.containsAll(asked)).toList();
                    if (fitting.isEmpty() == false)
                    {
                        macros.byDenial.put(denial.key(), new ArrayList<Macro>(fitting));
                    }
                    break;
                }
            }
        }
        return macros;
    }

    /** each client's policy words, as last read; dropped when something on it changes its policy */
    private final Map<String, PolicyVocabulary> vocabularies = new java.util.concurrent.ConcurrentHashMap<String, PolicyVocabulary>();

    /**
     * The client's loaded policy's words for writing a module - types, attributes, classes and their permissions,
     * booleans, roles (setools on it). Read once, again after a change through capo or when fresh is asked.
     */
    public PolicyVocabulary vocabulary(String clientID, boolean fresh) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        PolicyVocabulary known = fresh ? null : vocabularies.get(clientID);
        if (known == null)
        {
            known = new PolicyVocabulary(clientID, content(ask(clientID, "vocabulary", Map.of(), null)), System.currentTimeMillis());
            vocabularies.put(clientID, known);
        }
        return known;
    }

    /** the client's policy words if they've been read (null: not yet) - asks the machine nothing */
    public PolicyVocabulary knownVocabulary(String clientID)
    {
        return vocabularies.get(clientID);
    }

    /** the client's interfaces if they've been read (null: not yet) - asks the machine nothing */
    public List<Interface> knownInterfaces(String clientID)
    {
        return interfaces.get(clientID);
    }

    /** the interfaces the client's reference policy has (selinux-policy-devel): read once */
    public List<Interface> interfaces(String clientID) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        List<Interface> known = interfaces.get(clientID);
        if (known == null)
        {
            known = new ArrayList<Interface>();
            for (String line : content(ask(clientID, "interfaces", Map.of("mode", "list"), null)).split("\n"))
            {
                if (line.isBlank() == false)
                {
                    known.add(new Interface(line));
                }
            }
            interfaces.put(clientID, known);
        }
        return known;
    }

    /** the interfaces whose name or summary has every word asked (domain state, bind ports) */
    public List<Interface> searchInterfaces(String clientID, String words) throws Exception
    {
        List<String> wanted = List.of(words.toLowerCase().trim().split("\\s+"));
        return interfaces(clientID).stream().filter(one -> wanted.stream().allMatch(word -> (one.name + " " + one.summary).toLowerCase().contains(word))).toList();
    }

    /** one interface as it's written, from the client's reference policy */
    public String interfaceDefinition(String clientID, String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.VIEW, clientID);
        return content(ask(clientID, "interfaces", Map.of("mode", "definition", "name", name), null));
    }

    /** a macro that reaches all of a kind (every domain, every port): narrower is better if there is one ("" it doesn't) */
    public String caution(Macro macro)
    {
        String name = macro.name();
        if (macro.broad || name.matches(".*_all(_.*)?") || name.contains("_all_"))
        {
            return "it reaches all of a kind - see what it grants";
        }
        if (name.matches(".*(signal|ptrace|kill|sigkill|manage|write|relabel|setattr).*") && name.matches(".*_(domains|files|dirs|types)$"))
        {
            return "it can change or signal many things";
        }
        return "";
    }

        public PolicyModule policyModule(String name) throws Exception
    {
        LibraryModule module = libraryModule(name);
        if (module == null)
        {
            throw new IllegalArgumentException("There's no " + name + " in the library");
        }
        return new PolicyModule(module.name, module.source, module.fileContexts);
    }

    /** puts a file's label back as the policy says (restorecon -v) */
    public Changed restorecon(String clientID, String path) throws Exception
    {
        return change(clientID, "restorecon", Map.of("name", path), null);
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
