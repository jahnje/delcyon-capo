package com.delcyon.capo.security;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;

/**
 * Secrets that are set but never read back: a GRUB password, an account's SSH keys, anything else a task needs. Who
 * has Library > Vault (an admin has everything) sets and replaces them; nobody - an admin, the API, this server's
 * pages - can see one again: only its name, kind, who set it and when, and a fingerprint to tell two settings apart.
 * A task uses one as @@vault:name@@ in a step: the client gets it in the step's environment (CAPO_VAULT_NAME), the
 * command keeps $CAPO_VAULT_NAME, and what the step writes has the value blanked out. A GRUB password is kept only as
 * GRUB's PBKDF2 hash. Entries are AES-GCM encrypted in vault.xml, with the key in vault.key (both 0600, in the server's
 * config directory, outside the repository).
 */
public class VaultService implements Secured
{
    /** a vault entry's name: lower case, as it's written in @@vault:name@@ */
    public static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    /** a step's use of an entry */
    public static final Pattern USE = Pattern.compile("@@vault:([a-z0-9][a-z0-9._-]*)@@");
    public static final List<String> KINDS = List.of("grub-password", "ssh-keys", "secret");

    /** an entry as it may be seen: everything but its value */
    public record Entry(String name, String kind, String account, String by, long at, String fingerprint, String description) {}

    private final File store;
    private final File keyFile;
    private final SecureRandom random = new SecureRandom();

    public VaultService(File configDirectory)
    {
        store = new File(configDirectory, "vault.xml");
        keyFile = new File(configDirectory, "vault.key");
    }

    /** the entries, without their values (anyone who may see the server sees what's there, not what it is) */
    public synchronized List<Entry> list() throws Exception
    {
        List<Entry> entries = new ArrayList<Entry>();
        for (Element element : elements(read()))
        {
            entries.add(entry(element));
        }
        return entries;
    }

    /**
     * Sets (or replaces) an entry. kind: grub-password (the value is the password; only its GRUB hash is kept),
     * ssh-keys (an authorized_keys file's lines, for account) or secret. Needs Library > Vault.
     */
    public synchronized Entry set(String name, String kind, String account, String value, String description, String by) throws Exception
    {
        require(Permission.VAULT, null);
        if ("ssh-keys".equals(kind))
        {
            //the ssh-keys task finds an account's keys by this name
            name = name == null || name.isBlank() ? "ssh-" + account : name;
            if (name.equals("ssh-" + account) == false)
            {
                throw new IllegalArgumentException("An account's SSH keys are the entry ssh-<account>: ssh-" + account + ", not " + name);
            }
        }
        if (name == null || NAME.matcher(name).matches() == false)
        {
            throw new IllegalArgumentException("A vault entry's name is lower case letters, digits, '.', '_' and '-': " + name);
        }
        if (KINDS.contains(kind) == false)
        {
            throw new IllegalArgumentException("A vault entry is one of " + KINDS + ", not " + kind);
        }
        if (value == null || value.isEmpty())
        {
            throw new IllegalArgumentException("A vault entry needs a value");
        }
        if (kind.equals("ssh-keys"))
        {
            if (account == null || account.matches("[a-z_][a-z0-9_.-]*") == false)
            {
                throw new IllegalArgumentException("SSH keys are for an account (a user name): " + account);
            }
            value = sshKeys(value);
        }
        else
        {
            account = "";
        }
        if (kind.equals("grub-password"))
        {
            value = grubHash(value);
        }
        Document document = read();
        Element element = null;
        for (Element existing : elements(document))
        {
            if (existing.getAttribute("name").equals(name))
            {
                element = existing;
            }
        }
        if (element == null)
        {
            element = document.createElement("entry");
            document.getDocumentElement().appendChild(element);
        }
        byte[] iv = new byte[12];
        random.nextBytes(iv);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, iv));
        cipher.updateAAD(name.getBytes(StandardCharsets.UTF_8));
        byte[] sealed = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
        element.setAttribute("name", name);
        element.setAttribute("kind", kind);
        element.setAttribute("account", account);
        element.setAttribute("by", by == null ? "" : by);
        element.setAttribute("at", System.currentTimeMillis() + "");
        element.setAttribute("fingerprint", fingerprint(value));
        element.setAttribute("description", description == null ? "" : description);
        element.setAttribute("iv", Base64.getEncoder().encodeToString(iv));
        element.setAttribute("data", Base64.getEncoder().encodeToString(sealed));
        write(document);
        log("Vault: " + name + " (" + kind + (account.isEmpty() ? "" : " for " + account) + ") set by " + by);
        return entry(element);
    }

    /** takes an entry out. Needs Library > Vault */
    public synchronized void remove(String name, String by) throws Exception
    {
        require(Permission.VAULT, null);
        Document document = read();
        for (Element existing : elements(document))
        {
            if (existing.getAttribute("name").equals(name))
            {
                existing.getParentNode().removeChild(existing);
                write(document);
                log("Vault: " + name + " taken out by " + by);
                return;
            }
        }
        throw new IllegalArgumentException("There's no vault entry " + name);
    }

    /**
     * Puts the entries a run's steps use into their environment: each @@vault:name@@ in a step's exec becomes
     * $CAPO_VAULT_NAME, with an &lt;env&gt; child carrying the value, and a first line that stops the step if the client
     * didn't set it (a release from before the vault). Names with no entry go in missing as vault:name. Only for
     * runs: the elements go to the client and nowhere else.
     */
    public synchronized void attach(List<Element> steps, Set<String> missing) throws Exception
    {
        Map<String, String> values = null;
        for (Element step : steps)
        {
            String exec = step.getAttribute("exec");
            Matcher matcher = USE.matcher(exec);
            Set<String> used = new LinkedHashSet<String>();
            StringBuilder replaced = new StringBuilder();
            while (matcher.find())
            {
                used.add(matcher.group(1));
                matcher.appendReplacement(replaced, Matcher.quoteReplacement("$" + variable(matcher.group(1))));
            }
            matcher.appendTail(replaced);
            if (used.isEmpty())
            {
                continue;
            }
            if (values == null)
            {
                values = open();
            }
            StringBuilder guard = new StringBuilder();
            for (String name : used)
            {
                if (values.containsKey(name) == false)
                {
                    missing.add("vault:" + name);
                    continue;
                }
                Element env = step.getOwnerDocument().createElement("env");
                env.setAttribute("name", variable(name));
                env.setAttribute("value", values.get(name));
                step.appendChild(env);
                guard.append("[ -n \"${").append(variable(name)).append("+x}\" ] || { echo 'this client release is from before the vault: update it'; exit 1; }\n");
            }
            step.setAttribute("exec", guard + replaced.toString());
        }
    }

    /** the environment variable a step gets an entry in */
    public String variable(String name)
    {
        return "CAPO_VAULT_" + name.toUpperCase().replaceAll("[^A-Z0-9]", "_");
    }

    // ------------------------------------------------------------------ inside

    /** every entry's value: for attach alone */
    private Map<String, String> open() throws Exception
    {
        Map<String, String> values = new LinkedHashMap<String, String>();
        for (Element element : elements(read()))
        {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key(), "AES"), new GCMParameterSpec(128, Base64.getDecoder().decode(element.getAttribute("iv"))));
            cipher.updateAAD(element.getAttribute("name").getBytes(StandardCharsets.UTF_8));
            values.put(element.getAttribute("name"), new String(cipher.doFinal(Base64.getDecoder().decode(element.getAttribute("data"))), StandardCharsets.UTF_8));
        }
        return values;
    }

    private Entry entry(Element element)
    {
        long at = element.getAttribute("at").isEmpty() ? 0 : Long.parseLong(element.getAttribute("at"));
        return new Entry(element.getAttribute("name"), element.getAttribute("kind"), element.getAttribute("account"), element.getAttribute("by"), at, element.getAttribute("fingerprint"), element.getAttribute("description"));
    }

    /** GRUB's password_pbkdf2 form of a password: grub.pbkdf2.sha512.10000.SALT.HASH, as grub2-mkpasswd-pbkdf2 makes it */
    public String grubHash(String password) throws Exception
    {
        byte[] salt = new byte[64];
        random.nextBytes(salt);
        PBEKeySpec spec = new PBEKeySpec(password.toCharArray(), salt, 10000, 64 * 8);
        byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA512").generateSecret(spec).getEncoded();
        spec.clearPassword();
        return "grub.pbkdf2.sha512.10000." + HexFormat.of().withUpperCase().formatHex(salt) + "." + HexFormat.of().withUpperCase().formatHex(hash);
    }

    /** authorized_keys lines: each a key (type, base64, comment), blank lines and comments dropped */
    private String sshKeys(String text)
    {
        List<String> keys = new ArrayList<String>();
        for (String line : text.split("\\r?\\n"))
        {
            line = line.trim();
            if (line.isEmpty() || line.startsWith("#"))
            {
                continue;
            }
            if (line.matches("(\\S+ )?(ssh-(rsa|ed25519|dss)|ecdsa-sha2-nistp(256|384|521)|sk-(ssh-ed25519|ecdsa-sha2-nistp256)@openssh\\.com) [A-Za-z0-9+/=]+( .*)?") == false)
            {
                throw new IllegalArgumentException("Not an SSH public key line: " + (line.length() > 40 ? line.substring(0, 40) + "..." : line));
            }
            keys.add(line);
        }
        if (keys.isEmpty())
        {
            throw new IllegalArgumentException("No SSH public keys in it");
        }
        return String.join("\n", keys) + "\n";
    }

    /** an HMAC of the value with the vault's key: the same value gives the same fingerprint here, and nothing to guess at elsewhere */
    private String fingerprint(String value) throws Exception
    {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key(), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8))).substring(0, 12);
    }

    private byte[] key() throws Exception
    {
        if (keyFile.exists() == false)
        {
            byte[] key = new byte[32];
            random.nextBytes(key);
            writePrivate(keyFile, Base64.getEncoder().encode(key));
        }
        return Base64.getDecoder().decode(new String(Files.readAllBytes(keyFile.toPath()), StandardCharsets.US_ASCII).trim());
    }

    /** who set or took out what (never a value), where there's a log: not in a test */
    private void log(String said)
    {
        if (CapoApplication.logger != null)
        {
            CapoApplication.logger.info(said);
        }
    }

    /** its own parser: no DTDs, no outside entities */
    private javax.xml.parsers.DocumentBuilder builder() throws Exception
    {
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setExpandEntityReferences(false);
        return factory.newDocumentBuilder();
    }

    private Document read() throws Exception
    {
        if (store.exists() == false)
        {
            Document document = builder().newDocument();
            document.appendChild(document.createElement("vault"));
            return document;
        }
        return builder().parse(store);
    }

    private List<Element> elements(Document document)
    {
        List<Element> elements = new ArrayList<Element>();
        NodeList nodes = document.getDocumentElement().getElementsByTagName("entry");
        for (int index = 0; index < nodes.getLength(); index++)
        {
            elements.add((Element) nodes.item(index));
        }
        return elements;
    }

    private void write(Document document) throws Exception
    {
        java.io.StringWriter text = new java.io.StringWriter();
        javax.xml.transform.Transformer transformer = javax.xml.transform.TransformerFactory.newDefaultInstance().newTransformer();
        transformer.setOutputProperty(javax.xml.transform.OutputKeys.INDENT, "yes");
        transformer.transform(new javax.xml.transform.dom.DOMSource(document), new javax.xml.transform.stream.StreamResult(text));
        writePrivate(store, text.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** written whole, 0600 from the start */
    private void writePrivate(File file, byte[] content) throws Exception
    {
        file.getParentFile().mkdirs();
        File temporary = new File(file.getParentFile(), "." + file.getName() + ".new");
        Files.deleteIfExists(temporary.toPath());
        try
        {
            Files.createFile(temporary.toPath(), PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        catch (UnsupportedOperationException notPosix)
        {
            Files.createFile(temporary.toPath());
        }
        Files.write(temporary.toPath(), content);
        Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
