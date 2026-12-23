package com.delcyon.capo.server;

import java.util.ArrayList;
import java.util.List;

/**
 * How often one kind of check (configuration, compliance, integrity) runs on one client, and where that came from. The
 * policies that apply to it each may say (every, minutes); the client's own beats one naming it, which beats a tag's,
 * which beats every client's; as closely aimed, the higher priority; still tied, the more often (and a note says so).
 * None saying: the server's default. 0 minutes: not scheduled (Check now still works).
 */
public class Schedule
{
    /** the client's own policy or modification */
    public static final int OWN = 4;
    /** a policy naming the client */
    public static final int CLIENT = 3;
    /** a policy for one of its tags */
    public static final int TAG = 2;
    /** a policy for every client, or the integrity base policy */
    public static final int EVERY_CLIENT = 1;

    /** what one policy says */
    public static class Candidate
    {
        public final int level;
        public final int priority;
        public final int minutes;
        public final String source;

        public Candidate(int level, int priority, int minutes, String source)
        {
            this.level = level;
            this.priority = priority;
            this.minutes = minutes;
            this.source = source;
        }
    }

    public final String kind;
    public int minutes;
    /** "policy tag-el6", "the server's default" */
    public String from = "";
    /** what it beat, and ties */
    public final List<String> notes = new ArrayList<String>();

    public Schedule(String kind)
    {
        this.kind = kind;
    }

    public boolean isScheduled()
    {
        return minutes > 0;
    }

    public long millis()
    {
        return minutes * 60000L;
    }

    /** "every 60 min (policy tag-el6)", "not scheduled (the server's default)" */
    public String describe()
    {
        String every = minutes <= 0 ? "not scheduled" : minutes % 1440 == 0 ? "every " + (minutes / 1440) + (minutes == 1440 ? " day" : " days") : minutes % 60 == 0 ? "every " + (minutes / 60) + (minutes == 60 ? " hour" : " hours") : "every " + minutes + " min";
        return every + " (" + from + ")";
    }

    /** chooses from what the policies say; none: the default */
    public Schedule choose(List<Candidate> candidates, int defaultMinutes, String defaultSource)
    {
        Candidate best = null;
        for (Candidate candidate : candidates)
        {
            if (best == null || candidate.level > best.level || candidate.level == best.level && candidate.priority > best.priority || candidate.level == best.level && candidate.priority == best.priority && sooner(candidate.minutes, best.minutes))
            {
                best = candidate;
            }
        }
        if (best == null)
        {
            minutes = defaultMinutes;
            from = defaultSource;
            return this;
        }
        minutes = best.minutes;
        from = best.source;
        for (Candidate candidate : candidates)
        {
            if (candidate != best && candidate.minutes != best.minutes)
            {
                notes.add((candidate.level == best.level && candidate.priority == best.priority ? "ties with " : "beats ") + candidate.source + " (" + (candidate.minutes <= 0 ? "not scheduled" : candidate.minutes + " min") + ")");
            }
        }
        return this;
    }

    /** whether a is more often than b (0 being never) */
    private boolean sooner(int a, int b)
    {
        return a > 0 && (b <= 0 || a < b);
    }
}
