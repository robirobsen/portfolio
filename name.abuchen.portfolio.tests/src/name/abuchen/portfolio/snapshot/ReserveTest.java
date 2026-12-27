package name.abuchen.portfolio.snapshot;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import name.abuchen.portfolio.junit.AccountBuilder;
import name.abuchen.portfolio.junit.TestCurrencyConverter;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Classification;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.snapshot.ClientPerformanceSnapshot.CategoryType;
import name.abuchen.portfolio.snapshot.filter.ClientClassificationFilter;
import name.abuchen.portfolio.snapshot.filter.PortfolioClientFilter;
import name.abuchen.portfolio.snapshot.filter.WithoutTaxesFilter;
import name.abuchen.portfolio.util.Interval;

@SuppressWarnings("nls")
public class ReserveTest
{
    private final LocalDate first = LocalDate.of(2023, 1, 1);
    private final Interval period = Interval.of(first.minusDays(1), first.plusDays(1));
    private final TestCurrencyConverter converter = new TestCurrencyConverter();

    private Client createClient()
    {
        var client = new Client();
        var cash = new AccountBuilder().deposit_("2022-12-30", 1000_00).interest("2023-01-01", 8_00)
                        .interest_charge("2023-01-02", 3_00).fees____("2023-01-02", 2_00).addTo(client);
        cash.addTransaction(new AccountTransaction(first.atStartOfDay(), "EUR", 15_00, null, Type.OPTION_PREMIUM));
        var reserve = new AccountBuilder().addTo(client);
        reserve.addTransaction(new AccountTransaction(first.atStartOfDay(), "EUR", 70_00, null, Type.RESERVE_BUILD));
        reserve.addTransaction(new AccountTransaction(first.plusDays(1).atStartOfDay(), "EUR", 20_00, null,
                        Type.RESERVE_RELEASE));
        return client;
    }

    @Test
    public void testReservesAreInternalMovements()
    {
        var client = createClient();
        var snapshot = new ClientPerformanceSnapshot(client, converter, period);
        assertEquals(-50_00, client.getAccounts().getLast().getCurrentAmount(first.plusDays(2).atStartOfDay()));
        assertEquals(Money.of("EUR", 968_00), snapshot.getValue(CategoryType.FINAL_VALUE));
        assertEquals(Money.of("EUR", -32_00), snapshot.getAbsoluteDelta());
        assertEquals(Money.of("EUR", 0), snapshot.getValue(CategoryType.TRANSFERS));
        assertEquals(Money.of("EUR", 20_00), snapshot.getValue(CategoryType.EARNINGS));
        assertEquals(Money.of("EUR", 2_00), snapshot.getValue(CategoryType.FEES));
        assertEquals(Money.of("EUR", -50_00), snapshot.getValue(CategoryType.RESERVES));
        assertEquals(2, snapshot.getReserves().size());
        assertEquals(3, snapshot.getEarnings().size());

        var items = snapshot.getCategoryByType(CategoryType.RESERVES).getPositions();
        assertEquals(2, items.size());
        assertEquals(Money.of("EUR", -70_00), items.getFirst().getValue());
        assertEquals(Money.of("EUR", 20_00), items.getLast().getValue());
        var account = new GroupEarningsByAccount(snapshot).getItems().stream()
                        .filter(i -> i.getAccount() == client.getAccounts().getLast()).findFirst().orElseThrow();
        assertEquals(Money.of("EUR", -50_00), account.getReserves());
        assertTrue(account.getOptionPremiums().isZero());
        assertTrue(account.getInterest().isZero());
        assertTrue(account.getFees().isZero());
        assertTrue(account.getSum().isZero());
    }

    @Test
    public void testReclassificationPreservesReturnsAndRemovesInterest()
    {
        var client = createClient();
        var warnings = new ArrayList<Exception>();
        var index = PerformanceIndex.forClient(client, converter, period, warnings);
        var snapshot = new ClientPerformanceSnapshot(client, converter, period);
        assertArrayEquals(new long[] { 0, -70_00, 20_00 }, index.getReserve());
        assertArrayEquals(new long[] { 0, 70_00, 0 }, index.getReserveBuild());
        assertArrayEquals(new long[] { 0, 8_00, -3_00 }, index.getInterest());
        assertArrayEquals(new long[] { 0, 0, 3_00 }, index.getInterestCharge());
        assertArrayEquals(new long[] { 0, 23_00, -3_00 }, index.calculateEarnings());
        assertArrayEquals(new long[] { 0, 0, 2_00 }, index.getFees());
        assertArrayEquals(new long[3], index.getInboundTransferals());
        assertArrayEquals(new long[3], index.getOutboundTransferals());
        assertEquals(-0.032, index.getAccumulatedPercentage()[2], 0.000001);

        for (var tx : client.getAccounts().getLast().getTransactions())
            tx.setType(tx.getType().isDebit() ? Type.INTEREST_CHARGE : Type.INTEREST);

        var legacy = PerformanceIndex.forClient(client, converter, period, warnings);
        assertArrayEquals(index.getAccumulatedPercentage(), legacy.getAccumulatedPercentage(), 0.000001);
        assertArrayEquals(new long[3], legacy.getReserve());
        assertTrue(warnings.isEmpty());
        var previous = new ClientPerformanceSnapshot(client, converter, period);
        assertEquals(previous.getAbsoluteDelta(), snapshot.getAbsoluteDelta());
        assertEquals(previous.getPerformanceIRR(), snapshot.getPerformanceIRR(), 0.000001);
    }

    @Test
    public void testFiltersPreserveReserveDirectionAndWeights()
    {
        var client = createClient();
        var account = client.getAccounts().getLast();
        var cash = new Classification("cash", "Cash");
        for (var entry : client.getAccounts())
            cash.addAssignment(new Classification.Assignment(entry));
        var half = new PortfolioClientFilter(List.of(), client.getAccounts(),
                        Map.of(account, Classification.ONE_HUNDRED_PERCENT / 2));
        var partial = new ClientPerformanceSnapshot(half.filter(client), converter, period);
        assertEquals(Money.of("EUR", -25_00), partial.getValue(CategoryType.RESERVES));
        assertEquals(Money.of("EUR", 993_00), partial.getValue(CategoryType.FINAL_VALUE));
        for (var filtered : List.of(new WithoutTaxesFilter().filter(client), new ClientClassificationFilter(cash).filter(client)))
        {
            var snapshot = new ClientPerformanceSnapshot(filtered, converter, period);
            assertEquals(Money.of("EUR", -50_00), snapshot.getValue(CategoryType.RESERVES));
            assertEquals(Money.of("EUR", 968_00), snapshot.getValue(CategoryType.FINAL_VALUE));
        }
    }

    @Test
    public void testForeignCurrencyReserves()
    {
        var client = new Client();
        var account = new AccountBuilder("USD").deposit_("2014-12-31", 121_41).addTo(client);
        var day = LocalDate.of(2015, 1, 2);
        account.addTransaction(new AccountTransaction(day.atStartOfDay(), "USD", 240_86, null, Type.RESERVE_BUILD));
        account.addTransaction(new AccountTransaction(day.atTime(12, 0), "USD", 120_43, null, Type.RESERVE_RELEASE));
        var snapshot = new ClientPerformanceSnapshot(client, converter, day.minusDays(1), day);
        assertEquals(Money.of("EUR", -100_00), snapshot.getValue(CategoryType.RESERVES));
        assertEquals(Money.of("EUR", 81), snapshot.getValue(CategoryType.CURRENCY_GAINS));
        assertEquals(Money.of("EUR", 81), snapshot.getValue(CategoryType.FINAL_VALUE));
        assertEquals(Money.of("USD", -120_43), new GroupEarningsByAccount(snapshot).getItems().getFirst().getReserves());
    }
}
