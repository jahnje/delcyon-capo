package com.delcyon.capo.webapp.widgets;

import com.delcyon.capo.server.RepositoryChanges;

/**
 * Something on a page that keeps up with the repository by itself: told what changed, it brings what it shows up to
 * date in place - its selection, scroll, ticks and anything being typed left as they are - or, where reloading would
 * lose someone's work, says it changed and leaves reloading to them. Called with the page's update lock held.
 */
public interface QuietRefresh
{
    void changed(RepositoryChanges.Changes changes);
}
