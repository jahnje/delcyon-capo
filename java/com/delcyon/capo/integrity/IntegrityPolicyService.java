package com.delcyon.capo.integrity;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.ReleaseService;
import com.delcyon.capo.server.RepositoryDocuments;

/**
 * Integrity policies, kept in the repository under /integrity:
 * <ul>
 * <li>policies/&lt;name&gt;.xml - the base policies</li>
 * <li>modifications/tags/&lt;tag&gt;.xml, modifications/clients/&lt;client&gt;.xml - the changes a tag's clients, or one
 * client, get on top of their base</li>
 * <li>assignments.xml - the default base policy</li>
 * </ul>
 * A client's effective policy: its base (named by its own modification, else by its tags' modifications - which must
 * agree - else the default), then its tags' modifications in tag order, then its own. Tags come from the client's
 * release settings, which are the one place a client's tags are kept.
 */
public class IntegrityPolicyService implements RepositoryDocuments, com.delcyon.capo.security.Secured
{
    public static final String INTEGRITY = "repo:/integrity";
    public static final String POLICIES = INTEGRITY + "/policies";
    public static final String MODIFICATIONS = INTEGRITY + "/modifications";
    public static final String ASSIGNMENTS = INTEGRITY + "/assignments.xml";
    /** the base policies a new server starts with, from defaults/integrity/ */
    private static final String[] SHIPPED_POLICIES = { "linux-base" };
    private static final String NAME_PATTERN = "[A-Za-z0-9._-]+";

    /** whose modification: a tag's, or one client's */
    public enum Target
    {
        tag("tags"), client("clients");

        private final String directory;

        Target(String directory)
        {
            this.directory = directory;
        }
    }

    private final ReleaseService releaseService;
    /** the schema policies and modifications follow: defaults/integrity/integrity-policy.xsd */
    public static final String SCHEMA = "defaults/integrity/integrity-policy.xsd";
    private com.delcyon.capo.schema.SchemaModel schema;

    public IntegrityPolicyService(ReleaseService releaseService)
    {
        this.releaseService = releaseService;
    }

    /** makes /integrity, with the shipped base policies and linux-base as the default, the first time */
    public void ensureIntegrityNode() throws Exception
    {
        node(INTEGRITY);
        if (listPolicies().isEmpty())
        {
            for (String name : SHIPPED_POLICIES)
            {
                try (InputStream inputStream = IntegrityPolicyService.class.getClassLoader().getResourceAsStream("defaults/integrity/" + name + ".xml"))
                {
                    if (inputStream == null)
                    {
                        CapoApplication.logger.log(Level.WARNING, "defaults/integrity/" + name + ".xml isn't in this build");
                        continue;
                    }
                    savePolicy(new String(inputStream.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            if (getDefaultPolicy().isEmpty() && listPolicies().contains(SHIPPED_POLICIES[0]))
            {
                setDefaultPolicy(SHIPPED_POLICIES[0]);
            }
        }
    }

    // ===================================== base policies =====================================

    public List<String> listPolicies() throws Exception
    {
        List<String> policies = new ArrayList<String>();
        for (String file : childNames(POLICIES))
        {
            if (file.endsWith(".xml"))
            {
                policies.add(file.substring(0, file.length() - ".xml".length()));
            }
        }
        return policies;
    }

    /** a base policy's text, as it was saved */
    public String getPolicyText(String name) throws Exception
    {
        byte[] content = readBytes(policyURI(name));
        if (content == null)
        {
            throw new IllegalArgumentException("There's no policy " + name);
        }
        return new String(content, StandardCharsets.UTF_8);
    }

    /** the schema policies and modifications are checked against, and the editor's help comes from */
    public synchronized com.delcyon.capo.schema.SchemaModel getSchema() throws Exception
    {
        if (schema == null)
        {
            try (InputStream inputStream = IntegrityPolicyService.class.getClassLoader().getResourceAsStream(SCHEMA))
            {
                if (inputStream == null)
                {
                    throw new java.io.IOException(SCHEMA + " isn't in this build");
                }
                schema = new com.delcyon.capo.schema.SchemaModel(inputStream.readAllBytes());
            }
        }
        return schema;
    }

    /** refuses text that doesn't fit the schema, saying where */
    private void checkSchema(String text) throws Exception
    {
        List<String> problems = getSchema().validate(text);
        if (problems.isEmpty() == false)
        {
            throw new IllegalArgumentException("It doesn't fit the schema:\n" + String.join("\n", problems));
        }
    }

    public IntegrityPolicy getPolicy(String name) throws Exception
    {
        return new IntegrityPolicy(parse(getPolicyText(name)));
    }

    /** checks and saves a base policy (a new version if it's there already); its name is in its text. Returns the name. */
    public String savePolicy(String text) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_INTEGRITY, null);
        checkSchema(text);
        IntegrityPolicy policy = new IntegrityPolicy(parse(text));
        //every modification built on it has to still apply
        for (Target target : Target.values())
        {
            for (String name : listModifications(target))
            {
                Element modification = parse(getModificationText(target, name));
                if (policy.getName().equals(baseOf(modification, getDefaultPolicy())))
                {
                    try
                    {
                        new IntegrityPolicy(parse(text)).apply(modification, target + " " + name);
                    }
                    catch (IllegalArgumentException illegalArgumentException)
                    {
                        throw new IllegalArgumentException("That would break " + target + " " + name + "'s modification: " + illegalArgumentException.getMessage());
                    }
                }
            }
        }
        writeBytes(policyURI(policy.getName()), text.getBytes(StandardCharsets.UTF_8));
        return policy.getName();
    }

    /** removes a base policy no modification is built on and that isn't the default */
    public void deletePolicy(String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_INTEGRITY, null);
        if (name.equals(getDefaultPolicy()))
        {
            throw new IllegalArgumentException(name + " is the default policy");
        }
        for (Target target : Target.values())
        {
            for (String modificationName : listModifications(target))
            {
                if (name.equals(parse(getModificationText(target, modificationName)).getAttribute("base")))
                {
                    throw new IllegalArgumentException(target + " " + modificationName + "'s modification is built on " + name);
                }
            }
        }
        delete(policyURI(name));
    }

    public String getDefaultPolicy() throws Exception
    {
        Document assignments = readDocument(ASSIGNMENTS);
        return assignments == null ? "" : assignments.getDocumentElement().getAttribute("default");
    }

    public void setDefaultPolicy(String name) throws Exception
    {
        require(com.delcyon.capo.security.Permission.LIBRARY_INTEGRITY, null);
        if (listPolicies().contains(name) == false)
        {
            throw new IllegalArgumentException("There's no policy " + name);
        }
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        Element assignments = document.createElement("assignments");
        assignments.setAttribute("default", name);
        document.appendChild(assignments);
        writeDocument(ASSIGNMENTS, document);
    }

    // ===================================== modifications =====================================

    /** the tags or clients that have a modification */
    public List<String> listModifications(Target target) throws Exception
    {
        List<String> names = new ArrayList<String>();
        for (String file : childNames(MODIFICATIONS + "/" + target.directory))
        {
            if (file.endsWith(".xml"))
            {
                names.add(file.substring(0, file.length() - ".xml".length()));
            }
        }
        return names;
    }

    /** a modification's text, or "" if there isn't one */
    public String getModificationText(Target target, String name) throws Exception
    {
        byte[] content = readBytes(modificationURI(target, name));
        return content == null ? "" : new String(content, StandardCharsets.UTF_8);
    }

    /**
     * Checks and saves a tag's or client's modification - checked by applying it to its base - or removes it when text
     * is blank or an empty &lt;modification/&gt;.
     */
    /**
     * A client's modification is changed by someone who may approve its integrity changes; a tag's, by someone who may
     * on every server with the tag (with none, by someone who may edit the library).
     */
    private void requireModification(Target target, String name) throws Exception
    {
        List<String> clients = target == Target.client ? List.of(name) : releaseService.clientsTagged(name);
        for (String clientID : clients)
        {
            require(com.delcyon.capo.security.Permission.INTEGRITY_APPROVE, clientID);
        }
        if (clients.isEmpty())
        {
            require(com.delcyon.capo.security.Permission.LIBRARY_INTEGRITY, null);
        }
    }

    public void saveModification(Target target, String name, String text) throws Exception
    {
        requireModification(target, name);
        if (text == null || text.isBlank())
        {
            delete(modificationURI(target, name));
            return;
        }
        checkSchema(text);
        Element modification = parse(text);
        String base = baseOf(modification, getDefaultPolicy());
        if (base.isEmpty())
        {
            throw new IllegalArgumentException("There's no default policy; give the modification a base=\"...\"");
        }
        getPolicy(base).apply(modification, target + " " + name);
        writeBytes(modificationURI(target, name), text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Adds one element to a tag's or client's modification - a stop point, an override - replacing one of the same kind
     * for the same path (an override's attributes are merged, so setting a severity keeps its criteria). Checked like
     * any save.
     */
    public void addToModification(Target target, String name, String elementName, Map<String, String> attributes) throws Exception
    {
        requireModification(target, name);
        String text = getModificationText(target, name);
        org.w3c.dom.Document document = getSchema().parse(text.isBlank() ? "<modification/>" : text);
        Element modification = document.getDocumentElement();
        String path = attributes.get("path");
        Element element = null;
        NodeList existing = modification.getElementsByTagName(elementName);
        for (int index = 0; index < existing.getLength(); index++)
        {
            Element candidate = (Element) existing.item(index);
            if (path != null && path.equals(candidate.getAttribute("path")))
            {
                element = candidate;
            }
        }
        if (element == null)
        {
            element = document.createElementNS(null, elementName);
            modification.appendChild(element);
        }
        for (Map.Entry<String, String> attribute : attributes.entrySet())
        {
            element.setAttributeNS(null, attribute.getKey(), attribute.getValue());
        }
        saveModification(target, name, serialize(document));
    }

    /**
     * Says in a tag's or client's modification whether a mounted filesystem is walked into (watch true or false), or
     * takes back what it said (null): then, for a client whose tags or base still say something of it, its own
     * modification puts it back to its kind (removeFilesystem). Checked like any save.
     */
    public void setFilesystem(Target target, String name, String path, Boolean watch) throws Exception
    {
        requireModification(target, name);
        String text = getModificationText(target, name);
        org.w3c.dom.Document document = getSchema().parse(text.isBlank() ? "<modification/>" : text);
        Element modification = document.getDocumentElement();
        for (String elementName : List.of("filesystem", "removeFilesystem"))
        {
            NodeList existing = modification.getElementsByTagName(elementName);
            for (int index = existing.getLength() - 1; index >= 0; index--)
            {
                Element candidate = (Element) existing.item(index);
                if (path.equals(candidate.getAttribute("path")))
                {
                    modification.removeChild(candidate);
                }
            }
        }
        if (watch != null)
        {
            Element element = document.createElementNS(null, "filesystem");
            element.setAttributeNS(null, "path", path);
            element.setAttributeNS(null, "watch", watch.toString());
            modification.appendChild(element);
        }
        saveModification(target, name, serialize(document));
        if (watch == null && target == Target.client && getEffectivePolicy(name).watchesFilesystem(path) != null)
        {
            Element element = document.createElementNS(null, "removeFilesystem");
            element.setAttributeNS(null, "path", path);
            modification.appendChild(element);
            saveModification(target, name, serialize(document));
        }
    }

    /** a document as evenly indented text, comments kept */
    private String serialize(org.w3c.dom.Document document) throws Exception
    {
        removeWhitespace(document.getDocumentElement());
        javax.xml.transform.Transformer transformer = javax.xml.transform.TransformerFactory.newDefaultInstance().newTransformer();
        transformer.setOutputProperty(javax.xml.transform.OutputKeys.INDENT, "yes");
        transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "4");
        document.setXmlStandalone(true);
        java.io.StringWriter writer = new java.io.StringWriter();
        transformer.transform(new javax.xml.transform.dom.DOMSource(document), new javax.xml.transform.stream.StreamResult(writer));
        return writer.toString().replaceFirst("\\?><", "?>\n<");
    }

    private void removeWhitespace(Element element)
    {
        NodeList children = element.getChildNodes();
        for (int index = children.getLength() - 1; index >= 0; index--)
        {
            Node child = children.item(index);
            if (child.getNodeType() == Node.TEXT_NODE && child.getTextContent().isBlank())
            {
                element.removeChild(child);
            }
            else if (child instanceof Element)
            {
                removeWhitespace((Element) child);
            }
        }
    }

    // ===================================== effective policy =====================================

    /** a client's effective policy: base, its tags' modifications, its own; its notes say how it came together */
    public IntegrityPolicy getEffectivePolicy(String clientID) throws Exception
    {
        return getEffectivePolicy(clientID, releaseService.getTags(clientID));
    }

    /** the effective policy for a client with these tags */
    public IntegrityPolicy getEffectivePolicy(String clientID, List<String> tags) throws Exception
    {
        Map<String, Element> tagModifications = new TreeMap<String, Element>();
        for (String tag : tags)
        {
            String text = getModificationText(Target.tag, tag);
            if (text.isBlank() == false)
            {
                tagModifications.put(tag, parse(text));
            }
        }
        String clientText = getModificationText(Target.client, clientID);
        Element clientModification = clientText.isBlank() ? null : parse(clientText);

        //the base: the client's own choice, else its tags' (which have to agree), else the default
        List<String> notes = new ArrayList<String>();
        String base;
        if (clientModification != null && clientModification.getAttribute("base").isEmpty() == false)
        {
            base = clientModification.getAttribute("base");
            notes.add("base " + base + ", from client " + clientID + "'s modification");
        }
        else
        {
            Map<String, String> tagBases = new TreeMap<String, String>();
            for (Map.Entry<String, Element> tagModification : tagModifications.entrySet())
            {
                if (tagModification.getValue().getAttribute("base").isEmpty() == false)
                {
                    tagBases.put(tagModification.getKey(), tagModification.getValue().getAttribute("base"));
                }
            }
            if (new LinkedHashSet<String>(tagBases.values()).size() > 1)
            {
                base = getDefaultPolicy();
                notes.add("CONFLICT: tags " + tagBases + " name different bases; using the default, " + base + " - give the client its own base");
            }
            else if (tagBases.isEmpty() == false)
            {
                base = tagBases.values().iterator().next();
                notes.add("base " + base + ", from tag " + String.join(", ", tagBases.keySet()));
            }
            else
            {
                base = getDefaultPolicy();
                notes.add("base " + base + " (the default)");
            }
        }
        if (base.isEmpty())
        {
            throw new IllegalStateException("There's no default integrity policy");
        }
        IntegrityPolicy policy = getPolicy(base);
        for (String note : notes)
        {
            policy.addNote(note);
        }

        //two tags changing the same path: the later tag (in name order) wins, but say so
        Map<String, String> touchedBy = new LinkedHashMap<String, String>();
        for (Map.Entry<String, Element> tagModification : tagModifications.entrySet())
        {
            for (String path : touchedPaths(tagModification.getValue()))
            {
                String earlier = touchedBy.put(path, tagModification.getKey());
                if (earlier != null)
                {
                    policy.addNote("CONFLICT: tags " + earlier + " and " + tagModification.getKey() + " both change " + path + "; " + tagModification.getKey() + "'s change wins");
                }
            }
            policy.apply(tagModification.getValue(), "tag " + tagModification.getKey());
        }
        if (clientModification != null)
        {
            policy.apply(clientModification, "client " + clientID);
        }
        return policy;
    }

    /**
     * how often a client is scanned: its own modification's every, else its tags' (the higher priority winning), else
     * its base policy's, else defaultMinutes (its tracking's interval)
     */
    public com.delcyon.capo.server.Schedule scheduleFor(String clientID, int defaultMinutes, String defaultSource) throws Exception
    {
        List<String> tags = releaseService.getTags(clientID);
        List<com.delcyon.capo.server.Schedule.Candidate> candidates = new ArrayList<com.delcyon.capo.server.Schedule.Candidate>();
        for (String tag : tags)
        {
            String text = getModificationText(Target.tag, tag);
            if (text.isBlank() == false)
            {
                Element modification = parse(text);
                if (modification.getAttribute("every").isBlank() == false)
                {
                    candidates.add(new com.delcyon.capo.server.Schedule.Candidate(com.delcyon.capo.server.Schedule.TAG, number(modification.getAttribute("priority")), number(modification.getAttribute("every")), "tag " + tag + "'s integrity modification"));
                }
            }
        }
        String clientText = getModificationText(Target.client, clientID);
        if (clientText.isBlank() == false)
        {
            Element modification = parse(clientText);
            if (modification.getAttribute("every").isBlank() == false)
            {
                candidates.add(new com.delcyon.capo.server.Schedule.Candidate(com.delcyon.capo.server.Schedule.OWN, number(modification.getAttribute("priority")), number(modification.getAttribute("every")), "its own integrity modification"));
            }
        }
        try
        {
            IntegrityPolicy base = getEffectivePolicy(clientID, tags);
            if (base.getEvery() != null)
            {
                candidates.add(new com.delcyon.capo.server.Schedule.Candidate(com.delcyon.capo.server.Schedule.EVERY_CLIENT, 0, base.getEvery(), "base integrity policy " + base.getName()));
            }
        }
        catch (Exception noBase)
        {
            //no default policy yet: the modifications and the default still say
        }
        return new com.delcyon.capo.server.Schedule("integrity").choose(candidates, defaultMinutes, defaultSource);
    }

    private int number(String text)
    {
        return text.isBlank() ? 0 : Integer.parseInt(text.trim());
    }

    /** a client's effective policy as XML, with where each piece came from */
    public Document getEffectivePolicyDocument(String clientID) throws Exception
    {
        Document document = CapoApplication.getDocumentBuilder().newDocument();
        document.appendChild(getEffectivePolicy(clientID).toElement(document, true));
        return document;
    }

    /** the paths and globs a modification touches, so two tags changing the same thing can be spotted */
    public Set<String> touchedPaths(Element modification)
    {
        Set<String> touched = new LinkedHashSet<String>();
        NodeList nodes = modification.getChildNodes();
        for (int index = 0; index < nodes.getLength(); index++)
        {
            if (nodes.item(index).getNodeType() == Node.ELEMENT_NODE)
            {
                Element element = (Element) nodes.item(index);
                for (String attribute : new String[] { "start", "path", "glob" })
                {
                    if (element.getAttribute(attribute).isEmpty() == false)
                    {
                        touched.add(element.getAttribute(attribute));
                    }
                }
            }
        }
        return touched;
    }

    /** every tag any client has */
    public List<String> listTags() throws Exception
    {
        return new ArrayList<String>(releaseService.listTags());
    }

    public List<String> listClients() throws Exception
    {
        return releaseService.listClients();
    }

    public List<String> getTags(String clientID) throws Exception
    {
        return releaseService.getTags(clientID);
    }

    // ===================================== storage =====================================

    private String baseOf(Element modification, String defaultPolicy)
    {
        return modification.getAttribute("base").isEmpty() ? defaultPolicy : modification.getAttribute("base");
    }

    private Element parse(String text) throws Exception
    {
        try
        {
            return CapoApplication.getDocumentBuilder().parse(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))).getDocumentElement();
        }
        catch (org.xml.sax.SAXException saxException)
        {
            throw new IllegalArgumentException("Not well-formed XML: " + saxException.getMessage());
        }
    }

    private String policyURI(String name)
    {
        return POLICIES + "/" + checkName(name) + ".xml";
    }

    private String modificationURI(Target target, String name)
    {
        return MODIFICATIONS + "/" + target.directory + "/" + checkName(name) + ".xml";
    }

    private String checkName(String name)
    {
        if (name == null || name.matches(NAME_PATTERN) == false)
        {
            throw new IllegalArgumentException("A name is letters, digits, '.', '-' and '_': " + name);
        }
        return name;
    }
}
