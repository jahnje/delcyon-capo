package com.delcyon.capo.webapp.widgets;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.logging.Level;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.ListElement;
import com.delcyon.capo.integrity.PackageSignatures;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * Integrity > Package keys: the keys whose signatures on packages' headers are trusted here, and the keys a client has
 * (in /etc/pki/rpm-gpg), each with its fingerprint to check against what the distribution publishes before trusting it.
 * Nothing is trusted on a client's word.
 */
public class WPackageKeys extends WContainerWidget implements UserActions, ClientNames
{
    private static final String KEY_DIRECTORY = "/etc/pki/rpm-gpg";
    private static final long TIMEOUT = 60_000;
    private final WText message = new WText("", TextFormat.Plain);
    private final WContainerWidget trusted = new WContainerWidget();
    private final WComboBox client = new WComboBox();
    private final WContainerWidget found = new WContainerWidget();
    private List<String> clients = List.of();

    public WPackageKeys()
    {
        setMargin(10, Side.Top);
        WText about = new WText("A change whose file is just as its package's signed header has it - contents, mode, owner and group - can be approved without asking (the integrity policy's "
                + "<packages autoApprove>, on unless it says false). The header is fetched from the package's repository and its signature checked with these keys. Check a key's "
                + "fingerprint against the one its distribution publishes before trusting it.", TextFormat.Plain);
        about.setInline(false);
        addWidget(about);
        message.setInline(false);
        message.setMargin(8, Side.Top);
        message.setAttributeValue("style", "font-weight: bold;");
        addWidget(message);
        addWidget(heading("Trusted"));
        addWidget(trusted);
        addWidget(heading("Keys on a client"));
        WContainerWidget pick = new WContainerWidget();
        client.setAttributeValue("style", "width: auto; display: inline-block;");
        pick.addWidget(client);
        WPushButton look = new WPushButton("Show its keys");
        look.setMargin(6, Side.Left);
        look.clicked().addListener(this, this::showClientKeys);
        pick.addWidget(look);
        addWidget(pick);
        found.setMargin(8, Side.Top);
        addWidget(found);
    }

    private WText heading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: 600; margin: 14px 0 6px 0;");
        return heading;
    }

    private PackageSignatures signatures()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService().getPackageSignatures();
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    public void load()
    {
        trusted.clear();
        try
        {
            List<PackageSignatures.Key> keys = signatures().trustedKeys();
            if (keys.isEmpty())
            {
                trusted.addWidget(new WText("None yet: show a client's keys below and trust its distribution's.", TextFormat.Plain));
            }
            for (PackageSignatures.Key key : keys)
            {
                WPushButton stop = new WPushButton("Stop trusting");
                stop.clicked().addListener(this, () -> act(() -> signatures().untrust(key.fingerprint)));
                trusted.addWidget(row(key, "", stop));
            }
            String selected = client.getCurrentText().toString();
            clients = server().getReleaseService().listVisibleClients();
            client.clear();
            for (String clientID : clients)
            {
                client.addItem(nameOf(clientID));
            }
            for (int index = 0; index < client.getCount(); index++)
            {
                if (client.getItemText(index).toString().equals(selected))
                {
                    client.setCurrentIndex(index);
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't load the package keys", exception);
            message.setText("Couldn't load the package keys: " + exception.getMessage());
        }
    }

    /** a key as a block: who it says it is, its fingerprint in groups, where it came from, and a button */
    private WContainerWidget row(PackageSignatures.Key key, String from, WPushButton button)
    {
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: grid; grid-template-columns: 1fr max-content; gap: 2px 14px; align-items: center; padding: 6px 8px; border-bottom: 1px solid #e5e5e5;");
        WContainerWidget text = new WContainerWidget();
        WText who = new WText(key.userID.isEmpty() ? "(no user ID)" : key.userID, TextFormat.Plain);
        who.setInline(false);
        who.setAttributeValue("style", "font-weight: 600;");
        text.addWidget(who);
        WText fingerprint = new WText(key.spaced(), TextFormat.Plain);
        fingerprint.setInline(false);
        fingerprint.setAttributeValue("style", "font-family: monospace; font-size: 13px;");
        text.addWidget(fingerprint);
        if (from.isEmpty() == false || key.isUsable() == false)
        {
            WText note = new WText(from + (key.isUsable() ? "" : (from.isEmpty() ? "" : " - ") + "capo can't check signatures with this key (algorithm " + key.algorithm + "; RSA and DSA only - an Elgamal or other subkey is for encrypting, not signing)"), TextFormat.Plain);
            note.setInline(false);
            note.setAttributeValue("style", "color: #666666; font-size: 12px;");
            text.addWidget(note);
        }
        row.addWidget(text);
        if (button != null)
        {
            row.addWidget(button);
        }
        return row;
    }

    private void showClientKeys()
    {
        found.clear();
        int index = client.getCurrentIndex();
        if (index < 0 || index >= clients.size())
        {
            return;
        }
        String clientID = clients.get(index);
        try
        {
            Element listing = server().getOnDemandService().list(clientID, KEY_DIRECTORY, TIMEOUT);
            if (listing.hasAttribute(ListElement.Attributes.refused.toString()) || "false".equals(listing.getAttribute(ListElement.Attributes.exists.toString())))
            {
                found.addWidget(new WText(nameOf(clientID) + " has no " + KEY_DIRECTORY + " it will show", TextFormat.Plain));
                return;
            }
            java.util.Set<String> trustedFingerprints = new java.util.HashSet<String>();
            for (PackageSignatures.Key key : signatures().trustedKeys())
            {
                trustedFingerprints.add(key.fingerprint);
            }
            java.util.Set<String> shown = new java.util.HashSet<String>();
            //the keys its repositories name (gpgkey=): a file on it, or an address the server fetches itself
            for (String[] named : repositoryKeys(clientID))
            {
                try
                {
                    byte[] content = named[1].startsWith("file://") ? server().getOnDemandService().read(clientID, named[1].substring("file://".length()), 256 * 1024, TIMEOUT) : fetch(named[1]);
                    for (PackageSignatures.Key key : signatures().parseKeys(new String(content, StandardCharsets.UTF_8)))
                    {
                        if (shown.add(key.fingerprint))
                        {
                            found.addWidget(keyRow(key, "repository " + named[0] + ": " + named[1], trustedFingerprints));
                        }
                    }
                }
                catch (Exception exception)
                {
                    found.addWidget(new WText("repository " + named[0] + ": couldn't get " + named[1] + " - " + exception.getMessage(), TextFormat.Plain));
                }
            }
            NodeList entries = listing.getElementsByTagName(ListElement.ENTRY);
            for (int entry = 0; entry < entries.getLength(); entry++)
            {
                Element one = (Element) entries.item(entry);
                if ("file".equals(one.getAttribute(ListElement.Attributes.type.toString())) == false)
                {
                    continue;
                }
                String path = KEY_DIRECTORY + "/" + one.getAttribute(ListElement.Attributes.name.toString());
                byte[] content = server().getOnDemandService().read(clientID, path, 256 * 1024, TIMEOUT);
                for (PackageSignatures.Key key : signatures().parseKeys(new String(content, StandardCharsets.UTF_8)))
                {
                    if (shown.add(key.fingerprint) == false)
                    {
                        continue;
                    }
                    found.addWidget(keyRow(key, path, trustedFingerprints));
                }
            }
            if (shown.isEmpty())
            {
                found.addWidget(new WText("No keys in " + nameOf(clientID) + "'s " + KEY_DIRECTORY, TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            found.addWidget(new WText("Couldn't read " + nameOf(clientID) + "'s keys: " + exception.getMessage(), TextFormat.Plain));
        }
    }

    /** a key found, with Trust if it isn't yet */
    private WContainerWidget keyRow(PackageSignatures.Key key, String from, java.util.Set<String> trustedFingerprints)
    {
        WPushButton trust = null;
        if (trustedFingerprints.contains(key.fingerprint) == false && key.isUsable())
        {
            trust = new WPushButton("Trust");
            trust.clicked().addListener(this, () -> act(() -> signatures().trust(key)));
        }
        return row(key, from + (trustedFingerprints.contains(key.fingerprint) ? " - trusted" : ""), trust);
    }

    /** [repository, key address] for each gpgkey= in the client's /etc/yum.repos.d/*.repo */
    private List<String[]> repositoryKeys(String clientID) throws Exception
    {
        List<String[]> keys = new java.util.ArrayList<String[]>();
        Element listing = server().getOnDemandService().list(clientID, "/etc/yum.repos.d", TIMEOUT);
        NodeList entries = listing.getElementsByTagName(ListElement.ENTRY);
        java.util.Set<String> seen = new java.util.HashSet<String>();
        for (int entry = 0; entry < entries.getLength(); entry++)
        {
            String name = ((Element) entries.item(entry)).getAttribute(ListElement.Attributes.name.toString());
            if (name.endsWith(".repo") == false)
            {
                continue;
            }
            String text = new String(server().getOnDemandService().read(clientID, "/etc/yum.repos.d/" + name, 256 * 1024, TIMEOUT), StandardCharsets.UTF_8);
            String section = name;
            boolean inKeys = false;
            for (String line : text.split("\n"))
            {
                String trimmed = line.trim();
                if (trimmed.startsWith("[") && trimmed.endsWith("]"))
                {
                    section = trimmed.substring(1, trimmed.length() - 1);
                    inKeys = false;
                    continue;
                }
                String values;
                if (trimmed.startsWith("gpgkey"))
                {
                    values = trimmed.replaceFirst("^gpgkey\\s*=", "");
                    inKeys = true;
                }
                else if (inKeys && line.startsWith(" ") || inKeys && line.startsWith("\t"))
                {
                    //a list continued on the next lines
                    values = trimmed;
                }
                else
                {
                    inKeys = false;
                    continue;
                }
                for (String address : values.split("[\\s,]+"))
                {
                    //only the plain addresses: one with $releasever or the like isn't fetched
                    if ((address.startsWith("file:///") || address.startsWith("https://") || address.startsWith("http://")) && address.contains("$") == false && seen.add(address))
                    {
                        keys.add(new String[] { section, address });
                    }
                }
            }
        }
        return keys;
    }

    private byte[] fetch(String address) throws Exception
    {
        java.net.http.HttpClient http = java.net.http.HttpClient.newBuilder().followRedirects(java.net.http.HttpClient.Redirect.NORMAL).connectTimeout(java.time.Duration.ofSeconds(15)).build();
        java.net.http.HttpResponse<byte[]> response = http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create(address)).timeout(java.time.Duration.ofSeconds(30)).GET().build(), java.net.http.HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200)
        {
            throw new IllegalStateException("HTTP " + response.statusCode());
        }
        return response.body();
    }

    private void act(java.util.concurrent.Callable<String> action)
    {
        try
        {
            String said = action.call();
            logOutcome("package keys", said, null);
            message.setText(said);
        }
        catch (Exception exception)
        {
            logOutcome("package keys", null, exception);
            message.setText(exception.getMessage());
        }
        load();
        if (found.getCount() > 0)
        {
            showClientKeys();
        }
    }
}
