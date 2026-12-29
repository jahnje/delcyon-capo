package com.delcyon.capo.resources;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** a client's policy words, as the structured editor uses them */
public class PolicyVocabularyTest
{
    private final PolicyVocabulary vocabulary = new PolicyVocabulary("capo.client.4", String.join("\n",
            "TYPE\twazuh_log_t", "TYPE\twazuh_control_t", "TYPE\tvar_log_t", "TYPE\tlog_t",
            "ATTR\tlogfile\t310", "ATTR\tdomain\t892",
            "CLASS\tfile\tappend,getattr,open,read,write", "CLASS\tprocess\tsignal,transition",
            "BOOL\tdaemons_dump_core\toff", "ROLE\tsystem_r", ""), 5);

    @Test
    public void readsTheWords()
    {
        Assert.assertEquals(4, vocabulary.types.size());
        Assert.assertEquals(Integer.valueOf(892), vocabulary.attributes.get("domain"));
        Assert.assertTrue(vocabulary.classes.get("file").contains("append"));
        Assert.assertEquals("off", vocabulary.booleans.get("daemons_dump_core"));
        Assert.assertTrue(vocabulary.knows("logfile") && vocabulary.knows("log_t") && vocabulary.knows("nope_t") == false);
        Assert.assertEquals(List.of("execute"), vocabulary.unknownPermissions("file", List.of("read", "execute")));
        Assert.assertEquals(List.of("read"), vocabulary.unknownPermissions("no_class", List.of("read")));
        //the reference policy's permission sets aren't permissions
        Assert.assertTrue(vocabulary.unknownPermissions("file", List.of("rw_file_perms", "*")).isEmpty());
        Assert.assertEquals("logfile (attribute: 310 types)", vocabulary.label("logfile"));
    }

    /** words by part, attributes first then the shortest */
    @Test
    public void findsByParts()
    {
        Assert.assertEquals(List.of("logfile", "log_t", "var_log_t", "wazuh_log_t"), vocabulary.find("log", 10));
        Assert.assertEquals(List.of("wazuh_log_t"), vocabulary.find("wazuh log", 10));
        Assert.assertEquals(List.of("logfile", "log_t"), vocabulary.find("log", 2));
    }

    @Test(expected = IllegalStateException.class)
    public void aClientWithoutSetoolsSaysSo()
    {
        new PolicyVocabulary("capo.client.4", "ERROR\tsetools isn't here", 1);
    }
}
