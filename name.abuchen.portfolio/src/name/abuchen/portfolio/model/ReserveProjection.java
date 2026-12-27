package name.abuchen.portfolio.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.ExchangeRateTimeSeries;
import name.abuchen.portfolio.money.MonetaryException;
import name.abuchen.portfolio.money.Values;

/** A read-only series of put funding shortfalls, independent of the client's cash transactions. */
public final class ReserveProjection
{
    /** Amounts are in minor units of the plan currency. Positive changes increase the reserve. */
    public record Row(LocalDate date, LocalDate asOf, String note, long change, long balance, long nominal, long cash,
                    boolean imported)
    {
    }

    /** If stale, the last row predates an unresolved expiry and is not a current valuation. */
    public record Result(List<Row> rows, boolean stale)
    {
        public Result
        {
            rows = List.copyOf(rows);
        }
    }

    private ReserveProjection()
    {
    }

    /**
     * Keep historical amounts fixed. Revalue only on statement and cash event days, once per day.
     * Missing references, exchange rates and unrepresentable amounts throw IllegalArgumentException.
     */
    public static Result calculate(Client client, Plan plan, ExchangeRateProviderFactory factory, LocalDate today)
    {
        try
        {
            return project(client, plan, factory, today);
        }
        catch (ArithmeticException e)
        {
            throw new IllegalArgumentException(e);
        }
    }

    private static Result project(Client client, Plan plan, ExchangeRateProviderFactory factory, LocalDate today)
    {
        var ids = new HashSet<>(plan.accounts());
        if (client.getPortfolios().stream().filter(p -> plan.portfolio().equals(p.getUUID())).count() != 1)
            throw new IllegalArgumentException();

        var rows = new ArrayList<Row>();
        for (var entry : plan.history())
            rows.add(new Row(entry.date(), entry.asOf(), entry.note(), entry.change(), entry.balance(), entry.nominal(),
                            entry.cash(), true));

        var cutoff = plan.cutoff();
        if (cutoff.isAfter(today))
            throw new IllegalArgumentException();

        var statements = new TreeMap<LocalDate, Snapshot>();
        var events = new TreeMap<LocalDate, Map<String, Long>>();
        for (var statement : plan.statements())
        {
            statements.put(statement.asOf(), statement);
            if (statement.asOf().isAfter(cutoff) && !statement.asOf().isAfter(today))
                events.put(statement.asOf(), new HashMap<>());
        }
        if (statements.floorEntry(cutoff) == null)
            throw new IllegalArgumentException();

        // Both sides of transfers already exist on their respective PP accounts.
        var cash = new HashMap<String, Long>();
        for (var account : client.getAccounts())
        {
            if (!plan.accounts().contains(account.getUUID()))
                continue;
            if (!ids.remove(account.getUUID()))
                throw new IllegalArgumentException();

            var currency = account.getCurrencyCode();
            if (currency == null)
                throw new IllegalArgumentException();
            cash.merge(currency, account.getCurrentAmount(cutoff.plusDays(1).atStartOfDay()), Math::addExact);
            for (var tx : account.getTransactions())
            {
                var day = tx.getDateTime().toLocalDate();
                if (day.isAfter(today))
                    continue;
                if (tx.getType().isReserve() || !currency.equals(tx.getCurrencyCode()))
                    throw new IllegalArgumentException();
                if (day.isAfter(cutoff))
                {
                    long amount = tx.getType().isDebit() ? Math.negateExact(tx.getAmount()) : tx.getAmount();
                    events.computeIfAbsent(day, key -> new HashMap<>()).merge(currency, amount, Math::addExact);
                }
            }
        }
        if (!ids.isEmpty())
            throw new IllegalArgumentException();

        for (var event : events.entrySet())
        {
            var day = event.getKey();
            event.getValue().forEach((currency, amount) -> cash.merge(currency, amount, Math::addExact));
            var statement = statements.floorEntry(day).getValue();
            // Expiry alone cannot distinguish an assignment, a close or a lapse.
            if (expired(statement, plan.portfolio(), day))
                continue;

            long available = available(cash, plan.currency(), factory, day);
            long nominal = nominal(statement, plan, factory, day);
            long balance = nominal == 0 ? 0 : Math.max(0, Math.subtractExact(nominal, available));
            rows.add(new Row(day, statement.asOf(), "", balance - rows.getLast().balance(), balance, nominal, //$NON-NLS-1$
                            available, false));
        }

        return new Result(rows, expired(statements.floorEntry(today).getValue(), plan.portfolio(), today));
    }

    private static boolean isPut(DerivativeLedger.Position position, String portfolio)
    {
        return portfolio.equals(position.portfolio()) && "PUT".equals(position.right()); //$NON-NLS-1$
    }

    private static boolean expired(Snapshot snapshot, String portfolio, LocalDate day)
    {
        return snapshot.positions().stream().anyMatch(p -> isPut(p, portfolio) && p.expiry().isBefore(day));
    }

    private static long nominal(Snapshot statement, Plan plan, ExchangeRateProviderFactory factory, LocalDate day)
    {
        var sum = BigDecimal.ZERO;
        for (var position : statement.positions())
        {
            if (isPut(position, plan.portfolio()))
                sum = sum.add(position.nominal().multiply(rate(factory, position.currency(), plan.currency(), day)));
        }
        return sum.movePointRight(Values.Money.precision()).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static long available(Map<String, Long> cash, String currency, ExchangeRateProviderFactory factory,
                    LocalDate day)
    {
        var sum = BigDecimal.ZERO;
        for (var amount : cash.entrySet())
        {
            if (amount.getValue() != 0)
            {
                var fx = rate(factory, amount.getKey(), currency, day);
                sum = sum.add(BigDecimal.valueOf(amount.getValue()).multiply(fx));
            }
        }
        return sum.setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    /** Target units per source unit, using only observations on or before day. */
    public static BigDecimal rate(ExchangeRateProviderFactory factory, String source, String target, LocalDate day)
    {
        if (source.equals(target))
            return BigDecimal.ONE;

        try
        {
            // A missing series would otherwise silently fall back to parity.
            if (!factory.hasTimeSeries(source, target))
                throw new IllegalArgumentException();
            return checkedRate(factory.getTimeSeries(source, target), day);
        }
        catch (ArithmeticException | MonetaryException e)
        {
            throw new IllegalArgumentException(e);
        }
    }

    private static BigDecimal checkedRate(ExchangeRateTimeSeries series, LocalDate day)
    {
        // Chained rates carry the requested date even if an underlying quote is from the future.
        for (var component : series.getComposition())
            checkedRate(component, day);
        var rate = series.lookupRate(day).orElseThrow(IllegalArgumentException::new);
        if (rate.getTime().isAfter(day) || rate.getValue().signum() <= 0)
            throw new IllegalArgumentException();
        return rate.getValue();
    }
}
