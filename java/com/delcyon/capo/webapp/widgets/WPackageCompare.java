package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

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
 * One client's installed packages beside another's, on the Compare tab: what only one has and what they have in
 * different versions, from each one's last list read (read now when there's none, or asked). Making them match is
 * on the Packages tab.
 */
public class WPackageCompare extends WContainerWidget
{
    private static final String MUTED = "#6c757d";

    private String clientID;
    private final WComboBox other = new WComboBox();
    private final WCheckBox readNow = new WCheckBox("read both lists now");
    private final WPushButton compare = new WPushButton("Compare packages");
    private final WText message = new WText("", TextFormat.UnsafeXHTML);
    private final WContainerWidget filterBar = new WContainerWidget();
    private final Set<PackageDifference.Kind> shownKinds = new LinkedHashSet<PackageDifference.Kind>(List.of(PackageDifference.Kind.values()));
    private final List<WCheckBox> kindBoxes = new ArrayList<WCheckBox>();
    private final WLineEdit nameFilter = new WLineEdit();
    private final WContainerWidget tableBox = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(text -> message.setText(escape(text)));
    private List<PackageDifference> differences;
    private String comparedWith = "";

    public WPackageCompare()
    {
        addWidget(new WText("This client's installed packages beside another's: what only one of them has, and what they have in different versions. To make them match, use the Packages tab's Compare with.", TextFormat.Plain));
        WContainerWidget bar = new WContainerWidget();
        bar.setAttributeValue("style", "display: flex; align-items: center; gap: 8px; margin-top: 8px; flex-wrap: wrap;");
        bar.addWidget(new WText("With", TextFormat.Plain));
        other.setAttributeValue("style", "width: auto; display: inline-block;");
        bar.addWidget(other);
        readNow.setToolTip("Read both machines' lists from them first, rather than using the last ones read");
        bar.addWidget(readNow);
        compare.addStyleClass("btn-primary");
        compare.clicked().addListener(this, this::compare);
        bar.addWidget(compare);
        addWidget(bar);
        message.setInline(false);
        message.setAttributeValue("style", "margin-top: 8px;");
        addWidget(message);
        filterBar.setAttributeValue("style", "display: flex; align-items: center; gap: 14px; margin-top: 6px; flex-wrap: wrap;");
        filterBar.addWidget(spaced("Show"));
        for (PackageDifference.Kind kind : PackageDifference.Kind.values())
        {
            //a label from the start: one added to a box already shown doesn't appear
            WCheckBox box = new WCheckBox(kind.toString());
            box.setChecked(true);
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
        filterBar.addWidget(spaced("name"));
        nameFilter.setPlaceholderText("part of a name: kernel, python3");
        nameFilter.setAttributeValue("style", "width: 240px; display: inline-block;");
        nameFilter.textInput().addListener(this, this::showTable);
        filterBar.addWidget(nameFilter);
        filterBar.setHidden(true);
        addWidget(filterBar);
        tableBox.setMargin(6, Side.Top);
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
            differences = null;
            message.setText("");
            tableBox.clear();
            filterBar.setHidden(true);
        }
        this.clientID = clientID;
        try
        {
            String current = other.getCount() == 0 ? null : other.getCurrentText().toString();
            other.clear();
            List<String> others = new ArrayList<String>();
            for (String client : ((CapoServer) CapoApplication.getApplication()).getReleaseService().listVisibleClients())
            {
                if (client.equals(clientID) == false)
                {
                    others.add(client);
                    other.addItem(client);
                }
            }
            String chosen = current != null && others.contains(current) ? current : ((CapoServer) CapoApplication.getApplication()).getLikelyOtherClient(clientID);
            if (others.contains(chosen))
            {
                other.setCurrentIndex(others.indexOf(chosen));
            }
        }
        catch (Exception exception)
        {
            message.setText(escape("Couldn't list the clients: " + exception.getMessage()));
        }
    }

    private void compare()
    {
        if (other.getCurrentIndex() < 0)
        {
            return;
        }
        String mine = clientID;
        String theirs = other.getCurrentText().toString();
        boolean fresh = readNow.isChecked();
        busy.run(compare, (fresh ? "Reading " : "Comparing with ") + theirs, () -> {
            PackageList left = fresh ? service().refresh(mine) : service().latestOrRead(mine);
            PackageList right = fresh ? service().refresh(theirs) : service().latestOrRead(theirs);
            return new Object[] { left, right, service().compare(left, right) };
        }, (Object[] done) -> {
            PackageList left = (PackageList) done[0];
            PackageList right = (PackageList) done[1];
            @SuppressWarnings("unchecked")
            List<PackageDifference> found = (List<PackageDifference>) done[2];
            differences = found;
            comparedWith = theirs;
            message.setText("<b>" + escape(mine) + "</b>" + muted(" (" + left.packages.size() + " packages, " + left.manager + ", read " + read(left) + ")") + " beside <b>" + escape(theirs) + "</b>" + muted(" (" + right.packages.size() + " packages, " + right.manager + ", read " + read(right) + ")") + ": "
                    + (found.isEmpty() ? "the same packages, in the same versions." : found.size() + " differ."));
            filterBar.setHidden(found.isEmpty());
            showTable();
        }, exception -> message.setText(escape("Couldn't compare: " + exception.getMessage())));
    }

    private String read(PackageList list)
    {
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new SimpleDateFormat("yyyyMMdd-HHmmss").parse(list.id));
        }
        catch (Exception notADate)
        {
            return list.id;
        }
    }

    private String label(PackageDifference.Kind kind)
    {
        return switch (kind)
        {
            case onlyLeft -> "Only on " + clientID;
            case onlyRight -> "Only on " + comparedWith;
            default -> "Different versions";
        };
    }

    private void showTable()
    {
        tableBox.clear();
        if (differences == null)
        {
            return;
        }
        String name = nameFilter.getText().trim().toLowerCase();
        List<PackageDifference> named = differences.stream().filter(difference -> name.isEmpty() || difference.key.toLowerCase().contains(name)).collect(Collectors.toList());
        PackageDifference.Kind[] kinds = PackageDifference.Kind.values();
        for (int index = 0; index < kinds.length; index++)
        {
            PackageDifference.Kind kind = kinds[index];
            kindBoxes.get(index).setText(label(kind) + " (" + named.stream().filter(difference -> difference.kind == kind).count() + ")");
        }
        List<PackageDifference> shown = named.stream().filter(difference -> shownKinds.contains(difference.kind)).collect(Collectors.toList());
        if (shown.isEmpty())
        {
            return;
        }
        WTable table = new WTable();
        table.addStyleClass("table table-condensed table-striped");
        table.setHeaderCount(1);
        table.setAttributeValue("style", "font-size: 13px; max-width: 90em;");
        String[] headers = { "Package", clientID, comparedWith, "Summary" };
        for (int column = 0; column < headers.length; column++)
        {
            table.getElementAt(0, column).addWidget(new WText(headers[column], TextFormat.Plain));
        }
        int row = 1;
        for (PackageDifference difference : shown)
        {
            table.getElementAt(row, 0).addWidget(new WText(difference.key, TextFormat.Plain));
            table.getElementAt(row, 1).addWidget(new WText(versions(difference.left), TextFormat.Plain));
            table.getElementAt(row, 2).addWidget(new WText(versions(difference.right), TextFormat.Plain));
            List<InstalledPackage> any = difference.left.isEmpty() ? difference.right : difference.left;
            table.getElementAt(row, 3).addWidget(new WText(any.isEmpty() ? "" : any.get(0).summary, TextFormat.Plain));
            row++;
        }
        tableBox.addWidget(table);
    }

    private String versions(List<InstalledPackage> packages)
    {
        return packages.isEmpty() ? "\u2014" : packages.stream().map(InstalledPackage::evr).collect(Collectors.joining(", "));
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
