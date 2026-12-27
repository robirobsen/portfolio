package name.abuchen.portfolio.ui.views;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.ProgressMonitorDialog;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import name.abuchen.portfolio.datatransfer.ibflex.IBFlexDownload;
import name.abuchen.portfolio.ui.Messages;

/** One report for one explicitly selected portfolio. Never persist Flex credentials. */
final class IBOptionDialog extends Dialog
{
    private final Map<String, String> portfolios;
    private String selected;
    private Text token;
    private Text query;
    private Button web;
    private String access;
    private String queryId;

    IBOptionDialog(Shell parent, Map<String, String> portfolios, String selected)
    {
        super(parent);
        this.portfolios = portfolios;
        this.selected = selected;
    }

    String portfolio()
    {
        return selected;
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(Messages.DerivativeIBImport);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        var body = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.swtDefaults().numColumns(2).margins(14, 14).applyTo(body);
        var notice = new Label(body, SWT.WRAP);
        notice.setText(Messages.DerivativeIBReplace);
        GridDataFactory.fillDefaults().span(2, 1).hint(445, SWT.DEFAULT).applyTo(notice);

        new Label(body, SWT.NONE).setText(Messages.ColumnPortfolio);
        var target = new Combo(body, SWT.DROP_DOWN | SWT.READ_ONLY);
        GridDataFactory.fillDefaults().grab(true, false).applyTo(target);
        var ids = List.copyOf(portfolios.keySet());
        target.setItems(portfolios.values().toArray(String[]::new));
        if (selected != null)
            target.select(ids.indexOf(selected));
        target.addListener(SWT.Selection, e -> {
            selected = ids.get(target.getSelectionIndex());
            token.setText(""); //$NON-NLS-1$
            query.setText(configuredQuery(selected));
            validate();
        });

        var file = new Button(body, SWT.RADIO);
        file.setText(Messages.LabelPickFile + " (" + Messages.DerivativeIBSource + ")"); //$NON-NLS-1$ //$NON-NLS-2$
        file.setSelection(true);
        GridDataFactory.fillDefaults().span(2, 1).applyTo(file);
        web = new Button(body, SWT.RADIO);
        web.setText(Messages.DerivativeIBService);
        GridDataFactory.fillDefaults().span(2, 1).applyTo(web);

        new Label(body, SWT.NONE).setText(Messages.DerivativeIBQuery);
        query = new Text(body, SWT.BORDER);
        query.setText(configuredQuery(selected));
        new Label(body, SWT.NONE).setText(Messages.DerivativeIBToken);
        token = new Text(body, SWT.BORDER | SWT.PASSWORD);
        for (var field : List.of(query, token))
        {
            GridDataFactory.fillDefaults().grab(true, false).applyTo(field);
            field.setEnabled(false);
            field.addListener(SWT.Modify, e -> validate());
        }
        web.addListener(SWT.Selection, e -> {
            token.setEnabled(web.getSelection());
            query.setEnabled(web.getSelection());
            validate();
        });
        return body;
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent)
    {
        super.createButtonsForButtonBar(parent);
        validate();
    }

    @SuppressWarnings("nls")
    static String configuredQuery(String portfolio)
    {
        if (portfolio == null || !portfolio.matches("[0-9a-fA-F-]{36}"))
            return "";
        String id = System.getProperty("portfolio.ibkr.query." + portfolio, "");
        return id.matches("[0-9]{1,30}") ? id : "";
    }

    private void validate()
    {
        getButton(IDialogConstants.OK_ID).setEnabled(selected != null
                        && (!web.getSelection() || (!token.getText().isBlank() && query.getText().strip().matches("[0-9]{1,30}")))); //$NON-NLS-1$
    }

    @Override
    protected void okPressed()
    {
        if (web.getSelection())
        {
            access = token.getText().strip();
            queryId = query.getText().strip();
        }
        super.okPressed();
    }

    byte[] read(Shell shell) throws IOException, InvocationTargetException, InterruptedException
    {
        if (access == null)
        {
            var choose = new FileDialog(shell, SWT.OPEN);
            choose.setText(Messages.DerivativeIBImport);
            choose.setFilterExtensions(new String[] { "*.xml;*.csv;*.XML;*.CSV", "*" }); //$NON-NLS-1$ //$NON-NLS-2$
            var path = choose.open();
            if (path == null)
                return null;
            var file = Path.of(path);
            if (!Files.isRegularFile(file) || Files.size(file) > 32L * 1024 * 1024)
                throw new IOException();
            try (var input = Files.newInputStream(file))
            {
                return input.readNBytes(32 * 1024 * 1024 + 1);
            }
        }

        try
        {
            var data = new AtomicReference<byte[]>();
            new ProgressMonitorDialog(shell).run(true, true, monitor -> {
                monitor.beginTask(Messages.DerivativeIBImport, -1);
                try
                {
                    data.set(IBFlexDownload.download(access, queryId, monitor::isCanceled));
                    if (monitor.isCanceled())
                        throw new InterruptedException();
                }
                catch (IOException | IllegalArgumentException e)
                {
                    throw new InvocationTargetException(new IOException());
                }
                finally
                {
                    monitor.done();
                }
            });
            return data.get();
        }
        finally
        {
            access = null;
            queryId = null;
        }
    }
}
