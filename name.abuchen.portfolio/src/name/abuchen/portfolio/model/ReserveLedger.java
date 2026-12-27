package name.abuchen.portfolio.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.money.CurrencyUnit;

/** Immutable opening history plus the position statements needed to replay later cash and option changes. */
@SuppressWarnings("nls")
public final class ReserveLedger
{
    private static final String PROPERTY = "name.abuchen.portfolio.reserve.v1";
    private static final String CONFIGURED = "name.abuchen.portfolio.reserve.v2";
    private static final int MAX_LENGTH = 16 * 1024 * 1024;

    private ReserveLedger()
    {
    }

    /** Amounts are in minor units. A build increases the requirement. Cash can be negative. */
    public record Entry(String uuid, LocalDate date, LocalDate asOf, String note, long change, long balance,
                    long nominal, long cash)
    {
        public Entry
        {
            require(validId(uuid) && date != null && asOf != null && note != null);
            require(nominal >= 0 && balance >= 0 && change != 0);
            require(balance == Math.max(0, Math.subtractExact(nominal, cash)));
        }
    }

    public record Assignment(LocalDate effective, List<String> accounts, String currency)
    {
        public Assignment
        {
            accounts = List.copyOf(accounts);
            require(effective != null && !effective.isAfter(LocalDate.now()));
            require(currency != null && CurrencyUnit.getInstance(currency) != null);
            require(!accounts.isEmpty() && accounts.stream().allMatch(ReserveLedger::validId));
            require(new HashSet<>(accounts).size() == accounts.size());
        }
    }

    public record Plan(String portfolio, List<Entry> history, List<Snapshot> statements, List<Assignment> assignments)
    {
        public Plan(String portfolio, List<String> accounts, String currency, List<Entry> history, List<Snapshot> statements)
        {
            this(portfolio, history, statements, List.of(new Assignment(history.isEmpty() && !statements.isEmpty()
                            ? statements.getFirst().asOf() : LocalDate.MIN, accounts, currency)));
        }

        public Plan
        {
            history = List.copyOf(history);
            statements = List.copyOf(statements);
            assignments = List.copyOf(assignments);
            require(validId(portfolio) && !statements.isEmpty() && !assignments.isEmpty());

            var ids = new HashSet<String>();
            var last = LocalDate.MIN;
            long total = 0;
            for (var entry : history)
            {
                require(ids.add(entry.uuid()) && !entry.date().isBefore(last));
                total = Math.addExact(total, entry.change());
                require(total == entry.balance());
                last = entry.date();
            }

            last = LocalDate.MIN;
            for (var statement : statements)
            {
                require(statement.asOf().isAfter(last));
                last = statement.asOf();
            }

            var start = assignments.getFirst().effective();
            if (history.isEmpty())
                require(!start.isBefore(statements.getFirst().asOf()));
            else
                require(start.equals(LocalDate.MIN));

            last = history.isEmpty() ? start : endOfHistory(history);
            for (int i = 0; i < assignments.size(); i++)
            {
                var assignment = assignments.get(i);
                require(!assignment.accounts().contains(portfolio));
                if (i > 0)
                {
                    require(assignment.effective().isAfter(last));
                    last = assignment.effective();
                }
            }
        }

        public String currency()
        {
            return assignments.getLast().currency();
        }

        public List<String> accounts()
        {
            return assignments.getLast().accounts();
        }

        public String currencyAt(LocalDate day)
        {
            return assignmentAt(day).currency();
        }

        public List<String> accountsAt(LocalDate day)
        {
            return day.isBefore(assignments.getFirst().effective()) ? List.of() : assignmentAt(day).accounts();
        }

        private Assignment assignmentAt(LocalDate day)
        {
            for (var assignment : assignments.reversed())
                if (!day.isBefore(assignment.effective()))
                    return assignment;
            throw new IllegalArgumentException();
        }

        public LocalDate cutoff()
        {
            return history.isEmpty() ? LocalDate.MIN : endOfHistory(history);
        }

        private static LocalDate endOfHistory(List<Entry> history)
        {
            var last = history.getLast();
            return last.asOf().isAfter(last.date()) ? last.asOf() : last.date();
        }
    }

    public static boolean isConfigured(Client client)
    {
        return client.hasProperty(PROPERTY) || requiresVersion74(client);
    }

    public static boolean requiresVersion74(Client client)
    {
        return client.hasProperty(CONFIGURED);
    }

    public static Plan read(Client client)
    {
        var all = plans(client);
        return all.isEmpty() ? null : all.getFirst();
    }

    public static List<Plan> plans(Client client)
    {
        boolean modern = requiresVersion74(client);
        var json = client.getProperty(modern ? CONFIGURED : PROPERTY);
        if (json == null)
            return List.of();

        try
        {
            require(json.length() <= MAX_LENGTH);
            var obj = JsonParser.parseString(json).getAsJsonObject();
            var plans = new ArrayList<Plan>();
            if (modern)
            {
                for (var item : obj.getAsJsonArray("plans"))
                    plans.add(decode(item.getAsJsonObject(), true));
            }
            else
                plans.add(decode(obj, false));

            validate(plans);
            for (var plan : plans)
            {
                var previous = plan.statements().getLast();
                var current = DerivativeLedger.read(client, plan.portfolio());
                require(Objects.equals(forPortfolio(previous, plan.portfolio()), current));
            }
            return List.copyOf(plans);
        }
        catch (RuntimeException e)
        {
            throw new IllegalArgumentException("Invalid reserve history", e);
        }
    }

    private static Snapshot forPortfolio(Snapshot data, String portfolio)
    {
        return new Snapshot(data.asOf(), data.positions().stream().filter(p -> p.portfolio().equals(portfolio)).toList());
    }

    private static List<String> accounts(JsonObject obj)
    {
        var result = new ArrayList<String>();
        for (var id : obj.getAsJsonArray("accounts"))
            result.add(id.getAsString());
        return result;
    }

    private static Plan decode(JsonObject obj, boolean modern)
    {
        var history = new ArrayList<Entry>();
        for (var item : obj.getAsJsonArray("history"))
        {
            var e = item.getAsJsonObject();
            history.add(new Entry(e.get("uuid").getAsString(), LocalDate.parse(e.get("date").getAsString()),
                            LocalDate.parse(e.get("asOf").getAsString()), e.get("note").getAsString(),
                            amount(e, "change"), amount(e, "balance"), amount(e, "nominal"), amount(e, "cash")));
        }

        var statements = new ArrayList<Snapshot>();
        for (var item : obj.getAsJsonArray("statements"))
            statements.add(DerivativeLedger.decode(item.toString()));

        var portfolio = obj.get("portfolio").getAsString();
        if (!modern)
            return new Plan(portfolio, accounts(obj), obj.get("currency").getAsString(), history, statements);

        var assignments = new ArrayList<Assignment>();
        for (var item : obj.getAsJsonArray("assignments"))
        {
            var a = item.getAsJsonObject();
            assignments.add(new Assignment(LocalDate.parse(a.get("effective").getAsString()), accounts(a),
                            a.get("currency").getAsString()));
        }
        return new Plan(portfolio, history, statements, assignments);
    }

    private static void validate(List<Plan> plans)
    {
        require(!plans.isEmpty());
        var ids = new HashSet<String>();
        var dates = new TreeSet<LocalDate>();
        for (var plan : plans)
        {
            require(ids.add(plan.portfolio()));
            plan.assignments().forEach(a -> dates.add(a.effective()));
        }

        // A cash account can move between portfolios, but must never fund both on the same day.
        for (var day : dates)
        {
            var used = new HashSet<String>();
            for (var plan : plans)
                for (var account : plan.accountsAt(day))
                    require(used.add(account));
        }
    }

    /** Preview the same assignment that configure will validate and persist. */
    public static Plan preview(Client client, String portfolio, List<String> accounts, String currency,
                    LocalDate effective)
    {
        var current = plans(client);
        return revised(client, current, portfolio, accounts, currency, effective);
    }

    public static Plan configure(Client client, String portfolio, List<String> accounts, String currency,
                    LocalDate effective)
    {
        var current = new ArrayList<>(plans(client));
        var plan = revised(client, current, portfolio, accounts, currency, effective);
        if (!current.contains(plan))
        {
            replace(current, plan);
            store(client, current);
        }
        return plan;
    }

    private static void replace(List<Plan> plans, Plan next)
    {
        for (int i = 0; i < plans.size(); i++)
        {
            if (plans.get(i).portfolio().equals(next.portfolio()))
            {
                plans.set(i, next);
                return;
            }
        }
        plans.add(next);
    }

    private static Plan revised(Client client, List<Plan> plans, String portfolio, List<String> accounts,
                    String currency, LocalDate effective)
    {
        var assignment = new Assignment(effective, accounts, currency);
        require(client.getPortfolios().stream().filter(p -> p.getUUID().equals(portfolio)).count() == 1);
        require(client.getAccounts().stream().filter(a -> accounts.contains(a.getUUID())).count() == accounts.size());
        require(client.getAccounts().stream().flatMap(a -> a.getTransactions().stream()).noneMatch(t -> t.getType().isReserve()));
        var existing = plans.stream().filter(p -> p.portfolio().equals(portfolio)).findFirst().orElse(null);
        Plan result;
        if (existing == null)
        {
            var statement = DerivativeLedger.read(client, portfolio);
            require(statement != null);
            result = new Plan(portfolio, List.of(), List.of(statement), List.of(assignment));
        }
        else
        {
            if (existing.currency().equals(currency) && new HashSet<>(existing.accounts()).containsAll(accounts)
                            && existing.accounts().size() == accounts.size())
                return existing;

            var revisions = new ArrayList<>(existing.assignments());
            var latest = revisions.getLast().effective();
            require(effective.isAfter(existing.cutoff()) && !effective.isBefore(latest));
            require(!effective.isBefore(existing.statements().getLast().asOf()));
            var today = LocalDate.now();
            require(client.getAccounts().stream().filter(a -> existing.accounts().contains(a.getUUID()))
                            .flatMap(a -> a.getTransactions().stream()).map(t -> t.getDateTime().toLocalDate())
                            .noneMatch(day -> day.isAfter(effective) && !day.isAfter(today)));
            if (effective.equals(latest))
                revisions.removeLast();
            revisions.add(assignment);
            result = new Plan(portfolio, existing.history(), existing.statements(), revisions);
        }
        var updated = new ArrayList<>(plans);
        replace(updated, result);
        validate(updated);
        return result;
    }

    private static long amount(JsonObject entry, String key)
    {
        var value = entry.getAsJsonPrimitive(key);
        require(value.isNumber());
        return value.getAsBigDecimal().longValueExact();
    }

    /** Validate the entire source before detaching an exclusively internal account. */
    public static void migrate(Client client, Account internal, Plan plan)
    {
        require(!isConfigured(client) && client.getAccounts().contains(internal));
        require(internal.getCurrencyCode().equals(plan.currency()) && !plan.accounts().contains(internal.getUUID()));
        require(client.getPortfolios().stream().noneMatch(p -> p.getReferenceAccount() == internal));
        require(client.getPlans().stream().noneMatch(p -> p.getAccount() == internal));
        require(client.getPortfolios().stream().anyMatch(p -> plan.portfolio().equals(p.getUUID())));
        require(client.getAccounts().stream().filter(a -> plan.accounts().contains(a.getUUID())).count() == plan.accounts().size());
        require(plan.statements().size() == 1 && plan.statements().getFirst().equals(DerivativeLedger.read(client)));
        var start = plan.statements().getFirst().asOf();
        require(!start.isAfter(plan.cutoff()));
        require(client.getAccounts().stream().filter(a -> a != internal).flatMap(a -> a.getTransactions().stream())
                        .noneMatch(t -> t.getType().isReserve()));

        var transactions = internal.getTransactions().stream().sorted(Transaction.BY_DATE).toList();
        require(transactions.size() == plan.history().size());
        for (int i = 0; i < transactions.size(); i++)
        {
            var tx = transactions.get(i);
            var e = plan.history().get(i);
            require(tx.getType().isReserve() && tx.getSecurity() == null && tx.getCrossEntry() == null);
            require(tx.getUnits().findAny().isEmpty() && tx.getShares() == 0 && tx.getAmount() > 0);
            require(tx.getCurrencyCode().equals(plan.currency()) && tx.getUUID().equals(e.uuid()));
            require(tx.getDateTime().toLocalDate().equals(e.date()) && Objects.toString(tx.getNote(), "").equals(e.note()));
            require((tx.getType().isDebit() ? tx.getAmount() : -tx.getAmount()) == e.change());
        }

        require(plan.assignments().size() == 1 && !plan.history().isEmpty());
        var json = legacy(plan);
        client.removeAccount(internal);
        client.setProperty(PROPERTY, json);
    }

    /* package */ static void recordStatement(Client client, Snapshot data)
    {
        recordStatement(client, data, null);
    }

    /* package */ static void recordStatement(Client client, Snapshot data, String portfolio)
    {
        var current = plans(client);
        if (current.isEmpty())
            return;

        var updated = new ArrayList<Plan>();
        boolean modern = portfolio != null || requiresVersion74(client);
        for (var plan : current)
        {
            if (portfolio != null && !plan.portfolio().equals(portfolio))
            {
                updated.add(plan);
                continue;
            }

            var statements = new ArrayList<>(plan.statements());
            var latest = statements.getLast().asOf();
            require(!data.asOf().isBefore(latest));
            // The signed-off opening balance cannot be changed by a backdated position correction.
            require(data.asOf().isAfter(plan.cutoff()));
            if (data.asOf().equals(latest))
                statements.removeLast();
            statements.add(modern ? forPortfolio(data, plan.portfolio()) : data);
            updated.add(new Plan(plan.portfolio(), plan.history(), statements, plan.assignments()));
        }
        if (modern)
            store(client, updated);
        else
            client.setProperty(PROPERTY, legacy(updated.getFirst()));
    }

    private static void store(Client client, List<Plan> plans)
    {
        var root = new JsonObject();
        var list = new JsonArray();
        plans.forEach(p -> list.add(encode(p, true)));
        root.add("plans", list);
        var json = root.toString();
        require(json.length() <= MAX_LENGTH);
        client.setProperty(CONFIGURED, json);
        client.removeProperty(PROPERTY);
    }

    private static String legacy(Plan plan)
    {
        var json = encode(plan, false).toString();
        require(json.length() <= MAX_LENGTH);
        return json;
    }

    private static JsonObject assignment(Assignment setting)
    {
        var obj = new JsonObject();
        obj.addProperty("currency", setting.currency());
        var accounts = new JsonArray();
        setting.accounts().forEach(accounts::add);
        obj.add("accounts", accounts);
        return obj;
    }

    private static JsonObject encode(Plan plan, boolean modern)
    {
        var obj = modern ? new JsonObject() : assignment(plan.assignments().getFirst());
        obj.addProperty("portfolio", plan.portfolio());
        if (modern)
        {
            var settings = new JsonArray();
            for (var a : plan.assignments())
            {
                var item = assignment(a);
                item.addProperty("effective", a.effective().toString());
                settings.add(item);
            }
            obj.add("assignments", settings);
        }
        var history = new JsonArray();
        for (var entry : plan.history())
        {
            var e = new JsonObject();
            e.addProperty("uuid", entry.uuid());
            e.addProperty("date", entry.date().toString());
            e.addProperty("asOf", entry.asOf().toString());
            e.addProperty("note", entry.note());
            e.addProperty("change", entry.change());
            e.addProperty("balance", entry.balance());
            e.addProperty("nominal", entry.nominal());
            e.addProperty("cash", entry.cash());
            history.add(e);
        }
        obj.add("history", history);
        var statements = new JsonArray();
        for (var data : plan.statements())
            statements.add(JsonParser.parseString(DerivativeLedger.export(data)));
        obj.add("statements", statements);
        return obj;
    }

    private static boolean validId(String id)
    {
        return id != null && UUID.fromString(id).toString().equals(id);
    }

    private static void require(boolean valid)
    {
        if (!valid)
            throw new IllegalArgumentException();
    }
}
