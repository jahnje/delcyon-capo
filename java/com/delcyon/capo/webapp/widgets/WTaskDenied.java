package com.delcyon.capo.webapp.widgets;

import java.util.function.Consumer;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WText;

/**
 * A task a client's policy denied, wherever that shows (its Run tab, a task baseline, the Workbench): what the
 * client said, in red, as a link to that client's policy - fetched from it, opened to edit, and sent back when saved.
 */
public class WTaskDenied extends WText implements ClientNames
{
    private static final String FAIL = "#dc3c3d";

    /**
     * @param denial what the client said
     * @param say where a failure to fetch the policy is told (HTML)
     * @param openPath opens a repository path in the tree
     */
    public WTaskDenied(String clientID, String denial, Consumer<String> say, Consumer<String> openPath)
    {
        super("", TextFormat.UnsafeXHTML);
        setText(escape(denial));
        setInline(false);
        setAttributeValue("style", "color: " + FAIL + "; text-decoration: underline; cursor: pointer;");
        setToolTip("Open " + nameOf(clientID) + "'s policy to edit; saving it sends it to " + nameOf(clientID));
        clicked().addListener(this, () -> {
            try
            {
                String uri = ((CapoServer) CapoApplication.getApplication()).getTaskService().fetchPolicy(clientID);
                if (openPath != null)
                {
                    openPath.accept(uri.replaceFirst("^repo:", ""));
                }
            }
            catch (Exception exception)
            {
                say.accept(escape("Couldn't fetch " + nameOf(clientID) + "'s policy: " + exception.getMessage()));
            }
        });
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
