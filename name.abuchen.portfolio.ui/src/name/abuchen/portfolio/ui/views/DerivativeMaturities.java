package name.abuchen.portfolio.ui.views;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;

import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.CTabFolder;
import org.eclipse.swt.custom.CTabItem;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Label;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.viewers.ColumnViewerSorter;
import name.abuchen.portfolio.ui.util.viewers.CopyPasteSupport;

final class DerivativeMaturities
{
    /** Null funding columns distinguish an unverified calculation from a fully funded obligation. */
    record Row(LocalDate expiry, String portfolio, long puts, long calls, String currency, BigDecimal nominal,
                    BigDecimal extra, BigDecimal cumulative, LocalDate asOf, LocalDate calculated, String symbols,
                    String status)
    {
    }

    private static final class Bucket
    {
        private final TreeSet<String> symbols = new TreeSet<>();
        private long puts;
        private long calls;
        private BigDecimal nominal = BigDecimal.ZERO;

        void add(Position position, BigDecimal rate)
        {
            symbols.add(position.symbol());
            if ("PUT".equals(position.right())) //$NON-NLS-1$
            {
                puts -= position.quantity();
                nominal = nominal.add(position.nominal().multiply(rate));
            }
            else
                calls -= position.quantity();
        }
    }

    private final TableViewer viewer;
    private final Label hint;

    DerivativeMaturities(CTabFolder tabs)
    {
        var tab = new CTabItem(tabs, SWT.NONE);
        tab.setText(Messages.DerivativeMaturities);
        var body = new Composite(tabs, SWT.NONE);
        GridLayoutFactory.fillDefaults().applyTo(body);
        tab.setControl(body);

        hint = new Label(body, SWT.WRAP);
        GridDataFactory.fillDefaults().grab(true, false).hint(350, SWT.DEFAULT).applyTo(hint);
        viewer = new TableViewer(body, SWT.FULL_SELECTION | SWT.MULTI | SWT.VIRTUAL);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(viewer.getControl());
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        viewer.getTable().setHeaderVisible(true);
        viewer.getTable().setLinesVisible(true);
        CopyPasteSupport.enableFor(viewer);

        column(Messages.DerivativeExpiry, SWT.LEFT, 105, Row::expiry);
        column(Messages.ColumnPortfolio, SWT.LEFT, 125, Row::portfolio);
        column(Messages.DerivativeShortPut, SWT.RIGHT, 82, Row::puts);
        column(Messages.DerivativeShortCall, SWT.RIGHT, 82, Row::calls);
        column(Messages.ColumnCurrency, SWT.LEFT, 75, Row::currency);
        column(Messages.DerivativeReserveNominal, SWT.RIGHT, 130, Row::nominal);
        column(Messages.DerivativeMaturityExtra, SWT.RIGHT, 110, Row::extra);
        column(Messages.DerivativeMaturityCumulative, SWT.RIGHT, 122, Row::cumulative);
        column(Messages.DerivativeReserveAsOf, SWT.LEFT, 103, Row::asOf);
        column(Messages.DerivativeMaturityAsOf, SWT.LEFT, 104, Row::calculated);
        column(Messages.DerivativeUnderlying, SWT.LEFT, 160, Row::symbols);
        column(Messages.ColumnStatus, SWT.LEFT, 260, Row::status);
    }

    private void column(String label, int alignment, int width, Function<Row, Comparable<?>> value)
    {
        var column = new TableViewerColumn(viewer, alignment);
        column.getColumn().setText(label);
        column.getColumn().pack();
        column.getColumn().setWidth(Math.max(width, column.getColumn().getWidth()));
        column.getColumn().setMoveable(true);
        column.setLabelProvider(ColumnLabelProvider.createTextProvider(e -> format(value.apply((Row) e))));
        ColumnViewerSorter.create(e -> value.apply((Row) e)).attachTo(viewer, column,
                        Messages.DerivativeExpiry.equals(label));
    }

    static String format(Object value)
    {
        if (value == null)
            return "\u2014"; //$NON-NLS-1$
        if (value instanceof Long && DiscreetMode.isActive())
            return DiscreetMode.HIDDEN_AMOUNT;
        return DerivativeTable.format(value);
    }

    void refresh(Client client, ExchangeRateProviderFactory rates, Map<String, String> portfolios, String selected,
                    Snapshot snapshot)
    {
        try
        {
            viewer.setInput(rows(client, rates, portfolios, selected, snapshot, LocalDate.now()));
            hint.setText(Messages.DerivativeMaturityRule);
        }
        catch (IllegalArgumentException | ArithmeticException e)
        {
            viewer.setInput(List.of());
            hint.setText(Messages.DerivativeReserveError);
        }
        hint.requestLayout();
    }

    static List<Row> rows(Client client, ExchangeRateProviderFactory rates, Map<String, String> portfolios,
                    String selected, Snapshot snapshot, LocalDate today)
    {
        if (snapshot == null || snapshot.positions().isEmpty())
            return List.of();

        var plans = new HashMap<String, Plan>();
        var cashAccounts = new HashSet<String>();
        for (var plan : ReserveLedger.plans(client))
        {
            if (plans.put(plan.portfolio(), plan) != null)
                throw new IllegalArgumentException();
            for (var id : plan.accounts())
                if (!cashAccounts.add(id))
                    throw new IllegalArgumentException();
        }

        var dates = DerivativeLedger.dates(client);
        var grouped = new HashMap<String, List<Position>>();
        for (var position : snapshot.positions())
        {
            if (selected == null || selected.equals(position.portfolio()))
                grouped.computeIfAbsent(position.portfolio(), key -> new ArrayList<>()).add(position);
        }

        var rows = new ArrayList<Row>();
        for (var entry : grouped.entrySet())
        {
            var id = entry.getKey();
            var statement = new Snapshot(dates.get(id), entry.getValue());
            var name = portfolios.getOrDefault(id, Messages.LabelUnknown + " (" + id.substring(0, 8) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
            rows.addAll(schedule(client, rates, name, statement, plans.get(id), today));
        }
        rows.sort(Comparator.comparing(Row::expiry).thenComparing(Row::portfolio).thenComparing(Row::currency));
        return rows;
    }

    private static List<Row> schedule(Client client, ExchangeRateProviderFactory rates, String name, Snapshot statement,
                    Plan plan, LocalDate today)
    {
        if (plan == null)
            return unpriced(name, statement, Messages.DerivativeMaturityNoPlan);

        try
        {
            var projection = ReserveProjection.calculate(client, plan, rates, today);
            if (projection.stale())
                return unpriced(name, statement, Messages.DerivativeMaturityExpired);
            if (projection.rows().isEmpty())
                throw new IllegalArgumentException();

            var current = projection.rows().getLast();
            var currency = plan.currencyAt(current.date());
            var dates = new TreeMap<LocalDate, Bucket>();
            for (var position : statement.positions())
            {
                if (!position.portfolio().equals(plan.portfolio()))
                    throw new IllegalArgumentException();
                var rate = "PUT".equals(position.right()) //$NON-NLS-1$
                                ? ReserveProjection.rate(rates, position.currency(), currency, current.date())
                                : BigDecimal.ONE;
                dates.computeIfAbsent(position.expiry(), key -> new Bucket()).add(position, rate);
            }
            return allocate(name, statement.asOf(), currency, dates, current, today);
        }
        catch (IllegalArgumentException | ArithmeticException e)
        {
            return unpriced(name, statement, Messages.DerivativeReserveError);
        }
    }

    private static List<Row> allocate(String name, LocalDate asOf, String currency, TreeMap<LocalDate, Bucket> dates,
                    ReserveProjection.Row current, LocalDate today)
    {
        var rows = new ArrayList<Row>();
        int scale = Values.Money.precision();
        var cash = BigDecimal.valueOf(current.cash(), scale);
        var running = BigDecimal.ZERO;
        var prior = BigDecimal.ZERO;
        var required = BigDecimal.ZERO;
        for (var entry : dates.entrySet())
        {
            var bucket = entry.getValue();
            // Round cumulative FX values so the final figure matches the reserve, even for fractional cents.
            running = running.add(bucket.nominal);
            var nominal = running.setScale(scale, RoundingMode.HALF_UP);
            var next = nominal.signum() == 0 ? BigDecimal.ZERO : nominal.subtract(cash).max(BigDecimal.ZERO);
            rows.add(new Row(entry.getKey(), name, bucket.puts, bucket.calls, currency, nominal.subtract(prior),
                            next.subtract(required), next, asOf, current.date(), String.join(", ", bucket.symbols), //$NON-NLS-1$
                            entry.getKey().isBefore(today) ? Messages.DerivativeMaturityExpired : "")); //$NON-NLS-1$
            prior = nominal;
            required = next;
        }
        if (prior.compareTo(BigDecimal.valueOf(current.nominal(), scale)) != 0
                        || required.compareTo(BigDecimal.valueOf(current.balance(), scale)) != 0)
            throw new IllegalArgumentException();
        return rows;
    }

    private static List<Row> unpriced(String name, Snapshot statement, String reason)
    {
        var currencies = new TreeMap<String, Map<LocalDate, Bucket>>();
        for (var position : statement.positions())
            currencies.computeIfAbsent(position.currency(), key -> new TreeMap<>())
                            .computeIfAbsent(position.expiry(), key -> new Bucket()).add(position, BigDecimal.ONE);

        var rows = new ArrayList<Row>();
        currencies.forEach((currency, dates) -> dates.forEach((date, bucket) -> rows.add(new Row(date, name,
                        bucket.puts, bucket.calls, currency, bucket.nominal, null, null, statement.asOf(), null,
                        String.join(", ", bucket.symbols), reason)))); //$NON-NLS-1$
        return rows;
    }
}
