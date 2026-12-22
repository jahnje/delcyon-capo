package com.delcyon.capo.security;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;

/**
 * For the services that act for someone: checks whoever's acting (see SecurityService.getActor) may. Outside a server
 * (a test) there's no one to check.
 */
public interface Secured
{
    /** users and roles, on a server; null in a test */
    default SecurityService security()
    {
        try
        {
            return CapoApplication.getApplication() instanceof CapoServer server ? server.getSecurityService() : null;
        }
        catch (Exception exception)
        {
            throw new IllegalStateException("Couldn't read the users and roles", exception);
        }
    }

    /** refused unless whoever's acting may do this on the server (clientID; null for a system permission) */
    default void require(Permission permission, String clientID)
    {
        SecurityService security = security();
        if (security != null)
        {
            security.require(permission, clientID);
        }
    }

    default void requireTask(String taskName, boolean readOnly, String clientID)
    {
        SecurityService security = security();
        if (security != null)
        {
            security.requireTask(taskName, readOnly, clientID);
        }
    }

    default void requireAdmin(String what)
    {
        SecurityService security = security();
        if (security != null)
        {
            security.requireAdmin(what);
        }
    }

    /** work for another thread (a pool's), done as whoever's acting here now */
    default Runnable carry(Runnable runnable)
    {
        SecurityService security = security();
        return security == null ? runnable : security.carry(runnable);
    }

    default <T> java.util.concurrent.Callable<T> carry(java.util.concurrent.Callable<T> callable)
    {
        SecurityService security = security();
        return security == null ? callable : security.carry(callable);
    }

    /** the work, as the server itself: what's left of something already checked */
    default <T> T asServer(java.util.concurrent.Callable<T> work) throws Exception
    {
        SecurityService security = security();
        return security == null ? work.call() : security.as(null, work);
    }
}
