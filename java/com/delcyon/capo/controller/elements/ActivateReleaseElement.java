package com.delcyon.capo.controller.elements;

import java.util.LinkedHashMap;
import java.util.Map;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * Switches a client to a release the server has just sent into its releases/&lt;version&gt;/lib, then restarts it. The
 * client checks every file against the MD5s here (the release's manifest) first; a missing or different file stops
 * it, and it keeps running what it has. Needs selfUpdate in the client's policy.
 * <pre>&lt;client:activateRelease version="1.2"&gt;&lt;file name="capo.jar" md5="..."/&gt;...&lt;/client:activateRelease&gt;</pre>
 */
@ControlElementProvider(name="activateRelease")
public class ActivateReleaseElement extends AbstractClientSideControl implements ClientSideControl
{
    public enum Attributes
    {
        version, result, error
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
        return new Attributes[]{Attributes.version};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element activateElement = getControlElementDeclaration();
        Map<String, String> files = new LinkedHashMap<String, String>();
        NodeList fileElements = activateElement.getElementsByTagName("file");
        for (int index = 0; index < fileElements.getLength(); index++)
        {
            Element file = (Element) fileElements.item(index);
            files.put(file.getAttribute("name"), file.getAttribute("md5"));
        }
        CapoClient capoClient = (CapoClient) CapoApplication.getApplication();
        try
        {
            capoClient.getReleases().activate(getAttributeValue(Attributes.version), files);
            activateElement.setAttribute(Attributes.result.toString(), "activated");
            capoClient.requestRestart("switching to release " + getAttributeValue(Attributes.version));
        }
        catch (Exception exception)
        {
            activateElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        return (Element) activateElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:activateRelease is sent by server:selfUpdate, not used in scripts");
    }
}
