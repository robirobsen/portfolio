package name.abuchen.portfolio.ui.views;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Row;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Status;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivitySync;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;

@SuppressWarnings("nls")
final class IBActivityPreview extends Dialog
{
    private final IBActivitySync batch;
    private final String target;
    private final Map<String, String> portfolios;
    private final Map<String, LocalDate> dates;
    private Button accept;

    IBActivityPreview(Shell shell, IBActivitySync batch, String target, Map<String, String> portfolios,
                    Map<String, LocalDate> dates)
    {
        super(shell);
        this.batch = batch;
        this.target = target;
        this.portfolios = portfolios;
        this.dates = dates;
        setShellStyle(getShellStyle() | SWT.RESIZE);
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(Messages.IBSyncTitle + " · " + Messages.ScalablePreview);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        var body = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.swtDefaults().margins(14, 12).spacing(8, 8).applyTo(body);
        var report = batch.report();
        String account = report.account();
        String suffix = account.length() > 4 ? account.substring(account.length() - 4) : "";
        label(body, "IBKR ••••" + suffix + "  →  " + portfolios.get(target) + "     " + Values.Date.format(report.from())
                        + " – " + Values.Date.format(report.to()));
        label(body, MessageFormat.format(Messages.IBSyncTotals, batch.count(Status.READY), batch.count(Status.DUPLICATE),
                        batch.count(Status.REVIEW), batch.positions() == null ? "–" : batch.positions().positions().size()));
        if (batch.check().blocked())
            label(body, Messages.IBSyncBlocked);
        else if (!batch.check().balanced())
            label(body, Messages.IBSyncMismatch);
        else if (batch.count(Status.REVIEW) > 0)
            label(body, Messages.IBSyncMissing);
        else if (!batch.canApply())
            label(body, Messages.IBSyncNone);

        var tabs = new CTabFolder(body, SWT.BORDER);
        GridDataFactory.fillDefaults().grab(true, true).hint(930, 340).applyTo(tabs);
        var entries = table(tabs, Messages.LabelTransactions, new String[] { Messages.ColumnStatus, Messages.ColumnDate,
                        Messages.ColumnTransactionType, Messages.ColumnAmount, Messages.ColumnAccount,
                        Messages.ColumnSecurity, Messages.ColumnShares, Messages.ColumnFees, Messages.ColumnNote },
                        new int[] { 140, 96, 175, 136, 155, 140, 85, 90, 330 });
        batch.rows().stream().sorted(Comparator.comparingInt(IBActivityPreview::priority)
                        .thenComparing(r -> r.movement().time())).forEach(row -> add(entries, row));

        var balances = table(tabs, Messages.ColumnBalance + " · " + Messages.ScalableHoldings,
                        new String[] { Messages.ColumnCurrency + " / " + Messages.ColumnISIN, Messages.ColumnAccount,
                                        "IBKR", "PP", Messages.IBSyncDelta },
                        new int[] { 160, 220, 150, 150, 200 });
        for (var entry : new TreeMap<>(batch.check().cash()).entrySet())
        {
            var code = entry.getKey();
            var acct = batch.accounts().get(code);
            var expected = report.endingCash().get(code);
            new TableItem(balances, SWT.NONE).setText(new String[] { code, acct == null ? "–" : acct.getName(),
                            expected == null ? "–" : money(expected),
                            acct == null ? "–" : money(acct.getCurrentAmount(report.to().plusDays(1).atStartOfDay())),
                            expected == null || acct == null ? "–" : money(entry.getValue()) });
        }
        var all = new TreeMap<>(report.holdings());
        batch.check().shares().keySet().forEach(id -> all.putIfAbsent(id, 0L));
        all.forEach((isin, quantity) -> new TableItem(balances, SWT.NONE).setText(new String[] { isin,
                        portfolios.get(target), shares(quantity), shares(batch.currentShares(isin)),
                        shares(batch.check().shares().getOrDefault(isin, 0L)) }));
        if (batch.positions() != null)
        {
            var positions = new CTabItem(tabs, SWT.NONE);
            positions.setText(Messages.DerivativePositions);
            var viewer = new DerivativeTable(tabs, true).getViewer();
            viewer.setInput(DerivativeTable.preview(batch.prior(), batch.positions(), portfolios, dates));
            positions.setControl(viewer.getControl());
        }
        tabs.setSelection(0);
        accept = new Button(body, SWT.CHECK);
        accept.setText(Messages.IBSyncConfirmed);
        accept.setEnabled(batch.canApply());
        accept.addListener(SWT.Selection, e -> getButton(IDialogConstants.OK_ID)
                        .setEnabled(batch.canApply() && accept.getSelection()));
        return body;
    }

    private static int priority(Row row)
    {
        return switch (row.status())
        {
            case REVIEW -> 0;
            case READY -> 1;
            case DUPLICATE -> 2;
        };
    }

    private void add(Table table, Row row)
    {
        var m = row.movement();
        String status = switch (row.status())
        {
            case REVIEW -> Messages.ScalableUnsupported;
            case DUPLICATE -> Messages.ScalableDuplicate;
            case READY -> Messages.ScalableReady;
        };
        var acct = batch.accounts().get(m.currency());
        String amount = m.type() == null ? "–" : money(m.type().isDebit() ? -m.amount() : m.amount()) + " " + m.currency();
        if (m.otherAmount() > 0)
            amount += " → " + money(m.otherAmount()) + " " + m.otherCurrency();
        var item = new TableItem(table, SWT.NONE);
        item.setText(new String[] { status, Values.Date.format(m.time().toLocalDate()),
                        Objects.toString(m.type(), "–"), amount, acct == null ? m.currency() : acct.getName(),
                        Objects.toString(m.symbol(), ""), m.shares() == 0 ? "" : shares(m.shares()),
                        m.fees() == 0 ? "" : money(m.fees()), DiscreetMode.isActive() ? "" : Objects.toString(m.note(), "") });
    }

    private static String shares(long value)
    {
        return DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : Values.Share.format(value);
    }

    private static String money(long value)
    {
        return DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : Values.Amount.format(value);
    }

    private static void label(Composite parent, String message)
    {
        var line = new Label(parent, SWT.WRAP);
        line.setText(message);
        GridDataFactory.fillDefaults().grab(true, false).hint(720, SWT.DEFAULT).applyTo(line);
    }

    private static Table table(CTabFolder tabs, String title, String[] names, int[] widths)
    {
        var tab = new CTabItem(tabs, SWT.NONE);
        tab.setText(title);
        var result = new Table(tabs, SWT.FULL_SELECTION | SWT.V_SCROLL | SWT.H_SCROLL);
        tab.setControl(result);
        result.setHeaderVisible(true);
        result.setLinesVisible(true);
        for (int i = 0; i < names.length; i++)
        {
            var column = new TableColumn(result, SWT.LEFT);
            column.setText(names[i]);
            column.setWidth(widths[i]);
            column.setMoveable(true);
        }
        return result;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent)
    {
        createButton(parent, IDialogConstants.OK_ID, Messages.LabelDoImport, false).setEnabled(false);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, true);
    }

    @Override
    protected void okPressed()
    {
        if (batch.canApply() && accept.getSelection())
            super.okPressed();
    }
}
