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
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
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
 * owner, group and mode (octal), when given, are set on it (owner and group only as root); otherwise an existing
 * file's are kept.
 * <pre>&lt;client:write path="/home/jeremiah/.zshrc" sha256="..." [owner="root" group="root" mode="0600"]&gt;&lt;content&gt;base64&lt;/content&gt;&lt;/client:write&gt;</pre>
 * Cleaning up after a file the server no longer manages: remove="true" moves it into the backups (nothing is deleted);
 * restore="&lt;a backup&gt;" puts that copy (one under the backups) back, the file there now kept in the backups too. Both
 * only when the file is still the one the server wrote (sha256: what it should be now) - one changed since is refused.
 * Answers missing="true" when it's already gone.
 */
@ControlElementProvider(name="write")
public class WriteElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";
    public static final String BACKUPS = "backups";

    public enum Attributes
    {
        path, sha256, refused, error, backup, entry, owner, group, mode, remove, restore, missing, created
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

    /** makes the folders a pushed file needs */
    static class Folders
    {
        /**
         * Makes a folder and those above it that aren't there: each 0755, its parent's owner and group, and labelled for
         * SELinux as the policy says (restorecon), as a package would have made it. Says which it made.
         */
        public String make(Path folder) throws Exception
        {
            java.util.Deque<Path> missing = new java.util.ArrayDeque<Path>();
            for (Path path = folder; path != null && Files.exists(path, LinkOption.NOFOLLOW_LINKS) == false; path = path.getParent())
            {
                missing.push(path);
            }
            if (missing.isEmpty() || Files.isDirectory(missing.peek().getParent()) == false)
            {
                throw new IllegalArgumentException(folder + " can't be made: something on its way there isn't a folder");
            }
            List<String> made = new ArrayList<String>();
            for (Path path : missing)
            {
                Files.createDirectory(path);
                PosixFileAttributeView view = Files.getFileAttributeView(path, PosixFileAttributeView.class);
                if (view != null)
                {
                    view.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString("rwxr-xr-x"));
                    PosixFileAttributes parent = Files.readAttributes(path.getParent(), PosixFileAttributes.class);
                    try
                    {
                        view.setOwner(parent.owner());
                        view.setGroup(parent.group());
                    }
                    catch (java.io.IOException notRoot)
                    {
                        //only root can give a folder away
                    }
                }
                made.add(path.toString());
            }
            if (new File("/usr/sbin/restorecon").canExecute())
            {
                List<String> command = new ArrayList<String>(List.of("/usr/sbin/restorecon", "-R"));
                command.add(missing.peek().toString());
                Process restorecon = new ProcessBuilder(command).redirectErrorStream(true).start();
                restorecon.getInputStream().readAllBytes();
                restorecon.waitFor(60, java.util.concurrent.TimeUnit.SECONDS);
            }
            return String.join(" ", made);
        }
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
            writeElement.setAttribute(Attributes.refused.toString(), "this client's policy doesn't allow writing " + policy.realPath(file) + " - add <allowWrite path=\"...\"/> to " + policy.getPolicyFile() + " (as root): the client reads it again at once");
            return;
        }
        if ("true".equals(writeElement.getAttribute(Attributes.remove.toString())) || writeElement.getAttribute(Attributes.restore.toString()).isEmpty() == false)
        {
            cleanUp(writeElement, policy, file);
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
            //a file the machine hasn't had yet, in a folder it hasn't either (authselect's custom profile, a .d folder)
            writeElement.setAttribute(Attributes.created.toString(), new Folders().make(target.getParent()));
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
            //what the server asks for: a failure here leaves the old file as it was
            String mode = getAttributeValue(Attributes.mode);
            if (mode != null && mode.isEmpty() == false && view != null)
            {
                if (mode.matches("0?[0-7]{3}") == false)
                {
                    throw new IllegalArgumentException("not a mode: " + mode);
                }
                view.setPermissions(java.nio.file.attribute.PosixFilePermissions.fromString(permissions(Integer.parseInt(mode, 8))));
            }
            java.nio.file.attribute.UserPrincipalLookupService lookup = target.getFileSystem().getUserPrincipalLookupService();
            String owner = getAttributeValue(Attributes.owner);
            String group = getAttributeValue(Attributes.group);
            try
            {
                if (owner != null && owner.isEmpty() == false && view != null)
                {
                    view.setOwner(lookup.lookupPrincipalByName(owner));
                }
                if (group != null && group.isEmpty() == false && view != null)
                {
                    view.setGroup(lookup.lookupPrincipalByGroupName(group));
                }
            }
            catch (java.nio.file.attribute.UserPrincipalNotFoundException unknown)
            {
                throw new IllegalArgumentException("there's no " + unknown.getName() + " on this client");
            }
            catch (java.nio.file.FileSystemException notRoot)
            {
                throw new IllegalArgumentException("can't give it to " + owner + ":" + group + " - the client isn't running as root");
            }
            moveIn(temporary, target);
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
        writeElement.setAttribute(Attributes.entry.toString(), new ScanEntry(target, true).toLine());
    }

    /** remove (into the backups) or restore (a backup put back): only while it's the file the server wrote */
    private void cleanUp(Element writeElement, ClientPolicy policy, File file) throws Exception
    {
        Path target = file.toPath();
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) == false)
        {
            writeElement.setAttribute(Attributes.missing.toString(), "true");
            return;
        }
        if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) == false)
        {
            throw new IllegalArgumentException(target + " isn't a file");
        }
        String sha256 = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(target)));
        if (sha256.equals(writeElement.getAttribute(Attributes.sha256.toString())) == false)
        {
            writeElement.setAttribute(Attributes.refused.toString(), target + " has changed since capo wrote it - left as it is");
            return;
        }
        Path backups = policy.fileFor("file:" + BACKUPS).toPath().toAbsolutePath().normalize();
        Path restore = null;
        if (writeElement.getAttribute(Attributes.restore.toString()).isEmpty() == false)
        {
            restore = new File(writeElement.getAttribute(Attributes.restore.toString())).toPath().toAbsolutePath().normalize();
            if (restore.startsWith(backups) == false)
            {
                throw new IllegalArgumentException(restore + " isn't one of capo's backups");
            }
            if (Files.isRegularFile(restore, LinkOption.NOFOLLOW_LINKS) == false)
            {
                throw new IllegalArgumentException("the copy from before, " + restore + ", isn't there any more");
            }
        }
        //capo's copy, kept in the backups either way
        Path backup = backups.resolve(new SimpleDateFormat("yyyyMMdd-HHmmss").format(new Date()) + target.toAbsolutePath());
        Files.createDirectories(backup.getParent());
        if (restore == null)
        {
            Files.move(target, backup, StandardCopyOption.REPLACE_EXISTING);
            writeElement.setAttribute(Attributes.backup.toString(), backup.toString());
            return;
        }
        Files.copy(target, backup, StandardCopyOption.COPY_ATTRIBUTES, StandardCopyOption.REPLACE_EXISTING, LinkOption.NOFOLLOW_LINKS);
        writeElement.setAttribute(Attributes.backup.toString(), backup.toString());
        //beside it, then renamed in: it gets the directory's SELinux label, and the copy's owner and permissions
        PosixFileAttributes was = Files.readAttributes(restore, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName() + ".capo-", ".tmp");
        try
        {
            Files.write(temporary, Files.readAllBytes(restore));
            PosixFileAttributeView view = Files.getFileAttributeView(temporary, PosixFileAttributeView.class);
            if (view != null)
            {
                view.setPermissions(was.permissions());
                try
                {
                    view.setOwner(was.owner());
                    view.setGroup(was.group());
                }
                catch (java.io.IOException notRoot)
                {
                    //only root can give a file away
                }
            }
            moveIn(temporary, target);
        }
        finally
        {
            Files.deleteIfExists(temporary);
        }
        writeElement.setAttribute(Attributes.entry.toString(), new ScanEntry(target, true).toLine());
    }

    /**
     * Puts the written copy in the file's place: renamed over it, so a reader never sees half of it. A file that's a
     * mount point - bind-mounted somewhere, as bind-chroot does named.conf into its chroot - can't be renamed over
     * (EBUSY), and a rename at the mount's source would leave the mount showing the old file; it's written into in
     * place then, and given the copy's owner and permissions.
     */
    private void moveIn(Path temporary, Path target) throws Exception
    {
        try
        {
            try
            {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            }
            catch (AtomicMoveNotSupportedException atomicMoveNotSupportedException)
            {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
        catch (java.nio.file.FileSystemException busy)
        {
            if (busy.getReason() == null || busy.getReason().contains("busy") == false || Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS) == false)
            {
                throw busy;
            }
            Files.write(target, Files.readAllBytes(temporary), java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING);
            PosixFileAttributes copy = Files.readAttributes(temporary, PosixFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            PosixFileAttributeView view = Files.getFileAttributeView(target, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view != null)
            {
                view.setPermissions(copy.permissions());
                try
                {
                    view.setOwner(copy.owner());
                    view.setGroup(copy.group());
                }
                catch (java.io.IOException notRoot)
                {
                    //only root can give a file away
                }
            }
        }
    }

    /** rwxr-x--- for 0750 */
    private String permissions(int mode)
    {
        StringBuilder text = new StringBuilder();
        for (int shift = 6; shift >= 0; shift -= 3)
        {
            int bits = (mode >> shift) & 7;
            text.append((bits & 4) != 0 ? 'r' : '-').append((bits & 2) != 0 ? 'w' : '-').append((bits & 1) != 0 ? 'x' : '-');
        }
        return text.toString();
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:write is used through OnDemandService, not in scripts");
    }
}
