package com.delcyon.capo.tasks;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamSource;
import javax.xml.xpath.XPathConstants;
import javax.xml.xpath.XPathExpression;
import javax.xml.xpath.XPathFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.parsers.GrammarParser;

/**
 * A task's &lt;records&gt;: how a step's output becomes records that can be baselined and checked - by a grammar (capo's
 * BNF parser: "Processes = Process+" / "Process = label user arg+ EOL"), a regular expression with named groups (one
 * record per matching line), or the lines as they are; then, if it has one, an XSLT stylesheet over that XML. The
 * records are the elements select picks (by default the root's children); their fields are their attributes and the
 * text of their childless children. drop removes records (an XPath on each); key says which fields make a record the
 * same one next time; compare which are compared (all the others when left out); records with the same key are one,
 * with a count.
 */
public class Records
{
    /** one record: its key, its fields, and how many of the output's records it stands for */
    public static class Record
    {
        public String key = "";
        public final Map<String, String> fields = new LinkedHashMap<String, String>();
        public int count = 1;

        /** this record's compared fields: the fields named, or all of them when none are */
        public Map<String, String> compared(List<String> compare)
        {
            if (compare.isEmpty())
            {
                return fields;
            }
            Map<String, String> compared = new LinkedHashMap<String, String>();
            for (String name : compare)
            {
                compared.put(name, fields.getOrDefault(name, ""));
            }
            return compared;
        }
    }

    /** how a record changed against the baseline */
    public static class Change
    {
        public final String kind;
        public final String key;
        public final Record before;
        public final Record after;
        /** what's different: "user: apache -> root", "count: 4 -> 6" */
        public final List<String> differences;

        public Change(String kind, String key, Record before, Record after, List<String> differences)
        {
            this.kind = kind;
            this.key = key;
            this.before = before;
            this.after = after;
            this.differences = differences;
        }
    }

    /** which step's output (from 1); 0 is the last step */
    public final int step;
    public final List<String> key = new ArrayList<String>();
    public final List<String> compare = new ArrayList<String>();
    /** whether how many records share a key is compared */
    public final boolean countCompared;
    public final int severity;
    public final String select;
    public final String grammar;
    public final String regex;
    public final int skip;
    /** an xsl:stylesheet, serialized */
    public final String stylesheet;
    public final List<String> drops = new ArrayList<String>();

    public Records(Element records) throws Exception
    {
        step = number(records.getAttribute("step"), 0);
        key.addAll(names(records.getAttribute("key")));
        compare.addAll(names(records.getAttribute("compare")));
        countCompared = records.getAttribute("count").equals("false") == false;
        severity = number(records.getAttribute("severity"), 5000);
        select = records.getAttribute("select").isBlank() ? "/*/*" : records.getAttribute("select").trim();
        String grammarText = null;
        String regexText = null;
        int skipLines = 0;
        String stylesheetText = null;
        for (Node node = records.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element child)
            {
                switch (child.getLocalName() == null ? child.getNodeName() : child.getLocalName())
                {
                    case "grammar":
                        grammarText = child.getTextContent().strip();
                        break;
                    case "regex":
                        regexText = child.getTextContent().strip();
                        skipLines = number(child.getAttribute("skip"), 0);
                        break;
                    case "transform":
                        stylesheetText = stylesheet(child);
                        break;
                    case "drop":
                        drops.add(child.getAttribute("where"));
                        break;
                    default:
                        break;
                }
            }
        }
        grammar = grammarText;
        regex = regexText;
        skip = skipLines;
        stylesheet = stylesheetText;
        if (grammar != null && regex != null)
        {
            throw new IllegalArgumentException("records have a grammar or a regex, not both");
        }
        if (regex != null)
        {
            Pattern.compile(regex);
        }
    }

    // ===================================== output into XML =====================================

    /** the output as XML: parsed by the grammar or regex (or as lines), then by the stylesheet */
    public Document parse(String output) throws Exception
    {
        Document document;
        if (grammar != null)
        {
            GrammarParser grammarParser = new GrammarParser();
            grammarParser.loadGrammer(new ByteArrayInputStream((grammar + "\n").getBytes(StandardCharsets.UTF_8)));
            String text = output.endsWith("\n") ? output : output + "\n";
            document = grammarParser.parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
            if (document == null || document.getDocumentElement() == null)
            {
                document = newDocument();
                document.appendChild(document.createElement("records"));
            }
        }
        else
        {
            document = newDocument();
            Element root = document.createElement("records");
            document.appendChild(root);
            Pattern pattern = regex == null ? null : Pattern.compile(regex);
            List<String> groups = pattern == null ? List.of() : groupNames(regex);
            String[] lines = output.split("\r?\n");
            for (int index = skip; index < lines.length; index++)
            {
                String line = lines[index];
                if (line.isBlank())
                {
                    continue;
                }
                Element record = document.createElement("record");
                if (pattern == null)
                {
                    record.setAttribute("line", line);
                }
                else
                {
                    Matcher matcher = pattern.matcher(line);
                    if (matcher.find() == false)
                    {
                        continue;
                    }
                    for (String group : groups)
                    {
                        String value = matcher.group(group);
                        record.setAttribute(group, value == null ? "" : value.strip());
                    }
                }
                root.appendChild(record);
            }
        }
        if (stylesheet != null)
        {
            TransformerFactory factory = TransformerFactory.newInstance("net.sf.saxon.TransformerFactoryImpl", Records.class.getClassLoader());
            Transformer transformer = factory.newTransformer(new StreamSource(new StringReader(stylesheet)));
            DOMResult result = new DOMResult(newDocument());
            transformer.transform(new DOMSource(document), result);
            document = (Document) result.getNode();
        }
        return document;
    }

    /** the records in parsed XML: the elements select picks, less the ones a drop matches */
    public List<Record> records(Document parsed) throws Exception
    {
        List<Record> records = new ArrayList<Record>();
        for (Element element : elements(parsed))
        {
            Record record = new Record();
            for (int attribute = 0; attribute < element.getAttributes().getLength(); attribute++)
            {
                Node node = element.getAttributes().item(attribute);
                record.fields.put(node.getNodeName(), node.getNodeValue());
            }
            for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
            {
                if (child instanceof Element field && hasElements(field) == false)
                {
                    record.fields.put(field.getNodeName(), field.getTextContent().strip());
                }
            }
            record.key = keyOf(record);
            records.add(record);
        }
        return records;
    }

    /** the output's records, as XML elements (for rules to be evaluated on) and parsed */
    public List<Record> records(String output) throws Exception
    {
        return records(parse(output));
    }

    /**
     * The records by key: records with the same key are one, with their count; a compared field that differs between
     * them keeps all its values, sorted and joined (so the order processes started in doesn't matter).
     */
    public Map<String, Record> byKey(List<Record> records)
    {
        Map<String, Record> byKey = new LinkedHashMap<String, Record>();
        Map<String, Map<String, Set<String>>> values = new LinkedHashMap<String, Map<String, Set<String>>>();
        for (Record record : records)
        {
            Record merged = byKey.get(record.key);
            if (merged == null)
            {
                merged = new Record();
                merged.key = record.key;
                merged.count = 0;
                byKey.put(record.key, merged);
                values.put(record.key, new LinkedHashMap<String, Set<String>>());
            }
            merged.count += record.count;
            for (Map.Entry<String, String> field : record.fields.entrySet())
            {
                values.get(record.key).computeIfAbsent(field.getKey(), name -> new TreeSet<String>()).add(field.getValue());
            }
        }
        for (Record merged : byKey.values())
        {
            values.get(merged.key).forEach((name, all) -> merged.fields.put(name, String.join(", ", all)));
        }
        return byKey;
    }

    /** the changes from baseline to latest: records added, gone, and changed in a compared field or their count */
    public List<Change> compare(Map<String, Record> baseline, Map<String, Record> latest)
    {
        List<Change> changes = new ArrayList<Change>();
        for (Record after : latest.values())
        {
            Record before = baseline.get(after.key);
            if (before == null)
            {
                changes.add(new Change("added", after.key, null, after, List.of()));
                continue;
            }
            List<String> differences = new ArrayList<String>();
            Map<String, String> was = before.compared(compare);
            Map<String, String> now = after.compared(compare);
            Set<String> names = new LinkedHashSet<String>(was.keySet());
            names.addAll(now.keySet());
            for (String name : names)
            {
                if (key.contains(name))
                {
                    continue;
                }
                String from = was.getOrDefault(name, "");
                String to = now.getOrDefault(name, "");
                if (from.equals(to) == false)
                {
                    differences.add(name + ": " + (from.isEmpty() ? "(none)" : from) + " -> " + (to.isEmpty() ? "(none)" : to));
                }
            }
            if (countCompared && before.count != after.count)
            {
                differences.add("count: " + before.count + " -> " + after.count);
            }
            if (differences.isEmpty() == false)
            {
                changes.add(new Change("changed", after.key, before, after, differences));
            }
        }
        for (Record before : baseline.values())
        {
            if (latest.containsKey(before.key) == false)
            {
                changes.add(new Change("removed", before.key, before, null, List.of()));
            }
        }
        return changes;
    }

    // ===================================== rules =====================================

    /**
     * A rule against the records (a conformance test's &lt;record where expect count/&gt;): the records where picks (an
     * XPath on each record's element - @user = 'jetty', matches(@arg, 'jetty')), how many there should be (count: 3,
     * 1+, 0, 2-5; 1+ by default), and what each of them should be (expect, an XPath). Null when it holds, else what's
     * wrong; observed gets what was seen.
     */
    public String check(Document parsed, String where, String expect, String count, StringBuilder observed) throws Exception
    {
        List<Element> picked = new ArrayList<Element>();
        XPathExpression whereExpression = where.isBlank() ? null : xpath(where);
        for (Element element : elements(parsed))
        {
            if (whereExpression == null || (Boolean) whereExpression.evaluate(element, XPathConstants.BOOLEAN))
            {
                picked.add(element);
            }
        }
        observed.append(picked.size()).append(picked.size() == 1 ? " record" : " records").append(where.isBlank() ? "" : " where " + where);
        String wanted = count.isBlank() ? "1+" : count.trim();
        if (countFits(picked.size(), wanted) == false)
        {
            //too many: which they are
            List<String> which = new ArrayList<String>();
            picked.stream().limit(3).forEach(element -> which.add(describe(element)));
            return picked.size() + (picked.size() == 1 ? " record" : " records") + ", not " + wanted + (which.isEmpty() ? "" : ": " + String.join("; ", which) + (picked.size() > 3 ? "; ..." : ""));
        }
        if (expect.isBlank() == false)
        {
            XPathExpression expectExpression = xpath(expect);
            List<String> wrong = new ArrayList<String>();
            for (Element element : picked)
            {
                if ((Boolean) expectExpression.evaluate(element, XPathConstants.BOOLEAN) == false)
                {
                    wrong.add(describe(element));
                }
            }
            if (wrong.isEmpty() == false)
            {
                return wrong.size() + " of them not " + expect + ": " + String.join("; ", wrong.subList(0, Math.min(3, wrong.size()))) + (wrong.size() > 3 ? "; ..." : "");
            }
        }
        return null;
    }

    /** whether a number of records fits a count: 3, 1+, 0, 2-5 */
    public boolean countFits(int found, String count)
    {
        Matcher matcher = Pattern.compile("(\\d+)(\\+|-(\\d+))?").matcher(count.trim());
        if (matcher.matches() == false)
        {
            throw new IllegalArgumentException("count is a number, a number and +, or a range like 2-5 - not " + count);
        }
        int least = Integer.parseInt(matcher.group(1));
        if (matcher.group(2) == null)
        {
            return found == least;
        }
        if (matcher.group(2).equals("+"))
        {
            return found >= least;
        }
        return found >= least && found <= Integer.parseInt(matcher.group(3));
    }

    /** the record elements in parsed XML, after drop */
    public List<Element> elements(Document parsed) throws Exception
    {
        List<Element> elements = new ArrayList<Element>();
        List<XPathExpression> dropExpressions = new ArrayList<XPathExpression>();
        for (String drop : drops)
        {
            dropExpressions.add(xpath(drop));
        }
        NodeList selected = (NodeList) xpath(select).evaluate(parsed, XPathConstants.NODESET);
        for (int index = 0; index < selected.getLength(); index++)
        {
            if (selected.item(index) instanceof Element element)
            {
                boolean dropped = false;
                for (XPathExpression drop : dropExpressions)
                {
                    dropped = dropped || (Boolean) drop.evaluate(element, XPathConstants.BOOLEAN);
                }
                if (dropped == false)
                {
                    elements.add(element);
                }
            }
        }
        return elements;
    }

    // ===================================== little things =====================================

    private String keyOf(Record record)
    {
        List<String> parts = new ArrayList<String>();
        Collection<String> names = key.isEmpty() ? record.fields.keySet() : key;
        for (String name : names)
        {
            parts.add(record.fields.getOrDefault(name, ""));
        }
        return String.join(" | ", parts);
    }

    private String describe(Element element)
    {
        List<String> parts = new ArrayList<String>();
        for (int attribute = 0; attribute < element.getAttributes().getLength(); attribute++)
        {
            Node node = element.getAttributes().item(attribute);
            String value = node.getNodeValue();
            parts.add(node.getNodeName() + "=" + (value.length() > 60 ? value.substring(0, 60) + "..." : value));
        }
        return String.join(" ", parts);
    }

    private boolean hasElements(Element element)
    {
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Element)
            {
                return true;
            }
        }
        return false;
    }

    private XPathExpression xpath(String expression) throws Exception
    {
        XPathFactory factory = XPathFactory.newInstance(XPathFactory.DEFAULT_OBJECT_MODEL_URI, "net.sf.saxon.xpath.XPathFactoryImpl", Records.class.getClassLoader());
        try
        {
            return factory.newXPath().compile(expression);
        }
        catch (Exception exception)
        {
            throw new IllegalArgumentException("not an XPath expression: " + expression + (exception.getMessage() == null ? "" : " (" + exception.getMessage() + ")"), exception);
        }
    }

    /** a transform's stylesheet: its xsl:stylesheet child, serialized, or its text */
    private String stylesheet(Element transform) throws Exception
    {
        for (Node node = transform.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element child)
            {
                java.io.StringWriter writer = new java.io.StringWriter();
                TransformerFactory.newInstance("net.sf.saxon.TransformerFactoryImpl", Records.class.getClassLoader()).newTransformer().transform(new DOMSource(child), new javax.xml.transform.stream.StreamResult(writer));
                return writer.toString();
            }
        }
        String text = transform.getTextContent().strip();
        return text.isEmpty() ? null : text;
    }

    private List<String> groupNames(String regex)
    {
        List<String> names = new ArrayList<String>();
        Matcher matcher = Pattern.compile("\\(\\?<([a-zA-Z][a-zA-Z0-9]*)>").matcher(regex);
        while (matcher.find())
        {
            names.add(matcher.group(1));
        }
        if (names.isEmpty())
        {
            throw new IllegalArgumentException("the regex has no named groups ((?<name>...)) to make fields of");
        }
        return names;
    }

    private List<String> names(String text)
    {
        List<String> names = new ArrayList<String>();
        for (String name : text.split("[,\\s]+"))
        {
            if (name.isBlank() == false)
            {
                names.add(name.strip());
            }
        }
        return names;
    }

    private int number(String text, int otherwise)
    {
        try
        {
            return text.isBlank() ? otherwise : Integer.parseInt(text.trim());
        }
        catch (NumberFormatException exception)
        {
            throw new IllegalArgumentException("not a number: " + text);
        }
    }

    private Document newDocument() throws Exception
    {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setNamespaceAware(true);
        return factory.newDocumentBuilder().newDocument();
    }
}
