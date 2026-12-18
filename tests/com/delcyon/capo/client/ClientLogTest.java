package com.delcyon.capo.client;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.junit.Test;

public class ClientLogTest
{
    @Test
    public void keepsWarningsAndErrorsWithTheirTraceUntilTaken()
    {
        ClientLog clientLog = new ClientLog();
        Logger logger = Logger.getLogger("ClientLogTest.keeps");
        logger.setUseParentHandlers(false);
        logger.addHandler(clientLog);
        logger.info("not sent");
        logger.warning("disk nearly full");
        logger.log(Level.SEVERE, "snapshot failed", new IllegalStateException("no such path"));
        List<ClientLog.Entry> taken = clientLog.take();
        assertEquals(2, taken.size());
        assertEquals("WARNING", taken.get(0).level);
        assertEquals("disk nearly full", taken.get(0).text);
        assertEquals("SEVERE", taken.get(1).level);
        assertTrue(taken.get(1).text.startsWith("snapshot failed\njava.lang.IllegalStateException: no such path"));
        assertTrue(taken.get(1).text.contains("at com.delcyon.capo.client.ClientLogTest"));
        assertTrue("sent once", clientLog.take().isEmpty());
    }

    @Test
    public void keepsTheLatestAndSaysHowManyWereDropped()
    {
        ClientLog clientLog = new ClientLog();
        Logger logger = Logger.getLogger("ClientLogTest.drops");
        logger.setUseParentHandlers(false);
        logger.addHandler(clientLog);
        for (int index = 0; index < 205; index++)
        {
            logger.warning("warning " + index);
        }
        List<ClientLog.Entry> taken = clientLog.take();
        assertEquals(201, taken.size());
        assertTrue(taken.get(0).text.startsWith("5 earlier warnings or errors weren't kept"));
        assertEquals("warning 5", taken.get(1).text);
        assertEquals("warning 204", taken.get(200).text);
    }
}
