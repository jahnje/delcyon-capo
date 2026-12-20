Holds [when](element:when) elements and an optional [otherwise](element:otherwise): the first `when` whose test is true runs, else the `otherwise`.

```
<server:choose>
    <server:when test=".[matches('${release}','centos')]">
        <server:call ref="group('linux_control_centos')"/>
    </server:when>
    <server:when test=".[matches('${release}','rhel.*')]">
        <server:call ref="group('linux_control_rhel')"/>
    </server:when>
    <server:otherwise>
        <server:include src="description.xml"/>
    </server:otherwise>
</server:choose>
```
