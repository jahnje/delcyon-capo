package com.delcyon.capo.client;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;

/**
 * The releases a client keeps, in ${capo.dir}/releases: one directory per release (releases/&lt;version&gt;/lib holds its
 * jars) and three small files the launcher reads - current (the release to run), previous (the one before it) and
 * trial (written when a release is switched to, removed once it has checked in; a release that stops while still on
 * trial is rolled back by the launcher). The launcher tells the client which release it's running as -Dcapo.release.
 */
public class ClientReleases
{
    public static final String RELEASES_DIRECTORY = "releases";
    public static final String CURRENT = "current";
    public static final String PREVIOUS = "previous";
    public static final String TRIAL = "trial";
    /** written by the launcher: a release that stopped before it checked in, and was rolled back */
    public static final String FAILED = "failed";
    /** the launcher sets it to the release it started; empty when the client wasn't started from a release */
    public static final String RUNNING_RELEASE_PROPERTY = "capo.release";
    public static final String LIB_DIRECTORY = "lib";

    private final File directory;
    private final String runningRelease;

    public ClientReleases(File directory)
    {
        this.directory = directory;
        this.runningRelease = System.getProperty(RUNNING_RELEASE_PROPERTY, "").trim();
    }

    /** the release this client is running, or "" when it wasn't started from one */
    public String getRunningRelease()
    {
        return runningRelease;
    }

    /** the last release the launcher rolled back, or "" - the server doesn't send it again */
    public String getFailedRelease()
    {
        return read(FAILED);
    }

    public File getDirectory()
    {
        return directory;
    }

    /**
     * Switches to a release the server has sent: every file in its manifest has to be in releases/&lt;version&gt;/lib with
     * that MD5, or nothing changes. current then names it, previous the release it replaces, and trial marks it
     * until it checks in.
     * @param files file name -> MD5 (hex), from the release's manifest
     */
    public void activate(String version, Map<String, String> files) throws Exception
    {
        if (version.matches("[A-Za-z0-9._-]+") == false)
        {
            throw new IllegalArgumentException("Not a release name: " + version);
        }
        if (files.isEmpty())
        {
            throw new IllegalArgumentException("Release " + version + " has no files");
        }
        File lib = new File(new File(directory, version), LIB_DIRECTORY);
        for (Map.Entry<String, String> file : files.entrySet())
        {
            File jar = new File(lib, file.getKey());
            if (jar.isFile() == false)
            {
                throw new IllegalStateException("Release " + version + " is missing " + file.getKey());
            }
            String md5 = md5(jar);
            if (md5.equalsIgnoreCase(file.getValue()) == false)
            {
                throw new IllegalStateException("Release " + version + ": " + file.getKey() + " has MD5 " + md5 + ", its manifest says " + file.getValue());
            }
        }
        String current = read(CURRENT);
        if (current.isEmpty() == false && current.equals(version) == false)
        {
            write(PREVIOUS, current);
        }
        write(TRIAL, version);
        write(CURRENT, version);
        CapoApplication.logger.log(Level.INFO, "Switched to release " + version + (current.isEmpty() ? "" : " from " + current) + "; restarting into it");
    }

    /** once the running release has checked in, it's no longer on trial: the launcher won't roll it back */
    public void confirmRunningRelease()
    {
        if (runningRelease.isEmpty() == false && runningRelease.equals(read(TRIAL)))
        {
            new File(directory, TRIAL).delete();
            CapoApplication.logger.log(Level.INFO, "Release " + runningRelease + " checked in; it's no longer on trial");
        }
    }

    private String read(String name)
    {
        try
        {
            File file = new File(directory, name);
            return file.isFile() ? Files.readString(file.toPath(), StandardCharsets.UTF_8).trim() : "";
        }
        catch (IOException ioException)
        {
            return "";
        }
    }

    private void write(String name, String value) throws IOException
    {
        directory.mkdirs();
        File temporary = new File(directory, name + ".new");
        Files.writeString(temporary.toPath(), value + "\n", StandardCharsets.UTF_8);
        Files.move(temporary.toPath(), new File(directory, name).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private String md5(File file) throws Exception
    {
        MessageDigest messageDigest = MessageDigest.getInstance("MD5");
        try (InputStream inputStream = Files.newInputStream(file.toPath()))
        {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = inputStream.read(buffer)) >= 0)
            {
                messageDigest.update(buffer, 0, count);
            }
        }
        return HexFormat.of().formatHex(messageDigest.digest());
    }
}
