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
        el10Operators.grant(Permission.VIEW);
        el10Operators.grants.add(Permission.TASKS + "/read-only");
        el10Operators.tags.add("el10");
        security.saveRole(null, el10Operators);
        Role restarter = new Role();
        restarter.name = "restarts sshd on build.gal";
        restarter.grantTask("restart-sshd", false);
        restarter.clients.add("capo.client.3");
        security.saveRole(null, restarter);
        security.addUser("pat", "Pat", "pats password!", Set.of("el10 operators", "restarts sshd on build.gal"));

        assertTrue(security.may("pat", Permission.VIEW, "capo.client.4"));
        assertTrue(security.may("pat", Permission.VIEW, "capo.client.6"));
        assertFalse("not tagged el10", security.may("pat", Permission.VIEW, "capo.client.3"));
        assertFalse(security.may("pat", Permission.PACKAGES_CHANGE, "capo.client.4"));
        assertFalse(security.may("pat", Permission.LIBRARY_TASKS, null));
        assertTrue(security.mayRunTask("pat", "aide-check", true, "capo.client.4"));
        assertFalse(security.mayRunTask("pat", "aide-init", false, "capo.client.4"));
        //one task, on one server, from the other role
        assertTrue(security.mayRunTask("pat", "restart-sshd", false, "capo.client.3"));
        assertFalse(security.mayRunTask("pat", "restart-sshd", false, "capo.client.6"));
        assertFalse(security.mayRunTask("pat", "aide-check", true, "capo.client.3"));

        //a role with no servers does nothing on any server, but its system permissions count
        Role library = new Role();
        library.name = "librarian";
        library.grants.add("library");
        library.grants.add("servers/integrity");
        security.saveRole(null, library);
        security.setRoles("pat", Set.of("el10 operators", "librarian"));
        assertTrue(security.may("pat", Permission.LIBRARY_TASKS, null));
        assertFalse(security.may("pat", Permission.INTEGRITY_APPROVE, "capo.client.4"));
        assertFalse(security.mayAnywhere("pat", Permission.INTEGRITY_APPROVE));
        assertFalse(security.mayRunTask("pat", "restart-sshd", false, "capo.client.3"));

        //the admin may do everything, everywhere
        assertTrue(security.may("admin", Permission.PACKAGES_CHANGE, "capo.client.99"));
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
        renamed.grants.addAll(viewer.grants);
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
        el10.grant(Permission.VIEW);
        el10.grantTask("aide-check", true);
        el10.tags.add("el10");
        security.saveRole(null, el10);
        security.addUser("pat", "", "pats password!", Set.of("el10 viewers"));
        security.setNameOf(clientID -> "host-" + clientID);

        //no one acting: the server itself, which may do anything
        security.require(Permission.PACKAGES_CHANGE, "capo.client.3");
        //a page no one's logged in on: nothing
        String[] page = { "" };
        security.setPageUser(() -> page[0]);
        refused(() -> security.require(Permission.VIEW, "capo.client.4"));
        page[0] = "pat";
        security.require(Permission.VIEW, "capo.client.4");
        security.requireTask("aide-check", false, "capo.client.6");
        String message = refused(() -> security.require(Permission.PACKAGES_CHANGE, "capo.client.4"));
        assertEquals("pat isn't allowed to change packages on host-capo.client.4", message);
        refused(() -> security.require(Permission.VIEW, "capo.client.3"));
        refused(() -> security.requireTask("aide-init", false, "capo.client.4"));
        refused(() -> security.requireAdmin("change tags"));

        //carried to another thread (which has no page): still pat
        String[] seen = new String[2];
        Thread thread = new Thread(security.carry(() -> {
            seen[0] = security.getActor();
            seen[1] = security.actorMay(Permission.PACKAGES_CHANGE, "capo.client.4") + "";
        }));
        page[0] = null;
        thread.start();
        thread.join();
        assertEquals("pat", seen[0]);
        assertEquals("false", seen[1]);
        page[0] = "pat";
        //as the server itself (part of something already checked), then pat again
        security.as(null, () -> {
            security.require(Permission.CONFIGURATION_PUSH, "capo.client.4");
            return null;
        });
        refused(() -> security.require(Permission.CONFIGURATION_PUSH, "capo.client.4"));
        //as someone else, then back
        security.addUser("admin2", "", "another admin password", Set.of("admin"));
        security.as("admin2", () -> {
            security.require(Permission.PACKAGES_CHANGE, "capo.client.3");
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

    @Test
    public void aBranchIsEverythingUnderIt() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        Role role = new Role();
        role.name = "patcher";
        role.grants.add("servers/packages");
        role.grants.add(Permission.TASKS + "/functional");
        role.grantTask("aide-check", true);
        role.allServers = true;
        security.saveRole(null, role);
        security.addUser("pat", "", "pats password!", Set.of("patcher"));
        assertTrue(security.may("pat", Permission.PACKAGES_CHANGE, "capo.client.3"));
        assertTrue(security.may("pat", Permission.PACKAGES_REBOOT, "capo.client.3"));
        assertFalse("a sibling branch", security.may("pat", Permission.INTEGRITY_APPROVE, "capo.client.3"));
        assertFalse("servers/packages isn't servers/packages-something", security.may("pat", Permission.VIEW, "capo.client.3"));
        //every functional task, one made tomorrow too; of the read-only ones, only the one named
        assertTrue(security.mayRunTask("pat", "a-task-made-tomorrow", false, "capo.client.3"));
        assertTrue(security.mayRunTask("pat", "aide-check", true, "capo.client.3"));
        assertFalse(security.mayRunTask("pat", "processes", true, "capo.client.3"));
        //the tree has the tasks under their kinds, and the permissions where their paths say
        PermissionTree tree = new PermissionTree(Map.of("aide-check", true, "aide-init", false));
        assertEquals(List.of("servers", "library", "releases"), tree.getTop().stream().map(node -> node.path).toList());
        assertNotNull(tree.find(Permission.TASKS + "/read-only/aide-check"));
        assertNotNull(tree.find(Permission.TASKS + "/functional/aide-init"));
        assertEquals("servers/view", tree.find("servers").children.get(0).path);
        for (Permission permission : Permission.values())
        {
            assertNotNull(permission.getPath(), tree.find(permission.getPath()));
        }
    }

    @Test
    public void rolesSavedBeforeTheTreeReadTheSame() throws Exception
    {
        Files.writeString(file.toPath(), "<security><role name='admin'/><role name='old operator' allServers='true'><permission name='view'/><permission name='run-read-only-tasks'/><permission name='manage-packages'/><permission name='edit-library'/><task name='restart-sshd'/></role>"
                + "<user name='admin' password='x'><role name='admin'/></user><user name='pat' password='x'><role name='old operator'/></user></security>");
        SecurityService security = service();
        assertTrue(security.may("pat", Permission.VIEW, "capo.client.3"));
        assertTrue(security.may("pat", Permission.PACKAGES_REBOOT, "capo.client.3"));
        assertTrue(security.may("pat", Permission.LIBRARY_DOCUMENTATION, null));
        assertTrue(security.mayRunTask("pat", "processes", true, "capo.client.3"));
        assertTrue(security.mayRunTask("pat", "restart-sshd", false, "capo.client.3"));
        assertFalse(security.mayRunTask("pat", "aide-init", false, "capo.client.3"));
        assertFalse(security.may("pat", Permission.INTEGRITY_APPROVE, "capo.client.3"));
    }

    @Test
    public void apiUsersUseTokens() throws Exception
    {
        SecurityService security = service();
        security.start("a long enough password", passwordFile);
        security.addApiUser("mcp", "the MCP", Set.of("viewer"));
        assertNull("no password to log in with", security.login("mcp", "", "test"));
        String token = security.createToken("mcp", "on the GPU box");
        assertTrue(token.startsWith(SecurityService.TOKEN_PREFIX));
        assertFalse("only its hash is kept", Files.readString(file.toPath()).contains(token));
        //read again: the token still works, and acts as the user
        SecurityService again = service();
        assertEquals("mcp", again.authenticate(token, "10.0.0.1").name);
        assertNull(again.authenticate(token + "x", "10.0.0.1"));
        assertNull(again.authenticate("capo_nosuchid_secret", "10.0.0.1"));
        assertNull(again.authenticate("not a token", "10.0.0.1"));
        String id = again.getUser("mcp").tokens.get(0).id;
        assertEquals("on the GPU box", again.getUser("mcp").tokens.get(0).label);
        again.revokeToken("mcp", id);
        assertNull(again.authenticate(token, "10.0.0.2"));
        //a person has a password, not tokens; an API user has no password
        security = service();
        security.addUser("pat", "", "pats password!", Set.of("viewer"));
        try
        {
            security.createToken("pat", "");
            fail("tokens are for API users");
        }
        catch (IllegalArgumentException expected)
        {
        }
        try
        {
            security.setPassword("mcp", "a long enough password", null);
            fail("API users have no password");
        }
        catch (IllegalArgumentException expected)
        {
        }
        //a disabled API user's tokens don't work
        String second = security.createToken("mcp", "");
        security.setDisabled("mcp", true);
        assertNull(security.authenticate(second, "10.0.0.3"));
        //an API admin isn't the last admin: someone has to log in to the page as admin
        security.setDisabled("mcp", false);
        security.setRoles("mcp", Set.of("admin"));
        try
        {
            security.setRoles("admin", Set.of("viewer"));
            fail("the last admin who can log in keeps the role");
        }
        catch (IllegalArgumentException expected)
        {
        }
        //too many wrong tokens from one place: refused for a while, even a right one
        String third = security.createToken("mcp", "");
        for (int attempt = 0; attempt < 10; attempt++)
        {
            security.authenticate("capo_wrong_wrong", "10.9.9.9");
        }
        try
        {
            security.authenticate(third, "10.9.9.9");
            fail("locked out for a while");
        }
        catch (SecurityException expected)
        {
        }
        assertEquals("mcp", security.authenticate(third, "10.9.9.8").name);
    }
}
