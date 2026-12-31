package com.delcyon.capo.webapp.widgets;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.logging.Level;

import com.delcyon.capo.CapoApplication;
import com.delcyon.capo.security.VaultService;
import com.delcyon.capo.server.CapoServer;

import eu.webtoolkit.jwt.EchoMode;
import eu.webtoolkit.jwt.Side;
import eu.webtoolkit.jwt.TextFormat;
import eu.webtoolkit.jwt.WApplication;
import eu.webtoolkit.jwt.WComboBox;
import eu.webtoolkit.jwt.WContainerWidget;
import eu.webtoolkit.jwt.WLineEdit;
import eu.webtoolkit.jwt.WPushButton;
import eu.webtoolkit.jwt.WTable;
import eu.webtoolkit.jwt.WText;
import eu.webtoolkit.jwt.WTextArea;

/**
 * Admin > Vault: secrets that are set and never shown again - a GRUB password, an account's SSH keys, anything a
 * task needs. The list says what's there (name, kind, who set it, when, a fingerprint), never what it is; setting one
 * again replaces it. Tasks use them as @@vault:name@@ (grub-password, ssh-keys).
 */
public class WVaultPanel extends WContainerWidget
{
    private final WText message = new WText();
    private final WContainerWidget tableBox = new WContainerWidget();
    private final WLineEdit name = new WLineEdit();
    private final WComboBox kind = new WComboBox();
    private final WLineEdit account = new WLineEdit();
    private final WLineEdit secret = new WLineEdit();
    private final WLineEdit again = new WLineEdit();
    private final WTextArea keys = new WTextArea();
    private final WLineEdit description = new WLineEdit();
    private final WContainerWidget accountRow = new WContainerWidget();
    private final WContainerWidget secretRow = new WContainerWidget();
    private final WContainerWidget keysRow = new WContainerWidget();

    public WVaultPanel()
    {
        setMargin(10);
        WText heading = new WText("Vault", TextFormat.Plain);
        heading.setInline(false);
        heading.setAttributeValue("style", "font-size: 1.4em; font-weight: bold; margin-bottom: 6px;");
        addWidget(heading);
        WText about = new WText("Secrets that are set here and never shown again - not to an admin, not through the API: only their names, who set them, when, and a fingerprint (the same value gives the same one). Setting one again replaces it. Tasks use them as @@vault:name@@ and the client gets the value in the step's environment, never in its command or its output: grub-password (the entry grub), ssh-keys (the entry ssh-<account>; left empty, that's its name). Setting them takes Library > Vault.", TextFormat.Plain);
        about.setInline(false);
        about.setMargin(8, Side.Bottom);
        addWidget(about);
        message.setInline(false);
        message.setAttributeValue("style", "font-weight: bold; margin-bottom: 8px;");
        addWidget(message);
        tableBox.setAttributeValue("style", "max-height: max(240px, calc(100vh - 560px)); overflow: auto; border: 1px solid #ddd; margin-bottom: 12px;");
        addWidget(tableBox);

        WText setHeading = new WText("Set an entry", TextFormat.Plain);
        setHeading.setInline(false);
        setHeading.setAttributeValue("style", "font-weight: bold; margin-bottom: 4px;");
        addWidget(setHeading);
        addWidget(row("Name", name, "grub, ssh-jeremiah..."));
        kind.addItem("grub-password");
        kind.addItem("ssh-keys");
        kind.addItem("secret");
        kind.changed().addListener(this, this::showKind);
        addWidget(row("Kind", kind, null));
        accountRow.addWidget(new WText("Account: "));
        account.setPlaceholderText("jeremiah");
        account.setWidth(new eu.webtoolkit.jwt.WLength(200));
        accountRow.addWidget(account);
        accountRow.setMargin(4, Side.Bottom);
        addWidget(accountRow);
        secret.setEchoMode(EchoMode.Password);
        secret.setWidth(new eu.webtoolkit.jwt.WLength(260));
        again.setEchoMode(EchoMode.Password);
        again.setWidth(new eu.webtoolkit.jwt.WLength(260));
        again.setMargin(6, Side.Left);
        again.setPlaceholderText("again");
        secretRow.addWidget(new WText("Value: "));
        secretRow.addWidget(secret);
        secretRow.addWidget(again);
        secretRow.setMargin(4, Side.Bottom);
        addWidget(secretRow);
        keys.setColumns(100);
        keys.setRows(5);
        keys.setPlaceholderText("ssh-ed25519 AAAA... someone@somewhere (one key a line)");
        keysRow.addWidget(new WText("Keys (authorized_keys lines):"));
        keysRow.addWidget(new eu.webtoolkit.jwt.WBreak());
        keysRow.addWidget(keys);
        keysRow.setMargin(4, Side.Bottom);
        addWidget(keysRow);
        addWidget(row("Description", description, "what it's for"));
        WPushButton set = new WPushButton("Set");
        set.clicked().addListener(this, this::set);
        addWidget(set);
        showKind();
        showEntries();
    }

    private WContainerWidget row(String label, eu.webtoolkit.jwt.WFormWidget field, String placeholder)
    {
        WContainerWidget row = new WContainerWidget();
        row.setMargin(4, Side.Bottom);
        row.addWidget(new WText(label + ": "));
        if (field instanceof WLineEdit line)
        {
            line.setPlaceholderText(placeholder == null ? "" : placeholder);
            line.setWidth(new eu.webtoolkit.jwt.WLength(label.equals("Description") ? 420 : 200));
        }
        row.addWidget(field);
        return row;
    }

    private void showKind()
    {
        String chosen = kind.getCurrentText().toString();
        accountRow.setHidden(chosen.equals("ssh-keys") == false);
        keysRow.setHidden(chosen.equals("ssh-keys") == false);
        secretRow.setHidden(chosen.equals("ssh-keys"));
        again.setHidden(chosen.equals("grub-password") == false);
        secret.setPlaceholderText(chosen.equals("grub-password") ? "GRUB's password (kept only as its hash)" : "the secret");
    }

    private VaultService vault() throws Exception
    {
        return ((CapoServer) CapoApplication.getApplication()).getVaultService();
    }

    private void showEntries()
    {
        tableBox.clear();
        try
        {
            WTable table = new WTable();
            table.setAttributeValue("style", "width: 100%; border-collapse: collapse;");
            String[] heads = { "Name", "Kind", "Account", "Set by", "When", "Fingerprint", "Description", "" };
            for (int column = 0; column < heads.length; column++)
            {
                table.getElementAt(0, column).addWidget(new WText(heads[column], TextFormat.Plain));
                table.getElementAt(0, column).setAttributeValue("style", "font-weight: bold; padding: 5px 8px; border-bottom: 2px solid #bbb; background: #f5f5f5; color: #333; position: sticky; top: 0; text-align: left; z-index: 1;");
            }
            int row = 1;
            for (VaultService.Entry entry : vault().list())
            {
                String[] cells = { entry.name(), entry.kind(), entry.account(), entry.by(), entry.at() == 0 ? "" : new SimpleDateFormat("yyyy-MM-dd HH:mm").format(new Date(entry.at())), entry.fingerprint(), entry.description() };
                for (int column = 0; column < cells.length; column++)
                {
                    table.getElementAt(row, column).addWidget(new WText(cells[column], TextFormat.Plain));
                    table.getElementAt(row, column).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee;");
                }
                WPushButton remove = new WPushButton("Take out");
                remove.setToolTip("Takes " + entry.name() + " out of the vault: tasks that use it stop with no value for it");
                remove.clicked().addListener(this, () -> {
                    if (remove.getText().toString().equals("Take out"))
                    {
                        remove.setText("Really take out " + entry.name() + "?");
                        remove.addStyleClass("btn-danger");
                        return;
                    }
                    try
                    {
                        vault().remove(entry.name(), actor());
                        message.setText("\u2714 took " + entry.name() + " out of the vault");
                    }
                    catch (Exception exception)
                    {
                        message.setText("\u2718 couldn't take " + entry.name() + " out: " + exception.getMessage());
                    }
                    showEntries();
                });
                table.getElementAt(row, 7).addWidget(remove);
                table.getElementAt(row, 7).setAttributeValue("style", "padding: 3px 8px; border-bottom: 1px solid #eee;");
                row++;
            }
            if (row == 1)
            {
                table.getElementAt(1, 0).addWidget(new WText("Nothing's in the vault yet.", TextFormat.Plain));
                table.getElementAt(1, 0).setColumnSpan(8);
                table.getElementAt(1, 0).setAttributeValue("style", "padding: 6px 8px; color: #555;");
            }
            tableBox.addWidget(table);
        }
        catch (Exception exception)
        {
            CapoApplication.logger.log(Level.WARNING, "Couldn't read the vault", exception);
            message.setText("Couldn't read the vault: " + exception.getMessage());
        }
    }

    private String actor()
    {
        return ((com.delcyon.capo.webapp.servlets.CapoWebApplication) WApplication.getInstance()).actor("web");
    }

    private void set()
    {
        String chosen = kind.getCurrentText().toString();
        String value = chosen.equals("ssh-keys") ? keys.getText() : secret.getText();
        if (chosen.equals("grub-password") && value.equals(again.getText()) == false)
        {
            message.setText("\u2718 the two passwords aren't the same");
            return;
        }
        try
        {
            VaultService.Entry entry = vault().set(name.getText().trim(), chosen, account.getText().trim(), value, description.getText().trim(), actor());
            message.setText("\u2714 set " + entry.name() + " (" + entry.kind() + (entry.account().isEmpty() ? "" : " for " + entry.account()) + "), fingerprint " + entry.fingerprint());
            name.setText("");
            account.setText("");
            description.setText("");
        }
        catch (Exception exception)
        {
            message.setText("\u2718 couldn't set it: " + exception.getMessage());
        }
        finally
        {
            //the value isn't kept on the page, set or not
            secret.setText("");
            again.setText("");
            keys.setText("");
        }
        showEntries();
    }
}
