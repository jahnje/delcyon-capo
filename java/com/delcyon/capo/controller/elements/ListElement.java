package com.delcyon.capo.controller.elements;

import java.io.File;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * Lists a path on the client: one entry for a file, or one per child for a directory, with each one's type, size,
 * last-modified time and whether this client will let the server read it. Nothing's content is read, so it's cheap even
 * for big directories, and a never-read file is listed only as refused. The client runs it; on the server,
 * client:list sends it there and puts the entries under the element.
 * <pre>&lt;client:list path="/etc" name="etc"/&gt;</pre>
 */
@ControlElementProvider(name="list")
public class ListElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String ENTRY = "entry";
    /** the last child of every listing: how many entries it has */
    public static final String SUMMARY = "summary";
    /** the most entries one listing returns; truncated="true" says there were more */
    public static final int MAXIMUM_ENTRIES = 5000;

    public enum Attributes
    {
        name, path, exists, type, size, lastModified, readable, truncated, error, refused
    }

    public enum Type
    {
        directory, file, symlink, other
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
        return new Attributes[]{Attributes.path};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element listing = list();
        //always one child element: the server treats an answer with none as no answer at all
        Element summaryElement = listing.getOwnerDocument().createElement(SUMMARY);
        summaryElement.setAttribute("entries", listing.getElementsByTagName(ENTRY).getLength() + "");
        listing.appendChild(summaryElement);
        return (Element) listing.cloneNode(true);
    }

    private Element list() throws Exception
    {
        Element listElement = getControlElementDeclaration();
        ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
        File file = new File(getAttributeValue(Attributes.path));
        Path path = policy.realPath(file);
        listElement.setAttribute(Attributes.path.toString(), file.getAbsolutePath());
        if (policy.canList(file) == false)
        {
            listElement.setAttribute(Attributes.refused.toString(), "this client's policy never reads " + path);
            return listElement;
        }
        if (Files.exists(path, LinkOption.NOFOLLOW_LINKS) == false)
        {
            listElement.setAttribute(Attributes.exists.toString(), "false");
            return listElement;
        }
        listElement.setAttribute(Attributes.exists.toString(), "true");
        setDetails(listElement, path, policy);
        if (Files.isDirectory(path))
        {
            List<Path> children = new ArrayList<Path>();
            try (DirectoryStream<Path> directoryStream = Files.newDirectoryStream(path))
            {
                for (Path child : directoryStream)
                {
                    children.add(child);
                }
            }
            catch (Exception exception)
            {
                listElement.setAttribute(Attributes.error.toString(), "can't list " + path + ": " + exception.getMessage());
            }
            children.sort(null);
            if (children.size() > MAXIMUM_ENTRIES)
            {
                listElement.setAttribute(Attributes.truncated.toString(), "true");
                children = children.subList(0, MAXIMUM_ENTRIES);
            }
            for (Path child : children)
            {
                Element entryElement = listElement.getOwnerDocument().createElement(ENTRY);
                entryElement.setAttribute(Attributes.name.toString(), child.getFileName().toString());
                setDetails(entryElement, child, policy);
                listElement.appendChild(entryElement);
            }
        }
        return listElement;
    }

    /** type, size, time and readability from the file system's attributes - never the content */
    private void setDetails(Element element, Path path, ClientPolicy policy)
    {
        try
        {
            BasicFileAttributes attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            Type type = attributes.isSymbolicLink() ? Type.symlink : attributes.isDirectory() ? Type.directory : attributes.isRegularFile() ? Type.file : Type.other;
            if (type == Type.symlink && Files.isDirectory(path))
            {
                type = Type.directory; //a link to a directory browses like one; its real path is what the policy checks
            }
            element.setAttribute(Attributes.type.toString(), type.toString());
            element.setAttribute(Attributes.size.toString(), attributes.size() + "");
            element.setAttribute(Attributes.lastModified.toString(), attributes.lastModifiedTime().toMillis() + "");
            //a directory on the way down to an allowRead path inside a never-read one can be opened, to get there
            boolean allowed = type == Type.directory ? policy.canList(path.toFile()) : policy.canRead(path.toFile());
            element.setAttribute(Attributes.readable.toString(), (allowed && Files.isReadable(path)) + "");
            if (allowed == false)
            {
                element.setAttribute(Attributes.refused.toString(), "this client's policy never reads it");
            }
        }
        catch (Exception exception)
        {
            element.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        Element answer = findList(getControllerClientRequestProcessor().sendServerSideClientElement((Element) getParentGroup().replaceVarsInAttributeValues(getControlElementDeclaration().cloneNode(true))));
        if (answer != null && getOriginalControlElementDeclaration().getParentNode() != null)
        {
            getOriginalControlElementDeclaration().getParentNode().replaceChild(answer, getOriginalControlElementDeclaration());
            setControlElementDeclaration(answer);
        }
        return answer;
    }

    /** the client:list element in a client's answer (the answer comes back inside its response document's root) */
    public Element findList(Element answer)
    {
        if (answer == null || "list".equals(answer.getLocalName()))
        {
            return answer;
        }
        return (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "list").item(0);
    }
}
