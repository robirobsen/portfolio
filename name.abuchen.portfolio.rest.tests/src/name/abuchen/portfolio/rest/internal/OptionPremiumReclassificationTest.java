package name.abuchen.portfolio.rest.internal;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.Assert.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import org.junit.Test;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.junit.SecurityBuilder;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.model.TransactionFactory;
import name.abuchen.portfolio.money.Money;

@SuppressWarnings("nls")
public class OptionPremiumReclassificationTest
{
    private final Client client = new Client();
    private final Account account = new AccountBuilder("USD").addTo(client);
    private final JsonArray entries = new JsonArray();

    private AccountTransaction add(Type type)
    {
        var date = LocalDateTime.parse("2025-03-05T13:40:01");
        var tx = new AccountTransaction(date, "USD", 250, null, type);
        tx.setNote("Broker trade");
        account.addTransaction(tx);
        entries.add(JsonParser.parseString("""
                        {"uuid":"%s","account":"%s","date":"%s","type":"%s","note":"Broker trade",
                         "amount":{"currency":"USD","value":2.50},"evidence":"statement 3"}
                        """.formatted(tx.getUUID(), account.getUUID(), date, TransactionJson.wireType(tx))));
        return tx;
    }

    private JsonObject preview()
    {
        var request = new JsonObject();
        request.addProperty("dryRun", true);
        request.add("transactions", entries.deepCopy());
        return request;
    }

    private JsonObject submission()
    {
        var request = preview();
        var result = OptionPremiumReclassification.apply(client, request);
        request.addProperty("dryRun", false);
        request.add("previewId", result.get("previewId"));
        return request;
    }

    private void rejected(JsonObject input, int status)
    {
        var error = assertThrows(ApiException.class, () -> OptionPremiumReclassification.apply(client, input));
        assertThat(input.toString(), error.getStatus(), is(status));
    }

    private JsonObject first(JsonObject input)
    {
        return input.getAsJsonArray("transactions").get(0).getAsJsonObject();
    }

    @Test
    public void testBatchBoundsAndExplicitMode()
    {
        rejected(preview(), 400);
        for (int i = 0; i < 200; i++)
            add(Type.INTEREST);
        var request = submission();
        var receipt = OptionPremiumReclassification.apply(client, request);
        assertThat(receipt.get("changed").getAsInt(), is(200));
        add(Type.INTEREST);
        rejected(preview(), 400);
        entries.remove(0);
        var noMode = preview();
        noMode.remove("dryRun");
        rejected(noMode, 400);
        var invalidMode = preview();
        invalidMode.addProperty("dryRun", "true");
        rejected(invalidMode, 400);
        var extra = preview();
        extra.addProperty("force", true);
        rejected(extra, 400);
    }

    @Test
    public void testRequiresAllFieldsWithExactValues()
    {
        var tx = add(Type.INTEREST);
        for (var field : List.of("uuid", "account", "date", "type", "amount", "note", "evidence"))
        {
            var input = preview();
            first(input).remove(field);
            rejected(input, 422);
            first(input).add(field, null);
            rejected(input, 422);
            first(input).addProperty(field, "  ");
            rejected(input, 422);
        }

        for (var field : List.of("source", "security", "taxes", "shares", "toType", "fees", "exDate"))
        {
            var input = preview();
            first(input).add(field, null);
            rejected(input, 422);
        }
        var input = preview();
        first(input).addProperty("note", "Broker trade ");
        rejected(input, 422);
        input = preview();
        first(input).addProperty("date", "2025-03-05");
        rejected(input, 422);
        input = preview();
        first(input).addProperty("account", new AccountBuilder("USD").addTo(client).getUUID());
        rejected(input, 422);
        input = preview();
        first(input).addProperty("type", "interest-charge");
        rejected(input, 422);
        input = preview();
        first(input).getAsJsonObject("amount").addProperty("extra", 1);
        rejected(input, 422);
        input = preview();
        first(input).getAsJsonObject("amount").addProperty("currency", "EUR");
        rejected(input, 422);
        for (var value : List.of("-2.5", "2.49", "2.5001", "0", "1e90", "\"2.5\""))
        {
            input = preview();
            first(input).getAsJsonObject("amount").add("value", JsonParser.parseString(value));
            rejected(input, 422);
        }
        assertThat(tx.getType(), is(Type.INTEREST));
    }

    @Test
    public void testNoDuplicateOrAmbiguousTransaction()
    {
        var tx = add(Type.INTEREST);
        entries.add(entries.get(0));
        rejected(preview(), 422);
        entries.remove(1);
        var duplicate = TransactionFactory.cash(UUID.fromString(tx.getUUID()));
        duplicate.setCurrencyCode("USD");
        account.addTransaction(duplicate);
        rejected(preview(), 422);
    }

    @Test
    public void testOnlyPlainCashInterest()
    {
        var tx = add(Type.INTEREST);
        for (var type : List.of(Type.DEPOSIT, Type.FEES, Type.TAXES, Type.OPTION_PREMIUM, Type.OPTION_PREMIUM_CHARGE))
        {
            tx.setType(type);
            var input = preview();
            first(input).addProperty("type", TransactionJson.wireType(tx));
            rejected(input, 422);
        }
        tx.setType(Type.INTEREST);
        tx.setShares(100);
        rejected(preview(), 422);
        tx.setShares(0);
        tx.setSecurity(new SecurityBuilder().addTo(client));
        rejected(preview(), 422);
        tx.setSecurity(null);
        tx.setExDate(tx.getDateTime());
        rejected(preview(), 422);
        tx.setExDate(null);
        for (var unit : List.of(new Unit(Unit.Type.TAX, Money.of("USD", 10)),
                        new Unit(Unit.Type.FEE, Money.of("USD", 5)),
                        new Unit(Unit.Type.GROSS_VALUE, Money.of("USD", 250), Money.of("EUR", 200),
                                        new BigDecimal("1.25"))))
        {
            tx.addUnit(unit);
            rejected(preview(), 422);
            assertThat(tx.getUnits().toList(), is(List.of(unit)));
            tx.clearUnits();
        }
        assertThat(tx.getType(), is(Type.INTEREST));
    }

    @Test
    public void testPreviewBoundToFileLedgerAndExactSelection()
    {
        var tx = add(Type.INTEREST);
        var second = add(Type.INTEREST_CHARGE);
        var bare = preview();
        bare.addProperty("dryRun", false);
        rejected(bare, 409);
        var initial = submission();
        var copy = new Client();
        copy.addAccount(account);
        var error = assertThrows(ApiException.class, () -> OptionPremiumReclassification.apply(copy, initial));
        assertThat(error.getStatus(), is(409));
        var current = submission();
        rejected(initial, 409);
        var tampered = current.deepCopy();
        first(tampered).addProperty("evidence", "unreviewed");
        rejected(tampered, 409);
        var subset = current.deepCopy();
        subset.getAsJsonArray("transactions").remove(1);
        rejected(subset, 409);
        second.setSource("other.pdf");
        rejected(current, 409);
        var superseded = submission();
        TransactionPreview.remember(client, entries);
        rejected(superseded, 409);
        var next = submission();
        second.setNote("new note");
        rejected(next, 422);
        assertThat(tx.getType(), is(Type.INTEREST));
        assertThat(second.getType(), is(Type.INTEREST_CHARGE));
    }

    @Test
    public void testFailureRestoresTypesAndTimestampsAndConsumesPreview()
    {
        var first = add(Type.INTEREST);
        var second = add(Type.INTEREST_CHARGE);
        var t1 = first.getUpdatedAt();
        var t2 = second.getUpdatedAt();
        var input = submission();
        client.addPropertyChangeListener("dirty", event -> {
            throw new IllegalStateException("simulated failure");
        });
        assertThrows(IllegalStateException.class, () -> OptionPremiumReclassification.apply(client, input));
        assertThat(first.getType(), is(Type.INTEREST));
        assertThat(first.getUpdatedAt(), is(t1));
        assertThat(second.getType(), is(Type.INTEREST_CHARGE));
        assertThat(second.getUpdatedAt(), is(t2));
        rejected(input, 409);
    }
}
