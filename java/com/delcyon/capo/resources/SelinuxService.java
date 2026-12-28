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

    public SelinuxService(OnDemandService onDemandService)
    {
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
