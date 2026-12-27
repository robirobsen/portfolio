package name.abuchen.portfolio.ui.views;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.dialogs.MessageDialog;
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
import name.abuchen.portfolio.datatransfer.ibflex.IBOptionPositions;
import name.abuchen.portfolio.ui.Messages;

/** One report for one explicitly selected portfolio and query. */
final class IBOptionDialog extends Dialog
{
    private final Map<String, String> portfolios;
    private String selected;
    private Text token;
    private Text query;
    private Button web;
    private Button useKeychain;
    private Button saveKeychain;
    private boolean remember;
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
            String configured = configuredQuery(selected);
            if (configured.equals(query.getText()))
                resetCredentials();
            else
                query.setText(configured);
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
        }
        if (IBFlexKeychain.supported())
        {
            useKeychain = option(body, Messages.IBFlexKeychainUse);
            saveKeychain = option(body, Messages.IBFlexKeychainSave);
            useKeychain.addListener(SWT.Selection, e -> {
                saveKeychain.setSelection(false);
                token.setText(""); //$NON-NLS-1$
                validate();
            });
        }
        token.addListener(SWT.Modify, e -> validate());
        query.addListener(SWT.Modify, e -> resetCredentials());
        web.addListener(SWT.Selection, e -> {
            query.setEnabled(web.getSelection());
            if (useKeychain != null)
            {
                useKeychain.setVisible(web.getSelection());
                saveKeychain.setVisible(web.getSelection());
            }
            resetCredentials();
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

    private Button option(Composite parent, String label)
    {
        var option = new Button(parent, SWT.CHECK);
        option.setText(label);
        GridDataFactory.fillDefaults().span(2, 1).applyTo(option);
        option.setVisible(false);
        return option;
    }

    private boolean validTarget()
    {
        return selected != null && portfolios.containsKey(selected) && query.getText().strip().matches("[0-9]{1,30}"); //$NON-NLS-1$
    }

    private void resetCredentials()
    {
        if (useKeychain != null)
        {
            boolean stored = web.getSelection() && validTarget()
                            && IBFlexKeychain.contains(selected, query.getText().strip());
            useKeychain.setEnabled(stored);
            useKeychain.setSelection(stored);
            saveKeychain.setSelection(false);
        }
        token.setText(""); //$NON-NLS-1$
        validate();
    }

    private boolean useStored()
    {
        return useKeychain != null && useKeychain.getSelection();
    }

    private void validate()
    {
        token.setEnabled(web.getSelection() && !useStored());
        if (saveKeychain != null)
            saveKeychain.setEnabled(web.getSelection() && validTarget() && !useStored());
        boolean ready = web.getSelection() ? validTarget() && (useStored() || !token.getText().isBlank())
                        : selected != null && portfolios.containsKey(selected);
        getButton(IDialogConstants.OK_ID).setEnabled(ready);
    }

    @Override
    protected void okPressed()
    {
        if (!getButton(IDialogConstants.OK_ID).isEnabled())
            return;
        if (web.getSelection())
        {
            access = useStored() ? null : token.getText().strip();
            remember = !useStored() && saveKeychain != null && saveKeychain.getSelection();
            queryId = query.getText().strip();
        }
        super.okPressed();
    }

    byte[] read(Shell shell) throws IOException, InvocationTargetException, InterruptedException
    {
        if (queryId == null)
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
            var data = new AtomicReference<Result>();
            new ProgressMonitorDialog(shell).run(true, true, monitor -> {
                monitor.beginTask(Messages.DerivativeIBImport, -1);
                try
                {
                    data.set(new FlexAccess().fetch(selected, queryId, access, remember, monitor::isCanceled));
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
            var result = data.get();
            if (result.bytes() == null)
                MessageDialog.openError(shell, Messages.DerivativeIBImport, Messages.IBFlexKeychainMissing);
            else if (result.saveFailed())
                MessageDialog.openWarning(shell, Messages.DerivativeIBImport, Messages.IBFlexKeychainFailed);
            return result.bytes();
        }
        finally
        {
            access = null;
            queryId = null;
            remember = false;
        }
    }

    record Result(byte[] bytes, boolean saveFailed)
    {
    }

    static class FlexAccess
    {
        Result fetch(String portfolio, String query, String supplied, boolean remember, BooleanSupplier cancelled)
                        throws IOException, InterruptedException
        {
            if (cancelled.getAsBoolean())
                throw new InterruptedException();

            String credential = supplied;
            if (credential == null)
            {
                try
                {
                    credential = load(portfolio, query);
                }
                catch (IOException e)
                {
                    return new Result(null, false);
                }
                if (credential == null || credential.isBlank())
                    return new Result(null, false);
            }
            if (cancelled.getAsBoolean())
                throw new InterruptedException();
            byte[] bytes = download(credential, query, cancelled);
            if (cancelled.getAsBoolean())
                throw new InterruptedException();
            if (remember && supplied != null)
            {
                IBOptionPositions.parse(bytes, portfolio);
                if (cancelled.getAsBoolean())
                    throw new InterruptedException();
                try
                {
                    save(portfolio, query, supplied);
                }
                catch (IOException e)
                {
                    return new Result(bytes, true);
                }
            }
            return new Result(bytes, false);
        }

        String load(String portfolio, String query) throws IOException
        {
            return IBFlexKeychain.load(portfolio, query);
        }

        void save(String portfolio, String query, String value) throws IOException
        {
            IBFlexKeychain.save(portfolio, query, value);
        }

        byte[] download(String value, String query, BooleanSupplier cancelled) throws IOException, InterruptedException
        {
            return IBFlexDownload.download(value, query, cancelled);
        }
    }
}
