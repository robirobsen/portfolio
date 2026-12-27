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

import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.viewers.ColumnViewerSorter;
import name.abuchen.portfolio.ui.util.viewers.CopyPasteSupport;

final class DerivativeTable
{
    record Row(Position position, String portfolio, long days)
    {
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
        viewer = new TableViewer(parent, SWT.FULL_SELECTION | SWT.MULTI | SWT.VIRTUAL);
        viewer.setContentProvider(ArrayContentProvider.getInstance());
        viewer.getTable().setHeaderVisible(true);
        viewer.getTable().setLinesVisible(true);
        CopyPasteSupport.enableFor(viewer);

        column(Messages.DerivativeUnderlying, SWT.LEFT, 90, row -> row.position.symbol());
        column(Messages.ColumnPortfolio, SWT.LEFT, 135, Row::portfolio);
        column(Messages.ColumnSecurityType, SWT.LEFT, 90, Row::type);
        column(Messages.DerivativeStrike, SWT.RIGHT, 80, row -> row.position.strike());
        column(Messages.DerivativeExpiry, SWT.LEFT, 105, row -> row.position.expiry());
        column(Messages.DerivativeDays, SWT.RIGHT, 74, Row::days);
        column(Messages.DerivativeContracts, SWT.RIGHT, 80, row -> row.position.quantity());
        column(Messages.DerivativeMultiplier, SWT.RIGHT, 79, row -> row.position.multiplier());
        column(Messages.ColumnCurrency, SWT.LEFT, 73, row -> row.position.currency());
        column(Messages.DerivativeNominal, SWT.RIGHT, 160, row -> row.position.nominal());
        column(Messages.ColumnQuote, SWT.RIGHT, 76, row -> row.position.mark());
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
        if (snapshot == null)
            return List.of();

        return snapshot.positions().stream() //
                        .filter(p -> selected == null || selected.equals(p.portfolio())) //
                        .map(p -> new Row(p, portfolioName(portfolios, p.portfolio()),
                                        ChronoUnit.DAYS.between(snapshot.asOf(), p.expiry()))) //
                        .toList();
    }
}
