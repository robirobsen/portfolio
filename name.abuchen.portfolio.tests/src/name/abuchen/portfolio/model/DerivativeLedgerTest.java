package name.abuchen.portfolio.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;

@SuppressWarnings("nls")
public class DerivativeLedgerTest
{
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private final Client client = new Client();
    private final Portfolio first = new Portfolio("First");
    private final Portfolio second = new Portfolio("Second");

    private static final String POSITION = """
                    {"portfolio":"%s","symbol":"EX.B","expiry":"2024-06-21","right":"PUT","strike":23.500,
                     "currency":"USD","quantity":-2,"multiplier":100,"mark":0.4321}
                    """;

    @Before
    public void setup()
    {
        var account = new AccountBuilder().interest("2024-06-12", 313).addTo(client);
        first.setReferenceAccount(account);
        second.setReferenceAccount(account);
        client.addPortfolio(first);
        client.addPortfolio(second);
    }

    private static String json(String positions)
    {
        return "{\"asOf\":\"2024-06-20\",\"positions\":[" + positions + "]}";
    }

    @Test
    public void testReadAndStoreBothPortfoliosWithoutBooking() throws IOException
    {
        assertNull(DerivativeLedger.read(client));
        var input = json(POSITION.formatted(first.getUUID()).replace("EX.B", "A&B") + ","
                        + POSITION.formatted(second.getUUID()).replace("0.4321", "null"));
        var data = DerivativeLedger.parse(client, input);
        assertNull(DerivativeLedger.read(client));
        assertEquals(2, data.positions().size());
        assertEquals(new BigDecimal("4700.000"), data.positions().get(0).nominal());
        assertEquals(new BigDecimal("-86.4200"), data.positions().get(0).marketValue());
        assertNull(data.positions().get(1).marketValue());
        assertEquals(data, DerivativeLedger.parse(client, DerivativeLedger.export(data)));

        var events = new ArrayList<String>();
        client.addPropertyChangeListener(event -> events.add(event.getPropertyName()));
        DerivativeLedger.store(client, data);
        DerivativeLedger.store(client, data);
        assertEquals(List.of("touch"), events);
        assertEquals(data, DerivativeLedger.read(client));
        assertNoNewTransactions(client);

        var xml = new File(tempFolder.getRoot(), "client.xml");
        ClientFactory.saveAs(client, xml, null, EnumSet.of(SaveFlag.XML));
        var fromXml = ClientFactory.load(xml, null, new NullProgressMonitor());
        assertEquals(data, DerivativeLedger.read(fromXml));
        assertNoNewTransactions(fromXml);

        var binary = new File(tempFolder.getRoot(), "client.portfolio");
        ClientFactory.saveAs(fromXml, binary, null, EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED));
        var fromBinary = ClientFactory.load(binary, null, new NullProgressMonitor());
        assertEquals(data, DerivativeLedger.read(fromBinary));
        assertNoNewTransactions(fromBinary);
    }

    private static void assertNoNewTransactions(Client data)
    {
        assertEquals(2, data.getPortfolios().size());
        assertTrue(data.getPortfolios().stream().allMatch(p -> p.getTransactions().isEmpty()));
        assertEquals(1, data.getAccounts().size());
        var entries = data.getAccounts().get(0).getTransactions();
        assertEquals(1, entries.size());
        assertEquals(AccountTransaction.Type.INTEREST, entries.get(0).getType());
        assertEquals(313, entries.get(0).getAmount());
        assertTrue(data.getSecurities().isEmpty());
    }

    @Test
    public void testRejectOlderOrUnrelatedStatementWithoutReplacingData()
    {
        var data = DerivativeLedger.parse(client, json(POSITION.formatted(first.getUUID())));
        DerivativeLedger.store(client, data);
        var older = new Snapshot(data.asOf().minusDays(1), List.of());
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(client, older));
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(new Client(), data));
        assertEquals(data, DerivativeLedger.read(client));

        client.removePortfolio(first);
        assertEquals(data, DerivativeLedger.read(client));
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.parse(client, DerivativeLedger.export(data)));
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(client, data));
        var empty = DerivativeLedger.parse(client, json(""));
        DerivativeLedger.store(client, empty);
        assertEquals(empty, DerivativeLedger.read(client));
    }

    @Test
    public void testValidateContractIdentityAndDates()
    {
        var p = POSITION.formatted(first.getUUID());
        reject(json(p + "," + p.replace("23.500", "23.5").replace("EX.B", "ex.b").replace("-2,", "-3,")));
        reject(json(p.replace(first.getUUID(), new Portfolio().getUUID())));
        reject(json(p.replace("2024-06-21", "2024-06-19")));
        reject(json(p.replace("2024-06-21", "2024-02-31")));
        reject(json("").replace("2024-06-20", LocalDate.now().plusDays(1).toString()));
        reject(json("").replace("2024-06-20", "2024-6-20"));
        reject(json("").replace("2024-06-20", "+02024-06-20"));
        var data = DerivativeLedger.parse(client, json(p + "," + p.replace("PUT", "CALL")
                        .replace("2024-06-21", "2024-06-20").replace("0.4321", "0")));
        assertEquals(BigDecimal.ZERO, data.positions().get(1).marketValue());
        assertThrows(UnsupportedOperationException.class, () -> data.positions().clear());
    }

    @Test
    public void testRejectInvalidNumbersAndSymbols()
    {
        var p = POSITION.formatted(first.getUUID());
        for (String invalid : List.of("0", "1", "-2.1", "\"-2\"", "-2147483648", "-2147483649"))
            reject(json(p.replace(":-2,", ":" + invalid + ",")));
        for (String invalid : List.of("0", "-1", "2.5", "2147483648"))
            reject(json(p.replace("100", invalid)));
        for (String invalid : List.of("0", "-5", "1e10000", "1e-10000", "NaN", "\"23.50\""))
            reject(json(p.replace("23.500", invalid)));
        for (String invalid : List.of("", " ", "EX.B ", "EX.B\\n", "A\\tB", "X\\uFFFF", "X\\uD800",
                        "X\\u202E", "A".repeat(129)))
            reject(json(p.replace("EX.B", invalid)));
        reject(json(p.replace("PUT", "put")));
        reject(json(p.replace("USD", "INVALID")));
        reject(json(p.replace("0.4321", "-0.01")));
    }

    @Test
    public void testRejectMalformedOrAmbiguousJson()
    {
        var p = POSITION.formatted(first.getUUID());
        reject(null);
        reject("{");
        reject("{}");
        reject("[]");
        reject("{\"asOf\":\"2024-06-20\"}");
        reject(json("") + "{}");
        reject(json("").replace("[]", "{}"));
        reject(json("").replace("[]", "[],\"positions\":[]"));
        reject(json("").replace("[]", "[],\"unknown\":true"));
        reject(json(p.replace("\"mark\":0.4321", "\"mark\":null,\"mark\":1")));
        reject(json(p.replace("\"quantity\":-2,", "")));
        reject(json(p.replace("\"mark\"", "\"extra\"")));
        reject(json("null"));
        reject(json(p + ","));
        reject(json(" ".repeat(DerivativeLedger.MAX_JSON_LENGTH)));
        reject(json((p + ",").repeat(DerivativeLedger.MAX_POSITIONS) + p));
    }

    private void reject(String input)
    {
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.parse(client, input));
    }

    @Test
    public void testLargePositionsDoNotOverflowOrLosePrecision()
    {
        var p = new Position(first.getUUID(), "EX", LocalDate.of(2024, 6, 21), "CALL", BigDecimal.TEN, "EUR",
                        -100_000, 100_000, new BigDecimal("0.000000000001"));
        assertEquals(new BigDecimal("100000000000"), p.nominal());
        assertEquals(new BigDecimal("-0.010000000000"), p.marketValue());
    }

    @Test
    public void scopedStatementsRetainDatesAndEmptyBalancesAfterReload() throws IOException
    {
        var firstId = first.getUUID();
        var secondId = second.getUUID();
        var data = DerivativeLedger.parse(client, json(POSITION.formatted(firstId)));
        DerivativeLedger.storePortfolio(client, firstId, data);
        assertNull(DerivativeLedger.read(client, secondId));
        var empty = new Snapshot(data.asOf().plusDays(1), List.of());
        DerivativeLedger.storePortfolio(client, secondId, empty);
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(client, data));
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.storePortfolio(client, secondId, data));
        for (var flags : List.of(EnumSet.of(SaveFlag.XML), EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED)))
        {
            var file = new File(tempFolder.getRoot(), flags.contains(SaveFlag.XML) ? "scope.xml" : "scope.portfolio");
            ClientFactory.saveAs(client, file, null, flags);
            var copy = ClientFactory.load(file, null, new NullProgressMonitor());
            assertEquals(74, copy.getFileVersionAfterRead());
            assertEquals(data, DerivativeLedger.read(copy, firstId));
            assertEquals(empty, DerivativeLedger.read(copy, secondId));
            assertEquals(data.asOf(), DerivativeLedger.dates(copy).get(firstId));
            assertEquals(empty.asOf(), DerivativeLedger.dates(copy).get(secondId));
            assertNoNewTransactions(copy);
        }
    }

    @Test
    public void rejectMixedTargetAndRegressionsEvenWithNoPriorContracts()
    {
        var one = DerivativeLedger.parse(client, json(POSITION.formatted(first.getUUID())));
        DerivativeLedger.store(client, one);
        var invalid = new Snapshot(one.asOf().minusDays(1), List.of());
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeLedger.storePortfolio(client, second.getUUID(), invalid));
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeLedger.storePortfolio(client, second.getUUID(), one));
        assertEquals(one, DerivativeLedger.read(client));
        assertNoNewTransactions(client);
    }
}
