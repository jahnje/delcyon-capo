package com.delcyon.capo.tasks;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.Assert;
import org.junit.Test;
import org.w3c.dom.Element;

/**
 * FB24955: tasks - their steps filled in with values, and a client's policy changed to allow one (what "add it to
 * this client's policy" writes and capo-client policy update fetches).
 */
public class TaskServiceTest
{
    private final TaskService service = new TaskService(null, null, null);

    private String allow(String tasks, String name) throws Exception
    {
        return service.allowIn("<?xml version=\"1.0\" encoding=\"UTF-8\"?><policy>\n    <!-- kept -->\n    <neverRead path=\"/etc/shadow\"/>\n    " + tasks + "\n</policy>", name);
    }

    @Test
    public void aStepsOutputFromTheClientOrPickedOutOfAnOlderClientsWholeOutput()
    {
        TaskService.Run run = new TaskService.Run();
        run.commands.add("echo one");
        run.commands.add("ps -eo user=");
        run.output = "$ echo one\none\n(exit 0)\n$ ps -eo user=\nroot\njetty\n(exit 0)\n";
        Assert.assertEquals("one\n", run.stepOutput(1));
        Assert.assertEquals("root\njetty\n", run.stepOutput(2));
        Assert.assertEquals("the last", "root\njetty\n", run.stepOutput(0));
        Assert.assertNull(run.stepOutput(3));
        run.stepOutputs.add("from the client\n");
        run.stepOutputs.add("second\n");
        Assert.assertEquals("what the client says wins", "second\n", run.stepOutput(0));
        Assert.assertEquals("from the client\n", run.stepOutput(1));
    }

    @Test
    public void allowingATaskWhereTasksAreAllowedChangesNothing() throws Exception
    {
        String policy = "<?xml version=\"1.0\" encoding=\"UTF-8\"?><policy><neverRead path=\"/etc/shadow\"/></policy>";
        Assert.assertEquals(policy, service.allowIn(policy, "restart-service"));
        Assert.assertFalse(allow("<tasks default=\"allow\"/>", "restart-service").contains("<allow"));
    }

    @Test
    public void lockedDownItGetsAnAllowAndADenyNamingItGoes() throws Exception
    {
        String changed = allow("<tasks default=\"deny\"><deny name=\"restart-service\"/><allow name=\"webapp-probe\"/></tasks>", "restart-service");
        Assert.assertTrue(changed, changed.contains("<allow name=\"webapp-probe\"/>\n        <allow name=\"restart-service\"/>"));
        Assert.assertFalse(changed, changed.contains("<deny name=\"restart-service\"/>"));
        Assert.assertTrue("the rest is kept", changed.contains("<!-- kept -->") && changed.contains("<neverRead path=\"/etc/shadow\"/>") && changed.contains("<allow name=\"webapp-probe\"/>"));
        Assert.assertFalse("already allowed: no second allow", allow("<tasks default=\"deny\"><allow match=\"restart-.*\"/></tasks>", "restart-service").contains("<allow name="));
    }

    @Test
    public void anOldSwitchBecomesTheNewDefault() throws Exception
    {
        String changed = allow("<!-- scheduled tasks sent by the server -->\n    <tasks enabled=\"false\"/>", "restart-service");
        Assert.assertTrue(changed, changed.contains("<tasks default=\"deny\">\n        <allow name=\"restart-service\"/>\n    </tasks>"));
        Assert.assertFalse(changed, changed.contains("enabled=") || changed.contains("scheduled tasks"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void aDenyByRegularExpressionIsLeftToAPerson() throws Exception
    {
        allow("<tasks><deny match=\"restart-.*\"/></tasks>", "restart-service");
    }

    @Test
    public void stepsAreFilledInAndWhatsMissingIsSaid() throws Exception
    {
        TaskService.Task task = new TaskService.Task();
        TaskService.Step step = new TaskService.Step();
        step.exec = "systemctl restart @@SERVICE@@ @@OTHER@@";
        step.timeout = 30;
        task.steps.add(step);
        Set<String> missing = new LinkedHashSet<String>();
        List<Element> steps = service.steps(task, Map.of("SERVICE", "jetty"), missing, DocumentBuilderFactory.newDefaultInstance().newDocumentBuilder().newDocument());
        Assert.assertEquals("systemctl restart jetty @@OTHER@@", steps.get(0).getAttribute("exec"));
        Assert.assertEquals("30", steps.get(0).getAttribute("timeout"));
        Assert.assertEquals(Set.of("OTHER"), missing);
    }

    @Test
    public void durations() throws Exception
    {
        Assert.assertEquals(30 * 60000L, service.duration("30m"));
        Assert.assertEquals(86400000L, service.duration("1d"));
        Assert.assertEquals(0, service.duration("soon"));
    }
}
