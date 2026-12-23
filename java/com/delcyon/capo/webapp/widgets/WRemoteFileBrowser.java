package com.delcyon.capo.webapp.widgets;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.controller.elements.ListElement;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * Browses a client's own file system, live, through OnDemandService: type a path or click through directories, open
 * a file to see it, and import a text file into the client's resources in the repository (versioned). The list says
 * which files are managed (imported, or put there by a copy rule); ticked files are imported, or added to the library
 * (with a copy rule each if asked), together. Everything goes through the client, so its policy decides what can be
 * seen - a never-read file shows as refused.
 */
public class WRemoteFileBrowser extends WContainerWidget implements ClientNames, NavLinks, Located
{
    /** how long the page waits for a client to answer (ms) */
    private static final long TIMEOUT = 20000;
    /** the most of a file shown in the preview (bytes) */
    private static final long PREVIEW_BYTES = 1024 * 1024;

    private String clientID;
    private ResourceDescriptor clientNode;
    private String currentPath = "/";
    /** the directory listed or the file shown: the address's item */
    private String shownPath = "/";
    private boolean loaded = false;
    private final WLineEdit pathEdit = new WLineEdit();
    private final WText statusText = new WText();
    /** where the Package column comes from, and a way to look at this directory when it wasn't */
    private final eu.webtoolkit.jwt.WContainerWidget packageNote = new eu.webtoolkit.jwt.WContainerWidget();
    /** waits for a look at files vs packages to finish, then lists again */
    private eu.webtoolkit.jwt.WTimer lookTimer;
    private final WTable table = new WTable();
    private final WContainerWidget previewContainer = new WContainerWidget();
    /** how the client's integrity policy treats the path being looked at, and what to do about it */
    private final WContainerWidget integrityBar = new WContainerWidget();
    /** opens a path in the client's Integrity tab (set by the editor holding both) */
    private java.util.function.Consumer<String> openInIntegrity;
    /** compares a path with another side (set by the editor holding both) */
    private java.util.function.Consumer<String> compareWith;
    //several files at once: ticked in the list, then imported for this client or added to the library
    private final java.util.Set<String> ticked = new java.util.LinkedHashSet<String>();
    private final WContainerWidget bulkBar = new WContainerWidget();
    private final WPushButton importChecked = new WPushButton("Import checked (0)");
    private final WPushButton addChecked = new WPushButton("Add checked to library (0)");
    private final eu.webtoolkit.jwt.WCheckBox makeRules = new eu.webtoolkit.jwt.WCheckBox("and make copy rules");
    private final WContainerWidget forWhomBox = new WContainerWidget();
    private WAudienceChooser forWhom;
    private final WText bulkResult = new WText("", TextFormat.Plain);
    private final BusyButtons busy = new BusyButtons(text -> bulkResult.setText(text));
    /** why a ticked file wasn't imported or added, shown on its row until the next try */
    private final java.util.Map<String, String> notDone = new java.util.HashMap<String, String>();
    /** the way back to the directory, at the top while a file's open */
    private final WContainerWidget backBar = new WContainerWidget();
    /** the list's own scrolling box; hidden while a file's open */
    private final WContainerWidget tableBox = new WContainerWidget();
    /**
     * the browser's back and forward while a file's open: opening one adds a step to the browser's history (with the
     * page's own state, so the rest of the page doesn't move); going back from it lists its directory again, forward
     * opens it again. Its argument is the file to open, or "" for its directory.
     */
    private final eu.webtoolkit.jwt.JSignal1<String> historyStep = new eu.webtoolkit.jwt.JSignal1<String>(this, "capoFilesHistory") {};

    public WRemoteFileBrowser()
    {
        WContainerWidget pathBar = new WContainerWidget();
        pathBar.setMargin(5);
        pathEdit.setWidth(new eu.webtoolkit.jwt.WLength(500));
        pathEdit.enterPressed().addListener(this, () -> browse(pathEdit.getText().trim()));
        WPushButton goButton = new WPushButton("Go");
        goButton.clicked().addListener(this, () -> browse(pathEdit.getText().trim()));
        //up a directory: somewhere to go, so a link
        WText up = navLink("\u2191 Up", "List the directory this one is in", () -> browse(parentOf(currentPath)));
        up.setAttributeValue("style", "margin-left: 10px;");
        pathBar.addWidget(pathEdit);
        pathBar.addWidget(goButton);
        pathBar.addWidget(up);
        addWidget(pathBar);
        backBar.setAttributeValue("style", "margin: 0 5px 4px 5px; font-size: 13px;");
        backBar.setHidden(true);
        addWidget(backBar);
        statusText.setMargin(5);
        addWidget(statusText);
        packageNote.setAttributeValue("style", "color: #6c757d; font-size: 12px; margin: 2px 0;");
        addWidget(packageNote);
        integrityBar.setAttributeValue("style", "margin: 0 5px 8px 5px; padding: 6px 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
        integrityBar.setHidden(true);
        addWidget(integrityBar);
        //what acts on the ticked files, right above the list
        bulkBar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin: 0 5px 6px 5px;");
        importChecked.addStyleClass("btn-primary");
        importChecked.setToolTip("Keep each ticked file on the server for " + "this client alone, managed from its Configuration tab (a new version if it's been imported before)");
        importChecked.clicked().addListener(this, this::importTicked);
        addChecked.setToolTip("Keep each ticked file once in the configuration library (one already there by that name isn't replaced), with a copy rule each if asked");
        addChecked.clicked().addListener(this, this::addTicked);
        makeRules.setToolTip("A copy rule for each, putting it back at its path - on this client, the clients with a tag, or every client - with the owner, group and mode it has now");
        makeRules.checked().addListener(this, () -> forWhomBox.setHidden(false));
        makeRules.unChecked().addListener(this, () -> forWhomBox.setHidden(true));
        forWhomBox.setHidden(true);
        bulkBar.addWidget(importChecked);
        bulkBar.addWidget(addChecked);
        bulkBar.addWidget(makeRules);
        bulkBar.addWidget(forWhomBox);
        bulkBar.setHidden(true);
        addWidget(bulkBar);
        bulkResult.setInline(false);
        bulkResult.setAttributeValue("style", "margin: 0 5px 6px 5px; font-weight: bold;");
        addWidget(bulkResult);
        table.addStyleClass("table table-condensed");
        table.setHeaderCount(1);
        //the list scrolls in its own box, its header kept in view - not the whole page
        tableBox.setAttributeValue("style", "max-height: max(320px, calc(100vh - 380px)); overflow: auto; border: 1px solid #dfe5eb; margin: 0 5px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
        historyStep.addListener(this, (String file) -> {
            if (file.isEmpty())
            {
                browse(currentPath);
            }
            else
            {
                browse(file);
            }
        });
        doJavaScript("if (!window.capoFilesHistory) { window.capoFilesHistory = true; window.addEventListener('popstate', function(event) {"
                + " var file = event.state && event.state.capoFile;"
                + " if (file) { window.capoFileShown = file; " + historyStep.createCall("file") + "; }"
                + " else if (window.capoFileShown) { window.capoFileShown = false; " + historyStep.createCall("''") + "; } }); }");
        previewContainer.setMargin(5);
        addWidget(previewContainer);
    }

    /** which client this browses; its node in the repository is where imports go */
    public void setClient(String clientID, ResourceDescriptor clientNode)
    {
        if (clientID.equals(this.clientID) == false)
        {
            currentPath = "/";
            loaded = false;
            table.clear();
            previewContainer.clear();
            ticked.clear();
            bulkResult.setText("");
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
        }
        this.clientID = clientID;
        this.clientNode = clientNode;
    }

    @Override
    public void reportLocation()
    {
        if (loaded)
        {
            located("item", shownPath);
        }
    }

    /** what Compare with... does with a path */
    public void setCompareWith(java.util.function.Consumer<String> compareWith)
    {
        this.compareWith = compareWith;
    }

    /** what Open in Integrity does with a path */
    public void setOpenInIntegrity(java.util.function.Consumer<String> openInIntegrity)
    {
        this.openInIntegrity = openInIntegrity;
    }

    /** lists the current directory the first time the browser is shown for a client */
    public void loadIfNeeded()
    {
        if (loaded == false && clientID != null)
        {
            //the address can ask for a directory or file (?tab=Files&item=/etc/x)
            String asked = requested("Files", "item");
            browse(asked != null && asked.startsWith("/") ? asked : currentPath);
        }
    }

    private OnDemandService onDemandService()
    {
        return ((CapoServer) CapoApplication.getApplication()).getOnDemandService();
    }

    private void browse(String path)
    {
        if (path == null || path.isEmpty())
        {
            path = "/";
        }
        pathEdit.setText(path);
        table.clear();
        previewContainer.clear();
        packageNote.clear();
        bulkBar.setHidden(true);
        backBar.clear();
        backBar.setHidden(true);
        tableBox.setHidden(true);
        if (onDemandService().isStandingBy(clientID) == false)
        {
            statusText.setText(nameOf(clientID) + " isn't connected right now; asking anyway - it answers when it next checks in.");
        }
        try
        {
            Element listing = onDemandService().list(clientID, path, TIMEOUT);
            loaded = true;
            if (listing.hasAttribute(ListElement.Attributes.refused.toString()))
            {
                statusText.setText(path + ": refused - " + listing.getAttribute(ListElement.Attributes.refused.toString()));
                return;
            }
            if ("false".equals(listing.getAttribute(ListElement.Attributes.exists.toString())))
            {
                statusText.setText(path + " doesn't exist on " + nameOf(clientID));
                return;
            }
            if ("directory".equals(listing.getAttribute(ListElement.Attributes.type.toString())) == false)
            {
                currentPath = parentOf(path);
                statusText.setText("");
                preview(path);
                return;
            }
            if (path.equals(currentPath) == false)
            {
                //another directory: what was ticked was in the last one
                ticked.clear();
                notDone.clear();
            }
            currentPath = path;
            shownPath = path;
            located("item", path);
            tableBox.setHidden(false);
            //back from a file (this page's button, or anywhere else): its step in the browser's history goes too
            doJavaScript("if (window.capoFileShown) { window.capoFileShown = false; history.back(); }");
            showIntegrity(path, true);
            NodeList entries = listing.getElementsByTagName(ListElement.ENTRY);
            statusText.setText(nameOf(clientID) + ": " + path + " - " + entries.getLength() + " entries" + ("true".equals(listing.getAttribute(ListElement.Attributes.truncated.toString())) ? " (only the first " + ListElement.MAXIMUM_ENTRIES + ")" : ""));
            String[] headers = {"", "Name", "Type", "Size", "Modified", "Readable", "Managed", "Package", "Configuration", "Integrity", "Compliance"};
            for (int column = 1; column < headers.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(headers[column]));
            }
            //which of them the server manages here: imported for this client, or put there by a copy rule
            java.util.Map<String, com.delcyon.capo.configuration.ConfigurationService.Rule> managedHere = new java.util.HashMap<String, com.delcyon.capo.configuration.ConfigurationService.Rule>();
            try
            {
                for (com.delcyon.capo.configuration.ConfigurationService.Rule rule : configuration().rulesFor(clientID))
                {
                    managedHere.putIfAbsent(rule.path, rule);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't read the rules for " + clientID, exception);
            }
            //each file beside its package, from the last look at its files with their packages
            PackageLook look = packageLook(path);
            //and its configuration, integrity and compliance, as last checked
            FileStatuses statuses = new FileStatuses();
            //tick every file listed
            List<String> files = new java.util.ArrayList<String>();
            List<eu.webtoolkit.jwt.WCheckBox> boxes = new java.util.ArrayList<eu.webtoolkit.jwt.WCheckBox>();
            eu.webtoolkit.jwt.WCheckBox every = new eu.webtoolkit.jwt.WCheckBox();
            every.setToolTip("Tick every file listed");
            table.getElementAt(0, 0).addWidget(every);
            for (int index = 0; index < entries.getLength(); index++)
            {
                Element entry = (Element) entries.item(index);
                int row = index + 1;
                String name = entry.getAttribute(ListElement.Attributes.name.toString());
                String type = entry.getAttribute(ListElement.Attributes.type.toString());
                String childPath = path.endsWith("/") ? path + name : path + "/" + name;
                if ("file".equals(type) && entry.hasAttribute(ListElement.Attributes.refused.toString()) == false)
                {
                    files.add(childPath);
                    eu.webtoolkit.jwt.WCheckBox check = new eu.webtoolkit.jwt.WCheckBox();
                    check.setChecked(ticked.contains(childPath));
                    eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                        if (check.isChecked())
                        {
                            ticked.add(childPath);
                        }
                        else
                        {
                            ticked.remove(childPath);
                        }
                        updateTicked();
                    };
                    check.checked().addListener(this, toggled);
                    check.unChecked().addListener(this, toggled);
                    boxes.add(check);
                    table.getElementAt(row, 0).addWidget(check);
                }
                com.delcyon.capo.configuration.ConfigurationService.Rule rule = managedHere.get(childPath);
                if (rule != null)
                {
                    table.getElementAt(row, 6).addWidget(managedLink(rule));
                }
                if (notDone.containsKey(childPath))
                {
                    WText why = new WText((rule != null ? " - " : "") + notDone.get(childPath), TextFormat.Plain);
                    why.setAttributeValue("style", "color: #a94442;");
                    table.getElementAt(row, 6).addWidget(why);
                }
                if ("file".equals(type) || "link".equals(type))
                {
                    table.getElementAt(row, 7).addWidget(look.cell(childPath));
                }
                if ("directory".equals(type) == false)
                {
                    table.getElementAt(row, 8).addWidget(statuses.configuration(rule));
                    table.getElementAt(row, 9).addWidget(statuses.integrity(childPath));
                    table.getElementAt(row, 10).addWidget(statuses.compliance(childPath));
                }
                WText nameText = new WText(name + ("directory".equals(type) ? "/" : ""), TextFormat.Plain);
                if ("directory".equals(type) || "file".equals(type))
                {
                    nameText.setAttributeValue("style", "cursor: pointer; color: #0b62a4;");
                    nameText.clicked().addListener(this, () -> browse(childPath));
                }
                table.getElementAt(row, 1).addWidget(nameText);
                table.getElementAt(row, 2).addWidget(new WText(type, TextFormat.Plain));
                table.getElementAt(row, 3).addWidget(new WText("directory".equals(type) ? "" : entry.getAttribute(ListElement.Attributes.size.toString()), TextFormat.Plain));
                table.getElementAt(row, 4).addWidget(new WText(when(entry.getAttribute(ListElement.Attributes.lastModified.toString())), TextFormat.Plain));
                String readable = entry.hasAttribute(ListElement.Attributes.refused.toString()) ? "never read" : entry.getAttribute(ListElement.Attributes.readable.toString());
                table.getElementAt(row, 5).addWidget(new WText(readable, TextFormat.Plain));
            }
            every.setChecked(files.isEmpty() == false && ticked.containsAll(files));
            eu.webtoolkit.jwt.Signal.Listener everyToggled = () -> {
                if (every.isChecked())
                {
                    ticked.addAll(files);
                }
                else
                {
                    ticked.removeAll(files);
                }
                boxes.forEach(box -> box.setChecked(every.isChecked()));
                updateTicked();
            };
            every.checked().addListener(this, everyToggled);
            every.unChecked().addListener(this, everyToggled);
            bulkBar.setHidden(files.isEmpty());
            updateTicked();
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't list " + path + " on " + clientID, exception);
            statusText.setText("Couldn't list " + path + " on " + nameOf(clientID) + ": " + exception.getMessage());
        }
    }

    /** the last look at the client's files with their packages, as far as it goes for one directory */
    private class PackageLook
    {
        final java.util.Map<String, com.delcyon.capo.integrity.PackageFiles.Found> found = new java.util.HashMap<String, com.delcyon.capo.integrity.PackageFiles.Found>();
        List<java.util.regex.Pattern> under = List.of();
        boolean looked;

        /** "as installed", "changed from aide-0.14-7.el6", "from no package", "can't tell"; "" where it wasn't looked at */
        WText cell(String path)
        {
            com.delcyon.capo.integrity.PackageFiles.Found one = found.get(path);
            WText text;
            if (one != null)
            {
                String first = one.packages.isEmpty() ? "" : one.packages.split(",")[0];
                switch (one.kind)
                {
                    case differs:
                        text = new WText("\u2260 changed from " + first.replaceAll("-[^-]+-[^-]+\\.[^.]+$", "") + (one.config ? " (config)" : ""), TextFormat.Plain);
                        text.setAttributeValue("style", "color: " + (one.config ? "#8a6d3b" : "#a94442") + "; font-weight: 600;");
                        text.setToolTip(one.packages + ": " + one.why + (one.config ? " - its package calls it a config file, expected to be edited" : "") + "\nCompare > Files with its packages shows the difference");
                        break;
                    case unpackaged:
                        text = new WText("from no package", TextFormat.Plain);
                        text.setAttributeValue("style", "color: #6c757d;");
                        text.setToolTip("No installed package has this file: it was made here");
                        break;
                    default:
                        text = new WText("can't tell", TextFormat.Plain);
                        text.setAttributeValue("style", "color: #6c757d;");
                        text.setToolTip(one.why + (first.isEmpty() ? "" : " (" + one.packages + ")"));
                        break;
                }
                return text;
            }
            if (looked && under.stream().anyMatch(pattern -> pattern.matcher(path).matches()))
            {
                text = new WText("\u2713 as installed", TextFormat.Plain);
                text.setAttributeValue("style", "color: #3c763d;");
                text.setToolTip("Just as its package installed it (as of the last look)");
                return text;
            }
            return new WText("", TextFormat.Plain);
        }
    }

    /** a file's configuration state, its integrity changes waiting, and the compliance checks that look at it - as last checked */
    private class FileStatuses
    {
        Map<String, String> configuration = Map.of();
        final Map<String, List<Element>> changes = new java.util.HashMap<String, List<Element>>();
        boolean tracked;
        /** path -> the checks that look at it: test title, and pass, fail or error */
        final Map<String, List<String[]>> checks = new java.util.HashMap<String, List<String[]>>();
        boolean checked;

        FileStatuses()
        {
            CapoServer server = (CapoServer) CapoApplication.getApplication();
            try
            {
                configuration = server.getClientStatusService().getFileStates(clientID);
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s configuration states", exception);
            }
            try
            {
                tracked = server.getIntegrityService().isTracked(clientID);
                for (Element change : server.getIntegrityService().getPendingChanges(clientID))
                {
                    changes.computeIfAbsent(change.getAttribute("path"), path -> new java.util.ArrayList<Element>()).add(change);
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s integrity changes", exception);
            }
            try
            {
                com.delcyon.capo.conformance.ConformanceService.Results results = server.getConformanceService().getResults(clientID);
                if (results != null)
                {
                    checked = true;
                    for (com.delcyon.capo.conformance.ConformanceService.PolicyResult policy : results.policies)
                    {
                        for (com.delcyon.capo.conformance.ConformanceService.TestResult test : policy.tests)
                        {
                            gather(test, test.checks);
                        }
                    }
                }
            }
            catch (Exception exception)
            {
                CapoApplication.logger.log(Level.FINE, "Couldn't read " + clientID + "'s policy tests", exception);
            }
        }

        private void gather(com.delcyon.capo.conformance.ConformanceService.TestResult test, List<com.delcyon.capo.conformance.ConformanceService.CheckResult> found)
        {
            for (com.delcyon.capo.conformance.ConformanceService.CheckResult check : found)
            {
                if ("file".equals(check.kind) && check.target.isEmpty() == false)
                {
                    List<String[]> here = checks.computeIfAbsent(check.target, path -> new java.util.ArrayList<String[]>());
                    if (here.stream().noneMatch(one -> one[0].equals(test.title) && one[1].equals(check.result)))
                    {
                        here.add(new String[] { test.title.isEmpty() ? test.name : test.title, check.result, check.what + (check.message.isEmpty() ? "" : ": " + check.message) });
                    }
                }
                gather(test, check.parts);
            }
        }

        WText configuration(com.delcyon.capo.configuration.ConfigurationService.Rule rule)
        {
            if (rule == null)
            {
                return new WText("", TextFormat.Plain);
            }
            String state = configuration.get(rule.name);
            if (state == null)
            {
                return styled("not checked", "#6c757d", "Managed, but not checked yet: the Configuration tab checks it");
            }
            String[] parts = state.split("\\|", 2);
            String flag = parts.length > 1 ? parts[1] : "";
            com.delcyon.capo.configuration.ConfigurationService.Status.State known;
            try
            {
                known = com.delcyon.capo.configuration.ConfigurationService.Status.State.valueOf(parts[0]);
            }
            catch (IllegalArgumentException other)
            {
                known = com.delcyon.capo.configuration.ConfigurationService.Status.State.unknown;
            }
            if (flag.equals("held"))
            {
                return styled("held here", "#8a6d3b", known.label + " - held: left alone here, as a local override");
            }
            if (known == com.delcyon.capo.configuration.ConfigurationService.Status.State.same)
            {
                return styled("\u2713 in place", "#3c763d", "Just as the library has it (filled in for this client), as last checked");
            }
            String side = "";
            try
            {
                side = flag.isEmpty() ? "" : com.delcyon.capo.configuration.ConfigurationService.Side.valueOf(flag).words;
            }
            catch (IllegalArgumentException other)
            {
                side = flag;
            }
            return styled("\u2260 " + known.label.toLowerCase() + (side.isEmpty() ? "" : ", " + side), known == com.delcyon.capo.configuration.ConfigurationService.Status.State.unknown ? "#6c757d" : "#a94442", "As last checked; the Configuration tab shows the difference and pushes or pulls it");
        }

        WText integrity(String path)
        {
            List<Element> here = changes.get(path);
            if (here == null)
            {
                return tracked ? styled("", "#6c757d", "") : new WText("", TextFormat.Plain);
            }
            List<String> kinds = new java.util.ArrayList<String>();
            for (Element change : here)
            {
                kinds.add(change.getAttribute("kind") + (change.getAttribute("attributes").isEmpty() ? "" : " (" + change.getAttribute("attributes") + ")"));
            }
            return styled("\u26a0 " + String.join(", ", kinds), "#a94442", "Changed since its integrity baseline, waiting to be approved: the Integrity tab (Open in Integrity, from the file) shows it");
        }

        WText compliance(String path)
        {
            List<String[]> here = checks.get(path);
            if (here == null)
            {
                return new WText("", TextFormat.Plain);
            }
            long failed = here.stream().filter(one -> one[1].equals("fail")).count();
            long errors = here.stream().filter(one -> one[1].equals("error")).count();
            String tip = String.join("\n", here.stream().map(one -> one[1] + ": " + one[0] + " - " + one[2]).toList());
            if (failed > 0)
            {
                return styled("\u2717 fails " + here.stream().filter(one -> one[1].equals("fail")).map(one -> one[0]).distinct().collect(java.util.stream.Collectors.joining(", ")), "#a94442", tip);
            }
            if (errors > 0)
            {
                return styled("? couldn't check", "#8a6d3b", tip);
            }
            return styled("\u2713 passes " + (here.size() == 1 ? here.get(0)[0] : here.size() + " checks"), "#3c763d", tip);
        }

        private WText styled(String text, String color, String tip)
        {
            WText shown = new WText(text, TextFormat.Plain);
            shown.setAttributeValue("style", "color: " + color + ";");
            if (tip.isEmpty() == false)
            {
                shown.setToolTip(tip);
            }
            return shown;
        }
    }

    private com.delcyon.capo.integrity.PackageFiles packageFiles()
    {
        return ((CapoServer) CapoApplication.getApplication()).getIntegrityService().getPackageFiles();
    }

    /** reads the last look and says, under the path, where the Package column comes from */
    private PackageLook packageLook(String directory)
    {
        PackageLook look = new PackageLook();
        packageNote.clear();
        try
        {
            if (packageFiles().getProgress(clientID) != null)
            {
                packageNote.addWidget(new WText("Package: comparing its files with their packages now - this lists again when that's done.", TextFormat.Plain));
                waitForLook();
            }
            com.delcyon.capo.integrity.PackageFiles.Result result = packageFiles().latest(clientID);
            if (result != null && result.problem.isEmpty())
            {
                look.looked = true;
                look.under = packageFiles().underPatterns(result.under);
                result.found.forEach(one -> look.found.put(one.path, one));
            }
            boolean covered = look.looked && (look.under.isEmpty() || look.under.stream().anyMatch(pattern -> pattern.matcher(directory.replaceAll("/+$", "") + "/x").matches()));
            if (packageFiles().getProgress(clientID) == null)
            {
                String said = result == null ? "Package: its files haven't been compared with their packages yet."
                        : result.problem.isEmpty() == false ? "Package: the last comparison with its packages failed (" + result.problem + ")."
                        : "Package: from comparing its files with their packages on " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(result.when)) + " (its integrity scan then), under " + (result.under.isBlank() ? "everything" : result.under) + (covered ? "." : " - not this directory.");
                packageNote.addWidget(new WText(said + " ", TextFormat.Plain));
                if (covered == false || result != null && result.problem.isEmpty() == false)
                {
                    String under = covered || result == null || result.under.isBlank() || result.problem.isEmpty() == false ? directory : result.under + ", " + directory;
                    packageNote.addWidget(navLink("Compare " + (covered ? "" : directory + " ") + "with its packages now", "Compares " + under + " in its last integrity scan with what its packages installed (only reading); this lists again when done", () -> {
                        try
                        {
                            packageFiles().start(clientID, under);
                            browse(currentPath);
                        }
                        catch (Exception exception)
                        {
                            statusText.setText("Couldn't compare with its packages: " + exception.getMessage());
                        }
                    }));
                }
            }
        }
        catch (Exception exception)
        {
            packageNote.addWidget(new WText("Package: couldn't read the last comparison with its packages: " + exception.getMessage(), TextFormat.Plain));
        }
        return look;
    }

    /** lists again once the look running now is done */
    private void waitForLook()
    {
        if (lookTimer != null)
        {
            return;
        }
        lookTimer = new eu.webtoolkit.jwt.WTimer();
        lookTimer.setInterval(java.time.Duration.ofSeconds(3));
        lookTimer.timeout().addListener(this, () -> {
            if (packageFiles().getProgress(clientID) == null)
            {
                lookTimer.stop();
                lookTimer = null;
                browse(currentPath);
            }
        });
        lookTimer.start();
    }

    /** shows a file's content, with Import for a text file */
    private void preview(String path)
    {
        previewContainer.clear();
        pathEdit.setText(path);
        shownPath = path;
        located("item", path);
        showIntegrity(path, false);
        try
        {
            //the way back to its directory: this button, or the browser's back
            String directory = parentOf(path);
            backBar.clear();
            backBar.addWidget(navLink("\u2190 Back to " + directory, "List " + directory + " again (the browser's back button does too)", () -> browse(directory)));
            backBar.setHidden(false);
            String quoted = "'" + path.replace("\\", "\\\\").replace("'", "\\'") + "'";
            doJavaScript("if (window.capoFileShown !== " + quoted + ") { var state = Object.assign({}, history.state || {}, { capoFile: " + quoted + " }); history.pushState(state, document.title, location.href); window.capoFileShown = " + quoted + "; }");
            byte[] content = onDemandService().read(clientID, path, PREVIEW_BYTES, TIMEOUT);
            WText heading = new WText(path + " (" + content.length + " bytes)", TextFormat.Plain);
            heading.setAttributeValue("style", "font-weight: bold;");
            previewContainer.addWidget(heading);
            previewContainer.addWidget(whereItsKept(path));
            if (onDemandService().isText(content))
            {
                WPushButton importButton = new WPushButton("Import");
                importButton.setToolTip("Keep it on the server for " + nameOf(clientID) + " alone and manage it there from now on (its Configuration tab: checked, pushed back, held); Add to library is for a tag or every client");
                importButton.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                WText importResult = new WText();
                importResult.setMargin(10, eu.webtoolkit.jwt.Side.Left);
                importButton.clicked().addListener(this, () -> importFile(path, importResult));
                WPushButton libraryButton = new WPushButton("Add to library\u2026");
                libraryButton.setMargin(6, eu.webtoolkit.jwt.Side.Left);
                libraryButton.setToolTip("Keep it once on the server (the configuration library) and copy it to this or other clients with a copy rule");
                WContainerWidget libraryForm = new WContainerWidget();
                libraryButton.clicked().addListener(this, () -> {
                    libraryForm.clear();
                    libraryForm.addWidget(new WAddToLibraryForm(clientID, path));
                });
                previewContainer.addWidget(importButton);
                previewContainer.addWidget(libraryButton);
                previewContainer.addWidget(importResult);
                previewContainer.addWidget(libraryForm);
                WText text = new WText(new String(content, StandardCharsets.UTF_8), TextFormat.Plain);
                text.setInline(false);
                text.setAttributeValue("style", "white-space: pre; font-family: monospace; overflow: auto; max-height: 500px; border: 1px solid #ddd; padding: 5px; margin-top: 5px;");
                previewContainer.addWidget(text);
            }
            else
            {
                previewContainer.addWidget(new WText(" - not text, so it can't be imported", TextFormat.Plain));
            }
        }
        catch (Exception exception)
        {
            previewContainer.addWidget(new WText("Couldn't read " + path + ": " + exception.getMessage(), TextFormat.Plain));
        }
    }

    // ===================================== integrity =====================================

    /**
     * What the client's effective integrity policy does with a path - watched (by which rule, compared how) or not
     * (and why) - with Watch &amp; baseline (a rule for it, a scan, and what it finds there into the baseline) and Ignore.
     */
    private void showIntegrity(String path, boolean directory)
    {
        integrityBar.clear();
        integrityBar.setHidden(false);
        CapoServer server = (CapoServer) CapoApplication.getApplication();
        try
        {
            com.delcyon.capo.integrity.IntegrityPolicy policy = server.getIntegrityPolicyService().getEffectivePolicy(clientID);
            com.delcyon.capo.integrity.IntegrityPolicy.Decision decision = policy.decide(path, directory);
            WText status = new WText("Integrity: " + (decision.watched ? "watched by " : "not watched - ") + decision.reason.replace("not watched: ", "")
                    + (decision.watched ? ", compared as " + decision.criteria.name + ", severity " + decision.severity + (decision.autoApprove ? ", auto-approved" : "") + (decision.secret ? ", a secret" : "") : ""), TextFormat.Plain);
            status.setInline(false);
            status.setAttributeValue("style", decision.watched ? "color: #3c763d;" : "color: #6c757d;");
            integrityBar.addWidget(status);

            WContainerWidget actions = new WContainerWidget();
            actions.setMargin(4, Side.Top);
            eu.webtoolkit.jwt.WComboBox criteria = new eu.webtoolkit.jwt.WComboBox();
            List<String> criteriaNames = new java.util.ArrayList<String>(policy.getCriteria().keySet());
            for (String name : criteriaNames)
            {
                criteria.addItem(name);
            }
            criteria.setCurrentIndex(Math.max(0, criteriaNames.indexOf(decision.watched ? decision.criteria.name : "Content")));
            criteria.setToolTip("How it's compared: ReadOnly everything, Content no times, Dynamic permissions and owner only, Growing may only grow, Existence just that it's there");
            eu.webtoolkit.jwt.WComboBox target = new eu.webtoolkit.jwt.WComboBox();
            target.addItem("for this client");
            for (String tag : server.getReleaseService().getTags(clientID))
            {
                target.addItem("for every client tagged " + tag);
            }
            WText result = new WText("", TextFormat.Plain);
            result.setInline(false);
            WPushButton watch = new WPushButton("Watch & baseline" + (directory ? " this directory" : " this file"));
            watch.setToolTip("Watch " + path + (directory ? " and everything in it" : "") + " from now on, and take it as it is now as its baseline (a rule for it if the policy doesn't watch it, then a scan)");
            watch.clicked().addListener(this, () -> {
                try
                {
                    com.delcyon.capo.integrity.IntegrityPolicyService.Target forWhom = target.getCurrentIndex() == 0 ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag;
                    String name = target.getCurrentIndex() == 0 ? clientID : target.getCurrentText().toString().substring("for every client tagged ".length());
                    result.setText(server.getIntegrityService().watchAndBaseline(clientID, path, criteria.getCurrentText().toString(), forWhom, name));
                    result.setAttributeValue("style", "color: #3c763d; font-weight: bold;");
                }
                catch (Exception exception)
                {
                    result.setText("Couldn't: " + exception.getMessage());
                    result.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap;");
                }
            });
            WPushButton ignore = new WPushButton("Ignore");
            ignore.setToolTip("A stop point: " + path + (directory ? " and everything in it" : "") + " isn't watched");
            ignore.setMargin(4, Side.Left);
            ignore.setDisabled(decision.watched == false);
            ignore.clicked().addListener(this, () -> {
                try
                {
                    boolean forClient = target.getCurrentIndex() == 0;
                    server.getIntegrityPolicyService().addToModification(forClient ? com.delcyon.capo.integrity.IntegrityPolicyService.Target.client : com.delcyon.capo.integrity.IntegrityPolicyService.Target.tag,
                            forClient ? clientID : target.getCurrentText().toString().substring("for every client tagged ".length()), "stop", java.util.Map.of("path", path));
                    String reconsidered;
                    try
                    {
                        reconsidered = "; " + server.getIntegrityService().reconsider(clientID);
                    }
                    catch (IllegalStateException notTrackedYet)
                    {
                        reconsidered = "";
                    }
                    result.setText("Ignored " + path + reconsidered);
                    result.setAttributeValue("style", "color: #3c763d; font-weight: bold;");
                }
                catch (Exception exception)
                {
                    result.setText("Couldn't: " + exception.getMessage());
                    result.setAttributeValue("style", "color: #a94442; font-weight: bold; white-space: pre-wrap;");
                }
            });
            if (compareWith != null)
            {
                WText compare = navLink("Compare with\u2026", "This " + (directory ? "directory" : "file") + " now beside the same path on another client - its settings and contents side by side; change either side on the Compare tab", () -> compareWith.accept(path));
                compare.setMargin(10, Side.Right);
                actions.addWidget(compare);
            }
            if (openInIntegrity != null)
            {
                WText open = navLink("Open in Integrity", "Its baseline, its last scan, any change waiting, its approvals - on the Integrity tab", () -> openInIntegrity.accept(path));
                open.setMargin(10, Side.Right);
                actions.addWidget(open);
            }
            actions.addWidget(watch);
            actions.addWidget(new WText(" compared as ", TextFormat.Plain));
            actions.addWidget(criteria);
            actions.addWidget(new WText(" ", TextFormat.Plain));
            actions.addWidget(target);
            actions.addWidget(ignore);
            integrityBar.addWidget(actions);
            integrityBar.addWidget(result);
        }
        catch (Exception exception)
        {
            integrityBar.addWidget(new WText("Integrity: couldn't work out the policy - " + exception.getMessage(), TextFormat.Plain));
        }
    }

    private com.delcyon.capo.configuration.ConfigurationService configuration()
    {
        return ((CapoServer) CapoApplication.getApplication()).getConfigurationService();
    }

    /** how the server manages a path here, as a link to where it's kept */
    private WText managedLink(com.delcyon.capo.configuration.ConfigurationService.Rule rule)
    {
        WText link = new WText(rule.isImported() ? "imported" : "rule " + rule.name + " (" + named(rule.appliesTo()) + ")", TextFormat.Plain);
        String keptURI;
        try
        {
            keptURI = rule.isImported() ? rule.imported : configuration().libraryURI(rule.file);
        }
        catch (Exception exception)
        {
            return link;
        }
        link.setAttributeValue("style", "cursor: pointer; color: #3c763d; text-decoration: underline;");
        link.setToolTip((rule.isImported() ? "Managed for this client alone: its imported copy" : "Put here by copy rule " + rule.name + " from the library file " + rule.file) + " - click to open " + keptURI.replaceFirst("^repo:", "") + " in the tree");
        com.delcyon.capo.webapp.servlets.CapoWebApplication application = (com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance();
        link.clicked().addListener(this, () -> application.openInTree(keptURI));
        return link;
    }

    private void updateTicked()
    {
        importChecked.setText("Import checked (" + ticked.size() + ")");
        addChecked.setText("Add checked to library (" + ticked.size() + ")");
        importChecked.setDisabled(ticked.isEmpty());
        addChecked.setDisabled(ticked.isEmpty());
    }

    /** the ticked files, each imported for this client - then the list again, with what's managed now */
    private void importTicked()
    {
        List<String> paths = new java.util.ArrayList<String>(ticked);
        String client = clientID;
        busy.run(importChecked, "Importing " + paths.size(), () -> {
            List<String> done = new java.util.ArrayList<String>();
            java.util.Map<String, String> not = new java.util.LinkedHashMap<String, String>();
            for (String path : paths)
            {
                try
                {
                    configuration().importForClient(client, path);
                    done.add(path);
                }
                catch (Exception exception)
                {
                    not.put(path, why(exception, path));
                }
            }
            CapoApplication.logger.log(Level.INFO, "Files: imported " + done.size() + " of " + client + "'s files" + (not.isEmpty() ? "; " + not.size() + " not" : ""));
            return new Object[] { done, not };
        }, (Object[] result) -> {
            //what happened shows on each row: Managed says imported, or why not
            @SuppressWarnings("unchecked")
            List<String> done = (List<String>) result[0];
            @SuppressWarnings("unchecked")
            java.util.Map<String, String> not = (java.util.Map<String, String>) result[1];
            ticked.removeAll(done);
            done.forEach(notDone::remove);
            not.forEach((path, why) -> notDone.put(path, "not imported: " + why));
            say("Imported " + done.size() + " of " + paths.size() + (not.isEmpty() ? "" : done.isEmpty() ? " - each row says why" : " - the others say why on their rows"), not.isEmpty());
            browse(currentPath);
        }, exception -> say("Couldn't import them: " + exception.getMessage(), false));
    }

    /** the ticked files into the library (a name each, from its path), with a copy rule each if asked */
    private void addTicked()
    {
        List<String> paths = new java.util.ArrayList<String>(ticked);
        boolean rules = makeRules.isChecked();
        String plus = rules ? forWhom.getAudience("+") : "";
        String minus = rules ? forWhom.getAudience("-") : "";
        if (rules)
        {
            try
            {
                forWhom.applyTo(new com.delcyon.capo.configuration.ConfigurationService.Rule());
            }
            catch (IllegalArgumentException noTag)
            {
                say(noTag.getMessage(), false);
                return;
            }
        }
        String client = clientID;
        busy.run(addChecked, "Adding " + paths.size(), () -> {
            com.delcyon.capo.configuration.ConfigurationService configuration = configuration();
            java.util.Set<String> ruleNames = new java.util.HashSet<String>();
            configuration.getRules().forEach(rule -> ruleNames.add(rule.name));
            List<String> done = new java.util.ArrayList<String>();
            java.util.Map<String, String> not = new java.util.LinkedHashMap<String, String>();
            for (String path : paths)
            {
                String name = configuration.suggestLibraryName(path, plus);
                try
                {
                    if (configuration.getLibraryFile(name) != null)
                    {
                        not.put(path, "the library has " + name + " already");
                        continue;
                    }
                    configuration.importToLibrary(client, path, name);
                    if (rules)
                    {
                        com.delcyon.capo.configuration.ConfigurationService.Rule rule = new com.delcyon.capo.configuration.ConfigurationService.Rule();
                        String ruleName = configuration.suggestRuleName(path, minus);
                        for (int number = 2; ruleNames.contains(ruleName); number++)
                        {
                            ruleName = configuration.suggestRuleName(path, minus) + "-" + number;
                        }
                        rule.name = ruleName;
                        rule.file = name;
                        rule.path = path;
                        try
                        {
                            com.delcyon.capo.integrity.ScanEntry now = configuration.live(client, configuration.resolve(client, path));
                            if (now != null && "file".equals(now.type))
                            {
                                rule.owner = now.owner;
                                rule.group = now.group;
                                rule.mode = now.mode;
                            }
                        }
                        catch (Exception exception)
                        {
                            //it keeps whatever owner and mode the file has
                        }
                        forWhom.applyTo(rule);
                        configuration.saveRule(rule);
                        ruleNames.add(rule.name);
                    }
                    done.add(path);
                }
                catch (Exception exception)
                {
                    not.put(path, why(exception, path));
                }
            }
            CapoApplication.logger.log(Level.INFO, "Files: took " + done.size() + " of " + client + "'s files into the library" + (rules ? " with copy rules for " + plus : "") + (not.isEmpty() ? "; " + not.size() + " not" : ""));
            return new Object[] { done, not };
        }, (Object[] result) -> {
            //what happened shows on each row: Managed names the rule, or why not
            @SuppressWarnings("unchecked")
            List<String> done = (List<String>) result[0];
            @SuppressWarnings("unchecked")
            java.util.Map<String, String> not = (java.util.Map<String, String>) result[1];
            ticked.removeAll(done);
            done.forEach(notDone::remove);
            not.forEach((path, why) -> notDone.put(path, "not added: " + why));
            say("Added " + done.size() + " of " + paths.size() + " to the library" + (rules ? " with a copy rule each" : "") + (not.isEmpty() ? "" : done.isEmpty() ? " - each row says why" : " - the others say why on their rows"), not.isEmpty());
            browse(currentPath);
        }, exception -> say("Couldn't add them: " + exception.getMessage(), false));
    }

    /** why a file wasn't taken, in words: some exceptions' message is only the path */
    private String why(Exception exception, String path)
    {
        String message = exception.getMessage();
        //the client sends back only the path when it couldn't open the file
        if (exception instanceof java.nio.file.AccessDeniedException || (message != null && (message.trim().equals(path) || message.toLowerCase().contains("permission denied"))))
        {
            return "the client couldn't read it";
        }
        if (message == null || message.isBlank())
        {
            return exception.getClass().getSimpleName().replaceAll("([a-z])([A-Z])", "$1 $2").replace(" Exception", "").toLowerCase();
        }
        return message;
    }

    private void say(String text, boolean fine)
    {
        bulkResult.setText(text);
        bulkResult.setAttributeValue("style", "margin: 0 5px 6px 5px; font-weight: bold; color: " + (fine ? "#3c763d" : "#8a5d00") + ";");
    }

    private void importFile(String path, WText result)
    {
        try
        {
            ResourceDescriptor stored = ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConfigurationService().importForClient(clientID, path);
            result.setText("Imported to " + stored.getResourceURI().getResourceURIString().replaceFirst("^repo:", "") + " as a new version: managed for " + clientID + " (its Configuration tab)");
            //and the way to it, now it's there
            preview(path);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't import " + path + " from " + clientID, exception);
            result.setText("Couldn't import: " + exception.getMessage());
        }
    }

    /**
     * Where this file is kept on the server, with a button to go to each in the tree: its imported copy (the client's
     * resources/, by its path) and the library file a copy rule puts there. Nothing if it's neither.
     */
    private WContainerWidget whereItsKept(String path)
    {
        WContainerWidget kept = new WContainerWidget();
        kept.setAttributeValue("style", "display: inline-flex; gap: 6px; margin-left: 10px; vertical-align: middle; align-items: center;");
        com.delcyon.capo.webapp.servlets.CapoWebApplication application = (com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance();
        try
        {
            com.delcyon.capo.configuration.ConfigurationService configuration = ((com.delcyon.capo.server.CapoServer) CapoApplication.getApplication()).getConfigurationService();
            com.delcyon.capo.configuration.ConfigurationService.Rule rule = configuration.ruleForPath(clientID, path);
            if (rule == null)
            {
                return kept;
            }
            WText managed = new WText(rule.isImported() ? "Managed for this client (imported)" : "Managed by copy rule " + rule.name + " (" + named(rule.appliesTo()) + ")", TextFormat.Plain);
            managed.setAttributeValue("style", "color: #3c763d; font-weight: normal;");
            kept.addWidget(managed);
            String keptURI = rule.isImported() ? rule.imported : configuration.libraryURI(rule.file);
            kept.addWidget(navLink(rule.isImported() ? "Open the imported copy" : "Open the library file", "In the tree: " + keptURI.replaceFirst("^repo:", ""), () -> application.openInTree(keptURI)));
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.FINE, "Couldn't tell where " + path + " on " + clientID + " is kept", exception);
        }
        return kept;
    }

    private String parentOf(String path)
    {
        if (path == null || path.equals("/") || path.lastIndexOf('/') <= 0)
        {
            return "/";
        }
        return path.substring(0, path.lastIndexOf('/'));
    }

    private String when(String milliseconds)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(Long.parseLong(milliseconds)));
        }
        catch (NumberFormatException numberFormatException)
        {
            return "";
        }
    }
}
