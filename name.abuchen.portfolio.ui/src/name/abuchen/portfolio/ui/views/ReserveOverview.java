package name.abuchen.portfolio.ui.views;

import java.text.MessageFormat;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.jface.dialogs.MessageDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.resource.FontDescriptor;
import org.eclipse.jface.resource.JFaceResources;
import org.eclipse.jface.resource.LocalResourceManager;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;

import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.model.ReserveProjection.Row;
import name.abuchen.portfolio.money.CurrencyConverterImpl;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.ExchangeRate;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.MonetaryException;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.snapshot.ClientSnapshot;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.viewers.ColumnViewerSorter;
import name.abuchen.portfolio.ui.util.viewers.CopyPasteSupport;

/** Read-only planning figures. No value displayed here changes a cash account. */
final class ReserveOverview
{
    private final Composite summary;
    private final Label status;
    private final Label[] values = new Label[5];
    private CTabFolder tabs;
    private CTabItem historyTab;
    private TableViewer history;
    private Plan activePlan;

    ReserveOverview(Composite parent)
    {
        summary = new Composite(parent, SWT.NONE);
        GridLayoutFactory.swtDefaults().numColumns(values.length).equalWidth(true).applyTo(summary);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(summary);
        status = new Label(summary, SWT.WRAP);
        GridDataFactory.fillDefaults().span(values.length, 1).grab(true, false).hint(350, SWT.DEFAULT).applyTo(status);
        for (String title : List.of(Messages.DerivativeReserveNominal, Messages.DerivativeReserveCash,
                        Messages.DerivativeReserveRequired, Messages.DerivativeReserveAssets,
                        Messages.DerivativeReserveAfter))
        {
            var label = new Label(summary, SWT.WRAP);
            label.setText(title);
            GridDataFactory.fillDefaults().grab(true, false).hint(120, SWT.DEFAULT).applyTo(label);
        }

        var resources = new LocalResourceManager(JFaceResources.getResources(), summary);
        var bold = resources.create(FontDescriptor.createFrom(summary.getFont()).setStyle(SWT.BOLD));
        for (int i = 0; i < values.length; i++)
        {
            values[i] = new Label(summary, SWT.WRAP);
            values[i].setFont(bold);
            GridDataFactory.fillDefaults().grab(true, false).hint(120, SWT.DEFAULT).applyTo(values[i]);
        }
        values[2].setToolTipText(Messages.DerivativeReserveRule);
    }

    void createHistory(CTabFolder folder)
    {
        tabs = folder;
        history = new TableViewer(tabs, SWT.FULL_SELECTION | SWT.MULTI | SWT.VIRTUAL);
        history.setContentProvider(ArrayContentProvider.getInstance());
        history.getTable().setHeaderVisible(true);
        history.getTable().setLinesVisible(true);
        history.getTable().setVisible(false);
        CopyPasteSupport.enableFor(history);

        column(Messages.ColumnDate, SWT.LEFT, 102, Row::date);
        column(Messages.DerivativeReserveAsOf, SWT.LEFT, 102, Row::asOf);
        column(Messages.ColumnTransactionType, SWT.LEFT, 174, ReserveOverview::direction);
        column(Messages.ColumnAmount, SWT.RIGHT, 130, Row::change);
        column(Messages.DerivativeReserveRequired, SWT.RIGHT, 137, Row::balance);
        column(Messages.ColumnSource, SWT.LEFT, 105, ReserveOverview::origin);
        column(Messages.DerivativeReserveNominal, SWT.RIGHT, 134, Row::nominal);
        column(Messages.DerivativeReserveCash, SWT.RIGHT, 130, Row::cash);
        column(Messages.ColumnNote, SWT.LEFT, 360, ReserveOverview::note);
        history.addDoubleClickListener(event -> {
            if (history.getStructuredSelection().getFirstElement() instanceof Row row && !note(row).isBlank()
                            && !DiscreetMode.isActive())
                MessageDialog.openInformation(tabs.getShell(), Messages.ColumnNote, note(row));
        });
    }

    private void column(String label, int alignment, int width, Function<Row, Comparable<?>> value)
    {
        var column = new TableViewerColumn(history, alignment);
        column.getColumn().setText(label);
        column.getColumn().pack();
        column.getColumn().setWidth(Math.max(width, column.getColumn().getWidth()));
        column.getColumn().setMoveable(true);
        column.setLabelProvider(ColumnLabelProvider.createTextProvider(e -> {
            var row = (Row) e;
            var item = value.apply(row);
            return item instanceof Long amount ? Values.Money.format(money(activePlan, row, amount))
                            : DerivativeTable.format(item);
        }));
        ColumnViewerSorter.create(e -> value.apply((Row) e)).attachTo(history, column,
                        Messages.ColumnDate.equals(label) ? SWT.DOWN : SWT.NONE);
    }

    static String direction(Row row)
    {
        if (row.change() == 0)
            return Messages.DerivativeReserveUnchanged;
        return (row.change() > 0 ? AccountTransaction.Type.RESERVE_BUILD : AccountTransaction.Type.RESERVE_RELEASE)
                        .toString();
    }

    static String origin(Row row)
    {
        return row.imported() ? Messages.DerivativeReserveImported : Messages.DerivativeReserveAuto;
    }

    static String note(Row row)
    {
        if (row.note() == null || row.note().isBlank())
            return ""; //$NON-NLS-1$
        return DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : row.note();
    }

    private void display(boolean visible)
    {
        ((GridData) summary.getLayoutData()).exclude = !visible;
        summary.setVisible(visible);
        if (visible && historyTab == null)
        {
            historyTab = new CTabItem(tabs, SWT.NONE);
            historyTab.setText(Messages.DerivativeReserveHistory);
            historyTab.setControl(history.getControl());
        }
        else if (!visible && historyTab != null)
        {
            tabs.setSelection(0);
            historyTab.dispose();
            historyTab = null;
            history.setInput(List.of());
        }
        summary.requestLayout();
    }

    static boolean applies(Plan plan, String selected)
    {
        return plan != null && (selected == null || selected.equals(plan.portfolio()));
    }

    static Plan selectPlan(List<Plan> plans, String selected, LocalDate today)
    {
        if (selected == null && plans.size() != 1)
            return null;

        return plans.stream().filter(p -> applies(p, selected))
                        .filter(p -> !p.assignments().getFirst().effective().isAfter(today))
                        .filter(p -> !p.cutoff().isAfter(today)).findFirst().orElse(null);
    }

    static Money money(Plan plan, Row row, long amount)
    {
        return Money.of(plan.currencyAt(row.date()), amount);
    }

    static List<Row> imported(Plan plan)
    {
        return plan.history().stream().map(e -> new Row(e.date(), e.asOf(), e.note(), e.change(), e.balance(),
                        e.nominal(), e.cash(), true)).toList();
    }

    void refresh(Client client, ExchangeRateProviderFactory factory, Map<String, String> portfolios, String selected,
                    Snapshot snapshot)
    {
        for (Label value : values)
            value.setText("\u2014"); //$NON-NLS-1$
        history.setInput(List.of());
        activePlan = null;
        try
        {
            var today = LocalDate.now();
            activePlan = selectPlan(ReserveLedger.plans(client), selected, today);
            if (activePlan == null)
            {
                display(false);
                return;
            }
            display(true);
            if (snapshot == null)
                throw new IllegalArgumentException();

            var projection = ReserveProjection.calculate(client, activePlan, factory, today);
            history.setInput(projection.rows());
            if (projection.rows().isEmpty())
            {
                status.setText(projection.stale() ? Messages.DerivativeReserveStale : Messages.DerivativeReserveError);
                return;
            }

            var row = projection.rows().getLast();
            var name = portfolios.getOrDefault(activePlan.portfolio(), Messages.LabelUnknown);
            var text = MessageFormat.format(Messages.DerivativeReserveScope, name, Values.Date.format(row.date()));
            if (projection.stale())
                text += "\n" + Messages.DerivativeReserveStale; //$NON-NLS-1$

            values[0].setText(Values.Money.format(money(activePlan, row, row.nominal())));
            values[1].setText(Values.Money.format(money(activePlan, row, row.cash())));
            values[2].setText(Values.Money.format(money(activePlan, row, row.balance())));
            try
            {
                var comparison = assets(client, factory, row.date(), money(activePlan, row, row.balance()));
                values[3].setText(Values.Money.format(comparison.before()));
                values[4].setText(Values.Money.format(comparison.after()));
            }
            catch (IllegalArgumentException | MonetaryException | ArithmeticException e)
            {
                text += "\n" + Messages.DerivativeReserveAssetError; //$NON-NLS-1$
            }
            status.setText(text.replace("&", "&&")); //$NON-NLS-1$ //$NON-NLS-2$
        }
        catch (IllegalArgumentException | MonetaryException | ArithmeticException e)
        {
            display(true);
            history.setInput(activePlan == null ? List.of() : imported(activePlan));
            status.setText(Messages.DerivativeReserveError);
        }
        finally
        {
            summary.requestLayout();
        }
    }

    record Assets(Money before, Money after)
    {
    }

    static Assets assets(Client client, ExchangeRateProviderFactory rates, LocalDate date, Money reserve)
    {
        // A missing series would otherwise make the currency converter silently
        // use parity. Never show that fallback as a real planning value.
        var converter = new CurrencyConverterImpl(rates, client.getBaseCurrency())
        {
            @Override
            public ExchangeRate getRate(LocalDate at, String from)
            {
                return new ExchangeRate(at, ReserveProjection.rate(rates, from, getTermCurrency(), at));
            }
        };
        var before = ClientSnapshot.create(client, converter, date).getMonetaryAssets();
        var deduction = converter.convert(date, reserve);
        return new Assets(before, Money.of(before.getCurrencyCode(),
                        Math.subtractExact(before.getAmount(), deduction.getAmount())));
    }
}
