package name.abuchen.portfolio.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import org.junit.Test;

@SuppressWarnings("nls")
public class IBOptionDialogTest
{
    @Test
    public void onlyUseTheQueryConfiguredForTheSelectedPortfolio()
    {
        String id = UUID.randomUUID().toString();
        String key = "portfolio.ibkr.query." + id;
        try
        {
            System.setProperty(key, "12345");
            assertEquals("12345", IBOptionDialog.configuredQuery(id));
            assertEquals("", IBOptionDialog.configuredQuery(null));
            assertEquals("", IBOptionDialog.configuredQuery(UUID.randomUUID().toString()));
            System.setProperty(key, "not a query");
            assertEquals("", IBOptionDialog.configuredQuery(id));
        }
        finally
        {
            System.clearProperty(key);
        }
    }

    @Test
    public void keychainAccountSeparatesPortfoliosAndQueries()
    {
        String id = UUID.randomUUID().toString();
        String account = IBFlexKeychain.account(id, "12345");
        assertEquals(id + "/12345", account);
        assertFalse(account.equals(IBFlexKeychain.account(id, "12346")));
        assertFalse(account.equals(IBFlexKeychain.account(UUID.randomUUID().toString(), "12345")));
        assertThrows(IllegalArgumentException.class, () -> IBFlexKeychain.account(null, "12345"));
        assertThrows(IllegalArgumentException.class, () -> IBFlexKeychain.account("1-2-3-4-5", "12345"));
        assertThrows(IllegalArgumentException.class, () -> IBFlexKeychain.account(id, ""));
        assertThrows(IllegalArgumentException.class, () -> IBFlexKeychain.account(id, "12345/1"));
    }

    private static class FakeAccess extends IBOptionDialog.FlexAccess
    {
        private byte[] report = """
                        <FlexQueryResponse><FlexStatements><FlexStatement accountId="TEST" toDate="20251201">
                        <OpenPositions/></FlexStatement></FlexStatements></FlexQueryResponse>
                        """.getBytes(StandardCharsets.UTF_8);
        private String loadedQuery;
        private String savedQuery;
        private String savedValue;
        private boolean downloaded;
        private boolean saved;
        private boolean denied;

        @Override
        String load(String portfolio, String query) throws IOException
        {
            if (denied)
                throw new IOException();
            loadedQuery = query;
            return "stored";
        }

        @Override
        byte[] download(String value, String query, BooleanSupplier cancelled)
        {
            downloaded = true;
            return report;
        }

        @Override
        void save(String portfolio, String query, String value) throws IOException
        {
            if (denied)
                throw new IOException();
            assertTrue(downloaded);
            savedValue = value;
            savedQuery = query;
            saved = true;
        }
    }

    @Test
    public void onlyPersistManualCredentialsWithConsent() throws Exception
    {
        var access = new FakeAccess();
        String id = UUID.randomUUID().toString();
        assertSame(access.report, access.fetch(id, "12345", null, true, () -> false).bytes());
        assertFalse(access.saved);
        assertSame(access.report, access.fetch(id, "12345", "manual", false, () -> false).bytes());
        assertFalse(access.saved);
        assertFalse(access.fetch(id, "12345", "manual", true, () -> false).saveFailed());
        assertTrue(access.saved);
        assertEquals("manual", access.savedValue);
    }

    @Test
    public void skipSavingOnCancellationOrInvalidReport()
    {
        var access = new FakeAccess();
        String id = UUID.randomUUID().toString();
        assertThrows(InterruptedException.class,
                        () -> access.fetch(id, "12345", "manual", true, () -> access.downloaded));
        assertFalse(access.saved);
        access.report = new byte[0];
        assertThrows(IllegalArgumentException.class, () -> access.fetch(id, "12345", "manual", true, () -> false));
        assertFalse(access.saved);
    }

    @Test
    public void useExistingSecretOnlyForSelectedSourceAndRememberAfterCompleteActivityReport() throws Exception
    {
        var access = new FakeAccess();
        String id = UUID.randomUUID().toString();
        assertThrows(IllegalArgumentException.class,
                        () -> access.fetch(id, "23", null, true, () -> false, true, "12"));
        assertFalse(access.saved);
        access.report = """
                        <FlexQueryResponse><FlexStatements>
                        <FlexStatement accountId="TEST" fromDate="20251201" toDate="20251201">
                        <Trades/><CashTransactions/><OpenPositions/>
                        <CashReport><CashReportCurrency currency="USD" endingCash="0"/></CashReport>
                        </FlexStatement></FlexStatements></FlexQueryResponse>
                        """.getBytes(StandardCharsets.UTF_8);
        assertSame(access.report, access.fetch(id, "23", null, false, () -> false, true, "12").bytes());
        assertFalse(access.saved);
        assertSame(access.report, access.fetch(id, "23", null, true, () -> false, true, "12").bytes());
        assertEquals("12", access.loadedQuery);
        assertEquals("23", access.savedQuery);
        assertEquals("stored", access.savedValue);
    }

    @Test
    public void noDownloadOnDeniedReadAndKeepReportOnDeniedWrite() throws Exception
    {
        var access = new FakeAccess();
        access.denied = true;
        String id = UUID.randomUUID().toString();
        assertNull(access.fetch(id, "12345", null, false, () -> false).bytes());
        assertFalse(access.downloaded);
        var result = access.fetch(id, "12345", "manual", true, () -> false);
        assertTrue(result.saveFailed());
        assertSame(access.report, result.bytes());
    }
}
