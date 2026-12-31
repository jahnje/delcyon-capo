package com.delcyon.capo.integrity;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * One path in a scan: what the client recorded about it, and how its policy said to treat it (its criteria's
 * attributes, severity, auto-approval). A scan is a manifest of these, one tab-separated line each, so a scan says how
 * it's to be compared without the policy it was made with.
 */
public class ScanEntry
{
    /** the columns of a manifest line, in order */
    public static final String HEADER = "path\ttype\tmode\tuid\tgid\towner\tgroup\tsize\tmtime\tctime\tinode\tlinks\ttarget\tsha256\tcriteria\tattributes\tseverity\tflags\tmd5";

    public String path = "";
    /** file, directory, symlink, other */
    public String type = "";
    /** permission bits, octal (e.g. 0644) */
    public String mode = "";
    public String uid = "";
    public String gid = "";
    public String owner = "";
    public String group = "";
    public long size;
    /** ms */
    public long mtime;
    /** ms */
    public long ctime;
    public String inode = "";
    public int links;
    /** a symlink's target */
    public String target = "";
    /** "" when it wasn't hashed (not a file, a secret, or not in its criteria) */
    public String sha256 = "";
    /**
     * its MD5 as well, on a machine whose packages give md5 digests (EL6), so it can be checked against them; "" when
     * not. The manifest's last column: a reader from before it stops at flags.
     */
    public String md5 = "";
    public String criteria = "";
    /** the attributes its criteria compares */
    public Set<String> attributes = new LinkedHashSet<String>();
    public int severity;
    public boolean secret;
    public boolean autoApprove;
    public boolean growing;
    /** its text content is in the scan's archive */
    public boolean archived;

    public ScanEntry()
    {
    }

    /**
     * A file as it is now, described as a scan would: type, permissions, owner, size, times, inode, links, a symlink's
     * target and (for a file, when hash is true) its SHA-256. The policy's fields (criteria, severity...) are left for
     * whoever knows the policy.
     */
    public ScanEntry(java.nio.file.Path file, boolean hash) throws java.io.IOException
    {
        java.nio.file.attribute.BasicFileAttributes basic = java.nio.file.Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, java.nio.file.LinkOption.NOFOLLOW_LINKS);
        path = file.toString();
        type = basic.isSymbolicLink() ? "symlink" : basic.isDirectory() ? "directory" : basic.isRegularFile() ? "file" : "other";
        size = basic.isDirectory() ? 0 : basic.size();
        mtime = basic.lastModifiedTime().toMillis();
        try
        {
            java.util.Map<String, Object> unix = java.nio.file.Files.readAttributes(file, "unix:mode,uid,gid,owner,group,ctime,ino,nlink", java.nio.file.LinkOption.NOFOLLOW_LINKS);
            mode = String.format("%04o", ((Integer) unix.get("mode")) & 07777);
            uid = unix.get("uid") + "";
            gid = unix.get("gid") + "";
            owner = unix.get("owner") == null ? "" : ((java.security.Principal) unix.get("owner")).getName();
            group = unix.get("group") == null ? "" : ((java.security.Principal) unix.get("group")).getName();
            ctime = ((java.nio.file.attribute.FileTime) unix.get("ctime")).toMillis();
            inode = unix.get("ino") + "";
            links = (Integer) unix.get("nlink");
        }
        catch (UnsupportedOperationException | IllegalArgumentException exception)
        {
            //no unix view (not Linux): what the basic view has
        }
        if (basic.isSymbolicLink())
        {
            target = java.nio.file.Files.readSymbolicLink(file).toString();
        }
        else if (basic.isRegularFile() && hash)
        {
            try (java.io.InputStream inputStream = java.nio.file.Files.newInputStream(file))
            {
                java.security.MessageDigest digest = java.security.MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[1 << 16];
                int count;
                while ((count = inputStream.read(buffer)) >= 0)
                {
                    digest.update(buffer, 0, count);
                }
                sha256 = java.util.HexFormat.of().formatHex(digest.digest());
            }
            catch (java.security.NoSuchAlgorithmException noSuchAlgorithmException)
            {
                throw new java.io.IOException(noSuchAlgorithmException);
            }
        }
    }

    /** reads a manifest line */
    public ScanEntry(String line)
    {
        String[] fields = line.split("\t", -1);
        if (fields.length < 18)
        {
            throw new IllegalArgumentException("Not a scan line (" + fields.length + " fields): " + line);
        }
        path = unescape(fields[0]);
        type = fields[1];
        mode = fields[2];
        uid = fields[3];
        gid = fields[4];
        owner = unescape(fields[5]);
        group = unescape(fields[6]);
        size = parseLong(fields[7]);
        mtime = parseLong(fields[8]);
        ctime = parseLong(fields[9]);
        inode = fields[10];
        links = (int) parseLong(fields[11]);
        target = unescape(fields[12]);
        sha256 = fields[13];
        criteria = unescape(fields[14]);
        attributes = new LinkedHashSet<String>(fields[15].isEmpty() ? List.of() : Arrays.asList(fields[15].split(",")));
        severity = (int) parseLong(fields[16]);
        secret = fields[17].contains("S");
        autoApprove = fields[17].contains("A");
        growing = fields[17].contains("G");
        archived = fields[17].contains("C");
        md5 = fields.length > 18 ? fields[18] : "";
    }

    /** the manifest line */
    public String toLine()
    {
        return String.join("\t", escape(path), type, mode, uid, gid, escape(owner), escape(group), size + "", mtime + "", ctime + "", inode, links + "", escape(target), sha256, escape(criteria), String.join(",", attributes), severity + "",
                (secret ? "S" : "") + (autoApprove ? "A" : "") + (growing ? "G" : "") + (archived ? "C" : ""), md5);
    }

    /**
     * What differs from an earlier version of this path, by the attributes this entry's criteria compares. A growing
     * file may get bigger (its size, times and content then change freely), but not smaller.
     */
    public List<String> differences(ScanEntry before)
    {
        List<String> differences = new ArrayList<String>();
        for (String attribute : attributes)
        {
            String was = before.value(attribute);
            String now = value(attribute);
            if (was.equals(now))
            {
                continue;
            }
            if (growing && attribute.equals("size") && size >= before.size)
            {
                continue;
            }
            if (growing && (attribute.equals("mtime") || attribute.equals("ctime") || attribute.equals("sha256")))
            {
                continue;
            }
            //a hash only one side has (a file that became a secret, or one the client couldn't read) isn't a change
            if (attribute.equals("sha256") && (was.isEmpty() || now.isEmpty()))
            {
                continue;
            }
            differences.add(attribute.equals("size") && growing ? "size (shrank)" : attribute);
        }
        return differences;
    }

    /**
     * a change's now.* attributes - its digests, mode, owner, group and a symlink's target - as it is now, to set
     * beside what its package installed
     */
    public void setNow(org.w3c.dom.Element change)
    {
        change.setAttribute("now.sha256", sha256);
        if (md5.isEmpty() == false)
        {
            change.setAttribute("now.md5", md5);
        }
        change.setAttribute("now.mode", mode);
        change.setAttribute("now.owner", owner);
        change.setAttribute("now.group", group);
        if ("symlink".equals(type))
        {
            change.setAttribute("now.target", target);
        }
    }

    /** an attribute's value, as text */
    public String value(String attribute)
    {
        switch (attribute)
        {
            case "type":
                return type;
            case "mode":
                return mode;
            case "owner":
                return owner.isEmpty() ? uid : owner;
            case "group":
                return group.isEmpty() ? gid : group;
            case "size":
                return size + "";
            case "mtime":
                return mtime + "";
            case "ctime":
                return ctime + "";
            case "inode":
                return inode;
            case "links":
                return links + "";
            case "target":
                return target;
            case "sha256":
                return sha256;
            case "md5":
                return md5;
            default:
                return "";
        }
    }

    private long parseLong(String value)
    {
        return value.isEmpty() ? 0 : Long.parseLong(value);
    }

    /** tabs, newlines and backslashes in names */
    private String escape(String value)
    {
        return value.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "\\r");
    }

    private String unescape(String value)
    {
        if (value.indexOf('\\') < 0)
        {
            return value;
        }
        StringBuilder result = new StringBuilder();
        for (int index = 0; index < value.length(); index++)
        {
            char character = value.charAt(index);
            if (character == '\\' && index + 1 < value.length())
            {
                char next = value.charAt(++index);
                result.append(next == 't' ? '\t' : next == 'n' ? '\n' : next == 'r' ? '\r' : next);
            }
            else
            {
                result.append(character);
            }
        }
        return result.toString();
    }
}
