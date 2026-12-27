package name.abuchen.portfolio.datatransfer.ibflex;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.util.Isin;

/** A single-account Activity Flex report, with absolute amounts in PP units. */
@SuppressWarnings("nls")
public final class IBActivity
{
    /** A null type or review flag precludes automatic booking. Stock trades include fees and taxes in the net amount. */
    public record Movement(String id, LocalDateTime time, Type type, String currency, long amount, long shares, String isin,
                    String symbol, long fees, long taxes, String note, String otherCurrency, long otherAmount, boolean review)
    {
    }

    /** Balances by currency, long equity positions by ISIN. */
    public record Report(String account, LocalDate from, LocalDate to, List<Movement> movements,
                    Map<String, Long> endingCash, Map<String, Long> holdings, boolean positionsComplete)
    {
        public Report
        {
            movements = List.copyOf(movements);
            endingCash = Map.copyOf(endingCash);
            holdings = Map.copyOf(holdings);
        }

        public boolean hasRequiredSections()
        {
            return positionsComplete && !endingCash.isEmpty() && movements.stream().noneMatch(
                            m -> "review:Trades".equals(m.id()) || "review:CashTransactions".equals(m.id()));
        }
    }

    private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HHmmss", Locale.ROOT)
                    .withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter EXPIRY = DateTimeFormatter.ofPattern("ddMMMyy", Locale.ENGLISH);
    private static final Set<String> STOCKS = Set.of("STK", "FUND", "ETF");
    private static final Set<String> EVENTS = Set.of("A", "Ep", "Ex");
    private static final Set<String> TRADE_CODES = Set.of("O", "C", "P", "L", "A", "Ex", "Ep", "IA", "IM", "FP");

    private final String account;
    private final LocalDate from;
    private final LocalDate to;
    private final List<Movement> movements = new ArrayList<>();
    private final Map<String, Long> balances = new HashMap<>();
    private final Map<String, Long> holdings = new HashMap<>();
    private final Set<String> conflicts = new HashSet<>();
    private boolean positionsComplete;

    private IBActivity(Element statement)
    {
        account = statement.getAttribute("accountId").strip();
        require(!account.isEmpty() && account.length() <= 100);
        from = date(statement.getAttribute("fromDate"));
        to = date(statement.getAttribute("toDate"));
        require(!from.isAfter(to));
    }

    /** Reject structurally unsafe reports. Unresolved individual transactions remain visible for review. */
    public static Report parse(byte[] input)
    {
        try
        {
            require(input != null && input.length > 0 && input.length <= 32 * 1024 * 1024);
            var root = IBFlexXml.root(input);
            require("FlexQueryResponse".equals(root.getTagName()));
            require(!root.hasAttribute("type") || "AF".equals(root.getAttribute("type")));
            var statements = only(root, "FlexStatements");
            require(!statements.hasAttribute("count") || "1".equals(statements.getAttribute("count")));
            var statement = only(statements, "FlexStatement");
            return new IBActivity(statement).read(statement);
        }
        catch (IOException | SAXException | ParserConfigurationException | RuntimeException e)
        {
            // Neither IBKR account numbers nor private attribute values belong in application logs.
            throw new IllegalArgumentException("Invalid IBKR activity statement");
        }
    }

    private static Element only(Element parent, String name)
    {
        var elements = children(parent);
        require(elements.size() == 1 && name.equals(elements.getFirst().getTagName()));
        return elements.getFirst();
    }

    private static List<Element> children(Element parent)
    {
        var result = new ArrayList<Element>();
        for (var node = parent.getFirstChild(); node != null; node = node.getNextSibling())
        {
            if (node instanceof Element child)
                result.add(child);
            else if (node.getNodeType() != org.w3c.dom.Node.COMMENT_NODE)
                require(node.getNodeValue() != null && node.getNodeValue().isBlank());
        }
        return result;
    }

    private Report read(Element statement)
    {
        var sections = new HashSet<String>();
        var reportSections = children(statement);
        var executions = new HashMap<String, List<Element>>();
        for (var section : reportSections)
            if ("Trades".equals(section.getTagName()))
                for (var trade : children(section))
                {
                    var id = trade.getAttribute("tradeID");
                    if (identifier(id))
                        executions.computeIfAbsent(id, key -> new ArrayList<>()).add(trade);
                }

        for (var section : reportSections)
        {
            String name = section.getTagName();
            require(sections.add(name));
            verifyAccount(section);
            var rows = children(section);
            if ("Trades".equals(name) || "CashTransactions".equals(name))
                indexConflicts(rows, "Trades".equals(name));
            if ("OpenPositions".equals(name))
                positionsComplete = true;
            for (var row : rows)
            {
                verifyAccount(row);
                require(children(row).isEmpty());
                switch (name)
                {
                    case "Trades" -> movement(row, true);
                    case "CashTransactions" -> movement(row, false);
                    case "CashReport" -> balance(row);
                    case "OpenPositions" -> position(row);
                    case "OptionEAE" -> event(row, executions);
                    case "CorporateActions", "Transfers", "TradeTransfers", "UnsettledTransfers", "UnbookedTrades",
                                    "StockGrantActivities", "SalesTaxes", "CFDCharges", "DebitCardActivities" ->
                        review(row);
                    default ->
                    {
                        // Supplementary reports (e.g. FX P&L) are not additional cash flows.
                        require(!Set.of("Trade", "CashTransaction", "OpenPosition", "CashReportCurrency",
                                        "CorporateAction", "Transfer").contains(row.getTagName()));
                    }
                }
            }
        }
        for (var required : List.of("Trades", "CashTransactions"))
            if (!sections.contains(required))
                movements.add(new Movement("review:" + required, to.atStartOfDay(), null, "", 0, 0, null, "", 0, 0,
                                required, null, 0, true));
        return new Report(account, from, to, movements, balances, holdings, positionsComplete);
    }

    private void verifyAccount(Element row)
    {
        require(!row.hasAttribute("accountId") || account.equals(row.getAttribute("accountId")));
    }

    private void indexConflicts(List<Element> rows, boolean trade)
    {
        var ids = new HashSet<String>();
        for (var row : rows)
        {
            String id = source(row, trade);
            if (!ids.add(id))
                conflicts.add(id);
            if (trade)
            {
                String original = row.getAttribute("origTransactionID");
                if (identifier(original))
                    conflicts.add("trade:" + original);
                original = row.getAttribute("origTradeID");
                if (identifier(original))
                    conflicts.add("trade:tid-" + original);
            }
        }
    }

    private static boolean identifier(String value)
    {
        return value.matches("[a-zA-Z0-9._-]{1,80}") && !value.matches("0+") && !"N/A".equals(value);
    }

    private static String source(Element row, boolean trade)
    {
        var id = row.getAttribute("transactionID");
        if (identifier(id))
            return (trade ? "trade:" : "cash:") + id;
        var tradeId = row.getAttribute("tradeID");
        return trade && identifier(tradeId) ? "trade:tid-" + tradeId : "";
    }

    private void movement(Element row, boolean trade)
    {
        require((trade ? "Trade" : "CashTransaction").equals(row.getTagName()));
        String id = source(row, trade);
        try
        {
            require(!id.isEmpty() && !conflicts.contains(id));
            require(!identifier(row.getAttribute("origTransactionID")) && !identifier(row.getAttribute("origTradeID")));
            var time = time(row, trade);
            String currency = currency(row.getAttribute("currency"));
            if (trade)
            {
                require(!conflicts.contains("trade:tid-" + row.getAttribute("tradeID")));
                movements.addAll(trade(row, id, time, currency));
            }
            else
                movements.add(cash(row, id, time, currency));
        }
        catch (ArithmeticException | IllegalArgumentException | DateTimeException invalid)
        {
            review(row);
        }
    }

    private void review(Element row)
    {
        LocalDateTime day;
        try
        {
            day = time(row, "Trade".equals(row.getTagName()));
        }
        catch (IllegalArgumentException | DateTimeException invalid)
        {
            day = to.atStartOfDay();
        }
        // Keep sub-cent charges and their original signs visible without turning them into a bookable amount.
        String raw = row.getAttribute("amount");
        if (raw.isBlank())
            raw = row.getAttribute("netCash");
        if (raw.length() > 40 || !raw.matches("-?[0-9]+(?:[.][0-9]+)?"))
            raw = "";
        var detail = String.join(" ", row.getTagName(), row.getAttribute("transactionType"), row.getAttribute("type"),
                        row.getAttribute("notes"), raw, row.getAttribute("description")).strip();
        movements.add(new Movement("review:" + movements.size(), day, null, row.getAttribute("currency"), 0, 0, null,
                        row.getAttribute("symbol"), 0, 0, detail, null, 0, true));
    }

    private void balance(Element row)
    {
        require("CashReportCurrency".equals(row.getTagName()));
        if ("BASE_SUMMARY".equals(row.getAttribute("currency")))
            return;
        require(!row.hasAttribute("fromDate") || from.equals(date(row.getAttribute("fromDate"))));
        require(!row.hasAttribute("toDate") || to.equals(date(row.getAttribute("toDate"))));
        require(!row.hasAttribute("levelOfDetail") || "Currency".equalsIgnoreCase(row.getAttribute("levelOfDetail")));
        String ccy = currency(row.getAttribute("currency"));
        require(balances.putIfAbsent(ccy, money(decimal(row, "endingCash"))) == null);
    }

    private void position(Element row)
    {
        require("OpenPosition".equals(row.getTagName()));
        require(!row.hasAttribute("reportDate") || to.equals(date(row.getAttribute("reportDate"))));
        if ("OPT".equals(row.getAttribute("assetCategory")))
            return;
        try
        {
            require(STOCKS.contains(row.getAttribute("assetCategory")));
            require("SUMMARY".equalsIgnoreCase(row.getAttribute("levelOfDetail")));
            long shares = shares(decimal(row, "position"));
            require(shares > 0 && !"Short".equalsIgnoreCase(row.getAttribute("side")));
            require(holdings.putIfAbsent(isin(row), shares) == null);
        }
        catch (ArithmeticException | IllegalArgumentException invalid)
        {
            positionsComplete = false;
        }
    }

    private void event(Element row, Map<String, List<Element>> executions)
    {
        // Settlement and assignment trades are already in Trades. Never book the option a second time.
        switch (row.getAttribute("transactionType"))
        {
            case "Expiration", "Assignment", "Exercise" ->
            {
                if (!row.getAttribute("proceeds").isBlank() && decimal(row, "proceeds").signum() != 0
                                && !STOCKS.contains(row.getAttribute("assetCategory")))
                    review(row);
            }
            case "Buy", "Sell" ->
            {
                if (!matchesDelivery(row, executions.get(row.getAttribute("tradeID"))))
                    review(row);
            }
            default -> review(row);
        }
    }

    // OptionEAE can repeat the stock leg of an assignment or exercise, even before Trades in the XML.
    private static boolean matchesDelivery(Element row, List<Element> trades)
    {
        if (trades == null || trades.size() != 1 || !"OptionEAE".equals(row.getTagName()))
            return false;
        var trade = trades.getFirst();
        var codes = List.of(trade.getAttribute("notes").split("[;, ]+"));
        if (!"STK".equals(row.getAttribute("assetCategory")) || !"STK".equals(trade.getAttribute("assetCategory"))
                        || !"EXECUTION".equals(trade.getAttribute("levelOfDetail"))
                        || !"BookTrade".equals(trade.getAttribute("transactionType"))
                        || !(codes.contains("A") || codes.contains("Ex"))
                        || !row.getAttribute("transactionType").equalsIgnoreCase(trade.getAttribute("buySell"))
                        || !row.getAttribute("currency").equals(trade.getAttribute("currency"))
                        || !row.getAttribute("symbol").equals(trade.getAttribute("symbol")))
            return false;
        try
        {
            if (!date(row.getAttribute("date")).equals(date(trade.getAttribute("tradeDate")))
                            || !isin(row).equals(isin(trade)))
                return false;
            for (var field : List.of("quantity", "tradePrice", "proceeds"))
                if (decimal(row, field).compareTo(decimal(trade, field)) != 0)
                    return false;
            // The Flex XML field is spelled "commisionsAndTax" by IBKR.
            var costs = decimal(trade, "ibCommission").add(decimal(trade, "taxes"));
            return decimal(row, "commisionsAndTax").compareTo(costs) == 0;
        }
        catch (ArithmeticException | IllegalArgumentException | DateTimeException invalid)
        {
            return false;
        }
    }

    private static Movement cash(Element row, String id, LocalDateTime time, String ccy)
    {
        require(!row.hasAttribute("levelOfDetail") || "DETAIL".equalsIgnoreCase(row.getAttribute("levelOfDetail")));
        require(row.getAttribute("notes").isBlank());
        long amount = money(decimal(row, "amount"));
        require(amount != 0 && amount != Long.MIN_VALUE);
        String description = row.getAttribute("description").strip();
        String kind = row.getAttribute("type");
        Type type = switch (kind)
        {
            case "Deposits", "Deposits & Withdrawals", "Deposits/Withdrawals" ->
                amount > 0 ? Type.DEPOSIT : Type.REMOVAL;
            case "Withdrawals" -> Type.REMOVAL;
            case "Dividends", "Payment In Lieu Of Dividends" -> Type.DIVIDENDS;
            case "Withholding Tax", "Other Taxes" -> amount < 0 ? Type.TAXES : Type.TAX_REFUND;
            case "Broker Interest Paid" -> Type.INTEREST_CHARGE;
            case "Broker Interest Received" -> Type.INTEREST;
            case "Management Fees", "Advisor Fees", "Other Fees", "Commission Adjustments", "Transaction Fees" ->
                amount < 0 ? Type.FEES : Type.FEES_REFUND;
            default -> throw new IllegalArgumentException();
        };
        require(type.isDebit() == (amount < 0));
        String identifier = type == Type.DIVIDENDS || "Withholding Tax".equals(kind) ? isin(row) : null;
        return new Movement(id, time, type, ccy, Math.abs(amount), 0, identifier, row.getAttribute("symbol"), 0, 0,
                        description.isBlank() ? kind : description, null, 0, false);
    }

    private static List<Movement> trade(Element row, String id, LocalDateTime time, String ccy)
    {
        require("EXECUTION".equals(row.getAttribute("levelOfDetail")));
        String transaction = row.getAttribute("transactionType");
        require(transaction.isBlank() || "ExchTrade".equals(transaction) || "BookTrade".equals(transaction));
        var codes = row.getAttribute("notes").split("[;, ]+");
        boolean event = false;
        for (var code : codes)
        {
            require(code.isBlank() || TRADE_CODES.contains(code));
            event |= EVENTS.contains(code);
        }

        boolean buy = "BUY".equals(row.getAttribute("buySell"));
        require(buy || "SELL".equals(row.getAttribute("buySell")));
        String asset = row.getAttribute("assetCategory");
        String symbol = row.getAttribute("symbol").strip();
        require(!symbol.isEmpty());
        var quantity = decimal(row, "quantity");
        require(quantity.signum() == (buy ? 1 : -1));
        var commission = decimal(row, "ibCommission");
        var taxes = decimal(row, "taxes");
        require(taxes.signum() <= 0);
        String feeCurrency = commission.signum() == 0 ? ccy : currency(row.getAttribute("ibCommissionCurrency"));
        var result = new ArrayList<Movement>();

        if ("CASH".equals(asset))
        {
            var pair = symbol.split("[.]", -1);
            require(pair.length == 2 && !pair[0].equals(pair[1]) && currency(pair[1]).equals(ccy));
            var amount = decimal(row, "tradeMoney");
            require(amount.signum() == quantity.signum() && !event);
            if (!row.getAttribute("proceeds").isBlank())
                require(money(decimal(row, "proceeds").negate()) == money(amount));
            String first = currency(pair[0]);
            result.add(new Movement(id, time, Type.TRANSFER_OUT, buy ? ccy : first, positive(buy ? amount : quantity), 0,
                            null, symbol, 0, 0, symbol, buy ? first : ccy, positive(buy ? quantity : amount), false));
        }
        else
        {
            var proceeds = decimal(row, "proceeds");
            var net = decimal(row, "netCash");
            require(commission.signum() <= 0 && ccy.equals(feeCurrency));
            require(money(proceeds.add(commission).add(taxes)) == money(net));
            if ("OPT".equals(asset) || "FOP".equals(asset))
            {
                if (event && proceeds.signum() == 0 && net.signum() == 0 && commission.signum() == 0 && taxes.signum() == 0)
                    return List.of();

                require(!event && proceeds.signum() == (buy ? -1 : 1));
                String side = row.getAttribute("openCloseIndicator");
                require(side.isBlank() || (buy ? "C" : "O").equals(side));
                // Some reports only distinguish opening and closing executions in the notes.
                require(!List.of(codes).contains(buy ? "O" : "C"));
                int multiplier = decimal(row, "multiplier").intValueExact();
                require(multiplier > 0 && quantity.stripTrailingZeros().scale() <= 0);
                require(money(quantity.negate().multiply(decimal(row, "tradePrice")).multiply(BigDecimal.valueOf(multiplier)))
                                == money(proceeds));
                symbol = contract(row, symbol);
                result.add(new Movement(id, time, buy ? Type.OPTION_PREMIUM_CHARGE : Type.OPTION_PREMIUM, ccy,
                                positive(proceeds), 0, null, symbol, 0, 0, symbol, null, 0, false));
            }
            else
            {
                require(STOCKS.contains(asset) && net.signum() == (buy ? -1 : 1) && net.signum() == proceeds.signum());
                if (row.hasAttribute("multiplier"))
                    require(decimal(row, "multiplier").compareTo(BigDecimal.ONE) == 0);
                result.add(new Movement(id, time, buy ? Type.BUY : Type.SELL, ccy, positive(net),
                                shares(quantity.abs()), isin(row), symbol, money(commission.abs()), money(taxes.abs()),
                                symbol, null, 0, false));
                return result;
            }
        }

        // Options are booked at gross premium, FX at the actual exchange amounts. Costs are separate cash legs.
        if (commission.signum() != 0)
            result.add(new Movement(id + ":fee", time, commission.signum() < 0 ? Type.FEES : Type.FEES_REFUND,
                            feeCurrency, positive(commission), 0, null, symbol, 0, 0, symbol, null, 0, false));
        if (taxes.signum() != 0)
            result.add(new Movement(id + ":tax", time, Type.TAXES, ccy, positive(taxes), 0, null, symbol, 0, 0, symbol,
                            null, 0, false));
        return result;
    }

    private static String contract(Element row, String symbol)
    {
        String underlying = row.getAttribute("underlyingSymbol").strip();
        if (underlying.isEmpty() && !row.hasAttribute("strike"))
        {
            require(symbol.matches(".+ [0-9]{2}[A-Z]{3}[0-9]{2} [0-9]+(?:[.][0-9]+)? [PC]"));
            return symbol;
        }

        String side = row.getAttribute("putCall");
        require(!underlying.isEmpty() && ("P".equals(side) || "C".equals(side)));
        BigDecimal strike = decimal(row, "strike");
        require(strike.signum() > 0);
        return String.join(" ", underlying, EXPIRY.format(date(row.getAttribute("expiry"))).toUpperCase(Locale.ROOT),
                        strike.stripTrailingZeros().toPlainString(), side);
    }

    private static String isin(Element row)
    {
        var key = row.getAttribute("isin").strip();
        if (key.isEmpty() && "ISIN".equals(row.getAttribute("securityIDType")))
            key = row.getAttribute("securityID").strip();
        require(key.matches(Isin.PATTERN) && Isin.isValid(key));
        return key;
    }

    private static BigDecimal decimal(Element row, String field)
    {
        String value = row.getAttribute(field);
        require(value.length() <= 40 && value.matches("-?[0-9]+(?:[.][0-9]+)?"));
        return new BigDecimal(value);
    }

    private static long shares(BigDecimal amount)
    {
        return amount.movePointRight(Values.Share.precision()).longValueExact();
    }

    private static long money(BigDecimal amount)
    {
        return amount.movePointRight(Values.Amount.precision()).setScale(0, RoundingMode.HALF_UP).longValueExact();
    }

    private static long positive(BigDecimal amount)
    {
        long value = money(amount.abs());
        require(value > 0);
        return value;
    }

    private static String currency(String currency)
    {
        require(currency.matches("[A-Z]{3}") && CurrencyUnit.getInstance(currency) != null);
        return currency;
    }

    private LocalDateTime time(Element row, boolean trade)
    {
        String stamp = row.getAttribute("dateTime");
        String[] parts = stamp.split("[; T]", -1);
        require(parts.length <= 2);
        String day = row.getAttribute(trade ? "tradeDate" : "reportDate");
        if (day.isBlank())
            day = parts[0];
        LocalDate date = date(day);
        require(!date.isBefore(from) && !date.isAfter(to));
        String clock = row.getAttribute("tradeTime");
        if (clock.isBlank() && parts.length == 2 && parts[0].equals(day))
            clock = parts[1];
        if (clock.isEmpty())
            return date.atStartOfDay();
        require(clock.matches("[0-9]{6}|[0-9]{2}:[0-9]{2}:[0-9]{2}"));
        return date.atTime(LocalTime.parse(clock.replace(":", ""), CLOCK));
    }

    private static LocalDate date(String value)
    {
        return LocalDate.parse(value, value.contains("-") ? DateTimeFormatter.ISO_LOCAL_DATE : DateTimeFormatter.BASIC_ISO_DATE);
    }

    private static void require(boolean valid)
    {
        if (!valid)
            throw new IllegalArgumentException();
    }
}
