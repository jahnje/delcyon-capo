package com.delcyon.capo.integrity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * What changed between a baseline (or any earlier scan) and a scan, by each path's criteria: added, removed and changed
 * paths with the attributes that differ. Paths the current policy no longer watches are dropped from the baseline rather
 * than reported as removed.
 */
public class ScanComparison
{
    public enum Kind
    {
        added, removed, changed
    }

    /** one path's change */
    public static class Change
    {
        public final String path;
        public final Kind kind;
        /** the attributes that differ (changed only) */
        public final List<String> attributes;
        public final ScanEntry before;
        public final ScanEntry after;

        public Change(String path, Kind kind, List<String> attributes, ScanEntry before, ScanEntry after)
        {
            this.path = path;
            this.kind = kind;
            this.attributes = attributes;
            this.before = before;
            this.after = after;
        }

        /** the severity of the newer side (the baseline's for a removal) */
        public int getSeverity()
        {
            return (after != null ? after : before).severity;
        }

        public boolean isAutoApproved()
        {
            return (after != null ? after : before).autoApprove;
        }
    }

    public final List<Change> changes = new ArrayList<Change>();
    /** baseline paths the policy no longer watches */
    public final List<String> dropped = new ArrayList<String>();

    /**
     * @param policy the policy the scan was made with, to tell paths no longer watched from removed ones; null to treat
     * every missing path as removed
     */
    public ScanComparison(ScanArchive baseline, ScanArchive scan, IntegrityPolicy policy)
    {
        TreeSet<String> paths = new TreeSet<String>(baseline.entries.keySet());
        paths.addAll(scan.entries.keySet());
        for (String path : paths)
        {
            ScanEntry before = baseline.entries.get(path);
            ScanEntry after = scan.entries.get(path);
            if (before == null)
            {
                changes.add(new Change(path, Kind.added, List.of(), null, after));
            }
            else if (after == null)
            {
                if ((policy != null && policy.decide(path, "directory".equals(before.type)).watched == false) || isSkipped(path, scan))
                {
                    dropped.add(path);
                }
                else
                {
                    changes.add(new Change(path, Kind.removed, List.of(), before, null));
                }
            }
            else
            {
                List<String> differences = after.differences(before);
                if (differences.isEmpty() == false)
                {
                    changes.add(new Change(path, Kind.changed, differences, before, after));
                }
            }
        }
    }

    /** whether the client left path out of the scan itself (its own scans) */
    private boolean isSkipped(String path, ScanArchive scan)
    {
        for (String skipped : scan.info.getProperty("skipped", "").split(";"))
        {
            if (skipped.isEmpty() == false && (path.equals(skipped) || path.startsWith(skipped + "/")))
            {
                return true;
            }
        }
        return false;
    }

    /** the changes the policy approves by itself */
    public List<Change> getAutoApproved()
    {
        List<Change> approved = new ArrayList<Change>();
        for (Change change : changes)
        {
            if (change.isAutoApproved())
            {
                approved.add(change);
            }
        }
        return approved;
    }

    /** the changes waiting for someone */
    public List<Change> getPending()
    {
        List<Change> pending = new ArrayList<Change>();
        for (Change change : changes)
        {
            if (change.isAutoApproved() == false)
            {
                pending.add(change);
            }
        }
        return pending;
    }

    /**
     * A new baseline: the old one with the approved changes taken from the scan (and the dropped paths gone); every
     * other path stays as the baseline had it.
     */
    public ScanArchive promote(ScanArchive baseline, ScanArchive scan, Collection<Change> approved)
    {
        ScanArchive promoted = new ScanArchive();
        promoted.info.putAll(baseline.info);
        promoted.entries.putAll(baseline.entries);
        promoted.content.putAll(baseline.content);
        for (String path : dropped)
        {
            promoted.entries.remove(path);
            promoted.content.remove(path);
        }
        for (Change change : approved)
        {
            if (change.kind == Kind.removed)
            {
                promoted.entries.remove(change.path);
                promoted.content.remove(change.path);
            }
            else
            {
                promoted.entries.put(change.path, change.after);
                byte[] content = scan.content.get(change.path);
                if (content == null)
                {
                    promoted.content.remove(change.path);
                }
                else
                {
                    promoted.content.put(change.path, content);
                }
            }
        }
        return promoted;
    }

    /** counts by kind, for a summary */
    public Map<Kind, Integer> count(Collection<Change> of)
    {
        Map<Kind, Integer> counts = new java.util.EnumMap<Kind, Integer>(Kind.class);
        for (Change change : of)
        {
            counts.merge(change.kind, 1, Integer::sum);
        }
        return counts;
    }
}
