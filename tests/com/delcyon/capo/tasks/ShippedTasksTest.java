package com.delcyon.capo.tasks;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.schema.SchemaModel;

/** FB24955: the tasks capo ships fit the tasks schema, and every conformance test's task is shipped */
public class ShippedTasksTest
{
    @Test
    public void shippedTasksFitTheSchemaAndTestsUseShippedTasks() throws Exception
    {
        SchemaModel schema = new SchemaModel(Files.readAllBytes(new File("resources/defaults/tasks/tasks.xsd").toPath()));
        File[] tasks = new File("resources/defaults/tasks").listFiles((directory, name) -> name.endsWith(".xml"));
        Assert.assertTrue(tasks.length > 0);
        for (File file : tasks)
        {
            List<String> problems = schema.validate(Files.readString(file.toPath()));
            Assert.assertTrue(file + ": " + problems, problems.isEmpty());
        }
        for (File file : new File("resources/defaults/conformance/tests").listFiles())
        {
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("<task name=\"([^\"]+)\"").matcher(Files.readString(file.toPath()));
            while (matcher.find())
            {
                Assert.assertTrue(file + " uses the task " + matcher.group(1), new File("resources/defaults/tasks/" + matcher.group(1) + ".xml").exists());
            }
        }
        Assert.assertFalse("a task needs a step", schema.validate("<task name='x' title='x'/>").isEmpty());
        Assert.assertFalse("a schedule's every is a time", schema.validate("<task name='x' title='x'><step exec='true'/><schedule every='often'/></task>").isEmpty());
        Assert.assertTrue(schema.validate("<task name='x' title='x'><step exec='true'/><schedule every='1d' tags='web'/></task>").isEmpty());
    }
}
