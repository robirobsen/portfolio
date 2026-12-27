package name.abuchen.portfolio.ui.views;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import jakarta.inject.Inject;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.window.Window;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.editor.AbstractFinanceView;

public final class DerivativeView extends AbstractFinanceView
{
    @Inject
    private ExchangeRateProviderFactory factory;

    private ReserveOverview reserves;
    private Combo portfolio;
    private Label status;
    private DerivativeTable table;
    private String selected;
    private Map<String, String> portfolios;
    private Snapshot snapshot;
    private boolean invalid;

    @Override
    protected String getDefaultTitle()
    {
        return Messages.DerivativeTitle;
    }

    @Override
    protected Control createBody(Composite parent)
    {
        var body = new Composite(parent, SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(body);

        var header = new Composite(body, SWT.NONE);
        GridLayoutFactory.swtDefaults().numColumns(3).applyTo(header);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(header);

        new Label(header, SWT.NONE).setText(Messages.ColumnPortfolio);
        portfolio = new Combo(header, SWT.DROP_DOWN | SWT.READ_ONLY);
        GridDataFactory.fillDefaults().align(SWT.FILL, SWT.CENTER).grab(true, false).applyTo(portfolio);
        portfolio.addListener(SWT.Selection, e -> {
            int index = portfolio.getSelectionIndex();
            selected = index < 1 ? null : portfolios.keySet().stream().skip(index - 1L).findFirst().orElse(null);
            refreshTable();
        });

        var button = new Button(header, SWT.PUSH);
        button.setText(Messages.DerivativeImport);
        button.addListener(SWT.Selection, e -> importStatement());

        status = new Label(header, SWT.WRAP);
        GridDataFactory.fillDefaults().span(3, 1).grab(true, false).hint(350, SWT.DEFAULT).applyTo(status);
        reserves = new ReserveOverview(body);
        var tabs = new CTabFolder(body, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(tabs);
        table = new DerivativeTable(tabs);
        var positions = new CTabItem(tabs, SWT.NONE);
        positions.setText(Messages.DerivativePositions);
        positions.setControl(table.getViewer().getControl());
        tabs.setSelection(0);
        reserves.createHistory(tabs);
        notifyModelUpdated();
        return body;
    }

    @Override
    public void notifyModelUpdated()
    {
        if (portfolio == null || portfolio.isDisposed())
            return;

        portfolios = portfolioNames(getClient());
        portfolio.removeAll();
        portfolio.add(Messages.DerivativeAll);
        if (!portfolios.containsKey(selected))
            selected = null;
        portfolio.select(0);
        portfolios.forEach((id, name) -> {
            portfolio.add(name);
            if (id.equals(selected))
                portfolio.select(portfolio.getItemCount() - 1);
        });

        try
        {
            snapshot = DerivativeLedger.read(getClient());
            invalid = false;
        }
        catch (IllegalArgumentException ex)
        {
            snapshot = null;
            invalid = true;
        }
        refreshTable();
    }

    static Map<String, String> portfolioNames(Client client)
    {
        var names = new LinkedHashMap<String, String>();
        var counts = client.getPortfolios().stream().filter(p -> p.getName() != null)
                        .collect(Collectors.groupingBy(Portfolio::getName, Collectors.counting()));
        client.getPortfolios().stream().sorted(new Portfolio.ByName()).forEach(p -> {
            String name = p.getName();
            if (name == null || name.isBlank())
                name = p.getUUID();
            else if (counts.get(name) > 1)
                name += " (" + p.getUUID().substring(0, 8) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
            names.put(p.getUUID(), name);
        });
        return names;
    }

    private void refreshTable()
    {
        var rows = DerivativeTable.rows(snapshot, portfolios, selected);
        table.getViewer().setInput(rows);
        String empty = invalid ? Messages.DerivativeError : Messages.DerivativeEmpty;
        status.setText(snapshot == null ? empty : describe(snapshot, rows.size()));
        status.requestLayout();
        reserves.refresh(getClient(), factory, portfolios, selected, snapshot);
    }

    private static String describe(Snapshot data, int count)
    {
        return MessageFormat.format(Messages.DerivativeStatus, Values.Date.format(data.asOf()), count);
    }

    private void importStatement()
    {
        var dialog = new FileDialog(getActiveShell(), SWT.OPEN);
        dialog.setText(Messages.DerivativeImport);
        dialog.setFilterNames(new String[] { Messages.CSVConfigCSVImportLabelFileJSON });
        dialog.setFilterExtensions(new String[] { "*.json" }); //$NON-NLS-1$
        var file = dialog.open();
        if (file == null)
            return;

        try
        {
            if (!importStatement(getClient(), Path.of(file), this::confirmImport))
                return;
            markDirty();
            selected = null;
            notifyModelUpdated();
        }
        catch (IOException | IllegalArgumentException ex)
        {
            MessageDialog.openError(getActiveShell(), Messages.DerivativeTitle, Messages.DerivativeError);
        }
    }

    private boolean confirmImport(Snapshot previous, Snapshot data)
    {
        var plan = ReserveLedger.read(getClient());
        if (plan != null && !data.asOf().isAfter(plan.cutoff()) && !data.equals(previous))
        {
            MessageDialog.openError(getActiveShell(), Messages.DerivativeTitle,
                            Messages.DerivativeOlder + " " + Values.Date.format(plan.cutoff())); //$NON-NLS-1$
            return false;
        }
        if (previous != null && data.asOf().isBefore(previous.asOf()))
        {
            MessageDialog.openError(getActiveShell(), Messages.DerivativeTitle, Messages.DerivativeOlder);
            return false;
        }
        return new Preview(getActiveShell(), previous, data, portfolios).open() == Window.OK;
    }

    static boolean importStatement(Client client, Path file, BiPredicate<Snapshot, Snapshot> confirm) throws IOException
    {
        if (!Files.isRegularFile(file) || Files.size(file) > 4L * DerivativeLedger.MAX_JSON_LENGTH)
            throw new IllegalArgumentException();

        var data = DerivativeLedger.parse(client, Files.readString(file));
        var previous = DerivativeLedger.read(client);
        if (!confirm.test(previous, data) || data.equals(previous))
            return false;

        if (!Objects.equals(previous, DerivativeLedger.read(client)))
            throw new IllegalArgumentException();

        DerivativeLedger.store(client, data);
        return true;
    }

    private static final class Preview extends Dialog
    {
        private final Snapshot previous;
        private final Snapshot data;
        private final Map<String, String> portfolios;

        Preview(Shell shell, Snapshot previous, Snapshot data, Map<String, String> portfolios)
        {
            super(shell);
            this.previous = previous;
            this.data = data;
            this.portfolios = portfolios;
            setShellStyle(getShellStyle() | SWT.RESIZE);
        }

        @Override
        protected void configureShell(Shell shell)
        {
            super.configureShell(shell);
            shell.setText(Messages.DerivativeImport);
        }

        @Override
        protected Control createDialogArea(Composite parent)
        {
            var body = (Composite) super.createDialogArea(parent);
            var notice = new Label(body, SWT.WRAP);
            notice.setText(Messages.DerivativeReplace);
            GridDataFactory.fillDefaults().grab(true, false).hint(600, SWT.DEFAULT).applyTo(notice);
            if (previous != null)
                new Label(body, SWT.NONE).setText(MessageFormat.format(Messages.DerivativePrevious,
                                Values.Date.format(previous.asOf()), previous.positions().size()));
            new Label(body, SWT.NONE).setText(describe(data, data.positions().size()));

            var preview = new DerivativeTable(body).getViewer();
            preview.setInput(DerivativeTable.rows(data, portfolios, null));
            GridDataFactory.fillDefaults().grab(true, true).hint(950, 270).applyTo(preview.getControl());
            return body;
        }

        @Override
        protected void createButtonsForButtonBar(Composite parent)
        {
            createButton(parent, IDialogConstants.OK_ID, Messages.LabelDoImport, false);
            createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, true);
        }
    }
}
