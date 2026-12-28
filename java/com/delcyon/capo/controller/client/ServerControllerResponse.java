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

import java.util.HashMap;
import java.util.logging.Level;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.client.CapoClient;
import com.delcyon.capo.client.ClientPolicy;
import com.delcyon.capo.controller.AbstractControl;
import com.delcyon.capo.controller.Group;
import com.delcyon.capo.controller.server.ControllerResponse;
import com.delcyon.capo.protocol.client.XMLServerResponse;
import com.delcyon.capo.protocol.client.XMLServerResponseProcessor;
import com.delcyon.capo.protocol.client.XMLServerResponseProcessorProvider;

/**
 * @author jeremiah
 *
 */
@XMLServerResponseProcessorProvider(documentElementNames={"ControllerResponse"},namespaceURIs={})
public class ServerControllerResponse implements XMLServerResponseProcessor
{

	private Document responseDocument;	
	private XMLServerResponse xmlServerResponse;
    private HashMap<String, String> sessionHashMap = null;

	

	@Override
	public void init(Document responseDocument,XMLServerResponse xmlServerResponse,HashMap<String, String> sessionHashMap) throws Exception
	{
	    this.sessionHashMap = sessionHashMap;
		this.responseDocument = responseDocument;
		this.xmlServerResponse = xmlServerResponse;		
	}

	@Override
	public boolean isStreamProcessor()
	{	 
	    return false;
	}
	
	/**
	 * Does what the server asked, counted as this client's work for the server while it runs, so the connection the
	 * answer goes back on doesn't give up waiting for the server meanwhile (a long package query, say).
	 */
	@Override
	public void process() throws Exception
	{
		com.delcyon.capo.client.CapoClient client = CapoApplication.getApplication() instanceof com.delcyon.capo.client.CapoClient ? (com.delcyon.capo.client.CapoClient) CapoApplication.getApplication() : null;
		if (client != null)
		{
			client.startedServerWork();
		}
		try
		{
			processControl();
		}
		finally
		{
			if (client != null)
			{
				client.finishedServerWork();
			}
		}
	}

	private void processControl() throws Exception
	{
		Element controlElement = getControlElementDeclaration();
		if (controlElement != null)
		{
			String refusal = policyRefusal(controlElement.getLocalName());
			if (refusal != null)
			{
				//answer, so the server isn't left waiting: the request back, marked refused
				Element refusedElement = (Element) controlElement.cloneNode(true);
				refusedElement.setAttribute("refused", refusal);
				ControllerResponse controllerResponse = new ControllerResponse();
				controllerResponse.setSessionID(xmlServerResponse.getSessionID());
				controllerResponse.setType(xmlServerResponse.getResponseType());
				controllerResponse.appendElement(refusedElement);
				xmlServerResponse.writeDocument(controllerResponse.getResponseDocument());
				return;
			}
			ClientSideControl clientSideControl = (ClientSideControl) AbstractControl.getControlElementInstanceForLocalName(controlElement.getLocalName());
			Element resultElement = null;
			if (clientSideControl != null)
			{
				Group group = new Group(null, null, null, null);
				group.setVariableHashMap(sessionHashMap);
				try
				{
					clientSideControl.init(getControlElementDeclaration(), null, group, this);
					resultElement = clientSideControl.processClientSideElement();
				}
				catch (Throwable throwable)
				{
					//answer with what went wrong, so the server isn't left without one (and logs it), and log it here too
					CapoApplication.logger.log(Level.SEVERE, "The server's " + controlElement.getLocalName() + " failed here", throwable);
					resultElement = (Element) controlElement.cloneNode(true);
					resultElement.setAttribute("error", throwable.getMessage() == null ? throwable.toString() : throwable.getMessage());
					java.io.StringWriter trace = new java.io.StringWriter();
					throwable.printStackTrace(new java.io.PrintWriter(trace));
					Element traceElement = resultElement.getOwnerDocument().createElement("clientError");
					traceElement.setTextContent(trace.toString());
					resultElement.appendChild(traceElement);
				}
				if (resultElement != null)
				{
				    
				    ControllerResponse controllerResponse = new ControllerResponse();
				    controllerResponse.setSessionID(xmlServerResponse.getSessionID());
				    controllerResponse.setType(xmlServerResponse.getResponseType());
				    controllerResponse.appendElement(resultElement);					
					xmlServerResponse.writeDocument(controllerResponse.getResponseDocument());
				}
			}
			else
			{
				CapoApplication.logger.log(Level.SEVERE, "Couldn't get a ControlElement instance for "+controlElement.getLocalName());
				throw new Exception("Couldn't get a ControlElement instance for "+controlElement.getLocalName());
			}
		}
		//TODO process result Element
		
	}
	
	/**
	 * Which client-side controls this client's policy lets the server run here. Listing a directory (list), reading a
	 * file (read) and an integrity scan (scan) are always allowed - they apply the never-read list themselves; anything that runs commands, schedules tasks or restarts the
	 * client needs its permission.
	 */
	private String policyRefusal(String controlName)
	{
		if (CapoApplication.getApplication() instanceof CapoClient == false)
		{
			return null;
		}
		ClientPolicy policy = ((CapoClient) CapoApplication.getApplication()).getPolicy();
		ClientPolicy.Permission needed = null;
		switch (controlName)
		{
			case "list":
			case "read":
			case "scan":
			case "snapshot":
				return null; //they only read, and apply the never-read list themselves
			case "write":
				return null; //it writes only where the policy's allowWrite says, and checks that itself
			case "packages":
				return null; //listing is inventory (a fixed, read-only query); changing them checks the packages permission itself
			case "reboot":
				return null; //asking whether it's needed only reads; rebooting checks the reboot permission itself
			case "services":
				return null; //listing and status only read; changing one checks the services permission itself
			case "selinux":
				return null; //reading only, and generating rules (audit2allow) as text; a change checks the selinux permission itself
			case "facts":
				return null; //it only reads what the machine is and how it's doing
			case "check":
				return null; //conformance checks only look, and each kind checks its own permission (commands need commands)
			case "task":
				needed = ClientPolicy.Permission.tasks; //scheduling one; each is checked by its name when it runs
				break;
			case "runTask":
				return null; //it checks the task's name against the policy itself
			case "command":
				//commands run here only as tasks, which the policy allows or denies by name
				CapoApplication.logger.log(Level.WARNING, "Refused the server's bare command - commands run here only as tasks");
				return "commands run here only as tasks - put it in a task in the server's tasks library";
			case "restart":
			case "activateRelease":
				needed = ClientPolicy.Permission.selfUpdate;
				break;
			default: //command, remoteGroup, diff, snapshot and anything new
				needed = ClientPolicy.Permission.commands;
		}
		if (policy.isAllowed(needed) == false)
		{
			CapoApplication.logger.log(Level.WARNING, "Refused the server's "+controlName+" - this client's policy doesn't allow "+needed);
			return "this client's policy doesn't allow "+needed;
		}
		return null;
	}

	@Override
	public Document getResponseDocument()
	{
		return responseDocument;
	}

	
	public Element getControlElementDeclaration() throws Exception
	{
		NodeList nodeList = responseDocument.getDocumentElement().getElementsByTagName("*");
		if (nodeList.getLength() > 0)
		{
			return (Element) nodeList.item(0);
		}
		else
		{
			return null;
		}
	}

	public String getSessionID()
	{
		return xmlServerResponse.getSessionID();
	}

	
}
