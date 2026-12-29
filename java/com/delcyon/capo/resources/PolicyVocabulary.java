package com.delcyon.capo.resources;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * A loaded SELinux policy's words for writing a module: its types, attributes (and how many types each covers), classes
 * with every permission each has, booleans and roles - as one client's policy has them (client:selinux
 * action="vocabulary"). What the structured editor picks from, and checks against: a rule can't name a permission its
 * class doesn't have, and a type the policy doesn't have must be declared in the module.
 */
public class PolicyVocabulary
{
    public final String clientID;
    public final long read;
    public final Set<String> types = new TreeSet<String>();
    /** attribute -> how many types it covers (-1: couldn't say) */
    public final Map<String, Integer> attributes = new TreeMap<String, Integer>();
    /** class -> its permissions, its common's included */
    public final Map<String, Set<String>> classes = new TreeMap<String, Set<String>>();
    /** boolean -> on or off now */
    public final Map<String, String> booleans = new TreeMap<String, String>();
    public final Set<String> roles = new TreeSet<String>();

    /** from the client's lines: TYPE, ATTR, CLASS, BOOL, ROLE; an ERROR line is thrown */
    public PolicyVocabulary(String clientID, String lines, long read)
    {
        this.clientID = clientID;
        this.read = read;
        for (String line : lines.split("\n"))
        {
            String[] fields = line.split("\t");
            switch (fields[0])
            {
                case "TYPE" -> types.add(fields[1]);
                case "ATTR" -> attributes.put(fields[1], fields.length > 2 ? Integer.parseInt(fields[2].trim()) : -1);
                case "CLASS" -> classes.put(fields[1], new TreeSet<String>(fields.length > 2 && fields[2].isBlank() == false ? List.of(fields[2].split(",")) : List.of()));
                case "BOOL" -> booleans.put(fields[1], fields.length > 2 ? fields[2] : "");
                case "ROLE" -> roles.add(fields[1]);
                case "ERROR" -> throw new IllegalStateException(fields.length > 1 ? fields[1] : line);
                default -> {
                    //a blank line, or one it doesn't know
                }
            }
        }
        if (types.isEmpty() && classes.isEmpty())
        {
            throw new IllegalStateException("The client said nothing about its policy: " + (lines.length() > 300 ? lines.substring(0, 300) : lines));
        }
    }

    /** a type or an attribute the policy has */
    public boolean knows(String name)
    {
        return types.contains(name) || attributes.containsKey(name);
    }

    /**
     * the permissions of these the class doesn't have (empty: all fine); every one when there's no such class. The
     * reference policy's permission sets (rw_fifo_file_perms) and * aren't permissions: they're left out
     */
    public List<String> unknownPermissions(String targetClass, java.util.Collection<String> permissions)
    {
        Set<String> has = classes.get(targetClass);
        List<String> unknown = new ArrayList<String>();
        for (String permission : permissions)
        {
            if (permission.equals("*") || permission.endsWith("_perms"))
            {
                continue;
            }
            if (has == null || has.contains(permission) == false)
            {
                unknown.add(permission);
            }
        }
        return unknown;
    }

    /**
     * Types and attributes whose name has every word (by part: "wazuh log" finds wazuh_log_t), attributes first then
     * the shortest, at most most - what the picker offers as one types
     */
    public List<String> find(String words, int most)
    {
        List<String> wanted = new ArrayList<String>();
        for (String word : words.toLowerCase().trim().split("[\\s_]+"))
        {
            if (word.isEmpty() == false)
            {
                wanted.add(word);
            }
        }
        List<String> found = new ArrayList<String>();
        for (String name : attributes.keySet())
        {
            if (wanted.stream().allMatch(name.toLowerCase()::contains))
            {
                found.add(name);
            }
        }
        List<String> typesFound = new ArrayList<String>();
        for (String name : types)
        {
            if (wanted.stream().allMatch(name.toLowerCase()::contains))
            {
                typesFound.add(name);
            }
        }
        found.sort(java.util.Comparator.comparingInt(String::length).thenComparing(name -> name));
        typesFound.sort(java.util.Comparator.comparingInt(String::length).thenComparing(name -> name));
        found.addAll(typesFound);
        return found.size() > most ? found.subList(0, most) : found;
    }

    /** how a name is shown in a picker: an attribute says how many types it covers */
    public String label(String name)
    {
        Integer covers = attributes.get(name);
        return covers == null ? name : name + " (attribute: " + (covers < 0 ? "?" : covers) + " types)";
    }
}
