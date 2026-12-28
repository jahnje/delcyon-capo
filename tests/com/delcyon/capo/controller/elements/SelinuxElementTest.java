package com.delcyon.capo.controller.elements;

import java.util.List;

import org.junit.Assert;
import org.junit.Test;

/** what a module's .fc labels: the paths installing it relabels (restorecon -R) */
public class SelinuxElementTest
{
    @Test
    public void theLabelledPathsAreWhereEachPatternStarts()
    {
        String fileContexts = String.join("\n",
                "/var/ossec/bin/wazuh-control\t--\tgen_context(system_u:object_r:wazuh_control_exec_t,s0)",
                "/var/ossec/etc(/.*)?\t\tgen_context(system_u:object_r:wazuh_control_etc_t,s0)",
                "/usr/lib/systemd/system/wazuh-control\\.service\t--\tgen_context(system_u:object_r:wazuh_control_unit_file_t,s0)",
                "/var/log/wazuh-control.*\t--\tgen_context(system_u:object_r:wazuh_control_log_t,s0)",
                "# a comment",
                "/var(/.*)?\t\tgen_context(system_u:object_r:var_t,s0)",
                "/opt/x[0-9]+/bin\t\tgen_context(system_u:object_r:bin_t,s0)",
                "/var/ossec/etc/ossec.conf\t--\tgen_context(system_u:object_r:wazuh_control_etc_t,s0)");
        List<String> paths = new FileContexts() {}.labelledPaths(fileContexts);
        //nothing as wide as /var or /opt
        Assert.assertEquals(List.of("/var/ossec/bin/wazuh-control", "/var/ossec/etc", "/usr/lib/systemd/system/wazuh-control.service", "/var/log", "/var/ossec/etc/ossec.conf"), paths);
    }
}
