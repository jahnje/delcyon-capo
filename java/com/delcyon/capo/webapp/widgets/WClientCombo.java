package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;

import eu.webtoolkit.jwt.WComboBox;

/** a choice of clients shown by hostname (User > Show client ids adds the id) that gives back the chosen client's id */
public class WClientCombo extends WComboBox implements ClientNames
{
    private final List<String> ids = new ArrayList<String>();

    /** the clients to choose from, keeping the one chosen if it's still there */
    public void setClients(List<String> clientIDs)
    {
        String current = getClientID();
        clear();
        ids.clear();
        for (String clientID : clientIDs)
        {
            ids.add(clientID);
            addItem(nameOf(clientID));
        }
        if (current != null)
        {
            setClientID(current);
        }
    }

    /** one more client, with a note after its name (" (not connected)") */
    public void addClient(String clientID, String note)
    {
        ids.add(clientID);
        addItem(nameOf(clientID) + note);
    }

    /** the chosen client's id, or null */
    public String getClientID()
    {
        int index = getCurrentIndex();
        return index < 0 || index >= ids.size() ? null : ids.get(index);
    }

    public void setClientID(String clientID)
    {
        int index = ids.indexOf(clientID);
        if (index >= 0)
        {
            setCurrentIndex(index);
        }
    }

    public List<String> getClientIDs()
    {
        return new ArrayList<String>(ids);
    }
}
