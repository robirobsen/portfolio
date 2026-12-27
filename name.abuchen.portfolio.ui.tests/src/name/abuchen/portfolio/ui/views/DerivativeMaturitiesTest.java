package name.abuchen.portfolio.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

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
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.ExchangeRateTimeSeries;
import name.abuchen.portfolio.money.FixedExchangeRateTimeSeries;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.views.DerivativeMaturities.Row;

@SuppressWarnings("nls")
public class DerivativeMaturitiesTest
{
    private static final LocalDate DATE = LocalDate.of(2024, 2, 1);

    private final Client client = new Client();
    private final Portfolio first = new Portfolio("One");
    private final Portfolio second = new Portfolio("Two");
    private final Account cash = new Account("Cash");
    private final Account other = new Account("Other");
    private final Map<String, String> names = Map.of(first.getUUID(), first.getName(), second.getUUID(), second.getName());
    private final ExchangeRateProviderFactory rates = new ExchangeRateProviderFactory(client)
    {
        @Override
        public boolean hasTimeSeries(String source, String target)
        {
            return "USD".equals(source) && "EUR".equals(target);
        }

        @Override
        public ExchangeRateTimeSeries getTimeSeries(String source, String target)
        {
            return new FixedExchangeRateTimeSeries(null, 1, new BigDecimal("0.5"), source, target);
        }
    };

    public DerivativeMaturitiesTest()
    {
        client.setBaseCurrency("EUR");
        client.addAccount(cash);
        client.addAccount(other);
        first.setReferenceAccount(cash);
        second.setReferenceAccount(other);
        client.addPortfolio(first);
        client.addPortfolio(second);
    }

    private Position put(int days, int strike)
    {
        return new Position(first.getUUID(), "EX", DATE.plusDays(days), "PUT", BigDecimal.valueOf(strike), "EUR", -1,
                        100, null);
    }

    private Position call(int days)
    {
        return new Position(first.getUUID(), "CALL", DATE.plusDays(days), "CALL", BigDecimal.TEN, "CAD", -2, 100, null);
    }

    private void configure(Portfolio portfolio, Account account, long amount)
    {
        if (amount != 0)
            account.addTransaction(new AccountTransaction(DATE.atStartOfDay(), "EUR", Math.abs(amount), null,
                            amount < 0 ? Type.REMOVAL : Type.DEPOSIT));
        ReserveLedger.configure(client, portfolio.getUUID(), List.of(account.getUUID()), "EUR", DATE);
    }

    private List<Row> rows(String selected, LocalDate today)
    {
        return DerivativeMaturities.rows(client, rates, names, selected, DerivativeLedger.read(client), today);
    }

    private static void amount(String expected, BigDecimal actual)
    {
        assertEquals(0, new BigDecimal(expected).compareTo(actual));
    }

    @Test
    public void chronologicalFundingIncludesEachContractButNeverCallNotional()
    {
        var multiple = new Position(first.getUUID(), "ABC", DATE.plusDays(2), "PUT", BigDecimal.valueOf(3), "EUR",
                        -2, 100, null);
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(put(3, 5), multiple, put(2, 4), call(2), call(4))));
        configure(first, cash, 650_00);
        var rows = rows(null, DATE);
        assertEquals(3, rows.size());
        var early = rows.getFirst();
        assertEquals(DATE.plusDays(2), early.expiry());
        assertEquals("ABC, CALL, EX", early.symbols());
        assertEquals(3, early.puts());
        assertEquals(2, early.calls());
        amount("1000", early.nominal());
        amount("350", early.extra());
        amount("500", rows.get(1).extra());
        amount("850", rows.get(1).cumulative());
        amount("0", rows.getLast().nominal());
        amount("0", rows.getLast().extra());
        amount("850", rows.getLast().cumulative());
        assertEquals(1, client.getAllTransactions().size());
    }

    @Test
    public void negativeCashIsChargedOnlyAtTheFirstPut()
    {
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(call(1), put(3, 2), put(4, 7))));
        configure(first, cash, -60_00);
        var rows = rows(first.getUUID(), DATE);
        amount("0", rows.getFirst().cumulative());
        amount("260", rows.get(1).extra());
        amount("700", rows.getLast().extra());
        amount("960", rows.getLast().cumulative());
    }

    @Test
    public void laterCashIsCountedOnlyThroughTheCalculationDate()
    {
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(put(5, 2), put(8, 3))));
        configure(first, cash, 320_00);
        cash.addTransaction(new AccountTransaction(DATE.plusDays(1).atStartOfDay(), "EUR", 200_00, null, Type.DEPOSIT));
        var early = rows(null, DATE);
        amount("0", early.getFirst().extra());
        amount("180", early.getLast().extra());
        var late = rows(null, DATE.plusDays(1));
        assertEquals(DATE, late.getFirst().asOf());
        assertEquals(DATE.plusDays(1), late.getFirst().calculated());
        amount("0", late.getLast().cumulative());
    }

    @Test
    public void equalExpiriesAcrossPortfoliosDoNotPoolBalances()
    {
        var next = new Position(second.getUUID(), "ABC", DATE.plusDays(2), "PUT", BigDecimal.TEN, "EUR", -1, 100, null);
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(put(2, 2), next)));
        configure(first, cash, 500_00);
        configure(second, other, 100_00);
        var all = rows(null, DATE);
        assertEquals(2, all.size());
        assertEquals("One", all.getFirst().portfolio());
        amount("0", all.getFirst().extra());
        amount("900", all.getLast().extra());
        assertEquals(List.of(all.getLast()), rows(second.getUUID(), DATE));
    }

    @Test
    public void scopedImportsRetainSeparateStatementDates()
    {
        var next = new Position(second.getUUID(), "EX", DATE.plusDays(5), "PUT", BigDecimal.TEN, "EUR", -1, 100, null);
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(put(2, 2), next)));
        configure(first, cash, 50_00);
        configure(second, other, 100_00);
        var newer = DATE.plusDays(1);
        DerivativeLedger.storePortfolio(client, first.getUUID(), new Snapshot(newer, List.of(put(2, 5))));
        var all = rows(null, newer);
        assertEquals(2, all.size());
        assertEquals(newer, all.getFirst().asOf());
        assertEquals(DATE, all.getLast().asOf());
        amount("450", all.getFirst().extra());
        amount("900", all.getLast().extra());
    }

    @Test
    public void cumulativeFxRoundingMatchesTotalReserve()
    {
        var a = new Position(first.getUUID(), "ABC", DATE.plusDays(2), "PUT", new BigDecimal("1.01"), "USD", -1, 1, null);
        var b = new Position(first.getUUID(), "ABC", DATE.plusDays(3), "PUT", new BigDecimal("1.01"), "USD", -1, 1, null);
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(a, b)));
        configure(first, cash, 0);
        var rows = rows(null, DATE);
        assertEquals("EUR", rows.getFirst().currency());
        amount("0.51", rows.getFirst().extra());
        amount("0.50", rows.getLast().extra());
        amount("1.01", rows.getLast().cumulative());
    }

    @Test
    public void missingFxAndUnconfiguredAccountsShowNativeAmountsOnly()
    {
        assertTrue(rows(null, DATE).isEmpty());
        var cad = new Position(first.getUUID(), "CAD", DATE.plusDays(3), "PUT", BigDecimal.TEN, "CAD", -1, 100, null);
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(cad, put(3, 4))));
        var raw = rows(null, DATE);
        assertEquals(2, raw.size());
        assertEquals(Messages.DerivativeMaturityNoPlan, raw.getFirst().status());
        assertNull(raw.getFirst().cumulative());
        configure(first, cash, 100_00);
        var missing = rows(null, DATE);
        assertEquals("CAD", missing.getFirst().currency());
        amount("1000", missing.getFirst().nominal());
        assertEquals(Messages.DerivativeReserveError, missing.getFirst().status());
        assertNull(missing.getLast().extra());
        assertNull(missing.getFirst().calculated());
    }

    @Test
    public void unresolvedExpiriesNeverShowAZeroRequirement()
    {
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(put(2, 4))));
        configure(first, cash, 0);
        var row = rows(null, DATE.plusDays(3)).getFirst();
        assertEquals(Messages.DerivativeMaturityExpired, row.status());
        assertNull(row.extra());
        assertNull(row.cumulative());
        amount("400", row.nominal());
    }

    @Test
    public void discreetModeMasksContractCountsAndRequirements()
    {
        var active = DiscreetMode.isActive();
        try
        {
            DiscreetMode.setActive(true);
            assertEquals(DiscreetMode.HIDDEN_AMOUNT, DerivativeMaturities.format(1L));
            assertEquals(DiscreetMode.HIDDEN_AMOUNT, DerivativeMaturities.format(BigDecimal.ONE));
        }
        finally
        {
            DiscreetMode.setActive(active);
        }
    }

    @Test
    public void unresolvedCallsWarnWithoutObscuringLaterPuts()
    {
        DerivativeLedger.store(client, new Snapshot(DATE, List.of(call(1), put(4, 5))));
        configure(first, cash, 125_00);
        var schedule = rows(null, DATE.plusDays(2));
        assertEquals(Messages.DerivativeMaturityExpired, schedule.getFirst().status());
        amount("0", schedule.getFirst().extra());
        amount("375", schedule.getLast().extra());
        assertEquals("", schedule.getLast().status());
    }
}
