package com.delcyon.capo.webapp.widgets;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.resources.PolicyModule;
import com.delcyon.capo.resources.PolicyVocabulary;
import com.delcyon.capo.resources.SelinuxService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WText;

/**
 * A module as what it says, not as text: its types, permissive domains, allow rules (each permission taken out on its
 * own), interface calls, other statements, file labels, and what it requires (worked out, not edited). Statements
 * are taken out with ×, and added by picking (WPolicyAdd) from the policy of the machine it's for - so a rule names
 * only types, classes and permissions that machine has. The module's text stays the one source: each change is made
 * to it (PolicyModule), and Edit as text shows it as it is. What changed since the library's version is shown as a
 * diff; what doesn't fit the machine's policy is listed before it's built.
 */
public class WPolicyEditor extends WContainerWidget implements NavLinks, ClientNames
{
    private final Supplier<String> te;
    private final Supplier<String> fc;
    private final BiConsumer<String, String> write;
    private final Supplier<String> clientID;
    /** the library's version of it: .te and .fc ({null, null}: not in the library) */
    private final Supplier<String[]> library;
    private final WText version = new WText("", TextFormat.Plain);
    private final WPushButton readPolicy = new WPushButton("Read the machine's policy");
    private final WText said = new WText("", TextFormat.Plain);
    private final BusyButtons busy = new BusyButtons(text -> say(text, "#8a6d3b"));
    private final WContainerWidget problems = new WContainerWidget();
    private final WContainerWidget listing = new WContainerWidget();
    private final WContainerWidget diff = new WContainerWidget();
    private final WText diffToggle = new WText("", TextFormat.Plain);
    private final WContainerWidget buildErrors = new WContainerWidget();
    private PolicyVocabulary vocabulary;
    private String vocabularyOf;
    private PolicyModule module;

    public WPolicyEditor(Supplier<String> te, Supplier<String> fc, BiConsumer<String, String> write, Supplier<String> clientID, Supplier<String[]> library)
    {
        this.te = te;
        this.fc = fc;
        this.write = write;
        this.clientID = clientID;
        this.library = library;
        setAttributeValue("style", "margin-top: 6px; font-size: 13px;");
        WContainerWidget bar = new WContainerWidget();
        version.setAttributeValue("style", "margin-right: 10px;");
        bar.addWidget(version);
        readPolicy.setToolTip("Its types, attributes, classes and their permissions (setools on the machine): what the pickers offer, and what the module's checked against");
        readPolicy.clicked().addListener(this, () -> readVocabulary(false));
        bar.addWidget(readPolicy);
        said.setMargin(8, Side.Left);
        bar.addWidget(said);
        addWidget(bar);
        problems.setMargin(4, Side.Top);
        addWidget(problems);
        buildErrors.setMargin(4, Side.Top);
        addWidget(buildErrors);
        listing.setAttributeValue("style", "margin-top: 6px; border: 1px solid #e3e3e3; background: white; padding: 4px 8px; max-height: max(260px, calc(100vh - 520px)); overflow: auto;");
        addWidget(listing);
        addWidget(new WPolicyAdd(() -> vocabulary, this::ownTypes, this::apply, this::searchInterfaces, this::domain));
        diffToggle.setAttributeValue("style", "color: #337ab7; cursor: pointer; display: block; margin-top: 6px;");
        diffToggle.clicked().addListener(this, () -> {
            diff.setHidden(diff.isHidden() == false);
            String label = diffToggle.getText().toString();
            diffToggle.setText((diff.isHidden() ? "+ " : "\u2013 ") + label.substring(2));
            showDiff();
        });
        addWidget(diffToggle);
        diff.setHidden(true);
        diff.setAttributeValue("style", "font-family: monospace; font-size: 12px; white-space: pre; background: #fafbfc; border: 1px solid #e3e3e3; padding: 4px 8px; max-height: 300px; overflow: auto;");
        addWidget(diff);
    }

    private SelinuxService service()
    {
        return ((CapoServer) CapoApplication.getApplication()).getSelinuxService();
    }

    /** shown again from the module's text, as it is now */
    public void refresh()
    {
        String client = clientID.get();
        if (client != null && client.equals(vocabularyOf) == false)
        {
            vocabulary = service().knownVocabulary(client);
            vocabularyOf = vocabulary == null ? null : client;
        }
        String source = te.get();
        String name = source.replaceAll("(?s)^.*?(policy_module\\(\\s*|module\\s+)([A-Za-z0-9_]+).*$", "$2");
        module = new PolicyModule(name.equals(source) ? "" : name, source, fc.get());
        String[] inLibrary = library.get();
        String libraryVersion = inLibrary[0] == null ? "" : new PolicyModule(module.name, inLibrary[0], inLibrary[1]).version();
        version.setText((module.name.isEmpty() ? "(no module line yet)" : module.name + " " + module.version()) + (inLibrary[0] == null ? " - not in the library" : " - the library's is " + libraryVersion + (libraryVersion.equals(module.version()) && changedFromLibrary() ? " (saving makes it the next version)" : "")) + "  \u00b7  " + (module.referenceStyle ? "the reference policy's style" : "a plain module"));
        readPolicy.setText(vocabulary == null ? "Read the machine's policy" : "Read it again");
        readPolicy.setToolTip(vocabulary == null ? "Its types, attributes, classes and their permissions (setools on the machine): what the pickers offer, and what the module's checked against" : "Read " + nameOf(client) + "'s policy again (read " + new java.text.SimpleDateFormat("HH:mm").format(new java.util.Date(vocabulary.read)) + ")");
        showProblems();
        showListing();
        boolean changed = changedFromLibrary();
        diffToggle.setText(inLibrary[0] == null ? "" : (diff.isHidden() ? "+ " : "\u2013 ") + (changed ? "What's changed from the library's" : "Nothing's changed from the library's"));
        diffToggle.setHidden(inLibrary[0] == null);
        showDiff();
    }

    /** what's changed from the library's, shown open */
    public void openDiff()
    {
        diff.setHidden(false);
        refresh();
        //below the listing: brought into view
        diff.doJavaScript("setTimeout(function() { var e = " + diff.getJsRef() + "; if (e) e.scrollIntoView({block: 'start', behavior: 'smooth'}); }, 300);");
    }

    private boolean changedFromLibrary()
    {
        String[] inLibrary = library.get();
        return inLibrary[0] != null && (inLibrary[0].equals(te.get()) == false || java.util.Objects.equals(blankAsNull(inLibrary[1]), blankAsNull(fc.get())) == false);
    }

    private String blankAsNull(String text)
    {
        return text == null || text.isBlank() ? null : text;
    }

    private void readVocabulary(boolean fresh)
    {
        String client = clientID.get();
        if (client == null)
        {
            return;
        }
        busy.run(readPolicy, "Reading the policy on the machine", () -> service().vocabulary(client, vocabulary != null || fresh), (PolicyVocabulary read) -> {
            vocabulary = read;
            vocabularyOf = client;
            say(read.types.size() + " types, " + read.attributes.size() + " attributes, " + read.classes.size() + " classes", "#3c763d");
            refresh();
        }, exception -> say("Couldn't read its policy: " + exception.getMessage(), "#a94442"));
    }

    // ===================================== what it says =====================================

    private void showProblems()
    {
        problems.clear();
        if (vocabulary == null)
        {
            return;
        }
        Set<String> known = null;
        String client = clientID.get();
        List<SelinuxService.Interface> interfaces = client == null ? null : service().knownInterfaces(client);
        if (interfaces != null)
        {
            known = new LinkedHashSet<String>();
            for (SelinuxService.Interface one : interfaces)
            {
                known.add(one.name);
            }
        }
        List<String> found = module.check(vocabulary, known);
        if (found.isEmpty())
        {
            problems.addWidget(colored("Everything it names is in " + nameOf(client) + "'s policy.", "#3c763d"));
            return;
        }
        problems.addWidget(colored("What doesn't fit " + nameOf(client) + "'s policy (it won't build there):", "#a94442"));
        for (String problem : found)
        {
            problems.addWidget(colored("\u2022 " + problem, "#a94442"));
        }
    }

    /** what a build said, on the module's lines */
    public void showBuild(String output, boolean worked)
    {
        buildErrors.clear();
        if (worked || module == null)
        {
            return;
        }
        List<String> errors = module.buildErrors(output);
        for (String error : errors)
        {
            buildErrors.addWidget(colored("\u2022 " + error, "#a94442"));
        }
    }

    private void showListing()
    {
        listing.clear();
        List<PolicyModule.Statement> statements = module.statements();
        group("Types", statements, List.of("type", "typeattribute", "attribute", "role"));
        group("Permissive domains", statements, List.of("permissive"));
        group("Allow rules", statements, List.of("allow"));
        group("Interface calls", statements, List.of("call"));
        group("Other statements", statements, List.of("other"));
        heading("File labels (" + module.name + ".fc)");
        String[] fcLines = module.fc.split("\n", -1);
        boolean any = false;
        for (int line : module.removableFc())
        {
            any = true;
            int at = line;
            listing.addWidget(item(fcLines[line].trim().replaceAll("\\s+", "  "), "Take this label out", () -> {
                PolicyModule.Change change = new PolicyModule.Change();
                change.removeFc.add(at);
                taking(change);
            }));
        }
        if (any == false)
        {
            listing.addWidget(colored("none", "#6c757d"));
        }
        heading("Required from the policy (worked out from what it uses)");
        listing.addWidget(colored(module.requiredTypes.isEmpty() ? "none" : String.join("  ", module.requiredTypes), "#555"));
    }

    private void group(String title, List<PolicyModule.Statement> statements, List<String> kinds)
    {
        List<PolicyModule.Statement> these = statements.stream().filter(statement -> kinds.contains(statement.kind)).toList();
        if (these.isEmpty() && title.startsWith("Other"))
        {
            return;
        }
        heading(title + " (" + these.size() + ")");
        if (these.isEmpty())
        {
            listing.addWidget(colored("none", "#6c757d"));
        }
        for (PolicyModule.Statement statement : these)
        {
            int at = statement.line;
            Runnable remove = () -> {
                PolicyModule.Change change = new PolicyModule.Change();
                change.removeTe.add(at);
                taking(change);
            };
            if (statement.allow == null)
            {
                listing.addWidget(item(statement.text, "Take it out", remove));
                continue;
            }
            //a rule: each permission can go on its own
            PolicyModule.Allow allow = statement.allow;
            WContainerWidget row = item("allow " + allow.source + " " + (allow.target.equals(allow.source) ? "self" : allow.target) + ":" + allow.targetClass + " {", "Take the whole rule out", remove);
            listing.addWidget(row);
            for (String permission : allow.permissions)
            {
                WText chip = new WText(permission + " \u00d7", TextFormat.Plain);
                boolean unknown = vocabulary != null && vocabulary.unknownPermissions(allow.targetClass, List.of(permission)).isEmpty() == false;
                chip.setAttributeValue("style", "display: inline-block; margin: 0 0 0 4px; padding: 0 5px; border-radius: 3px; cursor: pointer; background: " + (unknown ? "#f2dede" : "#e8f0fe") + ";");
                chip.setToolTip(unknown ? allow.targetClass + " has no " + permission + " - take it out" : "Take " + permission + " out of the rule");
                chip.clicked().addListener(this, () -> {
                    PolicyModule.Change change = new PolicyModule.Change();
                    change.dropPermissions.put(at, Set.of(permission));
                    taking(change);
                });
                row.addWidget(chip);
            }
            row.addWidget(new WText(" };", TextFormat.Plain));
        }
    }

    private void heading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-weight: bold; margin-top: 6px; color: #333;");
        listing.addWidget(heading);
    }

    /** a statement: × takes it out */
    private WContainerWidget item(String text, String tip, Runnable remove)
    {
        WContainerWidget row = new WContainerWidget();
        row.setAttributeValue("style", "font-family: monospace; font-size: 12px; padding: 1px 0 1px 12px;");
        WText x = new WText("\u00d7", TextFormat.Plain);
        x.setAttributeValue("style", "color: #a94442; cursor: pointer; margin-right: 6px; font-weight: bold;");
        x.setToolTip(tip);
        x.clicked().addListener(this, remove::run);
        row.addWidget(x);
        row.addWidget(new WText(text, TextFormat.Plain));
        return row;
    }

    private void showDiff()
    {
        diff.clear();
        String[] inLibrary = library.get();
        if (diff.isHidden() || inLibrary[0] == null || module == null)
        {
            return;
        }
        StringBuilder shown = new StringBuilder();
        List<String> teDiff = module.diff(inLibrary[0], te.get(), 2);
        List<String> fcDiff = module.diff(inLibrary[1] == null ? "" : inLibrary[1], fc.get(), 2);
        if (teDiff.stream().anyMatch(line -> line.startsWith("+") || line.startsWith("-")))
        {
            shown.append(module.name).append(".te\n").append(String.join("\n", teDiff)).append("\n\n");
        }
        if (fcDiff.stream().anyMatch(line -> line.startsWith("+") || line.startsWith("-")))
        {
            shown.append(module.name).append(".fc\n").append(String.join("\n", fcDiff));
        }
        for (String line : (shown.length() == 0 ? "The same as the library's." : shown.toString()).split("\n"))
        {
            WText one = new WText(line.isEmpty() ? " " : line, TextFormat.Plain);
            one.setInline(false);
            one.setAttributeValue("style", line.startsWith("+") ? "background: #dff0d8;" : line.startsWith("-") ? "background: #f2dede;" : "");
            diff.addWidget(one);
        }
    }

    // ===================================== changing it =====================================

    /** the rules the library's module has that the one being written hasn't (by permission): what's been taken out */
    public List<PolicyModule.Allow> removedAllows()
    {
        String[] inLibrary = library.get();
        if (inLibrary[0] == null)
        {
            return List.of();
        }
        PolicyModule now = new PolicyModule("", te.get(), fc.get());
        List<PolicyModule.Allow> removed = new java.util.ArrayList<PolicyModule.Allow>();
        for (PolicyModule.Allow was : new PolicyModule("", inLibrary[0], inLibrary[1]).allows)
        {
            Set<String> gone = new java.util.TreeSet<String>(was.permissions);
            gone.removeAll(now.allowed(was.source, was.target, was.targetClass));
            if (gone.isEmpty() == false)
            {
                removed.add(new PolicyModule.Allow(was.source, was.target, was.targetClass, gone));
            }
        }
        return removed;
    }

    /** the module as it's written now */
    public PolicyModule module()
    {
        if (module == null)
        {
            refresh();
        }
        return module;
    }

    /** the change made to the module's text, and shown; refused (thrown) when it can't be made or changes nothing */
    public PolicyModule.Changed apply(PolicyModule.Change change)
    {
        if (module == null)
        {
            refresh();
        }
        change.bump = false;
        PolicyModule.Changed changed = module.apply(change);
        if (changed.te.equals(te.get()) && changed.fc.equals(fc.get()))
        {
            throw new IllegalArgumentException(changed.notes.isEmpty() ? "That changes nothing" : String.join("; ", changed.notes));
        }
        write.accept(changed.te, changed.fc);
        buildErrors.clear();
        refresh();
        say(changed.notes.isEmpty() ? "" : String.join("; ", changed.notes), "#8a6d3b");
        return changed;
    }

    /** a × pressed: what can't go (a type still used) is said, not thrown */
    private void taking(PolicyModule.Change change)
    {
        try
        {
            apply(change);
        }
        catch (Exception exception)
        {
            say(exception.getMessage(), "#a94442");
        }
    }

    private Set<String> ownTypes()
    {
        return module == null ? Set.of() : module.declaredTypes;
    }

    /** the module's domain: the first type it makes permissive, or that ends _t and isn't an exec's or a file's */
    private String domain()
    {
        if (module == null)
        {
            return "";
        }
        if (module.permissive.isEmpty() == false)
        {
            return module.permissive.iterator().next();
        }
        return module.declaredTypes.stream().filter(type -> type.endsWith("_t") && type.matches(".*_(exec|log|var|tmp|conf|etc|port|unit_file)_t") == false).findFirst().orElse("");
    }

    private List<SelinuxService.Interface> searchInterfaces(String words)
    {
        try
        {
            return service().searchInterfaces(clientID.get(), words);
        }
        catch (Exception exception)
        {
            throw new IllegalStateException(exception.getMessage(), exception);
        }
    }

    private WText colored(String text, String color)
    {
        WText shown = new WText(text, TextFormat.Plain);
        shown.setInline(false);
        shown.setAttributeValue("style", "color: " + color + ";");
        return shown;
    }

    private void say(String text, String color)
    {
        said.setText(text);
        said.setAttributeValue("style", "color: " + color + ";");
    }

}
