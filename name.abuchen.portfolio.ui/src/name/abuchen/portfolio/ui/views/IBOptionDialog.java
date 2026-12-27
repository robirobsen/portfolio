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
import org.eclipse.jface.preference.IPreferenceStore;
import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Text;

import name.abuchen.portfolio.datatransfer.ibflex.IBActivity;
import name.abuchen.portfolio.datatransfer.ibflex.IBFlexDownload;
import name.abuchen.portfolio.datatransfer.ibflex.IBOptionPositions;
import name.abuchen.portfolio.ui.Messages;

/** One report for one explicitly selected portfolio and query. */
final class IBOptionDialog extends Dialog
{
    private final Map<String, String> portfolios;
    private final IPreferenceStore activitySettings;
    private Button automatic;
    private boolean automaticSelected;
    private Button reuse;
    private String reuseQuery;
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
        this(parent, portfolios, selected, null);
    }

    IBOptionDialog(Shell parent, Map<String, String> portfolios, String selected, IPreferenceStore activitySettings)
    {
        super(parent);
        this.activitySettings = activitySettings;
        this.portfolios = portfolios;
        this.selected = selected;
    }

    boolean automatic()
    {
        return automaticSelected;
    }

    @SuppressWarnings("nls")
    private String defaultQuery()
    {
        if (activitySettings == null)
            return configuredQuery(selected);
        if (selected == null)
            return "";
        String key = "portfolio.ibkr.activity." + selected;
        String id = activitySettings.getString(key);
        if (id.isEmpty())
            id = System.getProperty(key, "");
        return id.matches("[0-9]{1,30}") ? id : "";
    }

    String portfolio()
    {
        return selected;
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(activitySettings == null ? Messages.DerivativeIBImport : Messages.IBSyncTitle);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        var body = (Composite) super.createDialogArea(parent);
        GridLayoutFactory.swtDefaults().numColumns(2).margins(14, 14).applyTo(body);
        var notice = new Label(body, SWT.WRAP);
        notice.setText(activitySettings == null ? Messages.DerivativeIBReplace : Messages.IBSyncHint);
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
            String configured = defaultQuery();
            if (configured.equals(query.getText()))
                resetCredentials();
            else
                query.setText(configured);
        });

        var file = new Button(body, SWT.RADIO);
        file.setText(Messages.LabelPickFile + (activitySettings == null ? " (" + Messages.DerivativeIBSource + ")" //$NON-NLS-1$ //$NON-NLS-2$
                        : " (Flex XML)")); //$NON-NLS-1$
        file.setSelection(activitySettings == null);
        GridDataFactory.fillDefaults().span(2, 1).applyTo(file);
        web = new Button(body, SWT.RADIO);
        web.setText(Messages.DerivativeIBService);
        web.setSelection(activitySettings != null);
        GridDataFactory.fillDefaults().span(2, 1).applyTo(web);

        new Label(body, SWT.NONE).setText(Messages.DerivativeIBQuery);
        query = new Text(body, SWT.BORDER);
        query.setText(defaultQuery());
        new Label(body, SWT.NONE).setText(Messages.DerivativeIBToken);
        token = new Text(body, SWT.BORDER | SWT.PASSWORD);
        for (var field : List.of(query, token))
        {
            GridDataFactory.fillDefaults().grab(true, false).applyTo(field);
            field.setEnabled(web.getSelection());
        }
        if (IBFlexKeychain.supported())
        {
            useKeychain = option(body, Messages.IBFlexKeychainUse);
            if (activitySettings != null)
            {
                reuse = option(body, Messages.IBSyncLink);
                reuse.addListener(SWT.Selection, e -> {
                    token.setText(""); //$NON-NLS-1$
                    validate();
                });
            }
            saveKeychain = option(body, Messages.IBFlexKeychainSave);
            useKeychain.setVisible(web.getSelection());
            saveKeychain.setVisible(web.getSelection());
            useKeychain.addListener(SWT.Selection, e -> {
                saveKeychain.setSelection(false);
                token.setText(""); //$NON-NLS-1$
                validate();
            });
        }
        if (activitySettings != null)
        {
            automatic = option(body, Messages.IBSyncAuto);
            automatic.setVisible(true);
            var hint = new Label(body, SWT.WRAP);
            hint.setText(Messages.IBSyncAutoHint);
            GridDataFactory.fillDefaults().span(2, 1).hint(445, SWT.DEFAULT).applyTo(hint);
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
        resetCredentials();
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
            if (reuse != null)
            {
                String original = configuredQuery(selected);
                boolean canReuse = !stored && web.getSelection() && validTarget() && !original.isEmpty()
                                && !original.equals(query.getText().strip()) && IBFlexKeychain.contains(selected, original);
                reuse.setSelection(false);
                reuse.setVisible(canReuse);
                reuse.setEnabled(canReuse);
            }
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
        boolean linked = reuse != null && reuse.getSelection();
        token.setEnabled(web.getSelection() && !useStored() && !linked);
        if (saveKeychain != null)
            saveKeychain.setEnabled(web.getSelection() && validTarget() && !useStored());
        boolean ready = web.getSelection() ? validTarget() && (useStored() || linked || !token.getText().isBlank())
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
            reuseQuery = reuse != null && reuse.getSelection() ? configuredQuery(selected) : null;
            access = useStored() || reuseQuery != null ? null : token.getText().strip();
            remember = !useStored() && saveKeychain != null && saveKeychain.getSelection();
            queryId = query.getText().strip();
        }
        automaticSelected = automatic != null && automatic.getSelection();
        super.okPressed();
    }

    byte[] read(Shell shell) throws IOException, InvocationTargetException, InterruptedException
    {
        if (queryId == null)
        {
            var choose = new FileDialog(shell, SWT.OPEN);
            choose.setText(activitySettings == null ? Messages.DerivativeIBImport : Messages.IBSyncTitle);
            choose.setFilterExtensions(activitySettings == null ? new String[] { "*.xml;*.csv;*.XML;*.CSV", "*" } //$NON-NLS-1$ //$NON-NLS-2$
                            : new String[] { "*.xml;*.XML" }); //$NON-NLS-1$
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
                    data.set(new FlexAccess().fetch(selected, queryId, access, remember, monitor::isCanceled,
                                    activitySettings != null, reuseQuery));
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
            if (activitySettings != null && result.bytes() != null)
                activitySettings.setValue("portfolio.ibkr.activity." + selected, queryId); //$NON-NLS-1$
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
            return fetch(portfolio, query, supplied, remember, cancelled, false, null);
        }

        Result fetch(String portfolio, String query, String supplied, boolean remember, BooleanSupplier cancelled,
                        boolean activity, String authorizedSource) throws IOException, InterruptedException
        {
            if (cancelled.getAsBoolean())
                throw new InterruptedException();

            String credential = supplied;
            if (credential == null)
            {
                try
                {
                    credential = load(portfolio, authorizedSource == null ? query : authorizedSource);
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
            if (activity)
            {
                if (!IBActivity.parse(bytes).hasRequiredSections())
                    throw new IllegalArgumentException();
                IBOptionPositions.parse(bytes, portfolio);
            }
            if (remember && (supplied != null || authorizedSource != null))
            {
                if (!activity)
                    IBOptionPositions.parse(bytes, portfolio);
                if (cancelled.getAsBoolean())
                    throw new InterruptedException();
                try
                {
                    save(portfolio, query, credential);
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
