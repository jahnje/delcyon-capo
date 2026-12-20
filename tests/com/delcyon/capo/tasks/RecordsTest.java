package com.delcyon.capo.tasks;

import java.util.List;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;

/** FB24955: a task's output made into records - by a grammar, a regex, lines and a stylesheet - compared and checked */
public class RecordsTest
{
    private static final String PS = String.join("\n",
            "system_u:system_r:init_t:s0     root     /usr/lib/systemd/systemd --switched-root --system",
            "system_u:system_r:kernel_t:s0   root     [kthreadd]",
            "system_u:system_r:httpd_t:s0    jetty    java -Djetty.home=/opt/jetty -jar start.jar",
            "system_u:system_r:httpd_t:s0    apache   /usr/sbin/httpd -DFOREGROUND",
            "system_u:system_r:httpd_t:s0    apache   /usr/sbin/httpd -DFOREGROUND",
            "unconfined_u:unconfined_r:unconfined_t:s0 root ps -eo label=,user=,args=") + "\n";

    private Records records(String xml) throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        Document document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        return new Records(document.getDocumentElement());
    }

    private Records processes() throws Exception
    {
        return records("<records key='user,arg' compare='label' severity='8000'>"
                + "<grammar>Processes = Process+\nProcess = label user arg+ EOL</grammar>"
                + "<drop where=\"starts-with(@arg, '[') or starts-with(@arg, 'ps ')\"/></records>");
    }

    @Test
    public void aGrammarMakesProcessesOfPsAndDuplicatesAreCounted() throws Exception
    {
        Records records = processes();
        List<Records.Record> list = records.records(PS);
        Assert.assertEquals("kthreadd and ps dropped", 4, list.size());
        Assert.assertEquals("java -Djetty.home=/opt/jetty -jar start.jar", list.get(1).fields.get("arg"));
        Assert.assertEquals("jetty | java -Djetty.home=/opt/jetty -jar start.jar", list.get(1).key);
        Map<String, Records.Record> byKey = records.byKey(list);
        Assert.assertEquals(3, byKey.size());
        Assert.assertEquals(2, byKey.get("apache | /usr/sbin/httpd -DFOREGROUND").count);
    }

    @Test
    public void changesAreAddedGoneDifferentAndCounted() throws Exception
    {
        Records records = processes();
        Map<String, Records.Record> baseline = records.byKey(records.records(PS));
        String later = PS.replace("httpd_t:s0    jetty", "unconfined_t:s0 jetty").replace("/usr/lib/systemd/systemd --switched-root --system\n", "/usr/lib/systemd/systemd --switched-root --system\nsystem_u:system_r:sshd_t:s0 root /usr/sbin/sshd -D\n")
                .replaceFirst("system_u:system_r:httpd_t:s0    apache   /usr/sbin/httpd -DFOREGROUND\n", "");
        List<Records.Change> changes = records.compare(baseline, records.byKey(records.records(later)));
        Assert.assertEquals(3, changes.size());
        Assert.assertEquals("added", changes.stream().filter(change -> change.key.contains("sshd")).findFirst().get().kind);
        Records.Change jetty = changes.stream().filter(change -> change.key.startsWith("jetty")).findFirst().get();
        Assert.assertEquals(List.of("label: system_u:system_r:httpd_t:s0 -> system_u:system_r:unconfined_t:s0"), jetty.differences);
        Assert.assertEquals(List.of("count: 2 -> 1"), changes.stream().filter(change -> change.key.startsWith("apache")).findFirst().get().differences);
        Assert.assertTrue("nothing changed, no changes", records.compare(baseline, records.byKey(records.records(PS))).isEmpty());
        Map<String, Records.Record> gone = records.byKey(records.records(PS.replace("jetty", "nobody")));
        Assert.assertTrue(records.compare(baseline, gone).stream().anyMatch(change -> change.kind.equals("removed") && change.key.startsWith("jetty")));
    }

    @Test
    public void aRegexWithNamedGroupsMakesARecordOfEachMatchingLine() throws Exception
    {
        String ss = String.join("\n",
                "Netid State  Recv-Q Send-Q Local Address:Port Peer Address:Port Process",
                "tcp   LISTEN 0      128    0.0.0.0:22         0.0.0.0:*         users:((\"sshd\",pid=1234,fd=3))",
                "tcp   LISTEN 0      50     *:8443             *:*               users:((\"java\",pid=99,fd=7))");
        Records records = records("<records key='protocol,port'><regex skip='1'>^(?&lt;protocol&gt;\\S+)\\s+\\S+\\s+\\S+\\s+\\S+\\s+\\S*:(?&lt;port&gt;\\d+)\\s+\\S+\\s+users:\\(\\(\"(?&lt;program&gt;[^\"]+)\"</regex></records>");
        List<Records.Record> list = records.records(ss);
        Assert.assertEquals(2, list.size());
        Assert.assertEquals(Map.of("protocol", "tcp", "port", "8443", "program", "java"), list.get(1).fields);
        Assert.assertEquals("tcp | 22", list.get(0).key);
    }

    @Test
    public void linesThroughAStylesheet() throws Exception
    {
        Records records = records("<records><transform><xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='2.0'>"
                + "<xsl:template match='/'><modules><xsl:for-each select='records/record[not(starts-with(@line, \"Module\"))]'>"
                + "<module name='{tokenize(@line, \"\\s+\")[1]}' size='{tokenize(@line, \"\\s+\")[2]}'/></xsl:for-each></modules></xsl:template>"
                + "</xsl:stylesheet></transform></records>");
        List<Records.Record> list = records.records("Module                  Size  Used by\nnft_reject_inet        12288  2\nxfs                  3014656  1\n");
        Assert.assertEquals(2, list.size());
        Assert.assertEquals(Map.of("name", "xfs", "size", "3014656"), list.get(1).fields);
    }

    @Test
    public void rulesPickRecordsCountThemAndExpectThings() throws Exception
    {
        Records records = processes();
        Document parsed = records.parse(PS);
        StringBuilder observed = new StringBuilder();
        Assert.assertNull(records.check(parsed, "matches(@arg, 'jetty')", "@user = 'jetty' and contains(@label, ':httpd_t:')", "1", observed));
        Assert.assertEquals("1 record where matches(@arg, 'jetty')", observed.toString());
        Assert.assertNull(records.check(parsed, "@user = 'apache'", "", "2+", new StringBuilder()));
        Assert.assertEquals("0 records, not 1+", records.check(parsed, "@user = 'nobody'", "", "", new StringBuilder()));
        String wrong = records.check(parsed, "@user = 'apache'", "contains(@label, 'unconfined')", "2", new StringBuilder());
        Assert.assertTrue(wrong, wrong.startsWith("2 of them not contains(@label, 'unconfined')"));
        Assert.assertTrue(records.countFits(3, "2-5"));
        Assert.assertFalse(records.countFits(0, "1+"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void aBadXPathSaysSo() throws Exception
    {
        processes().check(processes().parse(PS), "@user = ", "", "", new StringBuilder());
    }

    @Test
    public void elementsCarryChildFieldsToo() throws Exception
    {
        Records records = records("<records select='//unit'><transform><xsl:stylesheet xmlns:xsl='http://www.w3.org/1999/XSL/Transform' version='2.0'>"
                + "<xsl:template match='/'><units><xsl:for-each select='records/record'><unit><name><xsl:value-of select='tokenize(@line, \"\\s+\")[1]'/></name></unit></xsl:for-each></units></xsl:template>"
                + "</xsl:stylesheet></transform></records>");
        Records.Record record = records.records("sshd.service enabled\n").get(0);
        Assert.assertEquals("sshd.service", record.fields.get("name"));
    }
}
