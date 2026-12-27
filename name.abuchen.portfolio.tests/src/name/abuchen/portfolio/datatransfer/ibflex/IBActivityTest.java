package name.abuchen.portfolio.datatransfer.ibflex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.Test;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Movement;
import name.abuchen.portfolio.datatransfer.ibflex.IBActivity.Report;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.money.Values;

@SuppressWarnings("nls")
public class IBActivityTest
{
    private static final String ENVELOPE = """
                    <FlexQueryResponse type="AF"><FlexStatements count="1">
                      <FlexStatement accountId="EXAMPLE" fromDate="20240301" toDate="20240331">
                        <Trades>%s</Trades>
                        <CashTransactions>%s</CashTransactions>
                        <CashReport>
                          <CashReportCurrency currency="BASE_SUMMARY" endingCash="455.30"/>
                          <CashReportCurrency currency="EUR" levelOfDetail="Currency" endingCash="-3.486"/>
                          <CashReportCurrency currency="USD" levelOfDetail="Currency" endingCash="500"/>
                        </CashReport>
                        <OpenPositions>%s</OpenPositions>
                        %s
                      </FlexStatement>
                    </FlexStatements></FlexQueryResponse>
                    """;
    private static final String OPTION = """
                    <Trade transactionID="101" tradeID="55" assetCategory="OPT" symbol="EX  240920P00022500"
                      accountId="EXAMPLE" dateTime="20240301;105123" currency="USD" tradeDate="20240301"
                      buySell="SELL" transactionType="ExchTrade" openCloseIndicator="O" notes="P;"
                      levelOfDetail="EXECUTION" quantity="-2" tradePrice="0.5" multiplier="100"
                      expiry="20240920" putCall="P" strike="22.500" underlyingSymbol="EX" proceeds="100"
                      ibCommission="-1.25" ibCommissionCurrency="USD" taxes="0" netCash="98.75"/>
                    """;
    private static final String EQUITY = """
                    <Trade transactionID="102" assetCategory="STK" symbol="EX" tradeDate="20240305" currency="USD"
                      buySell="BUY" levelOfDetail="EXECUTION" quantity="1.25" tradePrice="10" multiplier="1"
                      isin="US0378331005" proceeds="-12.50" ibCommission="-1.25" ibCommissionCurrency="USD"
                      taxes="-0.25" netCash="-14"/>
                    """;
    private static final String CASH = """
                    <CashTransaction transactionID="301" type="Dividends" levelOfDetail="DETAIL" symbol="EX"
                      isin="US0378331005" amount="6.50" currency="USD" reportDate="20240305" dateTime="20240304;220000"/>
                    """;
    private static final String FX = """
                    <Trade transactionID="103" assetCategory="CASH" symbol="EUR.USD" dateTime="20240322;101100"
                      currency="USD" buySell="SELL" levelOfDetail="EXECUTION" quantity="-100" tradeMoney="-112.75"
                      ibCommission="-1.05" ibCommissionCurrency="EUR" taxes="0" netCash="0"/>
                    """;
    private static final String STOCK = """
                    <OpenPosition assetCategory="STK" levelOfDetail="SUMMARY" position="1.25" isin="US0378331005"
                      side="Long" reportDate="20240331"/>
                    """;

    private static Report parse(String xml)
    {
        return IBActivity.parse(xml.getBytes(StandardCharsets.UTF_8));
    }

    private static Report report(String trades, String cash)
    {
        return parse(ENVELOPE.formatted(trades, cash, "", ""));
    }

    @Test
    public void separatesPremiumFromCommissionAndUsesStableKeys()
    {
        var statement = report(OPTION, "");
        assertEquals("EXAMPLE", statement.account());
        assertEquals(LocalDate.of(2024, 3, 1), statement.from());
        assertEquals(LocalDate.of(2024, 3, 31), statement.to());
        assertEquals(Map.of("EUR", -349L, "USD", 50000L), statement.endingCash());
        assertEquals(2, statement.movements().size());
        var premium = statement.movements().getFirst();
        assertEquals(new Movement("trade:101", LocalDateTime.of(2024, 3, 1, 10, 51, 23), Type.OPTION_PREMIUM, "USD",
                        10000, 0, null, "EX 20SEP24 22.5 P", 0, 0, "EX 20SEP24 22.5 P", null, 0, false), premium);
        var fee = statement.movements().getLast();
        assertEquals("trade:101:fee", fee.id());
        assertEquals(Type.FEES, fee.type());
        assertEquals(125, fee.amount());
        assertEquals(premium.note(), fee.note());
        var overlap = ENVELOPE.formatted(OPTION, "", "", "").replace("fromDate=\"20240301\"", "fromDate=\"20240201\"");
        assertEquals(statement.movements(), parse(overlap).movements());
        assertThrows(UnsupportedOperationException.class, () -> statement.movements().clear());
    }

    @Test
    public void handlesAdjustedBuybackAndTaxes()
    {
        var trade = OPTION.replace("SELL", "BUY").replace("quantity=\"-2\"", "quantity=\"2\"")
                        .replace("multiplier=\"100\"", "multiplier=\"50\"").replace("proceeds=\"100\"", "proceeds=\"-50\"")
                        .replace("taxes=\"0\"", "taxes=\"-0.50\"").replace("98.75", "-51.75")
                        .replace("Indicator=\"O\"", "Indicator=\"C\"");
        var result = report(trade, "").movements();
        assertEquals(List.of(Type.OPTION_PREMIUM_CHARGE, Type.FEES, Type.TAXES),
                        result.stream().map(Movement::type).toList());
        assertEquals(List.of(5000L, 125L, 50L), result.stream().map(Movement::amount).toList());
        assertEquals("trade:101:tax", result.getLast().id());
    }

    @Test
    public void neverAddsAnotherPremiumOnExpirationOrAssignment()
    {
        var expiry = OPTION.replace("ExchTrade", "BookTrade").replace("notes=\"P;\"", "notes=\"C;Ep\"")
                        .replace("proceeds=\"100\"", "proceeds=\"0\"").replace("-1.25", "0").replace("98.75", "0");
        var events = """
                        <OptionEAE>
                          <OptionEAE transactionType="Expiration" assetCategory="OPT" proceeds="0"/>
                          <OptionEAE transactionType="Assignment" assetCategory="STK" proceeds="-12.50"/>
                        </OptionEAE>
                        """;
        var result = parse(ENVELOPE.formatted(expiry + EQUITY, "", STOCK, events));
        assertEquals(1, result.movements().size());
        assertEquals(Type.BUY, result.movements().getFirst().type());
        assertTrue(report(expiry.replace("C;Ep", "A;C"), "").movements().isEmpty());
    }

    @Test
    public void recognizesOnlyTheExactStockLegOfAnOptionAssignment()
    {
        var trade = EQUITY.replace("<Trade ", "<Trade tradeID=\"77\" transactionType=\"BookTrade\" notes=\"A\" ");
        var event = """
                        <OptionEAE><OptionEAE assetCategory="STK" transactionType="Buy" tradeID="77" currency="USD"
                          symbol="EX" date="20240305" isin="US0378331005" tradePrice="10" quantity="1.25"
                          proceeds="-12.50" commisionsAndTax="-1.50"/></OptionEAE>
                        """;
        var expected = report(trade, "").movements();
        assertEquals(1, expected.size());
        assertEquals(Type.BUY, expected.getFirst().type());
        assertEquals(expected, parse(ENVELOPE.formatted(trade, "", STOCK, event)).movements());
        var earlier = ENVELOPE.formatted(trade, "", STOCK, "").replace("<Trades>", event + "<Trades>");
        assertEquals(expected, parse(earlier).movements());
        for (var mismatch : List.of(event.replace("77", "78"), event.replace("Buy", "Sell"),
                        event.replace("20240305", "20240306"), event.replace("-1.50", "-1.51"),
                        event.replace("-12.50", "-12.51"), event.replace("1.25", "2.5"), event.replace("USD", "EUR"),
                        event.replace("US0378331005", "invalid"), event.replace("commisionsAndTax", "missing")))
        {
            var rows = parse(ENVELOPE.formatted(trade, "", STOCK, mismatch)).movements();
            assertEquals(2, rows.size());
            assertTrue(rows.getLast().review());
        }
        for (var other : List.of("", trade.replace("BookTrade", "ExchTrade"), trade.replace("notes=\"A\"", "notes=\"O\""),
                        trade + trade.replace("102", "103")))
            assertTrue(parse(ENVELOPE.formatted(other, "", STOCK, event)).movements().getLast().review());
    }

    @Test
    public void mapsNetEquityTradeAndReportsBalancesAtTheSameCutoff()
    {
        var statement = parse(ENVELOPE.formatted(EQUITY, "", STOCK, ""));
        assertTrue(statement.positionsComplete());
        long shares = Values.Share.factor() * 5L / 4L;
        assertEquals(Map.of("US0378331005", shares), statement.holdings());
        var trade = statement.movements().getFirst();
        assertEquals(1, statement.movements().size());
        assertEquals(Type.BUY, trade.type());
        assertEquals(shares, trade.shares());
        assertEquals(1400, trade.amount());
        assertEquals(125, trade.fees());
        assertEquals(25, trade.taxes());
        String sale = EQUITY.replace("BUY", "SELL").replace("quantity=\"1.25\"", "quantity=\"-1.25\"")
                        .replace("-12.50", "12.50").replace("-14", "11");
        assertEquals(Type.SELL, report(sale, "").movements().getFirst().type());
    }

    @Test
    public void usesBothCurrencyLegsAndTheActualFeeCurrencyForFx()
    {
        var sale = report(FX, "").movements();
        var out = sale.getFirst();
        assertEquals(2, sale.size());
        assertEquals(Type.TRANSFER_OUT, out.type());
        assertEquals(10000L, out.amount());
        assertEquals("EUR", out.currency());
        assertEquals(11275L, out.otherAmount());
        assertEquals("USD", out.otherCurrency());
        assertEquals("EUR", sale.getLast().currency());
        assertEquals(105L, sale.getLast().amount());
        var purchase = report(FX.replace("SELL", "BUY").replace("-100", "100").replace("-112.75", "112.75"), "")
                        .movements().getFirst();
        assertEquals(11275L, purchase.amount());
        assertEquals("USD", purchase.currency());
        assertEquals(10000L, purchase.otherAmount());
        assertEquals("EUR", purchase.otherCurrency());
    }

    @Test
    public void distinguishesCashTypesAndKeepsThePaymentDate()
    {
        var dividend = report("", CASH).movements().getFirst();
        assertEquals("cash:301", dividend.id());
        assertEquals(Type.DIVIDENDS, dividend.type());
        assertEquals(LocalDate.of(2024, 3, 5), dividend.time().toLocalDate());
        assertEquals("US0378331005", dividend.isin());
        checkCash("Withholding Tax", "-2", Type.TAXES);
        checkCash("Withholding Tax", "2", Type.TAX_REFUND);
        checkCash("Broker Interest Paid", "-2", Type.INTEREST_CHARGE);
        checkCash("Broker Interest Received", "2", Type.INTEREST);
        checkCash("Other Fees", "-2", Type.FEES);
        checkCash("Commission Adjustments", "2", Type.FEES_REFUND);
        checkCash("Deposits/Withdrawals", "2", Type.DEPOSIT);
        checkCash("Deposits &amp; Withdrawals", "-2", Type.REMOVAL);
    }

    private static void checkCash(String kind, String amount, Type expected)
    {
        var row = report("", CASH.replace("Dividends", kind).replace("6.50", amount)).movements().getFirst();
        assertEquals(expected, row.type());
        assertEquals(200L, row.amount());
    }

    @Test
    public void cancellationAndOriginalRemainUnderReviewRegardlessOfOrder()
    {
        var cancel = OPTION.replace("ExchTrade", "TradeCancel").replace("101", "202")
                        .replace("tradeID=\"55\"", "tradeID=\"77\" origTradeID=\"55\"");
        for (String trades : List.of(cancel + OPTION, OPTION + cancel, cancel, OPTION + OPTION))
        {
            var rows = report(trades, "").movements();
            assertFalse(rows.isEmpty());
            assertTrue(rows.stream().allMatch(Movement::review));
        }
    }

    @Test
    public void rejectsLossyOrUnidentifiedTransactionsWithoutLeavingPartialFees()
    {
        for (String input : List.of(OPTION.replace("98.75", "98.74"), OPTION.replace("EXECUTION", "ORDER"),
                        OPTION.replace("P;", "Ca"), OPTION.replace("101", "").replace("55", ""),
                        OPTION.replace("openCloseIndicator=\"O\"", "").replace("P;", "C;P"),
                        OPTION.replace("multiplier=\"100\"", "multiplier=\"0\""), OPTION.replace("O\"", "C\""),
                        OPTION.replace("ibCommissionCurrency=\"USD\"", "ibCommissionCurrency=\"EUR\""),
                        OPTION.replace("20240301", "20240401"), OPTION.replace("105123", "255900"),
                        EQUITY.replace("US0378331005", "ZZZ"), EQUITY.replace("1.25", "9999999999999999999999"),
                        FX.replace("-112.75", "112.75"), FX.replace("-1.05", "-0.001")))
        {
            var rows = report(input, "").movements();
            assertEquals(1, rows.size());
            assertTrue(rows.getFirst().review());
        }
        for (String cash : List.of(CASH.replace("6.50", "-1"), CASH.replace("301", ""), CASH.replace("DETAIL", "SUMMARY"),
                        CASH.replace("Dividends", "Unknown"), CASH.replace("USD", "N/A")))
            assertTrue(report("", cash).movements().getFirst().review());
    }

    @Test
    public void keepsUnrecognizedSubCentAmountsVisibleAndDoesNotBookThem()
    {
        var row = report("", CASH.replace("Dividends", "Sales Tax").replace("6.50", "-0.0057")).movements().getFirst();
        assertTrue(row.review());
        assertTrue(row.note().contains("-0.0057"));
        assertEquals(0, row.amount());
    }

    @Test
    public void makesMissingCoverageAndUnsupportedLegsVisible()
    {
        var xml = ENVELOPE.formatted("", "", "", "");
        for (String section : List.of("Trades", "CashTransactions"))
        {
            var result = parse(xml.replace("<" + section + "></" + section + ">", ""));
            assertEquals("review:" + section, result.movements().getFirst().id());
            assertTrue(result.movements().getFirst().review());
        }
        assertFalse(parse(xml.replace("<OpenPositions></OpenPositions>", "")).positionsComplete());
        assertTrue(parse(xml.replaceAll("(?s)<CashReport>.*?</CashReport>", "")).endingCash().isEmpty());
        for (String position : List.of(STOCK + STOCK, STOCK.replace("Long", "Short"), STOCK.replace("SUMMARY", "LOT"),
                        STOCK.replace("US0378331005", ""), STOCK.replace("STK", "CFD")))
            assertFalse(parse(ENVELOPE.formatted("", "", position, "")).positionsComplete());
        var unknown = """
                        <CorporateActions><CorporateAction transactionID="234"/></CorporateActions>
                        <Transfers><Transfer transactionID="235"/></Transfers>
                        """;
        var rows = parse(ENVELOPE.formatted("", "", "", unknown)).movements();
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(Movement::review));
    }

    @Test
    public void acceptsRollingCashReportsAndBoundsTheNumberOfAttributesInBothReaders()
    {
        var xml = ENVELOPE.formatted("", "", STOCK, "");
        var fields = new StringBuilder();
        var portfolio = "12345678-9abc-4def-8123-456789abcdef";
        for (int i = 0; i < 254; i++)
            fields.append(" field").append(i).append("=\"0\"");
        var wide = xml.replace("currency=\"USD\" levelOfDetail", "currency=\"USD\"" + fields + " levelOfDetail");
        assertThrows(IllegalArgumentException.class, () -> parse(wide));
        assertThrows(IllegalArgumentException.class,
                        () -> IBOptionPositions.parse(wide.getBytes(StandardCharsets.UTF_8), portfolio));
        var rolling = wide.replace(" field253=\"0\"", "");
        assertEquals(parse(xml), parse(rolling));
        assertTrue(IBOptionPositions.parse(rolling.getBytes(StandardCharsets.UTF_8), portfolio).positions().isEmpty());
    }

    @Test
    public void rejectsMixedAccountsAmbiguousSectionsAndUnsafeXmlWithoutEchoingTheInput()
    {
        var xml = ENVELOPE.formatted(OPTION, CASH, STOCK, "");
        for (String invalid : List.of(xml.replace("type=\"AF\"", "type=\"TC\""), xml.replace("count=\"1\"", "count=\"2\""),
                        xml.replace("<Trade transactionID", "<Trade accountId=\"FOREIGN\" transactionID")
                                        .replace("accountId=\"EXAMPLE\" dateTime=", "dateTime="),
                        xml.replace("<Trades>", "<Trades/><Trades>"), xml.replace("20240331", "20240230"),
                        xml.replace("endingCash=\"500\"", "endingCash=\"5e6\""), xml.replace("reportDate=\"20240331\"",
                                        "reportDate=\"20240301\""), xml.replace("<OpenPositions>", "<OpenPositions><wrapper>")
                                                        .replace("</OpenPositions>", "</wrapper></OpenPositions>"),
                        "<!DOCTYPE a [<!ENTITY x SYSTEM 'file:///no-such-file'>]>" + xml, "<NotAReport/>", ""))
        {
            var failure = assertThrows(IllegalArgumentException.class, () -> parse(invalid));
            assertFalse(failure.getMessage().contains("FOREIGN"));
        }
    }
}
