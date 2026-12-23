package com.delcyon.capo.client;

import java.io.File;
import java.net.Inet4Address;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * What this machine is and how it's doing, found by reading - nothing is run: its hostname, OS and kernel, CPUs,
 * uptime and load (/proc), memory and swap (/proc/meminfo), its network interfaces with their MACs and addresses, and
 * its real disks (filesystems mounted from a /dev device) with their size and use. Each part that can't be read is
 * left out rather than stopping the rest.
 */
public class ClientFacts
{
    /** filesystems on a /dev device that aren't disks to watch: read-only images */
    private static final Set<String> NOT_DISKS = Set.of("squashfs", "iso9660", "udf");

    /** the facts, as children of parent: system, memory, interface (address), disk */
    public void gather(Element parent)
    {
        Document document = parent.getOwnerDocument();
        Element system = document.createElement("system");
        parent.appendChild(system);
        try
        {
            system.setAttribute("hostname", java.net.InetAddress.getLocalHost().getHostName());
        }
        catch (Exception exception)
        {
            //left out
        }
        system.setAttribute("os", osName());
        system.setAttribute("kernel", System.getProperty("os.version", ""));
        system.setAttribute("arch", System.getProperty("os.arch", ""));
        system.setAttribute("cpus", Runtime.getRuntime().availableProcessors() + "");
        String uptime = first("/proc/uptime");
        if (uptime.isEmpty() == false)
        {
            system.setAttribute("uptime", (long) Double.parseDouble(uptime.split("\\s+")[0]) + "");
        }
        String load = first("/proc/loadavg");
        if (load.isEmpty() == false)
        {
            String[] parts = load.split("\\s+");
            system.setAttribute("load1", parts[0]);
            system.setAttribute("load5", parts[1]);
            system.setAttribute("load15", parts[2]);
        }
        memory(parent);
        interfaces(parent);
        disks(parent);
    }

    private void memory(Element parent)
    {
        try
        {
            Element memory = parent.getOwnerDocument().createElement("memory");
            for (String line : Files.readAllLines(Path.of("/proc/meminfo")))
            {
                String[] parts = line.split(":?\\s+");
                if (parts.length >= 2 && List.of("MemTotal", "MemAvailable", "SwapTotal", "SwapFree").contains(parts[0]))
                {
                    //kB to bytes
                    String name = Character.toLowerCase(parts[0].charAt(0)) + parts[0].substring(1);
                    memory.setAttribute(name, Long.parseLong(parts[1]) * 1024 + "");
                }
            }
            parent.appendChild(memory);
        }
        catch (Exception exception)
        {
            //no /proc/meminfo
        }
    }

    private void interfaces(Element parent)
    {
        try
        {
            for (NetworkInterface networkInterface : Collections.list(NetworkInterface.getNetworkInterfaces()))
            {
                if (networkInterface.isLoopback())
                {
                    continue;
                }
                Element element = parent.getOwnerDocument().createElement("interface");
                element.setAttribute("name", networkInterface.getName());
                element.setAttribute("up", networkInterface.isUp() + "");
                byte[] hardware = networkInterface.getHardwareAddress();
                if (hardware != null && hardware.length > 0)
                {
                    StringBuilder mac = new StringBuilder();
                    for (byte part : hardware)
                    {
                        mac.append(mac.length() == 0 ? "" : ":").append(String.format("%02x", part));
                    }
                    element.setAttribute("mac", mac.toString());
                }
                //IPv4 first
                List<InterfaceAddress> addresses = new java.util.ArrayList<InterfaceAddress>(networkInterface.getInterfaceAddresses());
                addresses.sort((one, two) -> Boolean.compare(two.getAddress() instanceof Inet4Address, one.getAddress() instanceof Inet4Address));
                for (InterfaceAddress address : addresses)
                {
                    Element addressElement = parent.getOwnerDocument().createElement("address");
                    addressElement.setAttribute("ip", address.getAddress().getHostAddress().replaceAll("%.*$", ""));
                    addressElement.setAttribute("prefix", address.getNetworkPrefixLength() + "");
                    addressElement.setAttribute("family", address.getAddress() instanceof Inet4Address ? "ipv4" : "ipv6");
                    element.appendChild(addressElement);
                }
                if (element.hasAttribute("mac") || element.hasChildNodes())
                {
                    parent.appendChild(element);
                }
            }
        }
        catch (Exception exception)
        {
            //no interfaces to list
        }
    }

    /** filesystems mounted from a /dev device, each device once (its first mount) */
    private void disks(Element parent)
    {
        try
        {
            Set<String> devices = new LinkedHashSet<String>();
            for (String line : Files.readAllLines(Path.of("/proc/mounts"), StandardCharsets.UTF_8))
            {
                String[] parts = line.split("\\s+");
                if (parts.length < 3 || parts[0].startsWith("/dev/") == false || parts[0].startsWith("/dev/loop") || NOT_DISKS.contains(parts[2]) || devices.add(parts[0]) == false)
                {
                    continue;
                }
                String mount = parts[1].replace("\\040", " ");
                try
                {
                    FileStore store = Files.getFileStore(new File(mount).toPath());
                    Element disk = parent.getOwnerDocument().createElement("disk");
                    disk.setAttribute("device", parts[0]);
                    disk.setAttribute("mount", mount);
                    disk.setAttribute("type", parts[2]);
                    disk.setAttribute("size", store.getTotalSpace() + "");
                    disk.setAttribute("used", (store.getTotalSpace() - store.getUnallocatedSpace()) + "");
                    disk.setAttribute("available", store.getUsableSpace() + "");
                    parent.appendChild(disk);
                }
                catch (Exception exception)
                {
                    //a mount this user can't look at
                }
            }
        }
        catch (Exception exception)
        {
            //no /proc/mounts
        }
    }

    private String osName()
    {
        try
        {
            for (String line : Files.readAllLines(Path.of(new File("/etc/os-release").isFile() ? "/etc/os-release" : "/usr/lib/os-release")))
            {
                if (line.startsWith("PRETTY_NAME="))
                {
                    return line.substring("PRETTY_NAME=".length()).replaceAll("^[\"']|[\"']$", "");
                }
            }
        }
        catch (Exception exception)
        {
            //no os-release (EL6 and older): /etc/redhat-release's line, "Scientific Linux release 6.7 (Carbon)"
            for (String path : List.of("/etc/redhat-release", "/etc/system-release"))
            {
                try
                {
                    String line = Files.readAllLines(Path.of(path)).get(0).trim();
                    if (line.isEmpty() == false)
                    {
                        return line;
                    }
                }
                catch (Exception notThere)
                {
                    //not this one
                }
            }
        }
        return System.getProperty("os.name", "");
    }

    private String first(String path)
    {
        try
        {
            return Files.readAllLines(Path.of(path)).get(0).trim();
        }
        catch (Exception exception)
        {
            return "";
        }
    }
}
