package com.delcyon.capo.server;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;
import java.util.TreeMap;

import org.junit.Assert;
import org.junit.Test;

import com.delcyon.capo.server.ReleaseService.Resolution;

/**
 * FB24955: which release a client runs - its pin, else the release its tags are assigned (all the same one), else the
 * default; tags pointing at different releases are a conflict, not a guess.
 */
public class ReleaseResolutionTest
{
    private final ReleaseService releaseService = new ReleaseService();
    private final Map<String, String> tagReleases = new TreeMap<String, String>(Map.of("beta", "0.2", "canary", "0.3", "dmz", "0.2"));

    @Test
    public void aPinBeatsTagsAndTheDefault()
    {
        Resolution resolution = releaseService.resolve(Arrays.asList("beta"), "0.1", "0.1.18", tagReleases);
        Assert.assertEquals("0.1", resolution.release);
        Assert.assertEquals("pinned", resolution.reason);
    }

    @Test
    public void aTagBeatsTheDefault()
    {
        Resolution resolution = releaseService.resolve(Arrays.asList("beta", "web"), "", "0.1.18", tagReleases);
        Assert.assertEquals("0.2", resolution.release);
        Assert.assertEquals("tag beta", resolution.reason);
    }

    @Test
    public void tagsAgreeingOnOneReleaseAreFine()
    {
        Resolution resolution = releaseService.resolve(Arrays.asList("beta", "dmz"), "", "0.1.18", tagReleases);
        Assert.assertEquals("0.2", resolution.release);
        Assert.assertFalse(resolution.conflict);
    }

    @Test
    public void tagsPointingAtDifferentReleasesAreAConflict()
    {
        Resolution resolution = releaseService.resolve(Arrays.asList("beta", "canary"), "", "0.1.18", tagReleases);
        Assert.assertNull(resolution.release);
        Assert.assertTrue(resolution.conflict);
        Assert.assertTrue(resolution.reason, resolution.reason.contains("beta") && resolution.reason.contains("canary"));
    }

    @Test
    public void theDefaultThenNothing()
    {
        Assert.assertEquals("0.1.18", releaseService.resolve(Arrays.asList("web"), "", "0.1.18", tagReleases).release);
        Resolution nothing = releaseService.resolve(Collections.emptyList(), "", "", tagReleases);
        Assert.assertNull(nothing.release);
        Assert.assertFalse(nothing.conflict);
    }
}
