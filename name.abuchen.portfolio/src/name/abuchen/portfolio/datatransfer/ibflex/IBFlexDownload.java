package name.abuchen.portfolio.datatransfer.ibflex;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/** One user-initiated v3 request for an Activity Flex XML statement. */
@SuppressWarnings("nls")
public final class IBFlexDownload
{
    private static final String BASE = "https://ndcdyn.interactivebrokers.com/AccountManagement/FlexWebService/";
    private static final int LIMIT = 32 * 1024 * 1024;

    private IBFlexDownload()
    {
    }

    @FunctionalInterface
    /* package */ interface Transport
    {
        HttpURLConnection open(URI uri) throws IOException;
    }

    @FunctionalInterface
    /* package */ interface Pause
    {
        void sleep(long millis) throws InterruptedException;
    }

    /** Blocks while IBKR prepares the report. Call off the display thread. */
    public static byte[] download(String token, String queryId, BooleanSupplier cancelled)
                    throws IOException, InterruptedException
    {
        return download(token, queryId, cancelled, uri -> (HttpURLConnection) uri.toURL().openConnection(),
                        Thread::sleep);
    }

    /* package */ static byte[] download(String token, String queryId, BooleanSupplier cancelled, Transport transport,
                    Pause pause) throws IOException, InterruptedException
    {
        try
        {
            require(token != null && token.matches("[a-zA-Z0-9._~-]{1,256}"));
            require(queryId != null && queryId.matches("[0-9]{1,30}"));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
            var request = new Request(transport, cancelled, deadline);
            var answer = xml(request.get("SendRequest", queryId, token, 64 * 1024));
            require("FlexStatementResponse".equals(answer.getTagName()) && "Success".equals(field(answer, "Status")));
            var code = field(answer, "ReferenceCode");
            require(code.matches("[0-9]{1,40}"));

            // The token belongs only on the documented endpoint, never on a URL supplied by the report.
            for (int attempt = 0; attempt < 8; attempt++)
            {
                for (int tick = 0; tick < (attempt == 0 ? 8 : 16); tick++)
                {
                    request.check();
                    pause.sleep(250);
                }
                var bytes = request.get("GetStatement", code, token, LIMIT);
                var result = xml(bytes);
                request.check();
                if ("FlexQueryResponse".equals(result.getTagName()))
                    return bytes;

                require("FlexStatementResponse".equals(result.getTagName())
                                && "1019".equals(field(result, "ErrorCode")));
            }
            throw new IOException();
        }
        catch (IOException | RuntimeException | SAXException | ParserConfigurationException e)
        {
            // HTTP and parser exceptions may contain a request URL with the token or private report fields.
            throw new IOException("IBKR Flex request failed");
        }
    }

    private record Request(Transport transport, BooleanSupplier cancelled, long deadline)
    {
        void check() throws InterruptedException, IOException
        {
            if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean())
                throw new InterruptedException();
            require(System.nanoTime() - deadline < 0);
        }

        byte[] get(String action, String id, String token, int limit) throws IOException, InterruptedException
        {
            check();
            var connection = transport.open(URI.create(BASE + action + "?t=" + token + "&q=" + id + "&v=3"));
            try
            {
                connection.setInstanceFollowRedirects(false);
                connection.setUseCaches(false);
                connection.setAllowUserInteraction(false);
                connection.setConnectTimeout(8_000);
                connection.setReadTimeout(10_000);
                connection.setRequestProperty("User-Agent", "PortfolioPerformance-RM/1.0");
                connection.setRequestProperty("Accept", "application/xml, text/xml");
                require(connection.getResponseCode() == HttpURLConnection.HTTP_OK);
                require(connection.getContentLengthLong() <= limit);
                try (var input = connection.getInputStream(); var output = new ByteArrayOutputStream())
                {
                    var buffer = new byte[16 * 1024];
                    while (true)
                    {
                        check();
                        int n = input.read(buffer);
                        if (n < 0)
                            break;
                        require(n <= limit - output.size());
                        output.write(buffer, 0, n);
                    }
                    return output.toByteArray();
                }
            }
            finally
            {
                connection.disconnect();
            }
        }
    }

    private static Element xml(byte[] bytes) throws ParserConfigurationException, SAXException, IOException
    {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        return builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
    }

    private static String field(Element root, String tag) throws IOException
    {
        var nodes = root.getElementsByTagName(tag);
        require(nodes.getLength() == 1 && nodes.item(0).getParentNode() == root);
        return nodes.item(0).getTextContent().strip();
    }

    private static void require(boolean valid) throws IOException
    {
        if (!valid)
            throw new IOException();
    }
}
