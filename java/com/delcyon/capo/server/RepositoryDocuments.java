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
