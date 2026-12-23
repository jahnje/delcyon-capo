package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.webapp.servlets.CapoWebApplication;

/**
 * A client as people know it: its hostname (gateway.gal), not its id (capo.client.10), which means nothing to them.
 * With User > Show client ids on - or when two clients share a hostname - "gateway.gal (capo.client.10)". A client
 * that hasn't said its hostname: its id.
 */
public interface ClientNames
{
    default String nameOf(String clientID)
    {
        if (clientID == null || clientID.isEmpty())
        {
            return "";
        }
        String hostname = "";
        boolean shared = false;
        if (CapoApplication.getApplication() instanceof CapoServer server)
        {
            hostname = server.getReleaseService().getHostname(clientID);
            shared = server.getReleaseService().sharesHostname(clientID);
        }
        if (hostname == null || hostname.isEmpty() || hostname.equals(clientID))
        {
            return clientID;
        }
        //two clients on one machine: the id tells them apart
        return shared || showsClientIds() ? hostname + " (" + clientID + ")" : hostname;
    }

    /** whether this session asked to see client ids beside hostnames */
    default boolean showsClientIds()
    {
        return eu.webtoolkit.jwt.WApplication.getInstance() instanceof CapoWebApplication application && application.isShowingClientIds();
    }

    /** text that names clients by id - "for capo.client.9", "client-capo.client.10" - with their names instead */
    default String named(String text)
    {
        if (text == null || showsClientIds())
        {
            return text;
        }
        java.util.regex.Matcher id = CLIENT_ID.matcher(text);
        StringBuilder named = new StringBuilder();
        while (id.find())
        {
            id.appendReplacement(named, java.util.regex.Matcher.quoteReplacement(nameOf(id.group())));
        }
        id.appendTail(named);
        return named.toString();
    }

    /** a client's id (capo.client.10), wherever it's said */
    java.util.regex.Pattern CLIENT_ID = java.util.regex.Pattern.compile("\\bcapo\\.client\\.\\d+\\b");
}
