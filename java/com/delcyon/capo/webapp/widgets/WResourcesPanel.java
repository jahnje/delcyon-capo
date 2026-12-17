package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PackageService;
import com.delcyon.capo.resources.PackageService.InstalledPackage;
import com.delcyon.capo.resources.PackageService.PackageDifference;
import com.delcyon.capo.resources.PackageService.PackageList;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;

/**
 * A client's resources - things capo reads, keeps and manages on a machine. The first is its installed packages: read
 * them now, look through them, and compare them with another client's (only here, only there, a different version),
 * checking the ones to act on.
 */
public class WResourcesPanel extends WContainerWidget
{
    private static final int MAXIMUM_ROWS = 3000;

    private String clientID;
    private final WText message = new WText("", TextFormat.Plain);
    private final WText status = new WText("", TextFormat.Plain);
    private final WComboBox otherClient = new WComboBox();
    private final WLineEdit filter = new WLineEdit();
    private final WContainerWidget kinds = new WContainerWidget();
    private final WCheckBox showOnlyHere = new WCheckBox("only here");
    private final WCheckBox showOnlyThere = new WCheckBox("only there");
    private final WCheckBox showDifferent = new WCheckBox("different version");
    private final WText heading = new WText("", TextFormat.Plain);
    private final WText checkedText = new WText("", TextFormat.Plain);
    private final WTable table = new WTable();
    private PackageList packages;
    private PackageList otherPackages;
    private List<PackageDifference> differences;
    private final Set<String> checked = new LinkedHashSet<String>();

    public WResourcesPanel()
    {
        setMargin(10);
        WText title = new WText("Packages", TextFormat.Plain);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 17px; font-weight: bold;");
        addWidget(title);
        addWidget(new WText("What's installed, read from the machine with its package manager's own list (rpm or dpkg). Kept here each time it's read, to compare with other machines.", TextFormat.Plain));
        WContainerWidget statusBar = new WContainerWidget();
        statusBar.setMargin(8, Side.Top);
        status.setMargin(8, Side.Right);
        statusBar.addWidget(status);
        WPushButton read = new WPushButton("Read now");
        read.clicked().addListener(this, this::readNow);
        statusBar.addWidget(read);
        addWidget(statusBar);

        WContainerWidget compareBar = new WContainerWidget();
        compareBar.setMargin(8, Side.Top);
        compareBar.addWidget(new WText("Compare with ", TextFormat.Plain));
        compareBar.addWidget(otherClient);
        WPushButton compare = new WPushButton("Compare");
        compare.addStyleClass("btn-primary");
        compare.setMargin(6, Side.Left);
        compare.clicked().addListener(this, this::compare);
        compareBar.addWidget(compare);
        WPushButton listOnly = new WPushButton("Just this client's list");
        listOnly.setMargin(6, Side.Left);
        listOnly.clicked().addListener(this, () -> {
            differences = null;
            checked.clear();
            showPackages();
        });
        compareBar.addWidget(listOnly);
        addWidget(compareBar);

        WContainerWidget filterBar = new WContainerWidget();
        filterBar.setMargin(8, Side.Top);
        filterBar.addWidget(new WText("Find ", TextFormat.Plain));
        filter.setPlaceholderText("name, version or vendor");
        filter.setAttributeValue("style", "width: 260px; display: inline-block;");
        filter.keyWentUp().addListener(this, this::showPackages);
        filterBar.addWidget(filter);
        for (WCheckBox kind : List.of(showOnlyHere, showOnlyThere, showDifferent))
        {
            kind.setChecked(true);
            kind.setMargin(10, Side.Left);
            kind.checked().addListener(this, this::showPackages);
            kind.unChecked().addListener(this, this::showPackages);
            kinds.addWidget(kind);
        }
        kinds.setInline(true);
        filterBar.addWidget(kinds);
        addWidget(filterBar);

        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap;");
        addWidget(message);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 8px;");
        addWidget(heading);
        checkedText.setInline(false);
        checkedText.setAttributeValue("style", "margin: 4px 0; color: #6c757d;");
        addWidget(checkedText);
        WContainerWidget tableBox = new WContainerWidget();
        tableBox.setAttributeValue("style", "max-height: 640px; overflow: auto; border: 1px solid #ddd;");
        table.setAttributeValue("style", "width: 100%; border-collapse: collapse; font-size: 13px;");
        tableBox.addWidget(table);
        addWidget(tableBox);
    }

    private PackageService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getPackageService();
    }

    public void setClient(String clientID)
    {
        if (clientID.equals(this.clientID) == false)
        {
            packages = null;
            otherPackages = null;
            differences = null;
            checked.clear();
            message.setText("");
        }
        this.clientID = clientID;
    }

    /** the last list read (read now if there's none), and the other clients to compare with */
    public void load()
    {
        try
        {
            String current = otherClient.getCount() == 0 ? null : otherClient.getCurrentText().toString();
            otherClient.clear();
            List<String> others = new ArrayList<String>();
            for (String other : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listClients())
            {
                if (other.equals(clientID) == false)
                {
                    others.add(other);
                    otherClient.addItem(other);
                }
            }
            if (current != null && others.contains(current))
            {
                otherClient.setCurrentIndex(others.indexOf(current));
            }
            if (packages == null)
            {
                packages = service().latest(clientID);
            }
            showPackages();
        }
        catch (Exception exception)
        {
            fail("Couldn't load the packages", exception);
        }
    }

    private void readNow()
    {
        try
        {
            packages = service().refresh(clientID);
            message.setText("");
            if (differences != null && otherPackages != null)
            {
                differences = service().compare(packages, otherPackages);
            }
            showPackages();
        }
        catch (Exception exception)
        {
            fail("Couldn't read " + clientID + "'s packages", exception);
        }
    }

    private void compare()
    {
        try
        {
            if (packages == null)
            {
                packages = service().refresh(clientID);
            }
            //the other side as it is now
            otherPackages = service().refresh(otherClient.getCurrentText().toString());
            differences = service().compare(packages, otherPackages);
            checked.clear();
            message.setText("");
            showPackages();
        }
        catch (Exception exception)
        {
            fail("Couldn't compare", exception);
        }
    }

    private void fail(String what, Exception exception)
    {
        if (exception instanceof IllegalArgumentException == false && exception instanceof IllegalStateException == false && exception instanceof SecurityException == false && exception instanceof java.util.concurrent.TimeoutException == false)
        {
            CapoApplication.logger.log(Level.WARNING, what, exception);
        }
        message.setText(what + ": " + exception.getMessage());
        message.setAttributeValue("style", "font-weight: bold; margin-top: 8px; white-space: pre-wrap; color: #a94442;");
    }

    // ===================================== showing them =====================================

    private void showPackages()
    {
        table.clear();
        kinds.setHidden(differences == null);
        checkedText.setHidden(differences == null);
        if (packages == null)
        {
            status.setText(clientID + ": not read yet.");
            heading.setText("");
            return;
        }
        status.setText(clientID + ": " + String.format("%,d", packages.packages.size()) + " packages (" + packages.manager + "), read " + when(packages.id) + ".");
        if (differences == null)
        {
            showList();
        }
        else
        {
            showDifferences();
        }
    }

    private boolean matches(String text)
    {
        String find = filter.getText().trim().toLowerCase();
        return find.isEmpty() || text.toLowerCase().contains(find);
    }

    private void showList()
    {
        List<InstalledPackage> shown = new ArrayList<InstalledPackage>();
        for (InstalledPackage installed : packages.packages)
        {
            if (matches(installed.name + " " + installed.evr() + " " + installed.vendor + " " + installed.summary))
            {
                shown.add(installed);
            }
        }
        heading.setText(String.format("%,d", shown.size()) + (shown.size() == packages.packages.size() ? " packages" : " of " + String.format("%,d", packages.packages.size()) + " packages"));
        header("Package", "Version", "Arch", "Vendor", "Installed", "Summary");
        int row = 1;
        for (InstalledPackage installed : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            cells(row, null, installed.name, installed.evr(), installed.arch, installed.vendor, installed.installTime == 0 ? "" : new SimpleDateFormat("yyyy-MM-dd").format(new Date(installed.installTime * 1000)), installed.summary);
            row++;
        }
    }

    private void showDifferences()
    {
        List<PackageDifference> shown = new ArrayList<PackageDifference>();
        int onlyHere = 0;
        int onlyThere = 0;
        int different = 0;
        for (PackageDifference difference : differences)
        {
            switch (difference.kind)
            {
                case onlyLeft:
                    onlyHere++;
                    break;
                case onlyRight:
                    onlyThere++;
                    break;
                default:
                    different++;
            }
            boolean kindShown = (difference.kind == PackageDifference.Kind.onlyLeft && showOnlyHere.isChecked()) || (difference.kind == PackageDifference.Kind.onlyRight && showOnlyThere.isChecked())
                    || (difference.kind == PackageDifference.Kind.differentVersion && showDifferent.isChecked());
            if (kindShown && matches(difference.key + " " + versions(difference.left) + " " + versions(difference.right)))
            {
                shown.add(difference);
            }
        }
        String other = otherPackages.clientID;
        int same = packages.byKey().size() - onlyHere - different;
        heading.setText(clientID + " compared with " + other + " (read " + when(otherPackages.id) + "): " + String.format("%,d the same, %,d only here, %,d only on %s, %,d in different versions", same, onlyHere, onlyThere, other, different)
                + (shown.size() == differences.size() ? "" : String.format(" - %,d shown", shown.size())));
        updateChecked();
        WCheckBox all = new WCheckBox();
        all.setToolTip("Check every package shown");
        all.setChecked(shown.isEmpty() == false && shown.stream().allMatch(difference -> checked.contains(difference.key)));
        eu.webtoolkit.jwt.Signal.Listener allToggled = () -> {
            for (PackageDifference difference : shown)
            {
                if (all.isChecked())
                {
                    checked.add(difference.key);
                }
                else
                {
                    checked.remove(difference.key);
                }
            }
            showPackages();
        };
        all.checked().addListener(this, allToggled);
        all.unChecked().addListener(this, allToggled);
        header("", "Package", "Here (" + clientID + ")", "On " + other, "");
        table.getElementAt(0, 0).clear();
        table.getElementAt(0, 0).addWidget(all);
        int row = 1;
        for (PackageDifference difference : shown.subList(0, Math.min(shown.size(), MAXIMUM_ROWS)))
        {
            WCheckBox check = new WCheckBox();
            check.setChecked(checked.contains(difference.key));
            eu.webtoolkit.jwt.Signal.Listener toggled = () -> {
                if (check.isChecked())
                {
                    checked.add(difference.key);
                }
                else
                {
                    checked.remove(difference.key);
                }
                updateChecked();
            };
            check.checked().addListener(this, toggled);
            check.unChecked().addListener(this, toggled);
            String kind = difference.kind == PackageDifference.Kind.onlyLeft ? "only here" : difference.kind == PackageDifference.Kind.onlyRight ? "only on " + other : "different version";
            cells(row, check, difference.key, versions(difference.left), versions(difference.right), kind);
            row++;
        }
    }

    private void updateChecked()
    {
        checkedText.setText(checked.size() + " checked - next: install, remove or align them on " + (otherPackages == null ? "the other client" : otherPackages.clientID) + " (exact versions).");
    }

    private String versions(List<InstalledPackage> packages)
    {
        List<String> versions = new ArrayList<String>();
        for (InstalledPackage installed : packages)
        {
            versions.add(installed.evr());
        }
        return versions.isEmpty() ? "-" : String.join(", ", versions);
    }

    private void header(String... headers)
    {
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
            table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; position: sticky; top: 0; text-align: left; z-index: 1;");
        }
    }

    /** a striped row: a checkbox first, if there is one, then text */
    private void cells(int row, WCheckBox check, String... texts)
    {
        String background = row % 2 == 0 ? "#f4f6f8" : "#ffffff";
        int column = 0;
        if (check != null)
        {
            table.getElementAt(row, column).addWidget(check);
            table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";");
            column++;
        }
        for (String text : texts)
        {
            table.getElementAt(row, column).addWidget(new WText(text, TextFormat.Plain));
            table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee; background: " + background + ";" + (column == texts.length - 1 + (check == null ? 0 : 1) ? "" : " white-space: nowrap;"));
            column++;
        }
    }

    /** "20261217-064500" -> "2026-12-17 06:45" */
    private String when(String id)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new SimpleDateFormat("yyyyMMdd-HHmmss").parse(id));
        }
        catch (Exception exception)
        {
            return id;
        }
    }
}
