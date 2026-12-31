package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.WComboBox;

/** a pick of a task from the library to run after a file's written ("nothing after" first), as its name */
public class WAfterTask extends WComboBox
{
    public static final String NOTHING = "nothing after";
    private final List<String> names = new ArrayList<String>();

    public WAfterTask(String chosen)
    {
        addItem(NOTHING);
        names.add("");
        try
        {
            CapoServer server = (CapoServer) CapoApplication.getApplication();
            for (String name : server.getTaskService().listTasks())
            {
                com.delcyon.capo.tasks.TaskService.Task task = server.getTaskService().getTask(name);
                names.add(name);
                addItem(name + (task.title.isEmpty() || task.title.equals(name) ? "" : " - " + task.title));
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't list the tasks", exception);
        }
        //one the library doesn't have (any more): still shown, so it isn't lost unseen
        if (chosen != null && chosen.isEmpty() == false && names.contains(chosen) == false)
        {
            //a task with values given it (restart-service SERVICE=sshd): set through the API, kept as it is
            boolean known = names.contains(chosen.trim().split("\\s+")[0]);
            names.add(chosen);
            addItem(chosen + (known ? "" : " (not in the task library)"));
        }
        setTask(chosen);
        setToolTip("A task from the task library run on the client after the file's written there (newaliases after /etc/aliases); the client's task policy has to allow it");
    }

    /** the task picked; "" for nothing */
    public String getTask()
    {
        int index = getCurrentIndex();
        return index <= 0 || index >= names.size() ? "" : names.get(index);
    }

    public void setTask(String name)
    {
        setCurrentIndex(Math.max(0, names.indexOf(name == null ? "" : name)));
    }
}
