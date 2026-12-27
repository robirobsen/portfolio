package name.abuchen.portfolio.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveLedger.Entry;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.model.ReserveProjection.Row;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.ui.Messages;

@SuppressWarnings("nls")
public class ReserveOverviewTest
{
    private static final LocalDate DATE = LocalDate.of(2024, 3, 5);
    private final Client client = new Client();
    private final ExchangeRateProviderFactory rates = new ExchangeRateProviderFactory(client);
    private final Account cash = new Account("Cash");
    private final Portfolio portfolio = new Portfolio("Options");
    private final Plan plan;

    public ReserveOverviewTest()
    {
        client.setBaseCurrency("EUR");
        client.addAccount(cash);
        cash.addTransaction(new AccountTransaction(DATE.atStartOfDay(), "EUR", 700_00, null, Type.DEPOSIT));
        portfolio.setReferenceAccount(cash);
        client.addPortfolio(portfolio);

        var book = new Account("Old");
        client.addAccount(book);
        var tx = new AccountTransaction(DATE.atStartOfDay(), "EUR", 300_00, null, Type.RESERVE_BUILD);
        tx.setNote("Original note 300");
        book.addTransaction(tx);

        var put = new Position(portfolio.getUUID(), "XYZ", DATE.plusMonths(2), "PUT", BigDecimal.TEN, "EUR", -1,
                        100, null);
        var statement = new Snapshot(DATE.minusDays(1), List.of(put));
        DerivativeLedger.store(client, statement);
        var opening = new Entry(tx.getUUID(), DATE, DATE, tx.getNote(), 300_00, 300_00, 1000_00, 700_00);
        plan = new Plan(portfolio.getUUID(), List.of(cash.getUUID()), "EUR", List.of(opening), List.of(statement));
        ReserveLedger.migrate(client, book, plan);
    }

    @Test
    public void onlyTheLinkedPortfolioAndTheWholeFileShowTheFigures()
    {
        assertTrue(ReserveOverview.applies(plan, null));
        assertTrue(ReserveOverview.applies(plan, portfolio.getUUID()));
        assertFalse(ReserveOverview.applies(plan, UUID.randomUUID().toString()));
        assertFalse(ReserveOverview.applies(null, null));
    }

    @Test
    public void onlyAnUnambiguousEffectivePlanIsShown()
    {
        var other = new Portfolio("Other");
        var account = new Account("Second");
        client.addAccount(account);
        other.setReferenceAccount(account);
        client.addPortfolio(other);
        var next = DATE.plusDays(2);
        var configured = ReserveLedger.configure(client, other.getUUID(), List.of(account.getUUID()), "EUR", next);
        var plans = ReserveLedger.plans(client);
        assertEquals(plan, ReserveOverview.selectPlan(List.of(plan), null, DATE));
        assertNull(ReserveOverview.selectPlan(plans, null, next));
        assertNull(ReserveOverview.selectPlan(plans, other.getUUID(), DATE));
        assertNull(ReserveOverview.selectPlan(plans, portfolio.getUUID(), DATE.minusDays(1)));
        assertEquals(configured, ReserveOverview.selectPlan(plans, other.getUUID(), next));
        assertEquals(plan, ReserveOverview.selectPlan(plans, portfolio.getUUID(), next));
    }

    @Test
    public void eachDisplayedRowUsesItsOwnReportingCurrency()
    {
        var next = DATE.plusDays(2);
        var revised = ReserveLedger.configure(client, portfolio.getUUID(), plan.accounts(), "USD", next);
        var opening = ReserveOverview.imported(revised).getFirst();
        var later = new Row(next, DATE, "", 0, 330_00, 1100_00, 770_00, false);
        assertEquals(Money.of("EUR", 300_00), ReserveOverview.money(revised, opening, opening.balance()));
        assertEquals(Money.of("USD", 330_00), ReserveOverview.money(revised, later, later.balance()));
    }

    @Test
    public void overviewSeparatesImportedAndComputedRowsAndPreservesDates()
    {
        var next = DATE.plusDays(2);
        cash.addTransaction(new AccountTransaction(next.atStartOfDay(), "EUR", 200_00, null, Type.DEPOSIT));
        var result = ReserveProjection.calculate(client, ReserveLedger.read(client), rates, next);
        assertEquals(2, result.rows().size());
        var first = result.rows().getFirst();
        assertEquals(List.of(first), ReserveOverview.imported(plan));
        assertEquals(Messages.DerivativeReserveImported, ReserveOverview.origin(first));
        assertEquals(Type.RESERVE_BUILD.toString(), ReserveOverview.direction(first));
        var last = result.rows().getLast();
        assertEquals(next, last.date());
        assertEquals(DATE.minusDays(1), last.asOf());
        assertEquals(Messages.DerivativeReserveAuto, ReserveOverview.origin(last));
        assertEquals(Type.RESERVE_RELEASE.toString(), ReserveOverview.direction(last));
        assertEquals(100_00, last.balance());
        assertEquals(-200_00, last.change());
        assertEquals(Messages.DerivativeReserveUnchanged, ReserveOverview.direction(
                        new Row(next, next, "", 0, last.balance(), last.nominal(), last.cash(), false)));
    }

    @Test
    public void planningComparisonIncludesAllAccountsAtTheSelectedDateAndDoesNotBook()
    {
        var other = new Account("Other");
        client.addAccount(other);
        other.addTransaction(new AccountTransaction(DATE.atStartOfDay(), "EUR", 500_00, null, Type.DEPOSIT));
        other.addTransaction(new AccountTransaction(DATE.plusDays(1).atStartOfDay(), "EUR", 150_00, null, Type.REMOVAL));
        var amounts = ReserveOverview.assets(client, rates, DATE, Money.of("EUR", 300_00));
        assertEquals(Money.of("EUR", 1200_00), amounts.before());
        assertEquals(Money.of("EUR", 900_00), amounts.after());
        assertEquals(2, client.getAccounts().size());
        assertEquals(3, client.getAllTransactions().size());
    }

    @Test
    public void missingConversionMustNeverShowParity()
    {
        var missing = new ExchangeRateProviderFactory(client)
        {
            @Override
            public boolean hasTimeSeries(String source, String target)
            {
                return false;
            }
        };
        assertThrows(IllegalArgumentException.class,
                        () -> ReserveOverview.assets(client, missing, DATE, Money.of("USD", 300_00)));
    }

    @Test
    public void discreetModeAlsoMasksAmountsInFreeText()
    {
        var opening = ReserveOverview.imported(plan).getFirst();
        boolean previous = DiscreetMode.isActive();
        try
        {
            DiscreetMode.setActive(false);
            assertEquals("Original note 300", ReserveOverview.note(opening));
            DiscreetMode.setActive(true);
            assertEquals(DiscreetMode.HIDDEN_AMOUNT, ReserveOverview.note(opening));
        }
        finally
        {
            DiscreetMode.setActive(previous);
        }
    }
}
