package com.delcyon.capo.client;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/**
 * FB24955: a package manager's question is told by it reading the pipe capo writes to - not by something under it
 * reading a pipe of its own (aide's install scriptlet: aide ... | while read), which isn't waiting on a person.
 */
public class PromptingProcessTest
{
    @Test
    public void aScriptReadingItsOwnPipeIsNotAQuestion() throws Exception
    {
        PromptingProcess process = new PromptingProcess(List.of("/bin/sh", "-c", "printf 'Running scriptlet: aide 339/756'; sleep 4 | while read line; do :; done; echo; echo done"), new StringBuffer(), new StringBuffer(), 0);
        PromptingProcess.Outcome outcome = process.await(30000);
        Assert.assertTrue("it ran to its end, nobody asked: " + outcome.question, outcome.finished);
        Assert.assertEquals(0, outcome.exit);
    }

    @Test
    public void readingCaposPipeIsAQuestion() throws Exception
    {
        PromptingProcess process = new PromptingProcess(List.of("/bin/sh", "-c", "printf 'Is this ok [y/N]: '; read answer; echo got $answer"), new StringBuffer(), new StringBuffer(), 0);
        try
        {
            PromptingProcess.Outcome outcome = process.await(30000);
            Assert.assertFalse(outcome.finished);
            Assert.assertEquals("Is this ok [y/N]:", outcome.question);
        }
        finally
        {
            process.stop();
        }
    }

    @Test
    public void noLimitWaitsPastWhenATimeWouldHaveRunOut() throws Exception
    {
        PromptingProcess process = new PromptingProcess(List.of("/bin/sh", "-c", "sleep 2"), new StringBuffer(), new StringBuffer(), 0);
        Assert.assertTrue(process.await(PromptingProcess.NO_LIMIT).finished);
    }
}
