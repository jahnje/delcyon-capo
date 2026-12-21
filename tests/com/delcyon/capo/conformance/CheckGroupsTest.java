package com.delcyon.capo.conformance;

import java.io.File;
import java.nio.file.Files;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.conformance.ConformanceService.CheckResult;
import com.delcyon.capo.schema.SchemaModel;

/** FB24955: a test's and, or and xor checks - their results from their checks', nested, and the schema for them */
public class CheckGroupsTest
{
    private final ConformanceService service = new ConformanceService(null, null, null, null);

    private CheckResult check(String target, String result, String message)
    {
        CheckResult check = new CheckResult();
        check.kind = "service";
        check.target = target;
        check.result = result;
        check.message = message;
        return check;
    }

    private CheckResult group(String kind, CheckResult... parts)
    {
        CheckResult group = new CheckResult();
        group.kind = kind;
        group.target = kind;
        group.parts.addAll(java.util.List.of(parts));
        return group;
    }

    private String judged(CheckResult group)
    {
        service.judgeGroup(group);
        return group.result;
    }

    @Test
    public void orPassesWhenOneDoes()
    {
        CheckResult or = group("or", check("firewalld", "fail", "it isn't running"), check("nftables", "pass", ""), check("iptables", "error", "can't ask"));
        Assert.assertEquals("pass", judged(or));
        Assert.assertEquals("passed: nftables", or.observed);
        Assert.assertEquals("", or.message);
        Assert.assertEquals("fail", judged(group("or", check("a", "fail", "x"), check("b", "error", "y"))));
        Assert.assertEquals("error", judged(group("or", check("a", "error", "x"), check("b", "error", "y"))));
        CheckResult none = group("or", check("firewalld", "fail", "it isn't running"));
        judged(none);
        Assert.assertTrue(none.message, none.message.contains("firewalld: it isn't running"));
    }

    @Test
    public void andNeedsThemAll()
    {
        Assert.assertEquals("pass", judged(group("and", check("a", "pass", ""), check("b", "pass", ""))));
        Assert.assertEquals("fail", judged(group("and", check("a", "pass", ""), check("b", "fail", "x"), check("c", "error", "y"))));
        Assert.assertEquals("error", judged(group("and", check("a", "pass", ""), check("c", "error", "y"))));
    }

    @Test
    public void xorIsExactlyOne()
    {
        Assert.assertEquals("pass", judged(group("xor", check("a", "pass", ""), check("b", "fail", "x"))));
        CheckResult two = group("xor", check("firewalld", "pass", ""), check("iptables", "pass", ""));
        Assert.assertEquals("fail", judged(two));
        Assert.assertTrue(two.message, two.message.contains("2 did"));
        Assert.assertEquals("fail", judged(group("xor", check("a", "fail", "x"), check("b", "fail", "y"))));
        //one that couldn't be checked might have been the one
        Assert.assertEquals("error", judged(group("xor", check("a", "fail", "x"), check("b", "error", "y"))));
        Assert.assertEquals("error", judged(group("xor")));
    }

    @Test
    public void groupsNest()
    {
        //(a and b) or c: the inner and is judged first
        CheckResult nested = group("or", group("and", check("a", "pass", ""), check("b", "pass", "")), check("c", "fail", "x"));
        Assert.assertEquals("pass", judged(nested));
        Assert.assertEquals("pass", nested.parts.get(0).result);
        Assert.assertEquals("fail", judged(group("or", group("and", check("a", "pass", ""), check("b", "fail", "x")), check("c", "fail", "y"))));
        //a check that isn't a group is left as it is
        CheckResult plain = check("a", "fail", "x");
        Assert.assertEquals("fail", judged(plain));
    }

    @Test
    public void theSchemaTakesThemNested() throws Exception
    {
        SchemaModel schema = new SchemaModel(Files.readAllBytes(new File("resources/defaults/conformance/conformance.xsd").toPath()));
        String test = "<test name='x' title='x'><or><service name='firewalld' active='true'/><and><service name='iptables' active='true'/><xor><file path='/a'/><file path='/b'/></xor></and></or></test>";
        Assert.assertTrue(schema.validate(test).toString(), schema.validate(test).isEmpty());
        Assert.assertFalse("a check in a group is checked too", schema.validate("<test name='x' title='x'><or><service name='sshd'/></or></test>").isEmpty());
        Assert.assertFalse("nothing but checks in a group", schema.validate("<test name='x' title='x'><or><bogus/></or></test>").isEmpty());
    }
}
