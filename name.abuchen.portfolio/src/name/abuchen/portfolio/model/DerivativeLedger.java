package name.abuchen.portfolio.model;

import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;

import name.abuchen.portfolio.money.CurrencyUnit;

/**
 * The most recent complete broker statement of open short options. This is
 * descriptive data only. It never creates or revalues portfolio transactions.
 */
public final class DerivativeLedger
{
    private static final String PROPERTY = "name.abuchen.portfolio.derivatives.v1"; //$NON-NLS-1$
    public static final int MAX_JSON_LENGTH = 4 * 1024 * 1024;
    public static final int MAX_POSITIONS = 10_000;

    private DerivativeLedger()
    {
    }

    /**
     * Quantity counts short contracts. Strike and optional mark are quoted per
     * unit of the underlying in the contract currency.
     */
    public record Position(String portfolio, String symbol, LocalDate expiry, String right, BigDecimal strike,
                    String currency, int quantity, int multiplier, BigDecimal mark)
    {
        public Position
        {
            require(portfolio != null && UUID.fromString(portfolio).toString().equals(portfolio));
            require(symbol != null && !symbol.isBlank() && symbol.equals(symbol.strip()) && symbol.length() <= 128
                            && symbol.codePoints().allMatch(Position::isSymbolCharacter));
            require(validDate(expiry));
            require("PUT".equals(right) || "CALL".equals(right)); //$NON-NLS-1$ //$NON-NLS-2$
            require(validPrice(strike) && strike.signum() > 0);
            require(currency != null && CurrencyUnit.getInstance(currency) != null);
            require(quantity < 0 && quantity != Integer.MIN_VALUE && multiplier > 0);
            require(mark == null || (validPrice(mark) && mark.signum() >= 0));
        }

        /** Absolute exercise value in the contract currency. */
        public BigDecimal nominal()
        {
            return strike.multiply(BigDecimal.valueOf(-(long) quantity * multiplier));
        }

        /** Signed value of the short position, or null if no price was reported. */
        public BigDecimal marketValue()
        {
            return mark == null ? null : mark.multiply(BigDecimal.valueOf((long) quantity * multiplier));
        }

        private static boolean isSymbolCharacter(int codePoint)
        {
            // Keep the text printable, single-line and safe for XML serialization.
            return switch (Character.getType(codePoint))
            {
                case Character.CONTROL, Character.SURROGATE, Character.UNASSIGNED, Character.FORMAT,
                                Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
                default -> true;
            };
        }

        private static boolean validPrice(BigDecimal value)
        {
            return value != null && value.precision() <= 28 && value.scale() >= -12 && value.scale() <= 12;
        }
    }

    private record Contract(String portfolio, String symbol, LocalDate expiry, String right, BigDecimal strike,
                    String currency)
    {
        Contract(Position p)
        {
            this(p.portfolio(), p.symbol().toUpperCase(Locale.ROOT), p.expiry(), p.right(),
                            p.strike().stripTrailingZeros(), p.currency());
        }
    }

    public record Snapshot(LocalDate asOf, List<Position> positions)
    {
        public Snapshot
        {
            require(validDate(asOf) && !asOf.isAfter(LocalDate.now()));
            require(positions != null && positions.size() <= MAX_POSITIONS);

            var contracts = new HashSet<Contract>();
            for (var position : positions)
            {
                require(position != null && !position.expiry().isBefore(asOf));
                require(contracts.add(new Contract(position)));
            }
            positions = List.copyOf(positions);
        }
    }

    /**
     * Read the statement as reported, including historical references to
     * portfolios removed since import. Returns null if no statement exists.
     * New imports must still resolve every portfolio in parse and store.
     */
    public static Snapshot read(Client client)
    {
        var json = client.getProperty(PROPERTY);
        return json == null ? null : decode(json);
    }

    /**
     * Replaces the complete statement across all portfolios. An empty list
     * explicitly records that the broker reported no open short options.
     */
    public static void store(Client client, Snapshot data)
    {
        validatePortfolios(client, data);
        var json = export(data);
        var previous = client.getProperty(PROPERTY);
        if (json.equals(previous))
            return;

        // A portfolio referenced by an older statement may since have been
        // deleted. Only its as-of date matters when replacing that statement.
        require(previous == null || !data.asOf().isBefore(decode(previous).asOf()));
        ReserveLedger.recordStatement(client, data);
        client.setProperty(PROPERTY, json);
    }

    public static Snapshot parse(Client client, String json)
    {
        var data = decode(json);
        validatePortfolios(client, data);
        return data;
    }

    private static void validatePortfolios(Client client, Snapshot data)
    {
        require(data != null);
        var ids = new HashSet<String>();
        for (var portfolio : client.getPortfolios())
            require(ids.add(portfolio.getUUID()));
        for (var position : data.positions())
            require(ids.contains(position.portfolio()));
    }

    @SuppressWarnings("nls")
    public static String export(Snapshot data)
    {
        require(data != null);
        var root = new JsonObject();
        root.addProperty("asOf", data.asOf().toString());
        var array = new JsonArray();
        for (var p : data.positions())
        {
            var object = new JsonObject();
            object.addProperty("portfolio", p.portfolio());
            object.addProperty("symbol", p.symbol());
            object.addProperty("expiry", p.expiry().toString());
            object.addProperty("right", p.right());
            object.addProperty("strike", p.strike());
            object.addProperty("currency", p.currency());
            object.addProperty("quantity", p.quantity());
            object.addProperty("multiplier", p.multiplier());
            if (p.mark() != null)
                object.addProperty("mark", p.mark());
            array.add(object);
        }
        root.add("positions", array);
        var json = root.toString();
        require(json.length() <= MAX_JSON_LENGTH);
        return json;
    }

    /* package */ static Snapshot decode(String json)
    {
        require(json != null && json.length() <= MAX_JSON_LENGTH);
        try (var reader = new JsonReader(new StringReader(json)))
        {
            reader.setStrictness(Strictness.STRICT);
            reader.beginObject();
            LocalDate asOf = null;
            List<Position> positions = null;
            while (reader.hasNext())
            {
                switch (reader.nextName())
                {
                    case "asOf" -> //$NON-NLS-1$
                    {
                        require(asOf == null);
                        asOf = readDate(reader);
                    }
                    case "positions" -> //$NON-NLS-1$
                    {
                        require(positions == null);
                        positions = new ArrayList<>();
                        reader.beginArray();
                        while (reader.hasNext())
                        {
                            require(positions.size() < MAX_POSITIONS);
                            positions.add(readPosition(reader));
                        }
                        reader.endArray();
                    }
                    default -> throw new IllegalArgumentException();
                }
            }
            reader.endObject();
            require(reader.peek() == JsonToken.END_DOCUMENT);
            return new Snapshot(asOf, positions);
        }
        catch (IOException | IllegalStateException | DateTimeException e)
        {
            throw new IllegalArgumentException(e);
        }
    }

    @SuppressWarnings("nls")
    private static Position readPosition(JsonReader reader) throws IOException
    {
        reader.beginObject();
        var seen = new HashSet<String>();
        String portfolio = null;
        String symbol = null;
        LocalDate expiry = null;
        String right = null;
        BigDecimal strike = null;
        String currency = null;
        int quantity = 0;
        int multiplier = 0;
        BigDecimal mark = null;
        while (reader.hasNext())
        {
            var name = reader.nextName();
            require(seen.add(name));
            switch (name)
            {
                case "portfolio" -> portfolio = token(reader, JsonToken.STRING);
                case "symbol" -> symbol = token(reader, JsonToken.STRING);
                case "expiry" -> expiry = readDate(reader);
                case "right" -> right = token(reader, JsonToken.STRING);
                case "strike" -> strike = new BigDecimal(token(reader, JsonToken.NUMBER));
                case "currency" -> currency = token(reader, JsonToken.STRING);
                case "quantity" -> quantity = Integer.parseInt(token(reader, JsonToken.NUMBER));
                case "multiplier" -> multiplier = Integer.parseInt(token(reader, JsonToken.NUMBER));
                case "mark" ->
                {
                    if (reader.peek() == JsonToken.NULL)
                        reader.nextNull();
                    else
                        mark = new BigDecimal(token(reader, JsonToken.NUMBER));
                }
                default -> throw new IllegalArgumentException();
            }
        }
        reader.endObject();
        return new Position(portfolio, symbol, expiry, right, strike, currency, quantity, multiplier, mark);
    }

    private static String token(JsonReader reader, JsonToken expected) throws IOException
    {
        require(reader.peek() == expected);
        return reader.nextString();
    }

    private static LocalDate readDate(JsonReader reader) throws IOException
    {
        var value = token(reader, JsonToken.STRING);
        require(value.length() == 10);
        return LocalDate.parse(value);
    }

    private static boolean validDate(LocalDate date)
    {
        return date != null && date.getYear() > 0 && date.getYear() <= 9999;
    }

    private static void require(boolean valid)
    {
        if (!valid)
            throw new IllegalArgumentException();
    }
}
