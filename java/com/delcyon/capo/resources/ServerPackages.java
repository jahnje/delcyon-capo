package com.delcyon.capo.resources;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.server.PublicFiles;

/**
 * The packages the server makes available itself: the rpms in its public files' packages/ (the BellSoft Java new
 * clients install, and whatever else is put there under Library > Public files). Each one's name, version, arch, vendor
 * and summary are read from its rpm header, so it shows among a client's available packages and in a policy's package
 * editor like a repository's. A client gets one by the install-server-package task: it fetches the file from the
 * server's /public, checks its SHA-256, and installs it with dnf or yum (its dependencies from its own repositories).
 */
public class ServerPackages
{
    /** what shows where a repository's name would: where it comes from */
    public static final String FROM = "capo server";
    /** the task that installs one on a client */
    public static final String TASK = "install-server-package";

    /** one rpm in packages/ */
    public record ServerPackage(String file, String path, long size, long modified, InstalledPackage info)
    {
        /** what a plan names it by, as a repository's would be: name-version-release.arch */
        public String nevra()
        {
            return info.nevra();
        }
    }

    private final PublicFiles publicFiles;
    /** headers read, by path, size and time: a file is read again only when it's changed */
    private final Map<String, InstalledPackage> headers = new ConcurrentHashMap<String, InstalledPackage>();

    public ServerPackages(PublicFiles publicFiles)
    {
        this.publicFiles = publicFiles;
    }

    /** every rpm in packages/ whose header could be read */
    public List<ServerPackage> list()
    {
        List<ServerPackage> packages = new ArrayList<ServerPackage>();
        try
        {
            for (PublicFiles.Entry entry : publicFiles.list(PublicFiles.PACKAGES))
            {
                if (entry.folder || entry.name.endsWith(".rpm") == false || entry.name.endsWith(".src.rpm"))
                {
                    continue;
                }
                String key = entry.path + ":" + entry.size + ":" + entry.modified + ":" + entry.md5;
                InstalledPackage info = headers.get(key);
                if (info == null)
                {
                    try (InputStream input = publicFiles.open(entry.path))
                    {
                        info = read(input, entry.path);
                    }
                    catch (Exception unreadable)
                    {
                        com.delcyon.capo.CapoApplication.logger.log(java.util.logging.Level.WARNING, "Public file " + entry.path + " isn't an rpm capo can read: " + unreadable.getMessage());
                        continue;
                    }
                    headers.put(key, info);
                }
                packages.add(new ServerPackage(entry.name, entry.path, entry.size, entry.modified, info));
            }
        }
        catch (Exception none)
        {
            //no packages/ folder: none
        }
        return packages;
    }

    /** those for a machine of this architecture (any, when it's ""): its own and noarch */
    public List<ServerPackage> forArch(String arch)
    {
        List<ServerPackage> packages = new ArrayList<ServerPackage>();
        for (ServerPackage serverPackage : list())
        {
            String its = serverPackage.info().arch;
            if (arch == null || arch.isEmpty() || its.isEmpty() || its.equals("noarch") || its.equals(arch))
            {
                packages.add(serverPackage);
            }
        }
        return packages;
    }

    /** the one a plan or policy means: by name, name-version, name-version-release or name-version-release.arch */
    public ServerPackage find(String wanted, String arch)
    {
        String name = wanted.trim();
        ServerPackage best = null;
        for (ServerPackage serverPackage : forArch(arch))
        {
            InstalledPackage info = serverPackage.info();
            String version = info.version + "-" + info.release;
            if (name.equals(info.name) || name.equals(info.name + "-" + info.version) || name.equals(info.name + "-" + version) || name.equals(info.nevra()) || name.equals(info.name + "-" + info.evr()) || name.equals(info.key()))
            {
                //the newest, when there are several of one name
                if (best == null || best.modified() < serverPackage.modified())
                {
                    best = serverPackage;
                }
            }
        }
        return best;
    }

    /** an rpm's header: its lead, its signature header (padded to 8 bytes), then the header with its tags */
    public InstalledPackage read(InputStream stream, String path) throws IOException
    {
        DataInputStream input = new DataInputStream(stream);
        byte[] lead = new byte[96];
        input.readFully(lead);
        if ((lead[0] & 0xff) != 0xed || (lead[1] & 0xff) != 0xab || (lead[2] & 0xff) != 0xee || (lead[3] & 0xff) != 0xdb)
        {
            throw new IOException(path + " isn't an rpm");
        }
        int signatureLength = headerLength(input, path);
        input.skipNBytes(signatureLength - 16 + (8 - signatureLength % 8) % 8);
        int indexCount = indexCount(input, path);
        int dataLength = input.readInt();
        int[][] index = new int[indexCount][];
        for (int entry = 0; entry < indexCount; entry++)
        {
            index[entry] = new int[] { input.readInt(), input.readInt(), input.readInt(), input.readInt() };
        }
        if (dataLength < 0 || dataLength > 64 * 1024 * 1024)
        {
            throw new IOException(path + "'s header says it's " + dataLength + " bytes");
        }
        byte[] data = new byte[dataLength];
        input.readFully(data);
        Map<Integer, String> tags = new HashMap<Integer, String>();
        for (int[] entry : index)
        {
            int tag = entry[0];
            int type = entry[1];
            int offset = entry[2];
            if (offset < 0 || offset >= data.length)
            {
                continue;
            }
            //strings (6), i18n strings (9, the first is the default) and an epoch's int32 (4)
            if (type == 6 || type == 9 || type == 8)
            {
                int end = offset;
                while (end < data.length && data[end] != 0)
                {
                    end++;
                }
                tags.putIfAbsent(tag, new String(data, offset, end - offset, StandardCharsets.UTF_8));
            }
            else if (type == 4 && offset + 4 <= data.length)
            {
                tags.putIfAbsent(tag, Integer.toString(((data[offset] & 0xff) << 24) | ((data[offset + 1] & 0xff) << 16) | ((data[offset + 2] & 0xff) << 8) | (data[offset + 3] & 0xff)));
            }
        }
        String name = tags.getOrDefault(1000, "");
        if (name.isEmpty())
        {
            throw new IOException(path + "'s header has no name");
        }
        String summary = tags.getOrDefault(1004, "").replace('\t', ' ').replace('\n', ' ');
        //name, epoch, version, release, arch, where it's from, no install time, summary - as a repository's search gives them
        return new InstalledPackage(String.join("\t", name, tags.getOrDefault(1003, ""), tags.getOrDefault(1001, ""), tags.getOrDefault(1002, ""), tags.getOrDefault(1022, ""), FROM, "0", summary));
    }

    /** a header's magic, then its index count and data length: its whole length, so it can be skipped */
    private int headerLength(DataInputStream input, String path) throws IOException
    {
        int count = indexCount(input, path);
        int dataLength = input.readInt();
        return 16 + count * 16 + dataLength;
    }

    private int indexCount(DataInputStream input, String path) throws IOException
    {
        byte[] magic = new byte[8];
        input.readFully(magic);
        if ((magic[0] & 0xff) != 0x8e || (magic[1] & 0xff) != 0xad || (magic[2] & 0xff) != 0xe8)
        {
            throw new IOException(path + " has no rpm header where one should be");
        }
        int count = input.readInt();
        if (count < 0 || count > 100000)
        {
            throw new IOException(path + "'s header says it has " + count + " entries");
        }
        return count;
    }
}
