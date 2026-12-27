package name.abuchen.portfolio.datatransfer.ibflex;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;

import org.junit.Test;

import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;

@SuppressWarnings("nls")
public class IBOptionPositionsTest
{
    private static final String PORTFOLIO = UUID.randomUUID().toString();
    private static final String POSITION = """
                    <OpenPosition assetCategory="OPT" currency="USD" underlyingSymbol="EX" multiplier="100"
                      strike="22.5" expiry="20240920" putCall="P" reportDate="20240301" levelOfDetail="SUMMARY"
                      side="Short" position="-2" markPrice="1.25" />
                    """;
    private static final String OPEN = """
                    <FlexQueryResponse type="AF"><FlexStatements count="1">
                    <FlexStatement accountId="EXAMPLE" toDate="20240301"><OpenPositions>
                    """;
    private static final String CLOSE = """
                    </OpenPositions></FlexStatement></FlexStatements></FlexQueryResponse>
                    """;
    private static final String CSV = """
                    Statement,Data,Period,"January 1, 2024 - March 1, 2024"
                    Account Information,Data,Account,EXAMPLE
                    Open Positions,Header,DataDiscriminator,Asset Category,Currency,Symbol,Quantity,Mult,\
                    Cost Price,Cost Basis,Close Price,Value
                    Open Positions,Data,Summary,Equity and Index Options,USD,EX 20SEP24 22.5 P,-2,100,2.4,-480,1.25,-250
                    Open Positions,Total,,Equity and Index Options,USD,,,,,-480,,-250
                    """;

    private Snapshot parse(String data)
    {
        return IBOptionPositions.parse(data.getBytes(StandardCharsets.UTF_8), PORTFOLIO);
    }

    private void reject(String data)
    {
        assertThrows(IllegalArgumentException.class, () -> parse(data));
    }

    @Test
    public void actualFlexStatement() throws IOException
    {
        try (var source = getClass().getResourceAsStream("testIBFlexStatementFile17.xml"))
        {
            var data = IBOptionPositions.parse(source.readAllBytes(), PORTFOLIO);
            assertEquals(LocalDate.of(2023, 3, 2), data.asOf());
            assertEquals(2, data.positions().size());
            var first = data.positions().getFirst();
            assertEquals(PORTFOLIO, first.portfolio());
            assertEquals("CLNE", first.symbol());
            assertEquals(LocalDate.of(2023, 9, 15), first.expiry());
            assertEquals("CALL", first.right());
            assertEquals(BigDecimal.TEN, first.strike());
            assertEquals("USD", first.currency());
            assertEquals(-1, first.quantity());
            assertEquals(100, first.multiplier());
            assertEquals(new BigDecimal("0.0368"), first.mark());
            var second = data.positions().getLast();
            assertEquals("ONCT", second.symbol());
            assertEquals(-2, second.quantity());
            assertEquals(new BigDecimal("-5.800"), second.marketValue());
        }
    }

    @Test
    public void matchingFlexAndActivityCsv()
    {
        var data = parse(OPEN + POSITION + CLOSE);
        assertEquals(LocalDate.of(2024, 3, 1), data.asOf());
        assertEquals("PUT", data.positions().getFirst().right());
        assertEquals(new BigDecimal("4500.0"), data.positions().getFirst().nominal());
        assertEquals(data, parse(CSV));
        var german = CSV.replace("March", "März").replace("Account Information", "Kontoinformation")
                        .replace("Open Positions", "Offene Positionen").replace("Quantity", "Menge")
                        .replace("Mult,", "Multipl.,").replace("Close Price", "Schlusskurs")
                        .replace("Equity and Index Options", "Aktien- und Indexoptionen");
        assertEquals(data, parse("\uFEFF" + german));
    }

    @Test
    public void lotsNeverCountTwice()
    {
        var lot = POSITION.replace("SUMMARY", "LOT").replace("-2", "-1");
        assertEquals(parse(OPEN + POSITION + CLOSE), parse(OPEN + lot + POSITION + lot + CLOSE));
        reject(OPEN + lot + CLOSE);
        reject(OPEN + lot.replace("22.5", "23") + POSITION + CLOSE);
        reject(OPEN + POSITION + POSITION + CLOSE);
        reject(CSV.replace("Summary", "Lot"));
    }

    @Test
    public void missingSectionIsDifferentFromEmptySection()
    {
        assertTrue(parse(OPEN + CLOSE).positions().isEmpty());
        reject((OPEN + CLOSE).replace("<OpenPositions>", "").replace("</OpenPositions>", ""));
        reject(OPEN + "<Error/>" + CLOSE);
        reject(OPEN + "Incomplete" + CLOSE);
        reject(OPEN + POSITION);
        reject(CSV.substring(0, CSV.indexOf("Open Positions")));
        reject(CSV.substring(0, CSV.lastIndexOf("Open Positions")));
        reject(CSV.replace("Equity and Index Options", "Stocks"));
    }

    @Test
    public void singleAccountAndSingleDayOnly()
    {
        reject(OPEN.replace("count=\"1\"", "count=\"2\"") + POSITION + CLOSE);
        reject(OPEN + POSITION.replace("assetCategory", "accountId=\"OTHER\" assetCategory") + CLOSE);
        reject(OPEN + POSITION.replace("20240301", "20240228") + CLOSE);
        reject(CSV + CSV);
        reject(CSV + "Account Information,Data,Account,OTHER");
        reject(CSV.replace("EXAMPLE", "\"EXAMPLE,OTHER\""));
    }

    @Test
    public void invalidRecordsMustNotCreatePartialResults()
    {
        reject(OPEN + POSITION + POSITION.replace("22.5", "-1") + CLOSE);
        reject(OPEN + POSITION.replace("-2", "2") + CLOSE);
        reject(OPEN + POSITION.replace("-2", "-2.4") + CLOSE);
        reject(OPEN + POSITION.replace("20240920", "20240931") + CLOSE);
        reject(OPEN + POSITION.replace("20240920", "20240229") + CLOSE);
        reject(CSV.replace("20SEP24", "30FEB24"));
        reject(CSV.replace("Close Price", "Cost Basis"));
        reject(CSV.replace("Mult,", "Cost Price,"));
        reject(CSV.replace("22.5 P", "22.5 X"));
        reject(CSV + "\"broken");
    }

    @Test
    public void longOptionsAreExcluded()
    {
        var buy = POSITION.replace("Short", "Long").replace("-2", "2").replace("22.5", "24");
        assertEquals(parse(OPEN + POSITION + CLOSE), parse(OPEN + POSITION + buy + CLOSE));
        assertTrue(parse(OPEN + buy + CLOSE).positions().isEmpty());
    }

    @Test
    public void rejectsDocumentTypesAndUnexpectedXml()
    {
        reject("<!DOCTYPE FlexQueryResponse>" + OPEN + POSITION + CLOSE);
        reject("<FlexStatementResponse><Status>Fail</Status></FlexStatementResponse>");
        reject(OPEN.replace("AF", "TC") + POSITION + CLOSE);
    }
}
