package com.delcyon.capo.security;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.logging.Level;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;

/**
 * Who may use the server, and what they may do. Users have roles; roles grant branches and leaves of the permission tree
 * (PermissionTree: a branch is all of it, tasks are leaves under their kind),
 * on the servers they name (all of them, servers with one of their tags, or the servers themselves). It all adds up: a
 * user may do what any of their roles lets them, where that role applies. The admin role is everything, everywhere,
 * with nothing to add to it.
 * <p>
 * Kept in one file in the server's config directory (not the repository, which the tree shows), readable only by the
 * server's user. Passwords are kept as PBKDF2 hashes; a "keep me logged in" cookie as a hash of its token.
 */
public class SecurityService
{
    public static final String ADMIN_ROLE = "admin";
    public static final String ADMIN_USER = "admin";
    public static final int MINIMUM_PASSWORD_LENGTH = 10;
    private static final int ITERATIONS = 210000;
    private static final int MAXIMUM_FAILURES = 5;
    private static final long LOCKED_MILLIS = 5 * 60 * 1000;
    private static final int MAXIMUM_TOKEN_FAILURES = 10;

    /** a role: what it lets its users do, and where */
    public static class Role
    {
        public String name = "";
        public String description = "";
        /** the permission tree's paths it grants: a branch (servers/packages) is everything under it */
        public final Set<String> grants = new LinkedHashSet<String>();
        public boolean allServers;
        public final Set<String> tags = new LinkedHashSet<String>();
        public final Set<String> clients = new LinkedHashSet<String>();

        public boolean isAdmin()
        {
            return ADMIN_ROLE.equals(name);
        }

        public void grant(Permission permission)
        {
            grants.add(permission.getPath());
        }

        /** a single task: its leaf under its kind */
        public void grantTask(String taskName, boolean readOnly)
        {
            grants.add(Permission.TASKS + "/" + (readOnly ? "read-only" : "functional") + "/" + taskName);
        }

        /** whether it grants this path: it or a branch above it */
        public boolean grants(String path)
        {
            for (String grant : grants)
            {
                if (path.equals(grant) || path.startsWith(grant + "/"))
                {
                    return true;
                }
            }
            return false;
        }

        /** whether it grants anything that's about a server (so it needs servers to do anything) */
        public boolean grantsOnServers()
        {
            return grants.stream().anyMatch(grant -> grant.equals("servers") || grant.startsWith("servers/"));
        }

        /** whether it names any servers at all */
        public boolean hasServers()
        {
            return allServers || tags.isEmpty() == false || clients.isEmpty() == false;
        }
    }

    /** a remembered login: the hash of the token its cookie holds */
    public static class Remembered
    {
        public String hash = "";
        public long created;
        public long lastUsed;
        public String from = "";
    }

    /** a user: a person, who logs in with a password */
    public static class User
    {
        public String name = "";
        public String fullName = "";
        public String passwordHash = "";
        public boolean disabled;
        public long created;
        public long lastLogin;
        public final Set<String> roles = new LinkedHashSet<String>();
        public final List<Remembered> remembered = new ArrayList<Remembered>();
        /** an API user (for agents and MCPs): no password, it can't log in to the page; it uses its tokens */
        public boolean api;
        public final List<Token> tokens = new ArrayList<Token>();
    }

    /** an API user's token: only its hash is kept; the token itself is shown once, when it's made */
    public static class Token
    {
        /** the token's first part, shown to tell tokens apart: capo_<id>_<secret> */
        public String id = "";
        public String label = "";
        public String hash = "";
        public long created;
        public long lastUsed;
        public String from = "";
    }

    /** what a token starts with */
    public static final String TOKEN_PREFIX = "capo_";

    /** the permissions before the tree, as its paths: roles saved then read the same */
    private static final Map<String, List<String>> OLD_PERMISSIONS = Map.ofEntries(
            Map.entry("view", List.of(Permission.VIEW.getPath())),
            Map.entry("run-read-only-tasks", List.of(Permission.TASKS + "/read-only")),
            Map.entry("run-functional-tasks", List.of(Permission.TASKS + "/functional")),
            Map.entry("approve-integrity", List.of("servers/integrity")),
            Map.entry("manage-packages", List.of("servers/packages")),
            Map.entry("manage-configuration", List.of("servers/configuration")),
            Map.entry("manage-client-policy", List.of(Permission.CLIENT_POLICY.getPath())),
            Map.entry("manage-compliance", List.of("servers/compliance")),
            Map.entry("manage-client-release", List.of(Permission.CLIENT_RELEASE.getPath())),
            Map.entry("edit-library", List.of("library")),
            Map.entry("manage-releases", List.of("releases")));

    private final File file;
    private final Function<String, List<String>> tagsOf;
    /** a server's name for messages, by its client ID */
    private Function<String, String> nameOf = clientID -> clientID;
    /** who's acting on this thread: set for work carried to another thread (a client's connection, a background job) */
    private final ThreadLocal<String> acting = new ThreadLocal<String>();
    /** this thread is the server acting for itself, on work already checked (a task's restore and store) */
    private final ThreadLocal<Boolean> elevated = new ThreadLocal<Boolean>();
    /** the user of the web page this thread is handling, if it is: "" for a page no one's logged in on */
    private java.util.function.Supplier<String> pageUser = () -> null;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Role> roles = new LinkedHashMap<String, Role>();
    private final Map<String, User> users = new TreeMap<String, User>();
    /** the default roles shipped once: one deleted stays deleted */
    private final Set<String> shipped = new LinkedHashSet<String>();
    /** failed logins by name: [count, time of the last] */
    private final Map<String, long[]> failures = new HashMap<String, long[]>();

    /** file: where it's kept; tagsOf: a server's tags, by its client ID */
    public SecurityService(File file, Function<String, List<String>> tagsOf) throws Exception
    {
        this.file = file;
        this.tagsOf = tagsOf;
        load();
    }

    /** how to name a server in a refusal: "build.gal (capo.client.3)" */
    public void setNameOf(Function<String, String> nameOf)
    {
        this.nameOf = nameOf;
    }

    /** the user of the web page the current thread is handling, null for none, "" for a page with no one logged in */
    public void setPageUser(java.util.function.Supplier<String> pageUser)
    {
        this.pageUser = pageUser;
    }

    // ===================================== who's acting =====================================

    /**
     * Who's acting on this thread: a user carried here, or the web page's user. null is the server itself (its own
     * schedule, a client's check-in) - it may do anything. "" is a web page no one's logged in on: nothing.
     */
    public String getActor()
    {
        if (Boolean.TRUE.equals(elevated.get()))
        {
            return null;
        }
        String carried = acting.get();
        return carried != null ? carried : pageUser.get();
    }

    /** the work, done as user (null: as the server itself); the thread's own actor is back afterwards */
    public <T> T as(String user, java.util.concurrent.Callable<T> work) throws Exception
    {
        String before = acting.get();
        Boolean wasElevated = elevated.get();
        if (user == null)
        {
            elevated.set(Boolean.TRUE);
        }
        else
        {
            acting.set(user);
            elevated.remove();
        }
        try
        {
            return work.call();
        }
        finally
        {
            if (before == null)
            {
                acting.remove();
            }
            else
            {
                acting.set(before);
            }
            if (wasElevated == null)
            {
                elevated.remove();
            }
            else
            {
                elevated.set(wasElevated);
            }
        }
    }

    /** a Runnable for another thread that acts as whoever's acting here, now */
    public Runnable carry(Runnable runnable)
    {
        String actor = getActor();
        return () -> {
            try
            {
                as(actor, () -> {
                    runnable.run();
                    return null;
                });
            }
            catch (RuntimeException runtimeException)
            {
                throw runtimeException;
            }
            catch (Exception exception)
            {
                throw new RuntimeException(exception);
            }
        };
    }

    /** runs what's given it in the common pool, as whoever's acting here now (for CompletableFuture's async) */
    public java.util.concurrent.Executor carrying()
    {
        String actor = getActor();
        return runnable -> java.util.concurrent.ForkJoinPool.commonPool().execute(() -> {
            try
            {
                as(actor, () -> {
                    runnable.run();
                    return null;
                });
            }
            catch (RuntimeException runtimeException)
            {
                throw runtimeException;
            }
            catch (Exception exception)
            {
                throw new RuntimeException(exception);
            }
        });
    }

    /** a Callable for another thread that acts as whoever's acting here, now */
    public <T> java.util.concurrent.Callable<T> carry(java.util.concurrent.Callable<T> callable)
    {
        String actor = getActor();
        return () -> as(actor, callable);
    }

    /** refused unless whoever's acting may do this on the server (clientID; null for a system permission) */
    public void require(Permission permission, String clientID)
    {
        String actor = getActor();
        if (actor != null && may(actor, permission, clientID) == false)
        {
            log(Level.WARNING, "Refused: " + refusal(actor) + " " + permission.getDoing(permission.isServerScoped() ? nameOf.apply(clientID) : null));
            throw new SecurityException(refusal(actor) + " " + permission.getDoing(permission.isServerScoped() ? nameOf.apply(clientID) : null));
        }
        //who changed what: every change a person makes passes here (looking doesn't)
        if (actor != null && actor.isEmpty() == false && permission != Permission.VIEW && permission != Permission.TICKETS_VIEW)
        {
            log(Level.INFO, "Allowed: " + actor + " to " + permission.getDoing(permission.isServerScoped() ? nameOf.apply(clientID) : null) + (clientID == null || permission.isServerScoped() == false ? "" : " (" + clientID + ")"));
        }
    }

    /** refused unless whoever's acting may run this task on the server */
    public void requireTask(String taskName, boolean readOnly, String clientID)
    {
        String actor = getActor();
        if (actor != null && mayRunTask(actor, taskName, readOnly, clientID) == false)
        {
            log(Level.WARNING, "Refused: " + refusal(actor) + " run " + taskName + " on " + nameOf.apply(clientID));
            throw new SecurityException(refusal(actor) + " run " + taskName + " on " + nameOf.apply(clientID));
        }
        if (actor != null && actor.isEmpty() == false)
        {
            log(Level.INFO, "Allowed: " + actor + " to run " + taskName + " on " + nameOf.apply(clientID) + " (" + clientID + ")");
        }
    }

    /** refused unless whoever's acting is an admin */
    public void requireAdmin(String what)
    {
        String actor = getActor();
        if (actor != null && isAdmin(actor) == false)
        {
            log(Level.WARNING, "Refused: " + refusal(actor) + " " + what + ": only an admin may");
            throw new SecurityException(refusal(actor) + " " + what + ": only an admin may");
        }
        if (actor != null && actor.isEmpty() == false)
        {
            log(Level.INFO, "Allowed: " + actor + " (admin) to " + what);
        }
    }

    /** whether whoever's acting may do this (the server itself may do anything) */
    public boolean actorMay(Permission permission, String clientID)
    {
        String actor = getActor();
        return actor == null || may(actor, permission, clientID);
    }

    /** whether whoever's acting may do this on some server, or for a system permission at all */
    public boolean actorMayAnywhere(Permission permission)
    {
        String actor = getActor();
        return actor == null || mayAnywhere(actor, permission);
    }

    public boolean actorMayRunTask(String taskName, boolean readOnly, String clientID)
    {
        String actor = getActor();
        return actor == null || mayRunTask(actor, taskName, readOnly, clientID);
    }

    public boolean actorIsAdmin()
    {
        String actor = getActor();
        return actor == null || isAdmin(actor);
    }

    private String refusal(String actor)
    {
        return actor.isEmpty() ? "No one's logged in, so this can't" : actor + " isn't allowed to";
    }

    // ===================================== starting =====================================

    /**
     * Puts in the roles capo ships (each once) and, when there are no users, the admin user with the admin role. Its
     * password is the one given (the server's --ADMIN_PASSWORD), or a random one written to passwordFile, readable only
     * by the server's user. Returns what was done, for the log (never the password), or null for nothing.
     */
    public synchronized String start(String givenPassword, File passwordFile) throws Exception
    {
        boolean changed = shipRoles();
        String done = null;
        if (users.isEmpty())
        {
            String password = givenPassword;
            if (password == null || password.isEmpty())
            {
                password = randomToken(18);
                Files.writeString(passwordFile.toPath(), password + "\n", StandardCharsets.UTF_8);
                ownerOnly(passwordFile);
                done = "Made the admin user, with a random password in " + passwordFile + " (readable only by the server's user): log in with it and change it - the file goes when you do";
            }
            else if (password.length() < MINIMUM_PASSWORD_LENGTH)
            {
                throw new IllegalArgumentException("--ADMIN_PASSWORD is too short: at least " + MINIMUM_PASSWORD_LENGTH + " characters");
            }
            else
            {
                done = "Made the admin user, with the password given by --ADMIN_PASSWORD";
            }
            User admin = new User();
            admin.name = ADMIN_USER;
            admin.fullName = "Administrator";
            admin.created = System.currentTimeMillis();
            admin.passwordHash = hash(password);
            admin.roles.add(ADMIN_ROLE);
            users.put(admin.name, admin);
            changed = true;
        }
        if (changed)
        {
            save();
        }
        return done;
    }

    /** the admin role, and the starting points: each with its permissions, and no servers until it's given some */
    private boolean shipRoles()
    {
        boolean changed = false;
        Object[][] defaults = {
            { ADMIN_ROLE, "Everything, on every server, and users and roles", new String[0] },
            { "viewer", "Sees its servers", new String[] { Permission.VIEW.getPath() } },
            { "operator", "Runs tasks and keeps packages and the capo client up to date on its servers", new String[] { Permission.VIEW.getPath(), Permission.TASKS, "servers/packages", Permission.CLIENT_RELEASE.getPath() } },
            { "configuration manager", "Manages its servers' configuration files and the library's", new String[] { Permission.VIEW.getPath(), "servers/configuration", Permission.LIBRARY_CONFIGURATION.getPath() } },
            { "security officer", "Approves integrity changes and manages compliance and the client's policy on its servers", new String[] { Permission.VIEW.getPath(), Permission.TASKS + "/read-only", "servers/integrity", "servers/compliance", Permission.CLIENT_POLICY.getPath() } },
        };
        for (Object[] role : defaults)
        {
            String name = (String) role[0];
            if (shipped.contains(name) && name.equals(ADMIN_ROLE) == false)
            {
                continue;
            }
            if (roles.containsKey(name) == false)
            {
                Role made = new Role();
                made.name = name;
                made.description = (String) role[1];
                Collections.addAll(made.grants, (String[]) role[2]);
                roles.put(name, made);
                changed = true;
            }
            changed |= shipped.add(name);
        }
        return changed;
    }

    // ===================================== logging in =====================================

    /** the user, if the name and password are right (and the user isn't disabled); refused too often, it waits a while */
    public synchronized User login(String name, String password, String from) throws Exception
    {
        name = name == null ? "" : name.trim();
        long[] failed = failures.get(name);
        if (failed != null && failed[0] >= MAXIMUM_FAILURES && System.currentTimeMillis() - failed[1] < LOCKED_MILLIS)
        {
            throw new SecurityException("Too many wrong passwords for " + name + ": try again in a few minutes");
        }
        User user = users.get(name);
        if (user == null || user.disabled || user.api || matches(password == null ? "" : password, user.passwordHash) == false)
        {
            failed = failures.computeIfAbsent(name, key -> new long[2]);
            failed[0] = System.currentTimeMillis() - failed[1] > LOCKED_MILLIS ? 1 : failed[0] + 1;
            failed[1] = System.currentTimeMillis();
            log(Level.WARNING, "Refused a login as " + name + " from " + from);
            return null;
        }
        failures.remove(name);
        user.lastLogin = System.currentTimeMillis();
        save();
        log(Level.INFO, user.name + " logged in from " + from);
        return user;
    }

    /** a token to keep this user logged in (only its hash is kept): its cookie holds it, until they log out */
    public synchronized String remember(String name, String from) throws Exception
    {
        User user = users.get(name);
        if (user == null)
        {
            throw new IllegalArgumentException("There's no user " + name);
        }
        String token = randomToken(32);
        Remembered remembered = new Remembered();
        remembered.hash = sha256(token);
        remembered.created = System.currentTimeMillis();
        remembered.lastUsed = remembered.created;
        remembered.from = from == null ? "" : from;
        user.remembered.add(remembered);
        save();
        return token;
    }

    /** the user a "keep me logged in" token is for, or null (unknown, forgotten, or the user's disabled) */
    public synchronized User remembered(String token, String from) throws Exception
    {
        if (token == null || token.isEmpty())
        {
            return null;
        }
        String tokenHash = sha256(token);
        for (User user : users.values())
        {
            for (Remembered remembered : user.remembered)
            {
                if (MessageDigest.isEqual(remembered.hash.getBytes(StandardCharsets.UTF_8), tokenHash.getBytes(StandardCharsets.UTF_8)))
                {
                    if (user.disabled)
                    {
                        return null;
                    }
                    remembered.lastUsed = System.currentTimeMillis();
                    remembered.from = from == null ? remembered.from : from;
                    user.lastLogin = remembered.lastUsed;
                    save();
                    return user;
                }
            }
        }
        return null;
    }

    /** logging out: the token no longer logs anyone in */
    public synchronized void forget(String token) throws Exception
    {
        if (token == null || token.isEmpty())
        {
            return;
        }
        String tokenHash = sha256(token);
        for (User user : users.values())
        {
            if (user.remembered.removeIf(remembered -> remembered.hash.equals(tokenHash)))
            {
                save();
                return;
            }
        }
    }

    /** logs a user out of every browser that kept them logged in */
    public synchronized void forgetAll(String name) throws Exception
    {
        User user = users.get(name);
        if (user != null && user.remembered.isEmpty() == false)
        {
            user.remembered.clear();
            save();
        }
    }

    // ===================================== users =====================================

    public synchronized List<User> listUsers()
    {
        return new ArrayList<User>(users.values());
    }

    public synchronized User getUser(String name)
    {
        return users.get(name);
    }

    /** a new user, with a password and roles */
    public synchronized void addUser(String name, String fullName, String password, Set<String> roleNames) throws Exception
    {
        name = name == null ? "" : name.trim();
        if (name.matches("[A-Za-z0-9._@-]+") == false)
        {
            throw new IllegalArgumentException("A user's name is letters, digits, '.', '_', '@' and '-'");
        }
        if (users.containsKey(name))
        {
            throw new IllegalArgumentException("There's already a user " + name);
        }
        checkPassword(password);
        User user = new User();
        user.name = name;
        user.fullName = fullName == null ? "" : fullName.trim();
        user.created = System.currentTimeMillis();
        user.passwordHash = hash(password);
        user.roles.addAll(knownRoles(roleNames));
        users.put(name, user);
        save();
    }

    /** sets a password; the browsers kept logged in are logged out. The admin's first password file goes, if it's there. */
    public synchronized void setPassword(String name, String password, File firstPasswordFile) throws Exception
    {
        User user = existing(name);
        if (user.api)
        {
            throw new IllegalArgumentException(name + " is an API user: it has tokens, not a password");
        }
        checkPassword(password);
        user.passwordHash = hash(password);
        user.remembered.clear();
        save();
        if (firstPasswordFile != null && name.equals(ADMIN_USER))
        {
            Files.deleteIfExists(firstPasswordFile.toPath());
        }
    }

    /** a new API user, with roles and no password: give it tokens */
    public synchronized void addApiUser(String name, String fullName, Set<String> roleNames) throws Exception
    {
        name = name == null ? "" : name.trim();
        if (name.matches("[A-Za-z0-9._@-]+") == false)
        {
            throw new IllegalArgumentException("A user's name is letters, digits, '.', '_', '@' and '-'");
        }
        if (users.containsKey(name))
        {
            throw new IllegalArgumentException("There's already a user " + name);
        }
        User user = new User();
        user.name = name;
        user.fullName = fullName == null ? "" : fullName.trim();
        user.created = System.currentTimeMillis();
        user.api = true;
        user.roles.addAll(knownRoles(roleNames));
        users.put(name, user);
        save();
    }

    /** a new token for an API user, returned this once (only its hash is kept): capo_<id>_<secret> */
    public synchronized String createToken(String name, String label) throws Exception
    {
        User user = existing(name);
        if (user.api == false)
        {
            throw new IllegalArgumentException(name + " logs in with a password: only API users have tokens");
        }
        Token token = new Token();
        do
        {
            token.id = randomToken(6).replace("-", "x").replace("_", "y");
        }
        while (findToken(token.id) != null);
        String secret = TOKEN_PREFIX + token.id + "_" + randomToken(32);
        token.label = label == null ? "" : label.trim();
        token.hash = sha256(secret);
        token.created = System.currentTimeMillis();
        user.tokens.add(token);
        save();
        log(Level.INFO, "Made token " + token.id + " for " + name);
        return secret;
    }

    /** a token no longer works */
    public synchronized void revokeToken(String name, String tokenID) throws Exception
    {
        if (existing(name).tokens.removeIf(token -> token.id.equals(tokenID)))
        {
            save();
            log(Level.INFO, "Revoked token " + tokenID + " of " + name);
        }
    }

    /** the API user a token is for, or null (unknown, revoked, or the user's disabled); too many wrong tokens from one place are refused for a while */
    public synchronized User authenticate(String secret, String from) throws Exception
    {
        String place = "token from " + from;
        long[] failed = failures.get(place);
        if (failed != null && failed[0] >= MAXIMUM_TOKEN_FAILURES && System.currentTimeMillis() - failed[1] < LOCKED_MILLIS)
        {
            throw new SecurityException("Too many wrong tokens from " + from + ": try again in a few minutes");
        }
        Object[] found = secret == null || secret.startsWith(TOKEN_PREFIX) == false ? null : findToken(secret.substring(TOKEN_PREFIX.length()).replaceFirst("_.*", ""));
        if (found == null || ((User) found[0]).disabled || MessageDigest.isEqual(((Token) found[1]).hash.getBytes(StandardCharsets.UTF_8), sha256(secret).getBytes(StandardCharsets.UTF_8)) == false)
        {
            failed = failures.computeIfAbsent(place, key -> new long[2]);
            failed[0] = System.currentTimeMillis() - failed[1] > LOCKED_MILLIS ? 1 : failed[0] + 1;
            failed[1] = System.currentTimeMillis();
            log(Level.WARNING, "Refused an API token from " + from);
            return null;
        }
        failures.remove(place);
        User user = (User) found[0];
        Token token = (Token) found[1];
        //written now and then, not on every call
        if (System.currentTimeMillis() - token.lastUsed > 60000 || from.equals(token.from) == false)
        {
            token.lastUsed = System.currentTimeMillis();
            token.from = from;
            user.lastLogin = token.lastUsed;
            save();
        }
        return user;
    }

    /** { user, token } for a token's id, or null */
    private Object[] findToken(String tokenID)
    {
        for (User user : users.values())
        {
            for (Token token : user.tokens)
            {
                if (token.id.equals(tokenID))
                {
                    return new Object[] { user, token };
                }
            }
        }
        return null;
    }

    public synchronized void setFullName(String name, String fullName) throws Exception
    {
        existing(name).fullName = fullName == null ? "" : fullName.trim();
        save();
    }

    /** a user's roles; the last admin keeps the admin role */
    public synchronized void setRoles(String name, Set<String> roleNames) throws Exception
    {
        User user = existing(name);
        Set<String> known = knownRoles(roleNames);
        if (user.roles.contains(ADMIN_ROLE) && known.contains(ADMIN_ROLE) == false && isLastAdmin(name))
        {
            throw new IllegalArgumentException(name + " is the last admin: someone has to keep the admin role");
        }
        user.roles.clear();
        user.roles.addAll(known);
        save();
    }

    /** a disabled user can't log in, and the browsers kept logged in are logged out */
    public synchronized void setDisabled(String name, boolean disabled) throws Exception
    {
        User user = existing(name);
        if (disabled && isLastAdmin(name))
        {
            throw new IllegalArgumentException(name + " is the last admin: they can't be disabled");
        }
        user.disabled = disabled;
        if (disabled)
        {
            user.remembered.clear();
        }
        save();
    }

    public synchronized void removeUser(String name) throws Exception
    {
        existing(name);
        if (isLastAdmin(name))
        {
            throw new IllegalArgumentException(name + " is the last admin: they can't be removed");
        }
        users.remove(name);
        save();
    }

    private boolean isLastAdmin(String name)
    {
        User user = users.get(name);
        //an API admin doesn't count: someone has to be able to log in to the page as admin
        if (user == null || user.disabled || user.api || user.roles.contains(ADMIN_ROLE) == false)
        {
            return false;
        }
        return users.values().stream().filter(other -> other.disabled == false && other.api == false && other.roles.contains(ADMIN_ROLE)).count() == 1;
    }

    private User existing(String name)
    {
        User user = users.get(name);
        if (user == null)
        {
            throw new IllegalArgumentException("There's no user " + name);
        }
        return user;
    }

    private Set<String> knownRoles(Set<String> roleNames)
    {
        Set<String> known = new LinkedHashSet<String>();
        for (String roleName : roleNames == null ? Set.<String>of() : roleNames)
        {
            if (roles.containsKey(roleName) == false)
            {
                throw new IllegalArgumentException("There's no role " + roleName);
            }
            known.add(roleName);
        }
        return known;
    }

    private void checkPassword(String password)
    {
        if (password == null || password.length() < MINIMUM_PASSWORD_LENGTH)
        {
            throw new IllegalArgumentException("A password is at least " + MINIMUM_PASSWORD_LENGTH + " characters");
        }
    }

    // ===================================== roles =====================================

    public synchronized List<Role> listRoles()
    {
        return new ArrayList<Role>(roles.values());
    }

    public synchronized Role getRole(String name)
    {
        return roles.get(name);
    }

    /** saves a role, new or changed (renamed from previousName: its users keep it); the admin role isn't changed */
    public synchronized void saveRole(String previousName, Role role) throws Exception
    {
        String name = role.name == null ? "" : role.name.trim();
        if (name.matches("[A-Za-z0-9 ._-]+") == false)
        {
            throw new IllegalArgumentException("A role's name is letters, digits, spaces, '.', '_' and '-'");
        }
        if (ADMIN_ROLE.equals(name) || ADMIN_ROLE.equals(previousName))
        {
            throw new IllegalArgumentException("The admin role is everything, everywhere: there's nothing to change in it");
        }
        if ((previousName == null || previousName.equals(name) == false) && roles.containsKey(name))
        {
            throw new IllegalArgumentException("There's already a role " + name);
        }
        role.name = name;
        if (previousName != null && roles.containsKey(previousName))
        {
            //renamed: in the same place, and its users keep it
            Map<String, Role> renamed = new LinkedHashMap<String, Role>();
            roles.forEach((key, value) -> renamed.put(key.equals(previousName) ? name : key, key.equals(previousName) ? role : value));
            roles.clear();
            roles.putAll(renamed);
            for (User user : users.values())
            {
                if (user.roles.remove(previousName))
                {
                    user.roles.add(name);
                }
            }
        }
        else
        {
            roles.put(name, role);
        }
        save();
    }

    /** removes a role, and takes it from its users; the admin role stays */
    public synchronized void removeRole(String name) throws Exception
    {
        if (ADMIN_ROLE.equals(name))
        {
            throw new IllegalArgumentException("The admin role can't be removed");
        }
        roles.remove(name);
        for (User user : users.values())
        {
            user.roles.remove(name);
        }
        save();
    }

    // ===================================== what a user may do =====================================

    public synchronized boolean isAdmin(String name)
    {
        User user = users.get(name);
        return user != null && user.disabled == false && user.roles.contains(ADMIN_ROLE);
    }

    /** whether a user may do this on a server (clientID), or, for a system permission, at all (clientID null) */
    public synchronized boolean may(String name, Permission permission, String clientID)
    {
        if (isAdmin(name))
        {
            return true;
        }
        for (Role role : rolesOf(name))
        {
            if (role.grants(permission.getPath()) && (permission.isServerScoped() == false || appliesTo(role, clientID)))
            {
                return true;
            }
        }
        return false;
    }

    /** whether a user may do this on any server at all: whether to show the place it's done */
    public synchronized boolean mayAnywhere(String name, Permission permission)
    {
        if (isAdmin(name))
        {
            return true;
        }
        for (Role role : rolesOf(name))
        {
            if (role.grants(permission.getPath()) && (permission.isServerScoped() == false || role.hasServers()))
            {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a user may run a task on a server: a role that applies there has the run-tasks permission for its kind
     * (read-only or functional), or names the task.
     */
    public synchronized boolean mayRunTask(String name, String taskName, boolean readOnly, String clientID)
    {
        if (isAdmin(name))
        {
            return true;
        }
        for (Role role : rolesOf(name))
        {
            if (appliesTo(role, clientID) == false)
            {
                continue;
            }
            //its kind's branch, or its leaf (under either kind: a task that's changed kind keeps its grant)
            if (role.grants(Permission.TASKS + "/" + (readOnly ? "read-only" : "functional") + "/" + taskName) || role.grants.contains(Permission.TASKS + "/read-only/" + taskName) || role.grants.contains(Permission.TASKS + "/functional/" + taskName))
            {
                return true;
            }
        }
        return false;
    }

    /** whether a role applies on a server: all servers, one of its tags, or the server itself */
    public boolean appliesTo(Role role, String clientID)
    {
        if (role.isAdmin() || role.allServers)
        {
            return true;
        }
        if (clientID == null)
        {
            return false;
        }
        if (role.clients.contains(clientID))
        {
            return true;
        }
        if (role.tags.isEmpty() == false)
        {
            for (String tag : tagsOf.apply(clientID))
            {
                if (role.tags.contains(tag))
                {
                    return true;
                }
            }
        }
        return false;
    }

    private List<Role> rolesOf(String name)
    {
        List<Role> theirs = new ArrayList<Role>();
        User user = users.get(name);
        if (user == null || user.disabled)
        {
            return theirs;
        }
        for (String roleName : user.roles)
        {
            Role role = roles.get(roleName);
            if (role != null)
            {
                theirs.add(role);
            }
        }
        return theirs;
    }

    // ===================================== passwords and tokens =====================================

    /** pbkdf2-sha256$iterations$salt$hash */
    public String hash(String password) throws Exception
    {
        byte[] salt = new byte[16];
        random.nextBytes(salt);
        return "pbkdf2-sha256$" + ITERATIONS + "$" + Base64.getEncoder().encodeToString(salt) + "$" + Base64.getEncoder().encodeToString(pbkdf2(password, salt, ITERATIONS));
    }

    public boolean matches(String password, String stored) throws Exception
    {
        String[] parts = stored == null ? new String[0] : stored.split("\\$");
        if (parts.length != 4 || parts[0].equals("pbkdf2-sha256") == false)
        {
            //no user (or no password): the same work, so it takes as long as a wrong password
            pbkdf2(password, new byte[16], ITERATIONS);
            return false;
        }
        byte[] expected = Base64.getDecoder().decode(parts[3]);
        return MessageDigest.isEqual(expected, pbkdf2(password, Base64.getDecoder().decode(parts[2]), Integer.parseInt(parts[1])));
    }

    private byte[] pbkdf2(String password, byte[] salt, int iterations) throws Exception
    {
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(new PBEKeySpec(password.toCharArray(), salt, iterations, 256)).getEncoded();
    }

    private String randomToken(int bytes)
    {
        byte[] token = new byte[bytes];
        random.nextBytes(token);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    private String sha256(String text) throws Exception
    {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    }

    // ===================================== the file =====================================

    private void load() throws Exception
    {
        roles.clear();
        users.clear();
        shipped.clear();
        if (file.isFile() == false || file.length() == 0)
        {
            return;
        }
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        Document document = factory.newDocumentBuilder().parse(file);
        for (Element element : children(document.getDocumentElement(), null))
        {
            switch (element.getTagName())
            {
                case "role" -> {
                    Role role = new Role();
                    role.name = element.getAttribute("name");
                    role.description = element.getAttribute("description");
                    role.allServers = "true".equals(element.getAttribute("allServers"));
                    for (Element child : children(element, null))
                    {
                        String value = child.getAttribute("name");
                        switch (child.getTagName())
                        {
                            case "permission" -> {
                                role.grants.addAll(OLD_PERMISSIONS.getOrDefault(value, List.of()));
                            }
                            //a single task, from before the tree: its kind isn't known here, and a task's grant holds under either
                            case "task" -> role.grantTask(value, false);
                            case "grant" -> role.grants.add(child.getAttribute("path"));
                            case "tag" -> role.tags.add(value);
                            case "client" -> role.clients.add(child.getAttribute("id"));
                            default -> {}
                        }
                    }
                    roles.put(role.name, role);
                }
                case "user" -> {
                    User user = new User();
                    user.name = element.getAttribute("name");
                    user.fullName = element.getAttribute("fullName");
                    user.passwordHash = element.getAttribute("password");
                    user.disabled = "true".equals(element.getAttribute("disabled"));
                    user.api = "true".equals(element.getAttribute("api"));
                    for (Element child : children(element, "token"))
                    {
                        Token token = new Token();
                        token.id = child.getAttribute("id");
                        token.label = child.getAttribute("label");
                        token.hash = child.getAttribute("hash");
                        token.created = number(child.getAttribute("created"));
                        token.lastUsed = number(child.getAttribute("lastUsed"));
                        token.from = child.getAttribute("from");
                        user.tokens.add(token);
                    }
                    user.created = number(element.getAttribute("created"));
                    user.lastLogin = number(element.getAttribute("lastLogin"));
                    for (Element role : children(element, "role"))
                    {
                        user.roles.add(role.getAttribute("name"));
                    }
                    for (Element child : children(element, "remember"))
                    {
                        Remembered remembered = new Remembered();
                        remembered.hash = child.getAttribute("hash");
                        remembered.created = number(child.getAttribute("created"));
                        remembered.lastUsed = number(child.getAttribute("lastUsed"));
                        remembered.from = child.getAttribute("from");
                        user.remembered.add(remembered);
                    }
                    users.put(user.name, user);
                }
                case "shipped" -> shipped.add(element.getAttribute("role"));
                default -> {}
            }
        }
    }

    private synchronized void save() throws Exception
    {
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
        Element root = document.createElement("security");
        document.appendChild(root);
        root.appendChild(document.createComment(" Capo's users and roles. Edit them in the web page (Admin > Users, Admin > Roles), not here: passwords are hashes. "));
        for (Role role : roles.values())
        {
            Element element = document.createElement("role");
            element.setAttribute("name", role.name);
            element.setAttribute("description", role.description);
            if (role.allServers)
            {
                element.setAttribute("allServers", "true");
            }
            for (String grant : role.grants)
            {
                named(element, "grant", "path", grant);
            }
            for (String tag : role.tags)
            {
                named(element, "tag", "name", tag);
            }
            for (String client : role.clients)
            {
                named(element, "client", "id", client);
            }
            root.appendChild(element);
        }
        for (User user : users.values())
        {
            Element element = document.createElement("user");
            element.setAttribute("name", user.name);
            element.setAttribute("fullName", user.fullName);
            element.setAttribute("password", user.passwordHash);
            element.setAttribute("created", user.created + "");
            element.setAttribute("lastLogin", user.lastLogin + "");
            if (user.disabled)
            {
                element.setAttribute("disabled", "true");
            }
            if (user.api)
            {
                element.setAttribute("api", "true");
            }
            for (Token token : user.tokens)
            {
                Element child = named(element, "token", "id", token.id);
                child.setAttribute("label", token.label);
                child.setAttribute("hash", token.hash);
                child.setAttribute("created", token.created + "");
                child.setAttribute("lastUsed", token.lastUsed + "");
                child.setAttribute("from", token.from);
            }
            for (String role : user.roles)
            {
                named(element, "role", "name", role);
            }
            for (Remembered remembered : user.remembered)
            {
                Element child = named(element, "remember", "hash", remembered.hash);
                child.setAttribute("created", remembered.created + "");
                child.setAttribute("lastUsed", remembered.lastUsed + "");
                child.setAttribute("from", remembered.from);
            }
            root.appendChild(element);
        }
        for (String role : shipped)
        {
            named(root, "shipped", "role", role);
        }
        ByteArrayOutputStream content = new ByteArrayOutputStream();
        javax.xml.transform.Transformer transformer = TransformerFactory.newDefaultInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.INDENT, "yes");
        transformer.transform(new DOMSource(document), new StreamResult(content));
        //written whole, then moved into place: never half a file, and never readable by others on the way
        File parent = file.getAbsoluteFile().getParentFile();
        parent.mkdirs();
        File temporary = new File(parent, file.getName() + ".new");
        Files.deleteIfExists(temporary.toPath());
        Files.createFile(temporary.toPath());
        ownerOnly(temporary);
        Files.write(temporary.toPath(), content.toByteArray());
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        ownerOnly(file);
    }

    private void log(Level level, String message)
    {
        if (CapoApplication.logger != null)
        {
            CapoApplication.logger.log(level, message);
        }
    }

    private Element named(Element parent, String tag, String attribute, String value)
    {
        Element element = parent.getOwnerDocument().createElement(tag);
        element.setAttribute(attribute, value);
        parent.appendChild(element);
        return element;
    }

    private List<Element> children(Element parent, String tag)
    {
        List<Element> elements = new ArrayList<Element>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element element && (tag == null || element.getTagName().equals(tag)))
            {
                elements.add(element);
            }
        }
        return elements;
    }

    private long number(String text)
    {
        try
        {
            return text == null || text.isEmpty() ? 0 : Long.parseLong(text);
        }
        catch (NumberFormatException notANumber)
        {
            return 0;
        }
    }

    private void ownerOnly(File target)
    {
        try
        {
            Files.setPosixFilePermissions(target.toPath(), PosixFilePermissions.fromString("rw-------"));
        }
        catch (UnsupportedOperationException | java.io.IOException notPosix)
        {
            //not a POSIX file system: nothing to set
        }
    }
}
