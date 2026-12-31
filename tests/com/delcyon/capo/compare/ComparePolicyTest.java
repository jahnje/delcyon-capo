package com.delcyon.capo.compare;

import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;

import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.integrity.ScanArchive;
import com.delcyon.capo.integrity.ScanEntry;

/**
 * FB24955: a compare policy - what's been decided about moving web.gal's setup to a10web (leave out, import, copy),
 * kept so the comparison can be run again without deciding again - and a directory only on one side rolled up as one
 * row, unless that's switched off for it.
 */
public class ComparePolicyTest
{
    private ScanEntry entry(String path, String type)
    {
        ScanEntry entry = new ScanEntry();
        entry.path = path;
        entry.type = type;
        return entry;
    }

    private Difference onlyLeft(String path, String type)
    {
        return new Difference(path, Difference.Kind.onlyLeft, List.of(), entry(path, type), null);
    }

    private Difference different(String path, String... attributes)
    {
        return new Difference(path, Difference.Kind.different, List.of(attributes), entry(path, "file"), entry(path, "file"));
    }

    private CompareService.Result result(Difference... differences)
    {
        CompareService.Result result = new CompareService.Result(new CompareService.Side("capo.client.15", CompareService.Source.live, "/"), new CompareService.Side("capo.client.16", CompareService.Source.live, "/"),
                new ScanArchive(), new ScanArchive(), null);
        result.differences.addAll(List.of(differences));
        return result;
    }

    private CompareService.Result webGal()
    {
        return result(
                onlyLeft("/var/jetty-6.1.15", "directory"),
                onlyLeft("/var/jetty-6.1.15/webapps", "directory"),
                onlyLeft("/var/jetty-6.1.15/webapps/root.war", "file"),
                onlyLeft("/var/jetty-6.1.15/etc/jetty.xml", "file"),
                different("/mnt/web/.TemporaryItems/._folders.501", "mode", "owner", "group"),
                different("/mnt/web/htdocs/index.html", "mode", "owner", "group", "size", "sha256"),
                onlyLeft("/mnt/web/htdocs/._index.html", "file"),
                different("/etc/postfix/main.cf", "size", "sha256"),
                onlyLeft("/etc/gal-web.conf", "file"));
    }

    @Test
    public void rolledUpUnlessSaidOtherwise()
    {
        ComparePolicy policy = new ComparePolicy("web.gal to a10web");
        ComparePolicy.View view = policy.apply(webGal(), null);
        Assert.assertEquals(List.of("/etc/gal-web.conf", "/etc/postfix/main.cf", "/mnt/web/.TemporaryItems/._folders.501", "/mnt/web/htdocs/._index.html", "/mnt/web/htdocs/index.html", "/var/jetty-6.1.15"),
                view.rows.stream().map(ComparePolicy.Row::path).toList());
        ComparePolicy.Row jetty = view.rows.get(5);
        Assert.assertTrue(jetty.rolledUp());
        Assert.assertEquals(3, jetty.under());
        //opened: its own directories roll up in turn
        policy.setRollUp("/var/jetty-6.1.15", false);
        view = policy.apply(webGal(), null);
        Assert.assertEquals(List.of("/var/jetty-6.1.15", "/var/jetty-6.1.15/etc/jetty.xml", "/var/jetty-6.1.15/webapps"), view.rows.stream().map(ComparePolicy.Row::path).filter(path -> path.startsWith("/var")).toList());
        Assert.assertEquals(1, view.rows.stream().filter(row -> row.path().equals("/var/jetty-6.1.15/webapps")).findFirst().get().under());
        //rolling up off for the policy
        policy.setRollUp("/var/jetty-6.1.15", null);
        policy.rollUp = false;
        Assert.assertEquals(9, policy.apply(webGal(), null).rows.size());
    }

    /** what isn't shown (stock files) isn't counted under a rolled-up directory, and one with nothing shown under it isn't rolled up */
    @Test
    public void hiddenNotCountedUnder()
    {
        ComparePolicy policy = new ComparePolicy("web.gal to a10web");
        ComparePolicy.View view = policy.apply(webGal(), null, difference -> difference.relative.endsWith("root.war") == false);
        ComparePolicy.Row jetty = view.rows.stream().filter(row -> row.path().equals("/var/jetty-6.1.15")).findFirst().get();
        Assert.assertEquals(2, jetty.under());
        Assert.assertEquals(1, view.hidden);
        view = policy.apply(webGal(), null, difference -> difference.relative.startsWith("/var/jetty-6.1.15/") == false);
        jetty = view.rows.stream().filter(row -> row.path().equals("/var/jetty-6.1.15")).findFirst().get();
        Assert.assertFalse(jetty.rolledUp());
        Assert.assertEquals(3, view.hidden);
    }

    @Test
    public void decisions()
    {
        ComparePolicy policy = new ComparePolicy("web.gal to a10web");
        policy.decide(ComparePolicy.Mark.leaveOut, "/mnt/web/**/._*", Set.of(), "Mac leftovers", "jeremiah");
        policy.decide(ComparePolicy.Mark.leaveOut, "/mnt/web", Set.of("mode", "owner", "group"), "a10web's users differ", "jeremiah");
        policy.decide(ComparePolicy.Mark.importIt, "/etc/postfix", Set.of(), "", "jeremiah");
        policy.decide(ComparePolicy.Mark.copy, "/var/jetty-6.1.15", Set.of(), "gal-web", "jeremiah");
        policy.decide(ComparePolicy.Mark.leaveOut, "/var/jetty-6.1.15/etc/jetty.xml", Set.of(), "made again", "jeremiah");
        ComparePolicy.View view = policy.apply(webGal(), null);
        //the Mac files, the one differing only in owner and mode, and jetty.xml (the path itself beats its directory)
        Assert.assertEquals(List.of("/mnt/web/.TemporaryItems/._folders.501", "/mnt/web/htdocs/._index.html", "/var/jetty-6.1.15/etc/jetty.xml"), view.leftOut.stream().map(ComparePolicy.Row::path).toList());
        Map<String, ComparePolicy.Row> rows = new java.util.HashMap<String, ComparePolicy.Row>();
        view.rows.forEach(row -> rows.put(row.path(), row));
        //its content differs too: shown
        Assert.assertNull(rows.get("/mnt/web/htdocs/index.html").decision());
        Assert.assertEquals(ComparePolicy.Mark.importIt, rows.get("/etc/postfix/main.cf").decision().mark());
        Assert.assertEquals(ComparePolicy.Mark.copy, rows.get("/var/jetty-6.1.15").decision().mark());
        Assert.assertEquals(2, rows.get("/var/jetty-6.1.15").under());
        Assert.assertNull(rows.get("/etc/gal-web.conf").decision());
        //deciding a path again replaces it; null takes it back
        policy.decide(ComparePolicy.Mark.copy, "/etc/postfix", Set.of(), "", "jeremiah");
        Assert.assertEquals(ComparePolicy.Mark.copy, policy.decisionFor("/etc/postfix/main.cf", Difference.Kind.different, List.of("sha256")).mark());
        policy.decide(null, "/etc/postfix", Set.of(), "", "jeremiah");
        Assert.assertNull(policy.decisionFor("/etc/postfix/main.cf", Difference.Kind.different, List.of("sha256")));
    }

    @Test
    public void stopsOnlyWhereNothingUnderIsWanted()
    {
        ComparePolicy policy = new ComparePolicy("web.gal to a10web");
        policy.decide(ComparePolicy.Mark.leaveOut, "/var/cache", Set.of(), "", "");
        policy.decide(ComparePolicy.Mark.leaveOut, "/mnt/web", Set.of(), "", "");
        policy.decide(ComparePolicy.Mark.copy, "/mnt/web/htdocs", Set.of(), "", "");
        policy.decide(ComparePolicy.Mark.leaveOut, "/home", Set.of("owner"), "", "");
        policy.decide(ComparePolicy.Mark.leaveOut, "**/.DS_Store", Set.of(), "", "");
        Assert.assertEquals(List.of("/var/cache"), policy.stopsUnder("/"));
        Assert.assertEquals(List.of(), policy.stopsUnder("/etc"));
    }

    @Test
    public void keptAsXml() throws Exception
    {
        ComparePolicy policy = new ComparePolicy("web.gal to a10web");
        policy.left = "capo.client.15";
        policy.right = "capo.client.16";
        policy.paths = "/etc, /var/jetty-6.1.15";
        policy.decide(ComparePolicy.Mark.leaveOut, "/mnt/web", Set.of("mode", "owner"), "users differ", "jeremiah");
        policy.decide(ComparePolicy.Mark.importIt, "/etc/postfix/main.cf", Set.of(), "", "jeremiah");
        policy.setRollUp("/var/jetty-6.1.15", false);
        Document document = DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument();
        ComparePolicy read = new ComparePolicy(policy.toElement(document));
        Assert.assertEquals("web.gal to a10web", read.getName());
        Assert.assertEquals("web.gal_to_a10web.xml", read.fileName());
        Assert.assertEquals(policy.paths, read.paths);
        Assert.assertEquals(policy.decisions, read.decisions);
        Assert.assertEquals(Map.of("/var/jetty-6.1.15", false), read.directories);
    }
}
