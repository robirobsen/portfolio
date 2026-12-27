package name.abuchen.portfolio.ui.views;

import static org.junit.Assert.assertEquals;

import java.util.UUID;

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
}
