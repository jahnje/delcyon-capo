package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFileAttributes;
import java.text.SimpleDateFormat;
import java.util.Base64;
import java.util.Date;
import java.util.HexFormat;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;
import com.delcyon.capo.integrity.ScanEntry;

/**
 * Writes a file the server sends (base64, with its SHA-256) - only where this client's policy allows writing
 * (allowWrite). The old copy is kept under ${capo.dir}/backups/&lt;time&gt;/&lt;path&gt;, the new one goes in by an atomic
 * rename beside it, and an existing file's owner and permissions are kept. Answers with the file as it now is (as a
 * scan would describe it) and where the backup went.
 * <pre>&lt;client:write path="/home/jeremiah/.zshrc" sha256="..."&gt;&lt;content&gt;base64&lt;/content&gt;&lt;/client:write&gt;</pre>
 */
@ControlElementProvider(name="write")
public class WriteElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    public static final String BACKUPS = "backups";

    public enum Attributes
    {
        path, sha256, refused, error, backup, entry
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
        return new Attributes[]{Attributes.path, Attributes.sha256};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element writeElement = getControlElementDeclaration();
        Element contentElement = null;
        for (int index = 0; index < writeElement.getChildNodes().getLength(); index++)
        {
            if (writeElement.getChildNodes().item(index) instanceof Element && CONTENT.equals(((Element) writeElement.getChildNodes().item(index)).getLocalName() == null ? writeElement.getChildNodes().item(index).getNodeName() : ((Element) writeElement.getChildNodes().item(index)).getLocalName()))
            {
                contentElement = (Element) writeElement.getChildNodes().item(index);
            }
        }
        try
        {
            write(writeElement, contentElement == null ? "" : contentElement.getTextContent().trim());
        }
        catch (Exception exception)
        {
            writeElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        //the content isn't sent back
        if (contentElement != null)
        {
            writeElement.removeChild(contentElement);
        }
        //always one child element: the server treats an answer with none as no answer at all
        writeElement.appendChild(writeElement.getOwnerDocument().createElement(CONTENT));
        return (Element) writeElement.cloneNode(true);
    }

    private void write(Element writeElement, String base64) throws Exception
    {
        ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
        File file = new File(getAttributeValue(Attributes.path));
        if (file.isAbsolute() == false)
        {
            throw new IllegalArgumentException(file + " isn't an absolute path");
        }
        if (policy.canWrite(file) == false)
        {
            writeElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow writing " + policy.realPath(file) + " - add <allowWrite path=\"...\"/> to " + policy.getPolicyFile() + " (as root) and restart the client");
            return;
        }
        byte[] content = Base64.getDecoder().decode(base64);
        String sha256 = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content));
        if (sha256.equals(getAttributeValue(Attributes.sha256)) == false)
        {
            throw new IllegalArgumentException("the content arrived damaged (its SHA-256 doesn't match)");
        }
        Path target = file.toPath();
        if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
        {
            throw new IllegalArgumentException(target + " is a directory");
        }
        if (Files.isDirectory(target.getParent()) == false)
        {
            throw new IllegalArgumentException(target.getParent() + " doesn't exist on the client");
        }
        boolean existed = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        PosixFileAttributes before = existed ? Files.readAttributes(target, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS) : null;
        //the old copy, out of the way (beside it, it would be a change of its own to the integrity scans)
        if (existed)
        {
            Path backup = new File(policy.fileFor("file:" + BACKUPS), new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + target.toAbsolutePath()).toPath();
            Files.createDirectories(backup.getParent());
            Files.copy(target, backup, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
            writeElement.setAttribute(Attributes.backup.toString(), backup.toString());
        }
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + ".capo-", ".tmp");
        try
        {
            Files.write(temporary, content);
            PosixFileAttributeView view = Files.getFileAttributeView(temporary, PosixFileAttributeView.class);
            if (before != null && view != null)
            {
                view.setPermissions(before.permissions());
                try
                {
                    view.setOwner(before.owner());
                    view.setGroup(before.group());
                }
                catch (java.io.IOException notRoot)
                {
                    //only root can give a file away; it keeps this client's user then
                }
            }
            try
            {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException atomicMoveNotSupportedException)
            {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
        writeElement.setAttribute(Attributes.entry.toString(), new ScanEntry(target, true).toLine());
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:write is used through OnDemandService, not in scripts");
    }
}
