(() => {
  const panel = document.querySelector('.period-comparison');
  if (!panel) return;

  const form = panel.querySelector('form');
  const status = panel.querySelector('.comparison-status');
  const results = panel.querySelector('.comparison-results');
  const from = form.elements.namedItem('from');
  const to = form.elements.namedItem('to');
  const monthParts = new Intl.DateTimeFormat('en-IN', { timeZone: 'Asia/Kolkata', year: 'numeric', month: 'numeric' })
    .formatToParts(new Date());
  const year = Number(monthParts.find(part => part.type === 'year').value);
  const currentMonth = Number(monthParts.find(part => part.type === 'month').value);

  function monthValue(monthsAgo) {
    const date = new Date(Date.UTC(year, currentMonth - 1 - monthsAgo, 1));
    return date.toISOString().slice(0, 7);
  }

  window.ComparisonPeriods = {
    limitMonthlySelects(monthId, yearId) {
      const month = monthId && document.getElementById(monthId);
      const yearSelect = document.getElementById(yearId);
      if (!yearSelect) return;
      for (const option of yearSelect.options) option.disabled = Number(option.value) > year;
      if (!Array.from(yearSelect.options).some(option => Number(option.value) === year)) {
        yearSelect.prepend(new Option(String(year), String(year)));
      }
      if (yearSelect.selectedOptions[0]?.disabled) yearSelect.value = String(year);
      if (!month) return;

      const limitMonths = () => {
        const limit = Number(yearSelect.value) === year ? currentMonth : 12;
        for (const option of month.options) option.disabled = Number(option.value) > limit;
        if (month.selectedOptions[0]?.disabled) month.value = String(limit);
      };
      yearSelect.addEventListener('change', limitMonths);
      limitMonths();
    }
  };

  from.value = monthValue(2);
  to.value = monthValue(0);
  from.max = to.max = monthValue(0);
  const presets = panel.querySelectorAll('[data-period]');

  const lines = [
    ['Savings collected', 'SAVINGS'],
    ['Loan principal repaid', 'PRINCIPAL'],
    ['Loan interest received', 'INTEREST'],
    ['Penalties received', 'PENALTIES'],
    ['Other income', 'OTHER_INCOME'],
    ['Expenses', 'EXPENSES'],
    ['Loans disbursed', 'LOANS_DISBURSED'],
    ['Refunds', 'REFUNDS'],
    ['Bank withdrawals', 'WITHDRAWALS']
  ];

  function periodLabel(value) {
    return new Intl.DateTimeFormat(document.documentElement.lang || 'en-IN', {
      year: 'numeric', month: 'short', ...(value.length === 10 ? {day: 'numeric'} : {}), timeZone: 'UTC'
    }).format(new Date((value.length === 10 ? value : value + '-01') + 'T00:00:00Z'));
  }

  function addTable(title, headers, rows) {
    const region = document.createElement('div');
    region.className = 'table-responsive comparison-table-region';
    region.tabIndex = 0;
    region.setAttribute('role', 'region');
    region.setAttribute('aria-label', title);
    const table = document.createElement('table');
    table.className = 'data-table comparison-table';
    if (headers.length > 2) table.classList.add('comparison-wide');
    table.createCaption().textContent = title;
    const header = table.createTHead().insertRow();
    headers.forEach(label => {
      const cell = document.createElement('th');
      cell.scope = 'col';
      cell.textContent = label;
      header.append(cell);
    });
    const body = table.createTBody();
    rows.forEach(([label, ...amounts]) => {
      const row = body.insertRow();
      const heading = document.createElement('th');
      heading.scope = 'row';
      heading.textContent = label;
      row.append(heading);
      amounts.forEach(amount => {
        row.insertCell().textContent = amount == null ? '—' : Common.formatIndianCurrency(amount);
      });
    });
    region.append(table);
    results.append(region);
  }

  let revision = 0;
  function clearComparison() {
    revision++;
    results.replaceChildren();
    results.hidden = true;
    status.textContent = '';
  }
  form.addEventListener('input', clearComparison);
  window.addEventListener('groupChanged', clearComparison);

  presets.forEach(button => button.addEventListener('click', () => {
    const period = button.dataset.period;
    presets.forEach(choice => choice.setAttribute('aria-pressed', String(choice === button)));
    form.hidden = period !== 'custom';
    if (period === 'custom') {
      clearComparison();
      from.focus();
      return;
    }
    const query = period === 'weekly' ? {weekly: 'true'} : {from: monthValue(Number(period) - 1), to: monthValue(0)};
    void loadComparison(new URLSearchParams(query));
  }));

  form.addEventListener('submit', event => {
    event.preventDefault();
    clearComparison();
    if (from.value > to.value) {
      status.textContent = 'Choose a start month on or before the end month.';
      return;
    }
    void loadComparison(new URLSearchParams({from: from.value, to: to.value}));
  });

  async function loadComparison(query) {
    clearComparison();
    const requested = revision;
    const daily = query.has('weekly');
    const admin = panel.dataset.periodScope === 'admin';
    const groupId = admin ? Common.getSelectedGroupId() : null;
    if (admin && (!groupId || groupId === 'ALL')) {
      status.textContent = 'Choose a group first.';
      return;
    }
    if (admin) query.set('groupId', groupId);
    status.textContent = 'Loading comparison…';
    try {
      const endpoint = admin ? '/admin/reports/period-comparison' : '/me/report/period-comparison';
      const report = await api.request(endpoint + '?' + query);
      if (requested !== revision) return;
      addTable('Cash balance for the selected period', ['Item', 'Amount'], [
        ['Opening cash balance', report.opening],
        ...lines.slice(0, 5).map(([label, key]) => [label, report.totals[key] ?? 0]),
        ['Total cash in', report.inflow],
        ...lines.slice(5).map(([label, key]) => [label, report.totals[key] ?? 0]),
        ['Total cash out', report.outflow],
        ['Closing cash balance', report.closing]
      ]);
      addTable((daily ? 'Daily cash comparison' : 'Monthly cash comparison'), [daily ? 'Day' : 'Month', 'Opening', 'Cash in', 'Cash out', 'Closing'],
        report.months.map(month => [periodLabel(month.month), month.opening, month.inflow, month.outflow, month.closing]));
      addTable((daily ? 'Daily income comparison' : 'Monthly income comparison'), [daily ? 'Day' : 'Month', 'Interest', 'Penalties', 'Other income', 'Total income', daily ? 'Change vs prior day' : 'Change vs prior month'],
        report.months.map(month => [periodLabel(month.month), month.interest, month.penalties, month.otherIncome, month.income, month.incomeChange]));
      results.hidden = false;
      status.textContent = periodLabel(report.from) + ' to ' + periodLabel(report.to);
    } catch (error) {
      if (requested === revision) status.textContent = error.message || 'Unable to load the comparison.';
    }
  }
})();
