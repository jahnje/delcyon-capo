package com.delcyon.capo.controller.elements;

import java.io.File;
import java.util.Base64;

import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityScanner;
import com.delcyon.capo.integrity.ScanArchive;

/**
 * A snapshot of one path on the client, now - a file, or a directory and everything under it - described as an
 * integrity scan would describe it (with small text files' content), for comparing with another machine or a kept copy.
 * Read-only; the client's never-read list applies, and it has nothing to do with the client's integrity scans. Stops at
 * maximumEntries (truncated="true").
 * <pre>&lt;client:snapshot maximumEntries="60000"&gt;&lt;policy .../&gt;&lt;/client:snapshot&gt;</pre>
 */
@ControlElementProvider(name="snapshot")
public class SnapshotElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";

    public enum Attributes
    {
        maximumEntries, entries, truncated, error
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
        return new Attributes[]{Attributes.maximumEntries};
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
            if (policyElement == null)
            {
                throw new IllegalArgumentException("a snapshot needs the policy to take it with");
            }
            ClientPolicy clientPolicy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
            long maximumEntries = Long.parseLong(getAttributeValue(Attributes.maximumEntries));
            IntegrityScanner scanner = new IntegrityScanner(new IntegrityPolicy(policyElement), path -> clientPolicy.canRead(path.toFile()), null);
            //capo's own working files aren't part of the machine
            File integrityDirectory = clientPolicy.getIntegrityDirectory().getCanonicalFile();
            scanner.skip(integrityDirectory.toPath());
            scanner.skip(new File(integrityDirectory.getParentFile(), WriteElement.BACKUPS).toPath());
            ScanArchive snapshot = scanner.scan((entries, path) -> {}, () -> scanner.getEntries() >= maximumEntries);
            snapshotElement.setAttribute(Attributes.entries.toString(), snapshot.entries.size() + "");
            if ("true".equals(snapshot.info.getProperty("cancelled")))
            {
                snapshotElement.setAttribute(Attributes.truncated.toString(), "true");
            }
            content.setTextContent(Base64.getEncoder().encodeToString(snapshot.toBytes()));
        }
        catch (Exception exception)
        {
            snapshotElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        if (policyElement != null)
        {
            snapshotElement.removeChild(policyElement);
        }
        snapshotElement.appendChild(content);
        return (Element) snapshotElement.cloneNode(true);
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:snapshot is used through OnDemandService, not in scripts");
    }
}
