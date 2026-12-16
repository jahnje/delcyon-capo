package com.delcyon.capo.integrity;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * A scan, or a baseline: a zip of info.properties (when, which policy...), manifest.tsv (a {@link ScanEntry} line per
 * path, sorted) and content/&lt;path&gt; for each text file whose content was archived for diffs.
 */
public class ScanArchive
{
    public static final String INFO = "info.properties";
    public static final String MANIFEST = "manifest.tsv";
    public static final String CONTENT = "content";

    /** path -> entry, by path */
    public final TreeMap<String, ScanEntry> entries = new TreeMap<String, ScanEntry>();
    /** path -> archived content */
    public final Map<String, byte[]> content = new LinkedHashMap<String, byte[]>();
    public final Properties info = new Properties();

    public ScanArchive()
    {
    }

    /** reads a scan or baseline zip */
    public ScanArchive(byte[] zip) throws IOException
    {
        this(new ByteArrayInputStream(zip));
    }

    public ScanArchive(InputStream zip) throws IOException
    {
        try (ZipInputStream zipInputStream = new ZipInputStream(zip, StandardCharsets.UTF_8))
        {
            ZipEntry zipEntry;
            while ((zipEntry = zipInputStream.getNextEntry()) != null)
            {
                String name = zipEntry.getName();
                if (name.equals(INFO))
                {
                    info.load(new StringReader(new String(zipInputStream.readAllBytes(), StandardCharsets.UTF_8)));
                }
                else if (name.equals(MANIFEST))
                {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(zipInputStream, StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null)
                    {
                        if (line.isEmpty() == false && line.startsWith("path\t") == false)
                        {
                            ScanEntry entry = new ScanEntry(line);
                            entries.put(entry.path, entry);
                        }
                    }
                }
                else if (name.startsWith(CONTENT + "/"))
                {
                    content.put(name.substring(CONTENT.length()), zipInputStream.readAllBytes());
                }
            }
        }
    }

    public byte[] toBytes() throws IOException
    {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        write(bytes);
        return bytes.toByteArray();
    }

    public void write(OutputStream outputStream) throws IOException
    {
        try (ZipOutputStream zip = new ZipOutputStream(outputStream, StandardCharsets.UTF_8))
        {
            StringWriter infoText = new StringWriter();
            info.store(infoText, null);
            zip.putNextEntry(new ZipEntry(INFO));
            zip.write(infoText.toString().getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry(MANIFEST));
            zip.write((ScanEntry.HEADER + "\n").getBytes(StandardCharsets.UTF_8));
            for (ScanEntry entry : entries.values())
            {
                zip.write((entry.toLine() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            zip.closeEntry();
            for (Map.Entry<String, byte[]> archived : content.entrySet())
            {
                zip.putNextEntry(new ZipEntry(CONTENT + archived.getKey()));
                zip.write(archived.getValue());
                zip.closeEntry();
            }
        }
    }
}
