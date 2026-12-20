package com.delcyon.capo.integrity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Test;
import org.w3c.dom.Element;

/** a waiting change beside what its package installed (IntegrityService.judge) */
public class PackageMatchTest
{
    private final IntegrityService service = new IntegrityService(null, null);

    private Element change(String kind, String type, String sha256, String mode, String owner, String group) throws Exception
    {
        Element change = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument().createElement("change");
        change.setAttribute("kind", kind);
        change.setAttribute("type", type);
        if (mode != null)
        {
            change.setAttribute("now.sha256", sha256);
            change.setAttribute("now.mode", mode);
            change.setAttribute("now.owner", owner);
            change.setAttribute("now.group", group);
        }
        return change;
    }

    /** path, package, header digest, algorithm, digest, mode, user, group, config */
    private String[] line(String digest, String mode)
    {
        return new String[] { "/etc/bashrc", "setup-2.14.5-7.el10.noarch", "cd45", "8", digest, mode, "root", "root", "true" };
    }

    @Test
    public void aFileAsInstalledMatches() throws Exception
    {
        String[] judged = service.judge(change("changed", "file", "F6B3", "0644", "root", "root"), line("f6b3", "0644"));
        assertEquals("matches", judged[0]);
    }

    @Test
    public void editedContentsOrModeDiffer() throws Exception
    {
        assertEquals("differs", service.judge(change("changed", "file", "aaaa", "0644", "root", "root"), line("f6b3", "0644"))[0]);
        String[] judged = service.judge(change("changed", "file", "f6b3", "0666", "root", "wheel"), line("f6b3", "0644"));
        assertEquals("differs", judged[0]);
        assertTrue(judged[1], judged[1].contains("mode 0666, installed 0644") && judged[1].contains("group wheel"));
    }

    @Test
    public void aDirectoryIsJudgedByModeAndOwner() throws Exception
    {
        assertEquals("matches", service.judge(change("changed", "directory", "", "0755", "root", "root"), line("", "0755"))[0]);
    }

    @Test
    public void unhashedOrRemovedOrOldRecordsAreNotMatches() throws Exception
    {
        assertEquals("unknown", service.judge(change("changed", "file", "", "0644", "root", "root"), line("f6b3", "0644"))[0]);
        assertEquals("differs", service.judge(change("removed", "file", "", null, null, null), line("f6b3", "0644"))[0]);
        assertEquals("unknown", service.judge(change("changed", "file", "", null, null, null), line("f6b3", "0644"))[0]);
        //md5 digests (old packages) aren't compared with a sha256
        String[] md5 = line("f6b3", "0644");
        md5[3] = "1";
        assertEquals("unknown", service.judge(change("changed", "file", "f6b3", "0644", "root", "root"), md5)[0]);
    }
}
