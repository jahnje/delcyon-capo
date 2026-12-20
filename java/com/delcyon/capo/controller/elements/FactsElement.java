package com.delcyon.capo.controller.elements;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientFacts;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * What the machine is and how it's doing (ClientFacts): &lt;client:facts&gt; answered with system, memory, interface and
 * disk children. Only reads; nothing is run.
 */
@ControlElementProvider(name="facts")
public class FactsElement extends AbstractClientSideControl implements ClientSideControl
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
        Element factsElement = getControlElementDeclaration();
        try
        {
            new ClientFacts().gather(factsElement);
        }
        catch (Exception exception)
        {
            factsElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //always one child element: the server treats an answer with none as no answer at all
        factsElement.appendChild(factsElement.getOwnerDocument().createElement("content"));
        return (Element) factsElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:facts is used through OnDemandService, not in scripts");
    }
}
