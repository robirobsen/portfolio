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
}
