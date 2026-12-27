package name.abuchen.portfolio.ui.handlers;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.StringJoiner;

import name.abuchen.portfolio.datatransfer.scalable.ScalableData.Report;
import name.abuchen.portfolio.datatransfer.scalable.ScalableImport.Row;
import name.abuchen.portfolio.datatransfer.scalable.ScalableImport.Status;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.PortfolioTransaction;
import name.abuchen.portfolio.model.Transaction;
import name.abuchen.portfolio.model.TransactionOwner;
import name.abuchen.portfolio.money.DiscreetMode;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.util.Isin;

final class AssistantReview
{
    private AssistantReview()
    {
    }

    // Only controlled labels, dates, validated codes and decimal values may enter the prompt.
    record Entry(LocalDate date, String type, String status, String isin, String currency, BigDecimal amount,
                    BigDecimal shares)
    {
        Entry
        {
            if (isin == null || !isin.matches(Isin.PATTERN) || !Isin.isValid(isin))
                isin = ""; //$NON-NLS-1$
            if (currency == null || !currency.matches("[A-Z]{3}")) //$NON-NLS-1$
                currency = ""; //$NON-NLS-1$
        }

        String amountText()
        {
            if (amount == null || currency.isEmpty())
                return ""; //$NON-NLS-1$
            return DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : amount.toPlainString() + " " + currency; //$NON-NLS-1$
        }

        String shareText()
        {
            if (shares == null)
                return ""; //$NON-NLS-1$
            return DiscreetMode.isActive() ? DiscreetMode.HIDDEN_AMOUNT : shares.stripTrailingZeros().toPlainString();
        }

        @SuppressWarnings("nls")
        String line(boolean includeValues, boolean includeIsin)
        {
            var line = new StringJoiner(" · ");
            if (date != null)
                line.add(date.toString());
            line.add(type);
            if (!status.isEmpty())
                line.add(status);
            if (includeIsin && !isin.isEmpty())
                line.add(isin);
            if (includeValues && !DiscreetMode.isActive())
            {
                if (!amountText().isEmpty())
                    line.add(amountText());
                if (shares != null)
                    line.add(Messages.ColumnShares + " " + shareText());
            }
            return line.toString();
        }
    }

    static List<Entry> transactions(TransactionOwner<?> owner, LocalDate since, LocalDate today)
    {
        if (owner == null || since == null || since.isAfter(today))
            return List.of();

        return owner.getTransactions().stream().filter(tx -> !tx.getDateTime().toLocalDate().isBefore(since)
                        && !tx.getDateTime().toLocalDate().isAfter(today))
                        .sorted(Comparator.comparing(Transaction::getDateTime).reversed()).map(AssistantReview::entry)
                        .toList();
    }

    private static Entry entry(Transaction tx)
    {
        var security = tx.getSecurity();
        var amount = BigDecimal.valueOf(tx.getAmount(), Values.Money.precision());
        String type;
        if (tx instanceof AccountTransaction cash)
        {
            type = cash.getType().toString();
            if (cash.getType().isDebit())
                amount = amount.negate();
        }
        else
        {
            var trade = (PortfolioTransaction) tx;
            type = trade.getType().toString();
            if (trade.getType() == PortfolioTransaction.Type.BUY)
                amount = amount.negate();
        }
        return new Entry(tx.getDateTime().toLocalDate(), type, Messages.LabelPortfolioPerformance,
                        security == null ? null : security.getIsin(), tx.getCurrencyCode(), amount,
                        tx.getShares() == 0 ? null : BigDecimal.valueOf(tx.getShares(), Values.Share.precision()));
    }

    @SuppressWarnings("nls")
    static List<Entry> scalable(Report data, ScalableBalances balances, List<Row> rows)
    {
        var entries = new ArrayList<Entry>();
        var cash = data.cash().subtract(balances.cash());
        if (cash.signum() != 0)
            entries.add(new Entry(null, Messages.ColumnBalance, Messages.AssistantReviewDelta, null, "EUR", cash, null));

        for (var holding : balances.holdings())
        {
            if (holding.difference().signum() != 0)
                entries.add(new Entry(null, Messages.ColumnSharesOwned, Messages.AssistantReviewDelta, holding.isin(),
                                null, null, holding.difference()));
        }
        for (var row : rows)
        {
            if (row.status() == Status.DUPLICATE)
                continue;
            var movement = row.movement();
            // The import preview falls back to the raw broker string for unknown types.
            String type = switch (movement.type())
            {
                case "BUY", "SELL", "DISTRIBUTION", "INTEREST", "FEE", "DEPOSIT", "WITHDRAWAL" ->
                    ScalablePreviewDialog.type(movement);
                default -> Messages.ScalableUnsupported;
            };
            entries.add(new Entry(movement.date(), type, Messages.AssistantReviewScalable + " · "
                            + ScalablePreviewDialog.status(row.status()), movement.isin(), movement.currency(),
                            movement.amount(), movement.quantity()));
        }
        return List.copyOf(entries);
    }

    static String preview(List<Entry> selected, boolean values, boolean isin)
    {
        if (selected.isEmpty())
            return ""; //$NON-NLS-1$
        var text = new StringJoiner(System.lineSeparator());
        text.add(Messages.AssistantReviewPrompt).add(""); //$NON-NLS-1$
        for (var entry : selected)
            text.add(entry.line(values, isin));
        return text.toString();
    }
}
