package name.abuchen.portfolio.ui.views.actions;

import org.eclipse.jface.action.Action;

import name.abuchen.portfolio.model.AccountTransaction;
import name.abuchen.portfolio.model.AccountTransaction.Type;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.TransactionPair;

public class RevertReserveAction extends Action
{
    private final Client client;
    private final AccountTransaction transaction;

    public RevertReserveAction(Client client, TransactionPair<AccountTransaction> pair)
    {
        this.client = client;
        this.transaction = pair.getTransaction();
    }

    public static boolean canRevert(AccountTransaction transaction)
    {
        return transaction.getType().isReserve() && transaction.getSecurity() == null && transaction.getShares() == 0
                        && transaction.getCrossEntry() == null && transaction.getUnits().findAny().isEmpty();
    }

    @Override
    public void run()
    {
        if (!canRevert(transaction))
            throw new IllegalArgumentException();

        transaction.setType(transaction.getType().isCredit() ? Type.RESERVE_BUILD : Type.RESERVE_RELEASE);
        client.markDirty();
    }
}
