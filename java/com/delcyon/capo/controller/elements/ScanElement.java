package com.delcyon.capo.controller.elements;

import java.util.Base64;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientIntegrity;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;
import com.delcyon.capo.integrity.IntegrityPolicy;

/**
 * An integrity scan on the client, driven by the server (OnDemandService): read-only, and the client's never-read list
 * still applies.
 * <pre>
 * &lt;client:scan id="20261216-120000" action="start"&gt;&lt;policy .../&gt;&lt;/client:scan&gt;   starts it in the background
 * &lt;client:scan id="..." action="status"/&gt;     status, entries, path, elapsed; size and sha256 once done
 * &lt;client:scan id="..." action="fetch" offset="0" length="2097152"/&gt;   a piece of the finished scan, base64
 * &lt;client:scan id="..." action="keep"/&gt;       the server has it: the client keeps only that one
 * &lt;client:scan id="..." action="cancel"/&gt;     stops it; nothing of it is kept (status cancelled)
 * </pre>
 */
@ControlElementProvider(name="scan")
public class ScanElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    /** the most fetched at once (bytes) */
    public static final int MAXIMUM_CHUNK = 4 * 1024 * 1024;

    public enum Attributes
    {
        id, action, offset, length, status, entries, path, elapsed, size, sha256, error, rule, ruleIndex, rules, hashed, reused, bytes
    }

    public enum Action
    {
        start, status, fetch, keep, cancel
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
        return new Attributes[]{Attributes.id, Attributes.action};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element scanElement = getControlElementDeclaration();
        Element content = scanElement.getOwnerDocument().createElement(CONTENT);
        try
        {
            ClientIntegrity integrity = ((CapoClient) CapoApplication.getApplication()).getIntegrity();
            String id = getAttributeValue(Attributes.id);
            switch (Action.valueOf(getAttributeValue(Attributes.action)))
            {
                case start:
                    integrity.start(id, new IntegrityPolicy(policyElement(scanElement)));
                    break;
                case fetch:
                    int length = (int) Math.min(Long.parseLong(getAttributeValue(Attributes.length)), MAXIMUM_CHUNK);
                    content.setTextContent(Base64.getEncoder().encodeToString(integrity.read(id, Long.parseLong(getAttributeValue(Attributes.offset)), length)));
                    break;
                case keep:
                    integrity.keepOnly(id);
                    break;
                case cancel:
                    integrity.cancel(id);
                    break;
                case status:
                    break;
            }
            ClientIntegrity.Status status = integrity.getStatus(id);
            scanElement.setAttribute(Attributes.status.toString(), status.toString());
            scanElement.setAttribute(Attributes.entries.toString(), integrity.getEntries() + "");
            scanElement.setAttribute(Attributes.path.toString(), integrity.getCurrentPath());
            scanElement.setAttribute(Attributes.elapsed.toString(), integrity.getElapsed() + "");
            com.delcyon.capo.integrity.IntegrityScanner scanner = integrity.getScanner();
            if (scanner != null && status == ClientIntegrity.Status.running)
            {
                scanElement.setAttribute(Attributes.entries.toString(), scanner.getEntries() + "");
                scanElement.setAttribute(Attributes.path.toString(), scanner.getCurrentPath());
                scanElement.setAttribute(Attributes.rule.toString(), scanner.getCurrentRule());
                scanElement.setAttribute(Attributes.ruleIndex.toString(), scanner.getRuleIndex() + "");
                scanElement.setAttribute(Attributes.rules.toString(), scanner.getRuleCount() + "");
                scanElement.setAttribute(Attributes.hashed.toString(), scanner.getHashed() + "");
                scanElement.setAttribute(Attributes.reused.toString(), scanner.getReused() + "");
                scanElement.setAttribute(Attributes.bytes.toString(), scanner.getBytesHashed() + "");
            }
            if (status == ClientIntegrity.Status.done)
            {
                scanElement.setAttribute(Attributes.size.toString(), integrity.getSize(id) + "");
                scanElement.setAttribute(Attributes.sha256.toString(), integrity.getSha256(id));
            }
            if (status == ClientIntegrity.Status.failed)
            {
                scanElement.setAttribute(Attributes.error.toString(), integrity.getError());
            }
        }
        catch (Exception exception)
        {
            scanElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //the policy isn't sent back
        Element policy = policyElement(scanElement);
        if (policy != null)
        {
            scanElement.removeChild(policy);
        }
        //always one child element: the server treats an answer with none as no answer at all
        scanElement.appendChild(content);
        return (Element) scanElement.cloneNode(true);
    }

    private Element policyElement(Element scanElement)
    {
        NodeList children = scanElement.getChildNodes();
        for (int index = 0; index < children.getLength(); index++)
        {
            if (children.item(index).getNodeType() == Node.ELEMENT_NODE && "policy".equals(((Element) children.item(index)).getLocalName() == null ? children.item(index).getNodeName() : ((Element) children.item(index)).getLocalName()))
            {
                return (Element) children.item(index);
            }
        }
        return null;
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:scan is used through OnDemandService, not in scripts");
    }
}
