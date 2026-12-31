package com.delcyon.capo.controller.elements;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.client.ClientTasks;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * A task from the server's library, run here (ClientTasks) - the only way the server runs commands on a client. The
 * client's policy allows or denies it by its name first.
 * <pre>
 * &lt;client:runTask action="start" id="..." name="restart-service" kind="functional"&gt;&lt;step exec="systemctl restart jetty" exit="0" timeout="300"/&gt;...&lt;/client:runTask&gt;
 * &lt;client:runTask action="status" id="..."/&gt;   status (running, done, failed, cancelled, unknown), step, exit; content: its output so far (base64);
 *                                                once it's finished, outputs: each step's own output, base64, comma separated
 * &lt;client:runTask action="cancel" id="..."/&gt;
 * &lt;client:runTask action="policy"/&gt;          path: this client's policy file, tasks: what it allows; content: the file (base64)
 * </pre>
 * A task the policy doesn't allow is answered with denied="why" (refused is what a release from before tasks says).
 */
@ControlElementProvider(name = "runTask")
public class RunTaskElement extends AbstractClientSideControl implements ClientSideControl
{
    public enum Attributes
    {
        action, id, name, status, step, exit, denied, error, path, tasks, outputs, kind
    }

    private static final String[] supportedNamespaces = { CapoApplication.CLIENT_NAMESPACE_URI };
    /** how long a step may run when its task doesn't say */
    private static final long DEFAULT_STEP_SECONDS = 600;

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[] { Attributes.action };
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element element = getControlElementDeclaration();
        Element content = element.getOwnerDocument().createElement(PackagesElement.CONTENT);
        try
        {
            CapoClient client = (CapoClient) CapoApplication.getApplication();
            ClientPolicy policy = client.getPolicy();
            ClientTasks tasks = client.getTasks();
            String id = element.getAttribute(Attributes.id.toString());
            switch (element.getAttribute(Attributes.action.toString()))
            {
                case "start":
                {
                    String name = element.getAttribute(Attributes.name.toString());
                    String denied = name.isEmpty() ? "a task needs a name" : policy.taskRefusal(name, element.getAttribute(Attributes.kind.toString()));
                    if (denied != null)
                    {
                        CapoApplication.logger.log(java.util.logging.Level.WARNING, "Refused the server's task " + name + ": " + denied);
                        element.setAttribute(Attributes.denied.toString(), denied);
                        break;
                    }
                    List<ClientTasks.Step> steps = new ArrayList<ClientTasks.Step>();
                    for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
                    {
                        if (child instanceof Element step && "step".equals(step.getLocalName() == null ? step.getNodeName() : step.getLocalName()))
                        {
                            ClientTasks.Step taken = new ClientTasks.Step(step.getAttribute("title"), step.getAttribute("exec"), step.getAttribute("exit").isEmpty() ? 0 : Integer.parseInt(step.getAttribute("exit")), step.getAttribute("timeout").isEmpty() ? DEFAULT_STEP_SECONDS : Long.parseLong(step.getAttribute("timeout")));
                            //the server's vault values for it: into its environment, and out of this element, which goes back as the answer
                            for (Node env = step.getFirstChild(); env != null; )
                            {
                                Node next = env.getNextSibling();
                                if (env instanceof Element variable && "env".equals(variable.getLocalName() == null ? variable.getNodeName() : variable.getLocalName()))
                                {
                                    if (variable.getAttribute("name").startsWith("CAPO_VAULT_"))
                                    {
                                        taken.environment.put(variable.getAttribute("name"), variable.getAttribute("value"));
                                    }
                                    step.removeChild(env);
                                }
                                env = next;
                            }
                            steps.add(taken);
                        }
                    }
                    CapoApplication.logger.log(java.util.logging.Level.INFO, "Running the server's task " + name + " (" + id + "): " + steps.size() + " steps");
                    describe(element, content, tasks.start(id, name, steps));
                    break;
                }
                case "status":
                    describe(element, content, tasks.get(id));
                    break;
                case "cancel":
                    describe(element, content, tasks.cancel(id));
                    break;
                case "policy":
                    element.setAttribute(Attributes.path.toString(), policy.getPolicyFile().getAbsolutePath());
                    element.setAttribute(Attributes.tasks.toString(), policy.describeTasks());
                    content.setTextContent(Base64.getEncoder().encodeToString(Files.readAllBytes(policy.getPolicyFile().toPath())));
                    break;
                default:
                    element.setAttribute(Attributes.error.toString(), "no such action: " + element.getAttribute(Attributes.action.toString()));
            }
        }
        catch (Exception exception)
        {
            element.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //only what's asked goes back: the steps stay here
        for (Node child = element.getFirstChild(); child != null; )
        {
            Node next = child.getNextSibling();
            element.removeChild(child);
            child = next;
        }
        //always one child element: the server treats an answer with none as no answer at all
        element.appendChild(content);
        return (Element) element.cloneNode(true);
    }

    private void describe(Element element, Element content, ClientTasks.Run run)
    {
        if (run == null)
        {
            element.setAttribute(Attributes.status.toString(), ClientTasks.Status.unknown.toString());
            return;
        }
        element.setAttribute(Attributes.status.toString(), run.status.toString());
        element.setAttribute(Attributes.step.toString(), run.step + "");
        element.setAttribute(Attributes.exit.toString(), run.exit + "");
        content.setTextContent(Base64.getEncoder().encodeToString(run.getOutput().getBytes(StandardCharsets.UTF_8)));
        if (run.status != ClientTasks.Status.running)
        {
            java.util.List<String> outputs = new java.util.ArrayList<String>();
            run.getStepOutputs().forEach(output -> outputs.add(Base64.getEncoder().encodeToString(output.getBytes(StandardCharsets.UTF_8))));
            element.setAttribute(Attributes.outputs.toString(), String.join(",", outputs));
        }
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:runTask is used through TaskService, not in scripts");
    }
}
