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
 * <li>/install/packages - the packages in the public files' packages/ folder (Java, and anything else a client needs),
 * one "md5 name" line each; /install/packages/&lt;name&gt; - one of them</li>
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

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        String path = request.getPathInfo() == null ? "" : request.getPathInfo();
        try
        {
            ReleaseService releaseService = ((CapoServer) CapoApplication.getApplication()).getReleaseService();
            if (path.equals("/client.sh"))
            {
                String script = publicFiles().fill(resource(SCRIPT), request.getScheme(), request.getServerName(), request.getServerPort());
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
                for (com.delcyon.capo.server.PublicFiles.Entry entry : publicFiles().list(com.delcyon.capo.server.PublicFiles.PACKAGES))
                {
                    if (entry.folder == false)
                    {
                        index.append(publicFiles().md5(entry)).append(' ').append(entry.name).append('\n');
                    }
                }
                send(response, "text/plain", index.toString().getBytes(StandardCharsets.UTF_8));
            }
            else if (path.startsWith("/packages/") && path.split("/").length == 3)
            {
                String name = path.split("/")[2];
                InputStream content = name.startsWith(".") ? null : publicFiles().open(com.delcyon.capo.server.PublicFiles.PACKAGES + "/" + name);
                if (content == null)
                {
                    response.sendError(HttpServletResponse.SC_NOT_FOUND);
                    return;
                }
                response.setContentType(name.endsWith(".rpm") ? "application/x-rpm" : "application/octet-stream");
                try (InputStream input = content)
                {
                    input.transferTo(response.getOutputStream());
                }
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
                send(response, "text/x-shellscript", publicFiles().fill(resource(POLICY_SCRIPT), request.getScheme(), request.getServerName(), request.getServerPort()).getBytes(StandardCharsets.UTF_8));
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

    private com.delcyon.capo.server.PublicFiles publicFiles()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPublicFiles();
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
