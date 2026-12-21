package com.delcyon.capo.schema;

import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import javax.xml.validation.Validator;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXParseException;

/**
 * What an XML schema (XSD 1.1) says about the documents it describes, in the form an editor needs: each element's
 * documentation, attributes (their types, allowed values, limits and defaults) and children (how many of each), its
 * co-occurrence constraints (xsd:assert, with the assertion's documentation as the message a person sees), and how it
 * should be laid out. Layout hints go in a declaration's xsd:appinfo, in the {@value #UI_NAMESPACE} namespace:
 * <pre>
 * &lt;ui:element label="{@start}" presentation="node|row" collapsed="false"/&gt;   on an element
 * &lt;ui:attribute widget="text|textarea|number|checkbox|combo|checkboxes" label="Start point" group="Advanced" order="1"
 *               placeholder="/etc" suggest="ReadOnly Content" suggestFrom="//criteria/@name"/&gt;   on an attribute
 * </pre>
 * label is the tree's text for an element ({@attribute} is the attribute's value); presentation="row" shows a
 * repeated child as a row in its parent's table rather than a node of its own.
 * <p>
 * It also checks documents against the schema: text, saying where (line and column), or a DOM, saying which element.
 */
public class SchemaModel
{
    public static final String UI_NAMESPACE = "http://www.delcyon.com/capo/ui";
    private static final String XSD = XMLConstants.W3C_XML_SCHEMA_NS_URI;
    private static final String XSD11 = "http://www.w3.org/XML/XMLSchema/v1.1";
    private static final String CURRENT_ELEMENT = "http://apache.org/xml/properties/dom/current-element-node";

    /** what kind of value an attribute holds, which decides its widget */
    public enum Kind
    {
        STRING, BOOLEAN, INTEGER, ENUMERATION, LIST
    }

    /** one attribute an element can have */
    public static class AttributeDefinition
    {
        public final String name;
        public final boolean required;
        public final String defaultValue;
        public final String documentation;
        public final Kind kind;
        /** allowed values (an enumeration's, or a list's items) -> what each means */
        public final Map<String, String> values;
        public final Long minimum;
        public final Long maximum;
        /** an XSD pattern the value must match, or null */
        public final String pattern;
        public final int minimumLength;
        //layout
        public final String widget;
        public final String label;
        public final String group;
        public final int order;
        public final String placeholder;
        public final List<String> suggestions;
        /** an XPath giving more suggestions from the document itself (the names of its criteria sets, say) */
        public final String suggestFrom;

        AttributeDefinition(String name, boolean required, String defaultValue, String documentation, Kind kind, Map<String, String> values, Long minimum, Long maximum, String pattern, int minimumLength, Element ui, int position)
        {
            this.name = name;
            this.required = required;
            this.defaultValue = defaultValue;
            this.documentation = documentation;
            this.kind = kind;
            this.values = values;
            this.minimum = minimum;
            this.maximum = maximum;
            this.pattern = pattern;
            this.minimumLength = minimumLength;
            this.widget = ui == null ? "" : ui.getAttribute("widget");
            this.label = ui == null || ui.getAttribute("label").isEmpty() ? humanize(name) : ui.getAttribute("label");
            this.group = ui == null ? "" : ui.getAttribute("group");
            this.order = ui == null || ui.getAttribute("order").isEmpty() ? 1000 + position : Integer.parseInt(ui.getAttribute("order"));
            this.placeholder = ui == null ? "" : ui.getAttribute("placeholder");
            this.suggestions = ui == null || ui.getAttribute("suggest").isBlank() ? List.of() : List.of(ui.getAttribute("suggest").trim().split("\\s+"));
            this.suggestFrom = ui == null ? "" : ui.getAttribute("suggestFrom");
        }

        /** "archiveLimit" -> "Archive limit" */
        private String humanize(String attributeName)
        {
            String spaced = attributeName.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase();
            return spaced.isEmpty() ? spaced : Character.toUpperCase(spaced.charAt(0)) + spaced.substring(1);
        }

        private String firstSentence(String text)
        {
            int end = text.indexOf(". ");
            return end < 0 ? text : text.substring(0, end + 1);
        }

        /** what's wrong with a value for this attribute, or null when it's fine; "" means it isn't there */
        public String check(String value)
        {
            if (value == null || value.isEmpty())
            {
                return required ? label + " is required" : null;
            }
            switch (kind)
            {
                case BOOLEAN:
                    return value.equals("true") || value.equals("false") ? null : label + " is true or false";
                case INTEGER:
                    long number;
                    try
                    {
                        number = Long.parseLong(value.trim());
                    }
                    catch (NumberFormatException numberFormatException)
                    {
                        return label + " is a whole number";
                    }
                    if (minimum != null && number < minimum)
                    {
                        return label + " is at least " + minimum;
                    }
                    if (maximum != null && number > maximum)
                    {
                        return label + " is at most " + maximum;
                    }
                    return null;
                case ENUMERATION:
                    return values.containsKey(value) ? null : label + " is one of " + String.join(", ", values.keySet());
                case LIST:
                    for (String item : value.trim().split("\\s+"))
                    {
                        if (values.containsKey(item) == false)
                        {
                            return "'" + item + "' isn't one of " + String.join(", ", values.keySet());
                        }
                    }
                    return value.isBlank() && minimumLength > 0 ? label + " needs at least " + minimumLength : null;
                default:
                    if (value.length() < minimumLength)
                    {
                        return label + " is at least " + minimumLength + " characters";
                    }
                    if (pattern != null)
                    {
                        try
                        {
                            if (Pattern.matches(pattern, value) == false)
                            {
                                return label + ": " + (documentation.isEmpty() ? "doesn't fit " + pattern : firstSentence(documentation));
                            }
                        }
                        catch (PatternSyntaxException patternSyntaxException)
                        {
                            return null; //an XSD pattern Java can't read: the schema check on save still applies
                        }
                    }
                    return null;
            }
        }
    }

    /** a child an element can have, and how many */
    public static class ChildDefinition
    {
        public final ElementDefinition element;
        public final int minimumOccurs;
        /** -1 for unbounded */
        public final int maximumOccurs;

        ChildDefinition(ElementDefinition element, int minimumOccurs, int maximumOccurs)
        {
            this.element = element;
            this.minimumOccurs = minimumOccurs;
            this.maximumOccurs = maximumOccurs;
        }
    }

    /** a co-occurrence constraint: an XPath 2.0 test on the element, and what to tell a person when it fails */
    public static class Assertion
    {
        public final String test;
        public final String message;

        Assertion(String test, String message)
        {
            this.test = test;
            this.message = message;
        }
    }

    /** one element the schema describes */
    public static class ElementDefinition
    {
        public final String name;
        public String documentation = "";
        public final List<AttributeDefinition> attributes = new ArrayList<AttributeDefinition>();
        public final Map<String, ChildDefinition> children = new LinkedHashMap<String, ChildDefinition>();
        public final List<Assertion> assertions = new ArrayList<Assertion>();
        //layout
        public String labelTemplate = "";
        /** node: its own node in the tree; row: a row in its parent's table */
        public String presentation = "node";
        public boolean collapsed = false;

        ElementDefinition(String name)
        {
            this.name = name;
        }

        public AttributeDefinition getAttribute(String attributeName)
        {
            for (AttributeDefinition attribute : attributes)
            {
                if (attribute.name.equals(attributeName))
                {
                    return attribute;
                }
            }
            return null;
        }

        /** the attributes in the order a form shows them: by group (ungrouped first), then order */
        public List<AttributeDefinition> getAttributesInOrder()
        {
            List<AttributeDefinition> ordered = new ArrayList<AttributeDefinition>(attributes);
            ordered.sort((first, second) -> first.group.equals(second.group) ? Integer.compare(first.order, second.order) : first.group.isEmpty() ? -1 : second.group.isEmpty() ? 1 : first.group.compareTo(second.group));
            return ordered;
        }

        /** the text a tree shows for an element: its label template filled in, or its name and first identifying value */
        public String label(Element element)
        {
            if (labelTemplate.isEmpty() == false)
            {
                StringBuilder label = new StringBuilder();
                java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("\\{@([A-Za-z0-9_.:-]+)\\}").matcher(labelTemplate);
                int last = 0;
                while (matcher.find())
                {
                    label.append(labelTemplate, last, matcher.start()).append(element.getAttribute(matcher.group(1)));
                    last = matcher.end();
                }
                label.append(labelTemplate.substring(last));
                return label.toString().trim();
            }
            for (AttributeDefinition attribute : attributes)
            {
                if (attribute.required && element.getAttribute(attribute.name).isEmpty() == false)
                {
                    return name + " " + element.getAttribute(attribute.name);
                }
            }
            return name;
        }

        /** whether another child of this kind may be added, given how many there are */
        public boolean canAdd(String childName, int existing)
        {
            ChildDefinition child = children.get(childName);
            return child != null && (child.maximumOccurs < 0 || existing < child.maximumOccurs);
        }
    }

    /** problems with a document: by element, and those that couldn't be pinned to one */
    public static class Problems
    {
        public final Map<Element, List<String>> byElement = new IdentityHashMap<Element, List<String>>();
        public final List<String> general = new ArrayList<String>();

        public boolean isEmpty()
        {
            return byElement.isEmpty() && general.isEmpty();
        }

        public int count()
        {
            int count = general.size();
            for (List<String> problems : byElement.values())
            {
                count += problems.size();
            }
            return count;
        }

        public List<String> get(Element element)
        {
            return byElement.getOrDefault(element, List.of());
        }

        void add(Element element, String problem)
        {
            if (element == null)
            {
                if (general.contains(problem) == false)
                {
                    general.add(problem);
                }
            }
            else
            {
                List<String> problems = byElement.computeIfAbsent(element, key -> new ArrayList<String>());
                if (problems.contains(problem) == false)
                {
                    problems.add(problem);
                }
            }
        }
    }

    private final byte[] xsd;
    private final Schema schema;
    private final Document schemaDocument;
    private final Map<String, ElementDefinition> roots = new LinkedHashMap<String, ElementDefinition>();
    private final Map<Element, ElementDefinition> declarations = new IdentityHashMap<Element, ElementDefinition>();
    private final List<Assertion> allAssertions = new ArrayList<Assertion>();

    public SchemaModel(byte[] xsd) throws Exception
    {
        this.xsd = xsd.clone();
        //XSD 1.1, for co-occurrence constraints (xsd:assert); Xerces' 1.1 build is in capo's lib
        schema = SchemaFactory.newInstance(XSD11).newSchema(new StreamSource(new ByteArrayInputStream(xsd)));
        schemaDocument = newDocumentBuilderFactory().newDocumentBuilder().parse(new ByteArrayInputStream(xsd));
        for (Element element : children(schemaDocument.getDocumentElement(), "element"))
        {
            roots.put(element.getAttribute("name"), definitionFor(element));
        }
    }

    /** a namespace-aware JDK DOM: capo's own default DOM doesn't do schemas or comments the way an editor needs */
    public DocumentBuilderFactory newDocumentBuilderFactory()
    {
        DocumentBuilderFactory documentBuilderFactory = DocumentBuilderFactory.newDefaultInstance();
        documentBuilderFactory.setNamespaceAware(true);
        return documentBuilderFactory;
    }

    /** parses text into a DOM an editor can work on (comments kept) */
    public Document parse(String text) throws Exception
    {
        return newDocumentBuilderFactory().newDocumentBuilder().parse(new org.xml.sax.InputSource(new StringReader(text)));
    }

    public byte[] getBytes()
    {
        return xsd.clone();
    }

    /** the documents' possible roots, by name */
    public Map<String, ElementDefinition> getRoots()
    {
        return roots;
    }

    /** an element's definition, by where it is in its document; null when the schema doesn't describe it */
    public ElementDefinition definitionOf(Element element)
    {
        List<String> names = new ArrayList<String>();
        for (Node node = element; node instanceof Element; node = node.getParentNode())
        {
            names.add(0, ((Element) node).getLocalName() == null ? node.getNodeName() : ((Element) node).getLocalName());
        }
        return definitionAt(names);
    }

    /** the definition at a path of element names from the root ("policy", "ruleGroup", "rule") */
    public ElementDefinition definitionAt(List<String> names)
    {
        if (names.isEmpty())
        {
            return null;
        }
        ElementDefinition definition = roots.get(names.get(0));
        for (int index = 1; index < names.size() && definition != null; index++)
        {
            ChildDefinition child = definition.children.get(names.get(index));
            definition = child == null ? null : child.element;
        }
        return definition;
    }

    // ===================================== validation =====================================

    /** what's wrong with a document by the schema, as "line 12, column 40: ..." lines; none when it's fine */
    public List<String> validate(String text)
    {
        List<String> problems = new ArrayList<String>();
        Validator validator = schema.newValidator();
        validator.setErrorHandler(new ErrorHandler()
        {
            @Override
            public void warning(SAXParseException exception)
            {
            }

            @Override
            public void error(SAXParseException exception)
            {
                problems.add(where(exception) + message(exception));
            }

            @Override
            public void fatalError(SAXParseException exception)
            {
                problems.add(where(exception) + message(exception));
            }
        });
        try
        {
            validator.validate(new StreamSource(new StringReader(text)));
        }
        catch (SAXParseException saxParseException)
        {
            String problem = where(saxParseException) + message(saxParseException);
            if (problems.contains(problem) == false)
            {
                problems.add(problem);
            }
        }
        catch (Exception exception)
        {
            problems.add(exception.getMessage());
        }
        return merge(problems);
    }

    /** what's wrong with a document by the schema, by the element each problem is in */
    public Problems validate(Document document)
    {
        Problems problems = new Problems();
        Validator validator = schema.newValidator();
        validator.setErrorHandler(new ErrorHandler()
        {
            @Override
            public void warning(SAXParseException exception)
            {
            }

            @Override
            public void error(SAXParseException exception)
            {
                problems.add(currentElement(validator), message(exception));
            }

            @Override
            public void fatalError(SAXParseException exception)
            {
                problems.add(currentElement(validator), message(exception));
            }
        });
        try
        {
            validator.validate(new DOMSource(document));
        }
        catch (SAXParseException saxParseException)
        {
            problems.add(currentElement(validator), message(saxParseException));
        }
        catch (Exception exception)
        {
            problems.add(null, exception.getMessage());
        }
        //the parser reports a bad value twice (the rule it breaks, then the attribute): one line each, said the schema's way
        for (Map.Entry<Element, List<String>> entry : problems.byElement.entrySet())
        {
            List<String> said = new ArrayList<String>();
            for (String problem : merge(entry.getValue()))
            {
                String plain = plainly(entry.getKey(), problem);
                if (said.contains(plain) == false)
                {
                    said.add(plain);
                }
            }
            entry.setValue(said);
        }
        return problems;
    }

    private static final java.util.regex.Pattern BAD_VALUE = java.util.regex.Pattern.compile("^The value '(.*)' of attribute '([^']+)' on element '[^']+' is not valid.*", java.util.regex.Pattern.DOTALL);
    private static final java.util.regex.Pattern MISSING = java.util.regex.Pattern.compile("^Attribute '([^']+)' must appear on element '[^']+'\\..*", java.util.regex.Pattern.DOTALL);

    /** a parser's message about an attribute, in the schema's own terms: "Severity is at most 10000" */
    private String plainly(Element element, String problem)
    {
        ElementDefinition definition = definitionOf(element);
        if (definition == null)
        {
            return problem;
        }
        java.util.regex.Matcher badValue = BAD_VALUE.matcher(problem);
        if (badValue.matches() && definition.getAttribute(badValue.group(2)) != null)
        {
            AttributeDefinition attribute = definition.getAttribute(badValue.group(2));
            String check = attribute.check(badValue.group(1));
            if (check != null)
            {
                return check;
            }
            String documentation = attribute.documentation;
            int end = documentation.indexOf(". ");
            return attribute.label + " '" + badValue.group(1) + "' isn't allowed" + (documentation.isEmpty() ? "" : ": " + (end < 0 ? documentation : documentation.substring(0, end + 1)));
        }
        java.util.regex.Matcher missing = MISSING.matcher(problem);
        if (missing.matches() && definition.getAttribute(missing.group(1)) != null)
        {
            return definition.getAttribute(missing.group(1)).label + " is required";
        }
        return problem;
    }

    private Element currentElement(Validator validator)
    {
        try
        {
            Object node = validator.getProperty(CURRENT_ELEMENT);
            return node instanceof Element ? (Element) node : null;
        }
        catch (Exception exception)
        {
            return null;
        }
    }

    private String where(SAXParseException exception)
    {
        return "line " + exception.getLineNumber() + ", column " + exception.getColumnNumber() + ": ";
    }

    /**
     * A person's message for a parser error: without its code ("cvc-complex-type.2.4.a: "), and for a failed assertion,
     * the assertion's own documentation.
     */
    private String message(SAXParseException exception)
    {
        String message = exception.getMessage() == null ? exception.toString() : exception.getMessage();
        if (message.startsWith("cvc-assertion"))
        {
            for (Assertion assertion : allAssertions)
            {
                if (message.contains(assertion.test))
                {
                    return assertion.message;
                }
            }
        }
        return message.replaceFirst("^cvc-[A-Za-z0-9.-]+: ", "");
    }

    /** "the attribute's message (the rule it breaks)" for each pair the parser reports at the same place */
    private List<String> merge(List<String> problems)
    {
        Map<String, List<String>> byPlace = new LinkedHashMap<String, List<String>>();
        for (String problem : problems)
        {
            boolean placed = problem.startsWith("line ");
            int colon = placed ? problem.indexOf(": ") : -1;
            String place = colon < 0 ? "" : problem.substring(0, colon + 2);
            byPlace.computeIfAbsent(place, key -> new ArrayList<String>()).add(colon < 0 ? problem : problem.substring(colon + 2));
        }
        List<String> merged = new ArrayList<String>();
        for (Map.Entry<String, List<String>> place : byPlace.entrySet())
        {
            List<String> messages = place.getValue();
            for (int index = 0; index < messages.size(); index++)
            {
                String message = messages.get(index);
                if (index + 1 < messages.size() && messages.get(index + 1).startsWith("The value") && message.startsWith("The value") == false)
                {
                    message = messages.get(index + 1) + " (" + message.replaceFirst("\\.$", "") + ")";
                    index++;
                }
                if (merged.contains(place.getKey() + message) == false)
                {
                    merged.add(place.getKey() + message);
                }
            }
        }
        return merged;
    }

    // ===================================== help at a cursor =====================================

    /** the element names open at a cursor in a document's text, outermost first, counting the tag the cursor is in */
    public List<String> openElementsAt(String text, int cursor)
    {
        cursor = Math.max(0, Math.min(cursor, text.length()));
        List<String> open = new ArrayList<String>();
        int index = 0;
        while (index < cursor)
        {
            int start = text.indexOf('<', index);
            if (start < 0 || start >= cursor)
            {
                break;
            }
            if (text.startsWith("<!--", start))
            {
                int end = text.indexOf("-->", start);
                index = end < 0 ? text.length() : end + 3;
                continue;
            }
            if (text.startsWith("<?", start) || text.startsWith("<!", start))
            {
                int end = text.indexOf('>', start);
                index = end < 0 ? text.length() : end + 1;
                continue;
            }
            int end = text.indexOf('>', start);
            boolean closing = text.startsWith("</", start);
            int nameStart = start + (closing ? 2 : 1);
            int nameEnd = nameStart;
            while (nameEnd < text.length() && (Character.isLetterOrDigit(text.charAt(nameEnd)) || "_-.:".indexOf(text.charAt(nameEnd)) >= 0))
            {
                nameEnd++;
            }
            String name = text.substring(nameStart, nameEnd);
            if (end < 0 || end >= cursor)
            {
                if (closing == false && name.isEmpty() == false)
                {
                    open.add(name);
                }
                break;
            }
            if (closing)
            {
                int last = open.lastIndexOf(name);
                if (last >= 0)
                {
                    open.subList(last, open.size()).clear();
                }
            }
            else if (name.isEmpty() == false && text.charAt(end - 1) != '/')
            {
                open.add(name);
            }
            index = end + 1;
        }
        return open;
    }

    /** the deepest element the schema describes at a cursor, or the document's root (or the first root) outside them */
    public List<String> describedPathAt(String text, int cursor)
    {
        List<String> open = openElementsAt(text, cursor);
        while (open.isEmpty() == false && definitionAt(open) == null)
        {
            open.remove(open.size() - 1);
        }
        if (open.isEmpty())
        {
            for (String root : roots.keySet())
            {
                if (text.contains("<" + root))
                {
                    return new ArrayList<String>(List.of(root));
                }
            }
            if (roots.isEmpty() == false)
            {
                open.add(roots.keySet().iterator().next());
            }
        }
        return open;
    }

    // ===================================== reading the schema =====================================

    private ElementDefinition definitionFor(Element declaration)
    {
        ElementDefinition definition = declarations.get(declaration);
        if (definition != null)
        {
            return definition;
        }
        definition = new ElementDefinition(declaration.getAttribute("name"));
        declarations.put(declaration, definition); //before its children, for recursive schemas
        Element type = typeOf(declaration);
        definition.documentation = documentation(declaration);
        if (definition.documentation.isEmpty() && type != null)
        {
            definition.documentation = documentation(type);
        }
        Element ui = uiHint(declaration, "element");
        //then its type's, and the types it extends
        for (Element base = type; ui == null && base != null; base = baseOf(base))
        {
            ui = uiHint(base, "element");
            if (definition.documentation.isEmpty())
            {
                definition.documentation = documentation(base);
            }
        }
        if (ui != null)
        {
            definition.labelTemplate = ui.getAttribute("label");
            definition.presentation = ui.getAttribute("presentation").isEmpty() ? "node" : ui.getAttribute("presentation");
            definition.collapsed = "true".equals(ui.getAttribute("collapsed"));
        }
        if (type != null)
        {
            collect(type, definition, 1, 1);
        }
        return definition;
    }

    /** a complex type's attributes, children and assertions, its base type's first */
    private void collect(Element complexType, ElementDefinition definition, int groupMinimum, int groupMaximum)
    {
        for (Element child : children(complexType, null))
        {
            switch (child.getLocalName())
            {
                case "attribute":
                    definition.attributes.add(attributeDefinition(child, definition.attributes.size()));
                    break;
                case "assert":
                    Assertion assertion = new Assertion(child.getAttribute("test"), documentation(child).isEmpty() ? "This has to hold: " + child.getAttribute("test") : documentation(child));
                    definition.assertions.add(assertion);
                    allAssertions.add(assertion);
                    break;
                case "sequence":
                case "choice":
                case "all":
                case "group":
                    particles(child, definition, groupMinimum, groupMaximum);
                    break;
                case "complexContent":
                    for (Element extension : children(child, null))
                    {
                        Element base = namedType("complexType", extension.getAttribute("base"));
                        if (base != null)
                        {
                            collect(base, definition, groupMinimum, groupMaximum);
                        }
                        collect(extension, definition, groupMinimum, groupMaximum);
                    }
                    break;
                default:
                    break;
            }
        }
    }

    /**
     * a sequence's, choice's or all's elements (and those of the sequences, choices and groups in it), or a group
     * reference's group's: the schema's own elements, never copies, so a recursive one (and inside or inside and) is
     * found as already defined
     */
    private void particles(Element compositor, ElementDefinition definition, int groupMinimum, int groupMaximum)
    {
        if (compositor.getLocalName().equals("group"))
        {
            Element group = namedType("group", compositor.getAttribute("ref"));
            if (group == null)
            {
                return;
            }
            int minimum = occurs(compositor.getAttribute("minOccurs"), 1) * groupMinimum;
            int maximum = multiply(occurs(compositor.getAttribute("maxOccurs"), 1), groupMaximum);
            for (Element inside : children(group, null))
            {
                if (inside.getLocalName().matches("sequence|choice|all"))
                {
                    particles(inside, definition, minimum, maximum);
                }
            }
            return;
        }
        int minimum = compositor.getLocalName().equals("choice") ? 0 : occurs(compositor.getAttribute("minOccurs"), 1) * groupMinimum;
        int maximum = multiply(occurs(compositor.getAttribute("maxOccurs"), 1), groupMaximum);
        for (Element particle : children(compositor, null))
        {
            if (particle.getLocalName().equals("element"))
            {
                ElementDefinition childDefinition = definitionFor(particle);
                definition.children.put(childDefinition.name, new ChildDefinition(childDefinition, occurs(particle.getAttribute("minOccurs"), 1) * minimum, multiply(occurs(particle.getAttribute("maxOccurs"), 1), maximum)));
            }
            else if (particle.getLocalName().matches("sequence|choice|all|group"))
            {
                particles(particle, definition, minimum, maximum);
            }
        }
    }

    private int occurs(String value, int fallback)
    {
        return value.isEmpty() ? fallback : value.equals("unbounded") ? -1 : Integer.parseInt(value);
    }

    private int multiply(int first, int second)
    {
        return first < 0 || second < 0 ? -1 : first * second;
    }

    private AttributeDefinition attributeDefinition(Element attribute, int position)
    {
        String documentation = documentation(attribute);
        Map<String, String> values = new LinkedHashMap<String, String>();
        Kind kind = Kind.STRING;
        Long minimum = null;
        Long maximum = null;
        String pattern = null;
        int minimumLength = 0;
        String type = attribute.getAttribute("type");
        Element simpleType = type.isEmpty() ? children(attribute, "simpleType").stream().findFirst().orElse(null) : namedType("simpleType", type);
        String builtIn = type;
        //follow the type's restrictions down to a built-in type, collecting facets on the way
        for (int depth = 0; simpleType != null && depth < 6; depth++)
        {
            if (documentation.isEmpty())
            {
                documentation = documentation(simpleType);
            }
            Element list = children(simpleType, "list").stream().findFirst().orElse(null);
            if (list != null)
            {
                kind = Kind.LIST;
                enumerations(namedType("simpleType", list.getAttribute("itemType")), values);
            }
            Element restriction = children(simpleType, "restriction").stream().findFirst().orElse(null);
            if (restriction == null)
            {
                break;
            }
            for (Element facet : children(restriction, null))
            {
                switch (facet.getLocalName())
                {
                    case "enumeration":
                        if (kind != Kind.LIST)
                        {
                            kind = Kind.ENUMERATION;
                        }
                        values.put(facet.getAttribute("value"), documentation(facet));
                        break;
                    case "minInclusive":
                        minimum = minimum == null ? Long.valueOf(facet.getAttribute("value")) : minimum;
                        break;
                    case "maxInclusive":
                        maximum = maximum == null ? Long.valueOf(facet.getAttribute("value")) : maximum;
                        break;
                    case "pattern":
                        pattern = pattern == null ? facet.getAttribute("value") : pattern;
                        break;
                    case "minLength":
                        minimumLength = Math.max(minimumLength, Integer.parseInt(facet.getAttribute("value")));
                        break;
                    case "simpleType":
                        Element inner = children(facet, "list").stream().findFirst().orElse(null);
                        if (inner != null)
                        {
                            kind = Kind.LIST;
                            enumerations(namedType("simpleType", inner.getAttribute("itemType")), values);
                        }
                        break;
                    default:
                        break;
                }
            }
            builtIn = restriction.getAttribute("base");
            simpleType = builtIn.isEmpty() ? null : namedType("simpleType", builtIn);
        }
        String base = builtIn.contains(":") ? builtIn.substring(builtIn.indexOf(':') + 1) : builtIn;
        if (kind == Kind.STRING)
        {
            if (base.equals("boolean"))
            {
                kind = Kind.BOOLEAN;
            }
            else if (base.matches("int|integer|long|short|positiveInteger|nonNegativeInteger|negativeInteger|nonPositiveInteger"))
            {
                kind = Kind.INTEGER;
                if (base.equals("positiveInteger"))
                {
                    minimum = minimum == null ? 1L : minimum;
                }
                if (base.equals("nonNegativeInteger"))
                {
                    minimum = minimum == null ? 0L : minimum;
                }
            }
        }
        return new AttributeDefinition(attribute.getAttribute("name"), "required".equals(attribute.getAttribute("use")), attribute.getAttribute("default"), documentation, kind, values, minimum, maximum, pattern, minimumLength, uiHint(attribute, "attribute"), position);
    }

    private void enumerations(Element simpleType, Map<String, String> values)
    {
        if (simpleType == null)
        {
            return;
        }
        NodeList enumerations = simpleType.getElementsByTagNameNS(XSD, "enumeration");
        for (int index = 0; index < enumerations.getLength(); index++)
        {
            Element enumeration = (Element) enumerations.item(index);
            values.put(enumeration.getAttribute("value"), documentation(enumeration));
        }
    }

    /** the complex type a type extends, or null */
    private Element baseOf(Element complexType)
    {
        for (Element content : children(complexType, "complexContent"))
        {
            for (Element extension : children(content, null))
            {
                return namedType("complexType", extension.getAttribute("base"));
            }
        }
        return null;
    }

    private Element typeOf(Element declaration)
    {
        Element inline = children(declaration, "complexType").stream().findFirst().orElse(null);
        return inline != null ? inline : declaration.hasAttribute("type") ? namedType("complexType", declaration.getAttribute("type")) : null;
    }

    private Element namedType(String kind, String name)
    {
        String localName = name.contains(":") ? name.substring(name.indexOf(':') + 1) : name;
        for (Element type : children(schemaDocument.getDocumentElement(), kind))
        {
            if (type.getAttribute("name").equals(localName))
            {
                return type;
            }
        }
        return null;
    }

    private String documentation(Element element)
    {
        for (Element annotation : children(element, "annotation"))
        {
            for (Element documentation : children(annotation, "documentation"))
            {
                return documentation.getTextContent().trim().replaceAll("\\s+", " ");
            }
        }
        return "";
    }

    /** a ui: layout hint in a declaration's appinfo */
    private Element uiHint(Element declaration, String localName)
    {
        for (Element annotation : children(declaration, "annotation"))
        {
            for (Element appinfo : children(annotation, "appinfo"))
            {
                NodeList hints = appinfo.getElementsByTagNameNS(UI_NAMESPACE, localName);
                if (hints.getLength() > 0)
                {
                    return (Element) hints.item(0);
                }
            }
        }
        return null;
    }

    private List<Element> children(Element parent, String localName)
    {
        List<Element> elements = new ArrayList<Element>();
        NodeList nodes = parent.getChildNodes();
        for (int index = 0; index < nodes.getLength(); index++)
        {
            Node node = nodes.item(index);
            if (node.getNodeType() == Node.ELEMENT_NODE && XSD.equals(node.getNamespaceURI()) && (localName == null || localName.equals(node.getLocalName())))
            {
                elements.add((Element) node);
            }
        }
        return elements;
    }
}
