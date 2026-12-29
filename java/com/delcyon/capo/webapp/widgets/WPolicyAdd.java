package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;

import com.delcyon.capo.resources.PolicyModule;
import com.delcyon.capo.resources.PolicyVocabulary;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLength;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * Adding to a module by picking, not typing: an allow rule (source and target from the policy's types and attributes
 * and the module's own, a class, then that class's permissions as boxes - nothing it hasn't), a type of its own (by
 * kind), a domain made permissive, a file label. Each is handed on as a change to the module; whoever holds it - the
 * library's editor, Trace's module box - applies it. Interfaces (macros) are added the way Trace finds them.
 */
public class WPolicyAdd extends WContainerWidget
{
    /** the classes asked for most, first in the list */
    private static final List<String> COMMON_CLASSES = List.of("file", "dir", "lnk_file", "sock_file", "fifo_file", "chr_file", "process", "capability", "tcp_socket", "udp_socket", "unix_stream_socket", "unix_dgram_socket", "netlink_route_socket");
    private static final String[] FILE_KINDS = { "", "--", "-d" };
    private static final String[] FILE_KIND_LABELS = { "files and directories", "files (--)", "directories (-d)" };

    private final Supplier<PolicyVocabulary> vocabulary;
    private final Supplier<Set<String>> ownTypes;
    private final Consumer<PolicyModule.Change> add;
    /** the client's interfaces with every word (null: none to search) */
    private final java.util.function.Function<String, List<com.delcyon.capo.resources.SelinuxService.Interface>> interfaces;
    /** the domain being written for: an interface's first argument */
    private final Supplier<String> domain;
    private final WText said = new WText("", TextFormat.Plain);

    /**
     * vocabulary: the policy it's for (null: not read yet - the pickers then take any name); ownTypes: the module's
     * own; add: what a finished form makes
     */
    public WPolicyAdd(Supplier<PolicyVocabulary> vocabulary, Supplier<Set<String>> ownTypes, Consumer<PolicyModule.Change> add, java.util.function.Function<String, List<com.delcyon.capo.resources.SelinuxService.Interface>> interfaces, Supplier<String> domain)
    {
        this.vocabulary = vocabulary;
        this.ownTypes = ownTypes;
        this.add = add;
        this.interfaces = interfaces;
        this.domain = domain;
        addWidget(section("+ Add a rule", this::ruleForm));
        addWidget(section("+ Call an interface (the reference policy's macros)", this::callForm));
        addWidget(section("+ Add a type", this::typeForm));
        addWidget(section("+ Label a path", this::labelForm));
        addWidget(section("+ Make a domain permissive", this::permissiveForm));
        said.setInline(false);
        addWidget(said);
    }

    /** a +/– link opening a form under it */
    private WContainerWidget section(String title, Supplier<WContainerWidget> form)
    {
        WContainerWidget box = new WContainerWidget();
        box.setMargin(3, Side.Top);
        WText toggle = new WText(title, TextFormat.Plain);
        toggle.setAttributeValue("style", "color: #337ab7; cursor: pointer; font-size: 13px;");
        WContainerWidget body = new WContainerWidget();
        body.setHidden(true);
        body.setAttributeValue("style", "margin: 4px 0 6px 16px; padding: 6px 8px; background: #f8f9fa; border: 1px solid #e3e3e3;");
        String name = title.substring(2);
        toggle.clicked().addListener(this, () -> {
            boolean opening = body.isHidden();
            if (opening && body.getCount() == 0)
            {
                body.addWidget(form.get());
            }
            body.setHidden(opening == false);
            toggle.setText((opening ? "\u2013 " : "+ ") + name);
        });
        box.addWidget(toggle);
        box.addWidget(body);
        return box;
    }

    // ===================================== rules =====================================

    private WContainerWidget ruleForm()
    {
        WContainerWidget form = new WContainerWidget();
        TypePicker source = new TypePicker("source - a domain", true);
        TypePicker target = new TypePicker("target - a type or attribute", true);
        WComboBox targetClass = new WComboBox();
        targetClass.setAttributeValue("style", "width: auto; display: inline-block;");
        WContainerWidget permissions = new WContainerWidget();
        permissions.setMargin(4, Side.Top);
        List<WCheckBox> boxes = new ArrayList<WCheckBox>();
        List<String> classes = classes();
        targetClass.addItem("(a class)");
        classes.forEach(targetClass::addItem);
        WLineEdit typedPermissions = new WLineEdit();
        typedPermissions.setPlaceholderText("permissions, spaces between (the policy isn't read, so any)");
        typedPermissions.setWidth(new WLength(320));
        Runnable showPermissions = () -> {
            permissions.clear();
            boxes.clear();
            String chosen = targetClass.getCurrentText().toString();
            PolicyVocabulary words = vocabulary.get();
            if (words == null)
            {
                permissions.addWidget(typedPermissions);
                return;
            }
            Set<String> has = words.classes.get(chosen);
            if (has == null)
            {
                return;
            }
            for (String permission : has)
            {
                WCheckBox box = new WCheckBox(permission);
                box.setMargin(10, Side.Right);
                boxes.add(box);
                permissions.addWidget(box);
            }
        };
        targetClass.changed().addListener(this, showPermissions::run);
        WCheckBox attribute = new WCheckBox("the target is an attribute: every type with it");
        attribute.setMargin(8, Side.Left);
        WPushButton addRule = new WPushButton("Add the rule");
        addRule.setMargin(6, Side.Top);
        addRule.clicked().addListener(this, () -> {
            List<String> chosen = new ArrayList<String>();
            boxes.stream().filter(WCheckBox::isChecked).forEach(box -> chosen.add(box.getText().toString()));
            if (boxes.isEmpty() && typedPermissions.getText().isBlank() == false)
            {
                chosen.addAll(List.of(typedPermissions.getText().trim().split("\\s+")));
            }
            if (source.value().isEmpty() || target.value().isEmpty() || targetClass.getCurrentIndex() <= 0 || chosen.isEmpty())
            {
                fail("A rule needs a source, a target, a class and at least one permission");
                return;
            }
            PolicyModule.Allow rule = new PolicyModule.Allow(source.value(), target.value(), targetClass.getCurrentText().toString(), chosen);
            PolicyVocabulary words = vocabulary.get();
            rule.onAttribute = attribute.isChecked() || words != null && words.attributes.containsKey(rule.target);
            PolicyModule.Change change = new PolicyModule.Change();
            change.rules.add(rule);
            hand(change, "Added " + rule.text());
            boxes.forEach(box -> box.setChecked(false));
        });
        form.addWidget(line("allow ", source, " ", target));
        WContainerWidget classRow = line(" : class ", targetClass, attribute);
        form.addWidget(classRow);
        form.addWidget(permissions);
        form.addWidget(addRule);
        showPermissions.run();
        return form;
    }

    /** the policy's classes, the common ones first; a few common ones when it isn't read */
    private List<String> classes()
    {
        PolicyVocabulary words = vocabulary.get();
        List<String> classes = new ArrayList<String>();
        for (String one : COMMON_CLASSES)
        {
            if (words == null || words.classes.containsKey(one))
            {
                classes.add(one);
            }
        }
        if (words != null)
        {
            words.classes.keySet().stream().filter(one -> classes.contains(one) == false).forEach(classes::add);
        }
        return classes;
    }

    // ===================================== interfaces =====================================

    private WContainerWidget callForm()
    {
        WContainerWidget form = new WContainerWidget();
        WLineEdit words = new WLineEdit();
        words.setPlaceholderText("words in its name or what it's for: read log files");
        words.setWidth(new WLength(300));
        WPushButton search = new WPushButton("Search");
        search.setMargin(6, Side.Left);
        WContainerWidget found = new WContainerWidget();
        found.setAttributeValue("style", "max-height: 260px; overflow: auto; margin-top: 4px;");
        WContainerWidget call = new WContainerWidget();
        Runnable find = () -> {
            found.clear();
            call.clear();
            if (words.getText().isBlank())
            {
                return;
            }
            List<com.delcyon.capo.resources.SelinuxService.Interface> matches;
            try
            {
                matches = interfaces.apply(words.getText().trim());
            }
            catch (Exception exception)
            {
                fail("Couldn't search the interfaces: " + exception.getMessage());
                return;
            }
            if (matches.isEmpty())
            {
                found.addWidget(new WText("No interface has all of: " + words.getText().trim(), TextFormat.Plain));
            }
            for (com.delcyon.capo.resources.SelinuxService.Interface one : matches.subList(0, Math.min(40, matches.size())))
            {
                WContainerWidget row = new WContainerWidget();
                row.setAttributeValue("style", "padding: 2px 0; border-bottom: 1px solid #eee; font-size: 12px;");
                WText name = new WText(one.name, TextFormat.Plain);
                name.setAttributeValue("style", "font-family: monospace; color: #337ab7; cursor: pointer; margin-right: 8px;");
                name.setToolTip("Use it: fill in its arguments");
                name.clicked().addListener(this, () -> fillCall(call, one));
                row.addWidget(name);
                row.addWidget(new WText((one.template ? "(a template: it declares types of its own) " : "") + one.summary, TextFormat.Plain));
                found.addWidget(row);
            }
            if (matches.size() > 40)
            {
                found.addWidget(new WText(matches.size() - 40 + " more: more words narrow it", TextFormat.Plain));
            }
        };
        search.clicked().addListener(this, find::run);
        words.enterPressed().addListener(this, find::run);
        form.addWidget(line(words, search));
        form.addWidget(found);
        form.addWidget(call);
        return form;
    }

    /** an interface's arguments to fill in - the first, the module's domain - and Add the call */
    private void fillCall(WContainerWidget call, com.delcyon.capo.resources.SelinuxService.Interface one)
    {
        call.clear();
        call.setAttributeValue("style", "margin-top: 6px;");
        List<WLineEdit> arguments = new ArrayList<WLineEdit>();
        WContainerWidget row = line(one.name + "(");
        List<String> params = one.params.isEmpty() ? List.of("domain") : one.params;
        for (int at = 0; at < params.size(); at++)
        {
            WLineEdit argument = new WLineEdit(at == 0 ? domain.get() : "");
            argument.setPlaceholderText(params.get(at).trim());
            argument.setWidth(new WLength(170));
            arguments.add(argument);
            if (at > 0)
            {
                row.addWidget(new WText(", ", TextFormat.Plain));
            }
            row.addWidget(argument);
        }
        row.addWidget(new WText(")", TextFormat.Plain));
        WPushButton addCall = new WPushButton("Add the call");
        addCall.setMargin(6, Side.Left);
        addCall.clicked().addListener(this, () -> {
            List<String> given = arguments.stream().map(argument -> argument.getText().trim()).filter(text -> text.isEmpty() == false).toList();
            PolicyModule.Change change = new PolicyModule.Change();
            change.calls.add(one.name + "(" + String.join(", ", given) + ")");
            hand(change, "Added " + change.calls.get(0));
        });
        row.addWidget(addCall);
        call.addWidget(row);
    }

    // ===================================== types, labels, permissive =====================================

    private WContainerWidget typeForm()
    {
        WContainerWidget form = new WContainerWidget();
        WLineEdit name = new WLineEdit();
        name.setPlaceholderText("its name, e.g. myapp_log_t");
        name.setWidth(new WLength(220));
        WComboBox kind = new WComboBox();
        kind.setAttributeValue("style", "width: auto; display: inline-block;");
        List<String> labels = List.of("plain (just the type)", "a file's (files_type)", "a log's (logging_log_file)", "a domain's (domain_type, role system_r)", "a program's (corecmd_executable_file)", "a port's (corenet_port)");
        labels.forEach(kind::addItem);
        WPushButton addType = new WPushButton("Add the type");
        addType.setMargin(6, Side.Left);
        addType.clicked().addListener(this, () -> {
            String typed = name.getText().trim();
            PolicyVocabulary words = vocabulary.get();
            if (words != null && words.knows(typed))
            {
                fail(typed + " is the policy's already: use it, don't declare it");
                return;
            }
            PolicyModule.Change change = new PolicyModule.Change();
            change.types.add(new PolicyModule.TypeDeclaration(typed, PolicyModule.TypeDeclaration.KINDS.get(Math.max(0, kind.getCurrentIndex()))));
            hand(change, "Added type " + typed);
            name.setText("");
        });
        form.addWidget(line("type ", name, " ", kind, addType));
        return form;
    }

    private WContainerWidget labelForm()
    {
        WContainerWidget form = new WContainerWidget();
        WLineEdit path = new WLineEdit();
        path.setPlaceholderText("/var/myapp(/.*)?");
        path.setWidth(new WLength(240));
        WComboBox kind = new WComboBox();
        kind.setAttributeValue("style", "width: auto; display: inline-block;");
        for (String label : FILE_KIND_LABELS)
        {
            kind.addItem(label);
        }
        TypePicker type = new TypePicker("its type", false);
        WCheckBox newType = new WCheckBox("a new file type (the module declares it)");
        newType.setMargin(8, Side.Left);
        WPushButton addLabel = new WPushButton("Add the label");
        addLabel.setMargin(6, Side.Top);
        addLabel.clicked().addListener(this, () -> {
            PolicyModule.FileContext label = new PolicyModule.FileContext(path.getText().trim(), FILE_KINDS[Math.max(0, kind.getCurrentIndex())], type.value(), newType.isChecked());
            PolicyModule.Change change = new PolicyModule.Change();
            change.labels.add(label);
            hand(change, "Labeled " + label.pattern + " " + label.type);
        });
        form.addWidget(line("path ", path, " ", kind));
        form.addWidget(line("labeled ", type, newType));
        form.addWidget(addLabel);
        return form;
    }

    private WContainerWidget permissiveForm()
    {
        WContainerWidget form = new WContainerWidget();
        TypePicker domain = new TypePicker("a domain", false);
        WPushButton make = new WPushButton("Make it permissive");
        make.setMargin(6, Side.Left);
        make.setToolTip("What it's denied is only logged - to be traced and allowed - not refused");
        make.clicked().addListener(this, () -> {
            PolicyModule.Change change = new PolicyModule.Change();
            change.permissive.add(domain.value());
            hand(change, domain.value() + " made permissive");
        });
        form.addWidget(line("permissive ", domain, make));
        return form;
    }

    private void hand(PolicyModule.Change change, String text)
    {
        try
        {
            add.accept(change);
            said.setText(text);
            said.setAttributeValue("style", "color: #3c763d; margin-top: 4px;");
        }
        catch (Exception exception)
        {
            fail(exception.getMessage());
        }
    }

    private void fail(String text)
    {
        said.setText(text);
        said.setAttributeValue("style", "color: #a94442; margin-top: 4px;");
    }

    private WContainerWidget line(Object... parts)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(3, Side.Top);
        for (Object part : parts)
        {
            row.addWidget(part instanceof String text ? new WText(text, TextFormat.Plain) : (eu.webtoolkit.jwt.WWidget) part);
        }
        return row;
    }

    /**
     * A type's name, typed or picked: as it's typed, the module's own types and the policy's types and attributes with
     * every word in their names are offered (attributes say how many types they cover); one picked fills it in
     */
    private class TypePicker extends WContainerWidget
    {
        private final WLineEdit edit = new WLineEdit();
        private final WContainerWidget offered = new WContainerWidget();

        TypePicker(String placeholder, boolean self)
        {
            setInline(true);
            edit.setPlaceholderText(placeholder);
            edit.setWidth(new WLength(240));
            addWidget(edit);
            offered.setAttributeValue("style", "position: absolute; z-index: 20; background: white; border: 1px solid #ccc; max-height: 220px; overflow: auto; font-size: 12px; min-width: 240px;");
            offered.setHidden(true);
            setAttributeValue("style", "position: relative; display: inline-block;");
            addWidget(offered);
            edit.keyWentUp().addListener(this, () -> offer(edit.getText()));
            edit.blurred().addListener(this, () -> {
                //a click on an offer comes after the blur: hidden a moment later
                offered.doJavaScript("setTimeout(function(){ var e = " + offered.getJsRef() + "; if (e) e.style.display = 'none'; }, 300);");
            });
        }

        private void offer(String typed)
        {
            offered.clear();
            if (typed.trim().length() < 2)
            {
                offered.setHidden(true);
                return;
            }
            Set<String> names = new LinkedHashSet<String>();
            String lower = typed.toLowerCase().trim();
            ownTypes.get().stream().filter(name -> name.toLowerCase().contains(lower)).forEach(names::add);
            PolicyVocabulary words = vocabulary.get();
            if (words != null)
            {
                names.addAll(words.find(typed, 30));
            }
            for (String name : names)
            {
                String label = ownTypes.get().contains(name) ? name + " (this module's)" : words == null ? name : words.label(name);
                WText one = new WText(label, TextFormat.Plain);
                one.setInline(false);
                one.setAttributeValue("style", "padding: 2px 6px; cursor: pointer;");
                one.clicked().addListener(this, () -> {
                    edit.setText(name);
                    offered.setHidden(true);
                });
                offered.addWidget(one);
            }
            offered.setHidden(names.isEmpty());
            if (names.isEmpty() == false)
            {
                offered.doJavaScript(offered.getJsRef() + ".style.display = 'block';");
            }
        }

        String value()
        {
            return edit.getText().trim();
        }
    }
}
