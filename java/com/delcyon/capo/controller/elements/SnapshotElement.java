package com.delcyon.capo.controller.elements;

import java.util.Base64;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientSnapshots;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;
import com.delcyon.capo.integrity.IntegrityPolicy;

/**
 * A snapshot of one path on the client, now - a file, or a directory and everything under it - described as an
 * integrity scan would describe it, for comparing with another machine or a kept copy. Read-only; the client's
 * never-read list applies, and it has nothing to do with the client's integrity scans. It runs in the background on
 * the client (ClientSnapshots), so however big it is no request waits on it:
 * <pre>
 * &lt;client:snapshot id="compare-..." action="start"&gt;&lt;policy .../&gt;&lt;/client:snapshot&gt;
 * &lt;client:snapshot id="..." action="status"/&gt;     status (running, done, failed, cancelled, unknown), entries, path, elapsed; size and sha256 once done
 * &lt;client:snapshot id="..." action="fetch" offset="0" length="524288"/&gt;   a piece of it, base64
 * &lt;client:snapshot id="..." action="cancel"/&gt;     stops it and throws it away
 * &lt;client:snapshot id="..." action="discard"/&gt;    the server has it: thrown away
 * </pre>
 * (A client from before these answers start by taking the whole snapshot and returning it, with no status.)
 */
@ControlElementProvider(name="snapshot")
public class SnapshotElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    /** the most fetched at once (bytes) */
    public static final int MAXIMUM_CHUNK = 4 * 1024 * 1024;

    public enum Attributes
    {
        id, action, offset, length, status, entries, path, elapsed, size, sha256, error, maximumEntries, truncated
    }

    public enum Action
    {
        start, status, fetch, cancel, discard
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
        Element snapshotElement = getControlElementDeclaration();
        Element policyElement = null;
        NodeList children = snapshotElement.getChildNodes();
        for (int index = 0; index < children.getLength(); index++)
        {
            Node child = children.item(index);
            if (child instanceof Element && "policy".equals(child.getLocalName() == null ? child.getNodeName() : child.getLocalName()))
            {
                policyElement = (Element) child;
            }
        }
        Element content = snapshotElement.getOwnerDocument().createElement(CONTENT);
        try
        {
            ClientSnapshots snapshots = ((CapoClient) CapoApplication.getApplication()).getSnapshots();
            String id = getAttributeValue(Attributes.id);
            switch (Action.valueOf(getAttributeValue(Attributes.action)))
            {
                case start:
                    if (policyElement == null)
                    {
                        throw new IllegalArgumentException("a snapshot needs the policy to take it with");
                    }
                    snapshots.start(id, new IntegrityPolicy(policyElement));
                    break;
                case fetch:
                    int length = (int) Math.min(Long.parseLong(getAttributeValue(Attributes.length)), MAXIMUM_CHUNK);
                    content.setTextContent(Base64.getEncoder().encodeToString(snapshots.read(id, Long.parseLong(getAttributeValue(Attributes.offset)), length)));
                    break;
                case cancel:
                    snapshots.cancel(id);
                    break;
                case discard:
                    snapshots.discard(id);
                    break;
                case status:
                    break;
            }
            ClientSnapshots.Snapshot snapshot = snapshots.get(id);
            ClientSnapshots.Status status = snapshot == null ? ClientSnapshots.Status.unknown : snapshot.getStatus();
            snapshotElement.setAttribute(Attributes.status.toString(), status.toString());
            if (snapshot != null)
            {
                snapshotElement.setAttribute(Attributes.entries.toString(), snapshot.getEntries() + "");
                snapshotElement.setAttribute(Attributes.path.toString(), snapshot.getCurrentPath());
                snapshotElement.setAttribute(Attributes.elapsed.toString(), snapshot.getElapsed() + "");
                if (status == ClientSnapshots.Status.done)
                {
                    snapshotElement.setAttribute(Attributes.size.toString(), snapshot.getSize() + "");
                    snapshotElement.setAttribute(Attributes.sha256.toString(), snapshot.getSha256());
                }
                if (status == ClientSnapshots.Status.failed)
                {
                    snapshotElement.setAttribute(Attributes.error.toString(), snapshot.getError());
                }
            }
        }
        catch (Exception exception)
        {
            snapshotElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        if (policyElement != null)
        {
            snapshotElement.removeChild(policyElement);
        }
        //always one child element: the server treats an answer with none as no answer at all
        snapshotElement.appendChild(content);
        return (Element) snapshotElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:snapshot is used through OnDemandService, not in scripts");
    }
}
