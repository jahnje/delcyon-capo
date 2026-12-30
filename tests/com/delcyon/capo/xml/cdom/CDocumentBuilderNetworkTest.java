package com.delcyon.capo.xml.cdom;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Document;

/** a DTD on the network isn't fetched: a machine without the internet still reads what capo ships */
public class CDocumentBuilderNetworkTest
{
    @Test
    public void aRemoteDtdIsNotFetched() throws Exception
    {
        //10.255.255.1 routes nowhere: fetching it would hang until the connection timed out
        String xml = "<?xml version=\"1.0\"?>\n<!DOCTYPE a SYSTEM \"http://10.255.255.1/none.dtd\">\n<a><b>text</b></a>";
        long started = System.currentTimeMillis();
        Document document = new CDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        Assert.assertTrue("took " + (System.currentTimeMillis() - started) + " ms", System.currentTimeMillis() - started < 5000);
        Assert.assertEquals("text", document.getDocumentElement().getTextContent());
    }

    @Test
    public void theShippedRepositoryConfigReads() throws Exception
    {
        long started = System.currentTimeMillis();
        Document document = new CDocumentBuilder().parse(new java.io.File("resources/defaults/repository.xml"));
        Assert.assertTrue(System.currentTimeMillis() - started < 5000);
        Assert.assertEquals("Repository", document.getDocumentElement().getNodeName());
    }
}
