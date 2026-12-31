package com.delcyon.capo.client;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;

/**
 * A client's package changes: the server starts one (client:packages action="change"), it runs here in the background -
 * dnf, yum or apt-get, one command after another - and the server asks how it's going (action="status"), getting what
 * the package manager has written so far. So a change that takes minutes doesn't hold the connection the client answers
 * everything else on. One at a time.
 */
public class ClientPackages
{
    public enum Status
    {
        running, done, unknown
    }

    /**
     * how long a check (needs-restarting) may run; a change has no limit - stopping dnf part way through a transaction
     * leaves the rpm database half changed, so a change runs to its end
     */
    private static final long COMMAND_TIMEOUT_MINUTES = 30;
    /** the most output kept (characters): the end of it */
    private static final int MAXIMUM_OUTPUT = 400000;
    /** how long a question waits for a person's answer before it's answered no */
    public static final long QUESTION_WAIT_MINUTES = 15;

    /** what a change's command is asking, waiting for answerChange: its id, the question and the lines before it */
    private volatile String questionID;
    private volatile String question;
    private volatile String questionDetail;
    private final java.util.concurrent.BlockingQueue<String> answers = new java.util.concurrent.LinkedBlockingQueue<String>();

    /** a query's process that asked something, held (its output so far with it) until the server answers it */
    public static class HeldQuery
    {
        public final PromptingProcess process;
        public final StringBuffer output;
        public final StringBuffer errors;
        /** the request it was answering (its action, term...), to answer again once it's done */
        public final org.w3c.dom.Element request;
        final long since = System.currentTimeMillis();

        public HeldQuery(PromptingProcess process, StringBuffer output, StringBuffer errors, org.w3c.dom.Element request)
        {
            this.process = process;
            this.output = output;
            this.errors = errors;
            this.request = request;
        }
    }

    private final java.util.Map<String, HeldQuery> heldQueries = new java.util.concurrent.ConcurrentHashMap<String, HeldQuery>();

    private String changeID;
    private volatile Status status = Status.unknown;
    private final StringBuffer output = new StringBuffer();
    private volatile int exit;
    private volatile String manager = "";

    /**
     * Starts a change: the commands, in order; a failure stops the rest, except a preview's (dnf --assumeno ends 1 when
     * it had something to do).
     */
    public synchronized void start(String id, String manager, boolean preview, List<List<String>> commands)
    {
        if (status == Status.running)
        {
            throw new IllegalStateException("a package change (" + changeID + ") is still running here");
        }
        changeID = id;
        this.manager = manager;
        status = Status.running;
        exit = 0;
        output.setLength(0);
        Thread thread = new Thread(() -> {
            try
            {
                for (List<String> command : commands)
                {
                    output.append("$ ").append(String.join(" ", command)).append('\n');
                    int result = run(command, output, 0);
                    output.append("(exit ").append(result).append(")\n\n");
                    if (result != 0 && (preview == false || manager.equals("apt-get")))
                    {
                        exit = result;
                        break;
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.WARNING, "Package change " + id + " failed", exception);
                output.append("\n").append(exception).append('\n');
                exit = -1;
            }
            finally
            {
                status = Status.done;
            }
        }, "package change " + id);
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * Runs a package manager command, what it writes (stdout and stderr) appended to output as it comes, in plain English.
     * Returns its exit code, -1 when it ran out of time (COMMAND_TIMEOUT_MINUTES).
     */
    public int run(List<String> command, StringBuffer output) throws Exception
    {
        return run(command, output, COMMAND_TIMEOUT_MINUTES);
    }

    /** as run, at most limitMinutes (0: no limit - a change, left to finish) */
    private int run(List<String> command, StringBuffer output, long limitMinutes) throws Exception
    {
        PromptingProcess process = new PromptingProcess(command, output, output, MAXIMUM_OUTPUT);
        long until = limitMinutes == 0 ? PromptingProcess.NO_LIMIT : System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(limitMinutes);
        while (true)
        {
            PromptingProcess.Outcome outcome;
            try
            {
                outcome = process.await(limitMinutes == 0 ? PromptingProcess.NO_LIMIT : Math.max(1000, until - System.currentTimeMillis()));
            }
            catch (java.util.concurrent.TimeoutException timeoutException)
            {
                output.append("(stopped: it took longer than ").append(limitMinutes).append(" minutes)\n");
                return -1;
            }
            if (outcome.finished)
            {
                return outcome.exit;
            }
            //it's asking: the server sees the question in the change's status, and a person answers it (answerChange)
            answers.clear();
            questionDetail = outcome.detail;
            question = outcome.question;
            questionID = java.util.UUID.randomUUID().toString();
            String reply;
            try
            {
                reply = answers.poll(QUESTION_WAIT_MINUTES, TimeUnit.MINUTES);
            }
            finally
            {
                questionID = null;
                question = null;
                questionDetail = null;
            }
            if (reply == null)
            {
                reply = "n";
                output.append("\n(no answer in ").append(QUESTION_WAIT_MINUTES).append(" minutes: answered n)\n");
            }
            else
            {
                output.append(reply).append('\n');
            }
            process.answer(reply);
        }
    }

    /** the question a change is asking now (null when it isn't): id, question, the lines before it */
    public String[] getQuestion()
    {
        String id = questionID;
        return id == null ? null : new String[] { id, question, questionDetail };
    }

    /** answers the change's question with this id */
    public void answerChange(String id, String reply)
    {
        if (id.equals(questionID) == false)
        {
            throw new IllegalStateException("that question isn't being asked any more");
        }
        answers.offer(reply);
    }

    /** holds a query that's asking something, for the server's answer; returns the id to answer it by */
    public String hold(HeldQuery query)
    {
        //a question nobody answered: answered no, and the query let go
        heldQueries.entrySet().removeIf(each -> {
            if (System.currentTimeMillis() - each.getValue().since > TimeUnit.MINUTES.toMillis(QUESTION_WAIT_MINUTES))
            {
                try
                {
                    each.getValue().process.answer("n");
                }
                catch (Exception exception)
                {
                    each.getValue().process.stop();
                }
                return true;
            }
            return false;
        });
        String id = java.util.UUID.randomUUID().toString();
        heldQueries.put(id, query);
        return id;
    }

    /**
     * Answers no to the queries of this package manager (executable) still held for an answer, and lets them go: a new
     * one is starting, and a package manager left asking holds its lock, so the new one would only wait behind it.
     */
    public void letHeldGo(String executable)
    {
        heldQueries.entrySet().removeIf(each -> {
            if (each.getValue().process.getCommand().get(0).equals(executable) == false)
            {
                return false;
            }
            CapoApplication.logger.log(Level.INFO, "A package query is starting; the one still asking '" + String.join(" ", each.getValue().process.getCommand()) + "' is answered no");
            try
            {
                each.getValue().process.answer("n");
            }
            catch (Exception exception)
            {
                each.getValue().process.stop();
            }
            return true;
        });
    }

    /** the query held with this id, taken out (null if there isn't one) */
    public HeldQuery takeHeld(String id)
    {
        return heldQueries.remove(id);
    }

    /** how a change is going: unknown for one this client isn't running and hasn't just run (it restarted since, say) */
    public Status getStatus(String id)
    {
        return id.equals(changeID) ? status : Status.unknown;
    }

    /** what the package manager has written so far */
    public String getOutput()
    {
        return output.toString();
    }

    /**
     * Whether the Java this client runs on has been replaced since it started (a package change updated the JDK in
     * place): it keeps running on the old one until it restarts.
     */
    public boolean isJavaReplaced()
    {
        long started = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
        java.io.File home = new java.io.File(System.getProperty("java.home"));
        if (home.isDirectory() == false)
        {
            return true;
        }
        for (String part : List.of("lib/modules", "lib/jspawnhelper", "lib/server/libjvm.so"))
        {
            java.io.File file = new java.io.File(home, part);
            if (file.exists() && file.lastModified() > started)
            {
                return true;
            }
        }
        return false;
    }

    public int getExit()
    {
        return exit;
    }

    public String getManager()
    {
        return manager;
    }

    // ===================================== the package database's files =====================================

    /** the first line of a package files dump: its format, then the fingerprint of what's installed */
    public static final String PACKAGE_FILES_HEADER = "#capo package files 2";
    /** a line naming a directory the package database lists as a symlink, and where it really is (/bin -> /usr/bin) */
    public static final String PACKAGE_FILES_LINK = "#link";
    private static final String PACKAGE_FILES_PREFIX = "package-files-";
    /** a fingerprint of what's installed: each package and when it was installed (a reinstall is a change too) */
    private static final String RPM_INSTALLED_FORMAT = "%{NAME}-%{EPOCH}:%{VERSION}-%{RELEASE}.%{ARCH} %{INSTALLTIME}\\n";
    /**
     * every installed package's files: path, the package (name, epoch, version, release, arch), its header digest, the
     * digest algorithm, digest, mode, user, group, flags (config, ghost), where a symlink points, and what rpm -V checks
     * of it ({header} and {algorithm}: the tags this rpm has for those, or nothing)
     */
    private static final String RPM_ALL_FILES_FORMAT = "[%{FILENAMES}\\t%{=NAME}\\t%{=EPOCH}\\t%{=VERSION}\\t%{=RELEASE}\\t%{=ARCH}\\t{header}\\t{algorithm}\\t%{FILEDIGESTS}\\t%{FILEMODES:octal}\\t%{FILEUSERNAME}\\t%{FILEGROUPNAME}\\t%{FILEFLAGS}\\t%{FILELINKTOS}\\t%{FILEVERIFYFLAGS}\\n]";
    private static final long DUMP_TIMEOUT_MINUTES = 20;

    /** a dump of the package database's files: unchanged (no file) when it's what the server said it has */
    public record PackageFilesDump(String fingerprint, java.io.File file, long size, String sha256, long count) {}

    private final Object packageFilesLock = new Object();
    private PackageFilesDump lastDump;
    /** whether this machine's packages give md5 digests for their files (EL6's rpm): null until asked */
    private volatile Boolean md5Digests;

    /**
     * Every file every installed package has, as one gzipped file in directory, for the server to fetch in pieces and
     * keep: a line each (path, package, header digest, algorithm, digest, mode, user, group, config, link target,
     * verify flags, ghost), and a #link line for each directory the database has as a symlink. Made again only when
     * what's installed has changed; when it's have, nothing's made and the dump says so (no file). rpm only.
     */
    public PackageFilesDump packageFiles(java.io.File directory, String have) throws Exception
    {
        String rpm = rpm();
        if (rpm == null)
        {
            throw new IllegalStateException("there's no rpm on this machine");
        }
        synchronized (packageFilesLock)
        {
            String installed = runToString(List.of(rpm, "-qa", "--qf", RPM_INSTALLED_FORMAT));
            List<String> lines = new java.util.ArrayList<String>(java.util.Arrays.asList(installed.split("\n")));
            lines.removeIf(String::isBlank);
            java.util.Collections.sort(lines);
            //the dump's format is part of it: a client that writes it differently sends it again
            String fingerprint = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest((PACKAGE_FILES_HEADER + "\n" + String.join("\n", lines)).getBytes(java.nio.charset.StandardCharsets.UTF_8))).substring(0, 32);
            if (fingerprint.equals(have))
            {
                return new PackageFilesDump(fingerprint, null, 0, "", 0);
            }
            java.io.File file = new java.io.File(directory, PACKAGE_FILES_PREFIX + fingerprint + ".gz");
            if (lastDump != null && lastDump.fingerprint().equals(fingerprint) && file.exists())
            {
                return lastDump;
            }
            directory.mkdirs();
            java.io.File[] old = directory.listFiles((parent, name) -> name.startsWith(PACKAGE_FILES_PREFIX));
            if (old != null)
            {
                for (java.io.File each : old)
                {
                    each.delete();
                }
            }
            long count = dump(rpm, fingerprint, file);
            byte[] bytes = java.nio.file.Files.readAllBytes(file.toPath());
            lastDump = new PackageFilesDump(fingerprint, file, bytes.length, java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), count);
            return lastDump;
        }
    }

    /** a piece of the dump with this fingerprint */
    public byte[] readPackageFiles(java.io.File directory, String fingerprint, long offset, int length) throws java.io.IOException
    {
        if (fingerprint.matches("[0-9a-f]+") == false)
        {
            throw new IllegalArgumentException("Not a fingerprint: " + fingerprint);
        }
        java.io.File file = new java.io.File(directory, PACKAGE_FILES_PREFIX + fingerprint + ".gz");
        if (file.exists() == false)
        {
            throw new IllegalStateException("There's no package files dump " + fingerprint + " (what's installed has changed, or the client restarted)");
        }
        try (java.io.RandomAccessFile random = new java.io.RandomAccessFile(file, "r"))
        {
            if (offset >= random.length())
            {
                return new byte[0];
            }
            byte[] chunk = new byte[(int) Math.min(length, random.length() - offset)];
            random.seek(offset);
            random.readFully(chunk);
            return chunk;
        }
    }

    /** rpm -qa's files, written as the dump's lines; how many */
    private long dump(String rpm, String fingerprint, java.io.File file) throws Exception
    {
        java.util.Set<String> tags = new java.util.HashSet<String>(java.util.Arrays.asList(runToString(List.of(rpm, "--querytags")).toUpperCase().split("\\s+")));
        String format = RPM_ALL_FILES_FORMAT.replace("{header}", tags.contains("SHA256HEADER") ? "%{=SHA256HEADER}" : "")
                .replace("{algorithm}", tags.contains("FILEDIGESTALGO") ? "%{=FILEDIGESTALGO}" : "1");
        java.io.File raw = new java.io.File(file.getPath() + ".raw");
        java.io.File partial = new java.io.File(file.getPath() + ".partial");
        long count = 0;
        try
        {
            ProcessBuilder builder = new ProcessBuilder(rpm, "-qa", "--qf", format);
            builder.redirectOutput(raw);
            builder.redirectError(ProcessBuilder.Redirect.DISCARD);
            Process process = builder.start();
            if (process.waitFor(DUMP_TIMEOUT_MINUTES, TimeUnit.MINUTES) == false)
            {
                process.destroyForcibly();
                throw new IllegalStateException("rpm -qa took more than " + DUMP_TIMEOUT_MINUTES + " minutes listing its files");
            }
            java.util.Set<String> seen = new java.util.HashSet<String>();
            java.util.Map<String, String> links = new java.util.TreeMap<String, String>();
            try (java.io.BufferedReader reader = java.nio.file.Files.newBufferedReader(raw.toPath(), java.nio.charset.StandardCharsets.UTF_8);
                    java.io.Writer writer = new java.io.OutputStreamWriter(new java.util.zip.GZIPOutputStream(new java.io.FileOutputStream(partial), 1 << 16), java.nio.charset.StandardCharsets.UTF_8))
            {
                writer.write(PACKAGE_FILES_HEADER + "\t" + fingerprint + "\n");
                String line;
                while ((line = reader.readLine()) != null)
                {
                    String converted = packageFileLine(line);
                    if (converted == null || seen.add(converted.substring(0, converted.indexOf('\t', converted.indexOf('\t') + 1))) == false)
                    {
                        continue;
                    }
                    writer.write(converted);
                    writer.write('\n');
                    count++;
                    //a directory the database has as a symlink (/bin -> usr/bin): where its files really are
                    String[] fields = line.split("\t", -1);
                    if (fields[9].startsWith("120") && fields[0].startsWith("/"))
                    {
                        try
                        {
                            java.nio.file.Path path = java.nio.file.Path.of(fields[0]);
                            if (java.nio.file.Files.isSymbolicLink(path) && java.nio.file.Files.isDirectory(path))
                            {
                                links.put(fields[0], path.toRealPath().toString());
                            }
                        }
                        catch (Exception unreadable)
                        {
                            //not there, or not readable: nothing to map
                        }
                    }
                }
                for (java.util.Map.Entry<String, String> link : links.entrySet())
                {
                    writer.write(PACKAGE_FILES_LINK + "\t" + link.getKey() + "\t" + link.getValue() + "\n");
                }
            }
            java.nio.file.Files.move(partial.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            return count;
        }
        finally
        {
            raw.delete();
            partial.delete();
        }
    }

    /**
     * one line of rpm's as the dump has it - path, name-epoch:version-release.arch (no epoch if it hasn't one), header
     * digest, algorithm, digest, mode (permission bits), user, group, config, link target, verify flags, ghost - or
     * null for one that isn't a file's line
     */
    String packageFileLine(String line)
    {
        String[] fields = line.split("\t", -1);
        if (fields.length < 15 || fields[0].startsWith("/") == false)
        {
            return null;
        }
        String epoch = fields[2].matches("[0-9]+") ? fields[2] + ":" : "";
        String nevra = fields[1] + "-" + epoch + fields[3] + "-" + fields[4] + "." + fields[5];
        String header = fields[6].equals("(none)") ? "" : fields[6];
        String algorithm = fields[7].equals("(none)") ? "1" : fields[7];
        long flags = fields[12].matches("[0-9]+") ? Long.parseLong(fields[12]) : 0;
        String mode = fields[9].length() > 4 ? fields[9].substring(fields[9].length() - 4) : fields[9];
        String linkTo = fields[13].equals("(none)") ? "" : fields[13];
        //rpm prints them as a 32-bit number, signed or not (everything: -1 or 4294967295; not md5 size mtime: 4294967261)
        long verify = fields[14].matches("-?[0-9]+") ? Long.parseLong(fields[14]) : -1;
        String verifyFlags = (verify & 0xffffffffL) + "";
        return String.join("\t", fields[0], nevra, header, algorithm, fields[8], mode, fields[10], fields[11], ((flags & 1) != 0) + "", linkTo, verifyFlags, ((flags & 64) != 0) + "");
    }

    /**
     * whether this machine's packages give md5 digests for their files - EL6's do - so a scan here hashes with md5 too,
     * for the server to check them against. Asked of rpm once.
     */
    public boolean usesMd5Digests()
    {
        Boolean known = md5Digests;
        if (known != null)
        {
            return known;
        }
        boolean md5 = false;
        String rpm = rpm();
        if (rpm != null)
        {
            try
            {
                String tags = runToString(List.of(rpm, "--querytags")).toUpperCase();
                if (tags.contains("FILEDIGESTALGO") == false)
                {
                    md5 = true;
                }
                else
                {
                    //any installed package's: an EL6 distribution's are sha256, but packages from elsewhere (JPackage's) md5 -
                    //1, or no algorithm given for its files' digests (before rpm took sha256); a package without files is 0
                    for (String algorithm : runToString(List.of(rpm, "-qa", "--qf", "%|FILEDIGESTALGO?{%{FILEDIGESTALGO}}:{%|FILEDIGESTS?{1}:{0}|}|\\n")).split("\n"))
                    {
                        if (algorithm.trim().equals("1"))
                        {
                            md5 = true;
                            break;
                        }
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.INFO, "Couldn't ask rpm which digests its packages use; hashing with sha256 alone", exception);
            }
        }
        md5Digests = md5;
        return md5;
    }

    private String rpm()
    {
        for (String candidate : List.of("/usr/bin/rpm", "/bin/rpm"))
        {
            if (new java.io.File(candidate).canExecute())
            {
                return candidate;
            }
        }
        return null;
    }

    /** a short command's output (rpm's queries), failing on a non-zero exit */
    private String runToString(List<String> command) throws Exception
    {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Process process = builder.start();
        byte[] output = process.getInputStream().readAllBytes();
        if (process.waitFor(5, TimeUnit.MINUTES) == false)
        {
            process.destroyForcibly();
            throw new IllegalStateException(String.join(" ", command) + " took too long");
        }
        if (process.exitValue() != 0)
        {
            throw new IllegalStateException(String.join(" ", command) + " exited " + process.exitValue());
        }
        return new String(output, java.nio.charset.StandardCharsets.UTF_8);
    }
}
