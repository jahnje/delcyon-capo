package com.delcyon.capo.conformance;

import java.io.File;
import java.nio.file.Files;
import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.schema.SchemaModel;

/** FB24955: the tests and policies capo ships fit the conformance schema, and every policy's tests are shipped */
public class ShippedConformanceTest
{
    @Test
    public void shippedTestsAndPoliciesFitTheSchema() throws Exception
    {
        SchemaModel schema = new SchemaModel(Files.readAllBytes(new File("resources/defaults/conformance/conformance.xsd").toPath()));
        File[] tests = new File("resources/defaults/conformance/tests").listFiles();
        File[] policies = new File("resources/defaults/conformance/policies").listFiles();
        Assert.assertTrue(tests.length > 0 && policies.length > 0);
        for (File file : tests)
        {
            List<String> problems = schema.validate(Files.readString(file.toPath()));
            Assert.assertTrue(file + ": " + problems, problems.isEmpty());
        }
        for (File file : policies)
        {
            String text = Files.readString(file.toPath());
            List<String> problems = schema.validate(text);
            Assert.assertTrue(file + ": " + problems, problems.isEmpty());
            java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("<test name=\"([^\"]+)\"").matcher(text);
            while (matcher.find())
            {
                Assert.assertTrue(file + " uses " + matcher.group(1), new File("resources/defaults/conformance/tests/" + matcher.group(1) + ".xml").exists());
            }
        }
        Assert.assertFalse("a check left out fails", schema.validate("<test name='x' title='x'><service name='sshd'/></test>").isEmpty());
        Assert.assertFalse("a test needs a check", schema.validate("<test name='x' title='x'/>").isEmpty());
    }
}
