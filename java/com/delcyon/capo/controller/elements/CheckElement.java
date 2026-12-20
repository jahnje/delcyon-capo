package com.delcyon.capo.controller.elements;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientChecks;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * A conformance test's checks, run on the client (ClientChecks): &lt;client:check&gt; with a child a check - file,
 * package, service, process or command, their values already filled in by the server - answered with each child's
 * result, observed and message set. Each kind is allowed or not by the client's policy itself, so a check the policy
 * doesn't allow comes back as an error, not a refusal of all of them.
 */
@ControlElementProvider(name="check")
public class CheckElement extends AbstractClientSideControl implements ClientSideControl
{
    public enum Attributes
    {
        error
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
        return new Attributes[0];
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element checkElement = getControlElementDeclaration();
        try
        {
            ClientChecks checks = new ClientChecks(((CapoClient) CapoApplication.getApplication()).getPolicy());
            for (Node child = checkElement.getFirstChild(); child != null; child = child.getNextSibling())
            {
                if (child instanceof Element)
                {
                    checks.run((Element) child);
                }
            }
        }
        catch (Exception exception)
        {
            checkElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //always one child element: the server treats an answer with none as no answer at all
        checkElement.appendChild(checkElement.getOwnerDocument().createElement("content"));
        return (Element) checkElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:check is used through OnDemandService, not in scripts");
    }
}
