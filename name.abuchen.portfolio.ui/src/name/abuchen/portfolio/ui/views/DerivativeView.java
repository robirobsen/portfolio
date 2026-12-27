package name.abuchen.portfolio.ui.views;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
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

import name.abuchen.portfolio.datatransfer.ibflex.IBActivitySync;
import name.abuchen.portfolio.datatransfer.ibflex.IBOptionPositions;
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
    private DerivativeMaturities maturities;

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
        GridLayoutFactory.swtDefaults().numColumns(6).applyTo(header);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(header);

        new Label(header, SWT.NONE).setText(Messages.ColumnPortfolio);
        portfolio = new Combo(header, SWT.DROP_DOWN | SWT.READ_ONLY);
        GridDataFactory.fillDefaults().align(SWT.FILL, SWT.CENTER).grab(true, false).applyTo(portfolio);
        portfolio.addListener(SWT.Selection, e -> {
            int index = portfolio.getSelectionIndex();
            selected = index < 1 ? null : portfolios.keySet().stream().skip(index - 1L).findFirst().orElse(null);
            refreshTable();
        });

        var sync = new Button(header, SWT.PUSH);
        sync.setText(Messages.IBSyncTitle);
        sync.addListener(SWT.Selection, e -> synchronizeIB());

        var ibkr = new Button(header, SWT.PUSH);
        ibkr.setText(Messages.DerivativeIBImport + " · " + Messages.DerivativePositions); //$NON-NLS-1$
        ibkr.addListener(SWT.Selection, e -> importOptions());

        var button = new Button(header, SWT.PUSH);
        button.setText(Messages.DerivativeImport);
        button.addListener(SWT.Selection, e -> importStatement());

        var configure = new Button(header, SWT.PUSH);
        configure.setText(Messages.DerivativeReserveConfigure);
        configure.addListener(SWT.Selection, e -> {
            var dialog = new ReservePlanDialog(getActiveShell(), getClient(), selected, factory);
            if (dialog.open() == Window.OK)
            {
                selected = dialog.portfolio();
                markDirty();
                notifyModelUpdated();
            }
        });

        status = new Label(header, SWT.WRAP);
        GridDataFactory.fillDefaults().span(6, 1).grab(true, false).hint(350, SWT.DEFAULT).applyTo(status);
        reserves = new ReserveOverview(body);
        var tabs = new CTabFolder(body, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(tabs);
        table = new DerivativeTable(tabs);
        var positions = new CTabItem(tabs, SWT.NONE);
        positions.setText(Messages.DerivativePositions);
        positions.setControl(table.getViewer().getControl());
        tabs.setSelection(0);
        maturities = new DerivativeMaturities(tabs);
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
        Snapshot snapshot = null;
        try
        {
            snapshot = DerivativeLedger.read(getClient(), selected);
            var dates = DerivativeLedger.dates(getClient());
            var rows = DerivativeTable.rows(snapshot, portfolios, selected, dates);
            table.getViewer().setInput(rows);
            String summary = Messages.DerivativeEmpty;
            if (snapshot != null)
            {
                var day = Values.Date.format(snapshot.asOf());
                if (selected == null)
                {
                    var last = dates.values().stream().max(LocalDate::compareTo).orElse(snapshot.asOf());
                    if (last.isAfter(snapshot.asOf()))
                        day += " – " + Values.Date.format(last); //$NON-NLS-1$
                }
                summary = MessageFormat.format(Messages.DerivativeStatus, day, rows.size());
            }
            if (selected == null && ReserveLedger.plans(getClient()).size() > 1)
                summary += " · " + Messages.DerivativeChoosePortfolio; //$NON-NLS-1$
            status.setText(summary);
        }
        catch (IllegalArgumentException ex)
        {
            table.getViewer().setInput(List.of());
            status.setText(Messages.DerivativeReserveError);
        }
        status.requestLayout();
        reserves.refresh(getClient(), factory, portfolios, selected, snapshot);
        maturities.refresh(getClient(), factory, portfolios, selected, snapshot);
    }

    private void synchronizeIB()
    {
        var active = new LinkedHashMap<>(portfolios);
        var client = getClient();
        client.getPortfolios().stream().filter(Portfolio::isRetired).forEach(p -> active.remove(p.getUUID()));
        String initial = active.containsKey(selected) ? selected : null;
        if (initial == null)
        {
            var known = active.keySet().stream().filter(id -> !IBOptionDialog.configuredQuery(id).isEmpty()).toList();
            if (known.size() == 1)
                initial = known.getFirst();
        }
        var shell = portfolio.getShell();
        var dialog = new IBOptionDialog(shell, active, initial, getPreferenceStore());
        if (dialog.open() != Window.OK)
            return;
        try
        {
            byte[] data = dialog.read(shell);
            if (data == null || client != getClient())
                return;
            var id = dialog.portfolio();
            var target = client.getPortfolios().stream().filter(p -> id.equals(p.getUUID())).findFirst()
                            .orElseThrow(IllegalArgumentException::new);
            var batch = IBActivitySync.prepare(client, target, data);
            boolean direct = dialog.automatic() && batch.canRunAutomatically();
            if (!direct)
            {
                if (new IBActivityPreview(shell, batch, id, portfolios, DerivativeLedger.dates(client))
                                .open() != Window.OK)
                    return;
                if (batch.positions().positions().isEmpty() && batch.prior() != null
                                && !batch.prior().positions().isEmpty() && !MessageDialog.openConfirm(shell,
                                                Messages.IBSyncTitle, Messages.DerivativeIBEmpty))
                    return;
            }
            if (client != getClient())
                throw new IllegalArgumentException();
            int applied = batch.apply(direct, factory);
            selected = id;
            markDirty();
            notifyModelUpdated();
            MessageDialog.openInformation(shell, Messages.IBSyncTitle, MessageFormat.format(
                            Messages.IBSyncDone, applied, Values.Date.format(batch.report().to())));
        }
        catch (InterruptedException cancelled)
        {
            // The download was cancelled.
        }
        catch (IOException | InvocationTargetException | IllegalArgumentException | ArithmeticException e)
        {
            MessageDialog.openError(shell, Messages.IBSyncTitle, Messages.IBSyncError);
        }
    }

    private void importOptions()
    {
        var shell = portfolio.getShell();
        var dialog = new IBOptionDialog(shell, portfolios, selected);
        if (dialog.open() != Window.OK)
            return;
        try
        {
            var bytes = dialog.read(shell);
            var target = dialog.portfolio();
            if (bytes == null || !importPortfolio(getClient(), target, bytes, (previous, next) -> confirmImport(
                            previous, next, target)))
                return;
            selected = target;
            markDirty();
            notifyModelUpdated();
        }
        catch (InterruptedException cancelled)
        {
            // The user cancelled the progress dialog.
        }
        catch (IOException | InvocationTargetException | IllegalArgumentException e)
        {
            MessageDialog.openError(shell, Messages.DerivativeIBImport, Messages.DerivativeIBError);
        }
    }

    static boolean importPortfolio(Client client, String target, byte[] input, BiPredicate<Snapshot, Snapshot> confirm)
    {
        var data = IBOptionPositions.parse(input, target);
        var previous = DerivativeLedger.read(client, target);
        if (!confirm.test(previous, data) || data.equals(previous))
            return false;
        if (!Objects.equals(previous, DerivativeLedger.read(client, target)))
            throw new IllegalArgumentException();
        DerivativeLedger.storePortfolio(client, target, data);
        return true;
    }

    private static String describe(Snapshot data, int count)
    {
        return MessageFormat.format(Messages.DerivativeStatus, Values.Date.format(data.asOf()), count);
    }

    private void importStatement()
    {
        var dialog = new FileDialog(portfolio.getShell(), SWT.OPEN);
        dialog.setText(Messages.DerivativeImport);
        dialog.setFilterNames(new String[] { Messages.CSVConfigCSVImportLabelFileJSON });
        dialog.setFilterExtensions(new String[] { "*.json" }); //$NON-NLS-1$
        var file = dialog.open();
        if (file == null)
            return;

        try
        {
            if (!importStatement(getClient(), Path.of(file), (a, b) -> confirmImport(a, b, null)))
                return;
            markDirty();
            selected = null;
            notifyModelUpdated();
        }
        catch (IOException | IllegalArgumentException ex)
        {
            MessageDialog.openError(portfolio.getShell(), Messages.DerivativeTitle, Messages.DerivativeError);
        }
    }

    private boolean confirmImport(Snapshot previous, Snapshot data, String target)
    {
        var dates = DerivativeLedger.dates(getClient());
        var cutoff = ReserveLedger.plans(getClient()).stream()
                        .filter(p -> target == null || p.portfolio().equals(target)).map(ReserveLedger.Plan::cutoff)
                        .max(LocalDate::compareTo);
        if (cutoff.isPresent() && !data.asOf().isAfter(cutoff.get()) && !data.equals(previous))
        {
            MessageDialog.openError(portfolio.getShell(), Messages.DerivativeTitle,
                            Messages.DerivativeReserveEffective + " " + Values.Date.format(cutoff.get().plusDays(1))); //$NON-NLS-1$
            return false;
        }
        if (dates.entrySet().stream().anyMatch(e -> (target == null || target.equals(e.getKey()))
                        && e.getValue().isAfter(data.asOf())))
        {
            MessageDialog.openError(portfolio.getShell(), Messages.DerivativeTitle, Messages.DerivativeOlder);
            return false;
        }
        if (new Preview(portfolio.getShell(), previous, data, portfolios, dates, target).open() != Window.OK)
            return false;

        return !data.positions().isEmpty() || MessageDialog.openConfirm(portfolio.getShell(), Messages.DerivativeTitle,
                        (target == null ? Messages.DerivativeAll : portfolios.get(target)) + "\n" //$NON-NLS-1$
                                        + Messages.DerivativeIBEmpty);
    }

    static boolean importStatement(Client client, Path file, BiPredicate<Snapshot, Snapshot> confirm) throws IOException
    {
        if (!Files.isRegularFile(file) || Files.size(file) > 4L * DerivativeLedger.MAX_JSON_LENGTH)
            throw new IllegalArgumentException();

        var data = DerivativeLedger.parse(client, Files.readString(file));
        var previous = DerivativeLedger.read(client);
        var dates = DerivativeLedger.dates(client);
        if (!confirm.test(previous, data) || data.equals(previous))
            return false;

        if (!Objects.equals(previous, DerivativeLedger.read(client)) || !dates.equals(DerivativeLedger.dates(client)))
            throw new IllegalArgumentException();

        DerivativeLedger.store(client, data);
        return true;
    }

    private static final class Preview extends Dialog
    {
        private final Snapshot previous;
        private final Snapshot data;
        private final Map<String, String> portfolios;
        private final Map<String, LocalDate> dates;
        private final String target;

        Preview(Shell shell, Snapshot previous, Snapshot data, Map<String, String> portfolios,
                        Map<String, LocalDate> dates, String target)
        {
            super(shell);
            this.dates = dates;
            this.target = target;
            this.previous = previous;
            this.data = data;
            this.portfolios = portfolios;
            setShellStyle(getShellStyle() | SWT.RESIZE);
        }

        @Override
        protected void configureShell(Shell shell)
        {
            super.configureShell(shell);
            shell.setText(target == null ? Messages.DerivativeImport : Messages.DerivativeIBImport);
        }

        @Override
        protected Control createDialogArea(Composite parent)
        {
            var body = (Composite) super.createDialogArea(parent);
            var notice = new Label(body, SWT.WRAP);
            notice.setText(target == null ? Messages.DerivativeReplace
                            : portfolios.get(target).replace("&", "&&") + "\n" + Messages.DerivativeIBReplace); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
            GridDataFactory.fillDefaults().grab(true, false).hint(600, SWT.DEFAULT).applyTo(notice);
            if (previous != null)
                new Label(body, SWT.NONE).setText(MessageFormat.format(Messages.DerivativePrevious,
                                Values.Date.format(previous.asOf()), previous.positions().size()));
            new Label(body, SWT.NONE).setText(describe(data, data.positions().size()));

            var preview = new DerivativeTable(body, true).getViewer();
            preview.setInput(DerivativeTable.preview(previous, data, portfolios, dates));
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
