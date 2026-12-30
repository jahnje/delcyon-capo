package com.delcyon.capo.resources;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.resources.ServicesService.ServiceState;
import com.delcyon.capo.server.OnDemandService;

/**
 * FB24955: a client's services as it lists them (client:services) - a line a service: name, enabled, active, sub, since
 * and description - and which of them a configuration policy can say are enabled or disabled.
 */
public class ServicesServiceTest
{
    private final ServicesService service = new ServicesService(new OnDemandService());

    @Test
    public void aListIsReadLineByLineByName()
    {
        String text = "sshd\tenabled\tactive\trunning\t1766700000000\tOpenSSH server daemon\n"
                + "auditd\tenabled\tactive\trunning\t0\tSecurity Auditing Service\n"
                + "not a service line\n"
                + "cups\tdisabled\tfailed\tfailed\t0\tCUPS Scheduler\n";
        List<ServiceState> services = service.parse(text);
        Assert.assertEquals(List.of("auditd", "cups", "sshd"), services.stream().map(one -> one.name).toList());
        ServiceState sshd = services.get(2);
        Assert.assertTrue(sshd.isEnabled() && sshd.isRunning() && sshd.isFailed() == false);
        Assert.assertEquals(1766700000000L, sshd.since);
        Assert.assertEquals("OpenSSH server daemon", sshd.description);
        Assert.assertTrue(services.get(1).isFailed());
    }

    /** only one that's enabled or disabled can be switched by a policy: not static, masked, generated or a template */
    @Test
    public void whatAPolicyCanSwitch()
    {
        Assert.assertTrue(state("sshd", "enabled").isSwitchable());
        Assert.assertTrue(state("cups", "disabled").isSwitchable());
        for (String fixed : List.of("static", "masked", "generated", "indirect", "alias", "not-found", ""))
        {
            Assert.assertFalse(fixed, state("dbus", fixed).isSwitchable());
        }
        Assert.assertFalse("a template", state("getty@", "enabled").isSwitchable());
        Assert.assertTrue("a timer, by its whole name", state("aidecheck.timer", "enabled").isSwitchable());
        Assert.assertFalse("a timer template", state("fstrim@.timer", "enabled").isSwitchable());
        Assert.assertTrue(state("x", "enabled-runtime").isEnabled());
    }

    /** failed counts as down only when it's meant to run: not disabled, masked, or gone (its unit file removed while it was failed) */
    @Test
    public void failedIsDownOnlyWhenMeantToRun()
    {
        Assert.assertTrue(failed("kdump", "enabled").isDown());
        Assert.assertTrue(failed("aide-check", "static").isDown());
        for (String notMeant : List.of("disabled", "masked", "not-found"))
        {
            Assert.assertTrue(notMeant, failed("x", notMeant).isFailed());
            Assert.assertFalse(notMeant, failed("x", notMeant).isDown());
        }
        Assert.assertTrue(failed("aidecheck.timer", "not-found").isGone());
        Assert.assertFalse(failed("kdump", "enabled").isGone());
    }

    private ServiceState failed(String name, String enabled)
    {
        return new ServiceState(String.join("\t", name, enabled, "failed", "failed", "0", ""));
    }

    private ServiceState state(String name, String enabled)
    {
        return new ServiceState(String.join("\t", name, enabled, "inactive", "dead", "0", ""));
    }
}
