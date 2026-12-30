package com.delcyon.capo.controller.elements;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A look at a service's Java process, read-only: its java processes (the unit's cgroup, or its main pid), each one's
 * heap settings and GC from its command line, its memory and threads from /proc, and - where a JDK's jcmd and jstat
 * are there (beside its java, or beside the client's) - its heap now (GC.heap_info), GC activity (jstat -gcutil) and
 * its threads' stacks (jcmd Thread.print, as jstack).
 */
public interface JvmLook extends RunsCommands
{
    /** the flags that say how its memory and GC are set */
    List<String> MEMORY_FLAGS = List.of("-Xms", "-Xmx", "-Xss", "-XX:MaxRAMPercentage", "-XX:InitialRAMPercentage", "-XX:MaxMetaspaceSize", "-XX:MaxDirectMemorySize", "-XX:+Use", "-XX:+HeapDumpOnOutOfMemoryError", "-XX:HeapDumpPath", "-XX:+ExitOnOutOfMemoryError", "-XX:+CrashOnOutOfMemoryError", "-XX:OnOutOfMemoryError", "-Xlog:gc", "-verbose:gc");

    /** the java processes among pids: those whose command's first word ends in java */
    default List<Long> javaProcesses(Path proc, List<Long> pids)
    {
        List<Long> java = new ArrayList<Long>();
        for (Long pid : pids)
        {
            List<String> command = commandLine(proc, pid);
            if (command.isEmpty() == false && (command.get(0).endsWith("/java") || command.get(0).equals("java")))
            {
                java.add(pid);
            }
        }
        return java;
    }

    /** a process's command line, a word each; empty if it's gone */
    default List<String> commandLine(Path proc, long pid)
    {
        try
        {
            String raw = new String(Files.readAllBytes(proc.resolve(pid + "/cmdline")), StandardCharsets.UTF_8);
            List<String> words = new ArrayList<String>();
            for (String word : raw.split("\0"))
            {
                if (word.isEmpty() == false)
                {
                    words.add(word);
                }
            }
            return words;
        }
        catch (IOException exception)
        {
            return List.of();
        }
    }

    /** what /proc says about one java process: its memory and GC flags, its memory now (resident, peak), threads, owner */
    default List<String> describe(Path proc, long pid)
    {
        List<String> lines = new ArrayList<String>();
        List<String> command = commandLine(proc, pid);
        if (command.isEmpty())
        {
            lines.add("pid " + pid + ": gone");
            return lines;
        }
        lines.add("pid " + pid + ": " + command.get(0));
        List<String> flags = new ArrayList<String>();
        for (String word : command)
        {
            for (String flag : MEMORY_FLAGS)
            {
                if (word.startsWith(flag))
                {
                    flags.add(word);
                    break;
                }
            }
        }
        lines.add("  memory and GC flags: " + (flags.isEmpty() ? "none (the JVM's defaults: a quarter of the machine's memory at most)" : String.join(" ", flags)));
        try
        {
            for (String line : Files.readAllLines(proc.resolve(pid + "/status"), StandardCharsets.UTF_8))
            {
                if (line.startsWith("VmRSS:") || line.startsWith("VmHWM:") || line.startsWith("Threads:") || line.startsWith("Uid:"))
                {
                    String[] parts = line.split("\\s+");
                    String label = line.startsWith("VmRSS:") ? "resident now" : line.startsWith("VmHWM:") ? "resident at its peak" : line.startsWith("Threads:") ? "threads" : "uid";
                    lines.add("  " + label + ": " + (parts.length > 2 && parts[2].equals("kB") ? megabytes(parts[1]) : parts.length > 1 ? parts[1] : ""));
                }
            }
        }
        catch (IOException exception)
        {
            lines.add("  /proc/" + pid + "/status: " + exception.getMessage());
        }
        return lines;
    }

    private String megabytes(String kilobytes)
    {
        try
        {
            return (Long.parseLong(kilobytes) / 1024) + " MB";
        }
        catch (NumberFormatException exception)
        {
            return kilobytes + " kB";
        }
    }

    /** a JDK tool (jcmd, jstat) beside this java, or beside the client's own; null when there's none */
    default String tool(String java, String name)
    {
        for (File directory : new File[] { new File(java).getParentFile(), new File(System.getProperty("java.home"), "bin") })
        {
            if (directory != null && new File(directory, name).canExecute())
            {
                return new File(directory, name).getPath();
            }
        }
        return null;
    }

    /**
     * The whole look at these processes: /proc for each, then jcmd GC.heap_info, jstat -gcutil (three samples, a
     * second apart) and jcmd Thread.print where they're there - as the process's own user when root can't attach.
     */
    default String report(Path proc, List<Long> pids) throws Exception
    {
        StringBuilder text = new StringBuilder();
        List<Long> java = javaProcesses(proc, pids);
        if (java.isEmpty())
        {
            return "No java process in it (processes " + pids + ")";
        }
        for (Long pid : java)
        {
            describe(proc, pid).forEach(line -> text.append(line).append('\n'));
            String binary = commandLine(proc, pid).get(0);
            String owner = owner(proc, pid);
            for (List<String> look : List.of(List.of("jcmd", pid + "", "GC.heap_info"), List.of("jstat", "-gcutil", pid + "", "1000", "3"), List.of("jcmd", pid + "", "Thread.print")))
            {
                String found = tool(binary, look.get(0));
                if (found == null)
                {
                    if (look.contains("Thread.print") == false)
                    {
                        text.append("  ").append(look.get(0)).append(": not here (it comes with a JDK - e.g. the java-*-openjdk-devel package)\n");
                    }
                    continue;
                }
                List<String> command = new ArrayList<String>(look);
                command.set(0, found);
                Ran ran = run(command, 30);
                String user = owner == null ? null : userNamed(Path.of("/etc/passwd"), owner);
                if (ran.exit != 0 && user != null && owner.equals("0") == false && new File("/usr/sbin/runuser").canExecute())
                {
                    //root can't always attach to another user's JVM: as its own user
                    List<String> asOwner = new ArrayList<String>(List.of("/usr/sbin/runuser", "-u", user, "--"));
                    asOwner.addAll(command);
                    ran = run(asOwner, 30);
                }
                text.append("  ").append(String.join(" ", look)).append(" (exit ").append(ran.exit).append("):\n");
                ran.output.lines().forEach(line -> text.append("    ").append(line).append('\n'));
            }
        }
        return text.toString();
    }

    /** the user name with this uid in a passwd file, or null */
    default String userNamed(Path passwd, String uid)
    {
        try
        {
            for (String line : Files.readAllLines(passwd, StandardCharsets.UTF_8))
            {
                String[] fields = line.split(":");
                if (fields.length > 2 && fields[2].equals(uid))
                {
                    return fields[0];
                }
            }
        }
        catch (IOException exception)
        {
            //none
        }
        return null;
    }

    /** the process's real uid, or null */
    private String owner(Path proc, long pid)
    {
        try
        {
            for (String line : Files.readAllLines(proc.resolve(pid + "/status"), StandardCharsets.UTF_8))
            {
                if (line.startsWith("Uid:"))
                {
                    return line.split("\\s+")[1];
                }
            }
        }
        catch (IOException exception)
        {
            //gone
        }
        return null;
    }
}
