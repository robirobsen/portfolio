package name.abuchen.portfolio.datatransfer.ibflex;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.UUID;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Report;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Row;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Status;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;

/** One report, one target, one decision. Only a confirmed association can run without a preview. */
@SuppressWarnings("nls")
public final class IBActivitySync
{
    private static final String LINK = "name.abuchen.portfolio.ibkr.sync.v1.";
    private final Client client;
    private final Portfolio target;
    private final Map<String, Account> accounts;
    private final Report report;
    private final Snapshot prior;
    private final Snapshot positions;
    private final Plan plan;
    private final List<Row> rows;
    private final String binding;
    private final String last;
    private final Check check;

    public record Check(boolean blocked, boolean linked, boolean confirmPositions, Map<String, Long> cash,
                    Map<String, Long> shares)
    {
        public boolean balanced()
        {
            return cash.values().stream().allMatch(v -> v == 0) && shares.values().stream().allMatch(v -> v == 0);
        }
    }

    public static IBActivitySync prepare(Client client, Portfolio target, byte[] input)
    {
        var activity = IBActivity.parse(input);
        var snapshot = activity.positionsComplete() ? IBOptionPositions.parse(input, target.getUUID()) : null;
        return new IBActivitySync(client, target, activity, snapshot);
    }

    IBActivitySync(Client client, Portfolio target, Report report, Snapshot positions)
    {
        this.client = client;
        this.target = target;
        this.report = report;
        this.positions = positions;
        var id = target.getUUID();
        this.prior = DerivativeLedger.read(client, id);
        this.plan = reservePlan();
        this.accounts = resolveAccounts();
        this.rows = IBActivityImport.preview(client, target, accounts, report);
        var identity = new StringBuilder(id).append('/').append(report.account());
        new TreeMap<>(accounts).forEach((currency, account) -> identity.append('/').append(currency).append('/')
                        .append(account.getUUID()));
        this.binding = UUID.nameUUIDFromBytes(identity.toString().getBytes(StandardCharsets.UTF_8)).toString();
        this.last = client.getProperty(LINK + id);
        this.check = inspect(rows);
    }

    private Plan reservePlan()
    {
        return ReserveLedger.plans(client).stream().filter(p -> p.portfolio().equals(target.getUUID())).findFirst()
                        .orElse(null);
    }

    private Map<String, Account> resolveAccounts()
    {
        var result = new TreeMap<String, Account>();
        if (plan == null && target.getReferenceAccount() == null)
            throw new IllegalArgumentException();
        var ids = plan == null ? List.of(target.getReferenceAccount().getUUID()) : plan.accountsAt(report.to());
        for (var account : client.getAccounts())
            if (ids.contains(account.getUUID()) && !account.isRetired()
                            && result.put(account.getCurrencyCode(), account) != null)
                throw new IllegalArgumentException();
        if (result.isEmpty() || result.size() != ids.size())
            throw new IllegalArgumentException();
        return Map.copyOf(result);
    }

    private boolean hasCashCoverage()
    {
        if (!report.endingCash().keySet().containsAll(accounts.keySet()))
            return false;

        // Flex can retain an idle currency with a balance below PP precision. Both legs of FX still count as activity.
        for (var entry : report.endingCash().entrySet())
        {
            String currency = entry.getKey();
            if (accounts.containsKey(currency))
                continue;
            if (entry.getValue() != 0 || report.movements().stream().anyMatch(
                            m -> currency.equals(m.currency()) || currency.equals(m.otherCurrency())))
                return false;
        }
        return true;
    }

    private Check inspect(List<Row> candidates)
    {
        var through = last == null ? null : LocalDate.parse(last.substring(last.indexOf('/') + 1));
        boolean linked = last != null && last.equals(binding + "/" + through);
        boolean blocked = report.account().isBlank() || report.from().isAfter(report.to())
                        || !report.hasRequiredSections()
                        || report.to().isAfter(LocalDate.now()) || positions == null
                        || !positions.asOf().equals(report.to()) || !hasCashCoverage()
                        || (last != null && (!linked || report.to().isBefore(through)
                                        || report.from().isAfter(through.plusDays(1))))
                        || (prior != null && prior.asOf().isAfter(report.to()))
                        || (plan != null && !report.to().isAfter(plan.cutoff()) && !Objects.equals(prior, positions));
        var cash = new TreeMap<String, Long>();
        var shares = new TreeMap<String, Long>();
        accounts.forEach((unit, account) -> cash.put(unit, account.getCurrentAmount(report.to().plusDays(1).atStartOfDay())));
        for (var item : target.getTransactions())
        {
            if (item.getDateTime().toLocalDate().isAfter(report.to()))
                continue;
            var security = item.getSecurity();
            var isin = security.getIsin();
            if (isin == null || isin.isBlank())
                isin = "#" + security.getUUID();
            shares.merge(isin, item.getType().isPurchase() ? item.getShares() : -item.getShares(), Math::addExact);
        }

        for (var row : candidates)
        {
            if (row.status() != Status.READY)
                continue;
            var m = row.movement();
            LocalDate day = m.time().toLocalDate();
            if (day.isBefore(report.from()) || day.isAfter(report.to()) || !accounts.containsKey(m.currency())
                            || (plan != null && !plan.accountsAt(day).equals(plan.accountsAt(report.to()))))
                blocked = true;
            cash.merge(m.currency(), m.type().isDebit() ? -m.amount() : m.amount(), Math::addExact);
            if (m.type() == Type.TRANSFER_OUT)
                cash.merge(m.otherCurrency(), m.otherAmount(), Math::addExact);
            if (m.type() == Type.BUY || m.type() == Type.SELL)
                shares.merge(m.isin(), m.type() == Type.BUY ? m.shares() : -m.shares(), Math::addExact);
        }
        report.endingCash().forEach((currency, value) -> cash.merge(currency, Math.negateExact(value), Math::addExact));
        report.holdings().forEach((isin, value) -> shares.merge(isin, Math.negateExact(value), Math::addExact));
        shares.values().removeIf(v -> v == 0);
        boolean confirm = positions != null && DerivativeLedger.changes(prior, positions).stream()
                        .anyMatch(c -> c.current() == null || (c.previous() != null
                                        && c.current().multiplier() != c.previous().multiplier()));
        return new Check(blocked, linked, confirm, Map.copyOf(cash), Map.copyOf(shares));
    }

    public boolean canApply()
    {
        return !check.blocked() && check.balanced() && (count(Status.READY) > 0 || !check.linked()
                        || !Objects.equals(prior, positions) || !last.equals(binding + "/" + report.to()));
    }

    public boolean canRunAutomatically()
    {
        return canApply() && check.linked() && !check.confirmPositions() && count(Status.REVIEW) == 0;
    }

    public int apply(boolean automatic, ExchangeRateProviderFactory factory)
    {
        if (!canApply() || (automatic && !canRunAutomatically()) || !Objects.equals(reservePlan(), plan)
                        || !Objects.equals(prior, DerivativeLedger.read(client, target.getUUID()))
                        || !Objects.equals(last, client.getProperty(LINK + target.getUUID()))
                        || !accounts.equals(resolveAccounts()) || !check.equals(inspect(rows)))
            throw new IllegalArgumentException();

        int count = IBActivityImport.apply(client, target, accounts, report, rows);
        try
        {
            // Validate actual account and security legs before publishing the latest positions.
            if (count != count(Status.READY) || !inspect(List.of()).balanced())
                throw new IllegalArgumentException();
            if (plan != null)
            {
                var statements = new ArrayList<>(plan.statements());
                if (statements.getLast().asOf().equals(positions.asOf()))
                    statements.removeLast();
                statements.add(positions);
                var projected = new Plan(plan.portfolio(), plan.history(), statements, plan.assignments());
                if (ReserveProjection.calculate(client, projected, factory, report.to()).stale())
                    throw new IllegalArgumentException();
            }
            DerivativeLedger.storePortfolio(client, target.getUUID(), positions);
        }
        catch (RuntimeException e)
        {
            IBActivityImport.rollback(client, target, accounts, report, rows);
            throw new IllegalArgumentException();
        }
        client.setProperty(LINK + target.getUUID(), binding + "/" + report.to());
        return count;
    }

    public long count(Status status)
    {
        return rows.stream().filter(r -> r.status() == status).count();
    }

    public Check check()
    {
        return check;
    }

    public Report report()
    {
        return report;
    }

    public List<Row> rows()
    {
        return rows;
    }

    public Snapshot positions()
    {
        return positions;
    }

    public Snapshot prior()
    {
        return prior;
    }

    public long currentShares(String isin)
    {
        long shares = 0;
        for (var item : target.getTransactions())
        {
            if (item.getDateTime().toLocalDate().isAfter(report.to()))
                continue;
            var security = item.getSecurity();
            if (isin.equals(security.getIsin()) || isin.equals("#" + security.getUUID()))
                shares = Math.addExact(shares, item.getType().isPurchase() ? item.getShares() : -item.getShares());
        }
        return shares;
    }

    public Map<String, Account> accounts()
    {
        return accounts;
    }
}
