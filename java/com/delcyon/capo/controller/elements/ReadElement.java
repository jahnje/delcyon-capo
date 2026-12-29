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
 * Part of a file of any size: tail (its last bytes), or offset and length - at most maximumBytes. A search: pattern
 * (a regular expression; ignoreCase), context lines, maxMatches - in the file, or a directory's files matching files
 * (a glob), newest first, .gz read through; the matching lines as grep -n -C gives them, at most maximumBytes. The
 * answer says mode (part or search) and size, offset, matches, searched, truncated, skipped. changedFrom and changedTo
 * (ms) on a directory: the files under it (depth levels) last written then, newest first - when, size, path a line each
 * (mode changed).
 */
@ControlElementProvider(name="read")
public class ReadElement extends AbstractClientSideControl implements ClientSideControl, FileSearch
{
    public static final String CONTENT = "content";

    public enum Attributes
    {
        path, maximumBytes, size, refused, error, tail, offset, length, pattern, ignoreCase, context, maxMatches, files, mode, matches, searched, truncated, skipped, changedFrom, changedTo, depth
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
        String changedFrom = getAttributeValue(Attributes.changedFrom);
        if (changedFrom != null && changedFrom.isEmpty() == false)
        {
            if (Files.isDirectory(path) == false)
            {
                throw new IllegalArgumentException(file + " isn't a directory");
            }
            Found found = changedBetween(path, Long.parseLong(changedFrom.trim()), number(Attributes.changedTo, Long.MAX_VALUE), (int) Math.max(1, Math.min(10, number(Attributes.depth, 4))), (int) Math.max(1, number(Attributes.maxMatches, 500)), one -> policy.canRead(one.toFile()));
            readElement.setAttribute(Attributes.mode.toString(), "changed");
            readElement.setAttribute(Attributes.matches.toString(), found.matches + "");
            readElement.setAttribute(Attributes.truncated.toString(), found.truncated + "");
            readElement.setAttribute(Attributes.skipped.toString(), String.join(" | ", found.skipped.subList(0, Math.min(20, found.skipped.size()))));
            contentElement.setTextContent(Base64.getEncoder().encodeToString(found.text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return contentElement;
        }
        String pattern = getAttributeValue(Attributes.pattern);
        if (pattern != null && pattern.isEmpty() == false)
        {
            java.util.regex.Pattern compiled = java.util.regex.Pattern.compile(pattern, "true".equals(getAttributeValue(Attributes.ignoreCase)) ? java.util.regex.Pattern.CASE_INSENSITIVE : 0);
            Found found = search(filesToSearch(path, getAttributeValue(Attributes.files)), compiled, (int) number(Attributes.context, 0), (int) Math.max(1, number(Attributes.maxMatches, 200)), maximumBytes, one -> policy.canRead(one.toFile()));
            readElement.setAttribute(Attributes.mode.toString(), "search");
            readElement.setAttribute(Attributes.matches.toString(), found.matches + "");
            readElement.setAttribute(Attributes.searched.toString(), found.filesSearched + "");
            readElement.setAttribute(Attributes.truncated.toString(), found.truncated + "");
            readElement.setAttribute(Attributes.skipped.toString(), String.join(" | ", found.skipped));
            contentElement.setTextContent(Base64.getEncoder().encodeToString(found.text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return contentElement;
        }
        long tail = number(Attributes.tail, 0);
        String offset = getAttributeValue(Attributes.offset);
        if (tail > 0 || (offset != null && offset.isEmpty() == false))
        {
            if (Files.isRegularFile(path) == false)
            {
                throw new IllegalArgumentException(file + " isn't a file");
            }
            Found found = part(path, number(Attributes.offset, 0), Math.min(maximumBytes, number(Attributes.length, maximumBytes)), Math.min(tail, maximumBytes));
            readElement.setAttribute(Attributes.mode.toString(), "part");
            readElement.setAttribute(Attributes.size.toString(), found.size + "");
            readElement.setAttribute(Attributes.offset.toString(), found.offset + "");
            readElement.setAttribute(Attributes.truncated.toString(), found.truncated + "");
            contentElement.setTextContent(Base64.getEncoder().encodeToString(found.text.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            return contentElement;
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

    private long number(Attributes attribute, long otherwise)
    {
        String value = getAttributeValue(attribute);
        return value == null || value.isBlank() ? otherwise : Long.parseLong(value.trim());
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        throw new UnsupportedOperationException("client:read is used through OnDemandService, not in scripts");
    }
}
