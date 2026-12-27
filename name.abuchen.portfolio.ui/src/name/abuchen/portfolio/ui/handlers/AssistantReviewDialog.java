package name.abuchen.portfolio.ui.handlers;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.SWTError;
import org.eclipse.swt.dnd.Clipboard;
import org.eclipse.swt.dnd.TextTransfer;
import org.eclipse.swt.dnd.Transfer;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.program.Program;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;
import org.eclipse.swt.widgets.Text;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Named;
import name.abuchen.portfolio.model.TransactionOwner;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.handlers.AssistantReview.Entry;
import name.abuchen.portfolio.ui.util.DatePicker;

final class AssistantReviewDialog extends Dialog
{
    private static final int COPY = IDialogConstants.CLIENT_ID;

    private final Client client;
    private final List<Entry> differences;
    private Table choices;
    private Label selection;
    private Button values;
    private Button isin;
    private Text preview;

    AssistantReviewDialog(Shell parent, Client client)
    {
        super(parent);
        this.client = client;
        this.differences = List.of();
    }

    AssistantReviewDialog(Shell parent, List<Entry> differences)
    {
        super(parent);
        this.client = null;
        this.differences = differences;
    }

    @Override
    protected boolean isResizable()
    {
        return true;
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(Messages.AssistantReviewTitle);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        var body = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.swtDefaults().margins(14, 12).spacing(8, 8).applyTo(body);

        var hint = new Label(body, SWT.WRAP);
        hint.setText(Messages.AssistantReviewHint);
        GridDataFactory.fillDefaults().grab(true, false).hint(700, SWT.DEFAULT).applyTo(hint);
        if (client != null)
            sources(body);
        else
            new Label(body, SWT.NONE).setText(Messages.AssistantReviewScalable);

        choices = new Table(body, SWT.CHECK | SWT.FULL_SELECTION | SWT.BORDER | SWT.V_SCROLL | SWT.H_SCROLL);
        GridDataFactory.fillDefaults().grab(true, true).hint(780, 160).applyTo(choices);
        choices.setHeaderVisible(true);
        choices.setLinesVisible(true);
        column(Messages.ColumnDate, 108, SWT.LEFT);
        column(Messages.ColumnTransactionType, 145, SWT.LEFT);
        column(Messages.ColumnStatus, 203, SWT.LEFT);
        column(Messages.ColumnISIN, 123, SWT.LEFT);
        column(Messages.ColumnAmount, 116, SWT.RIGHT);
        column(Messages.ColumnShares, 95, SWT.RIGHT);
        choices.addListener(SWT.Selection, e -> {
            if (e.detail == SWT.CHECK)
                update();
        });

        var options = row(body, 3);
        selection = new Label(options, SWT.NONE);
        GridDataFactory.fillDefaults().grab(true, false).align(SWT.FILL, SWT.CENTER).applyTo(selection);
        values = option(options, Messages.ColumnAmount + " / " + Messages.ColumnShares); //$NON-NLS-1$
        values.setEnabled(!DiscreetMode.isActive());
        isin = option(options, Messages.ColumnISIN);

        preview = new Text(body, SWT.BORDER | SWT.MULTI | SWT.READ_ONLY | SWT.WRAP | SWT.V_SCROLL);
        GridDataFactory.fillDefaults().grab(true, true).hint(780, 140).applyTo(preview);
        var links = row(body, 3);
        new Label(links, SWT.NONE).setText(Messages.MenuOpenSecurityOnSite);
        website(links, Messages.AssistantReviewChatGPT, "https://chatgpt.com/"); //$NON-NLS-1$
        website(links, Messages.AssistantReviewClaude, "https://claude.ai/new"); //$NON-NLS-1$
        return body;
    }

    private Composite row(Composite body, int columns)
    {
        var container = new Composite(body, SWT.NONE);
        GridLayoutFactory.fillDefaults().numColumns(columns).spacing(12, 4).applyTo(container);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(container);
        return container;
    }

    private void sources(Composite body)
    {
        var filters = row(body, 4);
        new Label(filters, SWT.NONE).setText(Messages.ColumnAccount + " / " + Messages.ColumnPortfolio); //$NON-NLS-1$
        var source = new Combo(filters, SWT.READ_ONLY | SWT.DROP_DOWN);
        GridDataFactory.fillDefaults().grab(true, false).hint(265, SWT.DEFAULT).applyTo(source);
        List<TransactionOwner<?>> owners = new ArrayList<>();
        var portfolios = client.getActivePortfolios();
        var accounts = client.getActiveAccounts();
        owners.addAll(portfolios);
        owners.addAll(accounts);
        sourceLabels(Messages.ColumnPortfolio, portfolios).forEach(source::add);
        sourceLabels(Messages.ColumnAccount, accounts).forEach(source::add);
        new Label(filters, SWT.NONE).setText(Messages.ScalableSince);
        var since = new DatePicker(filters);
        since.setSelection(LocalDate.now().minusDays(30));
        Runnable refresh = () -> {
            int index = source.getSelectionIndex();
            var owner = index < 0 ? null : owners.get(index);
            show(AssistantReview.transactions(owner, since.getSelection(), LocalDate.now()));
        };
        source.addListener(SWT.Selection, e -> refresh.run());
        since.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> refresh.run()));
    }

    @SuppressWarnings("nls")
    static <T extends Named & TransactionOwner<?>> List<String> sourceLabels(String category, List<T> owners)
    {
        var names = owners.stream().map(owner -> category + " · " + owner.getName()).toList();
        var used = new HashSet<>(names);
        var labels = new ArrayList<String>();
        for (int i = 0; i < owners.size(); i++)
        {
            String name = names.get(i);
            String label = name;
            if (names.indexOf(name) != names.lastIndexOf(name))
            {
                var id = owners.get(i).getUUID();
                var suffix = id.substring(0, Math.min(8, id.length()));
                label = name + " (" + suffix + ")";
                int n = 1;
                while (!used.add(label))
                    label = name + " (" + suffix + "-" + ++n + ")";
            }
            labels.add(label);
        }
        return labels;
    }

    private void column(String label, int width, int alignment)
    {
        var column = new TableColumn(choices, alignment);
        column.setText(label);
        column.pack();
        column.setWidth(Math.max(width, column.getWidth()));
    }

    private Button option(Composite parent, String label)
    {
        var button = new Button(parent, SWT.CHECK);
        button.setText(label);
        button.addListener(SWT.Selection, e -> update());
        return button;
    }

    private void website(Composite parent, String label, String url)
    {
        var button = new Button(parent, SWT.PUSH);
        button.setText(label);
        button.addListener(SWT.Selection, e -> {
            if (!Program.launch(url))
                MessageDialog.openError(getShell(), Messages.LabelError, Messages.DesktopAPIBrowserActionNotSupported);
        });
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent)
    {
        createButton(parent, COPY, Messages.LabelCopyToClipboard, false);
        createButton(parent, CANCEL, IDialogConstants.CLOSE_LABEL, true);
        show(differences);
    }

    private void show(List<Entry> entries)
    {
        choices.removeAll();
        for (var entry : entries)
        {
            var item = new TableItem(choices, SWT.NONE);
            item.setData(entry);
            item.setText(new String[] { entry.date() == null ? "" : Values.Date.format(entry.date()), //$NON-NLS-1$
                            entry.type(), entry.status(), entry.isin(), entry.amountText(), entry.shareText() });
        }
        values.setSelection(false);
        isin.setSelection(false);
        update();
    }

    private void update()
    {
        var checked = Arrays.stream(choices.getItems()).filter(TableItem::getChecked).map(item -> (Entry) item.getData())
                        .toList();
        selection.setText(Messages.ScalablePreview + " · " + checked.size() + " / " + choices.getItemCount()); //$NON-NLS-1$ //$NON-NLS-2$
        selection.requestLayout();
        var text = AssistantReview.preview(checked, values.getSelection(), isin.getSelection());
        preview.setText(text.isEmpty() ? Messages.AssistantReviewEmpty : text);
        getButton(COPY).setEnabled(!text.isEmpty());
    }

    @Override
    protected void buttonPressed(int id)
    {
        if (id != COPY)
        {
            super.buttonPressed(id);
            return;
        }
        if (!getButton(COPY).isEnabled())
            return;
        var clipboard = new Clipboard(getShell().getDisplay());
        try
        {
            clipboard.setContents(new Object[] { preview.getText() }, new Transfer[] { TextTransfer.getInstance() });
            selection.setText(Messages.AssistantReviewCopied);
            selection.requestLayout();
        }
        catch (SWTError e)
        {
            MessageDialog.openError(getShell(), Messages.LabelError, Messages.AssistantReviewCopyError);
        }
        finally
        {
            clipboard.dispose();
        }
    }
}
