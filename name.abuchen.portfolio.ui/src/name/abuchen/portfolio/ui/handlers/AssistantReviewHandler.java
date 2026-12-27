package name.abuchen.portfolio.ui.handlers;

import java.util.List;

import jakarta.inject.Named;

import org.eclipse.e4.core.di.annotations.CanExecute;
import org.eclipse.e4.core.di.annotations.Execute;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.services.IServiceConstants;
import org.eclipse.swt.widgets.Shell;

import name.abuchen.portfolio.datatransfer.scalable.ScalableData.Report;
import name.abuchen.portfolio.datatransfer.scalable.ScalableImport.Row;

public final class AssistantReviewHandler
{
    @CanExecute
    public boolean isVisible(@Named(IServiceConstants.ACTIVE_PART) MPart part)
    {
        return MenuHelper.isClientPartActive(part);
    }

    @Execute
    public void execute(@Named(IServiceConstants.ACTIVE_PART) MPart part,
                    @Named(IServiceConstants.ACTIVE_SHELL) Shell shell)
    {
        MenuHelper.getActiveClientInput(part).ifPresent(input -> new AssistantReviewDialog(shell, input.getClient()).open());
    }

    static void openScalable(Shell parent, Report data, ScalableBalances balances, List<Row> rows)
    {
        new AssistantReviewDialog(parent, AssistantReview.scalable(data, balances, rows)).open();
    }
}
