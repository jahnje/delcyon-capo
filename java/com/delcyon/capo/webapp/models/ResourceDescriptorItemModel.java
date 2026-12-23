package com.delcyon.capo.webapp.models;

import java.util.List;

import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.types.ContentMetaData;
import com.delcyon.capo.webapp.models.DomItemModel.DomUse;

import eu.webtoolkit.jwt.ItemDataRole;
import eu.webtoolkit.jwt.Orientation;
import eu.webtoolkit.jwt.SortOrder;
import eu.webtoolkit.jwt.WAbstractItemModel;
import eu.webtoolkit.jwt.WModelIndex;
/**
 * 
 * @author jeremiah
 *To implement a custom model, you need to reimplement the following methods:

getIndex() and getParent() methods that allow one to navigate the model
getColumnCount() and getRowCount() to specify the top level geometry and the nested geometry at every item
getData() to return the data for an item
optionally, getHeaderData() to return row and column header data
optionally, getFlags() to indicate data options
 */
public class ResourceDescriptorItemModel extends WAbstractItemModel
{
    public static ItemDataRole ResourceURI_ROLE = new ItemDataRole(64);
    
	int indexCounter = 0;
	private ResourceDescriptor topLevelResourceDescriptor;
	private DomUse domUse = null;
	public ResourceDescriptorItemModel(ResourceDescriptor resourceDescriptor,DomItemModel.DomUse navigation)
	{	    
		this.topLevelResourceDescriptor = resourceDescriptor;
		this.domUse = navigation;
		//the tree shows a page's user only what they may see: their servers, the library, not the repository's insides
		if (eu.webtoolkit.jwt.WApplication.getInstance() instanceof com.delcyon.capo.webapp.servlets.CapoWebApplication page)
		{
		    visible = page::mayViewPath;
		}
	}

	/** which repository paths (/clients/capo.client.6) show in the tree */
	private java.util.function.Predicate<String> visible = path -> true;
	
	/**
	 * Resets the model, and invalidates any data. If you have an index, you may want to use fireDataChanged instead.
	 */
	public void reload()
	{
	    reset();
	}
	
	public ResourceDescriptor getTopLevelResourceDescriptor()
    {
        return topLevelResourceDescriptor;
    }
	
	@Override
    public Object getHeaderData(int section, Orientation orientation, ItemDataRole role)
    {
        if (section == 0 && role.getValue() == ItemDataRole.Display.getValue())
        {
            return topLevelResourceDescriptor.getLocalName();
        }
        else
        {
            return null;
        }
    }
	
	@Override
	public int getColumnCount(WModelIndex parent)
	{
		if (domUse == DomUse.NAVIGATION)
		{
			return 1;
		}
		else if (domUse == DomUse.ATTRIBUTES)
		{
			return 2;
		}
		else
		{
			try
            {
                return topLevelResourceDescriptor.getContentMetaData(null).getSupportedAttributes().size();
            }
            catch (Exception e)
            {
                // TODO Auto-generated catch block
                e.printStackTrace();
                return 1;
            }
		}
	}

	@Override
	public int getRowCount(WModelIndex parent)
	{
		ResourceDescriptor parentNode = null;
		if(parent == null)
		{
			parentNode = topLevelResourceDescriptor;						
		}
		else
		{
			parentNode = (ResourceDescriptor) parent.getInternalPointer();
		}
		
		if (domUse == DomUse.ATTRIBUTES)
		{
			if(parentNode instanceof ResourceDescriptor)
			{
				try
                {
				    if (parentNode.getResourceMetaData(null).isContainer() == false)
	                {
				        if(parentNode.getContentMetaData(null) == null)
				        {
				            return parentNode.getResourceMetaData(null).getSupportedAttributes().size();
				        }
				        else
				        {
				            return parentNode.getContentMetaData(null).getSupportedAttributes().size();
				        }
	                }
                    return parentNode.getResourceMetaData(null).getSupportedAttributes().size();
                }
                catch (Exception e)
                {
                    // TODO Auto-generated catch block
                    e.printStackTrace();
                    return 0;
                }
			}
			else
			{
				return 0;
			}
		}
		else
		{
			try
            {
			    if (parentNode.getResourceMetaData(null).isContainer() == false)
			    {
			        return 0;
			    }
			    String key = uriOf(parentNode);
			    if (telling.containsKey(key))
			    {
			        return telling.get(key).size();
			    }
			    List<String> children = childURIs(parentNode);
			    told.put(key, children);
			    return children.size();
            }
            catch (Exception e)
            {
                // TODO Auto-generated catch block
                e.printStackTrace();
                return 0;
            }
		}
	}

	@Override
	public void sort(int column, SortOrder order)
	{
	    
	    // TODO Auto-generated method stub
	    super.sort(column, order);
	}
	
	@Override
	//Should be called get this index's parent index
	public WModelIndex getParent(WModelIndex index)
	{
	    try
	    {
	        
	        if(index.getInternalPointer() instanceof ContentMetaData)
	        {
	            return null;
	        }
	        ResourceDescriptor node = (ResourceDescriptor) index.getInternalPointer();
	        if(node.getParentResourceDescriptor() == null)
	        {
	            return null;
	        }
	        //check for this since were looking for the index of our parent, and if our parent isn't the child of someone, then it has no valid index
	        else if(node.getParentResourceDescriptor().getParentResourceDescriptor() == null)
	        {
	            return null;
	        }


	        node = (ResourceDescriptor) node.getParentResourceDescriptor();




	        ResourceDescriptor grandParentNode = (ResourceDescriptor) node.getParentResourceDescriptor();
	        //its row among the children the tree shows
	        int row = childURIs(grandParentNode).indexOf(uriOf(node));
	        if (row >= 0)
	        {
	            return createIndex(row, 0, canonical(node));
	        }
	    } catch (Exception exception)
	    {
	        exception.printStackTrace();
	    }
		return null;
			
		 
	}

	@Override
	public Object getData(WModelIndex index, ItemDataRole role)
	{
	    if (role.getValue() == ItemDataRole.Display.getValue())
	    {	
	        if (domUse == DomUse.ATTRIBUTES)
	        {
	            ContentMetaData attr = (ContentMetaData) index.getInternalPointer();
	            if (index.getColumn() == 0)
	            {
	                return attr.getSupportedAttributes().get(index.getRow());
	            }
	            else
	            {	
	            	if(attr.getSupportedAttributes().get(index.getRow()).startsWith("jcr:data"))
	            	{
	            		return "DATA";
	            	}
	            	else
	            	{
	            		return attr.getValue(attr.getSupportedAttributes().get(index.getRow()));
	            	}
	            }
	        }
	        else
	        {

	            ResourceDescriptor node = (ResourceDescriptor)index.getInternalPointer();
	            return label(node);
	        }
	    }
	    else if (role.getValue() == ItemDataRole.ToolTip.getValue() && domUse != DomUse.ATTRIBUTES)
	    {
	        com.delcyon.capo.server.ClientStatusService.Summary summary = summary((ResourceDescriptor) index.getInternalPointer());
	        return summary == null ? null : summary.describe();
	    }
	    else if (role.getValue() == ItemDataRole.MimeType.getValue())
	    {
	        if (domUse == DomUse.ATTRIBUTES)
	        {
	            return null;
	        }
	        else
	        {
	            try
	            {
	                if (((ResourceDescriptor)index.getInternalPointer()).getResourceMetaData(null).isContainer() == false)
	                {
	                    return ((ResourceDescriptor)index.getInternalPointer()).getContentMetaData(null).getValue("mimeType");
	                }
	            }catch (Exception exception)
	            {
	                exception.printStackTrace();

	            }                
	        }
	    }
	    else if(role == ResourceURI_ROLE)
	    {
	        return ((ResourceDescriptor)index.getInternalPointer()).getResourceURI();
	    }
	    return null;

	}

	// ===================================== keeping up with the repository =====================================

	/** each parent's children (their URIs) as the view was last told them */
	private final java.util.Map<String, List<String>> told = new java.util.HashMap<String, List<String>>();
	/** a parent's children while the view is being told what was added or removed, one change at a time */
	private final java.util.Map<String, List<String>> telling = new java.util.HashMap<String, List<String>>();

	private String uriOf(ResourceDescriptor node)
	{
	    return node.getResourceURI() == null ? "" : node.getResourceURI().getResourceURIString();
	}

	private List<String> childURIs(ResourceDescriptor parent) throws Exception
	{
	    List<String> uris = new java.util.ArrayList<String>();
	    for (ContentMetaData child : parent.getResourceMetaData(null).getContainedResources())
	    {
	        String uri = child.getResourceURI().getResourceURIString();
	        if (visible.test(repositoryPath(uri)))
	        {
	            uris.add(uri);
	        }
	    }
	    return uris;
	}

	/** a tree URI (repo:/clients/capo.client.6) as the repository's path (/clients/capo.client.6) */
	private String repositoryPath(String uri)
	{
	    String path = uri.replaceFirst("^[a-z]+:", "").replaceAll("/+", "/");
	    return path.length() > 1 && path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
	}

	/**
	 * Brings the tree up to date with what changed in the repository, without reloading it: the rows added or removed
	 * under the nodes it has shown, and the labels of the clients that changed (their hostnames). What's expanded and
	 * selected stays.
	 */
	public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
	{
	    if (domUse == DomUse.ATTRIBUTES)
	    {
	        return;
	    }
	    java.util.Set<String> parents = new java.util.HashSet<String>();
	    for (String path : changes.getPaths())
	    {
	        parents.add(path);
	        parents.add(path.lastIndexOf('/') > 0 ? path.substring(0, path.lastIndexOf('/')) : "/");
	    }
	    for (String parentURI : new java.util.ArrayList<String>(told.keySet()))
	    {
	        if (told.containsKey(parentURI) && parents.contains(repositoryPath(parentURI)))
	        {
	            tellChildren(parentURI);
	        }
	    }
	    for (String client : changes.getClients())
	    {
	        relabel(client);
	    }
	}

	/** tells the view which of a parent's children were removed and added since it was last told */
	private void tellChildren(String parentURI)
	{
	    try
	    {
	        ResourceDescriptor parent = parentURI.equals(uriOf(topLevelResourceDescriptor)) ? topLevelResourceDescriptor : descriptors.get(parentURI);
	        WModelIndex parentIndex = parent == null || parent == topLevelResourceDescriptor ? null : indexOf(parent);
	        if (parent == null || (parent != topLevelResourceDescriptor && parentIndex == null))
	        {
	            told.remove(parentURI);
	            return;
	        }
	        List<String> now = parent.getResourceMetaData(null) == null || parent.getResourceMetaData(null).isContainer() == false ? new java.util.ArrayList<String>() : childURIs(parent);
	        List<String> working = new java.util.ArrayList<String>(told.get(parentURI));
	        if (working.equals(now))
	        {
	            return;
	        }
	        telling.put(parentURI, working);
	        try
	        {
	            for (int index = working.size() - 1; index >= 0; index--)
	            {
	                if (now.contains(working.get(index)) == false)
	                {
	                    beginRemoveRows(parentIndex, index, index);
	                    forget(working.remove(index));
	                    endRemoveRows();
	                }
	            }
	            for (int index = 0; index < now.size(); index++)
	            {
	                if (index >= working.size() || working.get(index).equals(now.get(index)) == false)
	                {
	                    if (working.contains(now.get(index)))
	                    {
	                        //moved: the order changed, the rows are the same
	                        telling.remove(parentURI);
	                        layoutAboutToBeChanged().trigger();
	                        told.put(parentURI, now);
	                        layoutChanged().trigger();
	                        return;
	                    }
	                    beginInsertRows(parentIndex, index, index);
	                    working.add(index, now.get(index));
	                    endInsertRows();
	                }
	            }
	        }
	        finally
	        {
	            telling.remove(parentURI);
	        }
	        told.put(parentURI, now);
	    }
	    catch (Exception exception)
	    {
	        com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.FINE, "Couldn't bring the tree's " + parentURI + " up to date", exception);
	    }
	}

	/** a removed node and everything under it, forgotten */
	private void forget(String uri)
	{
	    descriptors.keySet().removeIf(known -> known.equals(uri) || known.startsWith(uri + "/"));
	    told.keySet().removeIf(known -> known.equals(uri) || known.startsWith(uri + "/"));
	}

	/** the index of a node the view has been given, from its row in its parent's children as the view was told them */
	private WModelIndex indexOf(ResourceDescriptor node) throws Exception
	{
	    ResourceDescriptor parent = node.getParentResourceDescriptor();
	    if (parent == null)
	    {
	        return null;
	    }
	    List<String> siblings = told.get(uriOf(parent));
	    int row = siblings == null ? -1 : siblings.indexOf(uriOf(node));
	    return row < 0 ? null : createIndex(row, 0, node);
	}

	/** every client's row drawn again: how clients are named changed (User > Show client ids) */
	public void relabelAll()
	{
	    for (java.util.Map.Entry<String, List<String>> parent : told.entrySet())
	    {
	        List<String> children = parent.getValue();
	        for (int row = 0; row < children.size(); row++)
	        {
	            ResourceDescriptor node = descriptors.get(children.get(row));
	            if (node != null && CLIENT_NODE.matcher(children.get(row)).matches())
	            {
	                WModelIndex index = createIndex(row, 0, node);
	                dataChanged().trigger(index, index);
	            }
	        }
	    }
	}

	/** a client's rows (under clients, and under its tags) drawn again: its hostname may have changed */
	private void relabel(String clientID)
	{
	    for (java.util.Map.Entry<String, List<String>> parent : told.entrySet())
	    {
	        List<String> children = parent.getValue();
	        for (int row = 0; row < children.size(); row++)
	        {
	            java.util.regex.Matcher client = CLIENT_NODE.matcher(children.get(row));
	            ResourceDescriptor node = descriptors.get(children.get(row));
	            if (node != null && ((client.matches() && client.group(1).equals(clientID)) || CLIENTS_NODE.matcher(children.get(row)).matches()))
	            {
	                WModelIndex index = createIndex(row, 0, node);
	                dataChanged().trigger(index, index);
	            }
	        }
	    }
	}

	/** a client's node (clients/<client>, or clients/by-tag/<tag>/<client>) */
	private static final java.util.regex.Pattern CLIENT_NODE = java.util.regex.Pattern.compile("repo:/+clients/+(?:by-tag/+[^/]+/+)?([^/]+)/?$");

	/** the clients node, and a tag's: they show their clients' status put together */
	private static final java.util.regex.Pattern CLIENTS_NODE = java.util.regex.Pattern.compile("repo:/+clients(?:/+by-tag/+([^/]+))?/?$");

	/**
	 * a node's name - a client's with its status chips and hostname: alma9.example.com ⬆12 Δ3 96% (capo.client.3); the
	 * clients node and a tag's with their clients' chips together
	 */
	private String label(ResourceDescriptor node)
	{
	    String name = node.getLocalName();
	    com.delcyon.capo.server.ClientStatusService.Summary summary = summary(node);
	    if (summary == null)
	    {
	        return name;
	    }
	    String chips = summary.chips();
	    String labelled = chips.isEmpty() ? name : name + "  " + chips;
	    if (summary.clientID.equals(name) == false)
	    {
	        return labelled;
	    }
	    //what people know it by first: its hostname, then its chips, then its id
	    String known = summary.name();
	    //its id only when asked for (User > Show client ids)
	    boolean ids = (eu.webtoolkit.jwt.WApplication.getInstance() instanceof com.delcyon.capo.webapp.servlets.CapoWebApplication application && application.isShowingClientIds())
	        || (com.delcyon.capo.CapoApplication.getApplication() instanceof com.delcyon.capo.server.CapoServer server && server.getReleaseService().sharesHostname(name));
	    return known.equals(name) ? labelled : known + (chips.isEmpty() ? "" : "  " + chips) + (ids ? "  (" + name + ")" : "");
	}

	/** a client's node's status, or its clients' together for the clients node and a tag's; null for any other node */
	private com.delcyon.capo.server.ClientStatusService.Summary summary(ResourceDescriptor node)
	{
	    String name = node.getLocalName();
	    if (node.getResourceURI() == null || name == null || name.startsWith("by-") || com.delcyon.capo.CapoApplication.getApplication() instanceof com.delcyon.capo.server.CapoServer == false)
	    {
	        return null;
	    }
	    com.delcyon.capo.server.CapoServer server = (com.delcyon.capo.server.CapoServer) com.delcyon.capo.CapoApplication.getApplication();
	    String uri = node.getResourceURI().getResourceURIString();
	    try
	    {
	        java.util.regex.Matcher client = CLIENT_NODE.matcher(uri);
	        if (client.matches())
	        {
	            return server.getClientStatusService().summary(client.group(1));
	        }
	        java.util.regex.Matcher clients = CLIENTS_NODE.matcher(uri);
	        if (clients.matches())
	        {
	            List<String> ids = clients.group(1) == null ? server.getReleaseService().listClients() : server.getReleaseService().clientsTagged(clients.group(1));
	            return server.getClientStatusService().combined(name, ids);
	        }
	    }
	    catch (Exception exception)
	    {
	        //no chips
	    }
	    return null;
	}

	/**
	 * one descriptor a path: a tree view keeps its rows (and its selection) by index, and an index by its descriptor -
	 * so a path that came back as a new object (its parent's children read again, after a client's page wrote under it)
	 * would lose its row's highlight
	 */
	private final java.util.Map<String, ResourceDescriptor> descriptors = new java.util.HashMap<String, ResourceDescriptor>();

	/** the descriptor already used for this one's path, while it's still usable; else this one, from now on */
	private ResourceDescriptor canonical(ResourceDescriptor resourceDescriptor)
	{
	    if (resourceDescriptor == null || resourceDescriptor.getResourceURI() == null)
	    {
	        return resourceDescriptor;
	    }
	    String uri = resourceDescriptor.getResourceURI().getResourceURIString();
	    ResourceDescriptor known = descriptors.get(uri);
	    try
	    {
	        if (known != null && known.getResourceState() != com.delcyon.capo.resourcemanager.ResourceDescriptor.State.RELEASED)
	        {
	            return known;
	        }
	    }
	    catch (Exception exception)
	    {
	        //its state can't be read: the new one, then
	    }
	    descriptors.put(uri, resourceDescriptor);
	    return resourceDescriptor;
	}
	@Override
	//we're making an index here using the our id as the ptr in create index
	public WModelIndex getIndex(int row, int column, WModelIndex parent)
	{
	    
	    try
	    {
	        if (domUse == DomUse.ATTRIBUTES)
	        {
	            //if (parent == null)
	            {
	                return createIndex(row, column, topLevelResourceDescriptor.getResourceMetaData(null));
	            }
//	            else
//	            {
//	                
//	            }
	        }
	        else
	        {
	            ResourceDescriptor parentResourceDescriptor = null;
	            if (parent != null)
	            {
	                parentResourceDescriptor = (ResourceDescriptor) parent.getInternalPointer();
	            }
	            else
	            {
	                parentResourceDescriptor = topLevelResourceDescriptor;
	                //return createIndex(row, column, parentResourceDescriptor);
	            }

	            //while the view is being told of added and removed rows, it sees them one change at a time
	            List<String> telling = this.telling.get(uriOf(parentResourceDescriptor));
	            List<String> childURIs = telling != null ? telling : childURIs(parentResourceDescriptor);
	            if (row < childURIs.size())
	            {
	                String childURI = childURIs.get(row);
	                ResourceDescriptor childResourceDescriptor = descriptors.get(childURI);
	                if (childResourceDescriptor == null || childResourceDescriptor.getResourceState() == com.delcyon.capo.resourcemanager.ResourceDescriptor.State.RELEASED)
	                {
	                    try
	                    {
	                        childResourceDescriptor = (ResourceDescriptor) parentResourceDescriptor.getChildResourceDescriptor(null, childURI);
	                    }
	                    catch (Exception exception)
	                    {
	                        childResourceDescriptor = null;
	                    }
	                    //a child new since the parent read its children comes back made from a wrong path
	                    if (childResourceDescriptor != null && childURI.equals(uriOf(childResourceDescriptor)) == false)
	                    {
	                        childResourceDescriptor = null;
	                    }
	                }
	                if (childResourceDescriptor == null)
	                {
	                    //new since the parent read its children: made from its URI, as the parent would have
	                    childResourceDescriptor = com.delcyon.capo.CapoApplication.getDataManager().getResourceDescriptor(null, childURI);
	                    childResourceDescriptor.setParentResourceDescriptor(parentResourceDescriptor);
	                }
	                if (childResourceDescriptor == null || childResourceDescriptor.getResourceMetaData(null) == null)
	                {
	                    System.out.println("HMMMMMMMMMMM");
	                }
	                childResourceDescriptor = canonical(childResourceDescriptor);
	                if (column > 0)
	                {
	                    return createIndex(row, column, childResourceDescriptor.getResourceMetaData(null));
	                }
	                else
	                {
	                    return createIndex(row, column, childResourceDescriptor);	
	                }
	            }
	            
	            else
	            {
	                return null;
	            }
	        }
	    }catch (Exception exception)
	    {
	        exception.printStackTrace();
	        return null;
	    }
	}

	@Override
	protected WModelIndex createIndex(int row, int column, Object ptr)
	{
	    
	    return super.createIndex(row, column, ptr);
	}

	@Override
	public void beginRemoveRows(WModelIndex parent, int first, int last)
	{
	    // TODO Auto-generated method stub
	    super.beginRemoveRows(parent, first, last);
	}
	
	/**
	 * reloads a child based on it's parents index, use append if you'll be adding rows, otherwise append can be false.
	 * @param parentIndex
	 * @param append
	 */
    public void fireDataChanged(WModelIndex parentIndex,boolean append)
    {
        //reload();
        if(append)
        {
            beginInsertRows(parentIndex, getRowCount(parentIndex)-1, getRowCount(parentIndex)-1);
         //   dataChanged().trigger(parentIndex, parentIndex);
            endInsertRows();
        }
        else
        {            
            endRemoveRows();
        }
        //int rowCount = getRowCount(parentIndex); //should be number of children
        //WModelIndex childIndex = getIndex(rowCount-1, 0, parentIndex);
//        if (rowCount > 0)
//        {   
//            beginInsertRows(index, getRowCount(index)-1, getRowCount(index));
//            endInsertRows();
//            //
//        }
//        else
        //dataChanged().trigger(parentIndex,childIndex);
//        {
//            beginInsertRows(index, rowCount,rowCount);
//            endInsertRows();
//        }
        
    }

   
}
