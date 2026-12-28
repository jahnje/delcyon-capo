package com.delcyon.capo.controller.elements;

import java.util.List;

/** reading an SELinux module's file contexts (.fc): what installing it relabels */
public interface FileContexts
{
    /** the paths a .fc labels: each line's path up to where its pattern starts (/var/ossec/bin/wazuh-control, /var/ossec(/.*)? -> /var/ossec) */
    default List<String> labelledPaths(String fileContexts)
    {
        java.util.LinkedHashSet<String> paths = new java.util.LinkedHashSet<String>();
        for (String line : fileContexts.split("\n"))
        {
            String trimmed = line.trim();
            if (trimmed.startsWith("/") == false)
            {
                continue;
            }
            //an escaped dot is a dot; the path ends where its pattern starts
            String pattern = trimmed.split("\\s+")[0].replace("\\.", ".");
            int special = 0;
            while (special < pattern.length() && "()[]*+?|^$\\{}".indexOf(pattern.charAt(special)) < 0)
            {
                special++;
            }
            String literal = pattern.substring(0, special);
            if (special < pattern.length() && pattern.startsWith("(/", special) == false)
            {
                //a part name (/var/log/foo.*): back to its directory; /var/ossec(/.*)? is /var/ossec and what's in it
                literal = literal.endsWith("/") ? literal : literal.substring(0, Math.max(0, literal.lastIndexOf('/')));
            }
            literal = literal.replaceAll("/+$", "");
            //never anything as wide as /var or /usr: at least two levels down
            if (literal.split("/").length >= 3)
            {
                paths.add(literal);
            }
        }
        return new java.util.ArrayList<String>(paths);
    }
}
