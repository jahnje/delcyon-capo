package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.compare.CompareService;
import com.delcyon.capo.compare.CompareService.Difference;
import com.delcyon.capo.compare.CompareService.Result;
import com.delcyon.capo.compare.CompareService.Source;
import com.delcyon.capo.integrity.IntegrityPolicy;
import com.delcyon.capo.integrity.IntegrityPolicyService;
import com.delcyon.capo.integrity.ScanEntry;
import com.delcyon.capo.resourcemanager.ResourceDescriptor;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.server.OnDemandService;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WTableCell;
import eu.webtoolkit.jwt.WText;

/**
 * Compare: a file or a directory on two sides - each a client, where its files come from (the machine now, its last
 * scan, its baseline, or the copy kept in the repository) and a path. A file shows both sides' settings next to each
 * other and a diff of their contents; a directory lists what's only on one side and what differs, by directory, each
 * one opening the same way. From there either side can be imported (kept and managed in the repository), baselined
 * (integrity) or pushed to the other side (control).
 */
public class WComparePanel extends WContainerWidget implements UserActions, ClientNames, HeadedTables, NavLinks, Located, QuietRefresh
{
    private static final int MAXIMUM_ROWS = 500;
    private static final long TIMEOUT = 30000;
    private static final String MUTED = "color: #6c757d;";
    private static final String PROBLEM = "color: #a94442;";

    private final SideChooser leftChooser = new SideChooser("Left");
    private final SideChooser rightChooser = new SideChooser("Right");
    private final WText message = new WText("", TextFormat.Plain);
    private final WText heading = new WText("", TextFormat.Plain);
    private final WContainerWidget filters = new WContainerWidget();
    private final WLineEdit filterPath = new WLineEdit();
    private final WCheckBox showOnlyLeft = new WCheckBox("only left");
    private final WCheckBox showOnlyRight = new WCheckBox("only right");
    private final WCheckBox showDifferent = new WCheckBox("different");
    private final WContainerWidget byDirectory = new WContainerWidget();
    /** where the left's files came from, for moving what's set up on it to the right: its package manager's say */
    private final WPushButton checkOrigins = new WPushButton("Check the left's files against its packages");
    private final WCheckBox showInstalled = new WCheckBox("just as its package installed them");
    private final WCheckBox showGenerated = new WCheckBox("made by a tool (alternatives, SELinux's compiled policy)");
    private final WContainerWidget byPurpose = new WContainerWidget();
    private final WText lacking = new WText("", TextFormat.Plain);
    private com.delcyon.capo.compare.CompareService.Origins origins;
    private Result originsFor;
    /** a group picked (service x, package x, no package: /dir), or null for all */
    private String groupFilter;
    private final WContainerWidget listColumn = new WContainerWidget();
    private final WTable list = headed();
    private final WContainerWidget detail = new WContainerWidget();
    /** "Reading and comparing /ssh_config…" with a spinning icon: shown by the browser the moment a row's clicked, hidden once its panel's drawn */
    private final WText opening = new WText("", TextFormat.XHTML);
    private Result result;
    private List<Difference> shown = new ArrayList<Difference>();
    private String selected;
    /** the path's panel closed (its close link): the list takes the width, until a path is picked again */
    private boolean detailClosed;
    /** the path's panel maximized: the list's hidden and it has the width, until it's restored or closed */
    private boolean detailMaximized;
    /** the Properties / Content tab last chosen, kept from path to path; null for whichever differs */
    private String detailTab;
    /** the source machine was checked (Check them all now, a scan, its policy tests...): its states are read again - at once when no path's open, else the next time the list's drawn */
    @Override
    public void changed(com.delcyon.capo.server.RepositoryChanges.Changes changes)
    {
        if (result == null || busy.isBusy() || (changes.touchesClient(result.left.clientID) == false && changes.touches("/configuration", "/compliance") == false))
        {
            return;
        }
        statesFor = null;
        if (selected == null || detailClosed)
        {
            showResult();
        }
    }

    /** the source (left) machine's files as last checked (managed, package, configuration, integrity, compliance), for this result */
    private FileStates leftStates;
    private Result statesFor;
    private final BusyButtons busy = new BusyButtons(this::notice);
    private final WPushButton compareButton = new WPushButton("Compare");
    private final WPushButton cancelButton = new WPushButton("Cancel");
    /** how the running comparison's going, one line a side */
    private final WText progressText = new WText("", TextFormat.Plain);
    private com.delcyon.capo.compare.CompareService.Progress running;

    /** one side: client, source, path */
    private class SideChooser extends WContainerWidget
    {
        final WClientCombo client = new WClientCombo();
        final WComboBox source = new WComboBox();
        final WLineEdit path = new WLineEdit();

        SideChooser(String label)
        {
            setAttributeValue("style", "display: flex; align-items: center; gap: 6px; margin: 3px 0;");
            WText name = new WText(label, TextFormat.Plain);
            name.setAttributeValue("style", "font-weight: bold; width: 40px;");
            addWidget(name);
            addWidget(client);
            for (Source each : Source.values())
            {
                source.addItem(each.label);
            }
            addWidget(source);
            path.setPlaceholderText("/etc, or several: /etc, /usr/lib/systemd");
            path.setToolTip("A file or directory - or several, separated by commas (both sides then have the same ones)");
            path.setAttributeValue("style", "flex: 1 1 auto; max-width: 520px;");
            path.enterPressed().addListener(WComparePanel.this, WComparePanel.this::runComparison);
            addWidget(path);
        }

        void setClients(List<String> clients, String chosen)
        {
            client.setClients(clients);
            if (chosen != null)
            {
                client.setClientID(chosen);
            }
        }

        com.delcyon.capo.compare.CompareService.Side side()
        {
            return sides().get(0);
        }

        /** a side for each path given (comma separated) */
        List<com.delcyon.capo.compare.CompareService.Side> sides()
        {
            List<com.delcyon.capo.compare.CompareService.Side> sides = new ArrayList<com.delcyon.capo.compare.CompareService.Side>();
            for (String each : path.getText().split(","))
            {
                if (each.isBlank() == false)
                {
                    sides.add(new com.delcyon.capo.compare.CompareService.Side(client.getClientID(), Source.values()[Math.max(0, source.getCurrentIndex())], each.trim()));
                }
            }
            if (sides.isEmpty())
            {
                throw new IllegalArgumentException("Give a path (or several, separated by commas)");
            }
            return sides;
        }

        void set(String clientID, Source chosenSource, String chosenPath)
        {
            client.setClientID(clientID);
            source.setCurrentIndex(chosenSource.ordinal());
            path.setText(chosenPath);
        }
    }

    /** the three things the tab compares, one shown at a time */
    private final WContainerWidget filesView = new WContainerWidget();
    private final WContainerWidget packagesView = new WContainerWidget();
    private final WContainerWidget packageFilesView = new WContainerWidget();
    private final eu.webtoolkit.jwt.WButtonGroup modeGroup = new eu.webtoolkit.jwt.WButtonGroup();
    private final WPackageCompare packageCompare = new WPackageCompare();
    private final WPackageFiles packageFiles = new WPackageFiles();
    private String clientID;

    /** 0 files and directories, 1 packages with another client's, 2 files with its packages */
    private void showMode(int mode)
    {
        this.mode = mode;
        located("view", MODES[mode]);
        filesView.setHidden(mode != 0);
        packagesView.setHidden(mode != 1);
        packageFilesView.setHidden(mode != 2);
        if (clientID != null && mode == 2)
        {
            packageFiles.setClient(clientID);
            packageFiles.reportLocation();
        }
        if (mode == 0 && selected != null && selected.isEmpty() == false)
        {
            located("item", selected);
        }
    }

    /** what's compared: the address's view */
    private static final String[] MODES = { "Files and directories", "Packages with another client's", "Files with its packages" };
    private int mode;

    @Override
    public void reportLocation()
    {
        showMode(mode);
    }

    public WComparePanel()
    {
        setMargin(10);
        //what's compared: files, packages with another client's, or files with their packages
        WContainerWidget modeBar = new WContainerWidget();
        modeBar.setAttributeValue("style", "display: flex; align-items: center; gap: 16px; margin-bottom: 10px; padding-bottom: 8px; border-bottom: 1px solid #ddd;");
        WText modeLabel = new WText("Compare", TextFormat.Plain);
        modeLabel.setAttributeValue("style", "font-weight: bold;");
        modeBar.addWidget(modeLabel);
        String[] modes = MODES;
        WContainerWidget[] views = { filesView, packagesView, packageFilesView };
        for (int index = 0; index < modes.length; index++)
        {
            eu.webtoolkit.jwt.WRadioButton radio = new eu.webtoolkit.jwt.WRadioButton(modes[index]);
            modeGroup.addButton(radio, index);
            int mode = index;
            radio.checked().addListener(this, () -> showMode(mode));
            modeBar.addWidget(radio);
        }
        modeGroup.setCheckedButton(modeGroup.getButton(0));
        addWidget(modeBar);
        for (WContainerWidget view : views)
        {
            addWidget(view);
        }
        packagesView.addWidget(packageCompare);
        packageFilesView.addWidget(packageFiles);
        showMode(0);
        filesView.addWidget(new WText("Compare a file or a directory on two sides: a client, where its files come from (the machine now, its last scan, its baseline, or the copy kept in the repository) and a path.", TextFormat.Plain));
        WContainerWidget sides = new WContainerWidget();
        sides.setMargin(8, Side.Top);
        sides.addWidget(leftChooser);
        sides.addWidget(rightChooser);
        WContainerWidget buttons = new WContainerWidget();
        buttons.setMargin(4, Side.Top);
        WPushButton compare = compareButton;
        compare.addStyleClass("btn-primary");
        compare.clicked().addListener(this, this::runComparison);
        cancelButton.setMargin(6, Side.Left);
        cancelButton.setHidden(true);
        cancelButton.clicked().addListener(this, this::cancelComparison);
        WPushButton swap = new WPushButton("\u21c4 Swap sides");
        swap.setMargin(6, Side.Left);
        swap.clicked().addListener(this, this::swap);
        buttons.addWidget(compare);
        buttons.addWidget(cancelButton);
        buttons.addWidget(swap);
        progressText.setInline(false);
        progressText.setAttributeValue("style", "margin-top: 6px; white-space: pre-wrap; font-family: monospace; font-size: 12px;" + MUTED);
        buttons.addWidget(progressText);
        sides.addWidget(buttons);
        filesView.addWidget(sides);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        filesView.addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 8px;");
        filesView.addWidget(heading);

        filters.setMargin(6, Side.Top);
        filters.addWidget(new WText("Show paths under ", TextFormat.Plain));
        filterPath.setPlaceholderText("(relative, e.g. /ssh)");
        filterPath.setAttributeValue("style", "width: 240px; display: inline-block;");
        filterPath.enterPressed().addListener(this, this::showResult);
        filters.addWidget(filterPath);
        for (WCheckBox show : List.of(showOnlyLeft, showOnlyRight, showDifferent))
        {
            show.setChecked(true);
            show.setMargin(10, Side.Left);
            show.checked().addListener(this, this::showResult);
            show.unChecked().addListener(this, this::showResult);
            filters.addWidget(show);
        }
        byDirectory.setMargin(4, Side.Top);
        byDirectory.setAttributeValue("style", "font-size: 12px;");
        filters.addWidget(byDirectory);
        //moving a machine's setup: leave out what its packages put there as they are, and see what each file is for
        WContainerWidget originsRow = new WContainerWidget();
        originsRow.setMargin(6, Side.Top);
        checkOrigins.setToolTip("Asks the left machine's package database which package each path only on it, or different, is from, and its package manager (rpm -V, dpkg --verify: the read-only package-verify task) which of those are just as installed - then they can be left out, and the rest grouped by the service or package they're for. Only reads");
        checkOrigins.clicked().addListener(this, this::checkOrigins);
        originsRow.addWidget(checkOrigins);
        showInstalled.setMargin(10, Side.Left);
        showInstalled.setToolTip("The left's files that are just as their package installed them: left out unless ticked");
        showInstalled.checked().addListener(this, this::showResult);
        showInstalled.unChecked().addListener(this, this::showResult);
        showInstalled.setHidden(true);
        originsRow.addWidget(showInstalled);
        showGenerated.setMargin(10, Side.Left);
        showGenerated.setToolTip("Files a tool makes from others - alternatives' links, SELinux's compiled policy store: left out unless ticked (SELinux's .local files, people's changes, always show)");
        showGenerated.checked().addListener(this, this::showResult);
        showGenerated.unChecked().addListener(this, this::showResult);
        showGenerated.setHidden(true);
        originsRow.addWidget(showGenerated);
        filters.addWidget(originsRow);
        lacking.setInline(false);
        lacking.setAttributeValue("style", "margin-top: 4px; font-size: 12px; white-space: pre-wrap;");
        filters.addWidget(lacking);
        byPurpose.setMargin(4, Side.Top);
        byPurpose.setAttributeValue("style", "font-size: 12px;");
        filters.addWidget(byPurpose);
        filters.setHidden(true);
        filesView.addWidget(filters);

        opening.setInline(false);
        opening.addStyleClass("capo-busy");
        opening.setAttributeValue("style", "display: none; margin-top: 8px;");
        filesView.addWidget(opening);
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "display: flex; gap: 12px; align-items: flex-start; margin-top: 8px;");
        listColumn.setAttributeValue("style", "flex: 1 1 45%; min-width: 0; max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        //its columns share the width (fixed), a cell's text cut with ... (hover for all of it): it never scrolls sideways
        list.setAttributeValue("style", "width: 100%; table-layout: fixed; border-collapse: collapse; font-size: 13px;");
        listColumn.addWidget(list);
        listColumn.setHidden(true);
        row.addWidget(listColumn);
        detail.setAttributeValue("style", "flex: 1 1 55%; min-width: 0; max-height: 640px; overflow: auto;");
        detail.setHidden(true);
        row.addWidget(detail);
        filesView.addWidget(row);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    /** fills the client lists; this client on the left */
    public void setClient(String clientID)
    {
        this.clientID = clientID;
        //the address can ask for a view (?tab=Compare&view=Files with its packages)
        String askedView = requested("Compare", "view");
        if (askedView != null && java.util.Arrays.asList(MODES).contains(askedView))
        {
            int asked = java.util.Arrays.asList(MODES).indexOf(askedView);
            modeGroup.setCheckedButton(modeGroup.getButton(asked));
            showMode(asked);
        }
        packageCompare.setClient(clientID);
        if (packageFilesView.isHidden() == false)
        {
            packageFiles.setClient(clientID);
        }
        try
        {
            List<String> clients = server().getReleaseService().listVisibleClients();
            leftChooser.setClients(clients, leftChooser.client.getCount() == 0 ? clientID : null);
            String other = lastComparedWith(clientID, clients);
            rightChooser.setClients(clients, rightChooser.client.getCount() == 0 ? other : null);
        }
        catch (Exception exception)
        {
            message.setText("Couldn't list the clients: " + exception.getMessage());
        }
    }

    /** the browser remembers the client last compared with (the right side) */
    private static final String COMPARED_WITH_COOKIE = "capoComparedWith";

    /** the right side when nothing's chosen: the client last compared with, if it's another one still here, else the likely other */
    private String lastComparedWith(String clientID, List<String> clients)
    {
        String last = eu.webtoolkit.jwt.WApplication.getInstance().getEnvironment().getCookie(COMPARED_WITH_COOKIE);
        return last != null && last.equals(clientID) == false && clients.contains(last) ? last : likelyOther(clientID, clients);
    }

    /** the other client to compare with when nothing's chosen */
    private String likelyOther(String clientID, List<String> clients)
    {
        return server().getLikelyOtherClient(clientID);
    }

    /**
     * from the file browser: this client's path now, against the same path now on the client last compared with (else the
     * likely other) - filled in, not run: Compare runs it
     */
    public void compareFrom(String clientID, String path)
    {
        modeGroup.setCheckedButton(modeGroup.getButton(0));
        showMode(0);
        setClient(clientID);
        leftChooser.set(clientID, Source.live, path);
        String right = rightChooser.client.getClientID();
        if (right == null || right.equals(clientID))
        {
            right = lastComparedWith(clientID, rightChooser.client.getClientIDs());
        }
        rightChooser.set(right, Source.live, path);
        if (busy.isBusy() == false)
        {
            //what was compared before isn't this
            result = null;
            heading.setText("");
            filters.setHidden(true);
            listColumn.setHidden(true);
            detail.clear();
            notice("Choose what to compare it with, then Compare.");
        }
    }

    private void swap()
    {
        int leftClient = leftChooser.client.getCurrentIndex();
        int leftSource = leftChooser.source.getCurrentIndex();
        String leftPath = leftChooser.path.getText();
        leftChooser.client.setCurrentIndex(rightChooser.client.getCurrentIndex());
        leftChooser.source.setCurrentIndex(rightChooser.source.getCurrentIndex());
        leftChooser.path.setText(rightChooser.path.getText());
        rightChooser.client.setCurrentIndex(leftClient);
        rightChooser.source.setCurrentIndex(leftSource);
        rightChooser.path.setText(leftPath);
        if (result != null)
        {
            runComparison();
        }
    }

    private void notice(String text)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
    }

    /** compares in the background - both sides at once - showing how each side's going, until it's done or cancelled */
    private void runComparison()
    {
        if (busy.isBusy())
        {
            notice("Still comparing - wait for it, or Cancel it.");
            return;
        }
        message.setText("");
        List<com.delcyon.capo.compare.CompareService.Side> lefts;
        List<com.delcyon.capo.compare.CompareService.Side> rights;
        try
        {
            if (rightChooser.path.getText().isBlank())
            {
                rightChooser.path.setText(leftChooser.path.getText());
            }
            lefts = leftChooser.sides();
            rights = rightChooser.sides();
            if (lefts.size() != rights.size())
            {
                throw new IllegalArgumentException("Give both sides the same paths (or leave the right's empty)");
            }
        }
        catch (IllegalArgumentException illegalArgumentException)
        {
            comparisonFailed(illegalArgumentException);
            return;
        }
        com.delcyon.capo.compare.CompareService.Side left = lefts.get(0);
        com.delcyon.capo.compare.CompareService.Side right = rights.get(0);
        comparedPaths = lefts.size() == 1 ? null : String.join(", ", lefts.stream().map(side -> side.path).toList());
        com.delcyon.capo.compare.CompareService compareService = server().getCompareService();
        com.delcyon.capo.compare.CompareService.Progress progress = new com.delcyon.capo.compare.CompareService.Progress();
        running = progress;
        cancelButton.setText("Cancel");
        cancelButton.setDisabled(false);
        cancelButton.setHidden(false);
        showProgress(left, right, progress);
        logAction("compare " + sideName(left) + " with " + sideName(right));
        if (right.clientID != null && right.clientID.equals(left.clientID) == false)
        {
            eu.webtoolkit.jwt.WApplication.getInstance().setCookie(COMPARED_WITH_COOKIE, right.clientID, 365 * 24 * 3600);
        }
        busy.run(compareButton, "Comparing", () -> compareService.compareAll(lefts, rights, progress), (Result compared) -> {
            comparisonOver();
            result = compared;
            selected = null;
            filterPath.setText("");
            showResult();
        }, this::comparisonFailed, () -> showProgress(left, right, progress));
    }

    /** the paths compared, when there were several (the result's sides are then at /); else null */
    private String comparedPaths;

    /** a side as the heading names it: the paths compared, when there were several */
    private String sideName(com.delcyon.capo.compare.CompareService.Side side)
    {
        return nameOf(side.clientID) + " " + (comparedPaths == null ? side.path : comparedPaths) + " (" + side.source.label + ")";
    }

    private void cancelComparison()
    {
        if (running != null)
        {
            running.cancel();
            cancelButton.setText("Cancelling...");
            cancelButton.setDisabled(true);
        }
    }

    private void comparisonOver()
    {
        running = null;
        cancelButton.setHidden(true);
        progressText.setText("");
    }

    /** "capo.client.3 / (now): reading - 41,200 paths, at /usr/lib64/..." for each side */
    private void showProgress(com.delcyon.capo.compare.CompareService.Side left, com.delcyon.capo.compare.CompareService.Side right, com.delcyon.capo.compare.CompareService.Progress progress)
    {
        progressText.setText(sideProgress(left, progress.left) + "\n" + sideProgress(right, progress.right));
    }

    private String sideProgress(com.delcyon.capo.compare.CompareService.Side side, com.delcyon.capo.compare.CompareService.SideProgress progress)
    {
        String stage = progress.stage.isEmpty() ? "starting" : progress.stage;
        String text = side + ": " + stage;
        if (stage.equals("reading"))
        {
            text += " - " + String.format("%,d", progress.entries) + " paths" + (progress.path.isEmpty() ? "" : ", at " + progress.path);
        }
        else if (stage.equals("fetching"))
        {
            text += String.format(" %,d paths - %.1f of %.1f MB", progress.entries, progress.fetched / 1048576.0, progress.size / 1048576.0);
        }
        else if (stage.equals("done") || stage.equals("comparing"))
        {
            text += progress.entries > 0 ? String.format(" - %,d paths", progress.entries) : "";
        }
        return text;
    }

    private void comparisonFailed(Exception exception)
    {
        comparisonOver();
        if (exception instanceof java.util.concurrent.CancellationException)
        {
            notice("Cancelled; nothing was compared.");
            return;
        }
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof java.util.concurrent.TimeoutException == false)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't compare", exception);
        }
        message.setText("Couldn't compare: " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;" + PROBLEM);
        result = null;
        heading.setText("");
        filters.setHidden(true);
        listColumn.setHidden(true);
        detail.clear();
    }

    // ===================================== the result =====================================

    private void showResult()
    {
        if (result == null)
        {
            return;
        }
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        if (result.isFile())
        {
            //a file: just the file
            filters.setHidden(true);
            listColumn.setHidden(true);
            heading.setText(sideName(result.left) + "  \u21c4  " + sideName(result.right) + (result.differences.isEmpty() ? ": the same" : ""));
            selected = "";
            //its states (configuration, package, integrity, compliance) as a directory's list makes them
            if (statesFor != result)
            {
                statesFor = result;
                leftStates = new FileStates(result.left.clientID);
            }
            showDetail();
            return;
        }
        int onlyLeft = 0;
        int onlyRight = 0;
        int different = 0;
        for (Difference difference : result.differences)
        {
            if (difference.kind == Difference.Kind.onlyLeft)
            {
                onlyLeft++;
            }
            else if (difference.kind == Difference.Kind.onlyRight)
            {
                onlyRight++;
            }
            else
            {
                different++;
            }
        }
        heading.setText(sideName(result.left) + "  \u21c4  " + sideName(result.right) + ": " + String.format("%,d the same, %,d only left, %,d only right, %,d different", result.same, onlyLeft, onlyRight, different));
        filters.setHidden(result.differences.isEmpty());
        boolean maximized = detailMaximized && selected != null && detailClosed == false;
        listColumn.setHidden(result.differences.isEmpty() || maximized);
        //maximized, it has the width and the window's height, and its panes all of that
        detail.setAttributeValue("style", maximized ? "flex: 1 1 100%; min-width: 0; max-height: calc(100vh - 120px); overflow: auto;" : "flex: 1 1 55%; min-width: 0; max-height: 640px; overflow: auto;");
        detail.toggleStyleClass("capo-maximized", maximized);
        detail.addStyleClass("capo-compare-detail");
        String prefix = filterPath.getText().trim();
        shown = new ArrayList<Difference>();
        Map<String, Integer> directories = new TreeMap<String, Integer>();
        Map<String, Integer> purposes = new TreeMap<String, Integer>();
        for (Difference difference : result.differences)
        {
            if (prefix.isEmpty() == false && (difference.relative.equals(prefix) || difference.relative.startsWith(prefix.endsWith("/") ? prefix : prefix + "/")) == false)
            {
                continue;
            }
            if ((difference.kind == Difference.Kind.onlyLeft && showOnlyLeft.isChecked() == false) || (difference.kind == Difference.Kind.onlyRight && showOnlyRight.isChecked() == false)
                    || (difference.kind == Difference.Kind.different && showDifferent.isChecked() == false))
            {
                continue;
            }
            com.delcyon.capo.compare.CompareService.Origin origin = origin(difference);
            if (origin != null && origin.kind().equals("installed") && showInstalled.isChecked() == false)
            {
                continue;
            }
            if (origin != null && origin.group().startsWith(com.delcyon.capo.compare.CompareService.GENERATED) && showGenerated.isChecked() == false)
            {
                continue;
            }
            if (originsFor == result)
            {
                purposes.merge(origin == null ? "only right" : origin.group(), 1, Integer::sum);
                if (groupFilter != null && (origin == null ? "only right" : origin.group()).equals(groupFilter) == false)
                {
                    continue;
                }
            }
            shown.add(difference);
            String[] parts = difference.relative.split("/");
            directories.merge(parts.length > 2 ? "/" + parts[1] : "(here)", 1, Integer::sum);
        }
        byDirectory.clear();
        byDirectory.addWidget(new WText("By directory: ", TextFormat.Plain));
        directories.entrySet().stream().sorted((first, second) -> second.getValue() - first.getValue()).limit(16).forEach(entry -> {
            WText chip = new WText(entry.getKey() + " " + String.format("%,d", entry.getValue()), TextFormat.Plain);
            chip.setAttributeValue("style", "display: inline-block; border: 1px solid #ccc; border-radius: 10px; padding: 0 8px; margin: 2px; cursor: pointer; color: #0b62a4;");
            chip.clicked().addListener(this, () -> {
                filterPath.setText(entry.getKey().equals("(here)") ? "" : entry.getKey());
                showResult();
            });
            byDirectory.addWidget(chip);
        });
        showPurposes(purposes);
        list.clear();
        //how each path differs from the right side's, and the Files tab's states for the source (left) machine only
        String[] headers = { "Path", "Differs", "Managed", "Package", "Configuration", "Integrity", "Compliance" };
        //beside an open path's panel the list has under half the width: the path and how it differs, the states when it's closed
        boolean beside = selected != null && detailClosed == false;
        int columns = beside ? 2 : headers.length;
        String[] widths = beside ? new String[] { "68%", "32%" } : new String[] { "24%", "12%", "10%", "16%", "12%", "12%", "14%" };
        for (int column = 0; column < columns; column++)
        {
            list.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            list.getElementAt(0, column).setAttributeValue("style", "width: " + widths[column] + "; font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;");
            list.getElementAt(0, column).setToolTip(headers[column]);
        }
        //nothing's picked until a row's clicked: the list has the width
        if (statesFor != result)
        {
            statesFor = result;
            leftStates = new FileStates(result.left.clientID);
        }
        //a row clicked shows it's on its way at once, in the browser, before the server's read and compared it
        eu.webtoolkit.jwt.JSlot opening = new eu.webtoolkit.jwt.JSlot("function (o, e) { var b = document.getElementById('" + this.opening.getId() + "'); if (!b) return;"
                + " b.innerHTML = '<i class=\"icon-refresh capo-spin\"></i> '; b.appendChild(document.createTextNode('Reading and comparing ' + o.parentNode.cells[0].textContent + '\u2026')); b.style.display = 'block'; }", list);
        int row = 1;
        for (Difference difference : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            //only on a side, or what differs in a word or two
            String differs = difference.kind == Difference.Kind.onlyLeft ? "only left" : difference.kind == Difference.Kind.onlyRight ? "only right" : describe(difference);
            String[] cells = { difference.relative.isEmpty() ? "(the path itself)" : difference.relative, differs };
            String background = difference.relative.equals(selected) && detailClosed == false ? "#d9edf7" : row % 2 == 0 ? "#f4f6f8" : "#ffffff";
            String leftPath = result.left.path.equals("/") ? difference.relative : result.left.path.replaceAll("/+$", "") + difference.relative;
            for (int column = 0; column < columns; column++)
            {
                WTableCell cell = list.getElementAt(row, column);
                if (column < cells.length)
                {
                    WText text = new WText(cells[column], TextFormat.Plain);
                    //the whole path; what differs in detail
                    String detail = column == 1 ? detail(difference) : "";
                    text.setToolTip(detail.isEmpty() ? cells[column] : cells[column] + ": " + detail);
                    cell.addWidget(text);
                }
                else if (column == 3 && origin(difference) != null)
                {
                    //checked against its packages just now
                    cell.addWidget(originCell(origin(difference)));
                }
                else
                {
                    //the source machine's state; nothing when it hasn't the path
                    cell.addWidget(sides(column + 1, leftStates, leftPath, difference.left != null, result.left.clientID));
                }
                //one line a row, narrow enough not to scroll sideways: the states capped (hover for all of one)
                cell.setAttributeValue("style", "padding: 4px 8px; cursor: pointer; border-bottom: 1px solid #eee; background: " + background + "; vertical-align: top; white-space: nowrap; overflow: hidden; text-overflow: ellipsis;" + (column >= cells.length ? " font-size: 12px;" : ""));
                cell.clicked().addListener(opening);
                cell.clicked().addListener(this, () -> {
                    selected = difference.relative;
                    detailClosed = false;
                    located("item", selected);
                    showResult();
                });
            }
            row++;
        }
        showDetail();
    }

    /** where a row's left path came from, when the left's been checked against its packages since this comparison */
    private com.delcyon.capo.compare.CompareService.Origin origin(Difference difference)
    {
        if (originsFor != result || origins == null || difference.left == null)
        {
            return null;
        }
        return origins.byPath.get(result.left.absolute(difference.relative));
    }

    private WText originCell(com.delcyon.capo.compare.CompareService.Origin origin)
    {
        String packages = origin.packages().replaceAll("-[^-,]+-[^-,]+(,|$)", "$1");
        String text = switch (origin.kind())
        {
            case "installed" -> "\u2713 as installed (" + packages + ")";
            case "changed" -> "\u2260 " + packages + (origin.config() ? " (config)" : "") + " " + origin.why();
            case "unpackaged" -> "no package";
            default -> "? " + packages + " " + origin.why();
        };
        WText cell = new WText(text, TextFormat.Plain);
        cell.setAttributeValue("style", origin.kind().equals("installed") ? "color: #3c763d;" : origin.kind().equals("unpackaged") ? "color: #31708f;" : "color: #8a6d3b;");
        cell.setToolTip(text + (origin.packages().isEmpty() ? "" : "\n" + origin.packages()) + "\nFor: " + origin.group());
        return cell;
    }

    /** checks the left's differing paths against its packages, in the background */
    private void checkOrigins()
    {
        if (result == null || busy.isBusy())
        {
            return;
        }
        Result checking = result;
        com.delcyon.capo.integrity.PackageFiles.Progress progress = new com.delcyon.capo.integrity.PackageFiles.Progress();
        String by = ((com.delcyon.capo.webapp.servlets.CapoWebApplication) eu.webtoolkit.jwt.WApplication.getInstance()).actor("web");
        logAction("check " + nameOf(checking.left.clientID) + "'s compared files against its packages");
        busy.run(checkOrigins, "Checking", () -> server().getCompareService().origins(checking, by, progress), (com.delcyon.capo.compare.CompareService.Origins found) -> {
            progressText.setText("");
            origins = found;
            originsFor = checking;
            groupFilter = null;
            showResult();
        }, exception -> {
            progressText.setText("");
            message.setText("Couldn't check them against its packages: " + exception.getMessage());
            message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;" + PROBLEM);
        }, () -> progressText.setText(nameOf(checking.left.clientID) + ": " + progress.doing + (progress.total > 0 && progress.doing.startsWith("asking") ? String.format(" - %,d of %,d paths", progress.done, progress.total) : "")));
    }

    /** what the shown files are for (a chip each, picking one narrows the list to it) and what the right lacks */
    private void showPurposes(Map<String, Integer> purposes)
    {
        byPurpose.clear();
        boolean checked = originsFor == result && origins != null;
        showInstalled.setHidden(checked == false);
        showGenerated.setHidden(checked == false);
        checkOrigins.setText(checked ? "Check against its packages again" : "Check the left's files against its packages");
        if (checked == false)
        {
            lacking.setText("");
            return;
        }
        long installed = origins.byPath.values().stream().filter(origin -> origin.kind().equals("installed")).count();
        showInstalled.setText(String.format("just as its package installed them (%,d)", installed));
        long generated = origins.byPath.values().stream().filter(origin -> origin.group().startsWith(com.delcyon.capo.compare.CompareService.GENERATED)).count();
        showGenerated.setText(String.format("made by a tool (%,d: alternatives, SELinux's compiled policy)", generated));
        List<String> lacks = new ArrayList<String>();
        if (origins.servicesNotOnRight.isEmpty() == false)
        {
            lacks.add(nameOf(result.left.clientID) + "'s services " + nameOf(result.right.clientID) + " hasn't enabled: " + String.join(", ", origins.servicesNotOnRight));
        }
        if (origins.packagesNotOnRight.isEmpty() == false)
        {
            lacks.add("Packages whose files " + nameOf(result.left.clientID) + " changed that " + nameOf(result.right.clientID) + " hasn't installed: " + String.join(", ", origins.packagesNotOnRight));
        }
        if (origins.elsewhere.isEmpty() == false)
        {
            lacks.add("Services that live outside what was compared - compare these too: " + String.join(", ", origins.elsewhere));
        }
        lacking.setText(String.join("\n", lacks));
        byPurpose.addWidget(new WText("For: ", TextFormat.Plain));
        if (groupFilter != null)
        {
            WText all = navLink("all", "Every group", () -> {
                groupFilter = null;
                showResult();
            });
            all.setMargin(6, Side.Right);
            byPurpose.addWidget(all);
        }
        purposes.entrySet().stream().sorted((first, second) -> second.getValue() - first.getValue()).forEach(entry -> {
            WText chip = new WText(entry.getKey() + " " + String.format("%,d", entry.getValue()), TextFormat.Plain);
            boolean picked = entry.getKey().equals(groupFilter);
            chip.setAttributeValue("style", "display: inline-block; border: 1px solid " + (picked ? "#0b62a4" : "#ccc") + "; border-radius: 10px; padding: 0 8px; margin: 2px; cursor: pointer; color: #0b62a4;" + (picked ? " font-weight: bold;" : ""));
            chip.setToolTip(picked ? "Showing only these - click for all" : "Show only these");
            chip.clicked().addListener(this, () -> {
                groupFilter = picked ? null : entry.getKey();
                showResult();
            });
            byPurpose.addWidget(chip);
        });
    }

    /** one side's line in a status column: whole (the row's one line, the table scrolls sideways) up to an unusually long one, with the side and all of it in its tooltip */
    private WText sides(int column, FileStates states, String path, boolean there, String clientID)
    {
        WText full;
        com.delcyon.capo.configuration.ConfigurationService.Rule rule = states.managed(path);
        switch (column)
        {
            case 3:
                full = new WText(rule == null ? "" : rule.isImported() ? "✓ imported" : "✓ rule " + named(rule.name), TextFormat.Plain);
                full.setAttributeValue("style", "color: #3c763d;");
                full.setToolTip(rule == null ? "" : rule.isImported() ? "Imported: kept on the server for it alone, and managed there" : "Put there by copy rule " + named(rule.name) + " (" + named(rule.policy) + ")");
                break;
            case 4:
                full = states.packageCell(path);
                break;
            case 5:
                full = states.configuration(rule);
                break;
            case 6:
                full = states.integrity(path);
                break;
            default:
                full = states.compliance(path);
                break;
        }
        String text = there ? full.getText().toString() : "";
        //the package by name alone: "\u2260 openssh-clients (config)", not "\u2260 changed from openssh-clients (config)"
        String shown = column == 4 ? text.replace("\u2260 changed from ", "\u2260 ").replace("from no package", "no package") : text;
        WText line = new WText(shown, TextFormat.Plain);
        line.setAttributeValue("style", (full.getAttributeValue("style") == null ? "" : full.getAttributeValue("style")) + "");
        String tip = full.getToolTip() == null ? "" : full.getToolTip().toString();
        line.setToolTip(text.isEmpty() ? "" : nameOf(clientID) + ": " + text + (tip.isEmpty() ? "" : "\n" + tip));
        return line;
    }

    /** what differs, in short: content, perms (mode, owner, group), type, link - the detail is in its tooltip */
    private String describe(Difference difference)
    {
        if (difference.kind != Difference.Kind.different)
        {
            return "";
        }
        java.util.LinkedHashSet<String> kinds = new java.util.LinkedHashSet<String>();
        for (String attribute : difference.attributes)
        {
            switch (attribute)
            {
                case "type":
                    kinds.add("type");
                    break;
                case "sha256":
                case "size":
                    kinds.add("content");
                    break;
                case "mode":
                case "owner":
                case "group":
                    kinds.add("perms");
                    break;
                case "target":
                    kinds.add("link");
                    break;
                default:
                    kinds.add(attribute);
                    break;
            }
        }
        return String.join(", ", kinds);
    }

    /** "mode 0644 / 0600, sha256" */
    private String detail(Difference difference)
    {
        if (difference.left == null || difference.right == null)
        {
            return "";
        }
        List<String> parts = new ArrayList<String>();
        for (String attribute : difference.attributes)
        {
            String left = difference.left.value(attribute);
            String right = difference.right.value(attribute);
            parts.add(attribute.equals("sha256") || left.length() + right.length() > 40 ? attribute : attribute + " " + left + " / " + right);
        }
        return String.join(", ", parts);
    }

    // ===================================== one path =====================================

    /** the selected path: both sides' settings, their contents as a diff, and what to do with either side */
    private void showDetail()
    {
        //whatever the browser said was on its way has come
        doJavaScript("var b = document.getElementById('" + opening.getId() + "'); if (b) b.style.display = 'none';");
        detail.clear();
        detail.setHidden(result == null || selected == null || detailClosed);
        if (result == null || selected == null || detailClosed)
        {
            return;
        }
        String relative = selected;
        ScanEntry left = result.leftEntry(relative);
        ScanEntry right = result.rightEntry(relative);
        String leftPath = result.left.path.equals("/") ? relative : result.left.path + relative;
        String rightPath = result.right.path.equals("/") ? relative : result.right.path + relative;
        WContainerWidget box = new WContainerWidget();
        box.setAttributeValue("style", "border: 1px solid #ddd; padding: 10px 14px;");
        if (result.isFile() == false)
        {
            //the list takes the width again; a path picked opens it again
            WContainerWidget closeBar = new WContainerWidget();
            closeBar.setAttributeValue("style", "float: right;");
            //or it takes the width: the list hidden, until it's shown again
            WText maximize = iconLink(detailMaximized ? "resize-small" : "resize-full", detailMaximized ? "Show the list beside this again" : "Maximize: hide the list and give this the width and height", () -> {
                detailMaximized = detailMaximized == false;
                logAction(detailMaximized ? "maximize " + relative : "show the list again");
                showResult();
            });
            maximize.setMargin(4, Side.Right);
            closeBar.addWidget(maximize);
            closeBar.addWidget(iconLink("remove", "Close this and give the list the width", () -> {
                detailClosed = true;
                detailMaximized = false;
                selected = null;
                located("item", null);
                showResult();
            }));
            box.addWidget(closeBar);
        }
        WText title = new WText(leftPath.equals(rightPath) ? leftPath : leftPath + "  \u21c4  " + rightPath, TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-family: monospace; font-weight: bold; font-size: 15px; word-break: break-all;");
        box.addWidget(title);
        WText feedback = new WText("", TextFormat.Plain);
        feedback.setInline(false);
        box.addWidget(actions(result.left, leftPath, left, result.leftContent(relative), result.right, rightPath, right, feedback));
        box.addWidget(feedback);
        //the content's diff and the properties' differences, each in its own tab
        String leftName = "Left (" + nameOf(result.left.clientID) + ")";
        String rightName = "Right (" + nameOf(result.right.clientID) + ")";
        eu.webtoolkit.jwt.WTabWidget tabs = new eu.webtoolkit.jwt.WTabWidget();
        tabs.addStyleClass("capo-subtabs");
        Difference difference = result.differences.stream().filter(one -> one.relative.equals(relative)).findFirst().orElse(null);
        List<String> differing = difference == null ? List.of() : difference.attributes;
        boolean contentDiffers = difference == null || differing.contains("sha256") || difference.kind != Difference.Kind.different;
        List<String> properties = differing.stream().filter(attribute -> attribute.equals("sha256") == false).toList();
        //properties first, then content
        tabs.addTab(new WEntryDiff(leftName, left, null, rightName, right, null, WEntryDiff.Part.settings), "Properties" + (properties.isEmpty() ? "" : " \u2260 " + String.join(", ", properties)), eu.webtoolkit.jwt.ContentLoading.Eager);
        tabs.addTab(new WEntryDiff(leftName, left, result.leftContent(relative), rightName, right, result.rightContent(relative), WEntryDiff.Part.contents), "Content" + (difference != null && difference.kind == Difference.Kind.different ? (contentDiffers ? " \u2260" : " (the same)") : ""), eu.webtoolkit.jwt.ContentLoading.Eager);
        //and the source (left) machine's file against what it's kept to: its configuration, its package, its integrity baseline, its policies' tests
        List<String> names = new ArrayList<String>(List.of("Properties", "Content"));
        List<Runnable> fills = new ArrayList<Runnable>(List.of(() -> {}, () -> {}));
        if (left != null)
        {
            byte[] leftContent = result.leftContent(relative);
            String clientID = result.left.clientID;
            stateTab(tabs, names, fills, "Configuration", leftStates.configuration(leftStates.managed(leftPath)), body -> configurationTab(body, clientID, leftPath, left, leftContent, leftName));
            stateTab(tabs, names, fills, "Package", leftStates.packageCell(leftPath), body -> packageTab(body, clientID, leftPath, left, leftContent, leftName));
            stateTab(tabs, names, fills, "Integrity", leftStates.integrity(leftPath), body -> integrityTab(body, clientID, leftPath, left, leftContent, leftName));
            stateTab(tabs, names, fills, "Compliance", leftStates.compliance(leftPath), body -> complianceTab(body, leftPath, leftContent));
        }
        String askedTab = requested("Compare", "with");
        if (askedTab != null && names.contains(askedTab))
        {
            detailTab = askedTab;
        }
        String opening = detailTab != null && names.contains(detailTab) ? detailTab : properties.isEmpty() == false && contentDiffers == false ? "Properties" : contentDiffers ? "Content" : "Properties";
        tabs.setCurrentIndex(names.indexOf(opening));
        fills.get(names.indexOf(opening)).run();
        located("with", opening);
        tabs.currentChanged().addListener(this, index -> {
            detailTab = names.get(index);
            fills.get(index).run();
            located("with", detailTab);
        });
        box.addWidget(tabs);
        detail.addWidget(box);
    }

    // ===================================== the source's file against what it's kept to =====================================

    /** reads what a state tab shows, in the background, one at a time */
    private final BusyButtons tabBusy = new BusyButtons(this::notice);

    /** a tab named with its state's mark (Configuration \u2713, Package \u2260), filled when it's first shown */
    private void stateTab(eu.webtoolkit.jwt.WTabWidget tabs, List<String> names, List<Runnable> fills, String name, WText state, java.util.function.Consumer<WContainerWidget> fill)
    {
        String text = state.getText().toString();
        String mark = text.isEmpty() ? "" : text.substring(0, 1);
        WContainerWidget body = new WContainerWidget();
        body.setMargin(6, Side.Top);
        tabs.addTab(body, name + ("\u2713\u2260\u26a0\u2717?".contains(mark) && mark.isEmpty() == false ? " " + mark : ""), eu.webtoolkit.jwt.ContentLoading.Eager);
        boolean[] filled = { false };
        names.add(name);
        fills.add(() -> {
            if (filled[0] == false)
            {
                filled[0] = true;
                fill.accept(body);
            }
        });
    }

    /** a line saying where it stands */
    private WText said(String text, String color)
    {
        WText line = new WText(text, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", "margin: 4px 0; font-weight: 600; color: " + color + ";");
        return line;
    }

    /** the source's file itself, when there's nothing to diff it against */
    private void contentOf(WContainerWidget body, byte[] content)
    {
        if (content == null)
        {
            body.addWidget(said("No text to show (not text, over 256 KB, or a secret).", "#6c757d"));
            return;
        }
        WText text = new WText(new String(content, java.nio.charset.StandardCharsets.UTF_8), TextFormat.Plain);
        text.setInline(false);
        text.addStyleClass("capo-text-pane");
        text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        body.addWidget(text);
    }

    /** reads in the background, a Read again button showing it's busy; done draws what was read */
    private <T> void reading(WContainerWidget body, String doing, java.util.concurrent.Callable<T> work, java.util.function.BiConsumer<WContainerWidget, T> done)
    {
        WPushButton again = new WPushButton("Read again");
        again.addStyleClass("btn-mini");
        WContainerWidget shown = new WContainerWidget();
        body.addWidget(again);
        body.addWidget(shown);
        Runnable read = () -> tabBusy.run(again, doing, work, value -> {
            shown.clear();
            done.accept(shown, value);
        }, exception -> {
            shown.clear();
            shown.addWidget(said("Couldn't read it: " + exception.getMessage(), "#a94442"));
        });
        again.clicked().addListener(this, read::run);
        read.run();
    }

    /** the library's file, filled in for the client, against the client's: the rule that manages it, or that none does */
    private void configurationTab(WContainerWidget body, String clientID, String path, ScanEntry entry, byte[] content, String leftName)
    {
        com.delcyon.capo.configuration.ConfigurationService.Rule rule = leftStates.managed(path);
        if (rule == null)
        {
            body.addWidget(said("Not managed on " + nameOf(clientID) + ": no copy rule or import puts it there.", "#6c757d"));
            contentOf(body, content);
            return;
        }
        String from = rule.isImported() ? "its imported copy" : "the library's " + rule.file;
        reading(body, "Checking " + path, () -> server().getConfigurationService().status(clientID, rule), (shown, status) -> {
            boolean same = status.state == com.delcyon.capo.configuration.ConfigurationService.Status.State.same;
            shown.addWidget(said((same ? "\u2713 " : "\u2260 ") + status.state.label + " - " + (rule.isImported() ? "imported (kept on the server for it alone)" : "copy rule " + named(rule.name) + " (" + named(rule.policy) + ")") + (status.differences.isEmpty() ? "" : ": " + String.join(", ", status.differences)) + (status.problem.isEmpty() ? "" : " - " + status.problem), same ? "#3c763d" : "#a94442"));
            shown.addWidget(new WEntryDiff("From " + from, null, status.filled == null ? null : status.filled.content, leftName, status.onClient, status.clientContent, WEntryDiff.Part.contents));
        });
    }

    /** its package's own copy against the client's: or that it's as installed, or from no package */
    private void packageTab(WContainerWidget body, String clientID, String path, ScanEntry entry, byte[] content, String leftName)
    {
        com.delcyon.capo.integrity.PackageFiles.Found found = leftStates.packageFound(path);
        if (found == null || found.kind != com.delcyon.capo.integrity.PackageFiles.Kind.differs)
        {
            boolean installed = found == null && leftStates.packageLooked(path);
            body.addWidget(said(installed ? "\u2713 Just as its package installed it (as of the last look)." : found == null ? "Not looked at with its packages: Compare > Files with its packages looks." : found.kind == com.delcyon.capo.integrity.PackageFiles.Kind.unpackaged ? "From no package: no installed package has this file." : "Can't tell: " + found.why, installed ? "#3c763d" : "#6c757d"));
            contentOf(body, content);
            return;
        }
        String nevra = found.packages.split(",")[0];
        reading(body, "Reading " + nevra + "'s copy", () -> server().getIntegrityService().packageOriginal(clientID, nevra, path, 1024 * 1024), (shown, original) -> {
            shown.addWidget(said("\u2260 Changed from " + nevra + (found.config ? " - its package calls it a config file, expected to be edited" : "") + ": " + found.why, found.config ? "#8a6d3b" : "#a94442"));
            shown.addWidget(new WEntryDiff("Package " + nevra, null, original, leftName, entry, content, WEntryDiff.Part.contents));
        });
    }

    /** its integrity baseline against the client's file: what approving it, or Baseline, would make the baseline */
    private void integrityTab(WContainerWidget body, String clientID, String path, ScanEntry entry, byte[] content, String leftName)
    {
        if (leftStates.isTracked() == false)
        {
            body.addWidget(said("Not tracked: " + nameOf(clientID) + "'s integrity isn't tracked - its Integrity tab starts it.", "#6c757d"));
            contentOf(body, content);
            return;
        }
        String waiting = leftStates.integrity(path).getText().toString();
        reading(body, "Reading the baseline", () -> server().getIntegrityService().getArchive(clientID, true), (shown, baseline) -> {
            ScanEntry before = baseline.entries.get(path);
            if (before == null)
            {
                shown.addWidget(said("Not in its baseline: its integrity policy doesn't watch it, or it's new since.", "#6c757d"));
                contentOf(shown, content);
                return;
            }
            shown.addWidget(said(waiting.startsWith("\u2713") ? "\u2713 No change waiting since its baseline (as of the last scan)." : waiting, waiting.startsWith("\u2713") ? "#3c763d" : "#a94442"));
            shown.addWidget(new WEntryDiff("Baseline", before, baseline.content.get(path), leftName, entry, content, WEntryDiff.Part.both));
        });
    }

    /** its policies' tests that look at it, and the file */
    private void complianceTab(WContainerWidget body, String path, byte[] content)
    {
        List<String[]> checks = leftStates.checksOf(path);
        if (checks == null)
        {
            body.addWidget(said("No compliance test of its policies looks at it.", "#6c757d"));
        }
        else
        {
            for (String[] check : checks)
            {
                boolean passed = check[1].equals("pass");
                body.addWidget(said((passed ? "\u2713 " : check[1].equals("fail") ? "\u2717 " : "? ") + check[0] + " - " + check[2], passed ? "#3c763d" : check[1].equals("fail") ? "#a94442" : "#8a6d3b"));
            }
        }
        contentOf(body, content);
    }

    /** what can be done with either side: import it, baseline it, push it to the other side */
    private WContainerWidget actions(com.delcyon.capo.compare.CompareService.Side leftSide, String leftPath, ScanEntry left, byte[] leftContent, com.delcyon.capo.compare.CompareService.Side rightSide, String rightPath, ScanEntry right, WText feedback)
    {
        WContainerWidget actions = new WContainerWidget();
        actions.setAttributeValue("style", "margin: 8px 0; display: grid; grid-template-columns: auto auto; gap: 4px 16px; font-size: 13px;");
        for (int index = 0; index < 2; index++)
        {
            com.delcyon.capo.compare.CompareService.Side side = index == 0 ? leftSide : rightSide;
            com.delcyon.capo.compare.CompareService.Side other = index == 0 ? rightSide : leftSide;
            String path = index == 0 ? leftPath : rightPath;
            String otherPath = index == 0 ? rightPath : leftPath;
            ScanEntry entry = index == 0 ? left : right;
            WContainerWidget column = new WContainerWidget();
            WText sideName = new WText((index == 0 ? "Left: " : "Right: ") + nameOf(side.clientID) + " (" + side.source.label + ")", TextFormat.Plain);
            sideName.setAttributeValue("style", "font-weight: bold;");
            column.addWidget(sideName);
            WContainerWidget buttons = new WContainerWidget();
            boolean file = entry != null && "file".equals(entry.type);
            if (side.source == Source.live && file)
            {
                WPushButton importButton = small("Import", "Keep " + path + " in the repository for " + nameOf(side.clientID) + ", to manage it (versioned)");
                importButton.clicked().addListener(this, () -> act(feedback, () -> importFile(side.clientID, path)));
                buttons.addWidget(importButton);
            }
            if (side.source == Source.live || side.source == Source.scan)
            {
                WPushButton baseline = small("Baseline", "Watch " + path + " on " + nameOf(side.clientID) + " and take it as it is as its baseline");
                baseline.clicked().addListener(this, () -> act(feedback, () -> baseline(side.clientID, path, entry)));
                buttons.addWidget(baseline);
            }
            if (file)
            {
                WPushButton push = small(index == 0 ? "Push \u2192" : "\u2190 Push", "Write this side's " + path + " to " + nameOf(other.clientID) + ":" + otherPath + " (where its policy allows)");
                //and what to run there once it's written: the task the other side's rule for it says, else this side's
                String known = server().getConfigurationService().afterFor(other.clientID, otherPath);
                WAfterTask then = new WAfterTask(known.isEmpty() ? server().getConfigurationService().afterFor(side.clientID, path) : known);
                then.addStyleClass("input-sm");
                then.setAttributeValue("style", "display: inline-block; width: auto; max-width: 16em; margin-left: 4px; font-size: 12px; height: 24px; padding: 0 4px;");
                push.clicked().addListener(this, () -> act(feedback, () -> push(side, path, other.clientID, otherPath, then.getTask())));
                buttons.addWidget(push);
                WText thenText = new WText(" then ", TextFormat.Plain);
                thenText.setAttributeValue("style", "font-size: 12px; margin-left: 4px;");
                buttons.addWidget(thenText);
                buttons.addWidget(then);
            }
            column.addWidget(buttons);
            actions.addWidget(column);
        }
        return actions;
    }

    private String importFile(String clientID, String path) throws Exception
    {
        ResourceDescriptor clientNode = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/clients/" + clientID);
        ResourceDescriptor stored = server().getOnDemandService().importFile(clientID, path, clientNode, TIMEOUT);
        return "Imported " + nameOf(clientID) + ":" + path + " to " + stored.getResourceURI().getResourceURIString() + " - it's in the repository tree, with a Client copy tab to push it back";
    }

    /** watches the path and takes it as it is as the baseline (a rule for it if needed, then a scan) */
    private String baseline(String clientID, String path, ScanEntry entry) throws Exception
    {
        IntegrityPolicy.Decision decision = server().getIntegrityPolicyService().getEffectivePolicy(clientID).decide(path, entry != null && "directory".equals(entry.type));
        return server().getIntegrityService().watchAndBaseline(clientID, path, decision.watched ? decision.criteria.name : "Content", IntegrityPolicyService.Target.client, clientID);
    }

    /** writes one side's file to the other side: its content now (or as kept), where the other side's policy allows */
    private String push(com.delcyon.capo.compare.CompareService.Side from, String fromPath, String toClient, String toPath, String after) throws Exception
    {
        OnDemandService onDemand = server().getOnDemandService();
        byte[] content;
        if (from.source == Source.repository)
        {
            ResourceDescriptor file = CapoApplication.getDataManager().getResourceDescriptor(null, "repo:/clients/" + from.clientID + "/resources" + fromPath);
            content = file.readBlock(null);
            file.close(null);
        }
        else
        {
            //what's on the machine now: a scan's or baseline's copy may be old, or not kept
            content = onDemand.read(from.clientID, fromPath, OnDemandService.MAXIMUM_PUSH_BYTES, TIMEOUT);
        }
        org.w3c.dom.Element answer = onDemand.write(toClient, toPath, content, TIMEOUT);
        ScanEntry written = new ScanEntry(answer.getAttribute("entry"));
        String baselined = server().getIntegrityService().recordPush(toClient, written, content);
        //what's to be done there once it's written (newaliases after /etc/aliases)
        String then = server().getConfigurationService().runAfter(toClient, toPath, after);
        return "Written to " + nameOf(toClient) + ":" + toPath + " (" + content.length + " bytes)" + (answer.getAttribute("backup").isEmpty() ? "" : "; the old copy is at " + answer.getAttribute("backup")) + (answer.getAttribute("created").isEmpty() ? "" : " (its folder made: " + answer.getAttribute("created") + ")") + (baselined.isEmpty() ? "" : "; " + baselined) + (then.isEmpty() ? "" : "; " + then);
    }

    private void act(WText feedback, java.util.concurrent.Callable<String> action)
    {
        try
        {
            String said = action.call();
            logOutcome("", said, null);
            feedback.setText(said);
            feedback.setAttributeValue("style", "color: #3c763d; font-weight: bold; white-space: pre-wrap;");
        }
        catch (Exception exception)
        {
            if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false)
            {
                CapoApplication.logger.log(Level.WARNING, "Compare action failed", exception);
            }
            logOutcome("", null, exception);
            feedback.setText((exception instanceof SecurityException ? "Refused: " : "Couldn't: ") + exception.getMessage());
            feedback.setAttributeValue("style", "font-weight: bold; white-space: pre-wrap;" + PROBLEM);
        }
    }

    private WText text(String content)
    {
        WText text = new WText(content, TextFormat.Plain);
        text.setInline(false);
        text.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; overflow: auto; max-height: 400px; border: 1px solid #ddd; padding: 5px; margin-top: 4px;");
        return text;
    }

    private WText section(String title)
    {
        WText section = new WText(title, TextFormat.Plain);
        section.setInline(false);
        section.setAttributeValue("style", "font-weight: bold; margin-top: 14px; border-bottom: 1px solid #ddd;");
        return section;
    }

    private WText line(String content, String style)
    {
        WText line = new WText(content, TextFormat.Plain);
        line.setInline(false);
        line.setAttributeValue("style", style + " margin: 2px 0;");
        return line;
    }

    private WPushButton small(String label, String toolTip)
    {
        WPushButton button = new WPushButton(label);
        button.setToolTip(toolTip);
        button.setMargin(4, Side.Right);
        return button;
    }
}
