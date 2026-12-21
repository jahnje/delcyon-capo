package com.delcyon.capo.util;

import java.util.regex.Pattern;

/**
 * Path filters as people type them: * any characters but /, ** any (directories too), ? one character. A glob not
 * starting with / matches at the end of a path (*.conf, cron.d/*); one with no wildcards matches anywhere in it; and
 * one ending in /** takes the directory itself too.
 */
public interface PathGlobs
{
    default Pattern pathPattern(String glob)
    {
        if (glob.matches(".*[*?].*") == false)
        {
            return Pattern.compile(".*" + Pattern.quote(glob) + ".*");
        }
        StringBuilder regex = new StringBuilder(glob.startsWith("/") || glob.startsWith("**") ? "" : "(?:.*/)?");
        for (int index = 0; index < glob.length(); index++)
        {
            char character = glob.charAt(index);
            if (glob.startsWith("/**", index) && index + 3 == glob.length())
            {
                //the directory itself, or anything under it
                regex.append("(?:/.*)?");
                break;
            }
            else if (glob.startsWith("**", index))
            {
                regex.append(".*");
                index++;
            }
            else if (character == '*')
            {
                regex.append("[^/]*");
            }
            else if (character == '?')
            {
                regex.append("[^/]");
            }
            else if (Character.isLetterOrDigit(character))
            {
                regex.append(character);
            }
            else
            {
                regex.append('\\').append(character);
            }
        }
        return Pattern.compile(regex.toString());
    }
}
