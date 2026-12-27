package name.abuchen.portfolio.datatransfer.ibflex;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.Test;

@SuppressWarnings("nls")
public class IBFlexDownloadTest
{
    private static final String REQUEST = """
                    <FlexStatementResponse><Status>Success</Status><ReferenceCode>123</ReferenceCode>
                    <url>https://unrelated.invalid/</url></FlexStatementResponse>
                    """;
    private static final String WAIT = """
                    <FlexStatementResponse><Status>Warn</Status><ErrorCode>1019</ErrorCode></FlexStatementResponse>
                    """;
    private static final String RESULT = """
                    <FlexQueryResponse type="AF"><FlexStatements count="1">
                    <FlexStatement accountId="EXAMPLE" toDate="20240301"><OpenPositions/>
                    </FlexStatement></FlexStatements></FlexQueryResponse>
                    """;

    private static final class Response extends HttpURLConnection
    {
        private final byte[] response;
        private boolean closed;
        private long size = -1;

        Response(URI uri, String xml) throws IOException
        {
            super(uri.toURL());
            response = xml.getBytes(StandardCharsets.UTF_8);
            responseCode = HTTP_OK;
        }

        @Override
        public void connect()
        {
            throw new AssertionError();
        }

        @Override
        public void disconnect()
        {
            closed = true;
        }

        @Override
        public boolean usingProxy()
        {
            return false;
        }

        @Override
        public int getResponseCode()
        {
            return responseCode;
        }

        @Override
        public long getContentLengthLong()
        {
            return size;
        }

        @Override
        public InputStream getInputStream()
        {
            return new ByteArrayInputStream(response);
        }

        void redirect()
        {
            responseCode = HTTP_MOVED_TEMP;
        }
    }

    private final List<Response> calls = new ArrayList<>();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private IBFlexDownload.Pause sleep = millis -> {
    };

    private byte[] get(String... replies) throws IOException, InterruptedException
    {
        return IBFlexDownload.download("example", "42", cancelled::get, uri -> {
            var response = new Response(uri, replies[calls.size()]);
            calls.add(response);
            return response;
        }, sleep);
    }

    @Test
    public void requestThenPollOnlyTheOfficialEndpoint() throws Exception
    {
        assertArrayEquals(RESULT.getBytes(StandardCharsets.UTF_8), get(REQUEST, WAIT, RESULT));
        assertEquals(3, calls.size());
        for (int i = 0; i < calls.size(); i++)
        {
            var response = calls.get(i);
            assertTrue(response.closed);
            assertFalse(response.getInstanceFollowRedirects());
            assertFalse(response.getUseCaches());
            assertTrue(response.getConnectTimeout() > 0 && response.getReadTimeout() > 0);
            var url = response.getURL();
            assertEquals("https", url.getProtocol());
            assertEquals("ndcdyn.interactivebrokers.com", url.getHost());
            assertEquals("/AccountManagement/FlexWebService/" + (i == 0 ? "SendRequest" : "GetStatement"),
                            url.getPath());
            assertEquals("t=example&q=" + (i == 0 ? "42" : "123") + "&v=3", url.getQuery());
        }
    }

    @Test
    public void cancelBeforeOrAfterSendingRequest()
    {
        cancelled.set(true);
        assertThrows(InterruptedException.class, () -> get(REQUEST));
        assertTrue(calls.isEmpty());
        cancelled.set(false);
        sleep = millis -> cancelled.set(true);
        assertThrows(InterruptedException.class, () -> get(REQUEST));
        assertEquals(1, calls.size());
    }

    @Test
    public void failureDoesNotRetryOrPropagatePrivateContent()
    {
        var failure = WAIT.replace("1019", "1015").replace("Warn", "Fail");
        var exception = assertThrows(IOException.class, () -> get(REQUEST, failure));
        assertEquals(2, calls.size());
        assertNull(exception.getCause());
        assertFalse(exception.getMessage().contains("1015"));
        var network = assertThrows(IOException.class,
                        () -> IBFlexDownload.download("private", "42", cancelled::get, uri -> {
                            throw new IOException(uri.toString());
                        }, sleep));
        assertFalse(network.getMessage().contains("private"));
        assertNull(network.getCause());
    }

    @Test
    public void pollingIsBounded()
    {
        assertThrows(IOException.class, () -> get(REQUEST, WAIT, WAIT, WAIT, WAIT, WAIT, WAIT, WAIT, WAIT, RESULT));
        assertEquals(9, calls.size());
    }

    @Test
    public void rejectRedirectAndOversizeResponse()
    {
        for (boolean redirect : List.of(true, false))
        {
            calls.clear();
            assertThrows(IOException.class, () -> IBFlexDownload.download("example", "42", cancelled::get, uri -> {
                var response = new Response(uri, calls.isEmpty() ? REQUEST : RESULT);
                if (!calls.isEmpty())
                {
                    if (redirect)
                        response.redirect();
                    else
                        response.size = 32L * 1024 * 1024 + 1;
                }
                calls.add(response);
                return response;
            }, sleep));
            assertEquals(2, calls.size());
            assertTrue(calls.getLast().closed);
        }
    }

    @Test
    public void rejectMalformedXmlUnexpectedReportsAndParameterInjection()
    {
        for (var reply : List.of("<!DOCTYPE FlexStatementResponse>" + REQUEST, REQUEST.replace("123", "1&amp;t=1"),
                        REQUEST.replace("123", ""), "<html/>", ""))
        {
            calls.clear();
            assertThrows(IOException.class, () -> get(reply));
            assertEquals(1, calls.size());
        }
        calls.clear();
        assertThrows(IOException.class, () -> get(REQUEST, "<!DOCTYPE FlexQueryResponse>" + RESULT));
        assertEquals(2, calls.size());
        assertThrows(IOException.class, () -> IBFlexDownload.download("example", "42&t=123", cancelled::get, uri -> {
            throw new AssertionError();
        }, sleep));
    }
}
