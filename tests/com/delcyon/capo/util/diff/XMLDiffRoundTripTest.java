package com.delcyon.capo.util.diff;

import java.io.ByteArrayInputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.TreeMap;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.Text;

import com.delcyon.capo.util.diff.Diff.Side;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;
import com.delcyon.capo.xml.XMLDiff;

/**
 * An XML difference gives back both documents: each side from the difference, and each side from the difference trimmed to it
 * and repopulated from the other document.
 */
public class XMLDiffRoundTripTest
{
    private static final String[] NAMES = { "a", "b", "c", "d" };
    private static final String[] WORDS = { "alpha", "beta", "gamma", "delta", "x", "}", "", "same line" };

    private DocumentBuilder documentBuilder;
    private Random random;

    @Before
    public void setUp() throws Exception
    {
        DocumentBuilderFactory documentBuilderFactory = DocumentBuilderFactory.newInstance();
        documentBuilderFactory.setNamespaceAware(true);
        documentBuilder = documentBuilderFactory.newDocumentBuilder();
    }

    private Document parse(String xml) throws Exception
    {
        return documentBuilder.parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
    }

    private String xml(Node node) throws Exception
    {
        StringWriter writer = new StringWriter();
        TransformerFactory.newInstance().newTransformer().transform(new DOMSource(node), new StreamResult(writer));
        return writer.toString();
    }

    private String text(StringBuilder text)
    {
        return text.toString().trim().isEmpty() ? "" : "\"" + text + "\"";
    }

    /** an element as text: namespace, name, sorted attributes (no declarations), children; adjacent text as one, whitespace-only text left out */
    private String canonical(Element element)
    {
        StringBuilder canonical = new StringBuilder("<{" + element.getNamespaceURI() + "}" + element.getLocalName());
        TreeMap<String, String> attributes = new TreeMap<String, String>();
        NamedNodeMap attributeMap = element.getAttributes();
        for (int index = 0; index < attributeMap.getLength(); index++)
        {
            Attr attribute = (Attr) attributeMap.item(index);
            if ("http://www.w3.org/2000/xmlns/".equals(attribute.getNamespaceURI()) == false)
            {
                attributes.put("{" + attribute.getNamespaceURI() + "}" + attribute.getLocalName(), attribute.getValue());
            }
        }
        canonical.append(attributes).append('>');
        StringBuilder text = new StringBuilder();
        for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
        {
            if (child instanceof Text)
            {
                text.append(child.getNodeValue());
            }
            else if (child instanceof Element)
            {
                canonical.append(text(text));
                text.setLength(0);
                canonical.append(canonical((Element) child));
            }
        }
        return canonical.append(text(text)).append("</>").toString();
    }

    /** checks every way back to both documents, and gives the difference */
    private Element assertRoundTrips(XMLDiff xmlDiff, Document base, Document mod) throws Exception
    {
        Element difference = xmlDiff.getDifferences(base.getDocumentElement(), mod.getDocumentElement());
        String context = "\nBASE " + xml(base) + "\nMOD " + xml(mod) + "\nDIFF " + xml(difference);
        Assert.assertEquals("base" + context, canonical(base.getDocumentElement()), canonical(xmlDiff.getElementForSide((Element) difference.cloneNode(true), Side.BASE)));
        Assert.assertEquals("mod" + context, canonical(mod.getDocumentElement()), canonical(xmlDiff.getElementForSide((Element) difference.cloneNode(true), Side.MOD)));
        Element trimmed = (Element) difference.cloneNode(true);
        xmlDiff.trimDifferenceToSide(trimmed, Side.MOD);
        xmlDiff.repopulate((Element) base.getDocumentElement().cloneNode(true), trimmed, Side.MOD);
        Assert.assertEquals("mod, trimmed and repopulated from base" + context, canonical(mod.getDocumentElement()), canonical(xmlDiff.getElementForSide(trimmed, Side.MOD)));
        trimmed = (Element) difference.cloneNode(true);
        xmlDiff.trimDifferenceToSide(trimmed, Side.BASE);
        xmlDiff.repopulate((Element) mod.getDocumentElement().cloneNode(true), trimmed, Side.BASE);
        Assert.assertEquals("base, trimmed and repopulated from mod" + context, canonical(base.getDocumentElement()), canonical(xmlDiff.getElementForSide(trimmed, Side.BASE)));
        return difference;
    }

    private Element assertRoundTrips(String base, String mod) throws Exception
    {
        return assertRoundTrips(new XMLDiff(), parse(base), parse(mod));
    }

    @Test
    public void aChangedAttributeDeepDownIsADifferenceInEveryAncestor() throws Exception
    {
        Element difference = assertRoundTrips("<root y='v0'><a><d/></a></root>", "<root y='v0'><a><d w='m2'/></a></root>");
        Assert.assertEquals(XMLDiff.INEQUALITY, difference.getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
        Element a = (Element) difference.getElementsByTagName("a").item(0);
        Assert.assertEquals(XMLDiff.INEQUALITY, a.getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
        Assert.assertEquals(XMLDiff.INEQUALITY, ((Element) a.getElementsByTagName("d").item(0)).getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
    }

    @Test
    public void aNamespacedAttributeOnOneSideKeepsItsNamespace() throws Exception
    {
        assertRoundTrips("<root xmlns:n='urn:n'><a n:z='v3' y='1'/></root>", "<root xmlns:n='urn:n'><a y='1'/></root>");
        assertRoundTrips("<root xmlns:n='urn:n'><a y='1'/></root>", "<root xmlns:n='urn:n'><a n:z='v3' y='1'/></root>");
        assertRoundTrips("<root><a xmlns:n='urn:n' n:z='1'/></root>", "<root><a xmlns:n='urn:n' n:z='2'/></root>");
    }

    @Test
    public void eachChildIsUsedOnce() throws Exception
    {
        Element difference = assertRoundTrips("<root><d x='1'><a/></d><d/></root>", "<root><d/></root>");
        NodeList ds = difference.getElementsByTagName("d");
        Assert.assertEquals(2, ds.getLength());
        Assert.assertEquals("BASE", ((Element) ds.item(0)).getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
        Assert.assertEquals(XMLDiff.EQUALITY, ((Element) ds.item(1)).getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
    }

    @Test
    public void aSingleSameChildBetweenChangesLinesUp() throws Exception
    {
        Element difference = assertRoundTrips("<root><a/><b/><c/></root>", "<root><a/><x/><c/></root>");
        Assert.assertEquals(XMLDiff.EQUALITY, ((Element) difference.getElementsByTagName("c").item(0)).getAttributeNS(XMLDiff.XDIFF_NAMESPACE_URI, "element"));
    }

    @Test
    public void trimmedTextAndUnchangedElementsComeBack() throws Exception
    {
        assertRoundTrips("<root y='v1'/>", "<root y='v1'/>");
        assertRoundTrips("<root>gamma\nx\ngamma\nbeta\ngamma\n</root>", "<root>gamma\nx\ngamma\nbeta\ngamma\nchanged 0</root>");
        assertRoundTrips("<root>one\ntwo\n<a/>three\nfour\n</root>", "<root>one\n2\n<a/>three\nfour\nfive\n</root>");
    }

    private String words()
    {
        StringBuilder text = new StringBuilder();
        int count = random.nextInt(6);
        for (int index = 0; index < count; index++)
        {
            text.append(WORDS[random.nextInt(WORDS.length)]).append(index + 1 < count || random.nextBoolean() ? "\n" : "");
        }
        if (text.toString().trim().isEmpty())
        {
            text.append("t" + random.nextInt(50));
        }
        return text.toString();
    }

    private void fill(Document document, Element element, int depth)
    {
        for (int count = random.nextInt(3); count > 0; count--)
        {
            if (random.nextInt(4) == 0)
            {
                element.setAttributeNS("urn:n", "n:z", "v" + random.nextInt(5));
            }
            else
            {
                element.setAttribute(new String[] { "x", "y", "w" }[random.nextInt(3)], "v" + random.nextInt(5));
            }
        }
        if (depth > 2)
        {
            if (random.nextBoolean())
            {
                element.appendChild(document.createTextNode(words()));
            }
            return;
        }
        for (int count = random.nextInt(5); count > 0; count--)
        {
            if (random.nextInt(4) == 0 && (element.getLastChild() == null || element.getLastChild() instanceof Element))
            {
                element.appendChild(document.createTextNode(words()));
            }
            else
            {
                Element child = random.nextInt(6) == 0 ? document.createElementNS("urn:n", "n:" + NAMES[random.nextInt(4)]) : document.createElement(NAMES[random.nextInt(4)]);
                element.appendChild(child);
                fill(document, child, depth + 1);
            }
        }
    }

    private void change(Document document)
    {
        for (int changes = 1 + random.nextInt(3); changes > 0; changes--)
        {
            List<Element> elements = new ArrayList<Element>();
            elements.add(document.getDocumentElement());
            NodeList all = document.getDocumentElement().getElementsByTagName("*");
            for (int index = 0; index < all.getLength(); index++)
            {
                elements.add((Element) all.item(index));
            }
            Element element = elements.get(random.nextInt(elements.size()));
            switch (random.nextInt(7))
            {
                case 0 -> element.setAttribute(new String[] { "x", "y", "w" }[random.nextInt(3)], "m" + random.nextInt(5));
                case 1 ->
                {
                    if (element.getAttributes().getLength() > 0)
                    {
                        element.removeAttributeNode((Attr) element.getAttributes().item(0));
                    }
                }
                case 2 ->
                {
                    if (element != document.getDocumentElement())
                    {
                        element.getParentNode().removeChild(element);
                    }
                }
                case 3 ->
                {
                    Element child = document.createElement(NAMES[random.nextInt(4)]);
                    fill(document, child, 2);
                    Node before = element.getChildNodes().getLength() == 0 ? null : element.getChildNodes().item(random.nextInt(element.getChildNodes().getLength()));
                    if (before instanceof Text == false)
                    {
                        element.insertBefore(child, before);
                    }
                }
                case 4, 5 ->
                {
                    for (Node child = element.getFirstChild(); child != null; child = child.getNextSibling())
                    {
                        if (child instanceof Text)
                        {
                            String[] lines = child.getNodeValue().split("\n", -1);
                            lines[random.nextInt(lines.length)] = "changed " + random.nextInt(9);
                            child.setNodeValue(String.join("\n", lines));
                            break;
                        }
                    }
                }
                default ->
                {
                    if (element.getFirstChild() == null)
                    {
                        element.appendChild(document.createTextNode(words()));
                    }
                }
            }
        }
    }

    private void randomRoundTrips(long seed, int runs, XMLDiff.TextDiffType textDiffType, TokenList tokenList) throws Exception
    {
        random = new Random(seed);
        for (int run = 0; run < runs; run++)
        {
            Document base = documentBuilder.newDocument();
            base.appendChild(base.createElement("root"));
            fill(base, base.getDocumentElement(), 0);
            base = parse(xml(base));
            Document mod = parse(xml(base));
            change(mod);
            mod = parse(xml(mod));
            XMLDiff xmlDiff = new XMLDiff();
            xmlDiff.setTextDiffType(textDiffType);
            xmlDiff.setTokenList(tokenList);
            assertRoundTrips(xmlDiff, base, mod);
        }
    }

    @Test
    public void randomDocumentsRoundTrip() throws Exception
    {
        randomRoundTrips(24955, 600, XMLDiff.TextDiffType.USE_DIFFERENCE_BASED_ON_LENGTH, TokenList.NEW_LINE);
        randomRoundTrips(24956, 200, XMLDiff.TextDiffType.ALWAYS_USE_DIFFERENCE, TokenList.WORD_BOUNDRY);
        randomRoundTrips(24957, 200, XMLDiff.TextDiffType.NEVER_USE_DIFFERENCE, TokenList.NEW_LINE);
    }
}
