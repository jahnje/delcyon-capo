package com.delcyon.capo.schema;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import com.delcyon.capo.schema.SchemaModel.AttributeDefinition;
import com.delcyon.capo.schema.SchemaModel.ElementDefinition;
import com.delcyon.capo.schema.SchemaModel.Kind;
import com.delcyon.capo.schema.SchemaModel.Problems;

/**
 * FB24955: what an XSD 1.1 schema tells capo's editor, using the integrity policy schema - types and widgets, limits,
 * how many of each child, layout hints, co-occurrence rules (xsd:assert) with their own messages, problems in text by
 * line and in a DOM by element, and help at a cursor.
 */
public class SchemaModelTest
{
    private final SchemaModel schema;

    public SchemaModelTest() throws Exception
    {
        schema = new SchemaModel(Files.readAllBytes(Path.of("resources/defaults/integrity/integrity-policy.xsd")));
    }

    @Test
    public void theShippedPolicyIsValid() throws Exception
    {
        Assert.assertEquals(List.of(), schema.validate(Files.readString(Path.of("resources/defaults/integrity/linux-base.xml"))));
        Assert.assertTrue(schema.validate(schema.parse(Files.readString(Path.of("resources/defaults/integrity/linux-base.xml")))).isEmpty());
    }

    @Test
    public void definitionsGiveWidgetsTheirTypes() throws Exception
    {
        ElementDefinition rule = schema.definitionAt(List.of("policy", "ruleGroup", "rule"));
        Assert.assertEquals("{@start}", rule.labelTemplate);
        Assert.assertEquals("node", rule.presentation);
        AttributeDefinition severity = rule.getAttribute("severity");
        Assert.assertEquals(Kind.INTEGER, severity.kind);
        Assert.assertEquals(Long.valueOf(0), severity.minimum);
        Assert.assertEquals(Long.valueOf(10000), severity.maximum);
        Assert.assertEquals("Severity is at most 10000", severity.check("20000"));
        Assert.assertNull(severity.check(""));
        Assert.assertEquals(Kind.ENUMERATION, rule.getAttribute("archive").kind);
        Assert.assertEquals(Kind.BOOLEAN, rule.getAttribute("autoApprove").kind);
        Assert.assertEquals(Long.valueOf(1), rule.getAttribute("archiveLimit").minimum);
        Assert.assertEquals("Start point", rule.getAttribute("start").label);
        Assert.assertEquals("Start point is required", rule.getAttribute("start").check(""));
        Assert.assertNotNull("a pattern", rule.getAttribute("start").check("etc"));
        Assert.assertEquals(List.of("ReadOnly", "Content", "Dynamic", "Growing", "Existence"), rule.getAttribute("criteria").suggestions);
        Assert.assertEquals("//criteria/@name", rule.getAttribute("criteria").suggestFrom);
        Assert.assertEquals("ordered, grouped ones last", List.of("start", "criteria", "severity", "autoApprove", "recurse", "archive", "archiveLimit"),
                rule.getAttributesInOrder().stream().map(attribute -> attribute.name).toList());
        Assert.assertEquals("Advanced", rule.getAttribute("recurse").group);

        AttributeDefinition attributes = schema.definitionAt(List.of("policy", "criteria")).getAttribute("attributes");
        Assert.assertEquals(Kind.LIST, attributes.kind);
        Assert.assertEquals("checkboxes", attributes.widget);
        Assert.assertTrue(attributes.values.get("inode").contains("replaced"));
        Assert.assertNull(attributes.check("type mode sha256"));
        Assert.assertNotNull(attributes.check("type sha1"));

        Assert.assertEquals("row", rule.children.get("stop").element.presentation);
        Assert.assertEquals("row", rule.children.get("override").element.presentation);
        Assert.assertEquals("unbounded", -1, rule.children.get("stop").maximumOccurs);
        Assert.assertEquals("a modification's rule extends the rule: its own attribute and the rule's", "group", schema.definitionAt(List.of("modification", "rule")).getAttributesInOrder().stream().map(attribute -> attribute.name).filter(name -> name.equals("group")).findFirst().get());
        Assert.assertNotNull(schema.definitionAt(List.of("modification", "rule")).getAttribute("start"));
        Assert.assertEquals("a modification's stop extends stop, and takes its layout", "row", schema.definitionAt(List.of("modification", "stop")).presentation);
        Assert.assertEquals("row", schema.definitionAt(List.of("modification", "removeRule")).presentation);
        Assert.assertEquals("node", schema.definitionAt(List.of("modification", "rule")).presentation);
    }

    @Test
    public void labelsFollowTheirTemplates() throws Exception
    {
        Document document = schema.parse("<policy name=\"p\"><ruleGroup name=\"logs\"><rule start=\"/var/log\" criteria=\"Growing\"/></ruleGroup></policy>");
        Element rule = (Element) document.getElementsByTagName("rule").item(0);
        Assert.assertEquals("/var/log", schema.definitionOf(rule).label(rule));
        Element group = (Element) document.getElementsByTagName("ruleGroup").item(0);
        Assert.assertEquals("logs", schema.definitionOf(group).label(group));
    }

    @Test
    public void coOccurrenceRulesSayWhatsWrongWhere() throws Exception
    {
        String text = "<policy name=\"p\">\n"
                + "  <criteria name=\"Log\" attributes=\"size sha256\" growing=\"true\"/>\n"
                + "  <rule start=\"/etc\" criteria=\"Missing\" archiveLimit=\"10\">\n"
                + "    <override path=\"/etc/hosts\"/>\n"
                + "  </rule>\n"
                + "  <rule start=\"/etc\" criteria=\"Log\"/>\n"
                + "</policy>";
        List<String> problems = schema.validate(text);
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.startsWith("line 2,") && problem.endsWith("A growing criteria set can't compare sha256, mtime or ctime: they change with every line a growing file gets.")));
        Assert.assertEquals("only the rule with archiveLimit: " + problems, 1, problems.stream().filter(problem -> problem.endsWith("archiveLimit only matters when archive is text.")).count());
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.endsWith("archiveLimit only matters when archive is text.")));
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.endsWith("An override has to change something: its criteria, severity, autoApprove or archive.")));
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.endsWith("Every criteria set a rule or override names has to be defined in this policy.")));
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.endsWith("Two rules can't have the same start point.")));

        //in a DOM, each problem is on its element
        Document document = schema.parse(text);
        Problems byElement = schema.validate(document);
        Element override = (Element) document.getElementsByTagName("override").item(0);
        Assert.assertEquals(List.of("An override has to change something: its criteria, severity, autoApprove or archive."), byElement.get(override));
        Element firstRule = (Element) document.getElementsByTagName("rule").item(0);
        Assert.assertEquals(List.of("archiveLimit only matters when archive is text."), byElement.get(firstRule));
        Assert.assertTrue(byElement.get(document.getDocumentElement()).toString(), byElement.get(document.getDocumentElement()).contains("Two rules can't have the same start point."));
    }

    @Test
    public void aBadValueSetInTheDomIsFound() throws Exception
    {
        Document document = schema.parse(Files.readString(Path.of("resources/defaults/integrity/linux-base.xml")));
        for (int index = 0; index < document.getElementsByTagName("rule").getLength(); index++)
        {
            Element rule = (Element) document.getElementsByTagName("rule").item(index);
            rule.setAttributeNS(null, "severity", "99999"); //as the editor does: namespace-aware, like the parsed attributes
            Problems problems = schema.validate(document);
            Assert.assertEquals(rule.getAttribute("start") + ": " + problems.byElement + " " + problems.general, 1, problems.count());
            Assert.assertEquals("said the schema's way", List.of("Severity is at most 10000"), problems.get(rule));
            rule.removeAttribute("severity");
        }
    }

    @Test
    public void attributeProblemsAreSaidPlainly() throws Exception
    {
        Document document = schema.parse("<policy name=\"p\"><criteria name=\"C\" attributes=\"type\"/><rule start=\"/etc\" criteria=\"C\"><stop path=\"\"/></rule><rule criteria=\"C\"/></policy>");
        Problems problems = schema.validate(document);
        Element stop = (Element) document.getElementsByTagName("stop").item(0);
        Assert.assertEquals(List.of("Path is required"), problems.get(stop));
        Element ruleWithoutStart = (Element) document.getElementsByTagName("rule").item(1);
        Assert.assertTrue(problems.get(ruleWithoutStart).toString(), problems.get(ruleWithoutStart).contains("Start point is required"));
    }

    @Test
    public void plainMistakesToo() throws Exception
    {
        List<String> problems = schema.validate("<policy name=\"x\">\n  <criteria name=\"C\" attributes=\"type sha1\"/>\n  <rule start=\"/etc\" criteria=\"C\" severity=\"20000\"/>\n  <rul start=\"/opt\"/>\n</policy>");
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.startsWith("line 2,") && problem.contains("sha1")));
        Assert.assertEquals("one line for the bad severity: " + problems, 1, problems.stream().filter(problem -> problem.startsWith("line 3,")).count());
        Assert.assertTrue(problems.toString(), problems.stream().anyMatch(problem -> problem.startsWith("line 4,") && problem.contains("rul")));
        Assert.assertTrue("no parser codes: " + problems, problems.stream().noneMatch(problem -> problem.contains("cvc-")));
        Assert.assertEquals(List.of(), schema.validate("<modification base=\"linux-base\"><stop path=\"/opt/app/cache\"/><override path=\"/etc/hosts\" criteria=\"Dynamic\" rule=\"/etc\"/></modification>"));
    }

    @Test
    public void helpFollowsTheCursor() throws Exception
    {
        String text = "<policy name=\"p\">\n  <ruleGroup name=\"g\">\n    <rule start=\"/etc\" criteria=\"Content\">\n      <stop path=\"/etc/mtab\"/>\n    </rule>\n  </ruleGroup>\n</policy>";
        Assert.assertEquals(List.of("policy", "ruleGroup", "rule"), schema.describedPathAt(text, text.indexOf("criteria=\"Content\"")));
        Assert.assertEquals(List.of("policy", "ruleGroup", "rule", "stop"), schema.describedPathAt(text, text.indexOf("/etc/mtab")));
        Assert.assertEquals(List.of("policy", "ruleGroup", "rule"), schema.describedPathAt(text, text.indexOf("    </rule>")));
        Assert.assertEquals(List.of("policy", "ruleGroup"), schema.describedPathAt(text, text.indexOf("  </ruleGroup>")));
        Assert.assertEquals(List.of("policy"), schema.describedPathAt(text, 0));
    }
}
