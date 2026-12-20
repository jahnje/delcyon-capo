# Examples

A server script (`controller/default.xml`) that sends each client to a group by its OS, looks a Mac up in a table by its MAC address, and copies it a file with values filled in. (From the original site; `copy` is now [sync](element:sync).)

```
<?xml version="1.0" encoding="UTF-8"?>
<server:Capo name="main" mainGroup="default"
    xmlns:server="http://www.delcyon.com/capo-server"
    xmlns:client="http://www.delcyon.com/capo-client">

    <server:include src="linux_clients.xml"/>

    <server:group name="default">
        <server:choose>
            <server:when test="//var[@name = 'os.name' and @value = 'Linux']">
                <server:call ref="group('linux_group')"/>
            </server:when>
            <server:when test="//var[@name = 'os.name' and matches(@value,'.*win.*','i')]">
                <server:call ref="group('windows_group')"/>
            </server:when>
            <server:when test=".[matches('${os.name}','Mac OS X','i')]">
                <server:call ref="group('osx_group')"/>
            </server:when>
            <server:otherwise>
                <server:call ref="group('other_group')"/>
            </server:otherwise>
        </server:choose>
        <server:log output="STDERR" message="hostname = ${hostname} MAC = ${MAC}"/>
    </server:group>

    <server:group name="osx_group" returns="MAC,hostname">
        <server:log output="STDOUT" message="Processing OSX Group"/>
        <client:command name="osx_ifconfig" exec="/sbin/ifconfig"/>
        <server:transform name="osx_ifconfig_transform" stylesheet="osx_ifconfig_command_stdout_parser.xsl" ref="${osx_ifconfig}"/>
        <server:var name="MAC" eval="${osx_ifconfig_transform}/link[@dev = 'en0']/@ether"/>
        <server:call ref="group('osx_client_group')"/>
    </server:group>

    <server:group name="osx_client_group" entry="//table[@name = 'clients']/entry[@key = '${MAC}']" returns="hostname">
        <server:choose>
            <server:when test=".[string-length('${clientName}') > 0]">
                <client:command name="hostname" exec="/bin/hostname"/>
                <server:var name="hostname" eval="${hostname}/stdout"/>
                <server:sync src="file:test.txt" dest="remote:file:test.txt.copy">
                    <server:triggerFilter replacement="${clientName}" trigger="TEST2"/>
                    <server:regexFilter replacement="T" regex="t"/>
                </server:sync>
            </server:when>
            <server:otherwise>
                <server:log output="STDERR" message="DOH!"/>
            </server:otherwise>
        </server:choose>
    </server:group>
</server:Capo>
```

## The same today, without a script

Most of what scripts were for is now done from pages: a file in the configuration library with `@@SHORT_HOSTNAME@@` or your own `@@CLIENT_NAME@@` in it, a rule applying it to the tag `osx`, and the value set for each client under Configuration. The page pushes it, and the Status page says whether it's in place.
