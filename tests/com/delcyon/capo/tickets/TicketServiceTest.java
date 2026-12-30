package com.delcyon.capo.tickets;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;

import com.delcyon.capo.tickets.TicketService.Entry;
import com.delcyon.capo.tickets.TicketService.Searched;
import com.delcyon.capo.tickets.TicketService.Ticket;

/** a ticket's text search, and its XML */
public class TicketServiceTest
{
    private final TicketService service = new TicketService(null);

    private Ticket ticket()
    {
        Ticket ticket = new Ticket();
        ticket.id = "T-7";
        ticket.title = "Postfix relay refused";
        ticket.description = "gateway rejects mail from the scanner";
        ticket.state = "waiting";
        ticket.priority = "high";
        ticket.client = "capo.client.10";
        ticket.about = "/etc/postfix/main.cf";
        ticket.tag = "el9";
        ticket.assignedRole = "ops";
        ticket.openedBy = "pat";
        Entry comment = new Entry();
        comment.by = "sam";
        comment.kind = "comment";
        comment.text = "mynetworks lacks the scanner's subnet";
        ticket.history.add(comment);
        return ticket;
    }

    private boolean finds(String text)
    {
        return service.parse(text).matches(ticket(), service);
    }

    @Test
    public void wordsAreAllLookedForEverywhere()
    {
        Assert.assertTrue(finds("relay scanner"));
        Assert.assertTrue(finds("MYNETWORKS"));
        Assert.assertTrue(finds("main.cf"));
        Assert.assertFalse(finds("relay nginx"));
        Assert.assertTrue(finds(""));
    }

    @Test
    public void aPhraseIsWhole()
    {
        Assert.assertTrue(finds("\"relay refused\""));
        Assert.assertFalse(finds("\"refused relay\""));
    }

    @Test
    public void fieldsNarrow()
    {
        Assert.assertTrue(finds("state:waiting"));
        Assert.assertTrue(finds("state:active"));
        Assert.assertFalse(finds("state:open"));
        Assert.assertFalse(finds("state:closed"));
        Assert.assertTrue(finds("priority:high assigned:ops tag:el9 by:pat client:capo.client.10 id:t-7"));
        Assert.assertFalse(finds("assigned:none"));
        Assert.assertFalse(finds("tag:el10"));
        //not a field: just words
        Assert.assertTrue(service.parse("http://x").words.contains("http://x"));
    }

    @Test
    public void parsedApart()
    {
        Searched searched = service.parse("Relay \"main cf\" state:\"in progress\"");
        Assert.assertEquals(java.util.List.of("relay", "main cf"), searched.words);
        Assert.assertEquals("in progress", searched.fields.get(0)[1]);
    }

    @Test
    public void itsXmlGivesItBack() throws Exception
    {
        Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().newDocument();
        Ticket again = service.fromXML(service.toXML(ticket(), document));
        Assert.assertEquals("Postfix relay refused", again.title);
        Assert.assertEquals("waiting", again.state);
        Assert.assertEquals("role ops", again.assignee());
        Assert.assertEquals(1, again.history.size());
        Assert.assertEquals("mynetworks lacks the scanner's subnet", again.history.get(0).text);
        Assert.assertTrue(again.isActive());
        Assert.assertEquals(7, again.number());
    }

    @Test
    public void aTitleIsTheTextsFirstBit()
    {
        Assert.assertEquals("Relay refused.", service.summary("Relay refused. The scanner can't send mail"));
        Assert.assertEquals("need batch edit for tickets", service.summary("\n  need batch edit for tickets\nso several move at once"));
        Assert.assertEquals("is it v1.2 or not?", service.summary("is it v1.2 or not? who knows"));
        String longer = service.summary("word ".repeat(40));
        Assert.assertTrue(longer.endsWith("\u2026"));
        Assert.assertTrue(longer.length() <= TicketService.SUMMARY + 1);
        Assert.assertEquals("", service.summary("   "));
    }
}
