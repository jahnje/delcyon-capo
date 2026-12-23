package com.delcyon.capo.server;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.Test;

/** how often a check runs: the closest-aimed policy's every, then the higher priority, then the more often; else the default */
public class ScheduleTest
{
    private Schedule.Candidate says(int level, int priority, int minutes, String source)
    {
        return new Schedule.Candidate(level, priority, minutes, source);
    }

    @Test
    public void noPolicySayingGivesTheDefault()
    {
        Schedule schedule = new Schedule("configuration").choose(List.of(), 1440, "the server's default");
        assertEquals(1440, schedule.minutes);
        assertEquals("every 1 day (the server's default)", schedule.describe());
        assertTrue(schedule.notes.isEmpty());
    }

    @Test
    public void theClosestAimedWinsWhateverItsPriority()
    {
        Schedule schedule = new Schedule("compliance").choose(List.of(
                says(Schedule.EVERY_CLIENT, 50, 30, "every-client"),
                says(Schedule.TAG, 0, 120, "tag-el6"),
                says(Schedule.OWN, 0, 15, "client-capo.client.10")), 1440, "default");
        assertEquals(15, schedule.minutes);
        assertEquals("client-capo.client.10", schedule.from);
        assertEquals(List.of("beats every-client (30 min)", "beats tag-el6 (120 min)"), schedule.notes);
    }

    @Test
    public void asCloselyAimedTheHigherPriorityWinsThenTheMoreOften()
    {
        Schedule byPriority = new Schedule("integrity").choose(List.of(says(Schedule.TAG, 0, 15, "tag a"), says(Schedule.TAG, 5, 240, "tag b")), 1440, "default");
        assertEquals(240, byPriority.minutes);
        assertEquals("every 4 hours (tag b)", byPriority.describe());
        Schedule tied = new Schedule("integrity").choose(List.of(says(Schedule.TAG, 0, 240, "tag a"), says(Schedule.TAG, 0, 60, "tag b")), 1440, "default");
        assertEquals(60, tied.minutes);
        assertEquals(List.of("ties with tag a (240 min)"), tied.notes);
    }

    @Test
    public void zeroIsNotScheduledAndNeverMoreOften()
    {
        Schedule off = new Schedule("configuration").choose(List.of(says(Schedule.CLIENT, 0, 0, "names it")), 60, "default");
        assertFalse(off.isScheduled());
        assertEquals("not scheduled (names it)", off.describe());
        Schedule tied = new Schedule("configuration").choose(List.of(says(Schedule.TAG, 0, 0, "tag a"), says(Schedule.TAG, 0, 90, "tag b")), 60, "default");
        assertEquals(90, tied.minutes);
    }
}
