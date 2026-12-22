package com.delcyon.capo.security;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Before;
import org.junit.Test;

import com.delcyon.capo.security.SecurityService.Role;

public class SecurityServiceTest
{
    private File directory;
    private File file;
    private File passwordFile;
    private final Map<String, List<String>> tags = Map.of("capo.client.3", List.of("el9"), "capo.client.4", List.of("el10"), "capo.client.6", List.of("el10", "postgresql"));

    @Before
    public void setUp() throws Exception
    {
        directory = Files.createTempDirectory("security").toFile();
        file = new File(directory, "security.xml");
        passwordFile = new File(directory, "admin-password.txt");
    }

    private SecurityService service() throws Exception
    {
        return new SecurityService(file, clientID -> tags.getOrDefault(clientID, List.of()));
    }

    @Test
    public void firstStartMakesTheAdminAndTheRoles() throws Exception
    {
        SecurityService security = service();
        assertNotNull(security.start(null, passwordFile));
        String password = Files.readString(passwordFile.toPath()).trim();
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(passwordFile.toPath())));
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())));
        assertFalse("the password itself isn't kept", Files.readString(file.toPath()).contains(password));
        assertNotNull(security.login("admin", password, "test"));
        assertTrue(security.isAdmin("admin"));
        assertEquals(List.of("admin", "viewer", "operator", "configuration manager", "security officer"), security.listRoles().stream().map(role -> role.name).toList());
        //every role but admin starts with no servers
        assertTrue(security.listRoles().stream().filter(role -> role.isAdmin() == false).noneMatch(Role::hasServers));

        //read again, a second start does nothing; a role removed stays removed
        security.removeRole("viewer");
        SecurityService again = service();
        assertNull(again.start(null, passwordFile));
        assertNull(again.getRole("viewer"));
        assertNotNull(again.login("admin", password, "test"));
    }

    @Test
    public void aGivenAdminPassword() throws Exception
    {
        try
        {
            service().start("short", passwordFile);
            fail("a short password is refused");
        }
        catch (IllegalArgumentException expected)
        {
        }
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        assertFalse(passwordFile.exists());
        assertNotNull(security.login("admin", "a long enough password", "test"));
        assertNull(security.login("admin", "wrong", "test"));
        assertNull(security.login("nobody", "a long enough password", "test"));
    }

    @Test
    public void tooManyWrongPasswordsWaits() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        for (int attempt = 0; attempt < 5; attempt++)
        {
            assertNull(security.login("admin", "wrong", "test"));
        }
        try
        {
            security.login("admin", "a long enough password", "test");
            fail("locked for a while");
        }
        catch (SecurityException expected)
        {
        }
    }

    @Test
    public void keptLoggedInUntilLoggedOutOrThePasswordChanges() throws Exception
    {
        SecurityService security = service();
        security.start(null, passwordFile);
        String token = security.remember("admin", "test");
        assertFalse(Files.readString(file.toPath()).contains(token));
        //after a restart too
        assertEquals("admin", service().remembered(token, "test").name);
        security = service();
        security.forget(token);
        assertNull(security.remembered(token, "test"));

        String other = security.remember("admin", "test");
        security.setPassword("admin", "another long password", passwordFile);
        assertNull(security.remembered(other, "test"));
        assertFalse("the first password's file goes when it's changed", passwordFile.exists());
        assertNull(security.remembered("made up", "test"));
    }

    @Test
    public void rolesAddUpWhereTheyApply() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        Role el10Operators = new Role();
        el10Operators.name = "el10 operators";
        el10Operators.permissions.add(Permission.VIEW);
        el10Operators.permissions.add(Permission.RUN_READ_ONLY_TASKS);
        el10Operators.tags.add("el10");
        security.saveRole(null, el10Operators);
        Role restarter = new Role();
        restarter.name = "restarts sshd on build.gal";
        restarter.tasks.add("restart-sshd");
        restarter.clients.add("capo.client.3");
        security.saveRole(null, restarter);
        security.addUser("pat", "Pat", "pats password!", Set.of("el10 operators", "restarts sshd on build.gal"));

        assertTrue(security.may("pat", Permission.VIEW, "capo.client.4"));
        assertTrue(security.may("pat", Permission.VIEW, "capo.client.6"));
        assertFalse("not tagged el10", security.may("pat", Permission.VIEW, "capo.client.3"));
        assertFalse(security.may("pat", Permission.MANAGE_PACKAGES, "capo.client.4"));
        assertFalse(security.may("pat", Permission.EDIT_LIBRARY, null));
        assertTrue(security.mayRunTask("pat", "aide-check", true, "capo.client.4"));
        assertFalse(security.mayRunTask("pat", "aide-init", false, "capo.client.4"));
        //one task, on one server, from the other role
        assertTrue(security.mayRunTask("pat", "restart-sshd", false, "capo.client.3"));
        assertFalse(security.mayRunTask("pat", "restart-sshd", false, "capo.client.6"));
        assertFalse(security.mayRunTask("pat", "aide-check", true, "capo.client.3"));

        //a role with no servers does nothing on any server, but its system permissions count
        Role library = new Role();
        library.name = "librarian";
        library.permissions.add(Permission.EDIT_LIBRARY);
        library.permissions.add(Permission.APPROVE_INTEGRITY);
        security.saveRole(null, library);
        security.setRoles("pat", Set.of("el10 operators", "librarian"));
        assertTrue(security.may("pat", Permission.EDIT_LIBRARY, null));
        assertFalse(security.may("pat", Permission.APPROVE_INTEGRITY, "capo.client.4"));
        assertFalse(security.mayAnywhere("pat", Permission.APPROVE_INTEGRITY));
        assertFalse(security.mayRunTask("pat", "restart-sshd", false, "capo.client.3"));

        //the admin may do everything, everywhere
        assertTrue(security.may("admin", Permission.MANAGE_PACKAGES, "capo.client.99"));
        assertTrue(security.mayRunTask("admin", "anything", false, "capo.client.99"));

        //disabled: nothing, and no login
        security.setDisabled("pat", true);
        assertFalse(security.may("pat", Permission.VIEW, "capo.client.4"));
        assertNull(security.login("pat", "pats password!", "test"));
    }

    @Test
    public void renamingARoleKeepsItsUsers() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        security.addUser("pat", "", "pats password!", Set.of("viewer"));
        Role viewer = security.getRole("viewer");
        Role renamed = new Role();
        renamed.name = "watcher";
        renamed.permissions.addAll(viewer.permissions);
        renamed.allServers = true;
        security.saveRole("viewer", renamed);
        assertEquals(Set.of("watcher"), service().getUser("pat").roles);
        assertTrue(service().may("pat", Permission.VIEW, "capo.client.3"));
        try
        {
            Role admin = new Role();
            admin.name = "admin";
            security.saveRole("admin", admin);
            fail("the admin role isn't changed");
        }
        catch (IllegalArgumentException expected)
        {
        }
    }

    @Test
    public void theLastAdminStays() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        for (Runnable attempt : new Runnable[] { () -> call(() -> security.removeUser("admin")), () -> call(() -> security.setDisabled("admin", true)), () -> call(() -> security.setRoles("admin", Set.of("viewer"))) })
        {
            try
            {
                attempt.run();
                fail("the last admin stays an admin");
            }
            catch (IllegalArgumentException expected)
            {
            }
        }
        security.addUser("second", "", "another admin password", Set.of("admin"));
        security.setRoles("admin", Set.of("viewer"));
        assertFalse(security.isAdmin("admin"));
        try
        {
            security.addUser("x", "", "short", Set.of());
            fail("a short password is refused");
        }
        catch (IllegalArgumentException expected)
        {
        }
    }

    @Test
    public void whoeverIsActingIsChecked() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        Role el10 = new Role();
        el10.name = "el10 viewers";
        el10.permissions.add(Permission.VIEW);
        el10.tasks.add("aide-check");
        el10.tags.add("el10");
        security.saveRole(null, el10);
        security.addUser("pat", "", "pats password!", Set.of("el10 viewers"));
        security.setNameOf(clientID -> "host-" + clientID);

        //no one acting: the server itself, which may do anything
        security.require(Permission.MANAGE_PACKAGES, "capo.client.3");
        //a page no one's logged in on: nothing
        String[] page = { "" };
        security.setPageUser(() -> page[0]);
        refused(() -> security.require(Permission.VIEW, "capo.client.4"));
        page[0] = "pat";
        security.require(Permission.VIEW, "capo.client.4");
        security.requireTask("aide-check", false, "capo.client.6");
        String message = refused(() -> security.require(Permission.MANAGE_PACKAGES, "capo.client.4"));
        assertEquals("pat isn't allowed to manage packages on host-capo.client.4", message);
        refused(() -> security.require(Permission.VIEW, "capo.client.3"));
        refused(() -> security.requireTask("aide-init", false, "capo.client.4"));
        refused(() -> security.requireAdmin("change tags"));

        //carried to another thread (which has no page): still pat
        String[] seen = new String[2];
        Thread thread = new Thread(security.carry(() -> {
            seen[0] = security.getActor();
            seen[1] = security.actorMay(Permission.MANAGE_PACKAGES, "capo.client.4") + "";
        }));
        page[0] = null;
        thread.start();
        thread.join();
        assertEquals("pat", seen[0]);
        assertEquals("false", seen[1]);
        page[0] = "pat";
        //as the server itself (part of something already checked), then pat again
        security.as(null, () -> {
            security.require(Permission.MANAGE_CONFIGURATION, "capo.client.4");
            return null;
        });
        refused(() -> security.require(Permission.MANAGE_CONFIGURATION, "capo.client.4"));
        //as someone else, then back
        security.addUser("admin2", "", "another admin password", Set.of("admin"));
        security.as("admin2", () -> {
            security.require(Permission.MANAGE_PACKAGES, "capo.client.3");
            return null;
        });
        assertEquals("pat", security.getActor());
    }

    private String refused(Call call)
    {
        try
        {
            call.run();
        }
        catch (SecurityException expected)
        {
            return expected.getMessage();
        }
        catch (Exception exception)
        {
            throw new RuntimeException(exception);
        }
        fail("should have been refused");
        return null;
    }

    private interface Call
    {
        void run() throws Exception;
    }

    private void call(Call call)
    {
        try
        {
            call.run();
        }
        catch (IllegalArgumentException refused)
        {
            throw refused;
        }
        catch (Exception exception)
        {
            throw new RuntimeException(exception);
        }
    }
}
