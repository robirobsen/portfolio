package name.abuchen.portfolio.ui.views;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import org.eclipse.jface.viewers.ArrayContentProvider;
import org.eclipse.jface.viewers.ColumnLabelProvider;
import org.eclipse.jface.viewers.TableViewer;
import org.eclipse.jface.viewers.TableViewerColumn;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;

import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Change;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.viewers.ColumnViewerSorter;
import name.abuchen.portfolio.ui.util.viewers.CopyPasteSupport;

final class DerivativeTable
{
    record Row(Position position, String portfolio, LocalDate asOf, Change change)
    {
        long days()
        {
            return ChronoUnit.DAYS.between(asOf, position.expiry());
        }

        String status()
        {
            if (change.previous() == null)
                return Messages.DerivativeIBNew;
            if (change.current() == null)
                return Messages.DerivativeIBAbsent;
            return change.unchanged() ? Messages.DerivativeReserveUnchanged : Messages.StatusUpdated;
        }

        String difference(Function<Position, Object> property)
        {
            var old = change.previous() == null ? null : property.apply(change.previous());
            var current = change.current() == null ? null : property.apply(change.current());
            if (format(old).equals(format(current)))
                return format(current);
            return (old == null ? "–" : format(old)) + " → " + (current == null ? "–" : format(current)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
        }

        String type()
        {
            return "PUT".equals(position.right()) ? Messages.DerivativeShortPut : Messages.DerivativeShortCall; //$NON-NLS-1$
        }
    }

    private static final ThreadLocal<DecimalFormat> DECIMAL = ThreadLocal
                    .withInitial(() -> new DecimalFormat("#,##0.00##########")); //$NON-NLS-1$

    private final TableViewer viewer;

    DerivativeTable(Composite parent)
    {
        this(parent, false);
    }

    DerivativeTable(Composite parent, boolean preview)
    {
        viewer = new TableViewer(parent, SWT.FULL_SELECTION | SWT.MULTI | SWT.VIRTUAL);
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        viewer.getTable().setHeaderVisible(true);
        viewer.getTable().setLinesVisible(true);
        CopyPasteSupport.enableFor(viewer);

        if (preview)
            column(Messages.ColumnStatus, SWT.LEFT, 130, Row::status);
        column(Messages.DerivativeUnderlying, SWT.LEFT, 90, row -> row.position.symbol());
        column(Messages.ColumnPortfolio, SWT.LEFT, 135, Row::portfolio);
        column(Messages.ColumnSecurityType, SWT.LEFT, 90, Row::type);
        column(Messages.DerivativeStrike, SWT.RIGHT, 80, row -> row.position.strike());
        column(Messages.DerivativeExpiry, SWT.LEFT, 105, row -> row.position.expiry());
        column(Messages.DerivativeReserveAsOf, SWT.LEFT, 105, Row::asOf);
        if (!preview)
            column(Messages.DerivativeDays, SWT.RIGHT, 74, Row::days);
        column(Messages.DerivativeContracts, SWT.RIGHT, preview ? 106 : 80,
                        row -> preview ? row.difference(Position::quantity) : row.position.quantity());
        column(Messages.DerivativeMultiplier, SWT.RIGHT, preview ? 110 : 79,
                        row -> preview ? row.difference(Position::multiplier) : row.position.multiplier());
        column(Messages.ColumnCurrency, SWT.LEFT, 73, row -> row.position.currency());
        if (!preview)
            column(Messages.DerivativeNominal, SWT.RIGHT, 160, row -> row.position.nominal());
        column(Messages.ColumnQuote, SWT.RIGHT, preview ? 135 : 76,
                        row -> preview ? row.difference(Position::mark) : row.position.mark());
        if (!preview)
            column(Messages.ColumnMarketValue, SWT.RIGHT, 108, row -> row.position.marketValue());
    }

    TableViewer getViewer()
    {
        return viewer;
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
                        label.equals(Messages.DerivativeExpiry));
    }

    static String format(Object value)
    {
        return switch (value)
        {
            case null -> ""; //$NON-NLS-1$
            case LocalDate date -> Values.Date.format(date);
            case BigDecimal amount -> DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : DECIMAL.get().format(amount);
            case Integer number -> DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : number.toString();
            default -> value.toString();
        };
    }

    private static String portfolioName(Map<String, String> portfolios, String id)
    {
        String name = portfolios.get(id);
        return name != null ? name : Messages.LabelUnknown + " (" + id.substring(0, 8) + ")"; //$NON-NLS-1$ //$NON-NLS-2$
    }

    static List<Row> rows(Snapshot snapshot, Map<String, String> portfolios, String selected)
    {
        return rows(snapshot, portfolios, selected, Map.of());
    }

    static List<Row> rows(Snapshot snapshot, Map<String, String> portfolios, String selected,
                    Map<String, LocalDate> dates)
    {
        if (snapshot == null)
            return List.of();

        return snapshot.positions().stream() //
                        .filter(p -> selected == null || selected.equals(p.portfolio())) //
                        .map(p -> new Row(p, portfolioName(portfolios, p.portfolio()),
                                        dates.getOrDefault(p.portfolio(), snapshot.asOf()), null)) //
                        .toList();
    }

    static List<Row> preview(Snapshot previous, Snapshot data, Map<String, String> portfolios,
                    Map<String, LocalDate> dates)
    {
        return DerivativeLedger.changes(previous, data).stream().map(change -> {
            var position = change.current() == null ? change.previous() : change.current();
            var day = change.current() == null ? dates.getOrDefault(position.portfolio(), previous.asOf()) : data.asOf();
            return new Row(position, portfolioName(portfolios, position.portfolio()), day, change);
        }).toList();
    }
}
