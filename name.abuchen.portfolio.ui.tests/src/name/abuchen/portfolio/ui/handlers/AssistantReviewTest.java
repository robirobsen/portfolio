package name.abuchen.portfolio.ui.handlers;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import name.abuchen.portfolio.datatransfer.scalable.ScalableData.Movement;
import name.abuchen.portfolio.datatransfer.scalable.ScalableData.Report;
import name.abuchen.portfolio.datatransfer.scalable.ScalableImport.Row;
import name.abuchen.portfolio.datatransfer.scalable.ScalableImport.Status;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Security;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.handlers.ScalableBalances.Holding;

@SuppressWarnings("nls")
public class AssistantReviewTest
{
    private static final String ISIN = "DE0007164600";
    private static final LocalDate DATE = LocalDate.of(2025, 1, 23);
    private final Account account = new Account("PRIVATE account");
    private final Security security = new Security("PRIVATE name", "EUR");

    private void trade(int offset, long amount, AccountTransaction.Type type)
    {
        security.setIsin(ISIN);
        var tx = new AccountTransaction(DATE.plusDays(offset).atStartOfDay(), "EUR", amount, security, type);
        tx.setNote("PRIVATE note");
        tx.setSource("PRIVATE path");
        account.addTransaction(tx);
    }

    @Test
    public void duplicateNamesAreDisambiguatedOnlyWithinTheirLocalSourceCategory()
    {
        var other = new Account(account.getName());
        var first = new Portfolio(account.getName());
        var second = new Portfolio(account.getName());
        var accountLabels = AssistantReviewDialog.sourceLabels(Messages.ColumnAccount, List.of(account, other));
        var portfolioLabels = AssistantReviewDialog.sourceLabels(Messages.ColumnPortfolio, List.of(first, second));
        assertEquals(2, accountLabels.stream().distinct().count());
        assertEquals(2, portfolioLabels.stream().distinct().count());
        var prefix = account.getUUID().substring(0, 8);
        assertTrue(accountLabels.getFirst().endsWith("(" + prefix + ")"));
        assertTrue(portfolioLabels.getFirst().endsWith("(" + first.getUUID().substring(0, 8) + ")"));
        assertEquals(List.of(Messages.ColumnPortfolio + " · " + first.getName()),
                        AssistantReviewDialog.sourceLabels(Messages.ColumnPortfolio, List.of(first)));
        trade(0, 100, AccountTransaction.Type.FEES);
        var text = AssistantReview.preview(AssistantReview.transactions(account, DATE, DATE), true, true);
        assertFalse(text.contains(prefix));
        assertFalse(text.contains(account.getName()));
    }

    @Test
    public void noOwnerInvalidRangeOrEmptySelectionCannotCreateAPrompt()
    {
        trade(0, 100, AccountTransaction.Type.DIVIDENDS);
        assertTrue(AssistantReview.transactions(null, DATE, DATE).isEmpty());
        assertTrue(AssistantReview.transactions(account, null, DATE).isEmpty());
        assertTrue(AssistantReview.transactions(account, DATE.plusDays(1), DATE).isEmpty());
        assertTrue(AssistantReview.preview(List.of(), true, true).isEmpty());
    }

    @Test
    public void explicitSelectionAndIndependentOptIns()
    {
        trade(-2, 1000, AccountTransaction.Type.DIVIDENDS);
        trade(-1, 5678, AccountTransaction.Type.INTEREST);
        trade(0, 1234, AccountTransaction.Type.OPTION_PREMIUM_CHARGE);
        trade(1, 1000, AccountTransaction.Type.DIVIDENDS);
        var entries = AssistantReview.transactions(account, DATE.minusDays(1), DATE);
        assertEquals(2, entries.size());
        var first = entries.getFirst();
        assertEquals(DATE, first.date());
        assertEquals(new BigDecimal("-12.34"), first.amount());
        assertEquals(new BigDecimal("56.78"), entries.getLast().amount());
        var selected = List.of(first);
        var masked = AssistantReview.preview(selected, false, false);
        assertTrue(masked.contains(Messages.AssistantReviewPrompt));
        assertTrue(masked.contains(AccountTransaction.Type.OPTION_PREMIUM_CHARGE.toString()));
        assertFalse(masked.contains("12.34"));
        assertFalse(masked.contains(ISIN));
        var identified = AssistantReview.preview(selected, false, true);
        assertTrue(identified.contains(ISIN));
        assertFalse(identified.contains("12.34"));
        var valued = AssistantReview.preview(selected, true, false);
        assertTrue(valued.contains("-12.34 EUR"));
        assertFalse(valued.contains(ISIN));
        var full = AssistantReview.preview(selected, true, true);
        assertFalse(full.contains("56.78"));
        assertFalse(full.contains("PRIVATE"));
        assertFalse(full.contains(account.getUUID()));
        assertFalse(full.contains(security.getUUID()));
        assertEquals(4, account.getTransactions().size());
    }

    @Test
    public void portfolioTransactionsAndDiscreetMode()
    {
        var portfolio = new Portfolio("PRIVATE portfolio");
        var tx = new PortfolioTransaction(DATE.atStartOfDay(), "EUR", 1234, security, Values.Share.factorize(7.5),
                        PortfolioTransaction.Type.BUY, 0, 0);
        portfolio.addTransaction(tx);
        var entries = AssistantReview.transactions(portfolio, DATE, DATE);
        assertEquals(1, entries.size());
        var full = AssistantReview.preview(entries, true, true);
        assertTrue(full.contains("-12.34 EUR"));
        assertTrue(full.contains("7.5"));
        assertFalse(full.contains("PRIVATE"));
        boolean before = DiscreetMode.isActive();
        try
        {
            DiscreetMode.setActive(true);
            var masked = AssistantReview.preview(entries, true, true);
            assertFalse(masked.contains("-12.34"));
            assertFalse(masked.contains("7.5"));
            assertEquals(DiscreetMode.HIDDEN_AMOUNT, entries.getFirst().amountText());
            assertEquals(DiscreetMode.HIDDEN_AMOUNT, entries.getFirst().shareText());
        }
        finally
        {
            DiscreetMode.setActive(before);
        }
    }

    private Row movement(Status status, String type, String currency, String isin)
    {
        var movement = new Movement("PRIVATE movement", DATE, type, currency, new BigDecimal("88.52"), isin,
                        null, null, null, null, "PRIVATE status", false);
        return new Row(movement, status, "PRIVATE source", "PRIVATE account", "PRIVATE security", "PRIVATE broker");
    }

    @Test
    public void onlyDifferencesAndUnmatchedMovements()
    {
        var report = new Report("PRIVATE broker", DATE, new BigDecimal("34.00"), Map.of(), List.of(), false);
        var holdings = List.of(new Holding(ISIN, "PRIVATE", BigDecimal.ONE, BigDecimal.TEN),
                        new Holding("US0378331005", "PRIVATE", BigDecimal.TEN, BigDecimal.TEN));
        var balances = new ScalableBalances(new BigDecimal("36.10"), holdings);
        var rows = List.of(movement(Status.DUPLICATE, "BUY", "EUR", ISIN), movement(Status.READY, "FEE", "EUR", ISIN));
        var entries = AssistantReview.scalable(report, balances, rows);
        assertEquals(3, entries.size());
        assertEquals(new BigDecimal("-2.10"), entries.get(0).amount());
        assertEquals(new BigDecimal("-9"), entries.get(1).shares());
        assertEquals(Messages.AssistantReviewDelta, entries.get(1).status());
        var text = AssistantReview.preview(entries, true, true);
        assertTrue(text.contains("-2.10 EUR"));
        assertTrue(text.contains("88.52 EUR"));
        assertFalse(text.contains("34.00"));
        assertFalse(text.contains("36.10"));
        assertFalse(text.contains("US0378331005"));
        assertFalse(text.contains("PRIVATE"));
    }

    @Test
    public void matchedReportAndDuplicatesYieldNoPrompt()
    {
        var report = new Report("PRIVATE broker", DATE, BigDecimal.ZERO, Map.of(), List.of(), false);
        var balances = new ScalableBalances(BigDecimal.ZERO, List.of());
        var rows = List.of(movement(Status.DUPLICATE, "BUY", "EUR", ISIN));
        assertTrue(AssistantReview.scalable(report, balances, rows).isEmpty());
    }

    @Test
    public void arbitraryBrokerLabelsOrMalformedIdentifiersNeverEnterText()
    {
        var report = new Report("PRIVATE broker", DATE, BigDecimal.ZERO, Map.of(), List.of(), false);
        var balances = new ScalableBalances(BigDecimal.ZERO, List.of());
        var rows = List.of(movement(Status.UNSUPPORTED, "PRIVATE\ncommand", "EUR\nPRIVATE", "DE\nPRIVATE"));
        var text = AssistantReview.preview(AssistantReview.scalable(report, balances, rows), true, true);
        assertFalse(text.contains("PRIVATE"));
        assertFalse(text.contains("command"));
        assertFalse(text.contains("88.52"));
        assertTrue(text.contains(Messages.ScalableUnsupported));
    }
}
