package name.abuchen.portfolio.datatransfer.ibflex;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVParser;
import org.apache.commons.csv.CSVRecord;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.DerivativeLedger.Position;
import name.abuchen.portfolio.model.DerivativeLedger.Snapshot;

/** Reads a complete single-account short-option statement, without importing cash or trades. */
@SuppressWarnings("nls")
public final class IBOptionPositions
{
    private static final Pattern CONTRACT = Pattern.compile("^(.+?) +([0-9]{2}[A-Z]{3}[0-9]{2}) +([0-9.]+) +([PC])$");
    private static final DateTimeFormatter EXPIRY = formatter("ddMMMuu", Locale.ENGLISH);

    private final String portfolio;
    private final List<Position> positions = new ArrayList<>();
    private final Set<Identifier> lots = new HashSet<>();
    private final Set<Identifier> summaries = new HashSet<>();

    private IBOptionPositions(String portfolio)
    {
        require(portfolio != null && UUID.fromString(portfolio).toString().equals(portfolio));
        this.portfolio = portfolio;
    }

    /** Throws IllegalArgumentException on incomplete, ambiguous or inconsistent statements. */
    public static Snapshot parse(byte[] input, String portfolioUuid)
    {
        try
        {
            require(input != null && input.length > 0 && input.length <= 32 * 1024 * 1024);
            var reader = new IBOptionPositions(portfolioUuid);
            var content = new String(input, StandardCharsets.UTF_8);
            if (content.startsWith("\uFEFF"))
                content = content.substring(1);
            require(content.indexOf('\uFFFD') < 0);
            var day = content.stripLeading().startsWith("<") ? reader.xml(input) : reader.csv(content);
            require(day != null && reader.summaries.containsAll(reader.lots));
            return new Snapshot(day, reader.positions);
        }
        catch (IOException | SAXException | ParserConfigurationException | RuntimeException e)
        {
            // Parser messages can include private statement fields.
            throw new IllegalArgumentException("Invalid IBKR position statement");
        }
    }

    private LocalDate xml(byte[] input) throws ParserConfigurationException, SAXException, IOException
    {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        var root = builder.parse(new ByteArrayInputStream(input)).getDocumentElement();
        require("FlexQueryResponse".equals(root.getTagName()));
        require(!root.hasAttribute("type") || "AF".equals(root.getAttribute("type")));
        var statements = only(root, "FlexStatements");
        require(!statements.hasAttribute("count") || "1".equals(statements.getAttribute("count")));
        var statement = only(statements, "FlexStatement");
        var account = statement.getAttribute("accountId");
        require(!account.isBlank());
        var end = date(statement.getAttribute("toDate"));
        var open = only(statement, "OpenPositions");
        require(open.getTextContent().isBlank());
        require(open.getElementsByTagName("OpenPosition").getLength() == root.getElementsByTagName("OpenPosition")
                        .getLength());
        var children = open.getChildNodes();
        for (int i = 0; i < children.getLength(); i++)
        {
            if (!(children.item(i) instanceof Element row))
                continue;
            require("OpenPosition".equals(row.getTagName()) && row.getElementsByTagName("*").getLength() == 0);
            require(!row.hasAttribute("accountId") || account.equals(row.getAttribute("accountId")));
            require(!row.hasAttribute("reportDate") || end.equals(date(row.getAttribute("reportDate"))));
            String asset = row.getAttribute("assetCategory");
            require(!asset.isBlank());
            require("OPT".equals(asset) || row.getAttribute("putCall").isBlank());
            if (!"OPT".equals(asset))
                continue;

            var contract = new Contract(row.getAttribute("underlyingSymbol"), date(row.getAttribute("expiry")),
                            row.getAttribute("putCall"), decimal(row.getAttribute("strike")),
                            decimal(row.getAttribute("multiplier")).intValueExact());
            add(contract, row.getAttribute("levelOfDetail"), row.getAttribute("currency"), row.getAttribute("position"),
                            row.getAttribute("markPrice"), row.getAttribute("side"));
        }
        return end;
    }

    private static Element only(Element parent, String tag)
    {
        var children = parent.getElementsByTagName(tag);
        require(children.getLength() == 1 && children.item(0).getParentNode() == parent);
        return (Element) children.item(0);
    }

    private LocalDate csv(String content) throws IOException
    {
        LocalDate day = null;
        boolean account = false;
        boolean header = false;
        boolean pending = false;
        boolean complete = false;
        try (var source = new StringReader(content); var parser = CSVParser.parse(source, CSVFormat.DEFAULT))
        {
            for (var row : parser)
            {
                var section = row.get(0);
                if ("Statement".equals(section) && "Data".equals(row.get(1)) && "Period".equals(row.get(2)))
                {
                    require(day == null);
                    var range = row.get(3).split(" - ", -1);
                    require(range.length <= 2);
                    day = date(range[range.length - 1]);
                }
                else if (("Account Information".equals(section) || "Kontoinformation".equals(section))
                                && "Data".equals(row.get(1)) && "Account".equals(row.get(2)))
                {
                    require(!account && row.get(3).matches("[A-Za-z0-9-]+"));
                    account = true;
                }
                else if ("Open Positions".equals(section) || "Offene Positionen".equals(section))
                {
                    switch (row.get(1))
                    {
                        case "Header" ->
                        {
                            require(!pending && "DataDiscriminator".equals(row.get(2)) && "Symbol".equals(row.get(5)));
                            require("Quantity".equals(row.get(6)) || "Menge".equals(row.get(6)));
                            require(Set.of("Mult", "Mult.", "Multipl.", "Multiplier").contains(row.get(7)));
                            require("Close Price".equals(row.get(10)) || "Schlusskurs".equals(row.get(10)));
                            header = true;
                        }
                        case "Data" ->
                        {
                            require(header && row.size() >= 12);
                            csvPosition(row);
                            pending = true;
                        }
                        case "Total", "SubTotal" ->
                        {
                            require(header && row.size() >= 12);
                            complete |= pending;
                            pending = false;
                        }
                        default -> throw new IllegalArgumentException();
                    }
                }
                else
                {
                    require(!pending);
                    header = false;
                }
            }
        }
        // An omitted option block in a filtered CSV does not certify the closure of all contracts.
        require(account && complete && !pending && !summaries.isEmpty());
        return day;
    }

    private void csvPosition(CSVRecord row)
    {
        if (!"Aktien- und Indexoptionen".equals(row.get(3)) && !"Equity and Index Options".equals(row.get(3)))
        {
            require(!row.get(3).isBlank() && !row.get(3).toLowerCase(Locale.ROOT).contains("option"));
            return;
        }

        var match = CONTRACT.matcher(row.get(5).strip());
        require(match.matches());
        var contract = new Contract(match.group(1), LocalDate.parse(match.group(2), EXPIRY), match.group(4),
                        decimal(match.group(3)), decimal(row.get(7)).intValueExact());
        add(contract, row.get(2), row.get(4), row.get(6), row.get(10), "");
    }

    private record Contract(String symbol, LocalDate expiry, String right, BigDecimal strike, int multiplier)
    {
        Contract
        {
            require(!symbol.isBlank() && strike.signum() > 0 && multiplier > 0);
            right = switch (right)
            {
                case "P", "PUT" -> "PUT";
                case "C", "CALL" -> "CALL";
                default -> throw new IllegalArgumentException();
            };
        }
    }

    private record Identifier(String currency, String symbol, LocalDate expiry, String right, BigDecimal strike,
                    int multiplier)
    {
        Identifier(String currency, Contract contract)
        {
            this(currency, contract.symbol(), contract.expiry(), contract.right(),
                            contract.strike().stripTrailingZeros(), contract.multiplier());
        }
    }

    private void add(Contract contract, String detail, String currency, String quantity, String mark, String side)
    {
        var key = new Identifier(currency, contract);
        if ("LOT".equalsIgnoreCase(detail))
        {
            lots.add(key);
            return;
        }

        require("SUMMARY".equalsIgnoreCase(detail) && summaries.add(key));
        int size = decimal(quantity).intValueExact();
        require(size != 0 && (side.isBlank() || (size < 0 ? "Short" : "Long").equalsIgnoreCase(side)));
        if (size < 0)
        {
            require(positions.size() < DerivativeLedger.MAX_POSITIONS);
            positions.add(new Position(portfolio, contract.symbol(), contract.expiry(), contract.right(),
                            contract.strike(), currency, size, contract.multiplier(),
                            mark.isBlank() ? null : decimal(mark)));
        }
    }

    private static BigDecimal decimal(String value)
    {
        require(value.length() <= 40 && value.matches("-?[0-9]+(?:[.][0-9]+)?"));
        return new BigDecimal(value);
    }

    private static LocalDate date(String text)
    {
        if (text.indexOf(',') >= 0)
        {
            try
            {
                return LocalDate.parse(text, formatter("MMMM d, uuuu", Locale.ENGLISH));
            }
            catch (DateTimeParseException e)
            {
                return LocalDate.parse(text, formatter("MMMM d, uuuu", Locale.GERMAN));
            }
        }
        return LocalDate.parse(text,
                        text.contains("-") ? DateTimeFormatter.ISO_LOCAL_DATE : DateTimeFormatter.BASIC_ISO_DATE);
    }

    private static DateTimeFormatter formatter(String pattern, Locale locale)
    {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(locale)
                        .withResolverStyle(ResolverStyle.STRICT);
    }

    private static void require(boolean valid)
    {
        if (!valid)
            throw new IllegalArgumentException();
    }
}
