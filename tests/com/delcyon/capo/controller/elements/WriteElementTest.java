package com.delcyon.capo.controller.elements;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;

import org.junit.Test;

public class WriteElementTest
{
    /** a pushed file in folders the machine hasn't got: they're made, each 0755, and said */
    @Test
    public void missingFoldersAreMade() throws Exception
    {
        Path root = Files.createTempDirectory("capo-write");
        Path folder = root.resolve("authselect/custom/hardening");
        

        String made = new WriteElement.Folders().make(folder);
        assertEquals(root.resolve("authselect") + " " + root.resolve("authselect/custom") + " " + folder, made);
        assertTrue(Files.isDirectory(folder));
        assertEquals("rwxr-xr-x", PosixFilePermissions.toString(Files.getPosixFilePermissions(folder)));
    }

    /** a file in the way isn't turned into a folder */
    @Test(expected = IllegalArgumentException.class)
    public void aFileInTheWayIsRefused() throws Exception
    {
        Path root = Files.createTempDirectory("capo-write");
        Files.writeString(root.resolve("file"), "x");
        

        new WriteElement.Folders().make(root.resolve("file/below"));
    }
}
