# Tickets

A ticket is an outstanding issue, kept until it's done. Each one has:

- a title and a description;
- what it's about: a client, something on it (a file, a service, a package - the **About** box), a tag, or nothing in particular;
- a state: **new** (not started - every ticket starts here), **open** (being worked on), **waiting**, **resolved** or **closed**. The first three are *active*; the last two are done. (Tickets that were **in progress** before **new** came are **open**.)
- a priority: low, normal, high or urgent;
- who has it: a user, a role, both, or no one.

Its history keeps who opened it and when, and every comment, state change, reassignment and edit, with who did it and when.

## Where they are

**Chores > Tickets** (the tree's **tickets**) shows all of them. A client's **Tickets** tab shows those about it or about one of its tags. A tag's tab shows those about the tag or one of its clients. The tab's name counts the active ones there: **Tickets (2)**.

The list shows the active ones (new, open or waiting) by default, most recently changed first. **State** shows all of them or one state, and **Mine** shows those assigned to you or to one of your roles. Click a ticket's number to open it below the list. There you can:

- **Comment**;
- **Change state**, using the comment box as its note;
- **Reassign** it to a user and/or role, or **Take it** (a **new** one becomes **open**: you're starting on it);
- **Edit** its title, description, priority or what it's about. Each change goes in its history.

To change several at once, check them in the list (the box at the top checks every one shown) and choose, in the bar above it, any of a state, a priority, a user and a role ("(no user)" and "(no role)" clear them), and a comment. **Change the checked** does it to each, and each change goes in each one's history as if done to it alone: the comment, then the state, the assignee and the priority. Whatever's left "as is" stays each ticket's own. If one ticket or value is wrong, none is changed. Only the tickets shown are changed: one the search or filter hides isn't checked any more.

**New ticket…** opens one, about the client or tag being shown unless you choose another.

**Chores > New ticket…** opens one from any page, in a dialog over it. It's about what you're looking at: the client (or tag) whose page it is, and the item shown on its tab - a file, a service, a package. The ticket keeps the page's address as **Opened from**, a link back to it. Untick the line saying so for a ticket about nothing in particular.

As in FeatureBase, a ticket is one text: its first line, up to its first sentence's end (at most 100 characters), is its title. The API takes a `title` too, which wins.

## Searching

The search box looks for every word you give - a "quoted phrase" as a whole - in each ticket's title, description, comments, what it's about (the client's id and hostname, the path or service, the tag) and who has it or opened it. Case doesn't matter. `field:value` narrows it:

- `state:waiting`, `state:open` (exactly that state; `state:active` is new, open or waiting);
- `priority:high`;
- `assigned:pat` (a user or a role; `assigned:none` for no one);
- `client:gateway` (an id or hostname);
- `tag:el9`;
- `by:pat` (who opened it);
- `id:T-12`.

## Who may

Seeing tickets takes **Tickets > View**. Opening and changing them takes **Tickets > Open and change**. Neither is about a server, so a role grants them for all tickets.

## Where they're kept

Each ticket is kept in the repository as `tickets/T-<n>.xml`.

## The API

- `GET /api/tickets` searches them, with:
  - `q`: words and field:value;
  - `state`: active (new, open or waiting - the default), all, or one state;
  - `client`: with its tags' tickets;
  - `tag`: with its clients' tickets;
  - `assigned`: a user, or `me`.
- `GET /api/tickets/<id>` gives one ticket and its history.
- `POST /api/tickets` opens one: `description` (its first line or sentence is the title) or `title`, plus any of `priority`, `client`, `about`, `tag`, `user`, `role` and `page` (the capo page it's about, as `/clients/capo.client.4?tab=Services&item=fwupd`).
- `POST /api/tickets/batch` changes several: `ids` (a list, or comma-separated), and any of `state`, `priority`, `user`, `role` (`""` for none; one not given stays each ticket's) and `comment`. If a ticket or value is wrong, none is changed.
- `POST /api/tickets/<id>/comment` takes `text`.
- `POST /api/tickets/<id>/state` takes `state` and a `note`.
- `POST /api/tickets/<id>/assign` takes `user` and/or `role`, and a `note`.
- `POST /api/tickets/<id>/edit` changes whichever of its fields are given.
