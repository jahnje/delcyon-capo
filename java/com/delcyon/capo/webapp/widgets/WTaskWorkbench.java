package com.delcyon.capo.webapp.widgets;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.server.CapoServer;
import com.delcyon.capo.tasks.Records;
import com.delcyon.capo.tasks.Records.Record;
import com.delcyon.capo.tasks.TaskService;
import com.delcyon.capo.tasks.TaskService.Run;
import com.delcyon.capo.tasks.TaskService.Task;

import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WCheckBox;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;
import eu.webtoolkit.jwt.WTimer;

/**
 * A task's workbench (on a task's file): what its output means. Get some output - run it on a client, take a recent
 * run's, or paste some - then make records of it: by a grammar (capo's BNF parser), a regex with named groups, or line
 * by line, then an XSLT stylesheet if wanted, dropping what isn't wanted. Preview shows the XML and the records as a
 * baseline would keep them; a rule (where, count, expect) is tried against them, and written out for a conformance
 * test. Save puts the records in the task; Baseline on a client starts tracking its results there.
 */
public class WTaskWorkbench extends WContainerWidget
{
    private static final String MUTED = "#666666";
    private static final String PASS = "#006c10";
    private static final String WARN = "#8a5d00";
    private static final String FAIL = "#dc3c3d";
    private static final String BOX = "font-family: monospace; font-size: 12px; width: 100%; max-width: 80em;";
    private static final int SHOWN = 300;

    private final WText title = new WText("", TextFormat.Plain);
    private final WText message = new WText("", TextFormat.UnsafeXHTML);
    private final WContainerWidget body = new WContainerWidget();
    private final BusyButtons busy = new BusyButtons(text -> message.setText(escape(text)));
    private final WTimer runTimer = new WTimer();
    private String taskName;
    //made again on each load
    private WComboBox clients;
    private WComboBox recentRuns;
    private final List<String> recentRunIDs = new ArrayList<String>();
    private WTextArea sample;
    private WComboBox parser;
    private WTextArea parserText;
    private WLineEdit skip;
    private WLineEdit key;
    private WLineEdit compare;
    private WCheckBox count;
    private WLineEdit step;
    private WLineEdit select;
    private WLineEdit severity;
    private WLineEdit every;
    private WTextArea drops;
    private WTextArea transform;
    private WContainerWidget preview;
    private WLineEdit where;
    private WLineEdit ruleCount;
    private WLineEdit expect;
    private WContainerWidget ruleResult;
    private WContainerWidget baselineBox;
    /** a run the client's policy denied: allow it there */
    private WContainerWidget allowBox = new WContainerWidget();
    private String watching;
    private String watchingClient;

    public WTaskWorkbench()
    {
        setMargin(14);
        title.setInline(false);
        title.setAttributeValue("style", "font-size: 1.3em; font-weight: 600; margin-bottom: 4px;");
        addWidget(title);
        WText introduction = new WText("What this task's output means. Get some output - run it on a client, take a recent run's, or paste some - then make records of it: a grammar (capo's BNF parser) or a regex with named groups or one record a line, then an XSLT stylesheet if you want one. Preview shows the XML and the records a baseline would keep. Try rules on them for conformance tests; Save puts the records in the task; Baseline on a client tracks its results there (Integrity, Task baselines).", TextFormat.Plain);
        introduction.setInline(false);
        introduction.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 10px; max-width: 80em;");
        addWidget(introduction);
        message.setInline(false);
        message.setAttributeValue("style", "margin: 6px 0;");
        addWidget(message);
        addWidget(body);
        runTimer.setInterval(java.time.Duration.ofMillis(1000));
        runTimer.timeout().addListener(this, this::follow);
    }

    private CapoServer server()
    {
        return (CapoServer) CapoApplication.getApplication();
    }

    private TaskService service()
    {
        return server().getTaskService();
    }

    /** the task shown when it's next loaded */
    public void setTask(String taskName)
    {
        if (taskName.equals(this.taskName) == false)
        {
            message.setText("");
            runTimer.stop();
            watching = null;
            sample = null;
        }
        this.taskName = taskName;
    }

    public void load()
    {
        String sampleText = sample == null ? "" : sample.getText();
        body.clear();
        title.setText("Workbench: " + taskName);
        try
        {
            Task task = service().getTask(taskName);
            if (task.problem.isEmpty() == false && task.records != null)
            {
                message.setText("<span style='color: " + FAIL + ";'>" + escape(taskName + " can't run: " + task.problem) + "</span>");
            }
            showOutput(sampleText);
            showRecords(task);
            showRules();
            showBaseline();
            if (sampleText.isBlank() == false)
            {
                preview();
            }
        }
        catch (Exception exception)
        {
            message.setText(escape("Couldn't read " + taskName + ": " + exception.getMessage()));
        }
    }

    // ===================================== its output =====================================

    private void showOutput(String sampleText) throws Exception
    {
        heading("1. Some output");
        WContainerWidget line = new WContainerWidget();
        line.setAttributeValue("style", "margin: 4px 0;");
        clients = new WComboBox();
        clients.setAttributeValue("style", "display: inline-block; width: auto; min-width: 16em; margin-right: 6px;");
        for (String clientID : server().getReleaseService().listClients())
        {
            String hostname = server().getReleaseService().getHostname(clientID);
            clients.addItem(clientID + (hostname.isEmpty() || hostname.equals(clientID) ? "" : " - " + hostname) + (server().getOnDemandService().isStandingBy(clientID) ? "" : " (not connected)"));
        }
        clients.changed().addListener(this, this::showRecentRuns);
        line.addWidget(new WText("Client: ", TextFormat.Plain));
        line.addWidget(clients);
        WPushButton run = new WPushButton("Run it there");
        run.setToolTip("Runs " + taskName + " on the client (its policy has to allow it) and takes what it wrote");
        run.clicked().addListener(this, () -> run(run));
        line.addWidget(run);
        recentRuns = new WComboBox();
        recentRuns.setAttributeValue("style", "display: inline-block; width: auto; min-width: 18em; margin: 0 6px 0 18px;");
        recentRuns.changed().addListener(this, this::takeRecentRun);
        line.addWidget(recentRuns);
        body.addWidget(line);
        sample = new WTextArea(sampleText);
        sample.setRows(10);
        sample.setPlaceholderText("What the step writes - run it, pick a recent run, or paste some here");
        sample.setAttributeValue("style", BOX + " white-space: pre; overflow: auto;");
        sample.setAttributeValue("spellcheck", "false");
        allowBox = new WContainerWidget();
        allowBox.setAttributeValue("style", "margin: 4px 0;");
        body.addWidget(allowBox);
        body.addWidget(sample);
        showRecentRuns();
    }

    private String chosenClient()
    {
        String text = clients == null || clients.getCurrentIndex() < 0 ? "" : clients.getCurrentText().toString();
        return text.isEmpty() ? null : text.replaceFirst("[ ].*$", "");
    }

    /** the client's recent runs of this task that finished, to take one's output */
    private void showRecentRuns()
    {
        recentRuns.clear();
        recentRunIDs.clear();
        recentRuns.addItem("or take a recent run's output...");
        recentRunIDs.add("");
        String clientID = chosenClient();
        if (clientID == null)
        {
            return;
        }
        try
        {
            for (Run run : service().listRuns(clientID, 60))
            {
                if (run.task.equals(taskName) && run.isFinished())
                {
                    recentRuns.addItem(new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date(run.started)) + " - " + run.status + " (" + run.by + ")");
                    recentRunIDs.add(run.id);
                }
            }
        }
        catch (Exception exception)
        {
            message.setText(escape("Couldn't list its runs: " + exception.getMessage()));
        }
    }

    private void takeRecentRun()
    {
        int index = recentRuns.getCurrentIndex();
        if (index <= 0)
        {
            return;
        }
        try
        {
            take(service().getRun(chosenClient(), recentRunIDs.get(index)));
        }
        catch (Exception exception)
        {
            message.setText(escape("Couldn't read it: " + exception.getMessage()));
        }
    }

    private void run(WPushButton button)
    {
        String clientID = chosenClient();
        if (clientID == null)
        {
            return;
        }
        String by = "workbench " + WApplication.getInstance().getEnvironment().getClientAddress();
        busy.run(button, "Starting " + taskName + " on " + clientID, () -> service().run(clientID, taskName, Map.of(), by), (Run run) -> {
            watching = run.id;
            watchingClient = clientID;
            message.setText(escape("Running " + taskName + " on " + clientID + "..."));
            follow();
            if (run.isFinished() == false)
            {
                runTimer.start();
            }
        }, exception -> message.setText(escape("Couldn't run it: " + exception.getMessage())));
    }

    private void follow()
    {
        if (watching == null)
        {
            runTimer.stop();
            return;
        }
        try
        {
            Run run = service().latest(watchingClient, watching);
            if (run == null)
            {
                return;
            }
            if (run.isFinished())
            {
                runTimer.stop();
                watching = null;
                take(run);
                showRecentRuns();
            }
            else
            {
                message.setText(escape("Running " + taskName + " on " + watchingClient + ": step " + (run.step + 1) + " of " + run.commands.size() + "..."));
            }
        }
        catch (Exception exception)
        {
            runTimer.stop();
            message.setText(escape("Couldn't follow it: " + exception.getMessage()));
        }
    }

    /** a run's output for the records' step into the sample, and a preview */
    private void take(Run run) throws Exception
    {
        int stepNumber = number(step.getText(), 0);
        String output = run.stepOutput(stepNumber);
        String how = run.status.equals("done") ? "<span style='color: " + PASS + ";'>\u2713 " : "<span style='color: " + (run.status.equals("denied") ? FAIL : WARN) + ";'>";
        message.setText(how + escape(taskName + " on " + run.clientID + " - " + run.status + (run.status.equals("failed") ? " (exit " + run.exit + ")" : "") + (run.message.isEmpty() ? "" : ": " + run.message)) + "</span>"
                + (output == null ? escape(" - it has no step " + (stepNumber == 0 ? "" : stepNumber) + " output") : muted(" - " + (stepNumber == 0 ? "the last step's" : "step " + stepNumber + "'s") + " output, " + output.lines().count() + " lines")));
        if (output != null)
        {
            sample.setText(output);
            preview();
        }
        allowBox.clear();
        if (run.status.equals("denied"))
        {
            String clientID = run.clientID;
            WPushButton allow = new WPushButton("Allow " + taskName + " on " + clientID);
            allow.setToolTip("Changes " + clientID + "'s policy so it may run " + taskName + " (where the server can't write it, its Tasks tab says what to run there)");
            allow.clicked().addListener(this, () -> busy.run(allow, "Changing its policy", () -> service().allow(clientID, taskName), (TaskService.Allowed allowed) -> {
                allowBox.clear();
                message.setText(allowed.written ? "<span style='color: " + PASS + ";'>\u2713 " + escape(allowed.message + " Run it again.") + "</span>"
                        : escape("The server can't write " + clientID + "'s policy (" + allowed.message + "): its Tasks tab shows the command to take the new one on the machine."));
            }, exception -> message.setText(escape("Couldn't change its policy: " + exception.getMessage()))));
            allowBox.addWidget(allow);
        }
    }

    // ===================================== making records =====================================

    private void showRecords(Task task) throws Exception
    {
        heading("2. Records");
        Element records = recordsElement();
        Records parsed = task.records;
        //rows of label and field, not a table: the site's tables are striped grey
        WContainerWidget table = new WContainerWidget();
        table.setAttributeValue("style", "max-width: 86em;");
        int row = 0;
        parser = new WComboBox();
        parser.addItem("One record a line (@line)");
        parser.addItem("Regex with named groups");
        parser.addItem("Grammar (BNF)");
        parser.setAttributeValue("style", "display: inline-block; width: auto;");
        parserText = new WTextArea();
        parserText.setRows(4);
        parserText.setAttributeValue("style", BOX);
        parserText.setAttributeValue("spellcheck", "false");
        skip = new WLineEdit();
        skip.setPlaceholderText("0");
        skip.setAttributeValue("style", "display: inline-block; width: 5em; margin-left: 12px;");
        skip.setToolTip("Lines to skip first (a header)");
        if (parsed != null && parsed.grammar != null)
        {
            parser.setCurrentIndex(2);
            parserText.setText(parsed.grammar);
        }
        else if (parsed != null && parsed.regex != null)
        {
            parser.setCurrentIndex(1);
            parserText.setText(parsed.regex);
            skip.setText(parsed.skip == 0 ? "" : parsed.skip + "");
        }
        parser.changed().addListener(this, this::showParserHelp);
        WContainerWidget parserLine = new WContainerWidget();
        parserLine.addWidget(parser);
        parserLine.addWidget(skip);
        WText parserHelp = new WText("", TextFormat.UnsafeXHTML);
        parserHelp.setObjectName("parser-help");
        parserHelp.setInline(false);
        parserHelp.setAttributeValue("style", "color: " + MUTED + "; margin: 2px 0;");
        parserLine.addWidget(parserHelp);
        parserLine.addWidget(parserText);
        row = row(table, row, "Parse by", parserLine);
        key = edit(records, "key", "user,program", "The fields that make a record the same one next time (comma separated). Records with the same key are one, with a count. Empty: all its fields.");
        row = row(table, row, "Key", key);
        compare = edit(records, "compare", "label", "The fields compared against the baseline. Empty: all but the key. Leave out what changes every run (a pid, a time).");
        row = row(table, row, "Compare", compare);
        count = new WCheckBox("a change in how many share a key is a change");
        count.setChecked(records == null || records.getAttribute("count").equals("false") == false);
        row = row(table, row, "Count", count);
        drops = new WTextArea(parsed == null ? "" : String.join("\n", parsed.drops));
        drops.setRows(2);
        drops.setPlaceholderText("starts-with(@arg, '[')     (an XPath 2.0 test on a record, one a line: records it's true of are left out)");
        drops.setAttributeValue("style", BOX);
        drops.setAttributeValue("spellcheck", "false");
        row = row(table, row, "Drop", drops);
        transform = new WTextArea(parsed == null || parsed.stylesheet == null ? "" : parsed.stylesheet.replaceFirst("^<\\?xml[^>]*\\?>\\s*", ""));
        transform.setRows(parsed != null && parsed.stylesheet != null ? 10 : 2);
        transform.setPlaceholderText("An XSLT 2.0 stylesheet (<xsl:stylesheet ...>) run over the XML above it: its result's root's children are the records");
        transform.setAttributeValue("style", BOX);
        transform.setAttributeValue("spellcheck", "false");
        WContainerWidget transformBox = new WContainerWidget();
        transformBox.addWidget(transform);
        WText starter = link("Start a stylesheet", "Puts in a stylesheet that copies each record, to change", () -> {
            transform.setText(STARTER_STYLESHEET);
            transform.setRows(10);
        });
        starter.setInline(false);
        starter.setHidden(transform.getText().isBlank() == false);
        transformBox.addWidget(starter);
        row = row(table, row, "Transform", transformBox);
        step = edit(records, "step", "last", "Which step's output (from 1); empty for the last step");
        step.setAttributeValue("style", "width: 6em;");
        select = edit(records, "select", "/*/*", "An XPath picking the records from the XML: the root's children when empty");
        severity = edit(records, "severity", "5000", "How serious a change is, 0-10000; 7000 and up is high");
        severity.setAttributeValue("style", "width: 7em;");
        every = edit(records, "every", "1d", "How often a client baselining it runs it again: 30m, 12h, 1d");
        every.setAttributeValue("style", "width: 7em;");
        WContainerWidget details = new WContainerWidget();
        for (Object[] each : new Object[][] { { "step ", step }, { " select ", select }, { " severity ", severity }, { " every ", every } })
        {
            details.addWidget(new WText((String) each[0], TextFormat.Plain));
            WLineEdit edit = (WLineEdit) each[1];
            if (edit != select)
            {
                edit.setAttributeValue("style", edit.getAttributeValue("style") + " display: inline-block;");
            }
            else
            {
                edit.setAttributeValue("style", "display: inline-block; width: 10em;");
            }
            details.addWidget(edit);
        }
        row = row(table, row, "Details", details);
        body.addWidget(table);
        showParserHelp();
        WContainerWidget buttons = new WContainerWidget();
        buttons.setAttributeValue("style", "margin: 6px 0;");
        WPushButton previewButton = new WPushButton("Preview");
        previewButton.addStyleClass("btn-primary");
        previewButton.setToolTip("Makes records of the output above, as they're set here");
        previewButton.clicked().addListener(this, this::preview);
        buttons.addWidget(previewButton);
        WPushButton save = new WPushButton("Save to " + taskName);
        save.setAttributeValue("style", "margin-left: 6px;");
        save.setToolTip("Puts these records in the task's file (the rest of it is kept as it is)");
        save.clicked().addListener(this, () -> {
            try
            {
                service().saveRecords(taskName, recordsXML());
                message.setText("<span style='color: " + PASS + ";'>\u2713 " + escape("Saved in " + taskName + ".") + "</span>");
            }
            catch (Exception exception)
            {
                message.setText("<span style='color: " + FAIL + ";'>" + escape("Couldn't save them: " + exception.getMessage()) + "</span>");
            }
        });
        buttons.addWidget(save);
        body.addWidget(buttons);
        preview = new WContainerWidget();
        body.addWidget(preview);
    }

    private void showParserHelp()
    {
        WText help = (WText) body.find("parser-help");
        skip.setHidden(parser.getCurrentIndex() != 1);
        parserText.setHidden(parser.getCurrentIndex() == 0);
        switch (parser.getCurrentIndex())
        {
            case 1:
                parserText.setPlaceholderText("^(?<protocol>\\S+)\\s+\\S+\\s+\\d+\\s+\\d+\\s+(?<address>\\S+):(?<port>\\d+)");
                help.setText(escape("A Java regular expression tried on each line: a line it matches is a record, each named group (?<name>...) a field. Lines it doesn't match are left out."));
                break;
            case 2:
                parserText.setPlaceholderText("Processes = Process+\nProcess = label user arg+ EOL");
                help.setText(escape("A grammar for capo's parser, one rule a line. Each word of a line is a token; a name that isn't a rule becomes an attribute holding its token (name+ takes the rest of the line); 'text' must be there; EOL ends a line. Each rule's match is an element named for it.") + " " + muted("Processes = Process+ / Process = label user arg+ EOL makes <Processes><Process label user arg/>..."));
                break;
            default:
                help.setText(escape("Each line is a record: <records><record line=\"...\"/>...</records> - a stylesheet can make more of it."));
        }
    }

    /** the records as they're set here, as XML for the task */
    private String recordsXML()
    {
        StringBuilder xml = new StringBuilder("<records");
        attribute(xml, "key", key.getText());
        attribute(xml, "compare", compare.getText());
        if (count.isChecked() == false)
        {
            attribute(xml, "count", "false");
        }
        attribute(xml, "step", step.getText());
        attribute(xml, "select", select.getText());
        attribute(xml, "severity", severity.getText());
        attribute(xml, "every", every.getText());
        xml.append(">\n");
        String text = parserText.getText().strip();
        if (parser.getCurrentIndex() == 2 && text.isEmpty() == false)
        {
            xml.append("    <grammar>").append(escapeXmlText(text)).append("</grammar>\n");
        }
        else if (parser.getCurrentIndex() == 1 && text.isEmpty() == false)
        {
            xml.append("    <regex").append(skip.getText().isBlank() ? "" : " skip=\"" + escape(skip.getText().strip()) + "\"").append(">").append(escapeXmlText(text)).append("</regex>\n");
        }
        if (transform.getText().isBlank() == false)
        {
            xml.append("    <transform>\n        ").append(transform.getText().strip().replace("\n", "\n        ")).append("\n    </transform>\n");
        }
        for (String drop : drops.getText().split("\n"))
        {
            if (drop.isBlank() == false)
            {
                xml.append("    <drop where=\"").append(escape(drop.strip())).append("\"/>\n");
            }
        }
        return xml.append("</records>").toString();
    }

    private void attribute(StringBuilder xml, String name, String value)
    {
        if (value != null && value.isBlank() == false)
        {
            xml.append(' ').append(name).append("=\"").append(escape(value.strip())).append('"');
        }
    }

    /** the records as they're set here */
    private Records records() throws Exception
    {
        javax.xml.parsers.DocumentBuilderFactory factory = javax.xml.parsers.DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        Document document;
        try
        {
            document = factory.newDocumentBuilder().parse(new java.io.ByteArrayInputStream(recordsXML().getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        }
        catch (org.xml.sax.SAXException exception)
        {
            throw new IllegalArgumentException("the stylesheet isn't XML: " + exception.getMessage());
        }
        return new Records(document.getDocumentElement());
    }

    private void preview()
    {
        preview.clear();
        try
        {
            Records records = records();
            long started = System.currentTimeMillis();
            Document parsed = records.parse(sample.getText());
            List<Record> list = records.records(parsed);
            Map<String, Record> byKey = records.byKey(list);
            long took = System.currentTimeMillis() - started;
            preview.addWidget(html("<div style='margin: 6px 0;'><b>" + list.size() + " records</b>" + escape(", " + byKey.size() + " keys") + muted(" (" + took + " ms)") + "</div>"));
            //the records as a baseline would keep them
            List<String> fields = new ArrayList<String>();
            for (Record record : byKey.values())
            {
                record.fields.keySet().stream().filter(field -> fields.contains(field) == false).forEach(fields::add);
            }
            WTable table = new WTable();
            table.addStyleClass("table table-condensed table-striped");
            table.setHeaderCount(1);
            table.setAttributeValue("style", "font-size: 12px; max-width: 80em;");
            table.getElementAt(0, 0).addWidget(new WText("Key", TextFormat.Plain));
            table.getElementAt(0, 1).addWidget(new WText("Count", TextFormat.Plain));
            for (int column = 0; column < fields.size(); column++)
            {
                String field = fields.get(column);
                boolean compared = records.compare.isEmpty() ? records.key.contains(field) == false : records.compare.contains(field);
                table.getElementAt(0, column + 2).addWidget(html(escape(field) + (compared ? " <span title='compared against the baseline' style='color: " + WARN + ";'>\u2022</span>" : "")));
            }
            int row = 1;
            for (Record record : byKey.values())
            {
                if (row > SHOWN)
                {
                    break;
                }
                table.getElementAt(row, 0).addWidget(new WText(record.key, TextFormat.Plain));
                table.getElementAt(row, 1).addWidget(new WText(record.count + "", TextFormat.Plain));
                for (int column = 0; column < fields.size(); column++)
                {
                    WText value = new WText(shorten(record.fields.getOrDefault(fields.get(column), ""), 120), TextFormat.Plain);
                    value.setToolTip(record.fields.getOrDefault(fields.get(column), ""));
                    table.getElementAt(row, column + 2).addWidget(value);
                }
                row++;
            }
            WContainerWidget scroll = new WContainerWidget();
            scroll.setAttributeValue("style", "max-height: 360px; overflow: auto; border: 1px solid #ddd;");
            scroll.addWidget(table);
            preview.addWidget(scroll);
            if (byKey.size() > SHOWN)
            {
                preview.addWidget(html(muted("The first " + SHOWN + " shown.")));
            }
            preview.addWidget(html("<div style='margin: 8px 0 2px 0; color: " + MUTED + ";'>" + escape("The XML records are made from - what select, drop, where and expect see:") + "</div>"));
            WText xml = new WText(shorten(xml(parsed), 20000), TextFormat.Plain);
            xml.setInline(false);
            xml.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 11px; max-height: 260px; overflow: auto; border: 1px solid #ddd; background: #f8f8f8; padding: 6px; max-width: 80em;");
            preview.addWidget(xml);
        }
        catch (Exception exception)
        {
            preview.addWidget(html("<div style='color: " + FAIL + ";'>" + escape("Couldn't make records: " + (exception.getMessage() == null ? exception.toString() : exception.getMessage())) + "</div>"));
        }
    }

    // ===================================== rules =====================================

    private void showRules()
    {
        heading("3. Rules (for conformance tests)");
        WText help = new WText("A conformance test's <task name=\"" + taskName + "\"> holds rules on these records: the records where picks (an XPath 2.0 test on each: @user = 'jetty', matches(@arg, 'jetty'), contains(@label, ':httpd_t:')), how many there should be (1, 0, 1+, 2-5), and what each should be (expect). Try one here, then copy it into a test.", TextFormat.Plain);
        help.setInline(false);
        help.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 4px; max-width: 80em;");
        body.addWidget(help);
        WContainerWidget line = new WContainerWidget();
        where = new WLineEdit();
        where.setPlaceholderText("where: @program = 'sshd'");
        where.setAttributeValue("style", "display: inline-block; width: 26em; margin-right: 6px; font-family: monospace;");
        ruleCount = new WLineEdit();
        ruleCount.setPlaceholderText("count: 1+");
        ruleCount.setAttributeValue("style", "display: inline-block; width: 7em; margin-right: 6px; font-family: monospace;");
        expect = new WLineEdit();
        expect.setPlaceholderText("expect: contains(@label, ':sshd_t:')");
        expect.setAttributeValue("style", "display: inline-block; width: 26em; margin-right: 6px; font-family: monospace;");
        WPushButton test = new WPushButton("Try it");
        test.clicked().addListener(this, this::tryRule);
        line.addWidget(where);
        line.addWidget(ruleCount);
        line.addWidget(expect);
        line.addWidget(test);
        body.addWidget(line);
        ruleResult = new WContainerWidget();
        body.addWidget(ruleResult);
    }

    private void tryRule()
    {
        ruleResult.clear();
        try
        {
            Records records = records();
            Document parsed = records.parse(sample.getText());
            StringBuilder observed = new StringBuilder();
            String problem = records.check(parsed, where.getText(), expect.getText(), ruleCount.getText(), observed);
            ruleResult.addWidget(html("<div style='margin: 6px 0;'>" + (problem == null ? "<b style='color: " + PASS + ";'>\u2713 holds</b>" : "<b style='color: " + FAIL + ";'>\u2717 " + escape(problem) + "</b>") + " " + muted(observed.toString()) + "</div>"));
            StringBuilder rule = new StringBuilder("<task name=\"" + taskName + "\">\n    <record");
            attribute(rule, "where", where.getText());
            attribute(rule, "count", ruleCount.getText());
            attribute(rule, "expect", expect.getText());
            rule.append("/>\n</task>");
            WText xml = new WText(rule.toString(), TextFormat.Plain);
            xml.setInline(false);
            xml.setToolTip("Copy it into a conformance test");
            xml.setAttributeValue("style", "white-space: pre; font-family: monospace; font-size: 12px; background: #f8f8f8; border: 1px solid #ddd; padding: 6px; user-select: all; max-width: 80em;");
            ruleResult.addWidget(xml);
        }
        catch (Exception exception)
        {
            ruleResult.addWidget(html("<div style='color: " + FAIL + ";'>" + escape(exception.getMessage() == null ? exception.toString() : exception.getMessage()) + "</div>"));
        }
    }

    // ===================================== baselines =====================================

    private void showBaseline()
    {
        heading("4. Baseline");
        WText help = new WText("Baselining " + taskName + " on a client runs it there now, and keeps its records as the baseline; it's run again every so often (every, above) and what's changed since - a record added, gone, or different in a compared field - waits in the client's Integrity tab, under Task baselines, to be approved. Save the records first.", TextFormat.Plain);
        help.setInline(false);
        help.setAttributeValue("style", "color: " + MUTED + "; margin-bottom: 4px; max-width: 80em;");
        body.addWidget(help);
        baselineBox = new WContainerWidget();
        WPushButton baseline = new WPushButton("Baseline on the client chosen above");
        baseline.clicked().addListener(this, () -> {
            String clientID = chosenClient();
            if (clientID == null)
            {
                return;
            }
            String by = "web " + WApplication.getInstance().getEnvironment().getClientAddress();
            busy.run(baseline, "Baselining " + taskName + " on " + clientID, () -> {
                server().getTaskBaselineService().start(clientID, taskName, by);
                return clientID;
            }, (String done) -> message.setText("<span style='color: " + PASS + ";'>\u2713 " + escape("Baselining " + taskName + " on " + done + ": it's running there now; its records become the baseline when it's done. See " + done + "'s Integrity tab.") + "</span>"),
                    exception -> message.setText("<span style='color: " + FAIL + ";'>" + escape("Couldn't baseline it: " + exception.getMessage()) + "</span>"));
        });
        baselineBox.addWidget(baseline);
        body.addWidget(baselineBox);
    }

    // ===================================== little things =====================================

    /** the task's own &lt;records&gt; element, for its attributes as written (null when it has none) */
    private Element recordsElement() throws Exception
    {
        Document document = service().readDocument(TaskService.TASKS + "/" + taskName + ".xml");
        if (document == null)
        {
            return null;
        }
        Node records = document.getDocumentElement().getElementsByTagName("records").item(0);
        return (Element) records;
    }

    private WLineEdit edit(Element records, String attribute, String placeholder, String tip)
    {
        WLineEdit edit = new WLineEdit(records == null ? "" : records.getAttribute(attribute));
        edit.setPlaceholderText(placeholder);
        edit.setToolTip(tip);
        edit.setAttributeValue("style", "width: 30em; font-family: monospace;");
        return edit;
    }

    private int row(WContainerWidget rows, int row, String label, eu.webtoolkit.jwt.WWidget widget)
    {
        WContainerWidget line = new WContainerWidget();
        line.setAttributeValue("style", "display: flex; gap: 8px; align-items: flex-start; margin: 6px 0;");
        WText name = new WText(label, TextFormat.Plain);
        name.setAttributeValue("style", "flex: 0 0 6.5em; font-weight: 600; padding-top: 4px;");
        line.addWidget(name);
        WContainerWidget field = new WContainerWidget();
        field.setAttributeValue("style", "flex: 1 1 auto; min-width: 0;");
        field.addWidget(widget);
        line.addWidget(field);
        rows.addWidget(line);
        return row + 1;
    }

    private void heading(String text)
    {
        WText heading = new WText(text, TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.1em; font-weight: 600; margin: 16px 0 4px 0;");
        body.addWidget(heading);
    }

    private String xml(Document document) throws Exception
    {
        javax.xml.transform.Transformer transformer = javax.xml.transform.TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(javax.xml.transform.OutputKeys.INDENT, "yes");
        transformer.setOutputProperty(javax.xml.transform.OutputKeys.OMIT_XML_DECLARATION, "yes");
        transformer.setOutputProperty("{http://xml.apache.org/xslt}indent-amount", "2");
        java.io.StringWriter writer = new java.io.StringWriter();
        transformer.transform(new javax.xml.transform.dom.DOMSource(document), new javax.xml.transform.stream.StreamResult(writer));
        return writer.toString();
    }

    private WText link(String label, String tip, Runnable action)
    {
        WText link = new WText(label, TextFormat.Plain);
        link.setAttributeValue("style", "color: #337ab7; cursor: pointer; text-decoration: underline; font-size: 12px;");
        link.setToolTip(tip);
        link.clicked().addListener(this, action::run);
        return link;
    }

    private WText html(String html)
    {
        return new WText(html, TextFormat.UnsafeXHTML);
    }

    private String muted(String text)
    {
        return "<span style='color: " + MUTED + ";'>" + escape(text) + "</span>";
    }

    private String shorten(String text, int length)
    {
        return text.length() <= length ? text : text.substring(0, length) + "...";
    }

    private int number(String text, int otherwise)
    {
        try
        {
            return text == null || text.isBlank() ? otherwise : Integer.parseInt(text.strip());
        }
        catch (NumberFormatException exception)
        {
            return otherwise;
        }
    }

    private String escape(String text)
    {
        return text == null ? "" : text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "&#39;").replace("\"", "&quot;");
    }

    private String escapeXmlText(String text)
    {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static final String STARTER_STYLESHEET = "<xsl:stylesheet xmlns:xsl=\"http://www.w3.org/1999/XSL/Transform\" version=\"2.0\">\n"
            + "    <xsl:template match=\"/\">\n"
            + "        <records>\n"
            + "            <xsl:for-each select=\"*/*\">\n"
            + "                <!-- each record: make its fields attributes -->\n"
            + "                <record>\n"
            + "                    <xsl:copy-of select=\"@*\"/>\n"
            + "                </record>\n"
            + "            </xsl:for-each>\n"
            + "        </records>\n"
            + "    </xsl:template>\n"
            + "</xsl:stylesheet>";
}
