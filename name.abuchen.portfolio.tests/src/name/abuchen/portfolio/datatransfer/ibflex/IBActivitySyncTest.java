package name.abuchen.portfolio.datatransfer.ibflex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;

import org.eclipse.core.runtime.NullProgressMonitor;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivityImport.Status;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.ClientFactory;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.model.SaveFlag;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Values;

@SuppressWarnings("nls")
public class IBActivitySyncTest
{
    private static final String XML = """
                    <FlexQueryResponse type="AF"><FlexStatements count="1">
                      <FlexStatement accountId="EXAMPLE" fromDate="20240301" toDate="20240302">
                        <Trades/>
                        <CashTransactions>%s</CashTransactions>
                        <CashReport><CashReportCurrency currency="USD" endingCash="%s"/></CashReport>
                        <OpenPositions>%s</OpenPositions>
                      </FlexStatement>
                    </FlexStatements></FlexQueryResponse>
                    """;
    private static final String DEPOSIT = """
                    <CashTransaction transactionID="101" type="Deposits/Withdrawals"
                       amount="30" currency="USD" reportDate="20240301"/>
                    """;
    private static final String INTEREST = """
                    <CashTransaction transactionID="102" type="Broker Interest Received"
                       amount="0.05" currency="USD" reportDate="20240302"/>
                    """;
    private static final String PUT = """
                    <OpenPosition assetCategory="OPT" levelOfDetail="SUMMARY" position="-1" currency="USD"
                      underlyingSymbol="EX" expiry="20240920" putCall="P" strike="10" multiplier="100"/>
                    """;
    private static final String OPENING = XML.formatted(DEPOSIT, "30", "").replace("20240302", "20240301");
    private static final String OVERLAP = XML.formatted(DEPOSIT + INTEREST, "30.05", "");
    private static final LocalDate DATE = LocalDate.of(2024, 3, 2);

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    private final Client client = new Client();
    private final Account usd = new Account("Checking");
    private final Portfolio target = new Portfolio("Portfolio");
    private final ExchangeRateProviderFactory factory = new ExchangeRateProviderFactory(client);

    @Before
    public void setup()
    {
        usd.setCurrencyCode("USD");
        client.addAccount(usd);
        target.setReferenceAccount(usd);
        client.addPortfolio(target);
    }

    private IBActivitySync preview(String text)
    {
        return IBActivitySync.prepare(client, target, text.getBytes(StandardCharsets.UTF_8));
    }

    private void assertBlocked(IBActivitySync batch)
    {
        assertFalse(batch.canApply());
        assertFalse(batch.canRunAutomatically());
        assertThrows(IllegalArgumentException.class, () -> batch.apply(false, factory));
        assertThrows(IllegalArgumentException.class, () -> batch.apply(true, factory));
    }

    @Test
    public void firstApprovalEnablesOnlyNewRowsInAnOverlappingReport()
    {
        var initial = preview(OPENING);
        assertFalse(initial.check().linked());
        assertTrue(initial.canApply());
        assertFalse(initial.canRunAutomatically());
        assertThrows(IllegalArgumentException.class, () -> initial.apply(true, factory));
        assertTrue(usd.getTransactions().isEmpty());
        assertNull(DerivativeLedger.read(client, target.getUUID()));
        assertEquals(1, initial.apply(false, factory));

        var next = preview(OVERLAP);
        assertTrue(next.check().linked());
        assertTrue(next.canRunAutomatically());
        assertEquals(1, next.count(Status.READY));
        assertEquals(1, next.count(Status.DUPLICATE));
        assertEquals(1, next.apply(true, factory));
        assertEquals(3005, usd.getCurrentAmount(DATE.plusDays(1).atStartOfDay()));
        assertEquals(DATE, DerivativeLedger.read(client, target.getUUID()).asOf());

        assertThrows(IllegalArgumentException.class, () -> next.apply(true, factory));
        var repeat = preview(OVERLAP);
        assertEquals(2, repeat.count(Status.DUPLICATE));
        assertBlocked(repeat);
        assertEquals(2, usd.getTransactions().size());
    }

    @Test
    public void confirmedBindingPersistsAcrossXmlAndBinaryReloads() throws IOException
    {
        preview(OPENING).apply(false, factory);
        for (var flags : List.of(EnumSet.of(SaveFlag.XML), EnumSet.of(SaveFlag.BINARY, SaveFlag.COMPRESSED)))
        {
            var file = folder.newFile(flags.contains(SaveFlag.XML) ? "sync.xml" : "sync.portfolio");
            ClientFactory.saveAs(client, file, null, flags);
            var copy = ClientFactory.load(file, null, new NullProgressMonitor());
            var portfolio = copy.getPortfolios().getFirst();
            var next = IBActivitySync.prepare(copy, portfolio, OVERLAP.getBytes(StandardCharsets.UTF_8));
            assertTrue(next.canRunAutomatically());
            assertEquals(1, next.count(Status.DUPLICATE));
            assertEquals(1, next.apply(true, new ExchangeRateProviderFactory(copy)));
            assertEquals(2, portfolio.getReferenceAccount().getTransactions().size());
        }
    }

    @Test
    public void bindingRejectsAnotherBrokerAccountEvenWithEqualBalances()
    {
        preview(OPENING).apply(false, factory);
        var other = preview(XML.formatted(INTEREST, "30.05", "").replace("EXAMPLE", "ANOTHER"));
        assertTrue(other.check().balanced());
        assertFalse(other.check().linked());
        assertBlocked(other);
        assertEquals(1, usd.getTransactions().size());
    }

    @Test
    public void changingTargetCashAccountInvalidatesBothPreviewAndBinding()
    {
        preview(OPENING).apply(false, factory);
        var ready = preview(OVERLAP);
        var replacement = new Account("Other");
        replacement.setCurrencyCode("USD");
        client.addAccount(replacement);
        target.setReferenceAccount(replacement);
        assertThrows(IllegalArgumentException.class, () -> ready.apply(true, factory));
        assertBlocked(preview(XML.formatted(INTEREST, "0.05", "")));
        assertTrue(replacement.getTransactions().isEmpty());
    }

    @Test
    public void dateGapOrOlderStatementCannotMoveTheCheckpoint()
    {
        preview(OPENING).apply(false, factory);
        var gap = XML.formatted("", "30", "").replace("20240301", "20240304").replace("20240302", "20240304");
        assertBlocked(preview(gap));
        preview(OVERLAP).apply(true, factory);
        assertBlocked(preview(OPENING));
        assertEquals(DATE, DerivativeLedger.read(client, target.getUUID()).asOf());
    }

    @Test
    public void missingSectionsCannotEstablishABinding()
    {
        String complete = XML.formatted("", "0", "");
        for (String section : List.of("<Trades/>", "<CashTransactions></CashTransactions>", "<OpenPositions></OpenPositions>",
                        "<CashReport><CashReportCurrency currency=\"USD\" endingCash=\"0\"/></CashReport>"))
            assertBlocked(preview(complete.replace(section, "")));
        assertNull(DerivativeLedger.read(client, target.getUUID()));
    }

    private static String withExtraCurrency(String report, String balance)
    {
        return report.replace("</CashReport>",
                        "<CashReportCurrency currency=\"CAD\" endingCash=\"" + balance + "\"/></CashReport>");
    }

    @Test
    public void idleCurrencyBelowCashPrecisionDoesNotRequireAnotherAccount()
    {
        var initial = preview(withExtraCurrency(OPENING, "0.0012"));
        assertTrue(initial.canApply());
        assertEquals(1, initial.apply(false, factory));
        var next = preview(withExtraCurrency(OVERLAP, "-0.0049"));
        assertTrue(next.canRunAutomatically());
        assertEquals(1, next.apply(true, factory));
        assertEquals(1, client.getAccounts().size());
        assertEquals(3005, usd.getCurrentAmount(DATE.plusDays(1).atStartOfDay()));
    }

    @Test
    public void extraCashRoundedToOneCentOrMissingMappedCurrencyBlocksBothModes()
    {
        for (String balance : List.of("0.005", "-0.005", "1.00"))
            assertBlocked(preview(withExtraCurrency(OPENING, balance)));
        var missing = preview(XML.formatted("", "0", "").replace("USD", "CAD"));
        assertTrue(missing.check().balanced());
        assertBlocked(missing);
    }

    @Test
    public void extraCurrencyWithCashActivityIsNotIdleEvenWhenTheBalanceIsZero()
    {
        var payment = INTEREST.replace("USD", "CAD");
        var report = preview(withExtraCurrency(XML.formatted(payment, "0", ""), "0"));
        assertEquals(1, report.count(Status.REVIEW));
        assertTrue(report.check().balanced());
        assertBlocked(report);
    }

    @Test
    public void counterCurrencyOfTransferRequiresAnAccountEvenWithZeroEndingCash()
    {
        var fx = """
                        <Trades><Trade transactionID="201" assetCategory="CASH" symbol="USD.CAD" tradeDate="20240302"
                          currency="CAD" buySell="SELL" levelOfDetail="EXECUTION" quantity="-1" tradeMoney="-1.25"
                          ibCommission="0" taxes="0"/></Trades>
                        """;
        var report = preview(withExtraCurrency(XML.formatted("", "0", "").replace("<Trades/>", fx), "0"));
        var transfer = report.report().movements().getFirst();
        assertEquals("USD", transfer.currency());
        assertEquals("CAD", transfer.otherCurrency());
        assertTrue(report.check().balanced());
        assertBlocked(report);
    }

    @Test
    public void matchingCashCannotHideMissingStock()
    {
        var shares = """
                        <OpenPosition assetCategory="STK" levelOfDetail="SUMMARY" position="2" isin="US0378331005"/>
                        """;
        var mismatch = preview(XML.formatted(DEPOSIT, "30", shares));
        assertEquals(0, mismatch.check().cash().get("USD").longValue());
        assertEquals(-2 * Values.Share.factor(), mismatch.check().shares().get("US0378331005").longValue());
        assertBlocked(mismatch);
        assertTrue(usd.getTransactions().isEmpty());
    }

    @Test
    public void cancellationRequiresReviewDespiteMatchingBalance()
    {
        preview(OPENING).apply(false, factory);
        var cancel = """
                        <Trades><Trade transactionID="202" origTradeID="201" transactionType="TradeCancel"
                          dateTime="20240302;092211" assetCategory="OPT" currency="USD" levelOfDetail="EXECUTION"/></Trades>
                        """;
        var batch = preview(OVERLAP.replace("<Trades/>", cancel));
        assertEquals(1, batch.count(Status.REVIEW));
        assertTrue(batch.check().balanced());
        assertFalse(batch.canRunAutomatically());
        assertThrows(IllegalArgumentException.class, () -> batch.apply(true, factory));
        assertEquals(1, usd.getTransactions().size());
    }

    @Test
    public void alteredCashOrPositionAfterPreviewPreventsApplyingTheBatch()
    {
        var initial = preview(OPENING);
        var adjustment = new AccountTransaction(DATE.minusDays(1).atStartOfDay(), "USD", 1, null, Type.DEPOSIT);
        usd.addTransaction(adjustment);
        assertThrows(IllegalArgumentException.class, () -> initial.apply(false, factory));
        assertEquals(List.of(adjustment), usd.getTransactions());
        usd.shallowDeleteTransaction(adjustment, client);
        var next = preview(OPENING);
        DerivativeLedger.storePortfolio(client, target.getUUID(), new DerivativeLedger.Snapshot(DATE, List.of()));
        assertThrows(IllegalArgumentException.class, () -> next.apply(false, factory));
        assertTrue(usd.getTransactions().isEmpty());
    }

    @Test
    public void changedMultiplierAndMissingPositionRequireConfirmation()
    {
        preview(XML.formatted(DEPOSIT, "30", PUT).replace("20240302", "20240301")).apply(false, factory);
        for (String positions : List.of("", PUT.replace("100", "50")))
        {
            var next = preview(XML.formatted(INTEREST, "30.05", positions));
            assertTrue(next.check().confirmPositions());
            assertFalse(next.canRunAutomatically());
            assertThrows(IllegalArgumentException.class, () -> next.apply(true, factory));
        }
        assertEquals(1, DerivativeLedger.read(client, target.getUUID()).positions().size());
        assertEquals(1, usd.getTransactions().size());
    }

    @Test
    public void recalculatesReserveWithoutPostingASecondCashTransaction()
    {
        preview(OPENING).apply(false, factory);
        ReserveLedger.configure(client, target.getUUID(), List.of(usd.getUUID()), "USD", DATE.minusDays(1));
        var next = preview(XML.formatted(INTEREST, "30.05", PUT));
        assertEquals(1, next.apply(true, factory));
        var plan = ReserveLedger.plans(client).getFirst();
        var result = ReserveProjection.calculate(client, plan, factory, DATE);
        assertFalse(result.stale());
        assertEquals(100000 - 3005, result.rows().getLast().balance());
        assertEquals(3005, usd.getCurrentAmount(DATE.plusDays(1).atStartOfDay()));
        assertEquals(2, usd.getTransactions().size());
    }

    @Test
    public void failedPostconditionRollsBackAllRowsAndLeavesLinkAndSnapshotUnset()
    {
        // Simulate a discrepancy detectable only after both proposed entries have been posted.
        var inconsistent = new Account("Inconsistent")
        {
            @Override
            public long getCurrentAmount(LocalDateTime date)
            {
                return super.getCurrentAmount(date) + (getTransactions().size() == 2 ? 1 : 0);
            }
        };
        inconsistent.setCurrencyCode("USD");
        client.addAccount(inconsistent);
        target.setReferenceAccount(inconsistent);
        var next = preview(OVERLAP);
        assertEquals(2, next.count(Status.READY));
        assertTrue(next.canApply());
        assertThrows(IllegalArgumentException.class, () -> next.apply(false, factory));
        assertTrue(inconsistent.getTransactions().isEmpty());
        assertNull(DerivativeLedger.read(client, target.getUUID()));
        assertFalse(preview(OVERLAP).check().linked());
    }
}
