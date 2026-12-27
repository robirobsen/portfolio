package name.abuchen.portfolio.rest.internal;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.rest.internal.ApiException.FieldError;

@SuppressWarnings("nls")
public final class OptionPremiumReclassification
{
    private static final Set<String> FIELDS = Set.of("uuid", "account", "date", "type", "amount", "note", "evidence");

    private record Entry(Account account, AccountTransaction transaction)
    {}

    private record Change(AccountTransaction transaction, Type from, Type to, Instant updatedAt)
    {
        JsonObject receipt()
        {
            var result = new JsonObject();
            result.addProperty("uuid", transaction.getUUID());
            result.addProperty("fromType", TransactionsHandler.wireName(from));
            result.addProperty("toType", TransactionsHandler.wireName(to));
            return result;
        }

        void restore()
        {
            transaction.setType(from);
            transaction.setUpdatedAt(updatedAt);
        }
    }

    private OptionPremiumReclassification()
    {
    }

    public static JsonObject apply(Client client, JsonObject body)
    {
        var entries = TransactionPreview.entries(body);
        var dryRun = body.get("dryRun").getAsBoolean();
        var changes = prepare(client, entries);
        var items = new JsonArray();
        changes.forEach(change -> items.add(change.receipt()));

        // Share the single preview slot with inserts, but never accept an insert preview.
        var input = new JsonObject();
        input.add("reclassifications", entries);
        var result = new JsonObject();
        result.addProperty("dryRun", dryRun);
        result.addProperty("changed", dryRun ? 0 : changes.size());
        result.add("items", items);
        if (dryRun)
        {
            result.addProperty("previewId", TransactionPreview.remember(client, input));
            return result;
        }

        TransactionPreview.consume(client, input, body.get("previewId"));
        try
        {
            for (var change : changes)
                change.transaction().setType(change.to());
            client.markDirty();
        }
        catch (RuntimeException e)
        {
            changes.forEach(Change::restore);
            throw e;
        }
        return result;
    }

    private static List<Change> prepare(Client client, JsonArray entries)
    {
        // A UUID must identify exactly one leg, including legs hidden from the normal ledger list.
        var index = new TreeMap<String, Entry>(String.CASE_INSENSITIVE_ORDER);
        for (var item : entries)
            if (item.isJsonObject() && item.getAsJsonObject().has("uuid"))
                index.put(string(item.getAsJsonObject(), "uuid"), null);

        var ambiguous = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        var accounts = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        var ambiguousAccounts = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (var account : client.getAccounts())
        {
            if (!accounts.add(account.getUUID()))
                ambiguousAccounts.add(account.getUUID());
            for (var tx : account.getTransactions())
                if (index.containsKey(tx.getUUID()) && index.put(tx.getUUID(), new Entry(account, tx)) != null)
                    ambiguous.add(tx.getUUID());
        }
        for (var portfolio : client.getPortfolios())
            for (var tx : portfolio.getTransactions())
                if (index.containsKey(tx.getUUID()))
                    ambiguous.add(tx.getUUID());

        var changes = new ArrayList<Change>();
        var seen = new HashSet<String>();
        var errors = new ArrayList<FieldError>();
        int i = 0;
        for (var item : entries)
        {
            var prefix = "transactions/" + i++ + "/";
            if (!item.isJsonObject() || !item.getAsJsonObject().keySet().equals(FIELDS))
            {
                errors.add(new FieldError(prefix, "invalid-value",
                                "Expected exactly uuid, account, date, type, amount, note and evidence"));
                continue;
            }

            var row = item.getAsJsonObject();
            var uuid = string(row, "uuid");
            var entry = index.get(uuid);
            if (entry == null || ambiguous.contains(uuid) || !uuid.equals(entry.transaction().getUUID()))
                errors.add(new FieldError(prefix + "uuid", "unknown-reference", "Expected a unique cash transaction"));
            else if (ambiguousAccounts.contains(entry.account().getUUID()))
                errors.add(new FieldError(prefix + "account", "duplicate", "Ambiguous cash account UUID"));
            else if (!seen.add(uuid))
                errors.add(new FieldError(prefix + "uuid", "duplicate", "Duplicate transaction in batch"));
            else
                validate(row, prefix, entry, errors, changes);
        }
        if (!errors.isEmpty())
            throw ApiException.validation(errors);
        return changes;
    }

    private static String string(JsonObject row, String name)
    {
        var value = row.get(name);
        return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString() ? value.getAsString() : "";
    }

    private static void validate(JsonObject row, String prefix, Entry entry, List<FieldError> errors, List<Change> changes)
    {
        var tx = entry.transaction();
        var from = tx.getType();
        if ((from != Type.INTEREST && from != Type.INTEREST_CHARGE)
                        || !TransactionsHandler.wireName(from).equals(string(row, "type")))
        {
            errors.add(new FieldError(prefix + "type", "invalid-type",
                            "Expected the current interest or interest-charge type"));
            return;
        }
        if (tx.getCrossEntry() != null || tx.getSecurity() != null || tx.getShares() != 0 || tx.getExDate() != null
                        || tx.getUnits().findAny().isPresent())
        {
            errors.add(new FieldError(prefix, "not-applicable",
                            "Only plain cash transactions without links, shares, ex-date, taxes, fees or FX are eligible"));
            return;
        }

        var problems = new ArrayList<FieldError>();
        var currency = entry.account().getCurrencyCode();
        var date = TransactionsHandler.readDateTime(row, "date", problems, true);
        var amount = TransactionsHandler.readMoney(row, "amount", currency, problems, true);
        if (!entry.account().getUUID().equals(string(row, "account")))
            problems.add(new FieldError("account", "invalid-value", "Expected the current cash account UUID"));
        if (date != null && !date.equals(tx.getDateTime()))
            problems.add(new FieldError("date", "invalid-value", "Expected the exact booking date and time"));
        if (currency == null || !currency.equals(tx.getCurrencyCode())
                        || (amount != null && (amount <= 0 || amount != tx.getAmount())))
            problems.add(new FieldError("amount", "invalid-value", "Expected the positive amount in the account currency"));
        if (string(row, "note").isBlank() || !string(row, "note").equals(tx.getNote()))
            problems.add(new FieldError("note", "invalid-value", "Expected the exact nonblank transaction note"));
        if (string(row, "evidence").isBlank())
            problems.add(new FieldError("evidence", "required", "Supply the broker statement reference"));

        for (var error : problems)
            errors.add(new FieldError(prefix + error.field(), error.code(), error.message()));
        if (problems.isEmpty())
            changes.add(new Change(tx, from, from.isDebit() ? Type.OPTION_PREMIUM_CHARGE : Type.OPTION_PREMIUM,
                            tx.getUpdatedAt()));
    }
}
