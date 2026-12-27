package name.abuchen.portfolio.datatransfer.ibflex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Movement;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Report;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Row;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Status;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.AccountTransferEntry;
import name.abuchen.portfolio.model.BuySellEntry;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.SaveFlag;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;

@SuppressWarnings("nls")
public class IBActivityImportTest
{
    private static final LocalDate DATE = LocalDate.of(2024, 4, 19);
    private static final String ISIN = "US0378331005";
    private static final String BROKER = "TEST-ACCOUNT";
    private static final String CONTRACT = "TEST 20SEP24 90 P";

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Client client = new Client();
    private final Account usd = new Account("USD");
    private final Account eur = new Account("EUR");
    private final Portfolio portfolio = new Portfolio("Portfolio");
    private final Security security = new Security("Stock", "USD");
    private final Map<String, Account> accounts = Map.of("USD", usd, "EUR", eur);

    @Before
    public void setup()
    {
        usd.setCurrencyCode("USD");
        eur.setCurrencyCode("EUR");
        client.addAccount(usd);
        client.addAccount(eur);
        portfolio.setReferenceAccount(usd);
        client.addPortfolio(portfolio);
        security.setIsin(ISIN);
        client.addSecurity(security);
    }

    private static Movement cash(String id, Type type, long money)
    {
        return new Movement(id, DATE.atTime(12, 45), type, "USD", money, 0, null, CONTRACT, 0, 0, CONTRACT, null, 0,
                        false);
    }

    @Test
    public void flatCommissionOfDifferentKnownContractDoesNotBlockANewTrade()
    {
        var old = new AccountTransaction(DATE.minusDays(1).atStartOfDay(), "USD", 100, null, Type.FEES);
        old.setNote("OTHER 20SEP24 90 P");
        usd.addTransaction(old);
        var input = report(cash("trade:55", Type.OPTION_PREMIUM, 9_700), cash("trade:55:fee", Type.FEES, 100));
        assertEquals(List.of(Status.READY, Status.READY), statuses(input));
        old.setNote(CONTRACT);
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
        old.setNote(null);
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
    }

    private static Movement buy()
    {
        return new Movement("trade:9", DATE.atTime(14, 23), Type.BUY, "USD", 20_050, 2 * Values.Share.factor(), ISIN,
                        "TEST", 40, 10, "TEST", null, 0, false);
    }

    private static Movement exchange()
    {
        return new Movement("trade:3", DATE.atTime(13, 30), Type.TRANSFER_OUT, "EUR", 10_000, 0, null, "EUR.USD", 0,
                        0, "EUR.USD", "USD", 10_734, false);
    }

    private static Report report(Movement... movements)
    {
        return new Report(BROKER, DATE.minusDays(10), DATE, List.of(movements), Map.of(), Map.of(), true);
    }

    private List<Row> preview(Report input)
    {
        return IBActivityImport.preview(client, portfolio, accounts, input);
    }

    private int apply(Report input, List<Row> expected)
    {
        return IBActivityImport.apply(client, portfolio, accounts, input, expected);
    }

    private List<Status> statuses(Report input)
    {
        return preview(input).stream().map(Row::status).toList();
    }

    @Test
    public void optionsEnterCashOnceAtGrossPremiumWithSeparateCommission()
    {
        var input = report(cash("trade:1", Type.OPTION_PREMIUM, 31_00), cash("trade:1:fee", Type.FEES, 70),
                        cash("trade:2", Type.OPTION_PREMIUM_CHARGE, 13_00), cash("trade:2:fee", Type.FEES, 65));
        var approved = preview(input);
        assertTrue(approved.stream().allMatch(row -> row.status() == Status.READY));
        assertTrue(usd.getTransactions().isEmpty());
        assertEquals(4, apply(input, approved));
        assertEquals(16_65, usd.getCurrentAmount(DATE.plusDays(1).atStartOfDay()));
        assertEquals(List.of(Type.OPTION_PREMIUM, Type.FEES, Type.OPTION_PREMIUM_CHARGE, Type.FEES),
                        usd.getTransactions().stream().map(AccountTransaction::getType).toList());
        assertTrue(usd.getTransactions().stream().allMatch(t -> t.getSecurity() == null && t.getShares() == 0));
        assertEquals(4, usd.getTransactions().stream().map(AccountTransaction::getSource).distinct().count());
        assertFalse(usd.getTransactions().stream().anyMatch(t -> t.getSource().contains(BROKER)));
        assertTrue(portfolio.getTransactions().isEmpty());
        assertTrue(statuses(input).stream().allMatch(s -> s == Status.DUPLICATE));
        assertThrows(IllegalArgumentException.class, () -> apply(input, approved));
        assertEquals(0, apply(input, preview(input)));
        assertEquals(4, usd.getTransactions().size());
    }

    @Test
    public void multipleLegacyPartsMatchDifferentlyGroupedFills()
    {
        var input = report(cash("trade:1", Type.OPTION_PREMIUM_CHARGE, 2_000),
                        cash("trade:2", Type.OPTION_PREMIUM_CHARGE, 1_000),
                        cash("trade:3", Type.OPTION_PREMIUM_CHARGE, 2_000));
        for (long amount : List.of(1_000L, 4_000L))
            usd.addTransaction(new AccountTransaction(DATE.atStartOfDay(), "USD", amount, null, Type.OPTION_PREMIUM_CHARGE));
        assertTrue(statuses(input).stream().allMatch(s -> s == Status.DUPLICATE));
        usd.getTransactions().getLast().setAmount(4_001);
        assertTrue(statuses(input).stream().allMatch(s -> s == Status.REVIEW));
    }

    @Test
    public void equalDailyCashCannotOverrideAnExplicitDifferentContractOrBrokerId()
    {
        var input = report(cash("trade:55", Type.OPTION_PREMIUM, 1_000));
        var existing = new AccountTransaction(DATE.atStartOfDay(), "USD", 1_000, null, Type.OPTION_PREMIUM);
        usd.addTransaction(existing);
        existing.setNote("TEST 20SEP24 90 C");
        assertEquals(List.of(Status.REVIEW), statuses(input));
        existing.setNote("Trade-ID: 52 | Transaction-ID: 56");
        assertEquals(List.of(Status.REVIEW), statuses(input));
        existing.setNote("Trade-ID: 52 | Transaction-ID: 55 | TEST 20SEP24 90,00 P");
        assertEquals(List.of(Status.DUPLICATE), statuses(input));
    }

    @Test
    public void uncertainDatesOldInterestAndChargesNeverProduceANewPremium()
    {
        var input = report(cash("trade:1", Type.OPTION_PREMIUM_CHARGE, 2_000), cash("trade:1:fee", Type.FEES, 60));
        for (var type : List.of(Type.INTEREST_CHARGE, Type.FEES, Type.OPTION_PREMIUM_CHARGE))
        {
            var old = new AccountTransaction(DATE.minusDays(3).atStartOfDay(), "USD", 2_000, null, type);
            usd.addTransaction(old);
            assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
            usd.shallowDeleteTransaction(old, client);
        }
        var deposit = new AccountTransaction(DATE.minusDays(20).atStartOfDay(), "USD", 10, null, Type.DEPOSIT);
        deposit.setNote("Trade-ID: 7 | Transaction-ID: 1");
        usd.addTransaction(deposit);
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
    }

    @Test
    public void existingTradeWithIncludedCommissionBlocksAnAdditionalCashPosting()
    {
        var pair = new BuySellEntry(portfolio, usd);
        pair.setType(PortfolioTransaction.Type.SELL);
        pair.setDate(DATE.atStartOfDay());
        pair.setShares(100L * Values.Share.factor());
        pair.setSecurity(security);
        pair.setAmount(2_900);
        pair.setCurrencyCode("USD");
        pair.getPortfolioTransaction().addUnit(new Unit(Unit.Type.FEE, Money.of("USD", 100)));
        pair.insert();
        var input = report(cash("trade:1", Type.OPTION_PREMIUM, 3_000), cash("trade:1:fee", Type.FEES, 100));
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
        assertEquals(0, apply(input, preview(input)));
    }

    @Test
    public void stockTradeAndExchangePopulateBothLegsAndRollbackLeavesOlderRecordsAlone()
    {
        var old = new AccountTransaction(DATE.minusMonths(1).atStartOfDay(), "USD", 1_000, null, Type.DEPOSIT);
        usd.addTransaction(old);
        var input = report(exchange(), buy());
        var approved = preview(input);
        assertEquals(2, apply(input, approved));
        assertEquals(2, eur.getTransactions().size() + portfolio.getTransactions().size());
        var fx = (AccountTransferEntry) eur.getTransactions().getFirst().getCrossEntry();
        assertSame(usd, fx.getTargetAccount());
        assertEquals(10_734, fx.getTargetTransaction().getAmount());
        assertEquals(10_734, fx.getSourceTransaction().getUnit(Unit.Type.GROSS_VALUE).orElseThrow().getForex().getAmount());
        var purchase = portfolio.getTransactions().getFirst();
        assertEquals(2 * Values.Share.factor(), purchase.getShares());
        assertEquals(20_000, purchase.getGrossValue().getAmount());
        assertEquals(40, purchase.getUnitSum(Unit.Type.FEE).getAmount());
        assertEquals(10, purchase.getUnitSum(Unit.Type.TAX).getAmount());
        assertEquals(List.of(Status.DUPLICATE, Status.DUPLICATE), statuses(input));
        IBActivityImport.rollback(client, portfolio, accounts, input, approved);
        IBActivityImport.rollback(client, portfolio, accounts, input, approved);
        assertTrue(portfolio.getTransactions().isEmpty());
        assertTrue(eur.getTransactions().isEmpty());
        assertEquals(List.of(old), usd.getTransactions());
    }

    @Test
    public void editsToEitherSideOfALinkedBookingRequireReview()
    {
        var input = report(exchange(), buy());
        apply(input, preview(input));
        usd.getTransactions().getFirst().setAmount(1);
        portfolio.getTransactions().getFirst().setShares(10);
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
        usd.getTransactions().clear();
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
    }

    @Test
    public void repeatsAndCorrectionsCannotSilentlyChangeAnEarlierRecord()
    {
        var m = cash("cash:1", Type.INTEREST, 450);
        var input = report(m);
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(report(m, m)));
        apply(input, preview(input));
        var changed = report(cash("cash:1", Type.INTEREST, 451));
        assertEquals(List.of(Status.REVIEW), statuses(changed));
        var identicalAccount = new Account("Other");
        identicalAccount.setCurrencyCode("USD");
        client.addAccount(identicalAccount);
        assertEquals(Status.REVIEW, IBActivityImport.preview(client, portfolio, Map.of("USD", identicalAccount), input)
                        .getFirst().status());
    }

    @Test
    public void aDifferentReportOrAccountOrStaleSelectionCannotBeApplied()
    {
        var input = report(buy());
        var approved = preview(input);
        var other = new Account("Other");
        other.setCurrencyCode("USD");
        client.addAccount(other);
        assertThrows(IllegalArgumentException.class,
                        () -> IBActivityImport.apply(client, portfolio, Map.of("USD", other), input, approved));
        assertThrows(IllegalArgumentException.class, () -> apply(report(exchange()), approved));
        assertThrows(IllegalArgumentException.class, () -> apply(input, List.copyOf(approved)));
        security.setRetired(true);
        assertThrows(IllegalArgumentException.class, () -> apply(input, approved));
        assertTrue(usd.getTransactions().isEmpty());
        assertTrue(portfolio.getTransactions().isEmpty());
    }

    @Test
    public void missingSecurityAndUnboundCurrencyAreNotCreated()
    {
        var input = report(buy(), exchange());
        security.setIsin(null);
        var rows = IBActivityImport.preview(client, portfolio, Map.of("USD", usd), input);
        assertTrue(rows.stream().allMatch(row -> row.status() == Status.REVIEW));
        assertEquals(1, client.getSecurities().size());
        var unknown = new Movement("review:1", DATE.atStartOfDay(), null, "", 0, 0, null, null, 0, 0, "Review", null, 0,
                        true);
        assertEquals(List.of(Status.REVIEW), statuses(report(unknown)));
    }

    @Test
    public void oldInterestWithDelayedDateAndShiftedFxLegsNeedReview()
    {
        usd.addTransaction(new AccountTransaction(DATE.plusDays(21).atStartOfDay(), "USD", 113, null, Type.INTEREST_CHARGE));
        var transfer = new AccountTransferEntry(eur, usd);
        transfer.setDate(DATE.minusDays(19).atStartOfDay());
        transfer.getSourceTransaction().setCurrencyCode("EUR");
        transfer.getTargetTransaction().setCurrencyCode("USD");
        transfer.getSourceTransaction().setAmount(10_014);
        transfer.getTargetTransaction().setAmount(10_832);
        transfer.insert();
        var input = report(exchange(), cash("cash:1", Type.INTEREST_CHARGE, 113));
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(input));
    }

    @Test
    public void offsettingCashCorrectionsDoNotBecomeNewEntriesOnBothSides()
    {
        var input = report(cash("cash:1", Type.DEPOSIT, 100), cash("cash:2", Type.REMOVAL, 100),
                        cash("cash:3", Type.FEES, 18), cash("cash:4", Type.FEES_REFUND, 18));
        assertTrue(statuses(input).stream().allMatch(s -> s == Status.REVIEW));
        assertEquals(0, apply(input, preview(input)));
        assertTrue(usd.getTransactions().isEmpty());
    }

    @Test
    public void noUncoveredEquitySaleOrSaleWithoutItsRequiredPurchase()
    {
        var sale = new Movement("trade:10", DATE.atTime(14, 33), Type.SELL, "USD", 22_000,
                        2 * Values.Share.factor(), ISIN, "TEST", 10, 0, "TEST", null, 0, false);
        assertEquals(List.of(Status.REVIEW), statuses(report(sale)));
        assertEquals(List.of(Status.READY, Status.READY), statuses(report(buy(), sale)));
        assertEquals(List.of(Status.REVIEW, Status.REVIEW, Status.REVIEW), statuses(report(buy(), buy(), sale)));
    }

    @Test
    public void legacyForeignPurchaseRequiresAUniqueCounterpartAndValidGrossUnit()
    {
        security.setCurrencyCode("EUR");
        var input = report(buy());
        assertEquals(List.of(Status.REVIEW), statuses(input));
        var pair = new BuySellEntry(portfolio, usd);
        pair.setType(PortfolioTransaction.Type.BUY);
        pair.setDate(DATE.atStartOfDay());
        pair.setSecurity(security);
        pair.setCurrencyCode("USD");
        pair.setAmount(buy().amount());
        pair.setShares(buy().shares());
        var trade = pair.getPortfolioTransaction();
        trade.addUnit(new Unit(Unit.Type.FEE, Money.of("USD", 40)));
        trade.addUnit(new Unit(Unit.Type.TAX, Money.of("USD", 10)));
        pair.insert();
        assertEquals(List.of(Status.REVIEW), statuses(input));
        trade.addUnit(new Unit(Unit.Type.GROSS_VALUE, Money.of("USD", 20_000), Money.of("EUR", 16_000),
                        new BigDecimal("1.25")));
        assertEquals(List.of(Status.DUPLICATE), statuses(input));
        assertEquals(0, apply(input, preview(input)));
        trade.setNote("Transaction-ID: 999");
        assertEquals(List.of(Status.REVIEW), statuses(input));
        trade.setNote(null);
        trade.addUnit(new Unit(Unit.Type.TAX, Money.of("USD", 1)));
        assertEquals(List.of(Status.REVIEW), statuses(input));
        portfolio.shallowDeleteTransaction(trade, client);
        assertEquals(List.of(Status.REVIEW), statuses(input));
    }

    @Test
    public void legacyTransferInOnlyCountsWithAUniqueAndIntactExternalCashLeg()
    {
        var external = new Account("External");
        external.setCurrencyCode("USD");
        client.addAccount(external);
        var transfer = new AccountTransferEntry(external, usd);
        transfer.setDate(DATE.atStartOfDay());
        transfer.setAmount(52_00);
        transfer.setCurrencyCode("USD");
        transfer.insert();
        var input = report(cash("cash:4", Type.DEPOSIT, 52_00));
        assertEquals(List.of(Status.DUPLICATE), statuses(input));
        assertEquals(0, apply(input, preview(input)));
        var repeated = report(cash("cash:4", Type.DEPOSIT, 52_00), cash("cash:5", Type.DEPOSIT, 52_00));
        assertEquals(List.of(Status.REVIEW, Status.REVIEW), statuses(repeated));
        var extra = new AccountTransferEntry(external, usd);
        extra.setDate(DATE.atStartOfDay());
        extra.setAmount(52_00);
        extra.setCurrencyCode("USD");
        extra.insert();
        assertEquals(List.of(Status.REVIEW), statuses(input));
        usd.shallowDeleteTransaction(extra.getTargetTransaction(), client);
        transfer.getSourceTransaction().setAmount(52_01);
        assertEquals(List.of(Status.REVIEW), statuses(input));
        transfer.setAmount(52_00);
        external.shallowDeleteTransaction(transfer.getSourceTransaction(), client);
        assertEquals(List.of(Status.REVIEW), statuses(input));
    }

    @Test
    public void errorsDuringSecondLegUndoEarlierPostings()
    {
        var failing = new Portfolio("Fail during insert")
        {
            @Override
            public void addTransaction(PortfolioTransaction transaction)
            {
                throw new IllegalStateException();
            }
        };
        failing.setReferenceAccount(usd);
        client.addPortfolio(failing);
        var input = report(exchange(), cash("cash:1", Type.INTEREST, 450), buy());
        var rows = IBActivityImport.preview(client, failing, accounts, input);
        assertThrows(IllegalStateException.class, () -> IBActivityImport.apply(client, failing, accounts, input, rows));
        assertTrue(usd.getTransactions().isEmpty());
        assertTrue(eur.getTransactions().isEmpty());
        assertTrue(failing.getTransactions().isEmpty());
    }

    @Test
    public void rerunsAfterXmlAndBinaryReloadRemainIdempotent() throws IOException
    {
        var input = report(exchange(), buy(), cash("trade:1", Type.OPTION_PREMIUM, 1_200),
                        cash("trade:1:fee", Type.FEES, 40), cash("cash:4", Type.INTEREST_CHARGE, 15));
        apply(input, preview(input));
        for (var flags : List.of(EnumSet.of(SaveFlag.XML), EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED)))
        {
            var file = folder.newFile(flags.contains(SaveFlag.XML) ? "import.xml" : "import.portfolio");
            ClientFactory.saveAs(client, file, null, flags);
            var copy = ClientFactory.load(file, null, new NullProgressMonitor());
            var target = copy.getPortfolios().getFirst();
            var mapping = Map.of("USD", copy.getAccounts().getFirst(), "EUR", copy.getAccounts().getLast());
            var rows = IBActivityImport.preview(copy, target, mapping, input);
            assertTrue(rows.toString(), rows.stream().allMatch(row -> row.status() == Status.DUPLICATE));
        }
    }
}
