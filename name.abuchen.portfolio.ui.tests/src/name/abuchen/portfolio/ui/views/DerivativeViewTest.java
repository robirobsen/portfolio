package name.abuchen.portfolio.ui.views;

import static org.hamcrest.CoreMatchers.is;
import static org.hamcrest.CoreMatchers.not;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.ui.Messages;

@SuppressWarnings("nls")
public class DerivativeViewTest
{
    private static final LocalDate DATE = LocalDate.of(2024, 2, 28);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Client client = new Client();
    private final Portfolio first = new Portfolio("Broker");
    private final Portfolio second = new Portfolio("Broker");
    private final Snapshot statement;

    public DerivativeViewTest()
    {
        client.addPortfolio(first);
        client.addPortfolio(second);
        statement = new Snapshot(DATE, List.of(
                        new Position(first.getUUID(), "AAA", DATE, "PUT", new BigDecimal("12.50"), "USD", -2, 100, null),
                        new Position(second.getUUID(), "AAA", DATE.plusDays(2), "CALL", BigDecimal.TEN, "EUR", -1, 50,
                                        new BigDecimal("0.20"))));
    }

    private Path file(Snapshot data) throws IOException
    {
        return Files.writeString(folder.newFile().toPath(), DerivativeLedger.export(data));
    }

    @Test
    public void filterKeepsRetiredAndEmptyPortfoliosAndDistinguishesNames()
    {
        var empty = new Portfolio("Empty");
        client.addPortfolio(empty);
        second.setRetired(true);
        var names = DerivativeView.portfolioNames(client);

        assertThat(names.size(), is(3));
        assertThat(names.get(first.getUUID()), not(names.get(second.getUUID())));
        assertThat(names.get(empty.getUUID()), is("Empty"));
        assertThat(DerivativeTable.rows(null, names, null).isEmpty(), is(true));
        assertThat(DerivativeTable.rows(statement, names, null).size(), is(2));
        assertThat(DerivativeTable.rows(statement, names, empty.getUUID()).isEmpty(), is(true));
        var selected = DerivativeTable.rows(statement, names, second.getUUID());
        assertThat(selected.size(), is(1));
        assertThat(selected.getFirst().position(), is(statement.positions().getLast()));
        assertThat(selected.getFirst().portfolio(), is(names.get(second.getUUID())));
    }

    @Test
    public void daysAreRelativeToStatementAndAbsentMarksAreBlank()
    {
        var rows = DerivativeTable.rows(statement, DerivativeView.portfolioNames(client), null);
        var put = rows.getFirst();
        assertThat(put.days(), is(0L));
        assertThat(put.type(), is(Messages.DerivativeShortPut));
        assertThat(DerivativeTable.format(put.position().mark()), is(""));
        assertThat(DerivativeTable.format(put.position().marketValue()), is(""));
        assertThat(DerivativeTable.format(BigDecimal.ZERO), not(""));
        var call = rows.getLast();
        assertThat(call.days(), is(2L));
        assertThat(call.type(), is(Messages.DerivativeShortCall));
        assertThat(call.position().marketValue(), is(new BigDecimal("-10.00")));
        assertThat(call.position().nominal(), is(new BigDecimal("500")));
    }

    @Test
    public void discreetModeMasksAmountsAndContractCounts()
    {
        boolean active = DiscreetMode.isActive();
        try
        {
            DiscreetMode.setActive(true);
            assertThat(DerivativeTable.format(new BigDecimal("3.45")), is(DiscreetMode.HIDDEN_AMOUNT));
            assertThat(DerivativeTable.format(-2), is(DiscreetMode.HIDDEN_AMOUNT));
            assertThat(DerivativeTable.format(null), is(""));
        }
        finally
        {
            DiscreetMode.setActive(active);
        }
    }

    @Test
    public void onlyConfirmedChangesReplaceTheWholeStatement() throws IOException
    {
        var old = new Snapshot(DATE.minusDays(1), List.of());
        DerivativeLedger.store(client, old);
        var input = file(statement);
        assertThat(DerivativeView.importStatement(client, input, (previous, incoming) -> {
            assertThat(previous, is(old));
            assertThat(incoming, is(statement));
            assertThat(DerivativeLedger.read(client), is(old));
            return false;
        }), is(false));
        assertThat(DerivativeLedger.read(client), is(old));

        assertThat(DerivativeView.importStatement(client, input, (a, b) -> true), is(true));
        assertThat(DerivativeLedger.read(client), is(statement));
        assertThat(DerivativeView.importStatement(client, input, (a, b) -> true), is(false));

        var closed = new Snapshot(DATE.plusDays(1), List.of());
        assertThat(DerivativeView.importStatement(client, file(closed), (a, b) -> true), is(true));
        assertThat(DerivativeLedger.read(client), is(closed));
    }

    @Test
    public void invalidFilesDoNotReachConfirmation() throws IOException
    {
        var input = file(statement);
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeView.importStatement(new Client(), input, (a, b) -> {
                            fail("Unknown portfolios must be rejected before the preview");
                            return true;
                        }));
        Files.writeString(input, "{");
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeView.importStatement(client, input, (a, b) -> true));
    }

    @Test
    public void previewCannotOverwriteConcurrentChange() throws IOException
    {
        var input = file(statement);
        var changed = new Snapshot(DATE, List.of());
        assertThrows(IllegalArgumentException.class, () -> DerivativeView.importStatement(client, input, (a, b) -> {
            DerivativeLedger.store(client, changed);
            return true;
        }));
        assertThat(DerivativeLedger.read(client), is(changed));
    }

    @Test
    public void deletedPortfolioDoesNotHideTheRemainingStatement() throws IOException
    {
        DerivativeLedger.store(client, statement);
        client.removePortfolio(first);
        var names = DerivativeView.portfolioNames(client);
        var saved = DerivativeLedger.read(client);
        var rows = DerivativeTable.rows(saved, names, null);
        assertThat(rows.size(), is(2));
        assertThat(rows.getFirst().portfolio(), is(Messages.LabelUnknown + " (" + first.getUUID().substring(0, 8) + ")"));
        assertThat(rows.getLast().portfolio(), is(second.getName()));
        assertThat(DerivativeTable.rows(saved, names, second.getUUID()).size(), is(1));
        var empty = new Snapshot(DATE, List.of());
        assertThat(DerivativeView.importStatement(client, file(empty), (previous, next) -> {
            assertThat(previous, is(statement));
            return false;
        }), is(false));
        assertThat(DerivativeLedger.read(client), is(statement));
    }

    @Test
    public void newStatementCanRecoverFromDeletedPortfolio() throws IOException
    {
        DerivativeLedger.store(client, statement);
        client.removePortfolio(first);
        var replacement = new Snapshot(DATE, List.of(statement.positions().getLast()));
        assertThat(DerivativeView.importStatement(client, file(replacement), (a, b) -> true), is(true));
        assertThat(DerivativeLedger.read(client), is(replacement));
    }

    private byte[] report(String day)
    {
        return ("""
                        <FlexQueryResponse><FlexStatements>
                        <FlexStatement accountId="EXAMPLE" toDate="%s"><OpenPositions>
                        <OpenPosition assetCategory="OPT" currency="USD" underlyingSymbol="ABC" multiplier="100"
                          strike="22.5" expiry="20240920" putCall="P" reportDate="%s" levelOfDetail="SUMMARY"
                          side="Short" position="-2" markPrice="1.25" />
                        </OpenPositions></FlexStatement></FlexStatements></FlexQueryResponse>
                        """).formatted(day, day).getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void scopedPreviewAndUpdatesPreserveOtherPortfoliosAndTheirDates()
    {
        DerivativeLedger.store(client, statement);
        var id = first.getUUID();
        var input = report("20240301");
        var names = DerivativeView.portfolioNames(client);
        assertThat(DerivativeView.importPortfolio(client, id, input, (old, next) -> {
            var preview = DerivativeTable.preview(old, next, names, DerivativeLedger.dates(client));
            assertThat(preview.size(), is(2));
            assertThat(preview.getFirst().change().previous() == null, is(true));
            assertThat(preview.getLast().change().current() == null, is(true));
            return false;
        }), is(false));
        assertThat(DerivativeLedger.read(client), is(statement));
        assertThat(DerivativeView.importPortfolio(client, id, input, (a, b) -> true), is(true));
        var dates = DerivativeLedger.dates(client);
        assertThat(dates.get(id), is(DATE.plusDays(2)));
        assertThat(dates.get(second.getUUID()), is(DATE));
        var rows = DerivativeTable.rows(DerivativeLedger.read(client), names, second.getUUID(), dates);
        assertThat(rows.getFirst().days(), is(2L));
        assertThat(DerivativeView.importPortfolio(client, id, input, (a, b) -> true), is(false));
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeView.importPortfolio(client, id, report("20240229"), (a, b) -> true));
        assertThrows(IllegalArgumentException.class, () -> DerivativeLedger.store(client, statement));
        assertThat(DerivativeLedger.dates(client), is(dates));
    }

    @Test
    public void rejectConcurrentScopedChangesAndInvalidReports()
    {
        var id = first.getUUID();
        var input = report("20240301");
        assertThrows(IllegalArgumentException.class, () -> DerivativeView.importPortfolio(client, id, input, (a, b) -> {
            DerivativeLedger.store(client, statement);
            return true;
        }));
        assertThrows(IllegalArgumentException.class,
                        () -> DerivativeView.importPortfolio(client, id, new byte[0], (a, b) -> true));
        assertThat(DerivativeLedger.read(client), is(statement));
    }

    @Test
    public void compareContractsUsingNormalizedStrikesAndShowQuantityChanges()
    {
        var changed = new Position(first.getUUID(), "AAA", DATE, "PUT", new BigDecimal("12.5"), "USD", -3, 100, null);
        var next = new Snapshot(DATE, List.of(changed, statement.positions().getLast()));
        var rows = DerivativeTable.preview(statement, next, DerivativeView.portfolioNames(client), java.util.Map.of());
        assertThat(rows.size(), is(2));
        assertThat(rows.getFirst().change().unchanged(), is(false));
        assertThat(rows.getFirst().change().previous().quantity(), is(-2));
        assertThat(rows.getFirst().change().current().quantity(), is(-3));
        assertThat(rows.getLast().change().unchanged(), is(true));
    }
}
