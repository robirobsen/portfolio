package name.abuchen.portfolio.ui.views;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import java.time.LocalDate;
import java.util.List;

import org.junit.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.Portfolio;
import name.abuchen.portfolio.model.ReserveLedger;

@SuppressWarnings("nls")
public class ReservePlanDialogTest
{
    private final LocalDate first = LocalDate.of(2022, 1, 3);
    private final Client client = new Client();
    private final Portfolio a = new Portfolio("A");
    private final Portfolio b = new Portfolio("B");
    private final Account cash = new Account("Cash");

    public ReservePlanDialogTest()
    {
        client.addAccount(cash);
        client.addPortfolio(a);
        client.addPortfolio(b);
        DerivativeLedger.store(client, new DerivativeLedger.Snapshot(first, List.of()));
        ReserveLedger.configure(client, a.getUUID(), List.of(cash.getUUID()), "EUR", first);
    }

    @Test
    public void assignmentsAreExclusiveOnTheSelectedDate()
    {
        var plans = ReserveLedger.plans(client);
        assertNull(ReservePlanDialog.assignedTo(plans, b.getUUID(), cash.getUUID(), first.minusDays(1)));
        assertNull(ReservePlanDialog.assignedTo(plans, a.getUUID(), cash.getUUID(), first));
        assertEquals(a.getUUID(), ReservePlanDialog.assignedTo(plans, b.getUUID(), cash.getUUID(), first));
    }

    @Test
    public void showInactiveAccountsOnlyWhileAlreadyInUse()
    {
        var inactive = new Account("Inactive");
        inactive.setRetired(true);
        client.addAccount(inactive);
        cash.setRetired(true);
        assertEquals(List.of(cash), ReservePlanDialog.availableAccounts(client, ReserveLedger.read(client)));
        assertEquals(List.of(), ReservePlanDialog.availableAccounts(client, null));
    }
}
