package com.delcyon.capo.tests.util;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A capo client in its own JVM, as on a real machine - not sharing classes with the test's server the way
 * ExternalTestClient does. It runs with this JVM's class path and java.util.prefs location, and writes its output to
 * a log file. It has java.util.prefs of its own.
 */
public class ProcessTestClient
{
    private final Process process;
    private final File log;

    public ProcessTestClient(File log, String... clientArguments) throws Exception
    {
        this.log = log;
        List<String> command = new ArrayList<String>();
        command.add(new File(System.getProperty("java.home"), "bin/java").getPath());
        //its own java.util.prefs, as on its own machine: sharing the test's let a CAPO_DIR the test wrote there send the client to the wrong config
        java.nio.file.Path preferences = java.nio.file.Files.createTempDirectory("capo-client-prefs");
        java.nio.file.Files.createDirectories(preferences.resolve("system/.systemPrefs"));
        java.nio.file.Files.createDirectories(preferences.resolve("user"));
        command.add("-Djava.util.prefs.systemRoot=" + preferences.resolve("system"));
        command.add("-Djava.util.prefs.userRoot=" + preferences.resolve("user"));
        command.add("-cp");
        command.add(System.getProperty("java.class.path"));
        command.add("com.delcyon.capo.CapoApplication");
        command.add("-client");
        command.addAll(Arrays.asList(clientArguments));
        process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start();
    }

    public boolean isAlive()
    {
        return process.isAlive();
    }

    public File getLog()
    {
        return log;
    }

    public void stop() throws Exception
    {
        process.destroy();
        if (process.waitFor(15, TimeUnit.SECONDS) == false)
        {
            process.destroyForcibly().waitFor();
        }
    }
}
