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
 */
@ControlElementProvider(name="packages")
public class PackagesElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    /** what rpm writes for each package: the columns above */
    private static final String RPM_FORMAT = "%{NAME}\\t%{EPOCH}\\t%{VERSION}\\t%{RELEASE}\\t%{ARCH}\\t%{VENDOR}\\t%{INSTALLTIME}\\t%{SUMMARY}\\n";
    private static final String DPKG_FORMAT = "${Package}\\t${Version}\\t${Architecture}\\t${db:Status-Abbrev}\\t${binary:Summary}\\n";
    private static final long TIMEOUT_SECONDS = 120;

    public enum Attributes
    {
        action, manager, count, error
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
            if ("list".equals(getAttributeValue(Attributes.action)) == false)
            {
                throw new IllegalArgumentException("this client only lists packages (action=\"list\")");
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

    /** runs a fixed command, its output as text; a failure says what it wrote to stderr */
    private String run(List<String> command) throws Exception
    {
        Process process = new ProcessBuilder(command).redirectErrorStream(false).start();
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (InputStream inputStream = process.getInputStream())
        {
            inputStream.transferTo(output);
        }
        if (process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS) == false)
        {
            process.destroyForcibly();
            throw new IllegalStateException(command.get(0) + " took longer than " + TIMEOUT_SECONDS + " s");
        }
        if (process.exitValue() != 0)
        {
            String error = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            throw new IllegalStateException(command.get(0) + " failed (" + process.exitValue() + "): " + error);
        }
        return output.toString(StandardCharsets.UTF_8);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:packages is used through OnDemandService, not in scripts");
    }
}
