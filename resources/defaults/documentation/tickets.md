# Tickets

A ticket is an outstanding issue, kept until it's done. Each one has:

- a title and a description;
- what it's about: a client, something on it (a file, a service, a package - the **About** box), a tag, or nothing in particular;
- a state: **open**, **in progress**, **waiting**, **resolved** or **closed** (the last two are done);
- a priority: low, normal, high or urgent;
- who has it: a user, a role, both, or no one.

Its history keeps who opened it and when, and every comment, state change, reassignment and edit, with who did it and when.

## Where they are

**Chores > Tickets** (the tree's **tickets**) shows all of them. A client's **Tickets** tab shows those about it or about one of its tags. A tag's tab shows those about the tag or one of its clients. The tab's name counts the open ones there: **Tickets (2)**.

The list shows the open ones by default, most recently changed first. **State** shows all of them or one state, and **Mine** shows those assigned to you or to one of your roles. Click a ticket's number to open it below the list. There you can:

- **Comment**;
- **Change state**, using the comment box as its note;
- **Reassign** it to a user and/or role, or **Take it**;
- **Edit** its title, description, priority or what it's about. Each change goes in its history.

**New ticket…** opens one, about the client or tag being shown unless you choose another.

## Searching

The search box looks for every word you give - a "quoted phrase" as a whole - in each ticket's title, description, comments, what it's about (the client's id and hostname, the path or service, the tag) and who has it or opened it. Case doesn't matter. `field:value` narrows it:

- `state:waiting` (`state:open` is any state not done);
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
  - `state`: open (the default), all, or one state;
  - `client`: with its tags' tickets;
  - `tag`: with its clients' tickets;
  - `assigned`: a user, or `me`.
- `GET /api/tickets/<id>` gives one ticket and its history.
- `POST /api/tickets` opens one: `title`, plus any of `description`, `priority`, `client`, `about`, `tag`, `user` and `role`.
- `POST /api/tickets/<id>/comment` takes `text`.
- `POST /api/tickets/<id>/state` takes `state` and a `note`.
- `POST /api/tickets/<id>/assign` takes `user` and/or `role`, and a `note`.
- `POST /api/tickets/<id>/edit` changes whichever of its fields are given.
