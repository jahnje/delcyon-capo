/**
Copyright (C) 2012  Delcyon, Inc.

This program is free software: you can redistribute it and/or modify
it under the terms of the GNU General Public License as published by
the Free Software Foundation, either version 3 of the License, or
(at your option) any later version.

This program is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.

You should have received a copy of the GNU General Public License
along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package com.delcyon.capo.xml;

import java.util.ArrayList;
import java.util.HashMap;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;

import org.w3c.dom.Attr;
import org.w3c.dom.DOMException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import org.w3c.dom.Text;

import com.delcyon.capo.util.XMLSerializer;
import com.delcyon.capo.util.diff.Diff.Side;
import com.delcyon.capo.util.diff.InputStreamTokenizer;
import com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList;
import com.delcyon.capo.util.diff.XMLTextDiff;

/**
 * @author jeremiah
 *
 */
public class XMLDiff
{
	
	public static final String XDIFF_ROOT_ELEMENT_NAME = "root";
	
	public static final String XDIFF_ATTRIBUTE_ELEMENT_NAME = "attribute";
	public static final String XDIFF_ATTRIBUTE_ATTRIBUTE_NAME = "attribute";
	public static final String XDIFF_VALUE_ATTRIBUTE_NAME = "value";
	public static final String XDIFF_NAME_ATTRIBUTE_NAME = "name";
	/** a one-sided or changed attribute's namespace, when it has one */
	public static final String XDIFF_NAMESPACE_ATTRIBUTE_NAME = "namespace";
	
	public static final String XDIFF_TEXT_ELEMENT_NAME = "text";
	public static final String XDIFF_TEXT_ATTRIBUTE_NAME = "text";
	public static final String XDIFF_DIFF_ELEMENT_NAME = "diff";
	public static final String XDIFF_POSITION_ATTRIBUTE_NAME = "pos";
	public static final String XDIFF_TOKENLIST_ATTRIBUTE_NAME = "tokenList";
	
	public static final String XDIFF_ELEMENT_ATTRIBUTE_NAME = "element";
	
	public static final String XDIFF_PREFIX = "xdiff";
	public static final String XDIFF_NAMESPACE_URI = "http://www.delcyon.com/xdiff";
	public static final String NAMESPACE_NAMESPACE_URI = "http://www.w3.org/2000/xmlns/";
	
	public static final int DEFAULT_USE_DIFF_TEXT_LENGTH = 5;

	private static final String XDIFF_DIFF_ATTRIBUTE_NAME = "diff";
	
	public static final String EQUALITY = Side.BASE+" = "+Side.MOD;
	public static final String INEQUALITY = Side.BASE+" != "+Side.MOD;
	
	

	
	public enum TextDiffType
	{
		ALWAYS_USE_DIFFERENCE,
		NEVER_USE_DIFFERENCE,
		USE_DIFFERENCE_BASED_ON_LENGTH
	}
	
	private TokenList tokenList = TokenList.NEW_LINE;
	private ArrayList<ArrayList<Integer>> tokenLists = null;
	
	private Transformer transformer;
	private DocumentBuilder documentBuilder;
	private TextDiffType textDiffType = TextDiffType.USE_DIFFERENCE_BASED_ON_LENGTH;
	private int useDiffTextLength = DEFAULT_USE_DIFF_TEXT_LENGTH;
	private HashMap<String, String> ignoreableAttributeMap = new HashMap<String, String>();
    private boolean allowNamespaceMismatches = false;
	private boolean ignoreContentDifferences = false;
	private boolean ignoreNamespaceDeclarations = false;
	
	public XMLDiff() throws Exception
	{
		//setup xml input
		DocumentBuilderFactory documentBuilderFactory = DocumentBuilderFactory.newInstance();
		documentBuilderFactory.setNamespaceAware(true);
		documentBuilder = documentBuilderFactory.newDocumentBuilder();
		
		//setup xml output
		TransformerFactory tFactory = TransformerFactory.newInstance();
		transformer = tFactory.newTransformer();
		transformer.setOutputProperty(OutputKeys.INDENT, "yes");
	}
	
	public Document getDifferences(Document baseDocument, Document otherDocument) throws Exception
	{
		
		Document differenceDocument = documentBuilder.newDocument();
		Element rootDifferenceElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ROOT_ELEMENT_NAME);
		getDifferences(differenceDocument,rootDifferenceElement,baseDocument.getDocumentElement(), otherDocument.getDocumentElement());
		differenceDocument.appendChild(rootDifferenceElement);
		
		return differenceDocument;
	}
	
	public TextDiffType getTextDiffType()
	{
		return textDiffType;
	}
	
	public void setTextDiffType(TextDiffType textDiffType)
	{
		this.textDiffType = textDiffType;
	}
	
	public int getUseDiffTextLength()
	{
		return useDiffTextLength;
	}
	
	public void setUseDiffTextLength(int useDiffTextLength)
	{
		this.useDiffTextLength = useDiffTextLength;
	}
	
	public void setTokenList(TokenList tokenList)
	{
		this.tokenList = tokenList;
	}
	
	public TokenList getTokenList()
	{
		return tokenList;
	}
	
	public void setTokenLists(ArrayList<ArrayList<Integer>> tokenLists)
	{
		this.tokenLists = tokenLists;
		this.tokenList = TokenList.CUSTOM;
	}
	
	public ArrayList<ArrayList<Integer>> getTokenLists()
	{
		return tokenLists;
	}
	
	public boolean isAllowNamespaceMismatches()
    {
        return allowNamespaceMismatches;
    }
	
	/**
	 * This defaults to false. This attempts to turn off namespace aware diffing for the document tress. 
	 * It's results can be fairly unpredictable. So don't use unless there is no other option. 
	 * @param allowNamespaceMismatches
	 */
	public void setAllowNamespaceMismatches(boolean allowNamespaceMismatches)
    {
        this.allowNamespaceMismatches = allowNamespaceMismatches;
    }
	
	/**
	 * This defaults to false. This can be used to compare only the structure of two trees.
	 * @param ignoreContentDifferences
	 */
	public void setIgnoreContentDifferences(boolean ignoreContentDifferences)
    {
        this.ignoreContentDifferences = ignoreContentDifferences;
    }
	
	public boolean isIgnoreContentDifferences()
    {
        return ignoreContentDifferences;
    }
	
	/**
	 * defaults to false. This can be used to ignore xmlns attributes. 
	 * Different implementations and versions of XML parsers can relocate these declarations all over the place. 
	 * @param ignoreNamespaceDeclarations
	 */
	public void setIgnoreNamespaceDeclarations(boolean ignoreNamespaceDeclarations)
    {
        this.ignoreNamespaceDeclarations = ignoreNamespaceDeclarations;
    }
	
	public boolean isIgnoreNamespaceDeclarations()
    {
        return ignoreNamespaceDeclarations;
    }
	
	public Element getDifferences(Element baseElement, Element otherElement) throws Exception
	{
		Document differenceDocument = documentBuilder.newDocument();
		Element differenceElement = getDifferences(differenceDocument, null, baseElement, otherElement);
		return differenceElement;
	}
	
	/**
	 * comparison must start out at a point where two element are the same name, and namespace
	 * @param baseElement
	 * @param otherElement
	 * @return differenceElement
	 * @throws Exception
	 */
	public Element getDifferences(Document differenceDocument, Element parentDifferenceElement ,Element baseElement, Element otherElement) throws Exception
	{
		
		String baseLocalName = baseElement.getLocalName();
		if(baseLocalName == null)
		{
		    baseLocalName = baseElement.getNodeName();
		}
		String basePrefix = baseElement.getPrefix();
		String baseNamespaceURI = baseElement.getNamespaceURI();
		
		Element differenceElement = createElement(differenceDocument, baseNamespaceURI, basePrefix, baseLocalName);		
		setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, EQUALITY);
		if (parentDifferenceElement != null)
		{
			parentDifferenceElement.appendChild(differenceElement);
		}
		
		//process attributes
		boolean attributesAreEqual = processAttributes(differenceDocument,differenceElement,baseElement,otherElement,Side.BASE);
		if (attributesAreEqual == false)
		{			
			setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
		}

		attributesAreEqual = processAttributes(differenceDocument,differenceElement,otherElement,baseElement,Side.MOD);
		if (attributesAreEqual == false)
		{			
			setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
		}
		
		//process children: line them up, same ones first, then ones with the same name, which are compared in turn
		ArrayList<Node> baseChildren = significantChildren(baseElement);
		ArrayList<Node> otherChildren = significantChildren(otherElement);
		for (int[] step : alignChildren(baseChildren, otherChildren))
		{
			if (step[1] < 0)
			{
				appendOneSided(differenceDocument, differenceElement, otherChildren.get(step[2]), Side.MOD);
			}
			else if (step[2] < 0)
			{
				appendOneSided(differenceDocument, differenceElement, baseChildren.get(step[1]), Side.BASE);
			}
			else
			{
				appendPair(differenceDocument, differenceElement, baseChildren.get(step[1]), otherChildren.get(step[2]));
			}
		}
		//a difference anywhere in this element - its attributes, its children or theirs - is a difference in its parent
		if (parentDifferenceElement != null && INEQUALITY.equals(differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME)))
		{
		    setAttribute(parentDifferenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
		}
		
		//if all of our children where un-diffed, then we need to remove any notations from them
		if( differenceElement.hasAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME) && differenceElement.hasChildNodes() && differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(EQUALITY))
		{
		    NodeList nodeList = differenceElement.getChildNodes();
		    for(int index = 0; index < nodeList.getLength(); index++)
		    {
		        if(nodeList.item(index) instanceof Element)
		        {
		            ((Element) nodeList.item(index)).removeAttribute(XDIFF_PREFIX+":"+XDIFF_ELEMENT_ATTRIBUTE_NAME);
		        }
		    }
		}
		return differenceElement;
	}
	
	
	/** an element's children that take part: elements, and text that isn't only whitespace */
	private ArrayList<Node> significantChildren(Element element)
	{
		ArrayList<Node> children = new ArrayList<Node>();
		for (Node childNode = element.getFirstChild(); childNode != null; childNode = childNode.getNextSibling())
		{
			if (childNode instanceof Element || (childNode instanceof Text && childNode.getNodeValue().trim().isEmpty() == false))
			{
				children.add(childNode);
			}
		}
		return children;
	}

	/** what a child is matched on: an element's name, or text */
	private String nameKey(Node node)
	{
		return node instanceof Element ? "<" + node.getNamespaceURI() + ">" + node.getNodeName() : "#text:";
	}

	/** what a child is, all of it: children with the same one are the same */
	private String contentKey(Node node)
	{
		if (node instanceof Text)
		{
			return "#text:" + node.getNodeValue();
		}
		Element element = (Element) node;
		StringBuilder key = new StringBuilder(nameKey(node));
		java.util.TreeMap<String, String> attributes = new java.util.TreeMap<String, String>();
		NamedNodeMap attributeMap = element.getAttributes();
		for (int index = 0; index < attributeMap.getLength(); index++)
		{
			Attr attribute = (Attr) attributeMap.item(index);
			attributes.put(attribute.getNamespaceURI() + ":" + attribute.getName(), attribute.getValue());
		}
		key.append(attributes);
		for (Node child : significantChildren(element))
		{
			key.append('(').append(contentKey(child).hashCode()).append(')');
		}
		return key.toString();
	}

	/**
	 * the children lined up: each step {0, baseIndex, otherIndex}, -1 for a side without one there. Children that are
	 * the same line up first; between them, ones with the same name; a run of one-sided children is base's then other's.
	 */
	private ArrayList<int[]> alignChildren(ArrayList<Node> baseChildren, ArrayList<Node> otherChildren)
	{
		String[] baseContent = new String[baseChildren.size()];
		String[] otherContent = new String[otherChildren.size()];
		for (int index = 0; index < baseContent.length; index++)
		{
			baseContent[index] = contentKey(baseChildren.get(index));
		}
		for (int index = 0; index < otherContent.length; index++)
		{
			otherContent[index] = contentKey(otherChildren.get(index));
		}
		ArrayList<int[]> steps = new ArrayList<int[]>();
		int basePosition = 0;
		int otherPosition = 0;
		for (int[] same : longestCommon(baseContent, 0, baseContent.length, otherContent, 0, otherContent.length))
		{
			alignByName(baseChildren, basePosition, same[0], otherChildren, otherPosition, same[1], steps);
			steps.add(new int[] { 0, same[0], same[1] });
			basePosition = same[0] + 1;
			otherPosition = same[1] + 1;
		}
		alignByName(baseChildren, basePosition, baseChildren.size(), otherChildren, otherPosition, otherChildren.size(), steps);
		return steps;
	}

	/** lines up base[baseFrom, baseTo) and other[otherFrom, otherTo) by name, into steps */
	private void alignByName(ArrayList<Node> baseChildren, int baseFrom, int baseTo, ArrayList<Node> otherChildren, int otherFrom, int otherTo, ArrayList<int[]> steps)
	{
		String[] baseNames = new String[baseChildren.size()];
		String[] otherNames = new String[otherChildren.size()];
		for (int index = baseFrom; index < baseTo; index++)
		{
			baseNames[index] = nameKey(baseChildren.get(index));
		}
		for (int index = otherFrom; index < otherTo; index++)
		{
			otherNames[index] = nameKey(otherChildren.get(index));
		}
		int basePosition = baseFrom;
		int otherPosition = otherFrom;
		for (int[] pair : longestCommon(baseNames, baseFrom, baseTo, otherNames, otherFrom, otherTo))
		{
			addOneSided(basePosition, pair[0], otherPosition, pair[1], steps);
			steps.add(new int[] { 0, pair[0], pair[1] });
			basePosition = pair[0] + 1;
			otherPosition = pair[1] + 1;
		}
		addOneSided(basePosition, baseTo, otherPosition, otherTo, steps);
	}

	private void addOneSided(int baseFrom, int baseTo, int otherFrom, int otherTo, ArrayList<int[]> steps)
	{
		for (int index = baseFrom; index < baseTo; index++)
		{
			steps.add(new int[] { 0, index, -1 });
		}
		for (int index = otherFrom; index < otherTo; index++)
		{
			steps.add(new int[] { 0, -1, index });
		}
	}

	/**
	 * the index pairs of a longest common subsequence of base[baseFrom, baseTo) and other[otherFrom, otherTo). Past
	 * 4,000,000 cells only the same children at the start and end are paired.
	 */
	private ArrayList<int[]> longestCommon(String[] base, int baseFrom, int baseTo, String[] other, int otherFrom, int otherTo)
	{
		ArrayList<int[]> pairs = new ArrayList<int[]>();
		ArrayList<int[]> suffix = new ArrayList<int[]>();
		while (baseFrom < baseTo && otherFrom < otherTo && base[baseFrom].equals(other[otherFrom]))
		{
			pairs.add(new int[] { baseFrom++, otherFrom++ });
		}
		while (baseFrom < baseTo && otherFrom < otherTo && base[baseTo - 1].equals(other[otherTo - 1]))
		{
			suffix.add(0, new int[] { --baseTo, --otherTo });
		}
		int rows = baseTo - baseFrom;
		int columns = otherTo - otherFrom;
		if (rows > 0 && columns > 0 && (long) rows * columns <= 4000000l)
		{
			int[][] longest = new int[rows + 1][columns + 1];
			for (int row = rows - 1; row >= 0; row--)
			{
				for (int column = columns - 1; column >= 0; column--)
				{
					longest[row][column] = base[baseFrom + row].equals(other[otherFrom + column]) ? longest[row + 1][column + 1] + 1 : Math.max(longest[row + 1][column], longest[row][column + 1]);
				}
			}
			int row = 0;
			int column = 0;
			while (row < rows && column < columns)
			{
				if (base[baseFrom + row].equals(other[otherFrom + column]))
				{
					pairs.add(new int[] { baseFrom + row++, otherFrom + column++ });
				}
				else if (longest[row + 1][column] >= longest[row][column + 1])
				{
					row++;
				}
				else
				{
					column++;
				}
			}
		}
		pairs.addAll(suffix);
		return pairs;
	}

	/** a child only one side has */
	private void appendOneSided(Document differenceDocument, Element differenceElement, Node child, Side side)
	{
		Node outputNode = differenceDocument.importNode(child, true);
		if (outputNode instanceof Element)
		{
			differenceElement.appendChild(outputNode);
			setAttribute((Element) outputNode, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, side);
		}
		else
		{
			Element differenceTextElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ELEMENT_NAME);
			setAttribute(differenceTextElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ATTRIBUTE_NAME, side);
			differenceTextElement.appendChild(outputNode);
			differenceElement.appendChild(differenceTextElement);
		}
		setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
	}

	/** a child both sides have: elements compared in turn, text kept, or its differences */
	private void appendPair(Document differenceDocument, Element differenceElement, Node baseOutputNode, Node otherOutputNode) throws Exception
	{
		if (baseOutputNode instanceof Element)
		{
			getDifferences(differenceDocument, differenceElement, (Element) baseOutputNode, (Element) otherOutputNode);
			return;
		}
		String baseOutputNodeValue = baseOutputNode.getNodeValue();
		String otherOutputNodeValue = otherOutputNode.getNodeValue();
		if (baseOutputNodeValue.equals(otherOutputNodeValue) || isIgnoreContentDifferences())
		{
			//the same (or its content doesn't matter), so just add it
			differenceElement.appendChild(differenceDocument.createTextNode(otherOutputNodeValue));
		}
		else if (textDiffType == TextDiffType.ALWAYS_USE_DIFFERENCE || (textDiffType == TextDiffType.USE_DIFFERENCE_BASED_ON_LENGTH && baseOutputNodeValue.length() >= useDiffTextLength && otherOutputNodeValue.length() >= useDiffTextLength))
		{
			//run a diff on the text nodes
			XMLTextDiff xmlTextDiff = new XMLTextDiff();
			Element diffTextElement = xmlTextDiff.getDifferenceElement((Text) baseOutputNode, (Text) otherOutputNode, tokenList, tokenLists);
			differenceElement.appendChild(differenceDocument.adoptNode(diffTextElement));
			setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
		}
		else
		{
			//too small or diff not wanted, so each side's text whole
			Element differenceBaseTextElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ELEMENT_NAME);
			setAttribute(differenceBaseTextElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ATTRIBUTE_NAME, Side.BASE);
			differenceBaseTextElement.appendChild(differenceDocument.importNode(baseOutputNode, true));
			differenceElement.appendChild(differenceBaseTextElement);

			Element differenceOtherTextElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ELEMENT_NAME);
			setAttribute(differenceOtherTextElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_TEXT_ATTRIBUTE_NAME, Side.MOD);
			differenceOtherTextElement.appendChild(differenceDocument.importNode(otherOutputNode, true));
			differenceElement.appendChild(differenceOtherTextElement);
			setAttribute(differenceElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ELEMENT_ATTRIBUTE_NAME, INEQUALITY);
		}
	}

	private boolean processAttributes(Document differenceDocument, Element differenceElement, Element baseElement, Element otherElement, Side direction)
	{
		boolean attributesAreEqual = true;
		//compare attributes
		NamedNodeMap baseElementAttributeNamedNodeMap = baseElement.getAttributes();
		for(int index = 0; index < baseElementAttributeNamedNodeMap.getLength(); index++ )
		{
			Attr attribute = (Attr) baseElementAttributeNamedNodeMap.item(index);
			String attributeLocalName = attribute.getLocalName();
			String attributePrefix = attribute.getPrefix();
			String attributeNamesapceURI = attribute.getNamespaceURI();
			if(attributeLocalName == null && attributeNamesapceURI == null)
			{
			    attributeLocalName = attribute.getName();
			}
			
			if(isIgnoreNamespaceDeclarations() && NAMESPACE_NAMESPACE_URI.equals(attributeNamesapceURI))
			{
			    continue;
			}
			
			//see if we are supposed to ignore this
			if (ignoreableAttributeMap.containsKey(attributeNamesapceURI+":"+attributeLocalName))
			{				
			    continue;
			}

			
			if (attributeNamesapceURI != null || allowNamespaceMismatches == false)
			{

			    String attributeValue = attribute.getValue();
			    if(isIgnoreContentDifferences())
			    {
			        attributeValue = "";
			    }
			    String attributeName = attribute.getName();
			    if (otherElement.hasAttributeNS(attributeNamesapceURI, attributeLocalName) == false)
			    {
			        Element xdiffAttributeElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ELEMENT_NAME);				
			        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ATTRIBUTE_NAME, direction);
			        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAME_ATTRIBUTE_NAME, attributeName);
			        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_VALUE_ATTRIBUTE_NAME, attribute.getValue());
			        if (attributeNamesapceURI != null)
			        {
			            setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAMESPACE_ATTRIBUTE_NAME, attributeNamesapceURI);
			        }

			        differenceElement.appendChild(xdiffAttributeElement);
			        attributesAreEqual = false;
			    }
			    else //has the attribute
			    {
			        //compare values
			        String otherValue = otherElement.getAttributeNS(attributeNamesapceURI, attributeLocalName);
			        if(isIgnoreContentDifferences())
	                {
			            otherValue = "";
			            
	                }
			        if(attributeValue.equals(otherValue))
			        {			            
			            setAttribute(differenceElement, attributeNamesapceURI, attributePrefix, attributeLocalName,attribute.getValue());
			        }
			        //only compare values in one direction
			        else if(direction == Side.BASE)
			        {
			            Element xdiffAttributeElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ELEMENT_NAME);
			            setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAME_ATTRIBUTE_NAME, attributeName);
			            setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, Side.BASE, attributeValue);
			            setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, Side.MOD, otherValue);					
			            if (attributeNamesapceURI != null)
			            {
			                setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAMESPACE_ATTRIBUTE_NAME, attributeNamesapceURI);
			            }
			            differenceElement.appendChild(xdiffAttributeElement);
			            attributesAreEqual = false;
			        }
			    }
			}
			else if(allowNamespaceMismatches == true)//dealing with empty namespaces
			{
			    String attributeValue = attribute.getValue();
                String attributeName = attribute.getName();
                if(isIgnoreContentDifferences())
                {
                    attributeValue = "";
                }
                if (otherElement.hasAttribute(attributeName) == false)
                {
                    Element xdiffAttributeElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ELEMENT_NAME);             
                    setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ATTRIBUTE_NAME, direction);
                    setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAME_ATTRIBUTE_NAME, attributeName);
                    setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_VALUE_ATTRIBUTE_NAME, attribute.getValue());

                    differenceElement.appendChild(xdiffAttributeElement);
                    attributesAreEqual = false;
                }
                else //has the attribute
                {
                    //compare values
                    String otherValue = otherElement.getAttribute( attributeName);
                    if(isIgnoreContentDifferences())
                    {
                        otherValue = "";
                        
                    }
                    if(attributeValue.equals(otherValue))
                    {                        
                        setAttribute(differenceElement, attributeNamesapceURI, attributePrefix, attributeLocalName,attribute.getValue());
                    }
                    //only compare values in one direction
                    else if(direction == Side.BASE)
                    {
                        Element xdiffAttributeElement = createElement(differenceDocument, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_ATTRIBUTE_ELEMENT_NAME);
                        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, XDIFF_NAME_ATTRIBUTE_NAME, attributeName);
                        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, Side.BASE, attributeValue);
                        setAttribute(xdiffAttributeElement, XDIFF_NAMESPACE_URI, XDIFF_PREFIX, Side.MOD, otherValue);                   
                        differenceElement.appendChild(xdiffAttributeElement);
                        attributesAreEqual = false;
                    }
                }
			}
		}
		return attributesAreEqual;
	}

	public Element getElementForSide(Element differenceElement, Side side) throws Exception
	{
		//XPath.dumpNode(differenceElement, System.out);
		Document sideDocument = documentBuilder.newDocument();
		
		Element tempRootElement = createElement(sideDocument, differenceElement.getNamespaceURI(), differenceElement.getPrefix(), differenceElement.getLocalName());
		
		sideDocument.appendChild(tempRootElement);
		getElementForSide(sideDocument, differenceElement, tempRootElement, side);		
		return (Element) tempRootElement.getFirstChild();
	}
	
	public Element getElementForSide(Document sideDocument,Element differenceElement, Side side) throws Exception
	{
		//XPath.dumpNode(differenceElement, System.out);
		
		
		Element tempRootElement = sideDocument.getDocumentElement();
		
		
		getElementForSide(sideDocument, differenceElement, tempRootElement, side);		
		return (Element) tempRootElement;
	}
	
	/**
	 * The only thing that should be passed to this method are difference elements that belong to the original document/side
	 * @param sideDocument
	 * @param differenceElement
	 * @param parentSideElement
	 * @param side
	 * @return
	 * @throws Exception 
	 */
	private Element getElementForSide(Document sideDocument, Element differenceElement, Element parentSideElement, Side side) throws Exception
	{
		//check to see if this is already good to go
		if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(Side.BASE + " = " +Side.MOD))
		{
			differenceElement.removeAttribute(XDIFF_PREFIX+":"+XDIFF_ELEMENT_ATTRIBUTE_NAME);
			parentSideElement.appendChild(sideDocument.adoptNode(differenceElement));
		}
		//see if this element is declared only for this side,
		else if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(side.toString()))
		{
			differenceElement.removeAttribute(XDIFF_PREFIX+":"+XDIFF_ELEMENT_ATTRIBUTE_NAME);			
			parentSideElement.appendChild(sideDocument.adoptNode(differenceElement));
		}		
		else if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(Side.BASE + " != " +Side.MOD))
		{
			Element sideElement = createElement(sideDocument, differenceElement.getNamespaceURI(), differenceElement.getPrefix(), differenceElement.getLocalName());
			parentSideElement.appendChild(sideElement);
			//process this elements actual attributes
			NamedNodeMap attributeNamedNodeMap = differenceElement.getAttributes();
			//System.out.println(attributeNamedNodeMap.getLength());
			for(int index = 0; index < attributeNamedNodeMap.getLength(); index++)
			{
				Attr attribute = (Attr) attributeNamedNodeMap.item(index);
				if (areSame(attribute.getNamespaceURI(), XDIFF_NAMESPACE_URI) && areSame(attribute.getPrefix(), XDIFF_PREFIX))
				{
					//this is one of our attributes, so don't do anything
				}
				else
				{						
					setAttribute(sideElement, attribute.getNamespaceURI(), attribute.getPrefix(), attribute.getLocalName(), attribute.getValue());	
				}

			}
			
			NodeList nodeList = differenceElement.getChildNodes();
			int currentLength = nodeList.getLength();
			for(int index = 0; index < nodeList.getLength(); index++)
			{
				Node node = nodeList.item(index);
				short nodeType = node.getNodeType();
				if (nodeType == Node.ELEMENT_NODE)
				{
					
					Element element = (Element) node;
					//check to see if this is one of ours
					if (areSame(element.getNamespaceURI(), XDIFF_NAMESPACE_URI) && areSame(element.getPrefix(), XDIFF_PREFIX))
					{
						if (element.getLocalName().equals(XDIFF_ATTRIBUTE_ELEMENT_NAME))
						{
							//check if attribute belongs to a single side
							if (element.hasAttribute(XDIFF_PREFIX+":"+XDIFF_ATTRIBUTE_ATTRIBUTE_NAME))
							{
								//see if this belong to our side
								if (element.getAttribute(XDIFF_PREFIX+":"+XDIFF_ATTRIBUTE_ATTRIBUTE_NAME).equals(side.toString()))
								{
									setSideAttribute(sideElement, differenceElement, element, element.getAttribute(XDIFF_PREFIX+":"+XDIFF_VALUE_ATTRIBUTE_NAME));
								}
								else
								{
									//ignore it, since it only belongs to the other side
								}
							}
							else //attribute belongs to both sides
							{
								setSideAttribute(sideElement, differenceElement, element, element.getAttribute(XDIFF_PREFIX+":"+side.toString()));
							}
						}
						else if (element.getLocalName().equals(XDIFF_TEXT_ELEMENT_NAME))
						{
							//check to see if this is a complete text element
							if (element.hasAttribute(XDIFF_PREFIX+":"+XDIFF_TEXT_ATTRIBUTE_NAME))
							{
								//see if this is one we care about
								if (element.getAttribute(XDIFF_PREFIX+":"+XDIFF_TEXT_ATTRIBUTE_NAME).equals(side.toString()))
								{
									sideElement.appendChild(sideElement.getOwnerDocument().createTextNode(element.getTextContent()));
								}								
								else
								{
									//skip it
								}
							}
							//this is an xdiff:text/xdiff:xdiff element
							else
							{
								
								XMLTextDiff xmlTextDiff = new XMLTextDiff();
								Text text = xmlTextDiff.getTextForSide(element, side);								
								sideElement.appendChild(sideElement.getOwnerDocument().adoptNode(text));
							}
						}
					}
					else //not an xdiff element
					{
						getElementForSide(sideDocument, element, sideElement, side);
						if (currentLength > nodeList.getLength())
						{
							currentLength = nodeList.getLength();
							index--;
						}
					}
				}
				else if (nodeType == Node.TEXT_NODE)
				{
					sideElement.appendChild(sideElement.getOwnerDocument().adoptNode(node));
					currentLength = nodeList.getLength();
					index--;
				}
			}
			//process this side's modified attributes
			
			//process this side's elements

		}
		return parentSideElement;
	}
	
	
	/**
	 * sets the attribute an xdiff:attribute element describes on a side's element: in the namespace it recorded, or, in a diff
	 * made before it recorded one, the namespace its prefix is declared for
	 */
	private void setSideAttribute(Element sideElement, Element differenceElement, Element xdiffAttributeElement, String value)
	{
		String name = xdiffAttributeElement.getAttribute(XDIFF_PREFIX+":"+XDIFF_NAME_ATTRIBUTE_NAME);
		String[] nameSplit = name.split(":", 2);
		if (nameSplit.length == 1)
		{
			sideElement.setAttributeNS(null, name, value);
			return;
		}
		String namespaceURI = xdiffAttributeElement.hasAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_NAMESPACE_ATTRIBUTE_NAME) ? xdiffAttributeElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_NAMESPACE_ATTRIBUTE_NAME) : differenceElement.lookupNamespaceURI(nameSplit[0]);
		if ("xmlns".equals(nameSplit[0]))
		{
			namespaceURI = NAMESPACE_NAMESPACE_URI;
		}
		sideElement.setAttributeNS(namespaceURI, name, value);
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private void setAttribute(Element element, String namespaceURI, String prefix, Enum name, Object value)
	{
		setAttribute(element, namespaceURI, prefix, name.toString(), value);
	}
	
	private void setAttribute(Element element, String namespaceURI, String prefix, String name, Object value)
	{
		if (prefix == null || prefix.isEmpty())
		{
			element.setAttributeNS(namespaceURI, name, value.toString());
		}
		else
		{
		    try
		    {
			element.setAttributeNS(namespaceURI, prefix+":"+name, value.toString());
		    } catch (DOMException domException)
		    {
		        domException.printStackTrace();
		    }
		}
	}
	
	private Element createElement(Document forDocument, String namespaceURI, String prefix, String name)
	{
		Element createdElement = null;
		if (prefix == null || prefix.isEmpty())
		{
			createdElement = forDocument.createElementNS(namespaceURI, name);
		}
		else
		{
			createdElement = forDocument.createElementNS(namespaceURI, prefix+":"+name);
		}
		return createdElement;
	}

	private boolean areSame(Object object1, Object object2) {
		if (object1 == null ^ object2 == null){
			return false;
		}
		else if (object1 == null & object2 == null){
			return true;
		}
		else return object1.equals(object2);
	}

	/**
	 * This method should only be used where storage. It removes all data from the xdiff file that can be found in the original file. 
	 * For example if an element is found to have no differences, it's content will be removed. Using the repopulate method and the original element, will repopulate the content.
	 * The purpose of this method is to allow efficient storage of a series of changes to a document.
	 * @param differenceElement
	 * @param side
	 */
	public void trimDifferenceToSide(Element differenceElement, Side side)
	{
	    trimDifferenceToSide(differenceElement, side, false);
	}
	
	
	/**
     * This method should only be used where storage. It removes all data from the xdiff file that can be found in the original file. 
     * For example if an element is found to have no differences, it's content will be removed. Using the repopulate method and the original element, will repopulate the content.
     * The purpose of this method is to allow efficient storage of a series of changes to a document. If fullTrim is set to true, ONLY the changes will remain, and this CANNOT be used to repopulate.    
     * @param differenceElement
     * @param side
     * @param fullTrim
     */
	public void trimDifferenceToSide(Element differenceElement, Side side, boolean fullTrim)    
	{
		
		//process non-xdiff element
		String elementAttributeValue = differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME);
		//if we don't have one, then we need to see if we are dealing with an xdiff element 
		if (elementAttributeValue == null || elementAttributeValue.isEmpty())
		{
			if (XDIFF_NAMESPACE_URI.equals(differenceElement.getNamespaceURI()))
			{
				//we are dealing with an xdiff attribute element, which means we need to clear out any oppsiteSide values
				if (differenceElement.getLocalName().equals(XDIFF_ATTRIBUTE_ELEMENT_NAME))
				{
					if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ATTRIBUTE_ATTRIBUTE_NAME).equals(side.getOppositeSide().toString()))
					{
						differenceElement.removeAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_VALUE_ATTRIBUTE_NAME);
					}
				}
				//diff element compress content and rewrite start and stop attributes
				else if (differenceElement.getLocalName().equals(XDIFF_DIFF_ELEMENT_NAME))
				{
					if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_DIFF_ATTRIBUTE_NAME).equals(side.getOppositeSide().toString()))
					{						
						//remove content
						XPath.removeContent(differenceElement);						
					}
					//process position attributes					
					String positionAttributeValue = differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_DIFF_ATTRIBUTE_NAME).charAt(0)+","+differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, "baseStart")+","+differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, "modStart")+"-"+differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, "baseStop")+","+differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, "modStop");
					XPath.removeAttributes(differenceElement);
					differenceElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":pos", positionAttributeValue);					
				}
				//process xdiff:text element
				else if (differenceElement.getLocalName().equals(XDIFF_TEXT_ELEMENT_NAME))
				{
					if (differenceElement.hasAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_TEXT_ATTRIBUTE_NAME))
					{
						//if there is a xdiff:text attribute equal to the opposite side, remove the content, since we don't need it.
						if (differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_TEXT_ATTRIBUTE_NAME).equals(side.getOppositeSide().toString()))
						{
							XPath.removeContent(differenceElement);
						}
					}
					//this is going to have xdiff:diff  children so we need to dig deeper 
					else
					{
						NodeList nodeList = differenceElement.getChildNodes();
						for(int currentNode = 0;currentNode < nodeList.getLength();currentNode++)
						{
							if (nodeList.item(currentNode) instanceof Element)
							{
								if (((Element) nodeList.item(currentNode)).getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_DIFF_ATTRIBUTE_NAME).equals(EQUALITY))
								{
									differenceElement.removeChild(nodeList.item(currentNode));
									currentNode--;
								}
								else
								{
									trimDifferenceToSide((Element) nodeList.item(currentNode), side,fullTrim);
								}
							}
							
						}
					}
				}
			}
		}
		else if (elementAttributeValue.equals(side.toString()))
		{
			//we need to keep this information, so move on
			return;
		}
		else if (elementAttributeValue.equals(side.getOppositeSide().toString()))
		{
			//remove content, since this data for the other side, and will not be in the document for this side
			XPath.removeContent(differenceElement);
		}		
		else if (elementAttributeValue.equals(EQUALITY))
		{
			//remove content, since we can get it from the original document			
			XPath.removeContent(differenceElement);
			//remove any attributes
			XPath.removeAttributes(differenceElement);
			//put original diff attribute back, since we need it to un-trim
			differenceElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_ELEMENT_ATTRIBUTE_NAME,EQUALITY);
		}
		//INEQUALITY
		else 
		{
		
			NamedNodeMap namedNodeMap = differenceElement.getAttributes();
			for(int index = 0; index < namedNodeMap.getLength(); index++)
			{
				Attr attribute = (Attr) namedNodeMap.item(index);
				//skip anything that is one of our or a namespace declaration
				if (XDIFF_NAMESPACE_URI.equals(attribute.getNamespaceURI()) == false && "http://www.w3.org/2000/xmlns/".equals(attribute.getNamespaceURI()) == false)
				{
					
					//we are trying to compress thing a little bit, so unless an attribute value is longer than the element needed to compress it, skip it.
					if(attribute.getNodeValue().length() > 70)
					{						
						Element attributeElement = differenceElement.getOwnerDocument().createElementNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_ATTRIBUTE_ELEMENT_NAME);
						attributeElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_ATTRIBUTE_ATTRIBUTE_NAME, EQUALITY);
						attributeElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_NAME_ATTRIBUTE_NAME, attribute.getName());
						differenceElement.insertBefore(attributeElement, differenceElement.getFirstChild());
						differenceElement.removeAttributeNode(attribute);						
						index--;
					}
				}
			}
			//requires further processing			
			NodeList nodeList = differenceElement.getChildNodes();
			for(int currentNode = 0;currentNode < nodeList.getLength();currentNode++)
			{
				if (nodeList.item(currentNode) instanceof Element)
				{
					
					if(fullTrim && ((Element) nodeList.item(currentNode)).getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(EQUALITY))
					{
					    differenceElement.removeChild(nodeList.item(currentNode));
					    currentNode--;
					}
					else
					{
					    trimDifferenceToSide((Element) nodeList.item(currentNode), side,fullTrim);
					}
				}
				
			}
			
		}
		
		
		//walk tree
		//if (element.side != side)
		//	remove content
		//if side = BOTH
		//	remove element
		
	}
	/**
	 * repopulate
	 * These must start at the same point
	 * @param originalElement
	 * @param differenceElement
	 * @param side
	 * @throws Exception 
	 * @throws DOMException 
	 */
	public void repopulate(Element originalElement, Element differenceElement, Side side) throws DOMException, Exception
	{
		
		//this should always work in pairs, so if we don't have a matching original element, just return
		if (originalElement == null)
		{
			return;
		}
		String elementMark = differenceElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME);
		if (elementMark.equals(EQUALITY) || elementMark.equals(side.getOppositeSide().toString()))
		{
			//trimmed to nothing: it's the original's, all of it
			restoreFromOriginal(originalElement, differenceElement);
			return;
		}
		
		/*
		 * Walk through the child nodes, taking the original's children in turn for each one the original side has -
		 * a child both have, one only the original has, its text - the way the diff lined them up
		 */
		ArrayList<Node> originalChildren = significantChildren(originalElement);
		int originalIndex = 0;
		ArrayList<Node> differenceChildren = new ArrayList<Node>();
		for (Node differenceChildNode = differenceElement.getFirstChild(); differenceChildNode != null; differenceChildNode = differenceChildNode.getNextSibling())
		{
			differenceChildren.add(differenceChildNode);
		}
		for (Node differenceElementChildNode : differenceChildren)
		{
			if (differenceElementChildNode instanceof Text)
			{
				//the same text on both sides
				if (differenceElementChildNode.getNodeValue().trim().isEmpty() == false)
				{
					originalIndex++;
				}
				continue;
			}
			if (differenceElementChildNode instanceof Element == false)
			{
				continue;
			}
			Element differenceElementChildElement = (Element) differenceElementChildNode;
			Node originalChild = originalIndex < originalChildren.size() ? originalChildren.get(originalIndex) : null;
			if (XDIFF_NAMESPACE_URI.equals(differenceElementChildElement.getNamespaceURI()) == false)
			{
				//an element only this side has is all here already
				if (differenceElementChildElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ELEMENT_ATTRIBUTE_NAME).equals(side.toString()) == false)
				{
					originalIndex++;
					if (originalChild instanceof Element)
					{
						repopulate((Element) originalChild, differenceElementChildElement, side);
					}
				}
			}
			//an attribute trimmed to its name, or to the side it's on
			else if (differenceElementChildElement.getLocalName().equals(XDIFF_ATTRIBUTE_ELEMENT_NAME))
			{
				String attributeName = differenceElementChildElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_NAME_ATTRIBUTE_NAME);
				String attributeSide = differenceElementChildElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_ATTRIBUTE_ATTRIBUTE_NAME);
				Attr originalAttribute = originalElement.getAttributeNode(attributeName);
				if (EQUALITY.equals(attributeSide) && originalAttribute != null)
				{
					differenceElement.setAttributeNodeNS((Attr) differenceElement.getOwnerDocument().importNode(originalAttribute, true));
					differenceElement.removeChild(differenceElementChildElement);
				}
				else if (side.getOppositeSide().toString().equals(attributeSide) && originalAttribute != null)
				{
					differenceElementChildElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_VALUE_ATTRIBUTE_NAME, originalAttribute.getValue());
				}
			}
			else if (differenceElementChildElement.getLocalName().equals(XDIFF_TEXT_ELEMENT_NAME))
			{
				if (differenceElementChildElement.hasAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_TEXT_ATTRIBUTE_NAME))
				{
					//one side's text whole: the original's was trimmed out
					if (differenceElementChildElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_TEXT_ATTRIBUTE_NAME).equals(side.toString()) == false)
					{
						originalIndex++;
						if (originalChild instanceof Text)
						{
							differenceElementChildElement.setTextContent(originalChild.getNodeValue());
						}
					}
				}
				//diffed text: its same parts come from the original's text
				else
				{
					originalIndex++;
					repopulateTextData(differenceElementChildElement, originalChild instanceof Text ? originalChild.getNodeValue() : "", side);
				}
			}
		}
	}

	/** a trimmed element given back the original's attributes and content, keeping its xdiff marks */
	private void restoreFromOriginal(Element originalElement, Element differenceElement)
	{
		while (differenceElement.getFirstChild() != null)
		{
			differenceElement.removeChild(differenceElement.getFirstChild());
		}
		NamedNodeMap originalAttributes = originalElement.getAttributes();
		for (int index = 0; index < originalAttributes.getLength(); index++)
		{
			Attr originalAttribute = (Attr) originalAttributes.item(index);
			if (XDIFF_NAMESPACE_URI.equals(originalAttribute.getNamespaceURI()) == false)
			{
				differenceElement.setAttributeNodeNS((Attr) differenceElement.getOwnerDocument().importNode(originalAttribute, true));
			}
		}
		for (Node originalChild = originalElement.getFirstChild(); originalChild != null; originalChild = originalChild.getNextSibling())
		{
			differenceElement.appendChild(differenceElement.getOwnerDocument().importNode(originalChild, true));
		}
	}
	
	
	/**
	 * a trimmed text difference given back its same parts: the changes keep their positions ("B|M,baseStart,modStart-baseStop,modStop",
	 * where a side without tokens in a change has its next token's position), and the same tokens before, between and after them
	 * come from the original side's text
	 */
	private void repopulateTextData(Element differenceElementChildElement,String originalText,Side side) throws DOMException, Exception
	{
		TokenList tokenList = TokenList.valueOf(differenceElementChildElement.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_TOKENLIST_ATTRIBUTE_NAME));
		InputStreamTokenizer inputStreamTokenizer = null;
		if (tokenList == TokenList.CUSTOM)
		{
			XMLSerializer xmlSerializer = new XMLSerializer();			
			xmlSerializer.marshall(differenceElementChildElement, tokenList);			
			inputStreamTokenizer = new InputStreamTokenizer(originalText.getBytes(), tokenList.getTokenLists());
		}
		else
		{
			 inputStreamTokenizer = new InputStreamTokenizer(originalText.getBytes(), tokenList);	
		}
		//the original's tokens, the first at 1
		ArrayList<String> originalTokens = new ArrayList<String>();
		originalTokens.add(null);
		for (byte[] token = inputStreamTokenizer.readBytes(); token.length != 0; token = inputStreamTokenizer.readBytes())
		{
			originalTokens.add(new String(token));
		}
		boolean originalIsBase = side.getOppositeSide() == Side.BASE;
		
		ArrayList<Element> changes = new ArrayList<Element>();
		for (Node child = differenceElementChildElement.getFirstChild(); child != null; child = child.getNextSibling())
		{
			if (child instanceof Element && XDIFF_DIFF_ELEMENT_NAME.equals(child.getLocalName()) && ((Element) child).hasAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_POSITION_ATTRIBUTE_NAME))
			{
				changes.add((Element) child);
			}
		}
		int basePosition = 1;
		int modPosition = 1;
		for (Element change : changes)
		{
			String[] position = change.getAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_POSITION_ATTRIBUTE_NAME).split("[,-]");
			boolean added = position[0].equals("M");
			int baseStart = Integer.parseInt(position[1]);
			int modStart = Integer.parseInt(position[2]);
			int baseStop = Integer.parseInt(position[3]);
			int modStop = Integer.parseInt(position[4]);
			//the same tokens before it
			int same = originalIsBase ? baseStart - basePosition : modStart - modPosition;
			insertSame(differenceElementChildElement, change, originalTokens, originalIsBase ? basePosition : modPosition, same, basePosition, modPosition);
			basePosition += same;
			modPosition += same;
			
			change.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_DIFF_ATTRIBUTE_NAME, added ? Side.MOD.toString() : Side.BASE.toString());
			change.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":baseStart", position[1]);
			change.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":modStart", position[2]);
			change.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":baseStop", position[3]);
			change.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":modStop", position[4]);
			change.removeAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_POSITION_ATTRIBUTE_NAME);
			if (added)
			{
				modPosition = modStop + 1;
			}
			else
			{
				//the original's own tokens, trimmed out when they were only its
				if (originalIsBase && change.hasChildNodes() == false)
				{
					change.setTextContent(joinTokens(originalTokens, baseStart, baseStop - baseStart + 1));
				}
				basePosition = baseStop + 1;
			}
			if (added && originalIsBase == false && change.hasChildNodes() == false)
			{
				change.setTextContent(joinTokens(originalTokens, modStart, modStop - modStart + 1));
			}
		}
		//and after the last
		int originalPosition = originalIsBase ? basePosition : modPosition;
		insertSame(differenceElementChildElement, null, originalTokens, originalPosition, originalTokens.size() - originalPosition, basePosition, modPosition);
	}

	/** count of the original's tokens from originalFrom, as a same part, before before (or at the end) */
	private void insertSame(Element textElement, Element before, ArrayList<String> originalTokens, int originalFrom, int count, int basePosition, int modPosition)
	{
		if (count <= 0)
		{
			return;
		}
		Element equalsElement = textElement.getOwnerDocument().createElementNS(XDIFF_NAMESPACE_URI,XDIFF_PREFIX+":"+XDIFF_DIFF_ELEMENT_NAME);
		equalsElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":"+XDIFF_DIFF_ATTRIBUTE_NAME,EQUALITY);
		equalsElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":baseStart",basePosition+"");
		equalsElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":baseStop",(basePosition + count - 1)+"");
		equalsElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":modStart",modPosition+"");
		equalsElement.setAttributeNS(XDIFF_NAMESPACE_URI, XDIFF_PREFIX+":modStop",(modPosition + count - 1)+"");
		equalsElement.setTextContent(joinTokens(originalTokens, originalFrom, count));
		textElement.insertBefore(equalsElement, before);
	}

	private String joinTokens(ArrayList<String> tokens, int from, int count)
	{
		StringBuilder joined = new StringBuilder();
		for (int index = from; index < from + count && index < tokens.size(); index++)
		{
			joined.append(tokens.get(index));
		}
		return joined.toString();
	}

	public void addIgnoreableAttribute(String namespaceURI, String localName)
	{
		ignoreableAttributeMap.put(namespaceURI+":"+localName, null);		
	}
}
