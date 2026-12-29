package com.delcyon.capo.server;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.w3c.dom.Document;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.Action;
import com.delcyon.capo.resourcemanager.ResourceDescriptor.State;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;
import com.delcyon.capo.resourcemanager.types.JcrResourceDescriptor;
import com.delcyon.capo.xml.XPath;

/**
 * Reading and writing the server's own documents in the repository (repo:/...), for the services that keep their
 * settings there - releases, integrity policies.
 */
public interface RepositoryDocuments
{
    /** a path's last name */
    default String lastSegment(String uri)
    {
        String trimmed = uri.endsWith("/") ? uri.substring(0, uri.length() - 1) : uri;
        return trimmed.substring(trimmed.lastIndexOf('/') + 1);
    }

    default boolean exists(String uri) throws Exception
    {
        return CapoApplication.getDataManager().getResourceDescriptor(null, uri).getResourceMetaData(null).exists();
    }

    /** a repository node by its repo: path, made (with any missing parents) if it isn't there */
    default ResourceDescriptor node(String uri) throws Exception
    {
        String path = uri.substring("repo:".length());
        ResourceDescriptor node = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/");
        for (String name : path.split("/"))
        {
            if (name.isEmpty() == false)
            {
                node = child(node, name);
            }
        }
        return node;
    }

    /** a child of a repository node, made (and its parent made a container) if it isn't there */
    default ResourceDescriptor child(ResourceDescriptor parent, String name) throws Exception
    {
        if (parent instanceof JcrResourceDescriptor && parent.getResourceMetaData(null).isContainer() == false)
        {
            parent.getResourceMetaData(null).setValue(ContentMetaData.Attributes.container.toString(), true + "");
        }
        ResourceDescriptor child = parent.getChildResourceDescriptor(null, name);
        if (child.getResourceMetaData(null).exists() == false)
        {
            child.performAction(null, Action.CREATE);
            parent.reset(State.OPEN);
        }
        return child;
    }

    /** the names of a node's children, sorted (none if the node isn't there) */
    default List<String> childNames(String uri) throws Exception
    {
        List<String> names = new ArrayList<String>();
        if (exists(uri))
        {
            for (ContentMetaData child : node(uri).getResourceMetaData(null).getContainedResources())
            {
                names.add(lastSegment(child.getResourceURI().getResourceURIString()));
            }
        }
        Collections.sort(names);
        return names;
    }

    /** a document, or null if it isn't there or is empty */
    default Document readDocument(String uri) throws Exception
    {
        byte[] content = readBytes(uri);
        if (content == null || content.length == 0)
        {
            return null;
        }
        return CapoApplication.getDocumentBuilder().parse(new ByteArrayInputStream(content));
    }

    /** a file's bytes, or null if it isn't there */
    default byte[] readBytes(String uri) throws Exception
    {
        ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, uri);
        if (resourceDescriptor.getResourceMetaData(null).exists() == false)
        {
            return null;
        }
        byte[] content = resourceDescriptor.readBlock(null);
        resourceDescriptor.close(null);
        return content;
    }

    default void writeDocument(String uri, Document document) throws Exception
    {
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        XPath.dumpNode(document, content);
        writeBytes(uri, content.toByteArray());
    }

    default void writeBytes(String uri, byte[] content) throws Exception
    {
        String parent = uri.substring(0, uri.lastIndexOf('/'));
        child(node(parent), lastSegment(uri)).writeBlock(null, content);
    }

    /** writes a file as a new version, so the ones before it are kept (the library's files, files stored from clients) */
    default void writeVersioned(String uri, byte[] content) throws Exception
    {
        String parent = uri.substring(0, uri.lastIndexOf('/'));
        ResourceDescriptor target = child(node(parent), lastSegment(uri));
        if (target instanceof com.delcyon.capo.resourcemanager.types.Versionable && ((com.delcyon.capo.resourcemanager.types.Versionable) target).isVersioned())
        {
            ((com.delcyon.capo.resourcemanager.types.Versionable) target).checkout();
            target.writeBlock(null, content);
            ((com.delcyon.capo.resourcemanager.types.Versionable) target).checkin();
        }
        else
        {
            target.writeBlock(null, content);
            target.performAction(null, Action.CHECKOUT);
            target.performAction(null, Action.CHECKIN);
        }
    }

    /** a versioned file's versions, oldest first: each one's version (its name), when (ms), size, md5, and whether it's the current one - none when it isn't versioned or isn't there */
    default List<java.util.Map<String, String>> versions(String uri) throws Exception
    {
        List<java.util.Map<String, String>> versions = new ArrayList<java.util.Map<String, String>>();
        ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, uri);
        if (resourceDescriptor.getResourceMetaData(null).exists() == false || resourceDescriptor instanceof com.delcyon.capo.resourcemanager.types.Versionable == false)
        {
            return versions;
        }
        for (com.delcyon.capo.resourcemanager.types.ContentMetaData version : ((com.delcyon.capo.resourcemanager.types.Versionable) resourceDescriptor).getVersionHistory())
        {
            //the root version is the empty one before the first check in
            if ("jcr:rootVersion".equals(version.getValue("versionName")))
            {
                continue;
            }
            java.util.Map<String, String> one = new java.util.LinkedHashMap<String, String>();
            one.put("version", version.getValue("versionName"));
            one.put("when", version.getValue("versionTimeStamp"));
            one.put("size", version.getValue("size"));
            one.put("md5", version.getValue("MD5"));
            one.put("current", version.getValue("isBaseVersion"));
            versions.add(one);
        }
        return versions;
    }

    /** one version of a versioned file (its name, from versions), or null if there's no such version */
    default byte[] readVersion(String uri, String versionName) throws Exception
    {
        ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, uri);
        if (resourceDescriptor.getResourceMetaData(null).exists() == false || resourceDescriptor instanceof com.delcyon.capo.resourcemanager.types.Versionable == false)
        {
            return null;
        }
        com.delcyon.capo.resourcemanager.types.Versionable versionable = (com.delcyon.capo.resourcemanager.types.Versionable) resourceDescriptor;
        for (com.delcyon.capo.resourcemanager.types.ContentMetaData version : versionable.getVersionHistory())
        {
            if (versionName.equals(version.getValue("versionName")))
            {
                String versionURI = versionable.getVersion(version.getResourceURI().getResourceURIString());
                return versionURI == null ? null : readBytes(versionURI);
            }
        }
        return null;
    }

    /** where the library files capo has shipped are listed, so each is put in once: one deleted on purpose stays deleted */
    String SHIPPED = "repo:/configuration/shipped.xml";

    /** shipNew for files named name.xml */
    default List<String> shipNew(String folderURI, String resourceFolder, String[] names) throws Exception
    {
        List<String> files = new ArrayList<String>();
        for (String name : names)
        {
            files.add(name + ".xml");
        }
        return shipFiles(folderURI, resourceFolder, files);
    }

    /**
     * Keeps shipped files (resources/&lt;resourceFolder&gt;/&lt;file&gt;) in folderURI up to date with this build, without
     * touching anyone's work. shipped.xml remembers each file shipped, with a hash of it as shipped:
     * <ul>
     * <li>never shipped, and not there: put in;</li>
     * <li>still just as shipped, and this build's is different: replaced by this build's;</li>
     * <li>changed since (edited here), or deleted: left as it is.</li>
     * </ul>
     * A file that was there before shipped.xml knew of it is left as it is, unless it's this build's already - from then on
     * it's known as shipped (brought up to date by later builds). Returns
     * the files put in or brought up to date.
     */
    default List<String> shipFiles(String folderURI, String resourceFolder, List<String> files) throws Exception
    {
        Document shipped = exists(SHIPPED) ? readDocument(SHIPPED) : null;
        if (shipped == null)
        {
            shipped = CapoApplication.getDocumentBuilder().newDocument();
            shipped.appendChild(shipped.createComment(" The files capo has shipped, each with a hash of it as shipped: one still as shipped is brought up to date by a newer capo; one edited, or deleted, is left alone. Take a line out (and the file) to have it put back at the next start. "));
            shipped.appendChild(shipped.createElement("shipped"));
        }
        java.util.Map<String, org.w3c.dom.Element> known = new java.util.HashMap<String, org.w3c.dom.Element>();
        for (org.w3c.dom.Node node = shipped.getDocumentElement().getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof org.w3c.dom.Element element)
            {
                known.put(element.getAttribute("uri"), element);
            }
        }
        List<String> put = new ArrayList<String>();
        boolean changed = false;
        for (String file : files)
        {
            String uri = folderURI + "/" + file;
            byte[] build;
            try (java.io.InputStream inputStream = RepositoryDocuments.class.getClassLoader().getResourceAsStream(resourceFolder + "/" + file))
            {
                if (inputStream == null)
                {
                    continue;
                }
                build = inputStream.readAllBytes();
            }
            String buildHash = hash(build);
            org.w3c.dom.Element entry = known.get(uri);
            byte[] current = exists(uri) ? readBytes(uri) : null;
            if (entry == null)
            {
                entry = shipped.createElement("file");
                entry.setAttribute("uri", uri);
                shipped.getDocumentElement().appendChild(entry);
                known.put(uri, entry);
                changed = true;
                if (current == null)
                {
                    writeBytes(uri, build);
                    put.add(file);
                    entry.setAttribute("hash", buildHash);
                }
                else
                {
                    //there before this was kept: only known as shipped if it's this build's
                    entry.setAttribute("hash", hash(current).equals(buildHash) ? buildHash : "");
                }
                continue;
            }
            //not known as shipped (there before shipped.xml), but it's this build's now: known as shipped from here on, so later builds bring it up to date
            if (current != null && entry.getAttribute("hash").isEmpty() && hash(current).equals(buildHash))
            {
                entry.setAttribute("hash", buildHash);
                changed = true;
                continue;
            }
            if (current != null && entry.getAttribute("hash").isEmpty() == false && hash(current).equals(entry.getAttribute("hash")) && buildHash.equals(entry.getAttribute("hash")) == false)
            {
                writeBytes(uri, build);
                put.add(file);
                entry.setAttribute("hash", buildHash);
                changed = true;
            }
        }
        if (changed || put.isEmpty() == false)
        {
            node("repo:/configuration");
            writeDocument(SHIPPED, shipped);
        }
        return put;
    }

    /** a root element's attribute set in an XML file's text, everything else in it kept as it is */
    default String withRootAttribute(String text, String root, String attribute, String value)
    {
        java.util.regex.Matcher start = java.util.regex.Pattern.compile("<" + root + "\\b[^>]*>").matcher(text);
        if (start.find() == false)
        {
            throw new IllegalArgumentException("no <" + root + "> in it");
        }
        String escaped = value.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;");
        String tag = start.group();
        java.util.regex.Matcher present = java.util.regex.Pattern.compile("(\\s" + attribute + "\\s*=\\s*)(\"[^\"]*\"|'[^']*')").matcher(tag);
        String changed = present.find()
                ? tag.substring(0, present.start()) + present.group(1) + "\"" + escaped + "\"" + tag.substring(present.end())
                : "<" + root + " " + attribute + "=\"" + escaped + "\"" + tag.substring(root.length() + 1);
        return text.substring(0, start.start()) + changed + text.substring(start.end());
    }

    /** a file's SHA-256, in hex */
    default String hash(byte[] content) throws Exception
    {
        return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(content));
    }

    /** removes a file or node if it's there */
    default void delete(String uri) throws Exception
    {
        ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, uri);
        if (resourceDescriptor.getResourceMetaData(null).exists())
        {
            resourceDescriptor.performAction(null, Action.DELETE);
        }
    }
}
