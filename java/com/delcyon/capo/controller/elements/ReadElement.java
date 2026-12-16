package com.delcyon.capo.controller.elements;

import java.io.File;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractClientSideControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.controller.client.ClientSideControl;

/**
 * Reads a file on the client and answers with its content (base64) - on the connection the server asked on, so an
 * on-demand read needs no second connection. The client checks its policy first: a never-read file, a missing one, a
 * directory or one bigger than maximumBytes is refused without being read.
 * <pre>&lt;client:read path="/etc/hostname" maximumBytes="1048576"/&gt;</pre>
 */
@ControlElementProvider(name="read")
public class ReadElement extends AbstractClientSideControl implements ClientSideControl
{
    public static final String CONTENT = "content";

    public enum Attributes
    {
        path, maximumBytes, size, refused, error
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
        return new Attributes[]{Attributes.path, Attributes.maximumBytes};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Element processClientSideElement() throws Exception
    {
        Element readElement = getControlElementDeclaration();
        try
        {
            readElement.appendChild(content(readElement));
        }
        catch (Exception exception)
        {
            readElement.setAttribute(Attributes.error.toString(), exception.getMessage() == null ? exception.toString() : exception.getMessage());
            //always one child element: the server treats an answer with none as no answer at all
            readElement.appendChild(readElement.getOwnerDocument().createElement(CONTENT));
        }
        return (Element) readElement.cloneNode(true);
    }

    private Element content(Element readElement) throws Exception
    {
        ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
        File file = new File(getAttributeValue(Attributes.path));
        long maximumBytes = Long.parseLong(getAttributeValue(Attributes.maximumBytes));
        Element contentElement = readElement.getOwnerDocument().createElement(CONTENT);
        if (policy.canRead(file) == false)
        {
            readElement.setAttribute(Attributes.refused.toString(), "this client's policy never reads " + policy.realPath(file));
            return contentElement;
        }
        Path path = file.toPath();
        if (Files.exists(path) == false)
        {
            throw new java.io.FileNotFoundException(file + " doesn't exist on the client");
        }
        if (Files.isRegularFile(path) == false)
        {
            throw new IllegalArgumentException(file + " isn't a file");
        }
        long size = Files.size(path);
        readElement.setAttribute(Attributes.size.toString(), size + "");
        if (size > maximumBytes)
        {
            throw new IllegalArgumentException(file + " is " + size + " bytes, more than the " + maximumBytes + " allowed");
        }
        byte[] bytes;
        try (InputStream inputStream = Files.newInputStream(path))
        {
            bytes = inputStream.readNBytes((int) Math.min(maximumBytes + 1, Integer.MAX_VALUE - 8));
        }
        if (bytes.length > maximumBytes)
        {
            throw new IllegalArgumentException(file + " grew past the " + maximumBytes + " bytes allowed while it was read");
        }
        readElement.setAttribute(Attributes.size.toString(), bytes.length + "");
        contentElement.setTextContent(Base64.getEncoder().encodeToString(bytes));
        return contentElement;
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:read is used through OnDemandService, not in scripts");
    }
}
