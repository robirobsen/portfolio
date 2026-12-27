package name.abuchen.portfolio.ui.views;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.eclipse.jface.dialogs.Dialog;
import org.eclipse.jface.dialogs.IDialogConstants;
import org.eclipse.jface.layout.GridDataFactory;
import org.eclipse.jface.layout.GridLayoutFactory;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Table;
import org.eclipse.swt.widgets.TableColumn;
import org.eclipse.swt.widgets.TableItem;

import name.abuchen.portfolio.model.Account;
import name.abuchen.portfolio.model.Client;
import name.abuchen.portfolio.model.DerivativeLedger;
import name.abuchen.portfolio.model.ReserveLedger;
import name.abuchen.portfolio.model.ReserveLedger.Plan;
import name.abuchen.portfolio.model.ReserveProjection;
import name.abuchen.portfolio.money.CurrencyUnit;
import name.abuchen.portfolio.money.ExchangeRateProviderFactory;
import name.abuchen.portfolio.money.Money;
import name.abuchen.portfolio.money.Values;
import name.abuchen.portfolio.ui.Messages;
import name.abuchen.portfolio.ui.util.DatePicker;

final class ReservePlanDialog extends Dialog
{
    private final Client client;
    private final ExchangeRateProviderFactory rates;
    private final List<String> ids;
    private final Map<String, String> portfolios;
    private String selected;
    private Combo portfolio;
    private Combo currency;
    private DatePicker effective;
    private Table accounts;
    private Label status;

    ReservePlanDialog(Shell parent, Client client, String selected, ExchangeRateProviderFactory rates)
    {
        super(parent);
        this.client = client;
        this.rates = rates;
        this.selected = selected;
        portfolios = DerivativeView.portfolioNames(client);
        ids = List.copyOf(portfolios.keySet());
        setShellStyle(getShellStyle() | SWT.RESIZE);
    }

    String portfolio()
    {
        return selected;
    }

    @Override
    protected void configureShell(Shell shell)
    {
        super.configureShell(shell);
        shell.setText(Messages.DerivativeReserveConfigure);
    }

    @Override
    protected Control createDialogArea(Composite parent)
    {
        var container = (Composite) super.createDialogArea(parent);
        var body = new Composite(container, SWT.NONE);
        GridLayoutFactory.swtDefaults().numColumns(2).applyTo(body);
        GridDataFactory.fillDefaults().grab(true, true).applyTo(body);

        new Label(body, SWT.NONE).setText(Messages.ColumnPortfolio);
        portfolio = new Combo(body, SWT.DROP_DOWN | SWT.READ_ONLY);
        portfolio.setItems(portfolios.values().toArray(String[]::new));
        GridDataFactory.fillDefaults().grab(true, false).applyTo(portfolio);
        portfolio.addListener(SWT.Selection, event -> {
            selected = ids.get(portfolio.getSelectionIndex());
            load();
        });

        new Label(body, SWT.NONE).setText(Messages.ColumnCurrency);
        currency = new Combo(body, SWT.DROP_DOWN | SWT.READ_ONLY);
        currency.setItems(CurrencyUnit.getAvailableCurrencyUnits().stream().map(CurrencyUnit::getCurrencyCode).sorted()
                        .toArray(String[]::new));
        currency.addListener(SWT.Selection, event -> refresh());

        new Label(body, SWT.NONE).setText(Messages.DerivativeReserveEffective);
        effective = new DatePicker(body);
        effective.setSelection(LocalDate.now());
        effective.addSelectionListener(SelectionListener.widgetSelectedAdapter(event -> refresh()));

        var explanation = new Label(body, SWT.WRAP);
        explanation.setText(Messages.DerivativeReserveExclusive);
        GridDataFactory.fillDefaults().span(2, 1).grab(true, false).hint(530, SWT.DEFAULT).applyTo(explanation);

        accounts = new Table(body, SWT.CHECK | SWT.BORDER | SWT.FULL_SELECTION | SWT.V_SCROLL);
        accounts.setHeaderVisible(true);
        accounts.setLinesVisible(true);
        GridDataFactory.fillDefaults().span(2, 1).grab(true, true).hint(530, 220).applyTo(accounts);
        addColumn(Messages.ColumnAccount, 240);
        addColumn(Messages.ColumnCurrency, 90);
        addColumn(Messages.DerivativeReserveTaken, 180);
        accounts.addListener(SWT.Selection, event -> {
            if (event.detail == SWT.CHECK)
                refresh();
        });

        status = new Label(body, SWT.WRAP);
        GridDataFactory.fillDefaults().span(2, 1).grab(true, false).hint(530, SWT.DEFAULT).applyTo(status);
        return container;
    }

    private void addColumn(String name, int width)
    {
        var column = new TableColumn(accounts, SWT.LEFT);
        column.setText(name);
        column.pack();
        column.setWidth(Math.max(width, column.getWidth()));
    }

    @Override
    protected void createButtonsForButtonBar(Composite parent)
    {
        createButton(parent, IDialogConstants.OK_ID, Messages.LabelSave, true);
        createButton(parent, IDialogConstants.CANCEL_ID, IDialogConstants.CANCEL_LABEL, false);
        if (selected == null || !ids.contains(selected))
        {
            try
            {
                var current = ReserveLedger.read(client);
                selected = current == null ? null : current.portfolio();
            }
            catch (IllegalArgumentException ex)
            {
                setStatus(Messages.DerivativeReserveError, false);
                return;
            }
        }
        if (selected == null || !ids.contains(selected))
            selected = ids.isEmpty() ? null : ids.getFirst();
        if (selected == null)
        {
            setStatus(Messages.DerivativeReserveMissing, false);
            return;
        }
        portfolio.select(ids.indexOf(selected));
        load();
    }

    static List<Account> availableAccounts(Client client, Plan plan)
    {
        var result = new ArrayList<>(client.getActiveAccounts());
        if (plan != null)
            client.getAccounts().stream().filter(a -> a.isRetired() && plan.accounts().contains(a.getUUID()))
                            .forEach(result::add);
        return result;
    }

    private void load()
    {
        accounts.removeAll();
        effective.setSelection(LocalDate.now());
        try
        {
            var plans = ReserveLedger.plans(client);
            var plan = plans.stream().filter(p -> p.portfolio().equals(selected)).findFirst().orElse(null);
            currency.select(currency.indexOf(plan == null ? client.getBaseCurrency() : plan.currency()));
            var choices = availableAccounts(client, plan);
            for (var account : choices)
            {
                var item = new TableItem(accounts, SWT.NONE);
                item.setData(account.getUUID());
                var label = Objects.toString(account.getName(), ""); //$NON-NLS-1$
                if (label.isBlank() || choices.stream().filter(a -> label.equals(a.getName())).count() > 1)
                    item.setText(0, label + " (" + account.getUUID().substring(0, 8) + ")"); //$NON-NLS-1$ //$NON-NLS-2$
                else
                    item.setText(0, label);
                item.setText(1, account.getCurrencyCode());
                item.setChecked(plan != null && plan.accounts().contains(account.getUUID()));
            }
            refresh();
        }
        catch (IllegalArgumentException ex)
        {
            setStatus(Messages.DerivativeReserveError, false);
        }
    }

    static String assignedTo(List<Plan> plans, String selected, String account, LocalDate day)
    {
        return plans.stream().filter(p -> !p.portfolio().equals(selected) && p.accountsAt(day).contains(account))
                        .map(Plan::portfolio).findFirst().orElse(null);
    }

    private List<String> checkedAccounts()
    {
        return Arrays.stream(accounts.getItems()).filter(TableItem::getChecked).map(i -> (String) i.getData()).toList();
    }

    private void setStatus(String text, boolean valid)
    {
        getButton(OK).setEnabled(valid);
        status.setText(text);
        status.requestLayout();
    }

    private boolean refresh()
    {
        try
        {
            var plans = ReserveLedger.plans(client);
            var when = effective.getSelection();
            for (var item : accounts.getItems())
            {
                var owner = assignedTo(plans, selected, (String) item.getData(), when);
                item.setText(2, owner == null ? "" : portfolios.getOrDefault(owner, Messages.LabelUnknown)); //$NON-NLS-1$
                if (owner != null)
                    item.setChecked(false);
                item.setGrayed(owner != null);
            }

            var statement = DerivativeLedger.read(client, selected);
            if (statement == null)
            {
                setStatus(Messages.DerivativeReserveMissing, false);
                return false;
            }
            var preview = ReserveLedger.preview(client, selected, checkedAccounts(), currency.getText(), when);
            var result = ReserveProjection.calculate(client, preview, rates, LocalDate.now());
            if (result.stale() || result.rows().isEmpty())
            {
                setStatus(Messages.DerivativeReserveStale, false);
                return false;
            }

            var row = result.rows().getLast();
            var value = Money.of(preview.currencyAt(row.date()), row.balance());
            setStatus(Messages.DerivativeReserveRequired + "  " + Values.Money.format(value) + "  ·  " //$NON-NLS-1$ //$NON-NLS-2$
                            + Values.Date.format(row.date()), !plans.contains(preview));
            return !plans.contains(preview);
        }
        catch (IllegalArgumentException | ArithmeticException ex)
        {
            setStatus(Messages.DerivativeReserveInvalid, false);
            return false;
        }
    }

    @Override
    protected void okPressed()
    {
        if (!refresh())
            return;
        try
        {
            ReserveLedger.configure(client, selected, checkedAccounts(), currency.getText(), effective.getSelection());
            super.okPressed();
        }
        catch (IllegalArgumentException ex)
        {
            setStatus(Messages.DerivativeReserveInvalid, false);
        }
    }
}
