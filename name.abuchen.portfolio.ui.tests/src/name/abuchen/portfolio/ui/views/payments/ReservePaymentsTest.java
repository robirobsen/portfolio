package name.abuchen.portfolio.ui.views.payments;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.time.LocalDateTime;

import org.junit.Test;

import name.abuchen.portfolio.junit.TestCurrencyConverter;
import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.CostMethod;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.searchfilter.TransactionFilterCriteria;
import name.abuchen.portfolio.ui.views.payments.PaymentsViewModel.Mode;

public class ReservePaymentsTest
{
    @Test
    public void reserveMovementsAreSeparateFromIncomeAndSavings()
    {
        var client = new Client();
        client.setBaseCurrency(CurrencyUnit.EUR);
        var account = new Account();
        client.addAccount(account);
        var january = LocalDateTime.of(2023, 1, 10, 0, 0);
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 5000, null, Type.RESERVE_BUILD));
        account.addTransaction(new AccountTransaction(january.plusMonths(1), CurrencyUnit.EUR, 1800, null,
                        Type.RESERVE_RELEASE));
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 600, null, Type.INTEREST));
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 250, null, Type.INTEREST_CHARGE));
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 900, null, Type.OPTION_PREMIUM));
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 200, null, Type.OPTION_PREMIUM_CHARGE));
        account.addTransaction(new AccountTransaction(january, CurrencyUnit.EUR, 120, null, Type.FEES));

        var model = new PaymentsViewModel(new TestCurrencyConverter(), client);
        model.configure(2023, Mode.RESERVES, true, false, CostMethod.FIFO);
        assertEquals(Messages.ColumnAccount, Mode.RESERVES.getVehicleColumnLabel());
        assertEquals(2, model.getTransactions().size());
        assertEquals(1, model.getLines().size());
        assertSame(account, model.getLines().getFirst().getVehicle());
        assertEquals(-5000, model.getSum().getValue(0));
        assertEquals(1800, model.getSum().getValue(1));
        assertEquals(-3200, model.getSum().getSum());

        model.setUseGrossValue(false);
        assertEquals(-3200, model.getSum().getSum());
        model.setMode(Mode.INTEREST);
        assertEquals(350, model.getSum().getSum());
        model.setMode(Mode.OPTION_PREMIUMS);
        assertEquals(700, model.getSum().getSum());
        model.setMode(Mode.EARNINGS);
        assertEquals(1050, model.getSum().getSum());
        model.setMode(Mode.ALL);
        assertEquals(930, model.getSum().getSum());
        model.setMode(Mode.SAVING);
        assertEquals(0, model.getSum().getSum());
    }

    @Test
    public void transactionFiltersIdentifyOnlyTheirOwnDirection()
    {
        for (var type : Type.values())
        {
            var tx = new AccountTransaction(type);
            assertEquals(type == Type.RESERVE_BUILD, TransactionFilterCriteria.RESERVE_BUILD.matches(tx));
            assertEquals(type == Type.RESERVE_RELEASE, TransactionFilterCriteria.RESERVE_RELEASE.matches(tx));
            assertEquals(type.isReserve(), TransactionFilterCriteria.RESERVES.matches(tx));
            if (type.isReserve())
            {
                assertTrue(Mode.RESERVES.isAccountTxIncluded(tx));
                assertFalse(TransactionFilterCriteria.INTEREST.matches(tx));
                assertFalse(TransactionFilterCriteria.OPTION_PREMIUMS.matches(tx));
                assertFalse(TransactionFilterCriteria.SECURITY_TRANSACTIONS.matches(tx));
            }
        }
    }
}
