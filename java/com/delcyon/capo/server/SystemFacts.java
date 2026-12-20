package com.delcyon.capo.server;

import java.util.ArrayList;
import java.util.List;

import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * A client's facts as last reported (its client:facts answer, kept as clients/&lt;id&gt;/health/system.xml): what the
 * machine is - hostname, OS, kernel, CPUs, interfaces with MACs and addresses - and how it's doing - uptime, load,
 * memory, its disks' use. Numbers left out are -1.
 */
public class SystemFacts
{
    public long time;
    public String hostname = "";
    public String os = "";
    public String kernel = "";
    public String arch = "";
    public int cpus = -1;
    /** seconds */
    public long uptime = -1;
    public double load1 = -1;
    public double load5 = -1;
    public double load15 = -1;
    /** bytes */
    public long memoryTotal = -1;
    public long memoryAvailable = -1;
    public long swapTotal = -1;
    public long swapFree = -1;
    public final List<NetworkInterface> interfaces = new ArrayList<NetworkInterface>();
    public final List<Disk> disks = new ArrayList<Disk>();

    public static class NetworkInterface
    {
        public String name = "";
        public String mac = "";
        public boolean up;
        /** 10.10.4.20/24, IPv4 first */
        public final List<String> addresses = new ArrayList<String>();
        public final List<String> ipv4 = new ArrayList<String>();
    }

    public static class Disk
    {
        public String device = "";
        public String mount = "";
        public String type = "";
        public long size;
        public long used;
        public long available;

        /** used of what can be used (as df shows it): used / (used + available) */
        public int percent()
        {
            return used + available <= 0 ? 0 : (int) Math.ceil(used * 100.0 / (used + available));
        }
    }

    /** from the client's answer (or the kept copy of it) */
    public SystemFacts(Element facts)
    {
        time = number(facts.getAttribute("time"), System.currentTimeMillis());
        for (Node node = facts.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element == false)
            {
                continue;
            }
            Element element = (Element) node;
            switch (element.getLocalName() == null ? element.getNodeName() : element.getLocalName())
            {
                case "system":
                    hostname = element.getAttribute("hostname");
                    os = element.getAttribute("os");
                    kernel = element.getAttribute("kernel");
                    arch = element.getAttribute("arch");
                    cpus = (int) number(element.getAttribute("cpus"), -1);
                    uptime = number(element.getAttribute("uptime"), -1);
                    load1 = decimal(element.getAttribute("load1"));
                    load5 = decimal(element.getAttribute("load5"));
                    load15 = decimal(element.getAttribute("load15"));
                    break;
                case "memory":
                    memoryTotal = number(element.getAttribute("memTotal"), -1);
                    memoryAvailable = number(element.getAttribute("memAvailable"), -1);
                    swapTotal = number(element.getAttribute("swapTotal"), -1);
                    swapFree = number(element.getAttribute("swapFree"), -1);
                    break;
                case "interface":
                    NetworkInterface networkInterface = new NetworkInterface();
                    networkInterface.name = element.getAttribute("name");
                    networkInterface.mac = element.getAttribute("mac");
                    networkInterface.up = "true".equals(element.getAttribute("up"));
                    for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
                    {
                        if (child instanceof Element)
                        {
                            String address = ((Element) child).getAttribute("ip") + "/" + ((Element) child).getAttribute("prefix");
                            networkInterface.addresses.add(address);
                            if ("ipv4".equals(((Element) child).getAttribute("family")))
                            {
                                networkInterface.ipv4.add(((Element) child).getAttribute("ip"));
                            }
                        }
                    }
                    interfaces.add(networkInterface);
                    break;
                case "disk":
                    Disk disk = new Disk();
                    disk.device = element.getAttribute("device");
                    disk.mount = element.getAttribute("mount");
                    disk.type = element.getAttribute("type");
                    disk.size = number(element.getAttribute("size"), 0);
                    disk.used = number(element.getAttribute("used"), 0);
                    disk.available = number(element.getAttribute("available"), 0);
                    disks.add(disk);
                    break;
                default:
            }
        }
    }

    /** the first IPv4 address of an interface that's up: what the machine's usually reached at */
    public String primaryAddress()
    {
        for (NetworkInterface networkInterface : interfaces)
        {
            if (networkInterface.up && networkInterface.ipv4.isEmpty() == false && networkInterface.name.matches("(docker|virbr|veth|br-|podman|cni|flannel|tun|tap).*") == false)
            {
                return networkInterface.ipv4.get(0);
            }
        }
        return "";
    }

    /** memory in use (not available) as a percentage, -1 when unknown */
    public int memoryPercent()
    {
        return memoryTotal <= 0 || memoryAvailable < 0 ? -1 : (int) Math.round((memoryTotal - memoryAvailable) * 100.0 / memoryTotal);
    }

    /** the fullest disk, or null */
    public Disk fullestDisk()
    {
        Disk fullest = null;
        for (Disk disk : disks)
        {
            if (fullest == null || disk.percent() > fullest.percent())
            {
                fullest = disk;
            }
        }
        return fullest;
    }

    private long number(String text, long otherwise)
    {
        try
        {
            return text == null || text.isEmpty() ? otherwise : Long.parseLong(text);
        }
        catch (NumberFormatException exception)
        {
            return otherwise;
        }
    }

    private double decimal(String text)
    {
        try
        {
            return text == null || text.isEmpty() ? -1 : Double.parseDouble(text);
        }
        catch (NumberFormatException exception)
        {
            return -1;
        }
    }
}
