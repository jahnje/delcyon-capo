package com.delcyon.capo.webapp.servlets;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.logging.Level;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.Configuration.PREFERENCE;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.ReleaseService;

/**
 * Installs capo clients: everything a new machine needs, from this server, so one command does it -
 * <pre>wget -qO- --no-check-certificate https://&lt;server&gt;/install/client.sh | sh -s -- --otp '&lt;one-time password&gt;'</pre>
 * <ul>
 * <li>/install/client.sh - the install script, with this server's address, client port and default release filled in</li>
 * <li>/install/manifest - the default release's jars, one "md5 name" line each</li>
 * <li>/install/release/&lt;release&gt;/&lt;jar&gt; - one of a release's jars</li>
 * <li>/install/capo-client-launcher.sh - the launcher that runs the client and restarts it into new releases</li>
 * <li>/install/client-policy.xml - the policy a new client starts with (this server's default, whatever release it
 * installs)</li>
 * <li>/install/policy/&lt;client id&gt; - the policy kept for a client (clients/&lt;id&gt;/policy.xml, made when a task
 * is allowed for it), for a machine the server can't write to; /install/capo-client-policy.sh - the script that
 * fetches it, shows what changes and puts it in place (capo-client.sh policy update runs it)</li>
 * <li>/install/packages - the packages in the server's packages/ directory (Java, and anything else a client needs), one
 * "md5 name" line each; /install/packages/&lt;name&gt; - one of them</li>
 * </ul>
 * Nothing here is secret: a machine only becomes a client by registering with the server's one-time password. (A
 * client's kept policy says which paths it protects and which tasks it allows; it holds no secrets.)
 */
public class InstallServlet extends HttpServlet
{
    private static final long serialVersionUID = 1L;
    private static final String SCRIPT = "install/install-client.sh";
    private static final String LAUNCHER = "install/capo-client-launcher.sh";
    private static final String POLICY_SCRIPT = "install/capo-client-policy.sh";
    private static final String CLIENT_POLICY = "defaults/client_policy.xml";
    /** the server's directory of packages for new clients (the BellSoft Java rpm and the like) */
    public static final String PACKAGES = "packages";
    private static final Map<String, String> md5s = new java.util.concurrent.ConcurrentHashMap<String, String>();

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        String path = request.getPathInfo() == null ? "" : request.getPathInfo();
        try
        {
            ReleaseService releaseService = ((CapoServer) CapoApplication.getApplication()).getReleaseService();
            if (path.equals("/client.sh"))
            {
                String webURL = request.getScheme() + "://" + request.getServerName() + (request.getServerPort() == 443 ? "" : ":" + request.getServerPort());
                String script = resource(SCRIPT)
                        .replace("@@SERVER@@", request.getServerName())
                        .replace("@@WEB_URL@@", webURL)
                        .replace("@@PORT@@", CapoApplication.getConfiguration().getValue(PREFERENCE.PORT))
                        .replace("@@RELEASE@@", releaseService.getDefaultRelease());
                send(response, "text/x-shellscript", script.getBytes(StandardCharsets.UTF_8));
            }
            else if (path.equals("/manifest"))
            {
                String release = releaseService.getDefaultRelease();
                if (release.isEmpty())
                {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND, "There's no default release to install");
                    return;
                }
                StringBuilder manifest = new StringBuilder();
                for (Map.Entry<String, String> file : releaseService.getFiles(release).entrySet())
                {
                    manifest.append(file.getValue()).append(' ').append(file.getKey()).append('\n');
                }
                send(response, "text/plain", manifest.toString().getBytes(StandardCharsets.UTF_8));
            }
            else if (path.startsWith("/release/") && path.split("/").length == 4)
            {
                String[] parts = path.split("/");
                send(response, "application/java-archive", releaseService.readFile(parts[2], parts[3]));
            }
            else if (path.equals("/packages"))
            {
                //the packages a new client may need (Java above all), one "md5 name" line each
                StringBuilder index = new StringBuilder();
                File[] packages = packagesDirectory().listFiles(File::isFile);
                if (packages != null)
                {
                    java.util.Arrays.sort(packages);
                    for (File file : packages)
                    {
                        index.append(md5(file)).append(' ').append(file.getName()).append('\n');
                    }
                }
                send(response, "text/plain", index.toString().getBytes(StandardCharsets.UTF_8));
            }
            else if (path.startsWith("/packages/") && path.split("/").length == 3)
            {
                File file = new File(packagesDirectory(), path.split("/")[2]);
                if (file.isFile() == false || file.getName().startsWith("."))
                {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                    return;
                }
                response.setContentType(file.getName().endsWith(".rpm") ? "application/x-rpm" : "application/octet-stream");
                response.setContentLengthLong(file.length());
                java.nio.file.Files.copy(file.toPath(), response.getOutputStream());
            }
            else if (path.equals("/capo-client-launcher.sh"))
            {
                send(response, "text/x-shellscript", resource(LAUNCHER).getBytes(StandardCharsets.UTF_8));
            }
            else if (path.startsWith("/policy/") && path.split("/").length == 3)
            {
                byte[] policy = ((CapoServer) CapoApplication.getApplication()).getTaskService().desiredPolicy(path.split("/")[2]);
                if (policy == null)
                {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND, "There's no new policy for " + path.split("/")[2] + " - one is made when a task is allowed for it");
                    return;
                }
                send(response, "application/xml", policy);
            }
            else if (path.equals("/capo-client-policy.sh"))
            {
                String webURL = request.getScheme() + "://" + request.getServerName() + (request.getServerPort() == 443 ? "" : ":" + request.getServerPort());
                send(response, "text/x-shellscript", resource(POLICY_SCRIPT).replace("@@WEB_URL@@", webURL).getBytes(StandardCharsets.UTF_8));
            }
            else if (path.equals("/client-policy.xml"))
            {
                send(response, "application/xml", resource(CLIENT_POLICY).getBytes(StandardCharsets.UTF_8));
            }
            else
            {
                response.sendError(HttpServletResponse.SC_NOT_FOUND);
            }
        }
        catch (IllegalArgumentException illegalArgumentException)
        {
            response.sendError(HttpServletResponse.SC_NOT_FOUND, illegalArgumentException.getMessage());
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't serve /install" + path, exception);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, exception.getMessage());
        }
    }

    /** where the packages are: the server's capo directory's packages/ */
    private File packagesDirectory() throws Exception
    {
        return new File(new java.net.URI(CapoApplication.getDataManager().getResourceDirectory(PREFERENCE.CAPO_DIR.toString()).getResourceURI().getBaseURI()).getPath(), PACKAGES);
    }

    /** a package's MD5, worked out once per version of the file (they're big) */
    private String md5(File file) throws Exception
    {
        String key = file.getAbsolutePath() + ":" + file.length() + ":" + file.lastModified();
        String md5 = md5s.get(key);
        if (md5 == null)
        {
            java.security.MessageDigest messageDigest = java.security.MessageDigest.getInstance("MD5");
            try (InputStream inputStream = java.nio.file.Files.newInputStream(file.toPath()))
            {
                byte[] buffer = new byte[1 << 16];
                int count;
                while ((count = inputStream.read(buffer)) >= 0)
                {
                    messageDigest.update(buffer, 0, count);
                }
            }
            md5 = java.util.HexFormat.of().formatHex(messageDigest.digest());
            md5s.put(key, md5);
        }
        return md5;
    }

    private String resource(String name) throws IOException
    {
        try (InputStream inputStream = InstallServlet.class.getClassLoader().getResourceAsStream(name))
        {
            if (inputStream == null)
            {
                throw new IOException(name + " isn't in this build");
            }
            return new String(inputStream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private void send(HttpServletResponse response, String contentType, byte[] content) throws IOException
    {
        response.setContentType(contentType);
        response.setContentLength(content.length);
        response.getOutputStream().write(content);
    }
}
