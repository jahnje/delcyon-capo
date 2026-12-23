package com.delcyon.capo.integrity;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.RSAPublicKeySpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * What the distributions signed, so a client's files can be checked against it rather than against the client's own
 * package database. For a package (name-version-release.arch) and where its repository has it, this fetches just the
 * rpm's header - by HTTP range, a few KB to a few hundred, not the package - checks the header's OpenPGP signature
 * against the keys trusted here, and reads the header's file list: each file's digest, mode, owner, group and flags,
 * as signed. Results are kept in the repository (one file a package), so each package is fetched once.
 * <p>
 * Keys are trusted by a person, here, after checking their fingerprints - never taken from a client on its word.
 * RSA keys, v3 and v4 signatures.
 */
public class PackageSignatures implements RepositoryDocuments
{
    public static final String KEYS = "repo:/integrity/package-keys";
    public static final String HEADERS = "repo:/integrity/package-headers";
    /** a header the repositories didn't have, or that didn't verify, is tried again after this */
    private static final long RETRY_MILLIS = 24L * 3600 * 1000;
    private static final int FIRST_FETCH = 32 * 1024;
    /** no header is bigger than this (the biggest are a few MB: kernel-modules, texlive) */
    private static final int MAXIMUM_HEADER = 32 * 1024 * 1024;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(15)).build();

    // ===================================== keys =====================================

    /** an OpenPGP public key (or subkey) */
    public static class Key
    {
        public final String fingerprint;
        /** the last 16 hex digits of the fingerprint: what a signature names */
        public final String keyID;
        public final String userID;
        public final int algorithm;
        final PublicKey publicKey;
        /** the armored block it came in, to keep */
        public final String armored;

        Key(String fingerprint, String userID, int algorithm, PublicKey publicKey, String armored)
        {
            this.fingerprint = fingerprint;
            this.keyID = fingerprint.substring(Math.max(0, fingerprint.length() - 16));
            this.userID = userID;
            this.algorithm = algorithm;
            this.publicKey = publicKey;
            this.armored = armored;
        }

        /** the fingerprint in groups of four, as gpg shows it */
        public String spaced()
        {
            StringBuilder spaced = new StringBuilder();
            for (int index = 0; index < fingerprint.length(); index += 4)
            {
                spaced.append(index == 0 ? "" : index == 20 ? "  " : " ").append(fingerprint, index, Math.min(fingerprint.length(), index + 4));
            }
            return spaced.toString();
        }

        public boolean isUsable()
        {
            return publicKey != null;
        }
    }

    /** the keys in an armored file (several blocks, subkeys too); a key it can't use is listed without a public key */
    public List<Key> parseKeys(String armoredText)
    {
        List<Key> keys = new ArrayList<Key>();
        String begin = "-----BEGIN PGP PUBLIC KEY BLOCK-----";
        String end = "-----END PGP PUBLIC KEY BLOCK-----";
        int at = armoredText.indexOf(begin);
        while (at >= 0)
        {
            int stop = armoredText.indexOf(end, at);
            if (stop < 0)
            {
                break;
            }
            String block = armoredText.substring(at, stop + end.length());
            keys.addAll(keysOf(dearmor(block), block));
            at = armoredText.indexOf(begin, stop);
        }
        return keys;
    }

    private byte[] dearmor(String block)
    {
        StringBuilder base64 = new StringBuilder();
        boolean body = false;
        for (String line : block.split("\r?\n"))
        {
            if (line.startsWith("-----"))
            {
                continue;
            }
            if (body == false)
            {
                //armor headers (Version: ...) end at a blank line; some blocks have none
                if (line.isBlank())
                {
                    body = true;
                    continue;
                }
                if (line.contains(": "))
                {
                    continue;
                }
                body = true;
            }
            if (line.startsWith("="))
            {
                //the checksum line
                continue;
            }
            base64.append(line.trim());
        }
        return Base64.getMimeDecoder().decode(base64.toString());
    }

    /** one packet: its tag and body */
    private static class Packet
    {
        final int tag;
        final byte[] body;

        Packet(int tag, byte[] body)
        {
            this.tag = tag;
            this.body = body;
        }
    }

    private List<Packet> packets(byte[] data)
    {
        List<Packet> packets = new ArrayList<Packet>();
        int index = 0;
        while (index < data.length)
        {
            int first = data[index++] & 0xff;
            if ((first & 0x80) == 0)
            {
                throw new IllegalArgumentException("not an OpenPGP packet at byte " + (index - 1));
            }
            int tag;
            long length;
            if ((first & 0x40) != 0)
            {
                tag = first & 0x3f;
                int octet = data[index++] & 0xff;
                if (octet < 192)
                {
                    length = octet;
                }
                else if (octet < 224)
                {
                    length = ((octet - 192) << 8) + (data[index++] & 0xff) + 192;
                }
                else if (octet == 255)
                {
                    length = ByteBuffer.wrap(data, index, 4).getInt() & 0xffffffffL;
                    index += 4;
                }
                else
                {
                    throw new IllegalArgumentException("partial lengths aren't used in keys or signatures");
                }
            }
            else
            {
                tag = (first >> 2) & 0x0f;
                switch (first & 3)
                {
                    case 0 -> length = data[index++] & 0xff;
                    case 1 -> {
                        length = ((data[index] & 0xff) << 8) | (data[index + 1] & 0xff);
                        index += 2;
                    }
                    case 2 -> {
                        length = ByteBuffer.wrap(data, index, 4).getInt() & 0xffffffffL;
                        index += 4;
                    }
                    default -> length = data.length - index;
                }
            }
            if (index + length > data.length)
            {
                throw new IllegalArgumentException("an OpenPGP packet runs past the end");
            }
            byte[] body = new byte[(int) length];
            System.arraycopy(data, index, body, 0, (int) length);
            packets.add(new Packet(tag, body));
            index += (int) length;
        }
        return packets;
    }

    private List<Key> keysOf(byte[] data, String armored)
    {
        List<Key> keys = new ArrayList<Key>();
        String userID = "";
        List<Object[]> found = new ArrayList<Object[]>();
        for (Packet packet : packets(data))
        {
            if (packet.tag == 13 && userID.isEmpty())
            {
                userID = new String(packet.body, StandardCharsets.UTF_8);
            }
            if ((packet.tag == 6 || packet.tag == 14) && packet.body.length > 6 && packet.body[0] == 4)
            {
                found.add(new Object[] { packet.body });
            }
        }
        for (Object[] one : found)
        {
            byte[] body = (byte[]) one[0];
            try
            {
                MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
                sha1.update(new byte[] { (byte) 0x99, (byte) (body.length >> 8), (byte) body.length });
                sha1.update(body);
                String fingerprint = HexFormat.of().withUpperCase().formatHex(sha1.digest());
                int algorithm = body[5] & 0xff;
                PublicKey publicKey = null;
                if (algorithm == 1 || algorithm == 3)
                {
                    int[] at = { 6 };
                    BigInteger modulus = mpi(body, at);
                    BigInteger exponent = mpi(body, at);
                    publicKey = KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(modulus, exponent));
                }
                else if (algorithm == 17)
                {
                    //DSA: p, q, g, y - older distributions' keys (Scientific Linux 6, CentOS 5)
                    int[] at = { 6 };
                    BigInteger p = mpi(body, at);
                    BigInteger q = mpi(body, at);
                    BigInteger g = mpi(body, at);
                    BigInteger y = mpi(body, at);
                    publicKey = KeyFactory.getInstance("DSA").generatePublic(new java.security.spec.DSAPublicKeySpec(y, p, q, g));
                }
                keys.add(new Key(fingerprint, userID, algorithm, publicKey, armored));
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(java.util.logging.Level.INFO, "Couldn't read an OpenPGP key: " + exception.getMessage());
            }
        }
        return keys;
    }

    private BigInteger mpi(byte[] data, int[] at)
    {
        int bits = ((data[at[0]] & 0xff) << 8) | (data[at[0] + 1] & 0xff);
        int bytes = (bits + 7) / 8;
        byte[] value = new byte[bytes];
        System.arraycopy(data, at[0] + 2, value, 0, bytes);
        at[0] += 2 + bytes;
        return new BigInteger(1, value);
    }

    /** the keys trusted here */
    public List<Key> trustedKeys() throws Exception
    {
        List<Key> keys = new ArrayList<Key>();
        if (exists(KEYS) == false)
        {
            return keys;
        }
        for (String name : childNames(KEYS))
        {
            byte[] content = readBytes(KEYS + "/" + name);
            if (content == null)
            {
                continue;
            }
            for (Key key : parseKeys(new String(content, StandardCharsets.UTF_8)))
            {
                if (name.startsWith(key.fingerprint))
                {
                    keys.add(key);
                }
            }
        }
        return keys;
    }

    /** trusts a key (its block kept, named by its fingerprint) */
    public String trust(Key key) throws Exception
    {
        if (key.isUsable() == false)
        {
            throw new IllegalArgumentException("capo can't check signatures made with this key (algorithm " + key.algorithm + "; RSA keys only)");
        }
        writeBytes(KEYS + "/" + key.fingerprint + ".asc", key.armored.getBytes(StandardCharsets.UTF_8));
        return "Trusting " + key.spaced() + (key.userID.isEmpty() ? "" : " - " + key.userID);
    }

    public String untrust(String fingerprint) throws Exception
    {
        delete(KEYS + "/" + fingerprint + ".asc");
        return "No longer trusting " + fingerprint;
    }

    // ===================================== headers =====================================

    /** one file as the signed header has it */
    public static class SignedFile
    {
        public final String digest;
        /** 8 sha256, 1 md5... */
        public final int algorithm;
        /** the permission bits, four octal digits */
        public final String mode;
        public final String owner;
        public final String group;
        public final boolean config;

        SignedFile(String digest, int algorithm, String mode, String owner, String group, boolean config)
        {
            this.digest = digest;
            this.algorithm = algorithm;
            this.mode = mode;
            this.owner = owner;
            this.group = group;
            this.config = config;
        }
    }

    /** a package's header as checked: verified (with which key), or why not */
    public static class Checked
    {
        public String nevra = "";
        public boolean verified;
        public String why = "";
        public String key = "";
        /** the SHA-256 of the header, as rpm's SHA256HEADER */
        public String headerDigest = "";
        public long time;
        public final Map<String, SignedFile> files = new LinkedHashMap<String, SignedFile>();
    }

    /** what's kept for a package, if it needn't be fetched again (verified, or tried lately); null otherwise */
    public Checked known(String nevra, String headerDigest) throws Exception
    {
        Checked kept = read(nevra);
        //tried lately - but not if it only failed for want of a key, which may be trusted now
        boolean recent = kept != null && System.currentTimeMillis() - kept.time < RETRY_MILLIS && kept.why.contains("isn't trusted here") == false;
        if (kept != null && (kept.verified || recent) && (headerDigest.isEmpty() || kept.headerDigest.isEmpty() || kept.headerDigest.equalsIgnoreCase(headerDigest)))
        {
            return kept;
        }
        return null;
    }

    /**
     * A package's signed header: from what's kept here, or fetched from url and checked. headerDigest is the client's
     * SHA256HEADER for it; a kept result with another digest is fetched again (a rebuild with the same name).
     */
    public Checked check(String nevra, String url, String headerDigest) throws Exception
    {
        Checked kept = read(nevra);
        //tried lately - but not if it only failed for want of a key, which may be trusted now
        boolean recent = kept != null && System.currentTimeMillis() - kept.time < RETRY_MILLIS && kept.why.contains("isn't trusted here") == false;
        if (kept != null && (kept.verified || recent) && (headerDigest.isEmpty() || kept.headerDigest.isEmpty() || kept.headerDigest.equalsIgnoreCase(headerDigest)))
        {
            return kept;
        }
        if (url == null || url.isEmpty())
        {
            if (kept != null)
            {
                return kept;
            }
            Checked missing = new Checked();
            missing.nevra = nevra;
            missing.why = "its repositories don't have this version any more";
            missing.time = System.currentTimeMillis();
            write(missing);
            return missing;
        }
        Checked checked = fetchAndCheck(nevra, url, trustedKeys());
        write(checked);
        return checked;
    }

    private Checked fetchAndCheck(String nevra, String url, List<Key> keys)
    {
        Checked checked = new Checked();
        checked.nevra = nevra;
        checked.time = System.currentTimeMillis();
        try
        {
            if (url.startsWith("http://") == false && url.startsWith("https://") == false)
            {
                checked.why = "its repository isn't one the server can reach (" + url.replaceAll("/[^/]*$", "/") + ")";
                return checked;
            }
            byte[] start = fetch(url, 0, FIRST_FETCH);
            //the lead (96 bytes), then the signature header, padded to 8, then the header
            int signatureStart = 96;
            int signatureLength = headerLength(start, signatureStart);
            int headerStart = signatureStart + signatureLength;
            headerStart += (8 - headerStart % 8) % 8;
            byte[] data = start;
            if (data.length < headerStart + 16)
            {
                data = more(url, data, headerStart + 16);
            }
            int headerLength = headerLength(data, headerStart);
            if (headerLength > MAXIMUM_HEADER)
            {
                throw new IllegalStateException("its header says it's " + headerLength + " bytes");
            }
            if (data.length < headerStart + headerLength)
            {
                data = more(url, data, headerStart + headerLength);
            }
            return checkPackageStart(nevra, data, keys);
        }
        catch (Exception exception)
        {
            checked.why = "couldn't fetch its header: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        return checked;
    }

    /** a package's start (lead, signature header, header - no more needed) checked against these keys */
    Checked checkPackageStart(String nevra, byte[] data, List<Key> keys)
    {
        Checked checked = new Checked();
        checked.nevra = nevra;
        checked.time = System.currentTimeMillis();
        try
        {
            int signatureStart = 96;
            int headerStart = signatureStart + headerLength(data, signatureStart);
            headerStart += (8 - headerStart % 8) % 8;
            int headerLength = headerLength(data, headerStart);
            byte[] header = new byte[headerLength];
            System.arraycopy(data, headerStart, header, 0, headerLength);
            checked.headerDigest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(header));
            Map<Integer, Object> signatureTags = tags(data, signatureStart, Map.of(268, true, 267, true));
            //the header's RSA signature, or its DSA one (older distributions')
            byte[] signature = (byte[]) (signatureTags.containsKey(268) ? signatureTags.get(268) : signatureTags.get(267));
            if (signature == null)
            {
                checked.why = "it isn't signed";
                return checked;
            }
            Map<Integer, Object> headerTags = tags(header, 0, null);
            String signedName = text(headerTags.get(1000)) + "-" + text(headerTags.get(1001)) + "-" + text(headerTags.get(1002)) + "." + (headerTags.containsKey(1044) ? text(headerTags.get(1022)) : "src");
            if (nevra.replaceFirst("-[0-9]+:", "-").equals(signedName) == false)
            {
                checked.why = "the repository gave " + signedName + " for it";
                return checked;
            }
            String key = verify(signature, header, keys);
            if (key.startsWith("!"))
            {
                checked.why = key.substring(1);
                return checked;
            }
            checked.key = key;
            readFiles(headerTags, checked);
            checked.verified = true;
            checked.why = "signed by " + key;
        }
        catch (Exception exception)
        {
            checked.why = "couldn't read its header: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage());
        }
        return checked;
    }

    public static final String ORIGINALS = "repo:/integrity/package-originals";
    /** a package bigger than this isn't fetched whole for one file */
    private static final long MAXIMUM_PACKAGE = 512L * 1024 * 1024;

    /**
     * A file as its package has it, to diff a changed file against: the whole package fetched from url, its header's
     * signature checked against the keys trusted here, the file taken from its payload, and its digest checked
     * against the signed one - so it's the distribution's file, not anything a client or a mirror says. Kept here
     * after the first time (by its signed digest).
     */
    public byte[] original(String nevra, String url, String path, long maximumBytes) throws Exception
    {
        Checked signed = read(nevra);
        SignedFile kept = signed == null ? null : signed.files.get(path);
        if (kept != null && kept.digest.isEmpty() == false && exists(ORIGINALS + "/" + kept.digest))
        {
            return readBytes(ORIGINALS + "/" + kept.digest);
        }
        if (url == null || (url.startsWith("http://") == false && url.startsWith("https://") == false))
        {
            throw new IllegalStateException("its repositories don't have " + nevra + " where the server can fetch it" + (url == null || url.isEmpty() ? "" : " (" + url.replaceAll("/[^/]*$", "/") + ")"));
        }
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMinutes(10)).GET().build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream body = response.body())
        {
            if (response.statusCode() != 200)
            {
                throw new IllegalStateException("HTTP " + response.statusCode() + " from " + url);
            }
            long length = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if (length > MAXIMUM_PACKAGE)
            {
                throw new IllegalStateException(nevra + " is " + (length >> 20) + " MB: too big to fetch for one file");
            }
            //the lead and both headers, then the payload
            ByteArrayOutputStream start = new ByteArrayOutputStream();
            start.write(body.readNBytes(96 + 16));
            int signatureLength = headerLength(start.toByteArray(), 96);
            start.write(body.readNBytes(96 + signatureLength - start.size()));
            int headerStart = 96 + signatureLength;
            headerStart += (8 - headerStart % 8) % 8;
            start.write(body.readNBytes(headerStart + 16 - start.size()));
            int headerLength = headerLength(start.toByteArray(), headerStart);
            if (headerLength > MAXIMUM_HEADER)
            {
                throw new IllegalStateException("its header says it's " + headerLength + " bytes");
            }
            start.write(body.readNBytes(headerStart + headerLength - start.size()));
            byte[] data = start.toByteArray();
            if (data.length < headerStart + headerLength)
            {
                throw new IllegalStateException("the package is shorter than its header says");
            }
            Checked checked = checkPackageStart(nevra, data, trustedKeys());
            if (checked.verified == false)
            {
                throw new IllegalStateException("its signature didn't check: " + checked.why);
            }
            SignedFile file = checked.files.get(path);
            if (file == null || file.digest.isEmpty())
            {
                throw new IllegalStateException(nevra + " has no " + path + " with a digest");
            }
            byte[] header = new byte[headerLength];
            System.arraycopy(data, headerStart, header, 0, headerLength);
            String compressor = text(tags(header, 0, Map.of(1125, true)).get(1125));
            byte[] content = fromPayload(payload(body, compressor), "." + path, maximumBytes);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance(file.algorithm == 1 ? "MD5" : file.algorithm == 2 ? "SHA-1" : file.algorithm == 10 ? "SHA-512" : "SHA-256").digest(content));
            if (digest.equalsIgnoreCase(file.digest) == false)
            {
                throw new IllegalStateException("the " + path + " in " + nevra + " doesn't match its signed digest");
            }
            writeBytes(ORIGINALS + "/" + file.digest, content);
            return content;
        }
    }

    /** the package's payload, uncompressed */
    private InputStream payload(InputStream compressed, String compressor) throws Exception
    {
        InputStream buffered = new java.io.BufferedInputStream(compressed, 1 << 16);
        return switch (compressor == null || compressor.isEmpty() ? "gzip" : compressor)
        {
            case "zstd" -> new com.github.luben.zstd.ZstdInputStream(buffered);
            case "xz" -> new org.tukaani.xz.XZInputStream(buffered);
            case "lzma" -> new org.tukaani.xz.LZMAInputStream(buffered);
            case "gzip" -> new java.util.zip.GZIPInputStream(buffered, 1 << 16);
            default -> throw new IllegalStateException("its payload is compressed with " + compressor + ", which capo can't read");
        };
    }

    /** one file from a cpio (newc) payload; its content is in the last of its hard links */
    byte[] fromPayload(InputStream cpio, String name, long maximumBytes) throws Exception
    {
        long at = 0;
        String inode = null;
        while (true)
        {
            byte[] intro = cpio.readNBytes(110);
            if (intro.length < 110)
            {
                break;
            }
            String text = new String(intro, StandardCharsets.US_ASCII);
            if (text.startsWith("070701") == false && text.startsWith("070702") == false)
            {
                throw new IllegalStateException("its payload isn't a cpio archive capo can read (" + text.substring(0, 6) + ")");
            }
            String entryInode = text.substring(6, 14);
            long size = Long.parseLong(text.substring(54, 62), 16);
            int nameSize = Integer.parseInt(text.substring(94, 102), 16);
            at += 110;
            byte[] nameBytes = cpio.readNBytes(nameSize);
            at += nameSize;
            String entry = new String(nameBytes, 0, Math.max(0, nameSize - 1), StandardCharsets.UTF_8);
            skip(cpio, (4 - at % 4) % 4);
            at += (4 - at % 4) % 4;
            if (entry.equals("TRAILER!!!"))
            {
                break;
            }
            boolean wanted = entry.equals(name) || (inode != null && inode.equals(entryInode));
            if (wanted && size > 0)
            {
                if (size > maximumBytes)
                {
                    throw new IllegalStateException(name.substring(1) + " is " + String.format("%,d", size) + " bytes in its package: too big to show");
                }
                return cpio.readNBytes((int) size);
            }
            if (entry.equals(name))
            {
                //a hard link: its content comes with a later link
                inode = entryInode;
            }
            skip(cpio, size);
            at += size;
            skip(cpio, (4 - at % 4) % 4);
            at += (4 - at % 4) % 4;
        }
        if (inode != null)
        {
            return new byte[0];
        }
        throw new IllegalStateException("its payload has no " + name.substring(1));
    }

    private void skip(InputStream inputStream, long count) throws Exception
    {
        inputStream.skipNBytes(count);
    }

    /** bytes from..to (exclusive) of a url; a server that ignores ranges is read only as far as needed */
    private byte[] fetch(String url, long from, long to) throws Exception
    {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(60)).header("Range", "bytes=" + from + "-" + (to - 1)).GET().build();
        HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream inputStream = response.body())
        {
            if (response.statusCode() != 206 && response.statusCode() != 200)
            {
                throw new IllegalStateException("HTTP " + response.statusCode() + " from " + url);
            }
            if (response.statusCode() == 200 && from > 0)
            {
                //the whole file: skip to where it was asked from
                inputStream.skipNBytes(from);
            }
            return inputStream.readNBytes((int) (to - from));
        }
    }

    private byte[] more(String url, byte[] have, int needed) throws Exception
    {
        byte[] rest = fetch(url, have.length, needed);
        ByteArrayOutputStream joined = new ByteArrayOutputStream(have.length + rest.length);
        joined.write(have);
        joined.write(rest);
        if (joined.size() < needed)
        {
            throw new IllegalStateException("the package is shorter than its header says");
        }
        return joined.toByteArray();
    }

    /** a header structure's whole length: 16-byte intro, 16 bytes an entry, then its data */
    private int headerLength(byte[] data, int at)
    {
        if (data.length < at + 16 || (data[at] & 0xff) != 0x8e || (data[at + 1] & 0xff) != 0xad || (data[at + 2] & 0xff) != 0xe8)
        {
            throw new IllegalArgumentException("not an rpm header");
        }
        ByteBuffer buffer = ByteBuffer.wrap(data, at + 8, 8);
        int entries = buffer.getInt();
        int size = buffer.getInt();
        if (entries < 0 || entries > 100000 || size < 0)
        {
            throw new IllegalArgumentException("an rpm header with " + entries + " entries");
        }
        return 16 + 16 * entries + size;
    }

    /** a header's tags (wanted: just those, null: all): ints as int[], strings as String or String[], binary as byte[] */
    private Map<Integer, Object> tags(byte[] data, int at, Map<Integer, Boolean> wanted)
    {
        Map<Integer, Object> tags = new LinkedHashMap<Integer, Object>();
        ByteBuffer buffer = ByteBuffer.wrap(data);
        int entries = buffer.getInt(at + 8);
        int store = at + 16 + 16 * entries;
        for (int entry = 0; entry < entries; entry++)
        {
            int index = at + 16 + 16 * entry;
            int tag = buffer.getInt(index);
            int type = buffer.getInt(index + 4);
            int offset = buffer.getInt(index + 8);
            int count = buffer.getInt(index + 12);
            if (wanted != null && wanted.containsKey(tag) == false)
            {
                continue;
            }
            int position = store + offset;
            switch (type)
            {
                case 3 -> {
                    int[] values = new int[count];
                    for (int one = 0; one < count; one++)
                    {
                        values[one] = buffer.getShort(position + 2 * one) & 0xffff;
                    }
                    tags.put(tag, values);
                }
                case 4 -> {
                    int[] values = new int[count];
                    for (int one = 0; one < count; one++)
                    {
                        values[one] = buffer.getInt(position + 4 * one);
                    }
                    tags.put(tag, values);
                }
                case 6, 8, 9 -> {
                    String[] values = new String[type == 6 ? 1 : count];
                    for (int one = 0; one < values.length; one++)
                    {
                        int end = position;
                        while (data[end] != 0)
                        {
                            end++;
                        }
                        values[one] = new String(data, position, end - position, StandardCharsets.UTF_8);
                        position = end + 1;
                    }
                    tags.put(tag, type == 6 ? values[0] : values);
                }
                case 7 -> {
                    byte[] value = new byte[count];
                    System.arraycopy(data, position, value, 0, count);
                    tags.put(tag, value);
                }
                default -> {
                    //chars and int8, int64: not needed
                }
            }
        }
        return tags;
    }

    private String text(Object value)
    {
        return value instanceof String ? (String) value : value instanceof String[] && ((String[]) value).length > 0 ? ((String[]) value)[0] : "";
    }

    private String[] strings(Object value)
    {
        return value instanceof String[] ? (String[]) value : new String[0];
    }

    private int[] ints(Object value)
    {
        return value instanceof int[] ? (int[]) value : new int[0];
    }

    /** the header's files: basenames under their directories, with digest, mode, owner, group, config */
    private void readFiles(Map<Integer, Object> tags, Checked checked)
    {
        String[] basenames = strings(tags.get(1117));
        String[] directories = strings(tags.get(1118));
        int[] directoryIndexes = ints(tags.get(1116));
        String[] digests = strings(tags.get(1035));
        int[] modes = ints(tags.get(1030));
        String[] owners = strings(tags.get(1039));
        String[] groups = strings(tags.get(1040));
        int[] flags = ints(tags.get(1037));
        int[] algorithm = ints(tags.get(5011));
        int digestAlgorithm = algorithm.length > 0 ? algorithm[0] : 1;
        for (int index = 0; index < basenames.length; index++)
        {
            String path = (index < directoryIndexes.length && directoryIndexes[index] < directories.length ? directories[directoryIndexes[index]] : "/") + basenames[index];
            checked.files.put(path, new SignedFile(index < digests.length ? digests[index] : "", digestAlgorithm, index < modes.length ? String.format("%04o", modes[index] & 07777) : "", index < owners.length ? owners[index] : "", index < groups.length ? groups[index] : "",
                    index < flags.length && (flags[index] & 1) != 0));
        }
    }

    /** checks an OpenPGP signature over data with the trusted keys: the key's fingerprint, or "!" and why not */
    private String verify(byte[] signaturePacket, byte[] data, List<Key> keys) throws Exception
    {
        List<Packet> packets = packets(signaturePacket);
        if (packets.isEmpty() || packets.get(0).tag != 2)
        {
            return "!its signature isn't an OpenPGP signature";
        }
        byte[] body = packets.get(0).body;
        int version = body[0] & 0xff;
        int algorithm;
        int hash;
        String issuer = "";
        byte[] hashedTrailer;
        int at;
        if (version == 4)
        {
            algorithm = body[2] & 0xff;
            hash = body[3] & 0xff;
            int hashedLength = ((body[4] & 0xff) << 8) | (body[5] & 0xff);
            issuer = issuer(body, 6, hashedLength);
            int unhashedAt = 6 + hashedLength;
            int unhashedLength = ((body[unhashedAt] & 0xff) << 8) | (body[unhashedAt + 1] & 0xff);
            if (issuer.isEmpty())
            {
                issuer = issuer(body, unhashedAt + 2, unhashedLength);
            }
            ByteArrayOutputStream trailer = new ByteArrayOutputStream();
            trailer.write(body, 0, 6 + hashedLength);
            trailer.write(new byte[] { 4, (byte) 0xff });
            trailer.write(ByteBuffer.allocate(4).putInt(6 + hashedLength).array());
            hashedTrailer = trailer.toByteArray();
            at = unhashedAt + 2 + unhashedLength + 2;
        }
        else if (version == 3)
        {
            hashedTrailer = new byte[5];
            System.arraycopy(body, 2, hashedTrailer, 0, 5);
            issuer = HexFormat.of().withUpperCase().formatHex(body, 7, 15);
            algorithm = body[15] & 0xff;
            hash = body[16] & 0xff;
            at = 19;
        }
        else
        {
            return "!its signature is OpenPGP version " + version + ", which capo can't check yet";
        }
        if (algorithm != 1 && algorithm != 3 && algorithm != 17)
        {
            return "!it's signed with an algorithm capo can't check (" + algorithm + ")";
        }
        String hashName = switch (hash)
        {
            case 2 -> "SHA1";
            case 8 -> "SHA256";
            case 9 -> "SHA384";
            case 10 -> "SHA512";
            case 11 -> "SHA224";
            default -> null;
        };
        if (hashName == null)
        {
            return "!its signature uses a hash capo doesn't know (" + hash + ")";
        }
        int[] position = { at };
        BigInteger value = mpi(body, position);
        //a DSA signature is two numbers, r and s
        BigInteger dsaS = algorithm == 17 ? mpi(body, position) : null;
        boolean namedKeyTrusted = false;
        for (Key key : keys)
        {
            if (key.isUsable() == false)
            {
                continue;
            }
            if (issuer.isEmpty() == false && issuer.endsWith(key.keyID) == false && key.fingerprint.endsWith(issuer) == false)
            {
                continue;
            }
            if ((algorithm == 17) != (key.algorithm == 17))
            {
                continue;
            }
            namedKeyTrusted = true;
            if (algorithm == 17)
            {
                Signature verifier = Signature.getInstance(hashName + "withDSA");
                verifier.initVerify(key.publicKey);
                verifier.update(data);
                verifier.update(hashedTrailer);
                if (verifier.verify(derSignature(value, dsaS)))
                {
                    return key.fingerprint;
                }
                continue;
            }
            java.security.interfaces.RSAPublicKey rsa = (java.security.interfaces.RSAPublicKey) key.publicKey;
            int size = (rsa.getModulus().bitLength() + 7) / 8;
            byte[] raw = value.toByteArray();
            byte[] padded = new byte[size];
            int copy = Math.min(raw.length, size);
            System.arraycopy(raw, raw.length - copy, padded, size - copy, copy);
            Signature verifier = Signature.getInstance(hashName + "withRSA");
            verifier.initVerify(key.publicKey);
            verifier.update(data);
            verifier.update(hashedTrailer);
            if (verifier.verify(padded))
            {
                return key.fingerprint;
            }
        }
        return namedKeyTrusted ? "!its signature doesn't verify - the header isn't what " + issuer + " signed" : "!it's signed by key " + (issuer.isEmpty() ? "(not named)" : issuer) + ", which isn't trusted here";
    }

    /** a DSA signature's r and s as Java takes them: DER, SEQUENCE { INTEGER r, INTEGER s } */
    private byte[] derSignature(BigInteger r, BigInteger s) throws Exception
    {
        ByteArrayOutputStream integers = new ByteArrayOutputStream();
        for (BigInteger number : new BigInteger[] { r, s })
        {
            byte[] bytes = number.toByteArray();
            integers.write(0x02);
            integers.write(bytes.length);
            integers.write(bytes);
        }
        ByteArrayOutputStream sequence = new ByteArrayOutputStream();
        sequence.write(0x30);
        sequence.write(integers.size());
        integers.writeTo(sequence);
        return sequence.toByteArray();
    }

    /** the issuer key ID (subpacket 16) or fingerprint (33) among signature subpackets */
    private String issuer(byte[] body, int from, int length)
    {
        int index = from;
        int end = from + length;
        while (index < end)
        {
            int octet = body[index++] & 0xff;
            int size;
            if (octet < 192)
            {
                size = octet;
            }
            else if (octet < 255)
            {
                size = ((octet - 192) << 8) + (body[index++] & 0xff) + 192;
            }
            else
            {
                size = ByteBuffer.wrap(body, index, 4).getInt();
                index += 4;
            }
            int type = body[index] & 0x7f;
            if (type == 16 && size >= 9)
            {
                return HexFormat.of().withUpperCase().formatHex(body, index + 1, index + 9);
            }
            if (type == 33 && size >= 22)
            {
                return HexFormat.of().withUpperCase().formatHex(body, index + 2, index + size);
            }
            index += size;
        }
        return "";
    }

    // ===================================== kept =====================================

    private String uri(String nevra)
    {
        return HEADERS + "/" + nevra.replaceAll("[^A-Za-z0-9._+~-]", "_") + ".xml";
    }

    private Checked read(String nevra) throws Exception
    {
        Document document = exists(uri(nevra)) ? readDocument(uri(nevra)) : null;
        if (document == null)
        {
            return null;
        }
        Element root = document.getDocumentElement();
        Checked checked = new Checked();
        checked.nevra = root.getAttribute("nevra");
        checked.verified = "true".equals(root.getAttribute("verified"));
        checked.why = root.getAttribute("why");
        checked.key = root.getAttribute("key");
        checked.headerDigest = root.getAttribute("headerDigest");
        checked.time = root.getAttribute("time").isEmpty() ? 0 : Long.parseLong(root.getAttribute("time"));
        NodeList files = root.getElementsByTagName("f");
        for (int index = 0; index < files.getLength(); index++)
        {
            Element file = (Element) files.item(index);
            checked.files.put(file.getAttribute("p"), new SignedFile(file.getAttribute("d"), file.getAttribute("a").isEmpty() ? 8 : Integer.parseInt(file.getAttribute("a")), file.getAttribute("m"), file.getAttribute("u"), file.getAttribute("g"), "1".equals(file.getAttribute("c"))));
        }
        return checked;
    }

    private void write(Checked checked) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element root = document.createElement("header");
        root.setAttribute("nevra", checked.nevra);
        root.setAttribute("verified", checked.verified + "");
        root.setAttribute("why", checked.why);
        root.setAttribute("key", checked.key);
        root.setAttribute("headerDigest", checked.headerDigest);
        root.setAttribute("time", checked.time + "");
        document.appendChild(root);
        for (Map.Entry<String, SignedFile> entry : checked.files.entrySet())
        {
            Element file = document.createElement("f");
            SignedFile signed = entry.getValue();
            file.setAttribute("p", entry.getKey());
            file.setAttribute("d", signed.digest);
            if (signed.algorithm != 8)
            {
                file.setAttribute("a", signed.algorithm + "");
            }
            file.setAttribute("m", signed.mode);
            file.setAttribute("u", signed.owner);
            file.setAttribute("g", signed.group);
            if (signed.config)
            {
                file.setAttribute("c", "1");
            }
            root.appendChild(file);
        }
        writeDocument(uri(checked.nevra), document);
    }
}
