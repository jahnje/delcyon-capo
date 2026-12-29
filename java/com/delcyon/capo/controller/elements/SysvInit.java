package com.delcyon.capo.controller.elements;

import java.io.File;
import java.util.List;

/** SysV init (EL6): starting, stopping and asking about a service */
public interface SysvInit
{
    /** start, stop, restart, reload or status: through service (the script run with a clean environment, from /), else the script itself */
    default List<String> sysvCommand(String action, String name, String serviceTool, File script)
    {
        return serviceTool != null ? List.of(serviceTool, name, action) : List.of(script.getPath(), action);
    }
}
