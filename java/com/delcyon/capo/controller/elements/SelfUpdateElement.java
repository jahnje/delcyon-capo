package com.delcyon.capo.controller.elements;

import java.util.Map;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.ClientReleases;
import com.delcyon.capo.controller.AbstractControl;
import com.delcyon.capo.controller.ControlElementProvider;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.ReleaseService.Resolution;

/**
 * Keeps a client on the release it should run (ReleaseService.resolve: its pin, its tags' release, or the default).
 * When that isn't the release the client says it's running, the release's jars are synced into the client's
 * releases/&lt;version&gt;/lib and the client is told to switch to it (client:activateRelease), which checks every MD5
 * against the manifest, switches and restarts. What happened is recorded in clients/&lt;client&gt;/update.xml.
 * The update script is just: <pre>&lt;server:selfUpdate/&gt;</pre>
 */
@ControlElementProvider(name="selfUpdate")
public class SelfUpdateElement extends AbstractControl
{
    private enum Attributes
    {
        name
    }

    private static final String[] supportedNamespaces = {CapoApplication.SERVER_NAMESPACE_URI};

    @Override
    public Attributes[] getAttributes()
    {
        return Attributes.values();
    }

    @Override
    public Attributes[] getRequiredAttributes()
    {
        return new Attributes[]{};
    }

    @Override
    public String[] getSupportedNamespaces()
    {
        return supportedNamespaces;
    }

    @Override
    public Object processServerSideElement() throws Exception
    {
        String clientID = getParentGroup().getVarValue("clientID");
        if (clientID == null || clientID.isEmpty())
        {
            return null; //not logged in yet (a first connection); the next check-in updates it
        }
        ReleaseService releaseService = ((CapoServer) CapoApplication.getApplication()).getReleaseService();
        String running = valueOf("client.release");
        String capoVersion = valueOf("client.capoVersion");
        Resolution resolution = releaseService.resolve(clientID);
        if (resolution.release == null)
        {
            releaseService.recordUpdate(clientID, running, capoVersion, resolution, resolution.conflict ? "not updated: " + resolution.reason : "no release assigned");
            return null;
        }
        if (resolution.release.equals(running))
        {
            releaseService.recordUpdate(clientID, running, capoVersion, resolution, "up to date");
            return null;
        }
        if (resolution.release.equals(valueOf("client.failedRelease")))
        {
            releaseService.recordUpdate(clientID, running, capoVersion, resolution, "not updated: release " + resolution.release + " stopped on this client before it checked in, and was rolled back");
            return null;
        }
        try
        {
            Map<String, String> files = releaseService.getFiles(resolution.release);
            send(resolution.release);
            String result = activate(resolution.release, files);
            releaseService.recordUpdate(clientID, running, capoVersion, resolution, result);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't update " + clientID + " to release " + resolution.release, exception);
            releaseService.recordUpdate(clientID, running, capoVersion, resolution, "failed: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage()));
        }
        return null;
    }

    private String valueOf(String variable) throws Exception
    {
        String value = getParentGroup().getVarValue(variable);
        return value == null ? "" : value;
    }

    /** the release's jars into the client's releases/&lt;version&gt;/lib, through the same sync every script uses */
    private void send(String release) throws Exception
    {
        Element syncElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.SERVER_NAMESPACE_URI, "server:sync");
        syncElement.setAttribute("src", ReleaseService.RELEASES + "/" + release + "/lib");
        syncElement.setAttribute("dest", "remote:file:" + ClientReleases.RELEASES_DIRECTORY + "/" + release + "/" + ClientReleases.LIB_DIRECTORY);
        syncElement.setAttribute("recursive", "true");
        syncElement.setAttribute("prune", "true");
        getControlElementDeclaration().appendChild(syncElement);
        SyncElement sync = new SyncElement();
        sync.init(syncElement, this, getParentGroup(), getControllerClientRequestProcessor());
        sync.processServerSideElement();
    }

    /** has the client check the release against its manifest and switch to it; the client's answer, as a result */
    private String activate(String release, Map<String, String> files) throws Exception
    {
        Element activateElement = getControlElementDeclaration().getOwnerDocument().createElementNS(CapoApplication.CLIENT_NAMESPACE_URI, "client:activateRelease");
        activateElement.setAttribute("version", release);
        for (Map.Entry<String, String> file : files.entrySet())
        {
            Element fileElement = activateElement.getOwnerDocument().createElement("file");
            fileElement.setAttribute("name", file.getKey());
            fileElement.setAttribute("md5", file.getValue());
            activateElement.appendChild(fileElement);
        }
        Element answer = getControllerClientRequestProcessor().sendServerSideClientElement(activateElement);
        if (answer != null && "activateRelease".equals(answer.getLocalName()) == false)
        {
            answer = (Element) answer.getElementsByTagNameNS(CapoApplication.CLIENT_NAMESPACE_URI, "activateRelease").item(0);
        }
        if (answer == null)
        {
            return "failed: the client didn't answer";
        }
        if (answer.hasAttribute("refused"))
        {
            return "refused: " + answer.getAttribute("refused");
        }
        if (answer.hasAttribute("error"))
        {
            return "failed: " + answer.getAttribute("error");
        }
        return "sent " + release + "; the client switched and is restarting";
    }
}
