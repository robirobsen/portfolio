package name.abuchen.portfolio.model;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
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

    public record Plan(String portfolio, List<String> accounts, String currency, List<Entry> history,
                    List<Snapshot> statements)
    {
        public Plan
        {
            accounts = List.copyOf(accounts);
            history = List.copyOf(history);
            statements = List.copyOf(statements);
            require(validId(portfolio) && currency != null && CurrencyUnit.getInstance(currency) != null);
            require(!accounts.isEmpty() && accounts.stream().allMatch(ReserveLedger::validId));
            require(new HashSet<>(accounts).size() == accounts.size() && !accounts.contains(portfolio));
            require(!history.isEmpty() && !statements.isEmpty());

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
        }

        public LocalDate cutoff()
        {
            var last = history.getLast();
            return last.asOf().isAfter(last.date()) ? last.asOf() : last.date();
        }
    }

    public static boolean isConfigured(Client client)
    {
        return client.hasProperty(PROPERTY);
    }

    public static Plan read(Client client)
    {
        var json = client.getProperty(PROPERTY);
        if (json == null)
            return null;

        try
        {
            require(json.length() <= MAX_LENGTH);
            var obj = JsonParser.parseString(json).getAsJsonObject();
            var accounts = new ArrayList<String>();
            for (var id : obj.getAsJsonArray("accounts"))
                accounts.add(id.getAsString());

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

            var plan = new Plan(obj.get("portfolio").getAsString(), accounts, obj.get("currency").getAsString(),
                            history, statements);
            require(Objects.equals(plan.statements().getLast(), DerivativeLedger.read(client)));
            return plan;
        }
        catch (RuntimeException e)
        {
            throw new IllegalArgumentException("Invalid reserve history", e);
        }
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

        var json = encode(plan);
        client.removeAccount(internal);
        client.setProperty(PROPERTY, json);
    }

    /* package */ static void recordStatement(Client client, Snapshot data)
    {
        var plan = read(client);
        if (plan == null)
            return;

        var statements = new ArrayList<>(plan.statements());
        var latest = statements.getLast().asOf();
        require(!data.asOf().isBefore(latest));
        // The signed-off opening balance cannot be changed by a backdated position correction.
        require(data.asOf().isAfter(plan.cutoff()));
        if (data.asOf().equals(latest))
            statements.removeLast();
        statements.add(data);
        client.setProperty(PROPERTY, encode(new Plan(plan.portfolio(), plan.accounts(), plan.currency(), plan.history(),
                        statements)));
    }

    private static String encode(Plan plan)
    {
        var obj = new JsonObject();
        obj.addProperty("portfolio", plan.portfolio());
        obj.addProperty("currency", plan.currency());
        var accounts = new JsonArray();
        plan.accounts().forEach(accounts::add);
        obj.add("accounts", accounts);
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
        var json = obj.toString();
        require(json.length() <= MAX_LENGTH);
        return json;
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
