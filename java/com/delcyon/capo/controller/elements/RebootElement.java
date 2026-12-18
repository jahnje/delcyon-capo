package com.delcyon.capo.controller.elements;

import java.io.File;
import java.util.List;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * The machine itself, not the client: whether it needs a reboot - &lt;client:reboot action="check"/&gt;, from
 * needs-restarting -r (dnf/yum) or /var/run/reboot-required (Debian); read-only, always allowed - and rebooting it -
 * action="now", a few seconds after answering so the answer gets back; needs the policy's reboot permission (on when
 * the policy leaves it out).
 * Answers needed="true|false|unknown" and reason, or refused / error.
 */
@ControlElementProvider(name="reboot")
public class RebootElement extends AbstractClientSideControl implements ClientSideControl
{
    public enum Attributes
    {
        action, needed, reason, refused, error, booted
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
        Element rebootElement = getControlElementDeclaration();
        try
        {
            if ("now".equals(getAttributeValue(Attributes.action)))
            {
                reboot(rebootElement);
            }
            else
            {
                check(rebootElement);
            }
        }
        catch (Exception exception)
        {
            rebootElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //when the machine started (ms): a different one later says it has rebooted
        rebootElement.setAttribute(Attributes.booted.toString(), booted());
        //always one child element: the server treats an answer with none as no answer at all
        rebootElement.appendChild(rebootElement.getOwnerDocument().createElement("content"));
        return (Element) rebootElement.cloneNode(true);
    }

    /** when the machine booted (ms since 1970), from /proc/stat's btime; empty where there's none */
    private String booted()
    {
        try
        {
            for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/stat")))
            {
                if (line.startsWith("btime "))
                {
                    return Long.parseLong(line.substring(6).trim()) * 1000 + "";
                }
            }
        }
        catch (Exception exception)
        {
            //not Linux
        }
        return "";
    }

    private void check(Element rebootElement) throws Exception
    {
        File debian = new File("/var/run/reboot-required");
        String needsRestarting = new File("/usr/bin/needs-restarting").canExecute() ? "/usr/bin/needs-restarting" : new File("/usr/bin/dnf").canExecute() ? null : "";
        if (debian.exists())
        {
            rebootElement.setAttribute(Attributes.needed.toString(), "true");
            rebootElement.setAttribute(Attributes.reason.toString(), "/var/run/reboot-required is there");
            return;
        }
        List<String> command = needsRestarting == null ? List.of("/usr/bin/dnf", "needs-restarting", "-r") : needsRestarting.isEmpty() ? null : List.of(needsRestarting, "-r");
        if (command == null)
        {
            rebootElement.setAttribute(Attributes.needed.toString(), new File("/usr/bin/apt-get").exists() ? "false" : "unknown");
            rebootElement.setAttribute(Attributes.reason.toString(), new File("/usr/bin/apt-get").exists() ? "no /var/run/reboot-required" : "no needs-restarting here to ask");
            return;
        }
        StringBuffer output = new StringBuffer();
        int exit = ((CapoClient) CapoApplication.getApplication()).getPackages().run(command, output);
        //needs-restarting -r: 1 when a reboot is needed, 0 when not
        rebootElement.setAttribute(Attributes.needed.toString(), exit == 1 ? "true" : exit == 0 ? "false" : "unknown");
        String reason = output.toString().trim().replaceAll("\\s*\\n\\s*", "; ");
        rebootElement.setAttribute(Attributes.reason.toString(), reason.length() > 600 ? reason.substring(0, 600) + "..." : reason);
    }

    private void reboot(Element rebootElement) throws Exception
    {
        ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
        if (policy.isAllowed(ClientPolicy.Permission.reboot) == false)
        {
            rebootElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow rebooting - <reboot enabled=\"false\"/> in " + policy.getPolicyFile());
            return;
        }
        String systemctl = new File("/usr/bin/systemctl").canExecute() ? "/usr/bin/systemctl" : "/bin/systemctl";
        //a moment's wait, so this answer gets back first
        new ProcessBuilder("/bin/sh", "-c", "sleep 5; " + systemctl + " reboot").redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        CapoApplication.logger.log(java.util.logging.Level.WARNING, "Rebooting: the server asked");
        rebootElement.setAttribute(Attributes.reason.toString(), "rebooting in 5 seconds");
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:reboot is used through OnDemandService, not in scripts");
    }
}
