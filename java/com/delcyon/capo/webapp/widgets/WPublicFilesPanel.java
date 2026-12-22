package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.Permission;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.PublicFiles;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WFileUpload;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * The tree's public, or a folder in it: what anyone can download at /public, with each file's link (http for old
 * machines, and https), size and SHA-256; uploading into it, a new folder, removing. Changing them takes Library >
 * Public files; seeing them, nothing (they're public).
 */
public class WPublicFilesPanel extends WContainerWidget
{
    private final WText heading = new WText("", TextFormat.UnsafeXHTML);
    private final WText message = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
    private final WContainerWidget changes = new WContainerWidget();
    private WFileUpload upload;
    private final WLineEdit folderName = new WLineEdit();
    /** the folder shown, under public, no leading / ("" is public itself) */
    private String folder = "";
    private String reallyRemove;

    public WPublicFilesPanel()
    {
        setMargin(12);
        setOverflow(eu.webtoolkit.jwt.Overflow.Auto);
        heading.setInline(false);
        addWidget(heading);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin: 6px 0;");
        addWidget(message);
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "max-width: 1300px;");
        addWidget(table);
        changes.setAttributeValue("style", "border: 1px solid #ddd; background: #fafbfc; padding: 8px 12px; max-width: 1300px;");
        addWidget(changes);
    }

    private PublicFiles files()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPublicFiles();
    }

    /** shows a folder, by its repository URI */
    public void setFolderURI(String uri)
    {
        try
        {
            String root = files().root();
            folder = uri.length() > root.length() ? uri.substring(root.length() + 1) : "";
        }
        catch (Exception exception)
        {
            folder = "";
        }
        reallyRemove = null;
        message.setText("");
    }

    /** whether a repository URI is public, or a folder in it */
    public boolean isPublicFolder(String uri)
    {
        try
        {
            String root = files().root();
            if (uri.equals(root))
            {
                return true;
            }
            if (uri.startsWith(root + "/") == false)
            {
                return false;
            }
            com.delcyon.capo.resourcemanager.ResourceDescriptor resource = files().find(uri.substring(root.length() + 1));
            return resource != null && files().isFolder(resource);
        }
        catch (Exception exception)
        {
            return false;
        }
    }

    public void load()
    {
        try
        {
            String host = WApplication.getInstance().getEnvironment().getHostName().replaceFirst(":\\d+$", "");
            String where = "/public/" + (folder.isEmpty() ? "" : folder + "/");
            heading.setText("<div style='font-weight: bold; font-size: 120%;'>" + escape(where) + "</div><div style='color: #666; margin: 4px 0;'>Anyone can download these, no login: <a href='http://" + escape(host) + where + "' target='_blank'>http://" + escape(host) + where
                    + "</a> (for old machines) or <a href='https://" + escape(host) + where + "' target='_blank'>https://" + escape(host) + where + "</a>. A shell script gets this server's address filled in as it's fetched; packages for new clients go in packages/. Check a download against its SHA-256.</div>");
            table.clear();
            String[] titles = { "Name", "Size", "SHA-256", "" };
            for (int column = 0; column < titles.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(titles[column], TextFormat.Plain));
            }
            boolean mayChange = ((CapoServer) CapoApplication.getApplication()).getSecurityService().actorMay(Permission.LIBRARY_PUBLIC, null);
            int row = 1;
            for (PublicFiles.Entry entry : files().list(folder))
            {
                String href = "/public/" + entry.path + (entry.folder ? "/" : "");
                table.getElementAt(row, 0).addWidget(new WText("<a href='" + escape(href) + "' target='_blank'>" + escape(entry.name) + (entry.folder ? "/" : "") + "</a>", TextFormat.UnsafeXHTML));
                table.getElementAt(row, 1).addWidget(new WText(entry.folder ? "" : size(entry.size), TextFormat.Plain));
                WText sha = new WText(entry.folder ? "" : entry.name.endsWith(".sh") ? "filled in as it's fetched" : files().sha256(entry), TextFormat.Plain);
                sha.setAttributeValue("style", "font-family: monospace; font-size: 12px; color: #555;");
                table.getElementAt(row, 2).addWidget(sha);
                if (mayChange && (folder + "/" + entry.name).equals("/" + PublicFiles.INSTALL_SCRIPT) == false)
                {
                    boolean really = entry.path.equals(reallyRemove);
                    WPushButton remove = new WPushButton(really ? "Really remove " + entry.name + (entry.folder ? " and all that's in it" : "") + "?" : "Remove");
                    if (really)
                    {
                        remove.addStyleClass("btn-danger");
                    }
                    remove.clicked().addListener(this, () -> remove(entry));
                    table.getElementAt(row, 3).addWidget(remove);
                }
                else if ((folder + "/" + entry.name).equals("/" + PublicFiles.INSTALL_SCRIPT))
                {
                    WText shipped = new WText("this release's, put back on each start", TextFormat.Plain);
                    shipped.setAttributeValue("style", "color: #888; font-size: 12px;");
                    table.getElementAt(row, 3).addWidget(shipped);
                }
                row++;
            }
            if (row == 1)
            {
                table.getElementAt(1, 0).addWidget(new WText("nothing here yet", TextFormat.Plain));
            }
            showChanges(mayChange);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't show the public files in " + folder, exception);
            message.setText("Couldn't show them: " + exception.getMessage());
        }
    }

    /** uploading and a new folder, for those who may */
    private void showChanges(boolean mayChange)
    {
        changes.clear();
        changes.setHidden(mayChange == false);
        if (mayChange == false)
        {
            return;
        }
        WContainerWidget uploadRow = new WContainerWidget();
        uploadRow.setAttributeValue("style", "display: flex; gap: 8px; align-items: center;");
        uploadRow.addWidget(new WText("Upload into /public/" + escape(folder.isEmpty() ? "" : folder + "/") + ":", TextFormat.UnsafeXHTML));
        upload = new WFileUpload();
        upload.changed().addListener(this, () -> {
            message.setText("Uploading " + upload.getClientFileName() + "...");
            upload.upload();
        });
        upload.uploaded().addListener(this, this::uploaded);
        upload.fileTooLarge().addListener(this, (Long size) -> message.setText("That's too big to upload here (" + size(size) + ")"));
        uploadRow.addWidget(upload);
        changes.addWidget(uploadRow);
        WContainerWidget folderRow = new WContainerWidget();
        folderRow.setAttributeValue("style", "display: flex; gap: 8px; align-items: center;");
        folderRow.setMargin(8, Side.Top);
        folderName.setPlaceholderText("new folder's name (el6, packages...)");
        folderName.setWidth(new WLength(260));
        folderRow.addWidget(folderName);
        WPushButton make = new WPushButton("New folder");
        make.clicked().addListener(this, () -> {
            String name = folderName.getText().trim();
            try
            {
                files().makeFolder(folder.isEmpty() ? name : folder + "/" + name);
                CapoApplication.logger.log(Level.INFO, actor() + ": made the public folder " + name + " in /public/" + folder);
                message.setText("Made " + name + "/");
                folderName.setText("");
            }
            catch (Exception exception)
            {
                message.setText("Couldn't make it: " + exception.getMessage());
            }
            load();
        });
        folderRow.addWidget(make);
        changes.addWidget(folderRow);
    }

    private void uploaded()
    {
        String name = upload.getClientFileName();
        name = name == null ? "" : name.replaceFirst(".*[/\\\\]", "");
        try
        {
            if (upload.getUploadedFiles().isEmpty() || name.isEmpty() || name.startsWith("."))
            {
                throw new IllegalArgumentException("nothing came, or it has no name");
            }
            String path = folder.isEmpty() ? name : folder + "/" + name;
            try (java.io.InputStream content = new java.io.FileInputStream(upload.getUploadedFiles().get(0).getSpoolFileName()))
            {
                files().save(path, content);
            }
            CapoApplication.logger.log(Level.INFO, actor() + ": put " + path + " in the public files");
            message.setText("Uploaded " + name);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't save the upload " + name, exception);
            message.setText("Couldn't upload " + name + ": " + exception.getMessage());
        }
        load();
    }

    private void remove(PublicFiles.Entry entry)
    {
        if (entry.path.equals(reallyRemove) == false)
        {
            reallyRemove = entry.path;
            load();
            return;
        }
        reallyRemove = null;
        try
        {
            files().delete(entry.path);
            CapoApplication.logger.log(Level.INFO, actor() + ": removed " + entry.path + " from the public files");
            message.setText("Removed " + entry.name);
        }
        catch (Exception exception)
        {
            message.setText("Couldn't remove it: " + exception.getMessage());
        }
        load();
    }

    private String actor()
    {
        return ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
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
