package name.abuchen.portfolio.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import name.abuchen.portfolio.datatransfer.ImportAction.Status;
import name.abuchen.portfolio.datatransfer.actions.InsertAction;
import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.ReserveLedger.Entry;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.ExchangeRateTimeSeries;
import name.abuchen.portfolio.money.FixedExchangeRateTimeSeries;

@SuppressWarnings("nls")
public class ReserveLedgerTest
{
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private final Client client = new Client();
    private final LocalDate first = LocalDate.of(2022, 1, 3);
    private final Account internal = new AccountBuilder("USD").addTo(client);
    private final Account cash = new AccountBuilder("USD").addTo(client);
    private final Portfolio portfolio = new Portfolio("Example");
    private Plan plan;

    @Before
    public void setup()
    {
        portfolio.setReferenceAccount(cash);
        client.addPortfolio(portfolio);
        var position = new Position(portfolio.getUUID(), "EX", first.plusMonths(2), "PUT", BigDecimal.TEN, "USD", -1,
                        100, null);
        var statement = new Snapshot(first, List.of(position));
        DerivativeLedger.store(client, statement);
        var tx = new AccountTransaction(first.atStartOfDay(), "USD", 1000_00, null, Type.RESERVE_BUILD);
        tx.setNote("Note <one> & two");
        internal.addTransaction(tx);
        var entry = new Entry(tx.getUUID(), first, first.plusDays(1), tx.getNote(), 1000_00, 1000_00, 1000_00, 0);
        plan = new Plan(portfolio.getUUID(), List.of(cash.getUUID()), "USD", List.of(entry), List.of(statement));
    }

    @Test
    public void testMigrationAndPersistence() throws IOException
    {
        assertNull(ReserveLedger.read(client));
        assertEquals(72, client.getVersionForWriting());
        ReserveLedger.migrate(client, internal, plan);
        assertEquals(List.of(cash), client.getAccounts());
        assertTrue(cash.getTransactions().isEmpty());
        assertEquals(73, client.getVersionForWriting());
        assertThrows(IllegalArgumentException.class, () -> ReserveLedger.migrate(client, internal, plan));
        assertEquals(plan, ReserveLedger.read(client));

        for (var flags : List.of(EnumSet.of(SaveFlag.XML), EnumSet.of(SaveFlag.XML, SaveFlag.ID_REFERENCES),
                        EnumSet.of(SaveFlag.XML, SaveFlag.COMPRESSED), EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED),
                        EnumSet.of(SaveFlag.BINARY, SaveFlag.ENCRYPTED)))
        {
            var password = flags.contains(SaveFlag.ENCRYPTED) ? "synthetic".toCharArray() : null;
            var file = tempFolder.newFile();
            ClientFactory.saveAs(client, file, password, flags);
            var restored = ClientFactory.load(file, password, new NullProgressMonitor());
            assertEquals(73, restored.getFileVersionAfterRead());
            assertEquals(plan, ReserveLedger.read(restored));
            assertTrue(restored.getAllTransactions().isEmpty());
        }
    }

    @Test
    public void testInvalidSourcesAreUntouched()
    {
        portfolio.setReferenceAccount(internal);
        assertThrows(IllegalArgumentException.class, () -> ReserveLedger.migrate(client, internal, plan));
        portfolio.setReferenceAccount(cash);
        internal.getTransactions().getFirst().setNote("Another note");
        assertThrows(IllegalArgumentException.class, () -> ReserveLedger.migrate(client, internal, plan));
        internal.getTransactions().getFirst().setNote(plan.history().getFirst().note());
        internal.addTransaction(new AccountTransaction(first.atStartOfDay(), "USD", 10_00, null, Type.DEPOSIT));
        assertThrows(IllegalArgumentException.class, () -> ReserveLedger.migrate(client, internal, plan));
        assertEquals(2, internal.getTransactions().size());
        assertTrue(client.getAccounts().contains(internal));
        assertFalse(ReserveLedger.isConfigured(client));
    }

    @Test
    public void testStatementsAreRetainedAndSameDayIsReplaced()
    {
        ReserveLedger.migrate(client, internal, plan);
        var initial = plan.statements().getFirst();
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeLedger.store(client, new Snapshot(first.plusDays(1), List.of())));
        assertEquals(initial, DerivativeLedger.read(client));
        var asOf = first.plusDays(2);
        var closed = new Snapshot(asOf, List.of());
        DerivativeLedger.store(client, closed);
        DerivativeLedger.store(client, closed);
        assertEquals(List.of(initial, closed), ReserveLedger.read(client).statements());
        var revised = new Snapshot(asOf, initial.positions());
        DerivativeLedger.store(client, revised);
        assertEquals(List.of(initial, revised), ReserveLedger.read(client).statements());
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(client, initial));
        assertEquals(plan.history(), ReserveLedger.read(client).history());
        assertEquals(revised, DerivativeLedger.read(client));
    }

    @Test
    public void testImportCannotDuplicateAnAutomaticReserve()
    {
        ReserveLedger.migrate(client, internal, plan);
        var action = new InsertAction(client);
        for (var type : List.of(Type.RESERVE_BUILD, Type.RESERVE_RELEASE))
        {
            var tx = new AccountTransaction(first.atStartOfDay(), "USD", 10_00, null, type);
            assertEquals(Status.Code.ERROR, action.process(tx, cash).getCode());
        }
        assertTrue(cash.getTransactions().isEmpty());
    }

    @Test
    public void testInconsistentHistoryRejected()
    {
        var entry = plan.history().getFirst();
        assertThrows(IllegalArgumentException.class, () -> new Plan(plan.portfolio(), plan.accounts(), "USD",
                        List.of(entry, entry), plan.statements()));
        assertThrows(IllegalArgumentException.class,
                        () -> new Entry(entry.uuid(), first, first, "", 10, 10, 30, 25));
        assertThrows(IllegalArgumentException.class, () -> new Plan(plan.portfolio(), List.of(cash.getUUID(),
                        cash.getUUID()), "USD", List.of(entry), plan.statements()));
    }

    @Test
    public void testPortfolioWithoutOpeningAccountStartsAtConfigurationDate()
    {
        client.removeAccount(internal);
        var day = first.plusDays(2);
        var ids = List.of(cash.getUUID());
        var preview = ReserveLedger.preview(client, portfolio.getUUID(), ids, "USD", day);
        assertFalse(ReserveLedger.isConfigured(client));
        assertNull(ReserveLedger.read(client));
        assertEquals(preview, ReserveLedger.configure(client, portfolio.getUUID(), ids, "USD", day));
        assertTrue(ReserveLedger.requiresVersion74(client));
        assertEquals(74, client.getVersionForWriting());
        var projection = ReserveProjection.calculate(client, preview, new ExchangeRateProviderFactory(client), day);
        assertEquals(1, projection.rows().size());
        var row = projection.rows().getFirst();
        assertFalse(row.imported());
        assertEquals(1000_00, row.change());
        assertEquals(first, row.asOf());
        assertEquals(day, row.date());
        assertTrue(client.getAllTransactions().isEmpty());
    }

    @Test
    public void testPlanWithoutReportedPositionsIsNotImplicitlyEmpty()
    {
        var empty = new Client();
        var account = new AccountBuilder("USD").addTo(empty);
        var p = new Portfolio("Other");
        p.setReferenceAccount(account);
        empty.addPortfolio(p);
        var ids = List.of(account.getUUID());
        assertThrows(IllegalArgumentException.class,
                        () -> ReserveLedger.configure(empty, p.getUUID(), ids, "USD", first));
        DerivativeLedger.storePortfolio(empty, p.getUUID(), new Snapshot(first, List.of()));
        var configured = ReserveLedger.configure(empty, p.getUUID(), ids, "USD", first);
        var projection = ReserveProjection.calculate(empty, configured, new ExchangeRateProviderFactory(empty), first);
        assertEquals(0, projection.rows().getFirst().balance());
    }

    @Test
    public void testChangesCannotOverwriteEarlierCashEventsOrDoubleCountAccounts()
    {
        ReserveLedger.migrate(client, internal, plan);
        var other = new AccountBuilder("USD").addTo(client);
        var p = new Portfolio("Other");
        p.setReferenceAccount(other);
        client.addPortfolio(p);
        var day = first.plusDays(4);
        var old = List.of(cash.getUUID());
        var next = List.of(other.getUUID());
        cash.addTransaction(new AccountTransaction(day.minusDays(1).atStartOfDay(), "USD", 20_00, null, Type.DEPOSIT));
        assertThrows(IllegalArgumentException.class,
                        () -> ReserveLedger.configure(client, portfolio.getUUID(), next, "USD", day.minusDays(2)));
        assertThrows(IllegalArgumentException.class, () -> ReserveLedger.configure(client, p.getUUID(), old, "USD", day));
        assertEquals(plan, ReserveLedger.read(client));
        var revised = ReserveLedger.configure(client, portfolio.getUUID(), next, "USD", day);
        assertEquals(old, revised.accountsAt(day.minusDays(1)));
        assertEquals(next, revised.accountsAt(day));
        assertThrows(IllegalArgumentException.class,
                        () -> ReserveLedger.configure(client, p.getUUID(), old, "USD", day.minusDays(1)));
        ReserveLedger.configure(client, p.getUUID(), old, "USD", day);
        assertEquals(2, ReserveLedger.plans(client).size());
        var result = ReserveProjection.calculate(client, revised, new ExchangeRateProviderFactory(client), day);
        assertEquals(3, result.rows().size());
        assertEquals(980_00, result.rows().get(1).balance());
        assertEquals(1000_00, result.rows().getLast().balance());
        assertEquals(20_00, result.rows().getLast().change());
    }

    @Test
    public void testCurrencyChangeConvertsPriorReserveWithoutRelabelingHistory()
    {
        ReserveLedger.migrate(client, internal, plan);
        var day = first.plusDays(2);
        var changed = ReserveLedger.configure(client, portfolio.getUUID(), plan.accounts(), "EUR", day);
        assertEquals("USD", changed.currencyAt(first));
        assertEquals("EUR", changed.currencyAt(day));
        var rates = new ExchangeRateProviderFactory(client)
        {
            @Override
            public boolean hasTimeSeries(String source, String target)
            {
                return "USD".equals(source) && "EUR".equals(target);
            }

            @Override
            public ExchangeRateTimeSeries getTimeSeries(String source, String target)
            {
                return new FixedExchangeRateTimeSeries(null, 1, new BigDecimal("0.8"), source, target);
            }
        };
        var rows = ReserveProjection.calculate(client, changed, rates, day).rows();
        assertEquals(2, rows.size());
        assertEquals(1000_00, rows.getFirst().balance());
        assertEquals(800_00, rows.getLast().balance());
        assertEquals(0, rows.getLast().change());
        assertEquals(plan.history(), changed.history());
    }

    @Test
    public void testScopedStatementsAndIndependentPlansSurviveReopening() throws IOException
    {
        ReserveLedger.migrate(client, internal, plan);
        var second = new Portfolio("Other");
        var other = new AccountBuilder("EUR").addTo(client);
        second.setReferenceAccount(other);
        client.addPortfolio(second);
        var initial = new Snapshot(first.plusDays(1), List.of());
        DerivativeLedger.storePortfolio(client, second.getUUID(), initial);
        assertEquals(plan, ReserveLedger.read(client));
        var next = ReserveLedger.configure(client, second.getUUID(), List.of(other.getUUID()), "EUR", initial.asOf());
        var replacement = new Snapshot(first.plusDays(3), List.of());
        DerivativeLedger.storePortfolio(client, portfolio.getUUID(), replacement);
        var updated = ReserveLedger.plans(client);
        assertEquals(next, updated.getLast());
        assertEquals(2, updated.getFirst().statements().size());
        assertEquals(replacement, updated.getFirst().statements().getLast());
        for (var flags : List.of(EnumSet.of(SaveFlag.XML), EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED)))
        {
            var file = tempFolder.newFile();
            ClientFactory.saveAs(client, file, null, flags);
            var restored = ClientFactory.load(file, null, new NullProgressMonitor());
            assertEquals(74, restored.getFileVersionAfterRead());
            assertEquals(updated, ReserveLedger.plans(restored));
            assertEquals(initial, DerivativeLedger.read(restored, second.getUUID()));
            assertEquals(replacement, DerivativeLedger.read(restored, portfolio.getUUID()));
        }
    }
}
