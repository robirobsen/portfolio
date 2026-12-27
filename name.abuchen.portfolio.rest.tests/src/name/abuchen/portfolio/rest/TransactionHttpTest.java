package name.abuchen.portfolio.rest;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.sameInstance;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.junit.PortfolioBuilder;
import name.abuchen.portfolio.junit.SecurityBuilder;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.SaveFlag;
import name.abuchen.portfolio.rest.spi.OpenFile;
import name.abuchen.portfolio.rest.testsupport.FakeHost;
import name.abuchen.portfolio.rest.testsupport.FakeHost.FakeOpenFile;
import name.abuchen.portfolio.rest.testsupport.MemoryPreferences;

@SuppressWarnings("nls")
public class TransactionHttpTest
{
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private static final String TOKEN = "test-token";
    private static final String TRANSACTIONS = "/v1/files/sample/transactions";

    private final FileAccessRegistry registry = new FileAccessRegistry(new MemoryPreferences());
    private final List<OpenFile> files = new CopyOnWriteArrayList<>();
    private final FakeHost host = new FakeHost(files);
    private final Client client = new Client();
    private final String eur = new AccountBuilder("EUR").addTo(client).getUUID();
    private final String usd = new AccountBuilder("USD").addTo(client).getUUID();
    private final String feeId = UUID.randomUUID().toString();
    private final HttpClient http = HttpClient.newHttpClient();
    private RestApiServer server;

    @Before
    public void setUp() throws Exception
    {
        open("sample", client);
        var store = new ClientStore(tempFolder.getRoot().toPath().resolve("clients"));
        var router = ApiRoutes.create(registry, host, new PairingService(store, host));
        server = new RestApiServer(0, TOKEN::equals, router);
        server.start();
    }

    @After
    public void tearDown()
    {
        if (server != null)
            server.stop();
        http.close();
    }

    private void open(String alias, Client data)
    {
        var path = tempFolder.getRoot().toPath().resolve(alias + ".portfolio").toString();
        files.add(new FakeOpenFile(path, alias, data));
        registry.setAlias(path, alias);
        registry.setEnabled(path, true);
    }

    private JsonObject send(String path, String body, boolean authenticated, int status) throws Exception
    {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getPort() + path));
        if (authenticated)
            request.header("Authorization", "Bearer " + TOKEN);
        if (body != null)
            request.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body));

        var response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.body(), response.statusCode(), is(status));
        return JsonParser.parseString(response.body()).getAsJsonObject();
    }

    private String call(String tool, String file, String arguments, boolean authenticated, boolean error) throws Exception
    {
        var params = JsonParser.parseString(arguments).getAsJsonObject();
        params.addProperty("file", file);
        var body = """
                        {"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"%s","arguments":%s}}
                        """.formatted(tool, params);
        var result = send("/mcp", body, authenticated, 200).getAsJsonObject("result");
        var text = result.getAsJsonArray("content").get(0).getAsJsonObject().get("text").getAsString();
        assertThat(text, result.has("isError") && result.get("isError").getAsBoolean(), is(error));
        return text;
    }

    private String fee()
    {
        return """
                        {"uuid":"%s","type":"fees","date":"2025-03-05","account":"%s",
                         "amount":{"value":2.25,"currency":"USD"},"source":"fee.pdf"}
                        """.formatted(feeId, usd);
    }

    @Test
    public void testRefusedWritesLeaveBothFilesUnchanged() throws Exception
    {
        var other = new Client();
        new AccountBuilder("USD").addTo(other);
        open("other", other);

        assertRefused("sample", false, 401, "access token");
        assertRefused("other", true, 422, "account");
        registry.setEnabled(files.get(1).getPath(), false);
        assertRefused("other", true, 404, "not sharing a file");
        host.setUserEditing(true);
        assertRefused("sample", true, 423, "dialog open");

        assertThat(client.getAllTransactions().isEmpty(), is(true));
        assertThat(other.getAllTransactions().isEmpty(), is(true));
        assertThat(host.hasAccessedOutsideUIThread(), is(false));
    }

    private void assertRefused(String file, boolean authenticated, int status, String reason) throws Exception
    {
        var problem = send("/v1/files/" + file + "/transactions", fee(), authenticated, status);
        assertThat(problem.get("status").getAsInt(), is(status));
        assertThat(call("pp_create_transaction", file, fee(), authenticated, true), containsString(reason));
    }

    @Test
    public void testLinkedTransactionsSurviveXmlAndBinaryReopen() throws Exception
    {
        var portfolio = new PortfolioBuilder(client.getAccounts().get(1)).addTo(client);
        var security = new SecurityBuilder("USD").addTo(client);
        var fxId = UUID.randomUUID().toString();
        var buyId = UUID.randomUUID().toString();
        var batch = """
                        {"dryRun":false,"transactions":[
                          {"uuid":"%s","type":"transfer","date":"2025-03-03","fromAccount":"%s","toAccount":"%s",
                           "amount":{"value":100,"currency":"EUR"},"toAmount":{"value":125,"currency":"USD"}},
                          {"uuid":"%s","type":"buy","date":"2025-03-04T15:20","account":"%s","portfolio":"%s",
                           "security":"%s","shares":2.5,"amount":{"value":101.5,"currency":"USD"},
                           "fees":{"value":1.5,"currency":"USD"},"grossAmount":{"value":100,"currency":"USD"}}
                        ]}
                        """.formatted(fxId, eur, usd, buyId, usd, portfolio.getUUID(), security.getUUID());
        var request = JsonParser.parseString(batch).getAsJsonObject();
        request.addProperty("dryRun", true);
        var preview = send("/v1/files/sample/transaction-batches", request.toString(), true, 200);
        assertThat(client.getAllTransactions().isEmpty(), is(true));
        request.addProperty("dryRun", false);
        request.add("previewId", preview.get("previewId"));
        var receipt = send("/v1/files/sample/transaction-batches", request.toString(), true, 200);
        assertThat(receipt.get("created").getAsInt(), is(2));
        assertThat(call("pp_create_transaction", "sample", fee(), true, false), containsString(feeId));

        var fx = get(fxId);
        var incoming = get(fx.get("counterUuid").getAsString());
        assertThat(incoming.get("counterUuid").getAsString(), is(fxId));
        assertThat(fx.get("exchangeRate").getAsDouble(), is(0.8));
        assertThat(fx.getAsJsonObject("value").get("value").getAsInt(), is(-100));
        assertThat(incoming.getAsJsonObject("value").get("value").getAsInt(), is(125));
        assertThat(fx.get("forexGrossAmount"), is(incoming.get("value")));

        var buy = get(buyId);
        var debit = get(buy.get("counterUuid").getAsString());
        assertThat(debit.get("counterUuid").getAsString(), is(buyId));
        assertThat(buy.get("shares").getAsDouble(), is(2.5));
        assertThat(buy.getAsJsonObject("grossValue").get("value").getAsInt(), is(100));
        assertThat(buy.getAsJsonObject("fees").get("value").getAsDouble(), is(1.5));
        assertThat(debit.getAsJsonObject("value").get("value").getAsDouble(), is(-101.5));
        var charge = get(feeId);
        assertThat(charge.getAsJsonObject("value").get("value").getAsDouble(), is(-2.25));
        assertThat(charge.get("source").getAsString(), is("fee.pdf"));

        for (var format : List.of(SaveFlag.XML, SaveFlag.BINARY))
        {
            var file = tempFolder.newFile(format == SaveFlag.XML ? "sample.xml" : "sample.portfolio");
            var flags = format == SaveFlag.XML ? EnumSet.of(format) : EnumSet.of(format, SaveFlag.COMPRESSED);
            ClientFactory.saveAs(client, file, null, flags);
            var reopened = ClientFactory.load(file, null, new NullProgressMonitor());
            files.set(0, new FakeOpenFile(files.getFirst().getPath(), "sample", reopened));

            for (var entry : List.of(fx, incoming, buy, debit, charge))
                assertThat(get(entry.get("uuid").getAsString()), is(entry));
            assertThat(send(TRANSACTIONS, null, true, 200).get("total").getAsInt(), is(3));
            assertThat(call("pp_get_transaction", "sample", "{\"uuid\":\"" + buyId + "\"}", true, false),
                            containsString(debit.get("uuid").getAsString()));
            assertThat(reopened.getAccounts().get(0).getCurrentAmount(LocalDateTime.MAX), is(-10000L));
            assertThat(reopened.getAccounts().get(1).getCurrentAmount(LocalDateTime.MAX), is(2125L));
            send(TRANSACTIONS, fee(), true, 409);
        }
    }

    @Test
    public void testInternalReservesAreDistinctAndPreserveDirectionOnReopening() throws Exception
    {
        var build = UUID.randomUUID().toString();
        var release = UUID.randomUUID().toString();
        var batch = """
                        {"dryRun":true,"transactions":[
                          {"uuid":"%s","type":"reserve-build","account":"%s","date":"2026-03-01",
                           "amount":{"value":125.25,"currency":"USD"}},
                          {"uuid":"%s","type":"reserve-release","account":"%s","date":"2026-03-02",
                           "amount":{"value":25.25,"currency":"USD"}}]}
                        """.formatted(build, usd, release, usd);
        var request = JsonParser.parseString(batch).getAsJsonObject();
        var invalid = request.deepCopy();
        var row = invalid.getAsJsonArray("transactions").get(1).getAsJsonObject();
        row.add("taxes", JsonParser.parseString("{\"value\":1,\"currency\":\"USD\"}"));
        call("pp_apply_transactions", "sample", invalid.toString(), true, true);
        var preview = call("pp_apply_transactions", "sample", batch, true, false);
        assertThat(client.getAllTransactions().isEmpty(), is(true));
        request.addProperty("dryRun", false);
        request.add("previewId", JsonParser.parseString(preview.split("\n", 2)[0]).getAsJsonObject().get("previewId"));
        call("pp_apply_transactions", "sample", request.toString(), true, false);
        for (var flag : List.of(SaveFlag.XML, SaveFlag.BINARY))
        {
            var file = tempFolder.newFile(flag == SaveFlag.XML ? "reserves.xml" : "reserves.portfolio");
            var flags = flag == SaveFlag.XML ? EnumSet.of(flag) : EnumSet.of(flag, SaveFlag.COMPRESSED);
            ClientFactory.saveAs(client, file, null, flags);
            var reopened = ClientFactory.load(file, null, new NullProgressMonitor());
            files.set(0, new FakeOpenFile(files.getFirst().getPath(), "sample", reopened));
            assertThat(get(build).get("type").getAsString(), is("reserve-build"));
            assertThat(get(release).get("type").getAsString(), is("reserve-release"));
            assertThat(get(build).getAsJsonObject("value").get("value").getAsDouble(), is(-125.25));
            assertThat(get(release).getAsJsonObject("value").get("value").getAsDouble(), is(25.25));
            assertThat(reopened.getAccounts().get(1).getCurrentAmount(LocalDateTime.MAX), is(-10000L));
        }
    }

    @Test
    public void testAutomaticReservesRejectManualCashEntriesIncludingPreviouslyPreviewedBatches() throws Exception
    {
        var batchPath = "/v1/files/sample/transaction-batches";
        var build = """
                        {"uuid":"%s","type":"reserve-build","account":"%s","date":"2025-03-01",
                         "amount":{"value":15,"currency":"USD"}}
                        """.formatted(UUID.randomUUID(), usd);
        var release = build.replace("reserve-build", "reserve-release");
        var batch = JsonParser.parseString("""
                        {"dryRun":true,"transactions":[%s,%s]}
                        """.formatted(fee(), build)).getAsJsonObject();
        var preview = send(batchPath, batch.toString(), true, 200);

        var portfolio = new PortfolioBuilder(client.getAccounts().get(1)).addTo(client);
        var internal = new AccountBuilder("USD").addTo(client);
        var day = LocalDate.of(2025, 2, 1);
        var tx = new AccountTransaction(day.atStartOfDay(), "USD", 100_00, null, Type.RESERVE_BUILD);
        internal.addTransaction(tx);
        var entry = new ReserveLedger.Entry(tx.getUUID(), day, day, "", 100_00, 100_00, 100_00, 0);
        var position = new DerivativeLedger.Position(portfolio.getUUID(), "EX", day.plusMonths(3), "PUT",
                        BigDecimal.ONE, "USD", -1, 100, null);
        var statement = new DerivativeLedger.Snapshot(day, List.of(position));
        DerivativeLedger.store(client, statement);
        var plan = new ReserveLedger.Plan(portfolio.getUUID(), List.of(usd), "USD", List.of(entry), List.of(statement));
        ReserveLedger.migrate(client, internal, plan);

        for (var body : List.of(build, release))
        {
            assertThat(send(TRANSACTIONS, body, true, 422).toString(), containsString("not-applicable"));
            assertThat(call("pp_create_transaction", "sample", body, true, true),
                            containsString("reserves automatically"));
        }

        assertThat(call("pp_apply_transactions", "sample", batch.toString(), true, true),
                        containsString("transactions/1/type"));
        batch.addProperty("dryRun", false);
        batch.add("previewId", preview.get("previewId"));
        assertThat(send(batchPath, batch.toString(), true, 422).toString(), containsString("transactions/1/type"));
        assertThat(client.getAllTransactions().isEmpty(), is(true));
        assertThat(ReserveLedger.read(client), is(plan));

        send(TRANSACTIONS, fee(), true, 201);
        assertThat(client.getAllTransactions().size(), is(1));
    }

    @Test
    public void testPremiumAndBuybackRemainSeparateFromInterest() throws Exception
    {
        var received = UUID.randomUUID().toString();
        var paid = UUID.randomUUID().toString();
        var interest = UUID.randomUUID().toString();
        var batch = """
                        {"dryRun":true,"transactions":[
                          {"uuid":"%s","type":"option-premium","account":"%s","date":"2026-03-01",
                           "amount":{"value":100,"currency":"USD"},"note":"Example open"},
                          {"uuid":"%s","type":"option-premium-charge","account":"%s","date":"2026-03-03",
                           "amount":{"value":30,"currency":"USD"},"note":"Example close"},
                          {"uuid":"%s","type":"interest","account":"%s","date":"2026-03-04",
                           "amount":{"value":5,"currency":"USD"}},%s]}
                        """.formatted(received, usd, paid, usd, interest, usd, fee());
        var preview = call("pp_apply_transactions", "sample", batch, true, false);
        assertThat(client.getAllTransactions().isEmpty(), is(true));
        var request = JsonParser.parseString(batch).getAsJsonObject();
        request.addProperty("dryRun", false);
        request.add("previewId", JsonParser.parseString(preview.split("\n", 2)[0]).getAsJsonObject().get("previewId"));
        var result = call("pp_apply_transactions", "sample", request.toString(), true, false);
        assertThat(result, containsString("\"created\":4"));

        var file = tempFolder.newFile("premiums.portfolio");
        ClientFactory.saveAs(client, file, null, EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED));
        var reopened = ClientFactory.load(file, null, new NullProgressMonitor());
        files.set(0, new FakeOpenFile(files.getFirst().getPath(), "sample", reopened));
        assertThat(get(received).get("type").getAsString(), is("option-premium"));
        assertThat(get(paid).get("type").getAsString(), is("option-premium-charge"));
        assertThat(get(paid).getAsJsonObject("value").get("value").getAsInt(), is(-30));
        assertThat(get(interest).get("type").getAsString(), is("interest"));
        assertThat(get(feeId).get("type").getAsString(), is("fees"));
        assertThat(reopened.getAccounts().get(1).getCurrentAmount(LocalDateTime.MAX), is(7275L));
        call("pp_apply_transactions", "sample", request.toString(), true, true);
        assertThat(reopened.getAllTransactions().size(), is(4));
    }

    @Test
    public void testOptionPremiumReclassificationThroughMcp() throws Exception
    {
        var tool = "pp_reclassify_option_premiums";
        var route = "/v1/files/sample/option-premium-reclassifications";
        var request = new JsonObject();
        var rows = new JsonArray();
        request.add("transactions", rows);
        request.addProperty("dryRun", true);
        var account = client.getAccounts().get(1);
        var date = LocalDateTime.parse("2025-03-05T13:40:01");
        var interest = new AccountTransaction(date, "USD", 75, null, Type.INTEREST);
        account.addTransaction(interest);
        var originals = new ArrayList<AccountTransaction>();
        for (int i = 0; i < 134; i++)
        {
            var credit = i % 2 == 0;
            var tx = new AccountTransaction(date.plusMinutes(i), "USD", 1000 + i, null,
                            credit ? Type.INTEREST : Type.INTEREST_CHARGE);
            tx.setNote("  Sample " + i + "  ");
            tx.setSource("broker.pdf");
            account.addTransaction(tx);
            originals.add(tx);

            var row = new JsonObject();
            row.addProperty("uuid", tx.getUUID());
            row.addProperty("account", usd);
            row.addProperty("date", tx.getDateTime().toString());
            row.addProperty("type", credit ? "interest" : "interest-charge");
            row.addProperty("note", tx.getNote());
            row.addProperty("evidence", "statement line " + i);
            var amount = new JsonObject();
            amount.addProperty("currency", "USD");
            amount.addProperty("value", BigDecimal.valueOf(tx.getAmount(), 2));
            row.add("amount", amount);
            rows.add(row);
        }
        var balance = account.getCurrentAmount(LocalDateTime.MAX);
        var dirty = new AtomicInteger();
        client.addPropertyChangeListener("dirty", event -> dirty.incrementAndGet());
        send(route, request.toString(), false, 401);
        call(tool, "sample", request.toString(), false, true);
        registry.setEnabled(files.getFirst().getPath(), false);
        send(route, request.toString(), true, 404);
        call(tool, "sample", request.toString(), true, true);
        registry.setEnabled(files.getFirst().getPath(), true);

        var text = call(tool, "sample", request.toString(), true, false);
        assertThat(text, containsString("Preview only"));
        assertThat(text, not(containsString("not saved to disk")));
        var preview = JsonParser.parseString(text.split("\n", 2)[0]).getAsJsonObject();
        assertThat(preview.get("changed").getAsInt(), is(0));
        assertThat(preview.getAsJsonArray("items").size(), is(rows.size()));
        request.addProperty("dryRun", false);
        request.add("previewId", preview.get("previewId"));
        host.setUserEditing(true);
        send(route, request.toString(), true, 423);
        call(tool, "sample", request.toString(), true, true);
        host.setUserEditing(false);
        assertThat(dirty.get(), is(0));
        assertThat(originals.getFirst().getType(), is(Type.INTEREST));
        assertThat(originals.getLast().getType(), is(Type.INTEREST_CHARGE));

        var receipt = call(tool, "sample", request.toString(), true, false);
        assertThat(receipt, containsString("not saved to disk"));
        var result = JsonParser.parseString(receipt.split("\n", 2)[0]).getAsJsonObject();
        assertThat(result.get("changed").getAsInt(), is(rows.size()));
        assertThat(result.get("items"), is(preview.get("items")));
        assertThat(result.has("previewId"), is(false));
        call(tool, "sample", request.toString(), true, true);
        assertThat(dirty.get(), is(1));
        assertThat(account.getCurrentAmount(LocalDateTime.MAX), is(balance));
        assertThat(interest.getType(), is(Type.INTEREST));
        assertThat(host.hasAccessedOutsideUIThread(), is(false));

        var file = tempFolder.newFile("reclassified.portfolio");
        ClientFactory.saveAs(client, file, null, EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED));
        var reopened = ClientFactory.load(file, null, new NullProgressMonitor()).getAccounts().get(1);
        assertThat(reopened.getCurrentAmount(LocalDateTime.MAX), is(balance));
        assertThat(reopened.getTransactions().size(), is(rows.size() + 1));
        assertThat(reopened.getTransactions().getFirst().getType(), is(Type.INTEREST));
        for (int i = 0; i < rows.size(); i++)
        {
            var row = rows.get(i).getAsJsonObject();
            var change = result.getAsJsonArray("items").get(i).getAsJsonObject();
            var tx = reopened.getTransactions().get(i + 1);
            var credit = i % 2 == 0;
            assertThat(account.getTransactions().get(i + 1), sameInstance(originals.get(i)));
            assertThat(change.get("fromType"), is(row.get("type")));
            assertThat(change.get("toType").getAsString(), is(credit ? "option-premium" : "option-premium-charge"));
            assertThat(change.get("uuid"), is(row.get("uuid")));
            assertThat(tx.getUUID(), is(row.get("uuid").getAsString()));
            assertThat(tx.getType(), is(credit ? Type.OPTION_PREMIUM : Type.OPTION_PREMIUM_CHARGE));
            assertThat(tx.getNote(), is(row.get("note").getAsString()));
            assertThat(tx.getSource(), is("broker.pdf"));
            assertThat(tx.getAmount(), is(1000L + i));
            assertThat(tx.getDateTime(), is(date.plusMinutes(i)));
        }
    }

    private JsonObject get(String uuid) throws Exception
    {
        return send(TRANSACTIONS + "/" + uuid, null, true, 200);
    }
}
