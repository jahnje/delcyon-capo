package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PolicyModule;
import com.delcyon.capo.resources.SelinuxService;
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
 * A change to a library module, made from what's found tracing: allow rules (the denials ticked), labels for paths (an
 * .fc line, with a file type of its own when it's new), and the domain a program or service starts in. Shows the lines
 * it adds; Check it builds on the machine, Save to library (a new version), Save and install here (pressed twice).
 */
public class WSelinuxModuleChange extends WContainerWidget implements ClientNames, NavLinks, HeadedTables
{
    private static final String[] KIND_LABELS = { "files and directories", "files (--)", "directories (-d)" };
    private static final String[] KINDS = { "", "--", "-d" };

    private final WComboBox module = new WComboBox();
    private final WText summary = new WText("", TextFormat.Plain);
    private final WContainerWidget pending = new WContainerWidget();
    private final WContainerWidget labelForm = new WContainerWidget();
    private final WLineEdit labelPath = new WLineEdit();
    private final WComboBox labelKind = new WComboBox();
    private final WLineEdit labelType = new WLineEdit();
    private final WCheckBox labelNew = new WCheckBox("a new type (the module declares it)");
    private final WContainerWidget startForm = new WContainerWidget();
    private final WLineEdit startProgram = new WLineEdit();
    private final WLineEdit startDomain = new WLineEdit();
    private final WLineEdit startExec = new WLineEdit();
    private final WLineEdit startedBy = new WLineEdit();
    private final WCheckBox startNew = new WCheckBox("a new domain (the module declares it; it starts permissive)");
    private final WText preview = new WText("", TextFormat.XHTML);
    private final WText message = new WText("", TextFormat.Plain);
    private final WPushButton check = new WPushButton("Check it builds");
    private final WPushButton save = new WPushButton("Save to library");
    private final WPushButton install = new WPushButton("Save and install here");
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    private final List<PolicyModule.Allow> rules = new ArrayList<PolicyModule.Allow>();
    private final List<PolicyModule.FileContext> labels = new ArrayList<PolicyModule.FileContext>();
    private final List<PolicyModule.StartDomain> starts = new ArrayList<PolicyModule.StartDomain>();
    private final List<String> modules = new ArrayList<String>();
    /** after it's installed: the trace again */
    private final Runnable installed;
    private String clientID;
    private PolicyModule.Changed changed;
    /** the label of the program the start form was opened for, where it's known */
    private String labeledNow = "";
    /** the catch-all type the label form was opened from */
    private String replaces = "";
    /** macros ticked in the tree, and those added here (found by searching) */
    private final List<String> tickedCalls = new ArrayList<String>();
    private final List<String> addedCalls = new ArrayList<String>();
    /** the domain being worked on: a macro's first argument */
    private String domain = "";
    private final WContainerWidget macroForm = new WContainerWidget();
    private final WLineEdit macroWords = new WLineEdit();
    private final WPushButton macroSearch = new WPushButton("Search");
    private final WContainerWidget macroResults = new WContainerWidget();
    private final WLineEdit macroCall = new WLineEdit();
    private final WText definition = new WText("", TextFormat.Plain);
    private final WContainerWidget definitionBox = new WContainerWidget();

    public WSelinuxModuleChange(Runnable installed)
    {
        this.installed = installed;
        setAttributeValue("style", "border: 1px solid #ddd; padding: 6px 10px; margin-top: 10px; background: #fafbfc;");
        WContainerWidget bar = new WContainerWidget();
        WText title = new WText("Change a module:", TextFormat.Plain);
        title.setAttributeValue("style", "font-weight: bold; margin-right: 6px;");
        bar.addWidget(title);
        module.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 12px;");
        module.setToolTip("The library module the rules, labels and domains go into");
        module.changed().addListener(this, this::recompute);
        bar.addWidget(module);
        WText labelLink = navLink("Label a path\u2026", "An .fc line: the type a path (a pattern) is labeled with - installing runs restorecon on it", () -> openLabel("", "", ""));
        labelLink.setMargin(12, Side.Right);
        bar.addWidget(labelLink);
        WText startLink = navLink("Start a program in a domain\u2026", "The domain a program or service runs in: its entry type, the program labeled with it, and the way in (systemd, or a transition from the domain that runs it)", () -> openStart("", "", "", "", false));
        startLink.setMargin(12, Side.Right);
        bar.addWidget(startLink);
        bar.addWidget(navLink("Find a macro\u2026", "Search the reference policy's interfaces (macros) by name or what they're for - ports, proc, signal - and call one", this::openMacro));
        addWidget(bar);
        summary.setInline(false);
        summary.setAttributeValue("style", "margin-top: 4px;");
        addWidget(summary);
        addWidget(pending);
        //label a path
        labelForm.setHidden(true);
        labelForm.setMargin(6, Side.Top);
        labelPath.setPlaceholderText("/var/ossec/logs(/.*)?");
        labelPath.setToolTip("The path, as an .fc pattern: (/.*)? for a directory and everything in it");
        labelPath.setAttributeValue("style", "width: 260px; display: inline-block; margin-right: 6px;");
        for (String kind : KIND_LABELS)
        {
            labelKind.addItem(kind);
        }
        labelKind.setAttributeValue("style", "width: auto; display: inline-block; margin-right: 6px;");
        labelType.setPlaceholderText("wazuh_log_t");
        labelType.setAttributeValue("style", "width: 180px; display: inline-block; margin-right: 6px;");
        WPushButton addLabel = new WPushButton("Add the label");
        addLabel.setMargin(6, Side.Left);
        addLabel.clicked().addListener(this, this::addLabel);
        labelForm.addWidget(closeLink("Close", () -> {
            labelForm.setHidden(true);
            recompute();
        }));
        for (eu.webtoolkit.jwt.WWidget widget : List.of(new WText("Label ", TextFormat.Plain), labelPath, labelKind, new WText(" as ", TextFormat.Plain), labelType, labelNew, addLabel))
        {
            labelForm.addWidget(widget);
        }
        addWidget(labelForm);
        //start a program in a domain
        startForm.setHidden(true);
        startForm.setMargin(6, Side.Top);
        startProgram.setPlaceholderText("/var/ossec/bin/wazuh-modulesd");
        startProgram.setAttributeValue("style", "width: 240px; display: inline-block; margin-right: 6px;");
        startDomain.setPlaceholderText("wazuh_modulesd_t");
        startDomain.setAttributeValue("style", "width: 170px; display: inline-block; margin-right: 6px;");
        startDomain.keyWentUp().addListener(this, () -> {
            String domain = startDomain.getText().trim();
            if (domain.endsWith("_t"))
            {
                startExec.setPlaceholderText(domain.substring(0, domain.length() - 2) + "_exec_t");
            }
        });
        startExec.setPlaceholderText("wazuh_modulesd_exec_t");
        startExec.setToolTip("The type the program is labeled with: the domain's way in (left empty: the domain's name with _exec_t)");
        startExec.setAttributeValue("style", "width: 190px; display: inline-block; margin-right: 6px;");
        startedBy.setPlaceholderText("started by: systemd");
        startedBy.setToolTip("The domain that runs it (wazuh_control_t), or empty: systemd starts it, as a service");
        startedBy.setAttributeValue("style", "width: 170px; display: inline-block; margin-right: 6px;");
        WPushButton addStart = new WPushButton("Add the domain");
        addStart.setMargin(6, Side.Left);
        addStart.clicked().addListener(this, this::addStart);
        startForm.addWidget(closeLink("Close", () -> {
            startForm.setHidden(true);
            recompute();
        }));
        for (eu.webtoolkit.jwt.WWidget widget : List.of(new WText("Start ", TextFormat.Plain), startProgram, new WText(" in ", TextFormat.Plain), startDomain, new WText(" by way of ", TextFormat.Plain), startExec, startedBy, startNew, addStart))
        {
            startForm.addWidget(widget);
        }
        addWidget(startForm);
        //find a macro: search the interfaces, call one
        macroForm.setHidden(true);
        macroForm.setMargin(6, Side.Top);
        macroForm.addWidget(closeLink("Close", () -> {
            macroForm.setHidden(true);
            recompute();
        }));
        macroWords.setPlaceholderText("words: read domains state, bind ports");
        macroWords.setToolTip("Interfaces whose name or summary has every word");
        macroWords.setAttributeValue("style", "width: 260px; display: inline-block; margin-right: 6px;");
        macroWords.enterPressed().addListener(this, this::searchMacros);
        macroSearch.clicked().addListener(this, this::searchMacros);
        macroCall.setPlaceholderText("domain_read_all_domains_state(wazuh_control_t)");
        macroCall.setToolTip("The call to add: its name, and its arguments (the domain first, usually)");
        macroCall.setAttributeValue("style", "width: 340px; display: inline-block; margin: 0 6px 0 18px;");
        WPushButton addMacro = new WPushButton("Add the macro");
        addMacro.clicked().addListener(this, this::addMacro);
        for (eu.webtoolkit.jwt.WWidget widget : List.of(new WText("Find ", TextFormat.Plain), macroWords, macroSearch, macroCall, addMacro))
        {
            macroForm.addWidget(widget);
        }
        macroResults.setAttributeValue("style", "max-height: 220px; overflow: auto; font-size: 12px; margin-top: 4px;");
        macroForm.addWidget(macroResults);
        addWidget(macroForm);
        //what a macro grants, as it's written
        definitionBox.setHidden(true);
        definitionBox.setAttributeValue("style", "margin-top: 6px; border: 1px solid #ddd; background: #fff; padding: 4px 6px;");
        definitionBox.addWidget(closeLink("Close", () -> definitionBox.setHidden(true)));
        definition.setInline(false);
        definition.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 11px; max-height: 260px; overflow: auto;");
        definitionBox.addWidget(definition);
        addWidget(definitionBox);
        preview.setInline(false);
        preview.setAttributeValue("style", "white-space: pre-wrap; font-family: monospace; font-size: 12px; max-height: 260px; overflow: auto; margin-top: 6px; border-top: 1px solid #ddd; padding-top: 4px;");
        addWidget(preview);
        WContainerWidget actions = new WContainerWidget();
        actions.setMargin(6, Side.Top);
        check.setToolTip("Build the module as it would be on the machine - nothing's installed");
        check.clicked().addListener(this, () -> build(false));
        save.setToolTip("Keep it in the library: a new version of each file it changes");
        save.clicked().addListener(this, this::save);
        install.addStyleClass("btn-primary");
        install.setToolTip("Save it to the library, then build it on the machine and install it (semodule -i, then restorecon on what its .fc labels) - press it twice");
        install.clicked().addListener(this, () -> build(true));
        for (WPushButton button : List.of(check, save, install))
        {
            button.setMargin(6, Side.Right);
            actions.addWidget(button);
        }
        addWidget(actions);
        message.setInline(false);
        addWidget(message);
        recompute();
    }

    private SelinuxService selinux()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    public void setClient(String clientID)
    {
        if (clientID != null && clientID.equals(this.clientID) == false)
        {
            this.clientID = clientID;
            labels.clear();
            starts.clear();
            addedCalls.clear();
            tickedCalls.clear();
            message.setText("");
            macroResults.clear();
            definitionBox.setHidden(true);
        }
    }

    /** the library's modules, the one for domain (wazuh_control for wazuh_control_t) chosen when it's there */
    public void loadModules(String domain)
    {
        String was = module.getCurrentIndex() >= 0 && module.getCurrentIndex() < modules.size() ? modules.get(module.getCurrentIndex()) : null;
        modules.clear();
        module.clear();
        try
        {
            selinux().library().forEach(one -> modules.add(one.name));
        }
        catch (Exception exception)
        {
            say("Couldn't read the library: " + exception.getMessage(), "#a94442");
        }
        modules.forEach(module::addItem);
        this.domain = domain == null ? "" : domain;
        String wanted = domain != null && domain.endsWith("_t") ? domain.substring(0, domain.length() - 2) : null;
        int at = modules.indexOf(was != null ? was : wanted);
        if (at < 0 && wanted != null)
        {
            at = modules.indexOf(wanted);
        }
        module.setCurrentIndex(Math.max(0, at));
        recompute();
    }

    /** the macros ticked in the tree */
    public void setCalls(List<String> calls)
    {
        tickedCalls.clear();
        tickedCalls.addAll(calls);
        recompute();
    }

    private void openMacro()
    {
        labelForm.setHidden(true);
        startForm.setHidden(true);
        macroForm.setHidden(false);
        setHidden(false);
        if (macroCall.getText().isEmpty() && domain.isEmpty() == false)
        {
            macroCall.setPlaceholderText("domain_read_all_domains_state(" + domain + ")");
        }
    }

    private void searchMacros()
    {
        String client = clientID;
        String words = macroWords.getText().trim();
        if (client == null || words.isEmpty())
        {
            return;
        }
        busy.run(macroSearch, "Searching " + nameOf(client) + "'s interfaces", () -> selinux().searchInterfaces(client, words), (List<SelinuxService.Interface> found) -> {
            macroResults.clear();
            if (found.isEmpty())
            {
                macroResults.addWidget(new WText("No interface has all of: " + words, TextFormat.Plain));
                return;
            }
            WTable table = headed();
            table.setAttributeValue("style", "width: 100%; border-collapse: collapse;");
            header(table, "Interface", "What it's for", "Its arguments", "");
            //inside a box that scrolls: its own header stays put
            int row = 1;
            for (SelinuxService.Interface one : found.subList(0, Math.min(60, found.size())))
            {
                WText name = new WText(one.name, TextFormat.Plain);
                name.setAttributeValue("style", "font-family: monospace;");
                table.getElementAt(row, 0).addWidget(name);
                table.getElementAt(row, 1).addWidget(new WText((one.template ? "(a template: it declares types of its own) " : "") + one.summary, TextFormat.Plain));
                table.getElementAt(row, 2).addWidget(new WText(String.join(", ", one.params), TextFormat.Plain));
                WText use = navLink("use it", "Put it in the call to add, " + (domain.isEmpty() ? "" : domain + " ") + "as its first argument", () -> macroCall.setText(one.name + "(" + (domain.isEmpty() ? "" : domain) + (one.params.size() > 1 ? ", \u2026" : "") + ")"));
                use.setMargin(8, Side.Right);
                table.getElementAt(row, 3).addWidget(use);
                table.getElementAt(row, 3).addWidget(navLink("what it grants\u2026", "The interface as it's written: its comment and its body", () -> showDefinition(one.name)));
                cells(table, row, 4);
                table.getElementAt(row, 3).setAttributeValue("style", table.getElementAt(row, 3).getAttributeValue("style") + " white-space: nowrap;");
                row++;
            }
            macroResults.addWidget(table);
            if (found.size() > 60)
            {
                macroResults.addWidget(new WText(found.size() - 60 + " more: more words narrow it", TextFormat.Plain));
            }
        }, exception -> say("Couldn't search the interfaces: " + exception.getMessage(), "#a94442"));
    }

    private void addMacro()
    {
        String call = macroCall.getText().trim();
        if (call.isEmpty())
        {
            return;
        }
        addedCalls.add(call);
        if (recompute() == false)
        {
            addedCalls.remove(addedCalls.size() - 1);
            return;
        }
        macroCall.setText("");
    }

    /** an interface as it's written, under the box */
    public void showDefinition(String name)
    {
        String client = clientID;
        if (client == null)
        {
            return;
        }
        setHidden(false);
        busy.run(macroSearch, "Reading " + name, () -> selinux().interfaceDefinition(client, name), (String text) -> {
            definition.setText(text);
            definitionBox.setHidden(false);
        }, exception -> say("Couldn't read " + name + ": " + exception.getMessage(), "#a94442"));
    }

    /** the rules from the denials ticked */
    public void setRules(List<PolicyModule.Allow> rules)
    {
        this.rules.clear();
        this.rules.addAll(rules);
        recompute();
    }

    public void openLabel(String path, String kind, String type)
    {
        openLabel(path, kind, type, "");
    }

    /** replaces: the catch-all type (var_t) the path has now - rules on it move to the new type */
    public void openLabel(String path, String kind, String type, String replaces)
    {
        this.replaces = replaces;
        startForm.setHidden(true);
        labelForm.setHidden(false);
        setHidden(false);
        labelPath.setText(path);
        labelKind.setCurrentIndex(Math.max(0, java.util.Arrays.asList(KINDS).indexOf(kind)));
        labelType.setText(type);
        //in place of a catch-all type: a type of its own, which the module declares
        labelNew.setChecked(type.isEmpty() || replaces.isEmpty() == false);
    }

    public void openStart(String program, String domain, String execType, String by, boolean newDomain)
    {
        openStart(program, domain, execType, by, newDomain, "");
    }

    /** labeledNow: the program's label now, so it isn't labeled again with what it has */
    public void openStart(String program, String domain, String execType, String by, boolean newDomain, String labeledNow)
    {
        this.labeledNow = labeledNow;
        labelForm.setHidden(true);
        startForm.setHidden(false);
        setHidden(false);
        startProgram.setText(program);
        startDomain.setText(domain);
        startExec.setText(execType);
        startedBy.setText(by);
        startNew.setChecked(newDomain);
    }

    private void addLabel()
    {
        PolicyModule.FileContext label = new PolicyModule.FileContext(labelPath.getText().trim(), KINDS[Math.max(0, labelKind.getCurrentIndex())], labelType.getText().trim(), labelNew.isChecked());
        label.replaces = replaces;
        labels.add(label);
        if (recompute() == false)
        {
            labels.remove(labels.size() - 1);
            return;
        }
        labelForm.setHidden(true);
    }

    private void addStart()
    {
        PolicyModule.StartDomain start = new PolicyModule.StartDomain();
        start.program = startProgram.getText().trim();
        start.domain = startDomain.getText().trim();
        String exec = startExec.getText().trim();
        start.execType = exec.isEmpty() && start.domain.endsWith("_t") ? start.domain.substring(0, start.domain.length() - 2) + "_exec_t" : exec;
        start.startedBy = startedBy.getText().trim();
        start.newDomain = startNew.isChecked();
        start.labeledNow = start.program.equals(startProgram.getText().trim()) ? labeledNow : "";
        starts.add(start);
        if (recompute() == false)
        {
            starts.remove(starts.size() - 1);
            return;
        }
        startForm.setHidden(true);
    }

    private String moduleName()
    {
        return module.getCurrentIndex() >= 0 && module.getCurrentIndex() < modules.size() ? modules.get(module.getCurrentIndex()) : null;
    }

    private PolicyModule.Change change()
    {
        PolicyModule.Change change = new PolicyModule.Change();
        change.rules.addAll(rules);
        change.labels.addAll(labels);
        change.domains.addAll(starts);
        tickedCalls.forEach(call -> {
            if (change.calls.contains(call) == false)
            {
                change.calls.add(call);
            }
        });
        addedCalls.forEach(call -> {
            if (change.calls.contains(call) == false)
            {
                change.calls.add(call);
            }
        });
        return change;
    }

    /** what's pending, and the module as it would be; false (and why, said) when the change can't be made */
    private boolean recompute()
    {
        pending.clear();
        changed = null;
        PolicyModule.Change change = change();
        setHidden(change.isEmpty() && labelForm.isHidden() && startForm.isHidden() && macroForm.isHidden() && definitionBox.isHidden() && message.getText().toString().isEmpty());
        summary.setText((rules.isEmpty() ? "No denials ticked" : rules.size() + " denial" + (rules.size() == 1 ? "" : "s") + " ticked: allowed by the rules below") + (tickedCalls.isEmpty() ? "" : "; " + tickedCalls.size() + " macro" + (tickedCalls.size() == 1 ? "" : "s") + " ticked") + ".");
        for (String call : addedCalls)
        {
            pending.addWidget(item("Call " + call, () -> addedCalls.remove(call)));
        }
        for (PolicyModule.FileContext label : labels)
        {
            pending.addWidget(item("Label " + label.pattern + (label.kind.isEmpty() ? "" : " (" + label.kind + ")") + " as " + label.type + (label.newType ? " (new)" : "") + (label.replaces.isEmpty() ? "" : ", in place of " + label.replaces + ": rules on " + label.replaces + " move to it"), () -> labels.remove(label)));
        }
        for (PolicyModule.StartDomain start : starts)
        {
            pending.addWidget(item("Start " + start.program + " in " + start.domain + (start.newDomain ? " (new, permissive)" : "") + " by way of " + start.execType + ", " + (start.startedBy.isEmpty() ? "started by systemd" : "run from " + start.startedBy), () -> starts.remove(start)));
        }
        String name = moduleName();
        boolean ready = name != null && change.isEmpty() == false;
        for (WPushButton button : List.of(check, save, install))
        {
            button.setDisabled(ready == false);
        }
        if (name == null)
        {
            preview.setText(modules.isEmpty() ? "The library has no modules: Library, Import from the machine (or + New module) first." : "");
            preview.setTextFormat(TextFormat.Plain);
            return change.isEmpty();
        }
        if (change.isEmpty())
        {
            preview.setText("");
            return true;
        }
        try
        {
            PolicyModule module = selinux().policyModule(name);
            changed = module.apply(change);
            //the module's own sources, as a diff of the library's version and what it would be
            StringBuilder text = new StringBuilder();
            diffOf(text, module, name + ".te", module.te, changed.te);
            diffOf(text, module, name + ".fc", module.fc, changed.fc);
            changed.moved.forEach(moved -> text.append("<div style=\"color: #6c757d;\">(").append(escaped(moved)).append(": the path is labeled so)</div>"));
            changed.notes.forEach(note -> text.append("<div style=\"color: #6c757d;\">(left out: ").append(escaped(note)).append(")</div>"));
            boolean nothing = changed.addedTe.isEmpty() && changed.addedFc.isEmpty() && changed.removedTe.isEmpty();
            preview.setTextFormat(nothing ? TextFormat.Plain : TextFormat.XHTML);
            preview.setText(nothing ? "Nothing to add: " + String.join("; ", changed.notes) : text.toString());
            if (changed.addedTe.isEmpty() && changed.addedFc.isEmpty() && changed.removedTe.isEmpty())
            {
                changed = null;
                for (WPushButton button : List.of(check, save, install))
                {
                    button.setDisabled(true);
                }
            }
            return true;
        }
        catch (Exception exception)
        {
            say(exception.getMessage(), "#a94442");
            return false;
        }
    }

    /** one source's diff: its name, then each line - added green, taken out red, around them a little of what's unchanged */
    private void diffOf(StringBuilder text, PolicyModule module, String file, String before, String after)
    {
        if (before.equals(after))
        {
            return;
        }
        text.append("<div style=\"font-weight: bold; margin-top: 4px;\">").append(escaped(file)).append(" (the library's, and as it would be)</div>");
        for (String line : module.diff(before, after, 2))
        {
            String style = line.startsWith("+") ? "background: #dff0d8; color: #2b542c;" : line.startsWith("-") ? "background: #f2dede; color: #843534;" : "color: #6c757d;";
            text.append("<div style=\"white-space: pre; ").append(style).append("\">").append(line.isEmpty() ? " " : escaped(line.startsWith("\u2026") ? line : line.charAt(0) + " " + line.substring(1))).append("</div>");
        }
    }

    private String escaped(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("`", "&#96;");
    }

    private WContainerWidget item(String text, Runnable remove)
    {
        WContainerWidget line = new WContainerWidget();
        line.addWidget(new WText("\u2022 " + text + " ", TextFormat.Plain));
        WText drop = iconLink("remove", "Take it out of the change", () -> {
            remove.run();
            recompute();
        });
        line.addWidget(drop);
        return line;
    }

    private void save()
    {
        String name = moduleName();
        PolicyModule.Changed now = changed;
        if (now == null)
        {
            return;
        }
        busy.run(save, "Saving " + name + " to the library", () -> {
            SelinuxService.LibraryModule was = selinux().libraryModule(name);
            return selinux().saveToLibrary(name, now.te, was.interfaceSource, now.fc);
        }, saved -> say("Saved " + name + " " + saved.version + " to the library (Library: history shows its versions).", "#3c763d"), exception -> say("Couldn't save it: " + exception.getMessage(), "#a94442"));
    }

    /** builds it on the machine; install: installed (pressed twice), then - only when it installed - saved to the library */
    private void build(boolean andInstall)
    {
        String name = moduleName();
        PolicyModule.Changed now = changed;
        String client = clientID;
        if (now == null || client == null)
        {
            return;
        }
        if (andInstall && install.getText().toString().startsWith("Really") == false)
        {
            install.setText("Really install " + name + " on " + nameOf(client) + "?");
            install.addStyleClass("btn-danger");
            eu.webtoolkit.jwt.WTimer timer = new eu.webtoolkit.jwt.WTimer();
            timer.setSingleShot(true);
            timer.setInterval(java.time.Duration.ofSeconds(8));
            timer.timeout().addListener(this, () -> {
                install.removeStyleClass("btn-danger");
                install.setText("Save and install here");
            });
            timer.start();
            return;
        }
        install.removeStyleClass("btn-danger");
        install.setText("Save and install here");
        WPushButton button = andInstall ? install : check;
        busy.run(button, (andInstall ? "Installing " : "Building ") + name + " on " + nameOf(client), () -> {
            SelinuxService.LibraryModule was = selinux().libraryModule(name);
            SelinuxService.Changed built = selinux().buildModule(client, name, now.te, was.interfaceSource, now.fc, andInstall);
            if (andInstall && built.worked())
            {
                selinux().saveToLibrary(name, now.te, was.interfaceSource, now.fc);
            }
            return built;
        }, (SelinuxService.Changed built) -> {
            String last = built.output.trim();
            last = last.length() > 1500 ? "\u2026" + last.substring(last.length() - 1500) : last;
            if (built.worked() && andInstall)
            {
                rules.clear();
                labels.clear();
                starts.clear();
                addedCalls.clear();
                tickedCalls.clear();
                say("Installed " + name + " on " + nameOf(client) + " (and saved to the library). Tracing again: what it allows now shows as allowed.\n" + last, "#3c763d");
                recompute();
                installed.run();
                return;
            }
            say((built.worked() ? "It builds on " + nameOf(client) + " (nothing installed).\n" : (andInstall ? "It didn't install (exit " + built.exit + "; the library is unchanged):\n" : "It doesn't build (exit " + built.exit + "):\n")) + last, built.worked() ? "#3c763d" : "#a94442");
        }, exception -> say("Couldn't " + (andInstall ? "install" : "build") + " it: " + exception.getMessage(), "#a94442"));
    }

    private void say(String text, String color)
    {
        message.setText(text);
        message.setAttributeValue("style", "font-weight: bold; margin-top: 6px; white-space: pre-wrap; font-size: 12px; max-height: 140px; overflow: auto; color: " + color + ";");
        if (text.isEmpty() == false)
        {
            setHidden(false);
        }
    }
}
