package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.regex.Pattern;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.configuration.ConfigurationService;
import com.delcyon.capo.integrity.PackageFiles;
import com.delcyon.capo.integrity.PackageFiles.Found;
import com.delcyon.capo.integrity.PackageFiles.Kind;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.util.PathGlobs;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTimer;

/**
 * Files with its packages, on a client's Compare tab: its files (as its last integrity scan has them, under the
 * directories given) beside what its packages installed - to find what was made or edited there. Lists the files no
 * package has and those changed from their package (and, ticked, those that can't be told), filtered by what they
 * are, config files only and path globs; the ones ticked are taken into the library, and - asked - kept on clients
 * with a copy rule each.
 */
public class WPackageFiles extends WContainerWidget implements ClientNames, PathGlobs, com.delcyon.capo.util.LineDiff, Located
{
    private static final String PASS = "#3c763d";
    private static final String FAIL = "#a94442";
    private static final String WARN = "#8a6d3b";
    private static final String MUTED = "#6c757d";
    /** rows listed at once; the filters get to the rest */
    private static final int SHOWN = 500;
    /** what's usually noise under the default directories: caches, generated files */
    private static final String DEFAULT_LEAVE_OUT = "!/opt/capo/**, !/var/capo/**, !/etc/alternatives/**, !/etc/.pwd.lock, !/etc/.updated, !/etc/.java/.systemPrefs/com/delcyon/**, !**/.cache/**, !**/*.pyc, !**/__pycache__/**, !/etc/pki/ca-trust/extracted/**, !/etc/selinux/**, !/etc/ld.so.cache, !/etc/*.db";

    private String clientID;
    private final WLineEdit under = new WLineEdit();
    private final WPushButton look = new WPushButton("Compare its files with its packages");
    private final WText progress = new WText("", TextFormat.Plain);
    private final WTimer timer = new WTimer();
    private final WText summary = new WText("", TextFormat.UnsafeXHTML);
    private final WContainerWidget filterBar = new WContainerWidget();
    private final Set<Kind> shownKinds = new LinkedHashSet<Kind>(List.of(Kind.unpackaged, Kind.differs));
    private final List<WCheckBox> kindBoxes = new ArrayList<WCheckBox>();
    private final WCheckBox configOnly = new WCheckBox("config files only");
    /** symlinks (services enabled, alternatives) listed too: the library takes files */
    private final WCheckBox links = new WCheckBox("symlinks");
    private final WLineEdit pathFilter = new WLineEdit();
    private final WText shownText = new WText("", TextFormat.Plain);
    private final WContainerWidget importBar = new WContainerWidget();
    private final WPushButton addToLibrary = new WPushButton("Add the ticked to the library");
    private final WCheckBox makeRules = new WCheckBox("and keep each on ");
    private WAudienceChooser forWhom;
    private final WContainerWidget forWhomBox = new WContainerWidget();
    private final WText result = new WText("", TextFormat.Plain);
    private final WContainerWidget tableBox = new WContainerWidget();
    /** the file clicked: what it is, and its contents as they are on the client now */
    private final WContainerWidget detail = new WContainerWidget();
    private String selected;
    private final BusyButtons busy = new BusyButtons(this::say);
    private PackageFiles.Result latest;
    /** the files ticked to take into the library */
    private final Set<String> ticked = new LinkedHashSet<String>();
    private List<Found> shown = new ArrayList<Found>();

    public WPackageFiles()
    {
        setMargin(16, Side.Top);
        WText title = new WText("Files vs packages", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 15px; font-weight: bold; border-top: 1px solid #ddd; padding-top: 10px;");
        addWidget(title);
        addWidget(html("<div>" + escape("Which files were made or edited here: its files, as its last integrity scan found them, beside what its packages installed - the files no package has, and those changed from their package. Tick them to take into the library.") + "</div>"));
        WContainerWidget lookBar = new WContainerWidget();
        lookBar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin-top: 6px; flex-wrap: wrap;");
        lookBar.addWidget(new WText("Under ", TextFormat.Plain));
        under.setText(PackageFiles.DEFAULT_UNDER);
        under.setToolTip("Directories (each with everything under it) or globs, comma separated - only what the integrity policy scans is there");
        under.setAttributeValue("style", "width: 520px; display: inline-block;");
        lookBar.addWidget(under);
        look.addStyleClass("btn-primary");
        look.setToolTip("Asks the client which package each of these files is from, and compares them with what the package installed (read-only)");
        look.clicked().addListener(this, this::start);
        lookBar.addWidget(look);
        progress.setAttributeValue("style", "color: " + WARN + ";");
        lookBar.addWidget(progress);
        addWidget(lookBar);
        summary.setInline(false);
        summary.setAttributeValue("style", "margin-top: 8px;");
        addWidget(summary);
        //what to list
        filterBar.setAttributeValue("style", "display: flex; align-items: center; gap: 14px; margin-top: 6px; flex-wrap: wrap;");
        filterBar.addWidget(spaced("Show"));
        for (Kind kind : Kind.values())
        {
            //a label from the start: one added to a box already shown doesn't appear
            WCheckBox box = new WCheckBox(label(kind));
            box.setChecked(shownKinds.contains(kind));
            box.checked().addListener(this, () -> {
                shownKinds.add(kind);
                showTable();
            });
            box.unChecked().addListener(this, () -> {
                shownKinds.remove(kind);
                showTable();
            });
            kindBoxes.add(box);
            filterBar.addWidget(box);
        }
        configOnly.setToolTip("Only the files their package calls config files - the ones meant to be edited");
        configOnly.changed().addListener(this, this::showTable);
        filterBar.addWidget(configOnly);
        links.setToolTip("List symlinks too (services enabled, alternatives chosen) - the library only takes files");
        links.changed().addListener(this, this::showTable);
        filterBar.addWidget(links);
        filterBar.addWidget(spaced("path"));
        pathFilter.setText(DEFAULT_LEAVE_OUT);
        pathFilter.setToolTip("Only these paths: * is any name or part of one, ** any directories, ? one character; part of a path with no wildcards matches anywhere in it. Comma separated; one starting with ! leaves its paths out.");
        pathFilter.setAttributeValue("style", "width: 560px; display: inline-block;");
        pathFilter.enterPressed().addListener(this, this::showTable);
        pathFilter.blurred().addListener(this, this::showTable);
        filterBar.addWidget(pathFilter);
        //take them in
        importBar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin-top: 8px; flex-wrap: wrap;");
        addToLibrary.setToolTip("Reads each ticked file from the client and keeps it in the configuration library (one already there isn't replaced)");
        addToLibrary.clicked().addListener(this, this::add);
        importBar.addWidget(addToLibrary);
        makeRules.setToolTip("A copy rule for each, putting it back at its path - on this client, the clients with a tag, or every client - with the owner, group and mode it has now");
        makeRules.checked().addListener(this, () -> forWhomBox.setHidden(false));
        makeRules.unChecked().addListener(this, () -> forWhomBox.setHidden(true));
        importBar.addWidget(makeRules);
        forWhomBox.setHidden(true);
        importBar.addWidget(forWhomBox);
        addWidget(importBar);
        result.setInline(false);
        result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap;");
        addWidget(result);
        //the filter sits on the table it filters
        addWidget(filterBar);
        shownText.setInline(false);
        shownText.setAttributeValue("style", "margin-top: 6px; color: " + MUTED + ";");
        addWidget(shownText);
        //the list beside the file clicked
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start; margin-top: 6px;");
        tableBox.setAttributeValue("style", "flex: 1 1 38%; min-width: 0; max-height: 720px; overflow: auto;");
        detail.setAttributeValue("style", "flex: 1 1 62%; min-width: 0; max-height: 720px; overflow: auto; border-left: 3px solid #ddd; padding-left: 10px;");
        detail.setHidden(true);
        row.addWidget(tableBox);
        row.addWidget(detail);
        addWidget(row);
        timer.setInterval(java.time.Duration.ofMillis(1000));
        timer.timeout().addListener(this, this::poll);
    }

    private PackageFiles service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService().getPackageFiles();
    }

    private ConfigurationService configuration()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            selected = null;
            detail.clear();
            detail.setHidden(true);
            ticked.clear();
            result.setText("");
            this.clientID = clientID;
            forWhomBox.clear();
            try
            {
                CapoServer server = (CapoServer) CapoApplication.getApplication();
                forWhom = new WAudienceChooser(List.of(clientID), server.getReleaseService().listTags(), server.getReleaseService().getOSTags(clientID));
            }
            catch (Exception exception)
            {
                forWhom = new WAudienceChooser(List.of(clientID), List.of(), List.of());
            }
            forWhomBox.addWidget(forWhom);
            forWhomBox.addWidget(new WText(" with a copy rule", TextFormat.Plain));
        }
        load();
    }

    public void load()
    {
        if (clientID == null)
        {
            return;
        }
        if (service().getProgress(clientID) != null)
        {
            look.setDisabled(true);
            timer.start();
            poll();
            return;
        }
        try
        {
            latest = service().latest(clientID);
        }
        catch (Exception exception)
        {
            latest = null;
            summary.setText(escape("Couldn't read the last comparison: " + exception.getMessage()));
        }
        showResult();
    }

    private void start()
    {
        try
        {
            service().start(clientID, under.getText().trim());
            look.setDisabled(true);
            result.setText("");
            timer.start();
            poll();
        }
        catch (Exception exception)
        {
            say(exception.getMessage());
        }
    }

    private void poll()
    {
        PackageFiles.Progress running = service().getProgress(clientID);
        if (running != null)
        {
            long seconds = (System.currentTimeMillis() - running.started) / 1000;
            progress.setText(running.doing.substring(0, 1).toUpperCase() + running.doing.substring(1) + (running.total > 0 ? " - " + String.format("%,d", running.done) + " of " + String.format("%,d", running.total) + " files" : "") + "... " + seconds + " s");
            return;
        }
        timer.stop();
        progress.setText("");
        look.setDisabled(false);
        load();
    }

    private void showResult()
    {
        boolean any = latest != null && latest.problem.isEmpty();
        filterBar.setHidden(any == false);
        importBar.setHidden(any == false);
        if (latest == null)
        {
            summary.setText(muted("Not compared yet."));
            tableBox.clear();
            shownText.setText("");
            return;
        }
        String when = new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(latest.when));
        if (latest.problem.isEmpty() == false)
        {
            summary.setText("<span style='color: " + FAIL + "; font-weight: bold;'>" + escape("Couldn't compare (" + when + "): " + latest.problem) + "</span>");
            tableBox.clear();
            shownText.setText("");
            return;
        }
        if (latest.under.isEmpty() == false && under.getText().equals(PackageFiles.DEFAULT_UNDER))
        {
            under.setText(latest.under);
        }
        summary.setText("<b>" + String.format("%,d", latest.looked) + " files</b>" + muted(" under " + (latest.under.isEmpty() ? "everything scanned" : latest.under) + ", from scan " + latest.scan + ", compared " + when + ": ")
                + "<span style='color: " + PASS + ";'>" + String.format("%,d", latest.matched) + " as their package installed them</span>, "
                + "<span style='color: " + FAIL + "; font-weight: 600;'>" + String.format("%,d", latest.count(Kind.unpackaged)) + " from no package</span>, "
                + "<span style='color: " + WARN + "; font-weight: 600;'>" + String.format("%,d", latest.count(Kind.differs)) + " changed from their package</span>, "
                + muted(String.format("%,d", latest.count(Kind.unknown)) + " can't be told"));
        showTable();
        //the address can ask for one file (?tab=Compare&view=Files with its packages&item=/etc/x&with=...)
        String asked = requested("Compare", "item");
        if (asked != null)
        {
            latest.found.stream().filter(one -> one.path.equals(asked)).findFirst().ifPresent(this::select);
        }
    }

    /** the file open, and what it's compared with */
    private String shownWith;

    @Override
    public void reportLocation()
    {
        if (selected != null)
        {
            located("item", selected);
            located("with", shownWith);
        }
    }

    private String label(Kind kind)
    {
        return switch (kind)
        {
            case unpackaged -> "From no package";
            case differs -> "Changed from its package";
            default -> "Can't be told";
        };
    }

    private void showTable()
    {
        tableBox.clear();
        if (latest == null || latest.problem.isEmpty() == false)
        {
            return;
        }
        //the path filter's globs: any of its patterns (or none), and none of its ! ones
        List<Pattern> wanted = new ArrayList<Pattern>();
        List<Pattern> unwanted = new ArrayList<Pattern>();
        for (String pattern : pathFilter.getText().split(","))
        {
            pattern = pattern.trim();
            if (pattern.startsWith("!") && pattern.length() > 1)
            {
                unwanted.add(pathPattern(pattern.substring(1).trim()));
            }
            else if (pattern.isEmpty() == false && pattern.startsWith("!") == false)
            {
                wanted.add(pathPattern(pattern));
            }
        }
        List<Found> wherever = new ArrayList<Found>();
        for (Found found : latest.found)
        {
            if ((configOnly.isChecked() == false || found.config) && (links.isChecked() || "symlink".equals(found.type) == false) && (wanted.isEmpty() || wanted.stream().anyMatch(pattern -> pattern.matcher(found.path).matches())) && unwanted.stream().noneMatch(pattern -> pattern.matcher(found.path).matches()))
            {
                wherever.add(found);
            }
        }
        Kind[] kinds = Kind.values();
        for (int index = 0; index < kinds.length; index++)
        {
            Kind kind = kinds[index];
            kindBoxes.get(index).setText(label(kind) + " (" + String.format("%,d", wherever.stream().filter(found -> found.kind == kind).count()) + ")");
        }
        shown = wherever.stream().filter(found -> shownKinds.contains(found.kind)).toList();
        ticked.retainAll(shown.stream().map(found -> found.path).toList());
        shownText.setText(String.format("%,d", shown.size()) + " listed" + (shown.size() > SHOWN ? ", the first " + SHOWN + " shown - narrow them with the filters" : "") + (ticked.isEmpty() ? "" : "; " + ticked.size() + " ticked"));
        addToLibrary.setText("Add the " + ticked.size() + " ticked to the library");
        addToLibrary.setDisabled(ticked.isEmpty());
        if (shown.isEmpty())
        {
            return;
        }
        WTable table = new WTable();
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "font-size: 12px; max-width: 110em;");
        WCheckBox all = new WCheckBox();
        all.setToolTip("Tick every one listed");
        all.setChecked(ticked.isEmpty() == false && ticked.size() == Math.min(shown.size(), SHOWN));
        all.changed().addListener(this, () -> {
            if (all.isChecked())
            {
                shown.stream().limit(SHOWN).filter(found -> "file".equals(found.type)).forEach(found -> ticked.add(found.path));
            }
            else
            {
                ticked.clear();
            }
            showTable();
        });
        table.getElementAt(0, 0).addWidget(all);
        String[] headers = { "What", "Path", "Package", "What differs", "Owner, mode", "Size" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column + 1).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (Found found : shown)
        {
            if (row > SHOWN)
            {
                break;
            }
            if ("file".equals(found.type))
            {
                WCheckBox tick = new WCheckBox();
                tick.setChecked(ticked.contains(found.path));
                tick.checked().addListener(this, () -> {
                    ticked.add(found.path);
                    updateTicked();
                });
                tick.unChecked().addListener(this, () -> {
                    ticked.remove(found.path);
                    updateTicked();
                });
                table.getElementAt(row, 0).addWidget(tick);
            }
            String color = found.kind == Kind.unpackaged ? FAIL : found.kind == Kind.differs ? WARN : MUTED;
            table.getElementAt(row, 1).addWidget(html("<span style='color: " + color + "; font-weight: 600; white-space: nowrap;'>" + escape(found.kind == Kind.unpackaged ? "no package" : found.kind == Kind.differs ? "changed" : "can't tell") + "</span>" + (found.config ? muted(" config") : "")));
            WText pathText = new WText(found.path + ("file".equals(found.type) ? "" : " (" + found.type + ")"), TextFormat.Plain);
            pathText.setAttributeValue("style", "cursor: pointer; color: #337ab7;" + (found.path.equals(selected) ? " font-weight: bold;" : ""));
            pathText.setToolTip("Show what it is and its contents now");
            pathText.clicked().addListener(this, () -> select(found));
            table.getElementAt(row, 2).addWidget(pathText);
            if (found.path.equals(selected))
            {
                table.getRowAt(row).setStyleClass("info");
            }
            table.getElementAt(row, 3).addWidget(new WText(found.packages.replace(",", ", "), TextFormat.Plain));
            table.getElementAt(row, 4).addWidget(new WText(found.kind == Kind.unpackaged ? "" : found.why, TextFormat.Plain));
            table.getElementAt(row, 5).addWidget(new WText(found.owner + ":" + found.group + " " + found.mode, TextFormat.Plain));
            table.getElementAt(row, 6).addWidget(new WText(found.size + "", TextFormat.Plain));
            row++;
        }
        tableBox.addWidget(table);
    }

    /** a file clicked: what it is, then its contents read from the client (off the request) */
    private void select(Found found)
    {
        selected = found.path;
        shownWith = null;
        located("item", found.path);
        showTable();
        detail.clear();
        detail.setHidden(false);
        WText heading = new WText(found.path, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 14px;");
        detail.addWidget(heading);
        String color = found.kind == Kind.unpackaged ? FAIL : found.kind == Kind.differs ? WARN : MUTED;
        detail.addWidget(html("<div style='color: " + color + "; font-weight: 600;'>" + escape(label(found.kind) + (found.config ? " - a config file" : "")) + "</div>"));
        if (found.packages.isEmpty() == false)
        {
            detail.addWidget(html("<div>" + escape("Package: " + found.packages.replace(",", ", ")) + "</div>"));
        }
        if (found.kind != Kind.unpackaged)
        {
            detail.addWidget(html("<div>" + escape("What differs: " + found.why) + "</div>"));
        }
        detail.addWidget(html("<div style='color: " + MUTED + ";'>" + escape(found.type + ", " + found.owner + ":" + found.group + " " + found.mode + ", " + String.format("%,d", found.size) + " bytes, when scanned") + "</div>"));
        if ("file".equals(found.type) == false)
        {
            return;
        }
        //compare with: its package's copy, the library's, another client's - or just show it
        List<String> labels = new ArrayList<String>();
        List<String[]> sources = new ArrayList<String[]>();
        String nevra = found.packages.split(",")[0].trim();
        if (found.kind != Kind.unpackaged && nevra.isEmpty() == false)
        {
            labels.add(nevra + "'s copy (signed)");
            sources.add(new String[] { "package", nevra });
        }
        try
        {
            ConfigurationService configuration = configuration();
            ConfigurationService.Rule rule = configuration.ruleForPath(clientID, found.path);
            String base = configuration.suggestLibraryName(found.path);
            List<String> names = new ArrayList<String>();
            if (rule != null && rule.isImported())
            {
                //imported: its kept copy, not a library file
                labels.add("its imported copy (kept on the server)");
                sources.add(new String[] { "imported", rule.imported });
            }
            else if (rule != null && rule.file.isEmpty() == false)
            {
                names.add(rule.file);
            }
            for (String name : configuration.listLibrary())
            {
                if ((name.equals(base) || name.startsWith(base + "@")) && names.contains(name) == false)
                {
                    names.add(name);
                }
            }
            for (String name : names)
            {
                labels.add("the library's " + name + (rule != null && name.equals(rule.file) ? " (its copy rule)" : ""));
                sources.add(new String[] { "library", name });
            }
            com.delcyon.capo.server.ReleaseService releases = ((CapoServer) CapoApplication.getApplication()).getReleaseService();
            for (String client : releases.listVisibleClients())
            {
                if (client.equals(clientID) == false)
                {
                    String hostname = releases.getHostname(client);
                    labels.add(nameOf(client) + "'s, now");
                    sources.add(new String[] { "client", client });
                }
            }
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "listing what to compare " + found.path + " with", exception);
        }
        labels.add("nothing - just show it");
        sources.add(new String[] { "none", "" });
        WContainerWidget bar = new WContainerWidget();
        bar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin: 6px 0;");
        bar.addWidget(new WText("Compare with", TextFormat.Plain));
        WComboBox with = new WComboBox();
        with.setAttributeValue("style", "width: auto; max-width: 60%; display: inline-block;");
        for (String label : labels)
        {
            with.addItem(label);
        }
        //a changed file starts beside its package's copy, else the library's, else just shown
        int first = labels.size() - 1;
        boolean contentsDiffer = found.kind == Kind.differs && found.why.contains("contents");
        for (int index = 0; index < sources.size(); index++)
        {
            if ((sources.get(index)[0].equals("package") && contentsDiffer) || ((sources.get(index)[0].equals("library") || sources.get(index)[0].equals("imported")) && first == labels.size() - 1 && contentsDiffer == false))
            {
                first = index;
                break;
            }
        }
        with.setCurrentIndex(first);
        bar.addWidget(with);
        WPushButton read = new WPushButton("Read again");
        read.setToolTip("Read both sides again");
        bar.addWidget(read);
        detail.addWidget(bar);
        WContainerWidget contents = new WContainerWidget();
        detail.addWidget(contents);
        Runnable compare = () -> {
            String client = clientID;
            String[] source = sources.get(Math.max(0, with.getCurrentIndex()));
            String label = labels.get(Math.max(0, with.getCurrentIndex()));
            String doing = switch (source[0])
            {
                case "package" -> "Reading it, and fetching " + source[1] + " for its own copy";
                case "library" -> "Reading it, and the library's " + source[1];
                case "imported" -> "Reading it, and its imported copy";
                case "client" -> "Reading it here and on " + source[1];
                default -> "Reading it";
            };
            busy.run(read, doing, () -> {
                CapoServer server = (CapoServer) CapoApplication.getApplication();
                com.delcyon.capo.server.OnDemandService onDemand = server.getOnDemandService();
                byte[] content = onDemand.read(client, found.path, 1024 * 1024, 60000);
                byte[] other = null;
                String problem = null;
                if (onDemand.isText(content))
                {
                    try
                    {
                        other = switch (source[0])
                        {
                            case "package" -> server.getIntegrityService().packageOriginal(client, source[1], found.path, 1024 * 1024);
                            case "library" -> configuration().getLibraryFile(source[1]);
                            case "imported" -> configuration().readBytes(source[1]);
                            case "client" -> onDemand.read(source[1], found.path, 1024 * 1024, 60000);
                            default -> null;
                        };
                        if (other == null && source[0].equals("library"))
                        {
                            problem = "the library has no " + source[1] + " now";
                        }
                        else if (other == null && source[0].equals("imported"))
                        {
                            problem = "its imported copy isn't there now";
                        }
                    }
                    catch (Exception exception)
                    {
                        problem = exception.getMessage() == null ? exception.toString() : exception.getMessage();
                    }
                }
                return new Object[] { content, onDemand.isText(content), other, problem };
            }, (Object[] done) -> {
                contents.clear();
                byte[] content = (byte[]) done[0];
                byte[] other = (byte[]) done[2];
                if ((Boolean) done[1] == false)
                {
                    contents.addWidget(html("<div style='color: " + MUTED + ";'>" + escape("Not text: " + String.format("%,d", content.length) + " bytes.") + "</div>"));
                    return;
                }
                if (done[3] != null)
                {
                    contents.addWidget(html("<div style='color: " + FAIL + ";'>" + escape("Couldn't get " + label + ": " + done[3]) + "</div>"));
                }
                WText whole = new WText(new String(content, java.nio.charset.StandardCharsets.UTF_8) + (content.length >= 1024 * 1024 ? "\n... (the first 1 MB)" : ""), TextFormat.Plain);
                whole.setInline(false);
                whole.setAttributeValue("style", "font-family: monospace; font-size: 12px; white-space: pre-wrap; background: #f8f8f8; border: 1px solid #ddd; padding: 6px; max-height: 560px; overflow: auto;");
                if (other == null)
                {
                    contents.addWidget(whole);
                    return;
                }
                String otherText = new String(other, java.nio.charset.StandardCharsets.UTF_8);
                String nowText = new String(content, java.nio.charset.StandardCharsets.UTF_8);
                if (otherText.equals(nowText))
                {
                    contents.addWidget(html("<div style='color: " + PASS + "; font-weight: 600;'>" + escape("\u2713 The same as " + label + ".") + "</div>"));
                }
                else
                {
                    //the changed lines, with a little around them; the whole files side by side, or the file now, on asking
                    contents.addWidget(html(changedLines(otherText, nowText, label, "on " + nameOf(client) + " now")));
                }
                WContainerWidget more = new WContainerWidget();
                more.setMargin(6, Side.Top);
                WContainerWidget extra = new WContainerWidget();
                WText sideBySide = new WText("side by side, whole files", TextFormat.Plain);
                WText showWhole = new WText("the file as it is now", TextFormat.Plain);
                for (WText link : List.of(sideBySide, showWhole))
                {
                    link.setAttributeValue("style", "cursor: pointer; color: #337ab7; text-decoration: underline; margin-right: 14px;");
                    more.addWidget(link);
                }
                sideBySide.clicked().addListener(this, () -> {
                    extra.clear();
                    try
                    {
                        com.delcyon.capo.util.diff.Diff diff = new com.delcyon.capo.util.diff.Diff(new java.io.ByteArrayInputStream(other), new java.io.ByteArrayInputStream(content), com.delcyon.capo.util.diff.InputStreamTokenizer.TokenList.NEW_LINE);
                        WDiffWidget diffWidget = new WDiffWidget();
                        diffWidget.setHeaders(label, "on " + nameOf(client) + " now");
                        diffWidget.setDiff(diff.getDifferences(), WDiffWidget.DiffFormat.CAPO);
                        extra.addWidget(diffWidget);
                    }
                    catch (Exception exception)
                    {
                        extra.addWidget(html("<div style='color: " + FAIL + ";'>" + escape("Couldn't compare them: " + exception.getMessage()) + "</div>"));
                    }
                });
                showWhole.clicked().addListener(this, () -> {
                    extra.clear();
                    extra.addWidget(whole);
                });
                contents.addWidget(more);
                contents.addWidget(extra);
            }, exception -> {
                contents.clear();
                contents.addWidget(html("<div style='color: " + FAIL + ";'>" + escape("Couldn't read it: " + exception.getMessage()) + "</div>"));
            });
        };
        //the address can say what it's compared with
        String askedWith = requested("Compare", "with");
        if (askedWith != null && labels.contains(askedWith))
        {
            with.setCurrentIndex(labels.indexOf(askedWith));
        }
        Runnable locateWith = () -> {
            shownWith = labels.get(Math.max(0, with.getCurrentIndex()));
            located("with", shownWith);
        };
        with.changed().addListener(this, () -> {
            locateWith.run();
            compare.run();
        });
        read.clicked().addListener(this, compare::run);
        locateWith.run();
        compare.run();
    }

    private void updateTicked()
    {
        shownText.setText(String.format("%,d", shown.size()) + " listed" + (shown.size() > SHOWN ? ", the first " + SHOWN + " shown - narrow them with the filters" : "") + (ticked.isEmpty() ? "" : "; " + ticked.size() + " ticked"));
        addToLibrary.setText("Add the " + ticked.size() + " ticked to the library");
        addToLibrary.setDisabled(ticked.isEmpty());
    }

    /**
     * The ticked files into the library, each read from the client as it is now: named as Add to library names them
     * (etc/myapp.conf, or etc/myapp.conf@el10 for a tag's); one whose library name is taken is left as it is. Asked,
     * a copy rule each for whom it's for, with the owner, group and mode it has now.
     */
    private void add()
    {
        List<Found> toAdd = latest.found.stream().filter(found -> ticked.contains(found.path)).toList();
        boolean rules = makeRules.isChecked();
        String plus = rules ? forWhom.getAudience("+") : "";
        String minus = rules ? forWhom.getAudience("-") : "";
        if (rules)
        {
            try
            {
                forWhom.applyTo(new ConfigurationService.Rule());
            }
            catch (IllegalArgumentException noTag)
            {
                say(noTag.getMessage());
                return;
            }
        }
        String client = clientID;
        busy.run(addToLibrary, "Adding " + toAdd.size(), () -> {
            ConfigurationService configuration = configuration();
            Set<String> ruleNames = new java.util.HashSet<String>();
            configuration.getRules().forEach(rule -> ruleNames.add(rule.name));
            List<String> added = new ArrayList<String>();
            List<String> skipped = new ArrayList<String>();
            for (Found found : toAdd)
            {
                String name = configuration.suggestLibraryName(found.path, plus);
                try
                {
                    if (configuration.getLibraryFile(name) != null)
                    {
                        skipped.add(found.path + " - the library has " + name + " already");
                        continue;
                    }
                    configuration.importToLibrary(client, found.path, name);
                    String made = "";
                    if (rules)
                    {
                        ConfigurationService.Rule rule = new ConfigurationService.Rule();
                        rule.name = ruleName(configuration, found.path, minus, ruleNames);
                        rule.file = name;
                        rule.path = found.path;
                        rule.owner = found.owner;
                        rule.group = found.group;
                        rule.mode = found.mode;
                        forWhom.applyTo(rule);
                        configuration.saveRule(rule);
                        ruleNames.add(rule.name);
                        made = ", rule " + rule.name;
                    }
                    added.add(found.path + " as " + name + made);
                }
                catch (Exception exception)
                {
                    skipped.add(found.path + " - " + exception.getMessage());
                }
            }
            CapoApplication.logger.log(Level.INFO, "Files vs packages: took " + added.size() + " of " + client + "'s files into the library" + (rules ? " with copy rules for " + plus : "") + (skipped.isEmpty() ? "" : "; " + skipped.size() + " not"));
            return new List[] { added, skipped };
        }, (List<String>[] done) -> {
            List<String> added = done[0];
            List<String> skipped = done[1];
            added.forEach(line -> ticked.remove(line.substring(0, line.indexOf(" as "))));
            String text = (added.isEmpty() ? "Nothing added." : "Added " + added.size() + " to the library" + (rules ? ", each with a copy rule - see the Configuration tab" : "") + ":\n  " + String.join("\n  ", added))
                    + (skipped.isEmpty() ? "" : "\nNot added (" + skipped.size() + "):\n  " + String.join("\n  ", skipped));
            result.setText(text);
            result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap; color: " + (skipped.isEmpty() ? PASS : WARN) + ";");
            showTable();
        }, exception -> say("Couldn't add them: " + exception.getMessage()));
    }

    /** a copy rule's name for a path not taken yet: sshd_config-el10, then ssh_sshd_config-el10, then ...-2 */
    private String ruleName(ConfigurationService configuration, String path, String audience, Set<String> taken)
    {
        String name = configuration.suggestRuleName(path, audience);
        if (taken.contains(name))
        {
            String parent = path.substring(0, path.lastIndexOf('/'));
            parent = parent.substring(parent.lastIndexOf('/') + 1);
            name = configuration.suggestRuleName("/" + parent + "_" + path.substring(path.lastIndexOf('/') + 1), audience);
        }
        String base = name;
        for (int number = 2; taken.contains(name); number++)
        {
            name = base + "-" + number;
        }
        return name;
    }

    private void say(String text)
    {
        result.setText(text);
        result.setAttributeValue("style", "margin-top: 6px; font-weight: bold; white-space: pre-wrap; color: " + WARN + ";");
    }

    private WText html(String html)
    {
        WText text = new WText(html, TextFormat.UnsafeXHTML);
        return text;
    }

    /** a word between filters, kept apart from them (a shown-again bar loses its flex gap) */
    private WText spaced(String word)
    {
        WText text = new WText(word, TextFormat.Plain);
        text.setAttributeValue("style", "margin: 0 6px 0 10px;");
        return text;
    }

    private String muted(String text)
    {
        return "<span style='color: " + MUTED + ";'>" + escape(text) + "</span>";
    }

    private String escape(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }
}
