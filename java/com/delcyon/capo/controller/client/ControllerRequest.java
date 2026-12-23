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
package com.delcyon.capo.controller.client;

import java.io.BufferedInputStream;
import java.io.OutputStream;
import java.util.Set;
import java.util.Map.Entry;
import java.util.logging.Level;

import org.w3c.dom.Element;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.elements.GroupElement.Attributes;
import com.delcyon.capo.controller.server.ControllerClientRequestProcessor;
import com.delcyon.capo.protocol.client.XMLRequest;
import com.delcyon.capo.xml.XMLStreamProcessor;

/**
 * @author jeremiah
 */
public class ControllerRequest extends XMLRequest
{

	private Element controllerRequestElement = null;
	
	public ControllerRequest(OutputStream outputStream, BufferedInputStream inputStream) throws Exception
	{
		super(outputStream,inputStream);		
		this.controllerRequestElement = super.getImportedChildRootElement();		
	}
	
	public ControllerRequest(XMLStreamProcessor xmlStreamProcessor) throws Exception
    {
        super(xmlStreamProcessor);        
        this.controllerRequestElement = super.getImportedChildRootElement();        
    }

	@Override
	public Element getChildRootElement() throws Exception
	{
		return CapoApplication.getDefaultDocument("controller_request.xml").getDocumentElement();
	}
	
	// CS - app
	public void loadSystemVariables()
	{
		Element rootElement = controllerRequestElement;
		// what the server knows this machine by, found here rather than by running commands
		setVariable("client.hostname", localHostname());
		setVariable("client.MAC", localMAC());
		// the release this client runs, so the server can tell whether it needs another
		if (((CapoClient)CapoApplication.getApplication()).getReleases() != null)
		{
			setVariable("client.release", ((CapoClient)CapoApplication.getApplication()).getReleases().getRunningRelease());
			setVariable("client.failedRelease", ((CapoClient)CapoApplication.getApplication()).getReleases().getFailedRelease());
		}
		setVariable("client.capoVersion", CapoApplication.getApplication().getVersion());
		// its OS, from /etc/os-release: the server tags it by this (el9, el10...)
		java.util.Map<String, String> osRelease = osRelease();
		setVariable("client.os.id", osRelease.getOrDefault("ID", ""));
		setVariable("client.os.idLike", osRelease.getOrDefault("ID_LIKE", ""));
		setVariable("client.os.versionID", osRelease.getOrDefault("VERSION_ID", ""));
		// its warnings and errors since the last request: the server logs them
		for (com.delcyon.capo.client.ClientLog.Entry entry : ((CapoClient)CapoApplication.getApplication()).getClientLog().take())
		{
			Element logElement = getRequestDocument().createElement("clientLog");
			logElement.setAttribute("level", entry.level);
			logElement.setAttribute("time", entry.time);
			logElement.setAttribute("source", entry.source);
			logElement.setTextContent(entry.text);
			controllerRequestElement.appendChild(logElement);
		}
		// load environment - only if this client's policy allows: environment variables can hold secrets
		Set<Entry<String, String>> envEntrySet = System.getenv().entrySet();
		if (((CapoClient)CapoApplication.getApplication()).getPolicy() != null && ((CapoClient)CapoApplication.getApplication()).getPolicy().isAllowed(ClientPolicy.Permission.environment) == false)
		{
			envEntrySet = java.util.Collections.emptySet();
		}
		for (Entry<String, String> entry : envEntrySet)
		{
			Element variableElement = getRequestDocument().createElement("var"); // TODO
			// remove
			// constant

			variableElement.setAttribute(Attributes.name.toString(), entry.getKey());
			variableElement.setAttribute(Attributes.value.toString(), entry.getValue());
			rootElement.appendChild(variableElement);
			CapoClient.logger.log(Level.FINEST, "Storing " + variableElement.getAttribute(Attributes.name.toString()) + " ==> " + variableElement.getAttribute(Attributes.value.toString()));
		}

		// load system properties
		Set<Entry<Object, Object>> propEntrySet = System.getProperties().entrySet();
		for (Entry<Object, Object> entry : propEntrySet)
		{
			Element variableElement = getRequestDocument().createElement("var"); // TODO
			// remove
			// constant
			variableElement.setAttribute(Attributes.name.toString(), entry.getKey().toString());
			variableElement.setAttribute(Attributes.value.toString(), entry.getValue().toString());
			rootElement.appendChild(variableElement);
			CapoClient.logger.log(Level.FINEST, "Storing " + variableElement.getAttribute(Attributes.name.toString()) + " ==> " + variableElement.getAttribute(Attributes.value.toString()));
		}
		
		//load id values
		Set<Entry<String, String>> idEntrySet = ((CapoClient)CapoApplication.getApplication()).getIDMap().entrySet();
		for (Entry<String, String> entry : idEntrySet)
		{
			Element variableElement = getRequestDocument().createElement("var"); // TODO
			// remove
			// constant
			variableElement.setAttribute(Attributes.name.toString(), entry.getKey().toString());
			variableElement.setAttribute(Attributes.value.toString(), entry.getValue().toString());
			rootElement.appendChild(variableElement);
			CapoClient.logger.log(Level.FINEST, "Storing " + variableElement.getAttribute(Attributes.name.toString()) + " ==> " + variableElement.getAttribute(Attributes.value.toString()));
		}
	}

	/** /etc/os-release's NAME=value lines (quotes taken off); empty where there's none */
	private java.util.Map<String, String> osRelease()
	{
		java.util.Map<String, String> values = new java.util.HashMap<String, String>();
		java.io.File file = new java.io.File("/etc/os-release");
		if (file.isFile() == false)
		{
			file = new java.io.File("/usr/lib/os-release");
		}
		try
		{
			for (String line : java.nio.file.Files.readAllLines(file.toPath()))
			{
				int equals = line.indexOf('=');
				if (equals > 0 && line.startsWith("#") == false)
				{
					values.put(line.substring(0, equals).trim(), line.substring(equals + 1).trim().replaceAll("^[\"']|[\"']$", ""));
				}
			}
		}
		catch (Exception exception)
		{
			//no os-release (EL6 and older): what /etc/redhat-release says
			values.putAll(redHatRelease());
		}
		return values;
	}

	/**
	 * os-release's ID, ID_LIKE, VERSION_ID and PRETTY_NAME from /etc/redhat-release (or /etc/system-release), for a
	 * machine too old for os-release: "Scientific Linux release 6.7 (Carbon)" is scientific, like rhel, 6.7. Empty
	 * where there's neither.
	 */
	private java.util.Map<String, String> redHatRelease()
	{
		java.util.Map<String, String> values = new java.util.HashMap<String, String>();
		for (String path : new String[] { "/etc/redhat-release", "/etc/system-release" })
		{
			try
			{
				String line = java.nio.file.Files.readAllLines(java.nio.file.Path.of(path)).get(0).trim();
				java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(?i)^(.*?)\\s+release\\s+([0-9][0-9.]*)").matcher(line);
				if (matcher.find() == false)
				{
					continue;
				}
				String name = matcher.group(1).toLowerCase();
				String id = name.startsWith("red hat") ? "rhel" : name.startsWith("centos") ? "centos" : name.startsWith("scientific") ? "scientific" : name.startsWith("oracle") ? "ol" : name.replaceAll("[^a-z0-9]+.*$", "");
				values.put("ID", id);
				values.put("ID_LIKE", "rhel");
				values.put("VERSION_ID", matcher.group(2));
				values.put("PRETTY_NAME", line);
				return values;
			}
			catch (Exception exception)
			{
				//not this one
			}
		}
		return values;
	}

	/** adds a variable the server's script can use as ${name} */
	public void setVariable(String name, String value)
	{
		Element variableElement = getRequestDocument().createElement("var");
		variableElement.setAttribute(Attributes.name.toString(), name);
		variableElement.setAttribute(Attributes.value.toString(), value == null ? "" : value);
		controllerRequestElement.appendChild(variableElement);
	}

	private String localHostname()
	{
		try
		{
			return java.net.InetAddress.getLocalHost().getHostName();
		}
		catch (Exception exception)
		{
			CapoClient.logger.log(Level.WARNING, "Couldn't find this machine's hostname: " + exception);
			return "";
		}
	}

	/** the hardware address of the first interface that's up, not loopback and has one, as aa:bb:cc:dd:ee:ff */
	private String localMAC()
	{
		try
		{
			for (java.net.NetworkInterface networkInterface : java.util.Collections.list(java.net.NetworkInterface.getNetworkInterfaces()))
			{
				byte[] address = networkInterface.getHardwareAddress();
				if (networkInterface.isUp() && networkInterface.isLoopback() == false && address != null && address.length == 6)
				{
					StringBuilder mac = new StringBuilder();
					for (byte part : address)
					{
						mac.append(mac.length() == 0 ? "" : ":").append(String.format("%02x", part));
					}
					return mac.toString();
				}
			}
		}
		catch (Exception exception)
		{
			CapoClient.logger.log(Level.WARNING, "Couldn't find this machine's MAC address: " + exception);
		}
		return "";
	}

	@Override
	public Element appendElement(Element element)
	{
		return (Element) controllerRequestElement.appendChild(controllerRequestElement.getOwnerDocument().importNode(element, true));
	}
	
	public void setType(String type)
	{
		controllerRequestElement.setAttribute(ControllerClientRequestProcessor.REQUEST_TYPE_ATTRIBUTE, type);
		
	}

	public String getType() {
		return controllerRequestElement.getAttribute(ControllerClientRequestProcessor.REQUEST_TYPE_ATTRIBUTE);
	}
	
}
