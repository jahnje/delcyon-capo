package com.delcyon.capo.webapp.widgets;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WEnvironment;
import eu.webtoolkit.jwt.WText;

/**
 * Documentation > Installing a client: the command that downloads and installs a client from this server, with this
 * server's address (as the browser reached it) filled in, and what its options do.
 */
public class WInstallDocumentation extends WContainerWidget
{
    public WInstallDocumentation()
    {
        setMargin(14);
        WEnvironment environment = WApplication.getInstance().getEnvironment();
        String host = environment.getHostName();
        String webURL = environment.getUrlScheme() + "://" + (host.endsWith(":443") ? host.substring(0, host.length() - 4) : host);
        heading("Installing a client", "font-size: 20px;");
        paragraph("Run this as root on the machine to bring in. It downloads the install script from this server, which installs Java 21 if it's missing (from the server's own packages), the server's default release of the client, and the capo-client service, and starts it. The client registers with the one-time password, then shows up under clients.");
        WText wget = command("");
        paragraph("Without wget:");
        WText curl = command("");
        paragraph("On a machine too old for current TLS (RHEL 6, Scientific Linux 6...), over plain http: everything it fetches then comes over http too. It registers over the client port, encrypted, as always.");
        WText http = command("");
        String bareHost = host.replaceFirst(":\\d+$", "");
        //the commands carry the password as it's set (and change with it); only an admin sees or sets it
        java.util.function.Consumer<String> fill = password -> {
            String otp = password.isEmpty() ? "<the one-time password in the server's log>" : password.replace("'", "'\\''");
            wget.setText("wget -qO- --no-check-certificate " + webURL + "/install/client.sh | sh -s -- --otp '" + otp + "'");
            curl.setText("curl -sk " + webURL + "/install/client.sh | sh -s -- --otp '" + otp + "'");
            http.setText("wget -qO- http://" + bareHost + "/public/install-client.sh | sh -s -- --otp '" + otp + "'");
        };
        boolean admin = false;
        try
        {
            admin = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).getSecurityService().actorIsAdmin();
        }
        catch (Exception exception)
        {
            //not an admin then
        }
        if (admin)
        {
            addWidget(new WClientRegistration(fill));
        }
        else
        {
            fill.accept("<the one-time password: ask an admin>");
            paragraph("The one-time password new clients register with is for admins to see and set (Admin > Client registration).", "color: #777;");
        }
        if (host.startsWith("localhost") || host.startsWith("127.") || host.startsWith("[::1]"))
        {
            paragraph("You're browsing this server as " + host + ": on another machine, use the address it reaches this server by instead.", "color: #8a6d3b; font-weight: bold;");
        }
        heading("Options", "font-size: 15px; margin-top: 14px;");
        option("--otp <password>", "the one-time password above (the server's CLIENT_VERIFICATION_PASSWORD), used once to register the machine");
        option("--dir <directory>", "where to install (default /opt/capo/client)");
        option("--no-service", "install only: no service set up or started (and root isn't needed if Java 21 is there); start it with <dir>/bin/capo-client.sh");
        option("--wait <seconds>", "how long to wait for the client to register and check in (default 120)");
        heading("Notes", "font-size: 15px; margin-top: 14px;");
        paragraph("Works on systemd machines (Alma, Rocky, RHEL 7 and later, Debian) and on RHEL 6. The server's certificate is self-signed, which is why the download doesn't check it; the client itself trusts the server by the key it gets when it registers.");
        paragraph("The install script, Java's package and anything else for new machines are the public files: the tree's public, also at /public/ (packages/ is what the script installs Java from). Plain http answers /public and /install only, on the server's PUBLIC_HTTP_PORT (80; 0 for none); anything else there goes to https. What comes over plain http can be changed on the way: /public/ lists each file's SHA-256 to check a download against.");
        paragraph("It checks it can reach this server's client port first (the web port can work while a firewall blocks that one, and it says so), and after starting the client follows its log until it has registered and checked in: connected, the one-time password refused, or not connected (exit 3, with the log's last lines).");
        paragraph("A new client's policy (<dir>/config/policy.xml) lets the server write anywhere but the never-read paths (secrets), so its files can be managed; lock it down there, or in a copy kept in the library. A policy already there (a reinstall) keeps everything it has and gets that write rule added if it hasn't got it; the old one is saved as policy.xml.before-install.");
        paragraph("Once it's in, it takes its release from the server (Release tab), and its OS tag (el9, el10...) from its /etc/os-release.");
    }

    private void heading(String text, String style)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-bottom: 6px; " + style);
        addWidget(heading);
    }

    private void paragraph(String text)
    {
        paragraph(text, "");
    }

    private void paragraph(String text, String style)
    {
        WText paragraph = new WText(text, TextFormat.Plain);
        paragraph.setInline(false);
        paragraph.setAttributeValue("style", "margin: 6px 0; max-width: 900px; " + style);
        addWidget(paragraph);
    }

    private WText command(String text)
    {
        WText command = new WText(text, TextFormat.Plain);
        command.setInline(false);
        command.setAttributeValue("style", "font-family: monospace; background: #f4f6f8; border: 1px solid #ddd; padding: 8px 10px; margin: 4px 0 10px 0; white-space: pre-wrap; word-break: break-all; user-select: all;");
        command.setToolTip("Click to select it all");
        addWidget(command);
        return command;
    }

    private void option(String name, String text)
    {
        WText option = new WText(name + "  -  " + text, TextFormat.Plain);
        option.setInline(false);
        option.setAttributeValue("style", "margin: 3px 0 3px 12px; font-family: monospace; font-size: 13px;");
        addWidget(option);
    }
}
