package com.delcyon.capo.webapp.servlets;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.logging.Level;

import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.PublicFiles;

/**
 * /public: the public files (the tree's "public") for anyone, no login - over https, and over the plain http port for
 * old machines. A folder is a page listing what's in it, each file with its size, date and SHA-256 to check a download
 * against; a file is itself, except that a shell script gets this server's values filled in (install-client.sh fetched
 * from http://server/public/ installs from http://server too).
 */
public class PublicServlet extends HttpServlet
{
    private static final long serialVersionUID = 1L;

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException
    {
        String path = request.getPathInfo() == null ? "" : request.getPathInfo();
        try
        {
            PublicFiles files = ((CapoServer) CapoApplication.getApplication()).getPublicFiles();
            ResourceDescriptor resource = files.find(path);
            if (resource == null || path.contains("/."))
            {
                response.sendError(HttpServletResponse.SC_NOT_FOUND, "There's no " + path + " in the public files");
                return;
            }
            if (files.isFolder(resource) || path.replaceAll("/", "").isEmpty())
            {
                if (path.endsWith("/") == false)
                {
                    response.sendRedirect(request.getContextPath() + "/public" + path + "/");
                    return;
                }
                index(files, path, response);
                return;
            }
            String name = path.substring(path.lastIndexOf('/') + 1);
            response.setContentType(type(name));
            response.setHeader("Cache-Control", "no-cache");
            try (InputStream content = files.open(path))
            {
                if (name.endsWith(".sh"))
                {
                    byte[] script = files.fill(new String(content.readAllBytes(), StandardCharsets.UTF_8), request.getScheme(), request.getServerName(), request.getServerPort()).getBytes(StandardCharsets.UTF_8);
                    response.setContentLength(script.length);
                    response.getOutputStream().write(script);
                }
                else
                {
                    content.transferTo(response.getOutputStream());
                }
            }
        }
        catch (IllegalArgumentException wrong)
        {
            response.sendError(HttpServletResponse.SC_NOT_FOUND, wrong.getMessage());
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't serve /public" + path, exception);
            response.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, exception.getMessage());
        }
    }

    private void index(PublicFiles files, String path, HttpServletResponse response) throws Exception
    {
        List<PublicFiles.Entry> entries = files.list(path);
        StringBuilder page = new StringBuilder();
        page.append("<!DOCTYPE html><html><head><meta charset='utf-8'><title>capo: /public").append(escape(path)).append("</title>")
                .append("<style>body{font-family:sans-serif;margin:20px;color:#222} table{border-collapse:collapse} td,th{padding:4px 14px 4px 0;text-align:left;vertical-align:top} th{border-bottom:1px solid #ccc} tr:nth-child(even) td{background:#f5f7f9} code{font-size:12px;color:#555} .size{text-align:right}</style></head><body>")
                .append("<h2>/public").append(escape(path)).append("</h2>");
        if (path.replaceAll("/", "").isEmpty() == false)
        {
            page.append("<p><a href='../'>&larr; up</a></p>");
        }
        page.append("<table><tr><th>Name</th><th class='size'>Size</th><th>Changed</th><th>SHA-256</th></tr>");
        SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        for (PublicFiles.Entry entry : entries)
        {
            String href = java.net.URLEncoder.encode(entry.name, StandardCharsets.UTF_8).replace("+", "%20") + (entry.folder ? "/" : "");
            page.append("<tr><td><a href='").append(href).append("'>").append(escape(entry.name)).append(entry.folder ? "/" : "").append("</a></td>");
            if (entry.folder)
            {
                page.append("<td></td><td></td><td></td></tr>");
            }
            else
            {
                page.append("<td class='size'>").append(size(entry.size)).append("</td><td>").append(entry.modified == 0 ? "" : format.format(new Date(entry.modified)))
                        .append("</td><td><code>").append(entry.name.endsWith(".sh") ? "(filled in for this server as it's fetched)" : files.sha256(entry)).append("</code></td></tr>");
            }
        }
        if (entries.isEmpty())
        {
            page.append("<tr><td colspan='4'>nothing here yet</td></tr>");
        }
        page.append("</table></body></html>");
        byte[] bytes = page.toString().getBytes(StandardCharsets.UTF_8);
        response.setContentType("text/html; charset=utf-8");
        response.setContentLength(bytes.length);
        response.getOutputStream().write(bytes);
    }

    private String type(String name)
    {
        String lower = name.toLowerCase();
        if (lower.endsWith(".sh"))
        {
            return "text/x-shellscript";
        }
        if (lower.endsWith(".rpm"))
        {
            return "application/x-rpm";
        }
        if (lower.endsWith(".txt") || lower.endsWith(".asc") || lower.endsWith(".md") || lower.endsWith(".repo") || lower.endsWith(".conf"))
        {
            return "text/plain; charset=utf-8";
        }
        if (lower.endsWith(".xml"))
        {
            return "application/xml";
        }
        if (lower.endsWith(".html"))
        {
            //served as text: a public file isn't a page on this server
            return "text/plain; charset=utf-8";
        }
        return "application/octet-stream";
    }

    private String size(long bytes)
    {
        return bytes < 1024 ? bytes + " B" : bytes < 1024 * 1024 ? String.format("%.1f KB", bytes / 1024.0) : bytes < 1024L * 1024 * 1024 ? String.format("%.1f MB", bytes / 1024.0 / 1024) : String.format("%.2f GB", bytes / 1024.0 / 1024 / 1024);
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;");
    }
}
