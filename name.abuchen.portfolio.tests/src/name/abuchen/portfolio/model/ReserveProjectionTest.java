package name.abuchen.portfolio.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.Before;
import org.junit.Test;

import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;
import name.abuchen.portfolio.model.ReserveLedger.Entry;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection.Result;
import name.abuchen.portfolio.money.ExchangeRate;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.ExchangeRateTimeSeries;
import name.abuchen.portfolio.money.impl.ChainedExchangeRateTimeSeries;
import name.abuchen.portfolio.money.impl.ExchangeRateTimeSeriesImpl;

@SuppressWarnings("nls")
public class ReserveProjectionTest
{
    private static final LocalDate START = LocalDate.of(2022, 1, 7);

    private final Client client = new Client();
    private final Portfolio portfolio = new Portfolio("Primary");
    private final Portfolio other = new Portfolio("Secondary");
    private final Account usd = new AccountBuilder("USD").deposit_("2022-01-07", 250_00).addTo(client);
    private final Account eur = new AccountBuilder("EUR").addTo(client);
    private final ExchangeRateTimeSeriesImpl rates = new ExchangeRateTimeSeriesImpl(null, "EUR", "USD");
    private final ExchangeRateProviderFactory factory = new ExchangeRateProviderFactory(client)
    {
        @Override
        public boolean hasTimeSeries(String source, String target)
        {
            return "EUR".equals(source) && "USD".equals(target);
        }

        @Override
        public ExchangeRateTimeSeries getTimeSeries(String source, String target)
        {
            return rates;
        }
    };
    private final List<Snapshot> statements = new ArrayList<>();
    private final Entry seed = new Entry(UUID.randomUUID().toString(), START, START, "initial", 750_00, 750_00,
                    1000_00, 250_00);

    @Before
    public void setup()
    {
        portfolio.setReferenceAccount(usd);
        other.setReferenceAccount(eur);
        client.addPortfolio(portfolio);
        client.addPortfolio(other);
        statements.add(new Snapshot(START.minusDays(1), List.of(put())));
    }

    private Position put()
    {
        return new Position(portfolio.getUUID(), "EX", START.plusDays(10), "PUT", BigDecimal.TEN, "USD", -1, 100, null);
    }

    private Result calculate(int days)
    {
        var plan = new Plan(portfolio.getUUID(), List.of(usd.getUUID(), eur.getUUID()), "USD", List.of(seed), statements);
        return ReserveProjection.calculate(client, plan, factory, START.plusDays(days));
    }

    private static void post(Account account, int day, Type type, long amount)
    {
        account.addTransaction(new AccountTransaction(START.plusDays(day).atTime(23, 59, 59), account.getCurrencyCode(),
                        amount, null, type));
    }

    @Test
    public void testHistoricalAmountsAreFixedAndRecalculationDoesNotPostTransactions()
    {
        post(usd, -1, Type.FEES, 8_00);
        post(usd, 7, Type.DEPOSIT, 600_00);
        post(usd, 1, Type.OPTION_PREMIUM, 100_00);
        post(usd, 1, Type.FEES, 2_00);
        var before = List.copyOf(usd.getTransactions());
        var first = calculate(2);
        assertEquals(first, calculate(2));
        assertEquals(before, usd.getTransactions());
        assertEquals(2, first.rows().size());
        var history = first.rows().getFirst();
        assertTrue(history.imported());
        assertEquals("initial", history.note());
        assertEquals(750_00, history.balance());
        var row = first.rows().getLast();
        assertFalse(row.imported());
        assertEquals(START.plusDays(1), row.date());
        assertEquals(START.minusDays(1), row.asOf());
        assertEquals(340_00, row.cash());
        assertEquals(660_00, row.balance());
        assertEquals(-90_00, row.change());
        assertThrows(UnsupportedOperationException.class, () -> first.rows().clear());
    }

    @Test
    public void testNegativeCashThenConfirmedNoPutsReleasesFullBalance()
    {
        post(usd, 1, Type.REMOVAL, 350_00);
        var call = new Position(portfolio.getUUID(), "EX", START.plusDays(3), "CALL", BigDecimal.TEN, "USD", -3, 100,
                        null);
        var unrelated = new Position(other.getUUID(), "EX", START.plusDays(3), "PUT", BigDecimal.TEN, "USD", -5,
                        100, null);
        statements.add(new Snapshot(START.plusDays(2), List.of(call, unrelated)));
        var result = calculate(5);
        assertFalse(result.stale());
        assertEquals(3, result.rows().size());
        assertEquals(1100_00, result.rows().get(1).balance());
        assertEquals(350_00, result.rows().get(1).change());
        var last = result.rows().getLast();
        assertEquals(-100_00, last.cash());
        assertEquals(-1100_00, last.change());
        assertEquals(0, last.nominal());
        assertEquals(0, last.balance());
    }

    @Test
    public void testTransferCounterpartAndSurplus()
    {
        var outside = new AccountBuilder("USD").deposit_("2022-01-07", 5000_00).addTo(client);
        var transfer = new AccountTransferEntry(outside, usd);
        transfer.setDate(START.plusDays(1).atStartOfDay());
        transfer.setAmount(800_00);
        transfer.setCurrencyCode("USD");
        transfer.insert();
        var last = calculate(2).rows().getLast();
        assertEquals(1050_00, last.cash());
        assertEquals(0, last.balance());
        assertEquals(-750_00, last.change());
    }

    @Test
    public void testStatementAndCashOnSameDayUseDatedRatesOnlyOnce()
    {
        rates.addRate(new ExchangeRate(START.plusDays(1), new BigDecimal("1.2345")));
        rates.addRate(new ExchangeRate(START.plusDays(2), new BigDecimal("1.25")));
        post(eur, 1, Type.REMOVAL, 21_00);
        var contract = new Position(portfolio.getUUID(), "FX", START.plusDays(8), "PUT", BigDecimal.valueOf(8),
                        "EUR", -2, 50, null);
        statements.add(new Snapshot(START.plusDays(1), List.of(contract, put())));
        var result = calculate(3);
        assertEquals(2, result.rows().size());
        var last = result.rows().getLast();
        assertEquals(1987_60, last.nominal());
        assertEquals(224_08, last.cash());
        assertEquals(1763_52, last.balance());
        assertEquals(START.plusDays(1), last.asOf());
    }

    @Test
    public void testExpiryRequiresNewStatementBeforeRelease()
    {
        post(usd, 11, Type.DEPOSIT, 200_00);
        assertFalse(calculate(10).stale());
        assertTrue(calculate(11).stale());
        assertEquals(1, calculate(11).rows().size());
        statements.add(new Snapshot(START.plusDays(12), List.of()));
        var cleared = calculate(12);
        assertFalse(cleared.stale());
        assertEquals(2, cleared.rows().size());
        assertEquals(450_00, cleared.rows().getLast().cash());
        assertEquals(-750_00, cleared.rows().getLast().change());
    }

    @Test
    public void testSameValueStatementAdvancesAsOf()
    {
        statements.add(new Snapshot(START.plusDays(2), List.of(put())));
        assertEquals(1, calculate(1).rows().size());
        var last = calculate(2).rows().getLast();
        assertEquals(0, last.change());
        assertEquals(START.plusDays(2), last.asOf());
    }

    @Test
    public void testMissingFutureAndInvalidRatesDoNotConvertAtParity()
    {
        post(eur, 1, Type.DEPOSIT, 5_00);
        assertThrows(IllegalArgumentException.class, () -> calculate(2));
        rates.addRate(new ExchangeRate(START.plusDays(2), BigDecimal.ONE));
        assertThrows(IllegalArgumentException.class, () -> calculate(2));
        rates.addRate(new ExchangeRate(START.plusDays(1), BigDecimal.ZERO));
        assertThrows(IllegalArgumentException.class, () -> calculate(2));
        rates.addRate(new ExchangeRate(START.plusDays(1), BigDecimal.ONE));
        assertEquals(745_00, calculate(2).rows().getLast().balance());
    }

    @Test
    public void testUnavailableContractCurrencyIsNotValuedAtParity()
    {
        var contract = new Position(portfolio.getUUID(), "FX", START.plusDays(9), "PUT", BigDecimal.TEN, "CAD", -1,
                        100, null);
        statements.add(new Snapshot(START.plusDays(1), List.of(contract)));
        assertThrows(IllegalArgumentException.class, () -> calculate(2));
    }

    @Test
    public void testChainedRateMustNotHideFutureObservations()
    {
        var cross = new ExchangeRateTimeSeriesImpl(null, "USD", "GBP");
        var viaUsd = new ExchangeRateProviderFactory(client)
        {
            @Override
            public ExchangeRateTimeSeries getTimeSeries(String source, String target)
            {
                return new ChainedExchangeRateTimeSeries(rates, cross);
            }
        };
        rates.addRate(new ExchangeRate(START.plusDays(1), new BigDecimal("1.2")));
        cross.addRate(new ExchangeRate(START, new BigDecimal("0.8")));
        assertThrows(IllegalArgumentException.class, () -> ReserveProjection.rate(viaUsd, "EUR", "GBP", START));
        assertEquals(new BigDecimal("0.96"), ReserveProjection.rate(viaUsd, "EUR", "GBP", START.plusDays(1)));
    }

    @Test
    public void testEditedAndDeletedCashBookingsReplayWithoutDuplicateHistory()
    {
        post(usd, 1, Type.REMOVAL, 10_00);
        post(usd, 2, Type.DEPOSIT, 100_00);
        assertEquals(660_00, calculate(3).rows().getLast().balance());
        var withdrawal = usd.getTransactions().get(1);
        withdrawal.setAmount(15_00);
        assertEquals(665_00, calculate(3).rows().getLast().balance());
        usd.shallowDeleteTransaction(withdrawal, client);
        var revised = calculate(3);
        assertEquals(2, revised.rows().size());
        assertEquals(650_00, revised.rows().getLast().balance());
        assertEquals(-100_00, revised.rows().getLast().change());
    }

    @Test
    public void testMissingCashAccountIsNotTreatedAsZero()
    {
        client.removeAccount(eur);
        assertThrows(IllegalArgumentException.class, () -> calculate(1));
    }

    @Test
    public void testMissingPortfolioIsNotTreatedAsNoPuts()
    {
        client.removePortfolio(portfolio);
        assertThrows(IllegalArgumentException.class, () -> calculate(1));
    }

    @Test
    public void testLegacyReservePostingsMustNotFeedBackIntoCash()
    {
        post(usd, 1, Type.RESERVE_BUILD, 400_00);
        assertThrows(IllegalArgumentException.class, () -> calculate(1));
    }

    @Test
    public void testOversizedExerciseValueFailsClosed()
    {
        var contract = new Position(portfolio.getUUID(), "LARGE", START.plusDays(9), "PUT", new BigDecimal("1E+12"),
                        "USD", -1_000_000, 100, null);
        statements.add(new Snapshot(START.plusDays(1), List.of(contract)));
        assertThrows(IllegalArgumentException.class, () -> calculate(2));
    }
}
