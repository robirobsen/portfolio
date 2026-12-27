package name.abuchen.portfolio.datatransfer.ibflex;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Movement;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Report;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.util.Isin;

/** Compares a single broker account with explicitly assigned cash accounts and a portfolio. */
@SuppressWarnings("nls")
public final class IBActivityImport
{
    public enum Status
    {
        READY, DUPLICATE, REVIEW
    }

    public record Row(Movement movement, Status status)
    {
    }

    private static final String PREFIX = "IBKR Flex #";
    private static final Pattern REFERENCE = Pattern.compile("(?:^|\\|\\s*)(Transaction|Trade)-ID:\\s*([^\\s|]+)");

    private static final Pattern CONTRACT = Pattern.compile(
                    "(?<![A-Z0-9])([A-Z0-9./_-]+)\\s+(\\d{2}[A-Z]{3}\\d{2})\\s+(\\d+(?:[.,]\\d+)?)\\s+([PC])\\b");

    private static final class References
    {
        private final Set<String> transactions = new HashSet<>();
        private final Set<String> trades = new HashSet<>();
        private final Set<String> contracts = new HashSet<>();

        void include(Movement movement)
        {
            var id = order(movement.id());
            var value = id.substring(id.indexOf(':') + 1);
            if (value.startsWith("tid-"))
                trades.add(value.substring(4));
            else
                transactions.add(value);
            var contract = contract(movement.note());
            if (contract != null)
                contracts.add(contract);
        }

        boolean otherContract(String note)
        {
            String name = contract(note);
            return name != null && !contracts.isEmpty() && !contracts.contains(name);
        }

        boolean contradicts(String note)
        {
            if (note == null)
                return false;
            var ids = REFERENCE.matcher(note);
            while (ids.find())
            {
                var comparable = "Trade".equals(ids.group(1)) ? trades : transactions;
                if (!comparable.isEmpty() && !comparable.contains(ids.group(2)))
                    return true;
            }
            return otherContract(note);
        }

        private static String contract(String text)
        {
            if (text == null)
                return null;
            var match = CONTRACT.matcher(text.toUpperCase(Locale.ROOT));
            if (!match.find())
                return null;
            var strike = new BigDecimal(match.group(3).replace(',', '.')).stripTrailingZeros().toPlainString();
            return String.join(" ", match.group(1), match.group(2), strike, match.group(4));
        }
    }

    private record Day(LocalDate date, String currency)
    {
    }

    private record Key(Day day, Type type, Security security)
    {
    }

    private record Reversal(Day day, Type type, long amount, String isin)
    {
        static Reversal of(Movement m)
        {
            var family = switch (m.type())
            {
                case FEES, FEES_REFUND -> Type.FEES;
                case TAXES, TAX_REFUND -> Type.TAXES;
                case DEPOSIT, REMOVAL -> Type.DEPOSIT;
                default -> null;
            };
            return family == null ? null : new Reversal(new Day(m.time().toLocalDate(), m.currency()), family,
                            m.amount(), m.isin());
        }
    }

    private record Amount(long amount, long shares, long fees, long taxes, long other)
    {
        Amount plus(Amount add)
        {
            return new Amount(Math.addExact(amount, add.amount), Math.addExact(shares, add.shares),
                            Math.addExact(fees, add.fees), Math.addExact(taxes, add.taxes), Math.addExact(other, add.other));
        }
    }

    private record Posting(Account account, AccountTransaction cash)
    {
        void insert()
        {
            if (cash.getCrossEntry() != null)
                cash.getCrossEntry().insert();
            else
                account.addTransaction(cash);
        }

        void remove(Client client)
        {
            if (cash.getCrossEntry() instanceof BuySellEntry trade)
                trade.getPortfolio().shallowDeleteTransaction(trade.getPortfolioTransaction(), client);
            else if (cash.getCrossEntry() instanceof AccountTransferEntry transfer)
                transfer.getTargetAccount().shallowDeleteTransaction(transfer.getTargetTransaction(), client);
            account.shallowDeleteTransaction(cash, client);
        }

        Transaction other()
        {
            return cash.getCrossEntry() == null ? null : cash.getCrossEntry().getCrossTransaction(cash);
        }
    }

    // Keep the approved model objects with the preview. An equal-looking row in a different file is not an approval.
    private static final class Preview extends AbstractList<Row>
    {
        private final Client client;
        private final Portfolio target;
        private final Map<String, Account> accounts;
        private final Report report;
        private final List<Row> rows;
        private final List<Posting> ready;
        private boolean inserted;

        private Preview(IBActivityImport comparison)
        {
            client = comparison.client;
            target = comparison.target;
            accounts = comparison.accounts;
            report = comparison.report;
            rows = comparison.rows();
            ready = rows.stream().filter(r -> r.status() == Status.READY)
                            .map(r -> comparison.prepare(r.movement())).toList();
        }

        @Override
        public Row get(int index)
        {
            return rows.get(index);
        }

        @Override
        public int size()
        {
            return rows.size();
        }

        void undo()
        {
            for (var posting : ready.reversed())
                posting.remove(client);
            inserted = false;
        }
    }

    private final Client client;
    private final Portfolio target;
    private final Map<String, Account> accounts;
    private final Report report;
    private final Map<String, List<Security>> securities = new HashMap<>();
    private final Map<Transaction, Object> owners = new HashMap<>();
    private final Map<String, List<Transaction>> bySource = new HashMap<>();
    private final Map<String, Status> identified = new HashMap<>();
    private final Set<String> legacyIds = new HashSet<>();
    private final Map<Key, Amount> incoming = new HashMap<>();
    private final Map<Key, References> references = new HashMap<>();
    private final Map<Key, Amount> booked = new HashMap<>();
    private final Map<Day, List<AccountTransaction>> existing = new HashMap<>();
    private final Set<Key> conflicts = new HashSet<>();

    private IBActivityImport(Client client, Portfolio target, Map<String, Account> accounts, Report report)
    {
        if (target == null || !client.getPortfolios().contains(target) || target.isRetired()
                        || report.account() == null || report.account().isBlank() || report.from() == null
                        || report.to() == null || report.from().isAfter(report.to()))
            throw new IllegalArgumentException();

        this.client = client;
        this.target = target;
        this.accounts = Map.copyOf(accounts);
        this.report = report;
        this.accounts.forEach((currency, account) -> {
            if (!currency.equals(account.getCurrencyCode()) || account.isRetired()
                            || !client.getAccounts().contains(account) || CurrencyUnit.getInstance(currency) == null)
                throw new IllegalArgumentException();
        });
        for (var security : client.getSecurities())
            if (security.getIsin() != null)
                securities.computeIfAbsent(security.getIsin(), key -> new ArrayList<>()).add(security);

        for (var account : client.getAccounts())
            for (var cash : account.getTransactions())
                index(account, cash);
        for (var portfolio : client.getPortfolios())
            for (var trade : portfolio.getTransactions())
                index(portfolio, trade);

        var ids = new HashSet<String>();
        for (var m : report.movements())
            if (!ids.add(m.id()) || !valid(m, false))
                identified.put(m.id(), Status.REVIEW);

        for (var m : report.movements())
        {
            if (identified.containsKey(m.id()))
                continue;
            var previous = bySource.get(source(m));
            if (previous != null)
                identified.put(m.id(), matches(prepare(m), previous) ? Status.DUPLICATE : Status.REVIEW);
            else
            {
                var key = key(m);
                incoming.merge(key, amount(m), Amount::plus);
                references.computeIfAbsent(key, ignored -> new References()).include(m);
            }
        }

        // Remove exact source matches from both sides before comparing aggregated legacy fills.
        var matched = new HashSet<String>();
        for (var m : report.movements())
            if (identified.get(m.id()) == Status.DUPLICATE)
                matched.add(source(m));

        for (var account : this.accounts.values())
            for (var cash : account.getTransactions())
                if (cash.getSource() == null || !matched.contains(cash.getSource()))
                    indexLegacy(account, cash);
        for (var trade : target.getTransactions())
        {
            if (trade.getCrossEntry() instanceof BuySellEntry pair
                            && this.accounts.get(trade.getCurrencyCode()) == pair.getAccount()
                            && owners.get(pair.getAccountTransaction()) == pair.getAccount())
                continue;
            var type = trade.getType().isPurchase() ? Type.BUY : Type.SELL;
            for (var currency : this.accounts.keySet())
                conflicts.add(new Key(new Day(trade.getDateTime().toLocalDate(), currency), type, trade.getSecurity()));
        }
    }

    private void index(Object owner, Transaction tx)
    {
        owners.put(tx, owner);
        if (tx.getSource() != null && tx.getSource().startsWith(PREFIX))
            bySource.computeIfAbsent(tx.getSource(), id -> new ArrayList<>()).add(tx);
        if (tx.getNote() != null)
        {
            var ids = REFERENCE.matcher(tx.getNote());
            while (ids.find())
                legacyIds.add(("Trade".equals(ids.group(1)) ? "tid-" : "") + ids.group(2));
        }
    }

    private void indexLegacy(Account owner, AccountTransaction tx)
    {
        var day = new Day(tx.getDateTime().toLocalDate(), owner.getCurrencyCode());
        // Known IDs outside this reporting window do not make a recurring commission ambiguous.
        if (tx.getSource() != null && tx.getSource().startsWith(PREFIX)
                        && (day.date().isBefore(report.from()) || day.date().isAfter(report.to())))
            return;
        var key = new Key(day, tx.getType(), tx.getSecurity());
        existing.computeIfAbsent(day, ignored -> new ArrayList<>()).add(tx);
        var detail = BuySellEntry.portfolioTransactionOrSelf(tx);
        var evidence = references.get(key);
        if (evidence != null && (evidence.contradicts(tx.getNote()) || evidence.contradicts(detail.getNote())))
            conflicts.add(key);
        long other = 0;
        if (tx.getType() == Type.BUY || tx.getType() == Type.SELL)
        {
            if (!(tx.getCrossEntry() instanceof BuySellEntry pair) || pair.getPortfolio() != target
                            || pair.getAccount() != owner || owners.get(detail) != target)
                conflicts.add(key);
        }
        else if (tx.getType() == Type.TRANSFER_OUT)
        {
            if (tx.getCrossEntry() instanceof AccountTransferEntry transfer && transfer.getSourceAccount() == owner
                            && transfer.getTargetAccount() == accounts.get(transfer.getTargetTransaction().getCurrencyCode())
                            && owners.get(transfer.getTargetTransaction()) == transfer.getTargetAccount())
                other = transfer.getTargetTransaction().getAmount();
            else
                conflicts.add(key);
        }
        if (tx.getSource() != null && tx.getSource().startsWith(PREFIX))
            conflicts.add(key);
        booked.merge(key, new Amount(tx.getAmount(), detail.getShares(), detail.getUnitSum(Unit.Type.FEE).getAmount(),
                        detail.getUnitSum(Unit.Type.TAX).getAmount(), other), Amount::plus);
    }

    private Security security(Movement m)
    {
        var candidates = securities.get(m.isin());
        return candidates != null && candidates.size() == 1 ? candidates.getFirst() : null;
    }

    private Key key(Movement m)
    {
        return new Key(new Day(m.time().toLocalDate(), m.currency()), m.type(), security(m));
    }

    private static Amount amount(Movement m)
    {
        return new Amount(m.amount(), m.shares(), m.fees(), m.taxes(), m.otherAmount());
    }

    private static boolean trade(Type type)
    {
        return type == Type.BUY || type == Type.SELL;
    }

    private boolean valid(Movement m, boolean legacyPurchase)
    {
        if (m.review() || m.id() == null || m.id().isBlank() || m.time() == null || m.type() == null
                        || m.currency() == null || !accounts.containsKey(m.currency()) || m.amount() <= 0
                        || m.fees() < 0 || m.taxes() < 0 || m.shares() < 0)
            return false;
        var date = m.time().toLocalDate();
        if (date.isBefore(report.from()) || date.isAfter(report.to()) || date.isAfter(LocalDate.now()))
            return false;
        var type = m.type();
        if (type.isReserve() || type == Type.TRANSFER_IN)
            return false;

        if (m.isin() != null)
        {
            var security = security(m);
            if (security == null || security.isRetired() || !m.isin().matches(Isin.PATTERN) || !Isin.isValid(m.isin())
                            || (!legacyPurchase && !m.currency().equals(security.getCurrencyCode())))
                return false;
            if (!trade(type) && type != Type.DIVIDENDS && type != Type.TAXES && type != Type.TAX_REFUND
                            && type != Type.FEES && type != Type.FEES_REFUND)
                return false;
        }
        else if (trade(type) || type == Type.DIVIDENDS)
            return false;

        if (trade(type) ? m.shares() == 0 : type != Type.DIVIDENDS && m.shares() != 0)
            return false;
        if (!trade(type) && type != Type.DIVIDENDS && (m.fees() != 0
                        || (m.taxes() != 0 && type != Type.INTEREST && type != Type.OPTION_PREMIUM)))
            return false;
        if (m.fees() > Long.MAX_VALUE - m.taxes())
            return false;
        long cost = m.fees() + m.taxes();
        if (type.isDebit() ? m.amount() <= cost : m.amount() > Long.MAX_VALUE - cost)
            return false;
        if (type == Type.TRANSFER_OUT)
            return m.otherAmount() > 0 && m.otherCurrency() != null && accounts.containsKey(m.otherCurrency())
                            && !m.currency().equals(m.otherCurrency()) && rate(m).signum() > 0;
        return m.otherAmount() == 0 && (m.otherCurrency() == null || m.otherCurrency().isBlank());
    }

    private String source(Movement m)
    {
        var id = report.account().strip() + "\n" + m.id();
        return PREFIX + UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean same(Transaction a, Transaction b)
    {
        return a.getClass() == b.getClass() && a.getDateTime().equals(b.getDateTime())
                        && a.getCurrencyCode().equals(b.getCurrencyCode()) && a.getAmount() == b.getAmount()
                        && a.getSecurity() == b.getSecurity() && a.getShares() == b.getShares()
                        && Objects.equals(a.getNote(), b.getNote()) && Objects.equals(a.getSource(), b.getSource())
                        && a.getUnitSum(Unit.Type.FEE).equals(b.getUnitSum(Unit.Type.FEE))
                        && a.getUnitSum(Unit.Type.TAX).equals(b.getUnitSum(Unit.Type.TAX))
                        && a.getUnit(Unit.Type.GROSS_VALUE).map(Unit::getForex)
                                        .equals(b.getUnit(Unit.Type.GROSS_VALUE).map(Unit::getForex));
    }

    private boolean matches(Posting expected, List<Transaction> previous)
    {
        var other = expected.other();
        if (previous.size() != (other == null ? 1 : 2))
            return false;
        for (var tx : previous)
        {
            if (!(tx instanceof AccountTransaction cash) || cash.getType() != expected.cash().getType()
                            || owners.get(cash) != expected.account() || !same(cash, expected.cash()))
                continue;
            if (other == null)
                return cash.getCrossEntry() == null;
            if (cash.getCrossEntry() == null)
                return false;
            var actual = cash.getCrossEntry().getCrossTransaction(cash);
            if (!previous.contains(actual) || actual.getCrossEntry() != cash.getCrossEntry() || !same(actual, other))
                return false;
            return switch (cash.getCrossEntry())
            {
                case BuySellEntry trade -> owners.get(actual) == target && trade.getPortfolio() == target
                                && trade.getAccount() == expected.account()
                                && trade.getPortfolioTransaction().getType() == ((PortfolioTransaction) other).getType();
                case AccountTransferEntry fx -> owners.get(actual) == fx.getTargetAccount()
                                && fx.getTargetAccount() == accounts.get(other.getCurrencyCode())
                                && fx.getSourceAccount() == expected.account()
                                && fx.getTargetTransaction().getType() == Type.TRANSFER_IN;
                default -> false;
            };
        }
        return false;
    }

    private static String order(String id)
    {
        return id == null ? "" : id.replaceFirst(":(fee|tax)$", "");
    }

    private Status status(Movement m)
    {
        var exact = identified.get(m.id());
        if (exact != null)
            return exact;
        var key = key(m);
        if (conflicts.contains(key))
            return Status.REVIEW;
        if (booked.containsKey(key))
            return booked.get(key).equals(incoming.get(key)) ? Status.DUPLICATE : Status.REVIEW;
        var id = order(m.id());
        if (legacyIds.contains(id.substring(id.indexOf(':') + 1)))
            return Status.REVIEW;
        if (similar(key, m.amount(), incoming.get(key).amount()))
            return Status.REVIEW;
        if (m.type() == Type.TRANSFER_OUT && similar(new Key(new Day(key.day().date(), m.otherCurrency()),
                        Type.TRANSFER_IN, null), m.otherAmount(), incoming.get(key).other()))
            return Status.REVIEW;
        return Status.READY;
    }

    // Settlement dates and older PP imports can differ from the trade date and net separate charges into a trade.
    private boolean similar(Key key, long amount, long total)
    {
        for (long offset = -31; offset <= 31; offset++)
        {
            var day = new Day(key.day().date().plusDays(offset), key.day().currency());
            var dated = new Key(day, key.type(), key.security());
            var prior = booked.get(dated);
            if (conflicts.contains(dated) && trade(key.type()))
                return true;
            // Flat option commissions recur across contracts. A known different contract cannot be this fee.
            var refs = key.type() == Type.FEES && offset != 0 ? references.get(key) : null;
            var entries = existing.getOrDefault(day, List.of());
            if (refs != null && prior != null && entries.stream().filter(tx -> tx.getType() == Type.FEES)
                            .allMatch(tx -> refs.otherContract(tx.getNote())))
                prior = null;
            if (prior != null && (prior.amount() == amount || prior.amount() == total
                            || key.type() == Type.TRANSFER_OUT || key.type() == Type.TRANSFER_IN))
                return true;
            for (var tx : entries)
            {
                if (refs != null && tx.getType() == Type.FEES && refs.otherContract(tx.getNote()))
                    continue;
                var detail = BuySellEntry.portfolioTransactionOrSelf(tx);
                var value = switch (key.type())
                {
                    case FEES -> detail.getUnitSum(Unit.Type.FEE).getAmount();
                    case TAXES -> detail.getUnitSum(Unit.Type.TAX).getAmount();
                    default -> 0;
                };
                if (value == amount || value == total)
                    return true;
                if (tx.getType().isDebit() != key.type().isDebit())
                    continue;
                if (trade(key.type()) && tx.getSecurity() != key.security())
                    continue;
                if (tx.getAmount() == amount || tx.getAmount() == total || detail.getGrossValue().getAmount() == amount
                                || detail.getGrossValue().getAmount() == total)
                    return true;
            }
        }
        return false;
    }

    // A missing purchase or a conflicting historical execution can otherwise leave a sale unbacked.
    private Set<String> uncertainTrades(List<Row> rows)
    {
        var blocked = new HashSet<String>();
        var positions = new HashMap<String, TreeMap<LocalDate, Long>>();
        for (var row : rows)
        {
            var m = row.movement();
            if (!trade(m.type()) || m.isin() == null)
                continue;
            if (row.status() == Status.REVIEW)
                blocked.add(m.isin());
            else if (row.status() == Status.READY)
                positions.computeIfAbsent(m.isin(), ignored -> new TreeMap<>()).merge(m.time().toLocalDate(),
                                m.type() == Type.BUY ? m.shares() : -m.shares(), Math::addExact);
        }

        for (var tx : target.getTransactions())
        {
            var dates = tx.getSecurity() == null ? null : positions.get(tx.getSecurity().getIsin());
            if (dates != null && !tx.getDateTime().toLocalDate().isAfter(report.to()))
                dates.merge(tx.getDateTime().toLocalDate(), tx.getType().isPurchase() ? tx.getShares() : -tx.getShares(),
                                Math::addExact);
        }
        positions.forEach((isin, dates) -> {
            long quantity = 0;
            for (var change : dates.entrySet())
            {
                quantity = Math.addExact(quantity, change.getValue());
                if (quantity < 0 && !change.getKey().isBefore(report.from()))
                    blocked.add(isin);
            }
        });
        return blocked;
    }

    private List<Row> rows()
    {
        var rows = new ArrayList<Row>();
        var blocked = new HashSet<String>();
        var duplicate = new HashSet<String>();
        var debits = new HashSet<Reversal>();
        var credits = new HashSet<Reversal>();
        for (var m : report.movements())
        {
            var status = status(m);
            rows.add(new Row(m, status));
            var reversal = m.type() != null && m.time() != null ? Reversal.of(m) : null;
            if (reversal != null)
                (m.type().isDebit() ? debits : credits).add(reversal);
            if (status == Status.REVIEW)
                blocked.add(order(m.id()));
            else if (status == Status.DUPLICATE && !identified.containsKey(m.id()))
                duplicate.add(order(m.id()));
        }
        debits.retainAll(credits);
        var uncertain = uncertainTrades(rows);
        for (var row : rows)
        {
            var m = row.movement();
            if (row.status() == Status.READY && (debits.contains(Reversal.of(m))
                            || trade(m.type()) && uncertain.contains(m.isin())))
                blocked.add(order(m.id()));
        }
        // Never add a standalone leg of an ambiguous order or charge commission again for a legacy execution.
        return rows.stream().map(row -> {
            var id = order(row.movement().id());
            if (row.status() == Status.READY && (blocked.contains(id) || duplicate.contains(id)))
                return new Row(row.movement(), Status.REVIEW);
            if (row.status() == Status.REVIEW && linkedLegacyDuplicate(row.movement()))
                return new Row(row.movement(), Status.DUPLICATE);
            return row;
        }).toList();
    }

    // Only classify an existing linked pair. Neither exception may qualify a new entry for insertion.
    private boolean linkedLegacyDuplicate(Movement m)
    {
        boolean purchase = m.type() == Type.BUY;
        if ((!purchase && m.type() != Type.DEPOSIT) || !valid(m, purchase) || bySource.containsKey(source(m)))
            return false;
        var security = security(m);
        if (purchase && m.currency().equals(security.getCurrencyCode()))
            return false;
        var day = m.time().toLocalDate();
        var owner = accounts.get(m.currency());
        var candidates = existing.getOrDefault(new Day(day, m.currency()), List.of()).stream()
                        .filter(tx -> tx.getAmount() == m.amount() && (purchase ? tx.getType() == Type.BUY
                                        && tx.getSecurity() == security : tx.getType().isCredit()))
                        .limit(2).toList();
        if (candidates.size() != 1)
            return false;
        var cash = candidates.getFirst();
        if (cash.getCrossEntry() == null || owners.get(cash) != owner || cash.getShares() != 0
                        || !m.currency().equals(cash.getCurrencyCode()) || cash.getUnits().findAny().isPresent())
            return false;
        for (var other : report.movements())
        {
            if (other == m)
                continue;
            if (order(m.id()).equals(order(other.id())))
                return false;
            if (other.time() == null || !other.time().toLocalDate().equals(day))
                continue;
            if (m.currency().equals(other.currency()) && m.amount() == other.amount()
                            && (!purchase || m.isin().equals(other.isin())))
                return false;
            if (!purchase && m.currency().equals(other.otherCurrency()) && m.amount() == other.otherAmount())
                return false;
        }
        var references = new References();
        references.include(m);
        var other = cash.getCrossEntry().getCrossTransaction(cash);
        if (other == null || other.getCrossEntry() != cash.getCrossEntry() || !cash.getDateTime().equals(other.getDateTime())
                        || other.getAmount() != m.amount() || !m.currency().equals(other.getCurrencyCode())
                        || references.contradicts(cash.getNote()) || references.contradicts(other.getNote())
                        || cash.getSource() != null || other.getSource() != null)
            return false;
        if (!purchase)
            return cash.getType() == Type.TRANSFER_IN && cash.getSecurity() == null
                            && cash.getCrossEntry() instanceof AccountTransferEntry fx && fx.getTargetAccount() == owner
                            && fx.getTargetTransaction() == cash && fx.getSourceTransaction() == other
                            && fx.getSourceTransaction().getType() == Type.TRANSFER_OUT && fx.getSourceAccount() != null
                            && owners.get(other) == fx.getSourceAccount() && !accounts.containsValue(fx.getSourceAccount())
                            && m.currency().equals(fx.getSourceAccount().getCurrencyCode()) && other.getSecurity() == null
                            && other.getShares() == 0 && other.getUnits().findAny().isEmpty();

        if (!(cash.getCrossEntry() instanceof BuySellEntry pair) || pair.getAccount() != owner
                        || pair.getAccountTransaction() != cash || pair.getPortfolio() != target || owners.get(other) != target
                        || pair.getPortfolioTransaction() != other || pair.getPortfolioTransaction().getType() != PortfolioTransaction.Type.BUY
                        || other.getSecurity() != security || other.getShares() != m.shares()
                        || other.getUnitSum(Unit.Type.FEE).getAmount() != m.fees()
                        || other.getUnitSum(Unit.Type.TAX).getAmount() != m.taxes())
            return false;
        var amounts = other.getUnits().filter(unit -> unit.getType() == Unit.Type.GROSS_VALUE).toList();
        if (amounts.size() != 1)
            return false;
        var gross = amounts.getFirst();
        return gross.getAmount().equals(Money.of(m.currency(), m.amount() - m.fees() - m.taxes()))
                        && gross.getForex() != null && gross.getForex().getAmount() > 0
                        && gross.getForex().getCurrencyCode().equals(security.getCurrencyCode())
                        && gross.getExchangeRate() != null && gross.getExchangeRate().signum() > 0
                        && Unit.isWithinRoundingTolerance(gross.getAmount(), gross.getForex(), gross.getExchangeRate());
    }

    private static BigDecimal rate(Movement m)
    {
        return BigDecimal.valueOf(m.amount()).divide(BigDecimal.valueOf(m.otherAmount()), 10, RoundingMode.HALF_UP);
    }

    private Posting prepare(Movement m)
    {
        var account = accounts.get(m.currency());
        var security = security(m);
        var source = source(m);
        String note = m.note() == null ? null : m.note().replace(report.account(), "").strip();
        AccountTransaction cash;
        Transaction detail;
        if (trade(m.type()))
        {
            var pair = new BuySellEntry(target, account);
            pair.setType(m.type() == Type.BUY ? PortfolioTransaction.Type.BUY : PortfolioTransaction.Type.SELL);
            pair.setDate(m.time());
            pair.setAmount(m.amount());
            pair.setCurrencyCode(m.currency());
            pair.setSecurity(security);
            pair.setShares(m.shares());
            pair.setSource(source);
            pair.setNote(note);
            cash = pair.getAccountTransaction();
            detail = pair.getPortfolioTransaction();
        }
        else if (m.type() == Type.TRANSFER_OUT)
        {
            var fx = new AccountTransferEntry(account, accounts.get(m.otherCurrency()));
            fx.setDate(m.time());
            fx.setSource(source);
            fx.setNote(note);
            cash = fx.getSourceTransaction();
            cash.setCurrencyCode(m.currency());
            cash.setAmount(m.amount());
            var credit = fx.getTargetTransaction();
            credit.setCurrencyCode(m.otherCurrency());
            credit.setAmount(m.otherAmount());
            cash.addUnit(new Unit(Unit.Type.GROSS_VALUE, cash.getMonetaryAmount(), credit.getMonetaryAmount(), rate(m)));
            detail = cash;
        }
        else
        {
            cash = new AccountTransaction(m.time(), m.currency(), m.amount(), security, m.type());
            cash.setSource(source);
            cash.setNote(note);
            cash.setShares(m.shares());
            detail = cash;
        }
        if (m.fees() > 0)
            detail.addUnit(new Unit(Unit.Type.FEE, Money.of(m.currency(), m.fees())));
        if (m.taxes() > 0)
            detail.addUnit(new Unit(Unit.Type.TAX, Money.of(m.currency(), m.taxes())));
        return new Posting(account, cash);
    }

    /** Retain the returned list itself for apply and rollback. */
    public static List<Row> preview(Client client, Portfolio target, Map<String, Account> accounts, Report report)
    {
        return new Preview(new IBActivityImport(client, target, accounts, report));
    }

    private static Preview requirePreview(Client client, Portfolio target, Map<String, Account> accounts, Report report,
                    List<Row> expected)
    {
        if (!(expected instanceof Preview approved) || client != approved.client || target != approved.target
                        || !approved.accounts.equals(accounts) || !approved.report.equals(report))
            throw new IllegalArgumentException();
        return approved;
    }

    /** Apply all ready rows from an unchanged preview on the model thread. Returns the count of broker movements. */
    public static int apply(Client client, Portfolio target, Map<String, Account> accounts, Report report, List<Row> expected)
    {
        var approved = requirePreview(client, target, accounts, report, expected);
        var current = new Preview(new IBActivityImport(client, target, accounts, report));
        if (approved.inserted || !approved.equals(current))
            throw new IllegalArgumentException();
        for (int i = 0; i < approved.ready.size(); i++)
            if (approved.ready.get(i).cash().getSecurity() != current.ready.get(i).cash().getSecurity())
                throw new IllegalArgumentException();

        try
        {
            for (var posting : approved.ready)
                posting.insert();
            approved.inserted = true;
            return approved.ready.size();
        }
        catch (RuntimeException e)
        {
            approved.undo();
            throw e;
        }
    }

    /** Undo this exact batch if a subsequent update in the same model operation fails. */
    public static void rollback(Client client, Portfolio target, Map<String, Account> accounts, Report report,
                    List<Row> expected)
    {
        var approved = requirePreview(client, target, accounts, report, expected);
        if (approved.inserted)
            approved.undo();
    }
}
