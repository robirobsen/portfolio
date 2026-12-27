package name.abuchen.portfolio.ui.dialogs.transactions;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.Transaction.Unit;
import name.abuchen.portfolio.model.TransactionPair;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.ui.util.viewers.TransactionTypeEditingSupport;
import name.abuchen.portfolio.ui.views.actions.RevertReserveAction;

public class ReserveTransactionTest
{
    @Test
    public void createEditAndReverseReserveMovements()
    {
        for (var type : new Type[] { Type.RESERVE_BUILD, Type.RESERVE_RELEASE })
        {
            var client = new Client();
            var account = new Account();
            client.addAccount(account);
            var model = new AccountTransactionModel(client, type);
            assertFalse(model.supportsSecurity());
            assertFalse(model.supportsShares());
            assertFalse(model.supportsFees());
            assertFalse(model.supportsTaxUnits());
            model.setAccount(account);
            model.setFxGrossAmount(3500);
            model.setNote("Reserve"); //$NON-NLS-1$
            assertTrue(model.getCalculationStatus().isOK());
            model.applyChanges();

            var tx = account.getTransactions().getFirst();
            assertEquals(type, tx.getType());
            assertEquals(3500, tx.getAmount());
            var editor = new AccountTransactionModel(client, tx.getType());
            editor.setSource(account, tx);
            editor.setTotal(3600);
            editor.applyChanges();
            assertEquals(1, account.getTransactions().size());
            assertSame(tx, account.getTransactions().getFirst());
            assertEquals(3600, tx.getAmount());

            var pair = new TransactionPair<>(account, tx);
            assertTrue(new TransactionTypeEditingSupport(client).canEdit(pair));
            var action = new RevertReserveAction(client, pair);
            action.run();
            assertEquals(type == Type.RESERVE_BUILD ? Type.RESERVE_RELEASE : Type.RESERVE_BUILD, tx.getType());
            action.run();
            assertEquals(type, tx.getType());
            assertEquals(3600, tx.getAmount());
            assertEquals("Reserve", tx.getNote()); //$NON-NLS-1$
        }
    }

    @Test
    public void rejectInterestAndMalformedReserveEntries()
    {
        var client = new Client();
        var account = new Account();
        client.addAccount(account);
        var tx = new AccountTransaction(Type.RESERVE_BUILD);
        tx.setCurrencyCode(CurrencyUnit.EUR);
        tx.addUnit(new Unit(Unit.Type.TAX, Money.of(CurrencyUnit.EUR, 100)));
        assertFalse(new TransactionTypeEditingSupport(client).canEdit(tx));
        var action = new RevertReserveAction(client, new TransactionPair<>(account, tx));
        assertThrows(IllegalArgumentException.class, action::run);
        assertEquals(Type.RESERVE_BUILD, tx.getType());
        assertFalse(RevertReserveAction.canRevert(new AccountTransaction(Type.INTEREST_CHARGE)));
        assertFalse(RevertReserveAction.canRevert(new AccountTransaction(Type.OPTION_PREMIUM)));
    }
}
