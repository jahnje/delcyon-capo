package com.delcyon.capo.client;

import org.junit.Assert;
import org.junit.Test;

/** a step's vault values don't come back in what it writes, whole or a line at a time */
public class ClientTasksStepTest
{
    @Test
    public void aStepsVaultValuesAreBlankedOutOfItsOutput()
    {
        ClientTasks.Step step = new ClientTasks.Step("", "echo $CAPO_VAULT_X", 0, 10);
        step.environment.put("CAPO_VAULT_X", "hunter2-hunter2");
        step.environment.put("CAPO_VAULT_KEYS", "ssh-ed25519 AAAAfirstkey a@b\nssh-ed25519 AAAAsecondkey c@d\n");
        Assert.assertEquals("token (CAPO_VAULT_X) done\n", step.hide("token hunter2-hunter2 done\n"));
        Assert.assertEquals("(CAPO_VAULT_KEYS)\n", step.hide("ssh-ed25519 AAAAsecondkey c@d\n"));
        Assert.assertEquals("nothing secret\n", step.hide("nothing secret\n"));
    }
}
