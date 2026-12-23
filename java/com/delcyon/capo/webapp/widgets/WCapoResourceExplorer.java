package com.delcyon.capo.webapp.widgets;

import java.util.List;
import java.util.SortedSet;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.resourcemanager.ResourceType;
import com.delcyon.capo.resourcemanager.ResourceURI;
import com.delcyon.capo.resourcemanager.types.JcrResourceType;
import com.delcyon.capo.webapp.models.DomItemModel.DomUse;
import com.delcyon.capo.webapp.models.ResourceDescriptorItemModel;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

import eu.webtoolkit.jwt.AlignmentFlag;
import eu.webtoolkit.jwt.LinkType;
import eu.webtoolkit.jwt.MatchOptions;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCompositeWidget;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WGridLayout;
import eu.webtoolkit.jwt.WLink;
import eu.webtoolkit.jwt.WModelIndex;
import eu.webtoolkit.jwt.WMouseEvent;
import eu.webtoolkit.jwt.WPushButton;

/**
 * This Widget combines a resource tree and a resource editor.
 * It automatically  
 * @author jeremiah
 *
 */
public class WCapoResourceExplorer extends WCompositeWidget implements QuietRefresh
{
    /** the tree's rows and labels, then the editor's showing tab, brought up to date with the repository */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (capoResourceTreeView != null && capoResourceTreeView.getModel() instanceof ResourceDescriptorItemModel)
        {
            ((ResourceDescriptorItemModel) capoResourceTreeView.getModel()).changed(changes);
            //a path asked to be opened before the tree knew of it (a file just made)
            if (pendingPath != null && changes.getPaths().stream().anyMatch(changed -> changed.equals(pendingPath) || changed.startsWith(pendingPath + "/")))
            {
                String path = pendingPath;
                pendingPath = null;
                openPath(path);
            }
        }
        if (capoResourceEditor != null)
        {
            capoResourceEditor.changed(changes);
        }
    }

    private ResourceType resourceType = new JcrResourceType();
    private WContainerWidget container = new WContainerWidget();
    private WGridLayout contentPaneLayout;
    private WCapoResourceTreeView capoResourceTreeView;    
    private WCapoResourceEditor capoResourceEditor;
    private WPushButton resetButton;
    private WPushButton saveButton;
    
    public WCapoResourceExplorer()
    {
        setImplementation(container);
        setMargin(0);
        container.setLayout(getResourceExplorerLayout());
        //container.setAttributeValue("style", "background-image: url('/wr/images/background.png'); background-repeat: no-repeat; background-position: bottom right; background-size: contain;");
        getResourceExplorerLayout().addWidget(getCapoResourceTreeView(), 0, 0,1,0);
        getResourceExplorerLayout().addWidget(getResourceEditor(), 0, 1);
        getResourceExplorerLayout().addWidget(getSaveButton(), 2, 0, 1, 1, AlignmentFlag.Top); 
        getResourceExplorerLayout().addWidget(getResetButton(), 3, 0, 1, 1, AlignmentFlag.Top);
        WApplication.getInstance().internalPathChanged().addListener(this,this::processInternalPathChange);
    }
    
    private WGridLayout getResourceExplorerLayout() {
        if (contentPaneLayout == null)
        {
            contentPaneLayout = new WGridLayout();          
            contentPaneLayout.setColumnStretch(1, 1);
            contentPaneLayout.setContentsMargins(0, 0, 0, 0);
            contentPaneLayout.setColumnResizable(0);
            contentPaneLayout.setRowStretch(1, 1);
            contentPaneLayout.setRowStretch(0, 1);
        }
         return contentPaneLayout;
    }
    
    private  WCapoResourceTreeView getCapoResourceTreeView() {
        if(capoResourceTreeView == null)
        {
            capoResourceTreeView = new WCapoResourceTreeView();
            //watch for selection change events
            capoResourceTreeView.selectionChanged().addListener(this, this::selectedItemChanged);
            //watch for internal patch change requests from tree
            capoResourceTreeView.doubleClicked().addListener(this, this::processTreeDoubleClick);
        }       

        return capoResourceTreeView;
    }
 
    /** every client's name shown again, in the tree and the page (User > Show client ids changed) */
    public void reshow()
    {
        if (getCapoResourceTreeView().getModel() instanceof com.delcyon.capo.webapp.models.ResourceDescriptorItemModel model)
        {
            model.relabelAll();
        }
        getResourceEditor().reshow();
    }

    private WCapoResourceEditor getResourceEditor() 
    {
        if (capoResourceEditor == null)
        {
            capoResourceEditor = new WCapoResourceEditor();
            capoResourceEditor.setOpenClient(this::openClient);
            capoResourceEditor.setOpenClientTab(this::openClient);
            capoResourceEditor.setOpenPath(this::openPath);
        
        }
        return capoResourceEditor;
    }
    
    /**
     * selects a client's node in the tree (clients opened up to show it), as clicking it would: its pages open. Leaves
     * the tree as it is if the client isn't in it.
     */
    /**
     * Back where the person was: the node at this path opened and selected, and the tab they had (the browser's
     * cookie) shown, if that node has it. For a new session - a reload, or the server restarted.
     */
    public void restore(String path, String tab)
    {
        if (path == null || path.isBlank() || path.equals("/"))
        {
            return;
        }
        openPath(path);
        if (tab != null && tab.isBlank() == false)
        {
            getResourceEditor().selectTab(tab);
        }
    }

    public void openClient(String clientID)
    {
        openPath("/clients/" + clientID);
    }

    /** a client's node selected, on one of its tabs (or that tab shown, when it's already the client showing) */
    public void openClient(String clientID, String tab)
    {
        openPath("/clients/" + clientID);
        getResourceEditor().selectTab(tab);
    }

    /**
     * selects a repository path's node in the tree (/conformance/tests/x.xml), opening each node on the way down to
     * it, as clicking it would: its pages open. Leaves the tree as it is if the path isn't in it.
     */
    /** a path asked to be opened that the tree didn't have yet: opened when the repository says it's there */
    private String pendingPath;

    public void openPath(String path)
    {
        pendingPath = null;
        //a folder opened by its address is the tree's root, not a node in it: show it in the editor directly
        ResourceDescriptor root = getCapoResourceTreeView().getRootResourceDescriptor();
        if (root != null && root.getResourceURI().getPath().replaceAll("/+", "/").replaceAll("(.)/$", "$1").equals("/" + path.replaceAll("^/+|/+$", "")))
        {
            getCapoResourceTreeView().clearSelection();
            getResourceEditor().setModel(root);
            return;
        }
        eu.webtoolkit.jwt.WAbstractItemModel model = getCapoResourceTreeView().getModel();
        WModelIndex node = null;
        StringBuilder sofar = new StringBuilder();
        String[] names = path.replaceAll("^/+|/+$", "").split("/+");
        for (int depth = 0; depth < names.length; depth++)
        {
            sofar.append("/").append(names[depth]);
            node = childAt(model, node, sofar.toString());
            if (node == null)
            {
                pendingPath = "/" + String.join("/", names);
                return;
            }
            if (depth < names.length - 1)
            {
                getCapoResourceTreeView().expand(node);
            }
        }
        //the node alone: picking it beside what was selected would show them as a group
        getCapoResourceTreeView().clearSelection();
        getCapoResourceTreeView().select(node);
        getCapoResourceTreeView().scrollTo(node);
        selectedItemChanged();
    }

    /** the child of parent (null: the top) whose repository path is this one, or null */
    private WModelIndex childAt(eu.webtoolkit.jwt.WAbstractItemModel model, WModelIndex parent, String path)
    {
        for (int row = 0; row < model.getRowCount(parent); row++)
        {
            WModelIndex index = model.getIndex(row, 0, parent);
            if (index != null && index.getInternalPointer() instanceof ResourceDescriptor)
            {
                String childPath = ((ResourceDescriptor) index.getInternalPointer()).getResourceURI().getPath().replaceAll("/+", "/").replaceAll("(.)/$", "$1");
                if (childPath.equals(path))
                {
                    return index;
                }
            }
        }
        return null;
    }

    /**
     * Set the kind of resource that we're dealing with, this is mostly used to figure out what kind od scheme to use when making paths.
     * The default is JcrResourceType 
     * @param resourceType
     */
    public void setResourceType(ResourceType resourceType)
    {
        this.resourceType = resourceType;
    }
    
    public ResourceType getResourceType()
    {
        return resourceType;
    }
    
    /**
     * 
     * @return Resource scheme plus a ':'
     */
    private String getResourceTypeScheme()
    {
        return getResourceType().getName()+":";
    }
    
    /**
    * Process request for tree root/internal path changes from tree
    * @param modelIndex
    * @param mouseEvent
    */
   private void processTreeDoubleClick(WModelIndex modelIndex, WMouseEvent mouseEvent)
   {
       //update the internal path with the our resource URI. by allowing this to emit processInternalPathChange() also get called
       WApplication.getInstance().setInternalPath(((ResourceDescriptor)modelIndex.getInternalPointer()).getResourceURI().getPath(), true);
   }
   
   /**
    * sends selection changes in the tree to the resource editor
    */
   private void selectedItemChanged()
   {
       SortedSet<WModelIndex> selectedIndexes = getCapoResourceTreeView().getSelectedIndexes();
       if(selectedIndexes.size() == 0)
       {
           return;
       }
       else if (selectedIndexes.size() == 1)
       {
           WModelIndex modelIndex = selectedIndexes.first();
           final Object selectedItem =  modelIndex.getInternalPointer();           
           getResourceEditor().setModel((ResourceDescriptor) selectedItem); //TODO add some sort of event/Signal listener to process this so that we don't have to know so much about models and events           
           //the address says where this is, so a reload (or a new session, the server restarted) comes back to it
           if (selectedItem instanceof ResourceDescriptor)
           {
               WApplication.getInstance().setInternalPath(((ResourceDescriptor) selectedItem).getResourceURI().getPath().replaceAll("/+", "/"), false);
           }
       }
       else
       {
           //several: the clients among them (and the clients of any tags) together
           java.util.List<ResourceDescriptor> selected = new java.util.ArrayList<ResourceDescriptor>();
           for (WModelIndex modelIndex : selectedIndexes)
           {
               if (modelIndex.getInternalPointer() instanceof ResourceDescriptor)
               {
                   selected.add((ResourceDescriptor) modelIndex.getInternalPointer());
               }
           }
           getResourceEditor().showGroup(selected);
       }
       refresh();
   }
   
   private WPushButton getSaveButton()
   {
       if(saveButton == null)
       {
           saveButton = new WPushButton("Save");
           saveButton.clicked().addListener(this, this::saveSession);
       }
       return saveButton;
   }
   
   /**
    * saves current jcrSession, TODO this should really work with the current users workspace or something.
    */
   private void saveSession()
   {
       try
       {
           ((CapoWebApplication) CapoWebApplication.getInstance()).getJcrSession().save();
       } catch (Exception e)
       {
    	   CapoWebApplication.exception(Level.SEVERE, "Error saving JCR session", e);
       }
   }
   
   private WPushButton getResetButton()
   {
       
       if(resetButton == null)
       {
           resetButton = new WPushButton("Reset");
           resetButton.setLink(new WLink(LinkType.InternalPath, "/"));
           resetButton.clicked().addListener(this, this::reset);           
       }
       return resetButton;
   }
   
   /**
    * Resets session and tree view to root
    */
   private void reset()
   {
       try
       {
           //refresh the jcr session, wiping all unsaved changes
           ((CapoWebApplication) CapoWebApplication.getInstance()).getJcrSession().refresh(false);
           //reload the tree view
           ((ResourceDescriptorItemModel) capoResourceTreeView.getModel()).reload();
           capoResourceTreeView.setModel(new ResourceDescriptorItemModel(CapoApplication.getDataManager().getResourceDescriptor(null, getResourceTypeScheme()+"/"),DomUse.NAVIGATION));
       } catch (Exception e)
       {
    	   CapoWebApplication.exception(Level.SEVERE, "Error resetting", e);
       }
   }

   public void setRootResourceDescriptor(ResourceDescriptor resourceDescriptor)
   {
       setResourceType(resourceDescriptor.getResourceType());
       getCapoResourceTreeView().setRootResourceDescriptor(resourceDescriptor);

   }
 
   
   /**
    * Deal with any internal path changes in the system. Make sure that the proper components and resources are loaded and views are show etc
    */
   private void processInternalPathChange()
   {
       System.out.println(WApplication.getInstance().getInternalPath());
       //skip and changes that happen when we're not visible
       if(isVisible() == false)
       {
    	   return;
       }
       try
       {
           //TODO make this deal with resource that are not only of type repo: 
           ResourceDescriptor resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null, getResourceTypeScheme()+WApplication.getInstance().getInternalPath());
           ResourceURI originalURI = resourceDescriptor.getResourceURI();
           //we don't ever want to set the root to anything that isn't a container. So if it isn't use its parent who should be
           if(resourceDescriptor.getResourceMetaData(null).isContainer() == false)
           {
               if(resourceDescriptor.getParentResourceDescriptor() != null)
               {
                   resourceDescriptor = resourceDescriptor.getParentResourceDescriptor();
               }
               else
               {
                   String parentURI = resourceDescriptor.getResourceURI().getResourceURIString().replaceAll("/"+resourceDescriptor.getLocalName(), "");
                   if(parentURI.equals(getResourceTypeScheme())) //make sure we have a root for the repo
                   {
                       parentURI = getResourceTypeScheme()+"/";
                   }
                   
                   resourceDescriptor = CapoApplication.getDataManager().getResourceDescriptor(null,parentURI);
                   WApplication.getInstance().setInternalPath(resourceDescriptor.getResourceURI().getPath());
               }
           }
           setRootResourceDescriptor(resourceDescriptor);
           if(originalURI != null)
           {
        	   WModelIndex currentIndex = getCapoResourceTreeView().getModel().getIndex(0, 0);
        	   if(currentIndex != null) //not sure why this can be null, it isn't very often
        	   {
        		   List<WModelIndex> indexes = getCapoResourceTreeView().getModel().match(currentIndex, ResourceDescriptorItemModel.ResourceURI_ROLE, originalURI.toString(), 1, MatchOptions.defaultMatchOptions);
        		   if(indexes.size() > 0)
        		   {
        			   getCapoResourceTreeView().select(indexes.get(0));
        		   }
        	   }
           }
           getCapoResourceTreeView().selectionChanged();
           //a folder's address (Back to a client, say): it's the root now, not a node, so the editor is given it directly
           if (originalURI != null && originalURI.equals(resourceDescriptor.getResourceURI()))
           {
               getResourceEditor().setModel(resourceDescriptor);
           }
           refresh();
       }
       catch (Exception e)
       {                         
    	   CapoWebApplication.exception(Level.SEVERE, "Error processing internal path change", e);
       }
   
   }
   
}
