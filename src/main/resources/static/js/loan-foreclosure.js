'use strict';

const fcText = typeof module !== 'undefined' ? require('./foreclosure-translations.js').foreclosureText : foreclosureText;
const fcLocales = { en: 'en-IN', mr: 'mr-IN', hi: 'hi-IN' };
const fcMoney = (value, lang = 'en') => new Intl.NumberFormat(fcLocales[lang], {
  style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2
}).format(value ?? 0);
const fcEscape = value => String(value ?? '—').replace(/[&<>"']/g, char =>
  ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' })[char]);
const fcMethods = {
  STANDARD_ACTUAL_365: 'Standard Bank Foreclosure',
  CUSTOM_MONTH_WISE: 'Custom Month-wise Foreclosure',
  CUSTOMIZE_FIXED_PRINCIPAL: 'Customize monthly foreclosure'
};
const fcPaymentMethods = { CASH: 'Cash', UPI: 'UPI', BANK_TRANSFER: 'Bank transfer', CHEQUE: 'Cheque' };
const fcRoles = { ADMIN: 'Administrator', SUPER_ADMIN: 'Super Administrator', PRESIDENT: 'President', SECRETARY: 'Secretary' };

function foreclosureStatement(quote, settlement, lang = 'en', history = settlement) {
  const customTranslations = {
    'Customize monthly foreclosure': 'loanCustomizeForeclosure',
    'Foreclosure breakdown': 'loanForeclosureBreakdown',
    'Current month interest': 'loanCurrentMonthInterest',
    'Remaining principal': 'loanRemainingPrincipal',
    'Next month interest': 'loanNextMonthInterest',
    'Total foreclosure amount': 'loanTotalForeclosure',
    'The due date has passed. Next month’s interest applies.': 'loanNextInterestApplied',
    'No additional month of interest is due.': 'loanNextInterestNotApplied'
  };
  const t = label => customTranslations[label] && typeof window !== 'undefined'
    ? window.i18n?.t(customTranslations[label], label) || label : fcText(label, lang);
  const custom = quote.method === 'CUSTOMIZE_FIXED_PRINCIPAL';
  const escape = fcEscape;
  const money = value => fcMoney(value, lang);
  const number = value => new Intl.NumberFormat(fcLocales[lang], { maximumFractionDigits: 8 }).format(value);
  const date = value => fcDate(value, lang);
  const actor = (name, role) => name + ' (' + t(fcRoles[role] || role) + ')';
  const section = (title, contents) => '<section class="fc-panel"><h2>' + escape(t(title)) + '</h2>' + contents + '</section>';
  const facts = rows => '<dl class="fc-facts">' + rows.map(([label, value]) =>
    '<div><dt>' + escape(t(label)) + '</dt><dd>' + escape(value) + '</dd></div>').join('') + '</dl>';
  const table = (headers, rows) => '<div class="fc-table" tabindex="0"><table><thead><tr>' +
    headers.map(h => '<th scope="col">' + escape(t(h)) + '</th>').join('') + '</tr></thead><tbody>' +
    rows.map(row => '<tr>' + row.map(v => '<td>' + escape(v) + '</td>').join('') + '</tr>').join('') +
    '</tbody></table></div>';
  const charge = quote.charge;
  const reversals = history?.reversals || [];
  const reversed = new Set(reversals.map(r => r.receiptReference));
  let output = '';
  if (settlement) {
    const statuses = { CONFIRMED: 'Confirmed', PARTIALLY_PAID: 'Partially paid', CLOSED: 'Closed' };
    const status = settlement.status === 'PARTIALLY_PAID' && reversals.length && !settlement.quoteToken
      ? 'Reopened after reversal' : statuses[settlement.status];
    output += section(settlement.status === 'CLOSED' ? 'Foreclosure receipt' : 'Confirmed foreclosure statement',
      facts([['Foreclosure reference', settlement.reference], ['Status', t(status)],
        ['Confirmed by', actor(settlement.confirmedBy, settlement.confirmedRole)],
        ['Confirmed at', fcTimestamp(settlement.confirmedAt, lang)], ['Received', money(settlement.amountReceived)],
        ['Remaining', money(settlement.remaining)], ['Closed at', fcTimestamp(settlement.closedAt, lang)]]));
  }
  output += section('Loan information', facts([
    ['Loan ID', quote.loanId], ['Member', quote.memberName], ['Group', quote.groupName],
    ['Original principal', money(quote.originalPrincipal)], ['Disbursement', date(quote.disbursementDate)],
    ['Start date', date(quote.startDate)], ...(!custom ? [['Tenure', number(quote.tenure) + ' ' + t('months')]] : []), ['EMI', money(quote.emi)],
    ['Value date', date(quote.valueDate)], ['Method', t(fcMethods[quote.method])]
  ]));
  output += section('Payment history', facts([
    ['Scheduled EMIs', number(quote.scheduled)], ['Settled EMIs', number(quote.paid)],
    ['Unpaid installments due', number(quote.dues.length)],
    ['Last recorded installment payment', date(quote.lastPaymentDate)], ['Principal repaid', money(quote.principalPaid)],
    ['Interest paid', money(quote.interestPaid)], ['Extra principal payments', money(quote.extraPrincipal)],
    ['Advance EMIs applied to the loan', money(quote.appliedAdvance)], ['Outstanding principal', money(quote.principal)]
  ]));

  const standard = quote.method === 'STANDARD_ACTUAL_365';
  let interest = facts([['Monthly rate', number(quote.monthlyRate) + '%'],
    ['Interest covered through', date(quote.interestThrough)],
    ...(standard ? [['Day-count convention', 'Actual/365'], ['Elapsed days', number(quote.elapsedDays)],
      ['Formula', t('Sum of principal × days × monthly rate × 12 ÷ 365')]]
      : [['Monthly cutoff', t('Day') + ' ' + number(quote.cutoffDay)],
        ['Value date relative to cutoff', t(Number(quote.valueDate.slice(-2)) > quote.cutoffDay ? 'After cutoff' : 'On or before cutoff')],
        ['Full additional month applied', t(quote.monthApplied ? 'Yes' : 'No')],
        ['Formula', t(quote.interestSinceReceipt != null ? 'Outstanding principal × monthly rate × months' : 'Outstanding principal × monthly rate')]]),
    ...(quote.interestSinceReceipt == null ? [] : [
      ...(!standard ? [['Additional monthly cutoffs crossed', number(quote.additionalMonths)]] : []),
      ['Interest accrued since the previous receipt', money(quote.interestSinceReceipt)]
    ]),
    ['Additional interest', money(quote.additionalInterest)]
  ]);
  if (quote.accrualPeriods.length) interest += table(['From (exclusive)', 'Through (inclusive)', 'Days', 'Principal'],
    quote.accrualPeriods.map(p => [date(p.from), date(p.through), number(p.days), money(p.principal)]));
  output += section('Interest calculation', interest);
  if (custom) {
    const current = quote.dues.findLast(row => row.dueDate.slice(0, 7) <= quote.valueDate.slice(0, 7)) || quote.dues.at(-1);
    output += section('Foreclosure breakdown', facts([
      ['Opening principal', money(current?.openingPrincipal ?? quote.principal)],
      ['Fixed monthly principal', money(current?.fixedMonthlyPrincipal)],
      ['Paid principal', money(current?.actualPrincipalPaid)],
      ['Current month interest', money(current?.interest)],
      ['Paid', money(current?.paid)],
      ['Remaining principal', money(quote.principal)],
      ['Unpaid interest', money(quote.unpaidInterest)],
      ['Next month interest', money(quote.additionalInterest)],
      ['Total foreclosure amount', money(quote.payable)]
    ]) + '<p>' + escape(t(quote.monthApplied
      ? 'The due date has passed. Next month’s interest applies.' : 'No additional month of interest is due.')) + '</p>');
  }

  const historical = history?.receipts?.length
    ? '<p>' + escape(t('Installment details are from the initial payoff. The current balance reflects subsequent receipts and credits.')) + '</p>' : '';
  output += section(custom ? 'Installments' : 'Unpaid installments', historical + (quote.dues.length
    ? '<p class="fc-warning">' + escape(t('Scheduled principal is included in the payoff principal. Only unpaid interest and overdue charges add to the payoff.')) + '</p>' +
    table(['Due date', 'EMI', 'Principal', 'Interest', 'Opening principal', 'Paid', 'Unpaid principal', 'Unpaid interest',
      'Remaining incl. charges', 'Overdue days', 'Overdue charge'], quote.dues.map(d => [
      date(d.dueDate), money(d.emi), money(d.principal), money(d.interest), money(d.openingPrincipal), money(d.paid),
      money(d.unpaidPrincipal), money(d.unpaidInterest), money(d.remaining), number(d.overdueDays), money(d.penalty)
    ])) : '<p>' + escape(t('All installments due by the value date are settled.')) + '</p>'));

  const chargeTypes = { NONE: 'No charge', FIXED: 'Fixed amount', PERCENTAGE: 'Percentage of principal' };
  const items = [['Outstanding principal', quote.principal], ['+ Unpaid contractual interest', quote.unpaidInterest],
    ['+ Additional interest', quote.additionalInterest], ['+ Overdue charges', quote.penalties],
    ['+ Foreclosure charge', charge.payable], ['+ Other permitted fees', quote.otherFees]];
  const adjustment = quote.adjustmentCredits ?? 0;
  output += section('Charges and credits', facts([
    ['Charge type', t(chargeTypes[charge.policy.type])],
    ['Configured value', charge.policy.type === 'PERCENTAGE' ? number(charge.policy.value) + '%' : money(charge.policy.value)],
    ['Calculation base', money(charge.base)], ['Calculated charge', money(charge.calculated)],
    ['Charge waived', money(charge.waiverReason ? charge.calculated : 0)],
    ['Waiver reason', charge.waiverReason], ['Waiver approved by', charge.waivedBy],
    ['Agreement clause', charge.policy.agreementReference], ['Permission basis', charge.policy.permissionBasis],
    ['Advance interest credit', money(quote.credits)], ['Adjustment credits', money(adjustment)]
  ]));
  items.push(['− Advance interest credit', quote.credits], ['− Adjustment credits', adjustment], ['Total payable', quote.payable]);
  output += section('Payoff calculation', '<div class="fc-table fc-money"><table><tbody>' +
    items.map(([label, value], index) => '<tr class="' + (index === items.length - 1 ? 'fc-total' : '') +
      '"><th scope="row">' + escape(t(label)) + '</th><td>' + money(value) + '</td></tr>').join('') + '</tbody></table></div>');

  if (history?.adjustments?.length) {
    output += section('Adjustment credits', table(['Reference', 'Value date', 'Amount', 'Reason', 'Approved by'],
      history.adjustments.map(c => [c.reference, date(c.valueDate), money(c.amount), c.reason, actor(c.approvedBy, c.role)])));
  }
  if (history?.receipts?.length) {
    output += section('Posted payments', table(['Reference', 'Value date', 'Method', 'Principal', 'Interest', 'Overdue charges',
      'Foreclosure charge', 'Received', 'Adjustment credits', 'Status', 'Transaction IDs'], history.receipts.map(p => [
      p.reference, date(p.valueDate), t(fcPaymentMethods[p.paymentMethod] || p.paymentMethod), money(p.principal), money(p.interest),
      money(p.penalties), money(p.charge), money(p.amount),
      money(p.credits?.reduce((sum, c) => sum + Number(c.amount), 0)), t(reversed.has(p.reference) ? 'Reversed' : 'Posted'),
      p.transactionIds.join(', ')
    ])));
  }
  if (reversals.length) {
    output += section('Receipt reversals', table(['Original receipt reference', 'Reversal reference', 'Amount', 'Reason', 'Approved by', 'Confirmed at'],
      reversals.map(r => [r.receiptReference, r.reference, money(r.amount), r.reason, actor(r.approvedBy, r.role),
        fcTimestamp(r.approvedAt, lang)])));
  }
  return output;
}

function fcDate(value, lang) {
  if (!value || lang === 'en') return value;
  return new Intl.DateTimeFormat(fcLocales[lang], { dateStyle: 'medium', timeZone: 'UTC' }).format(new Date(value + 'T00:00:00Z'));
}

function fcTimestamp(value, lang) {
  if (!value) return null;
  const iso = Array.isArray(value) ? value.slice(0, 3).map((part, index) =>
    String(part).padStart(index === 0 ? 4 : 2, '0')).join('-') : String(value);
  if (lang === 'en') return iso.replace('T', ' ');
  return fcDate(iso.slice(0, 10), lang) + (iso.length > 10 ? ' ' + iso.slice(11, 16) : '');
}

async function initForeclosure() {
  const byId = id => document.getElementById('fc-' + id);
  const params = new URLSearchParams(location.search);
  const id = params.get('loanId');
  const memberView = params.get('view') === 'member';
  if (!Auth.requireAuth(memberView ? null : 'ADMIN')) return;

  const endpoint = (memberView ? '/me/loans/' : '/admin/loans/') + encodeURIComponent(id) + '/foreclosure';
  const selection = byId('selection');
  const chargeForm = byId('charge');
  const payment = byId('payment');
  const adjustment = byId('adjustment');
  const reversal = byId('reversal');
  const review = byId('review');
  const manager = !memberView && Auth.isPresident();
  const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Kolkata', year: 'numeric',
    month: '2-digit', day: '2-digit' }).format(new Date());
  let lang = localStorage.getItem('app_lang') || 'en';
  let servicing = false;
  let preview;
  let approved;
  let busy = false;
  let lastError;

  const originals = [];
  for (const root of [document.querySelector('main.foreclosure'), review]) {
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT);
    for (let node = walker.nextNode(); node; node = walker.nextNode()) {
      if (node.parentElement.closest('#fc-statement, #fc-review-summary, #fc-error, [data-i18n]')) continue;
      const text = node.textContent.trim();
      if (text) originals.push([node, node.textContent, text]);
    }
  }

  function showError(error) {
    lastError = error;
    byId('error').textContent = error ? fcText(error.message, lang) : '';
    byId('error').hidden = !error;
  }

  async function run(button, task) {
    if (busy) return;
    busy = true;
    if (button) button.disabled = true;
    showError(null);
    try { await task(); }
    catch (error) { showError(error); }
    finally {
      busy = false;
      if (button) button.disabled = false;
    }
  }

  function render() {
    const quote = preview?.quote || approved?.quote;
    const current = preview ? null : approved;
    const closed = approved?.status === 'CLOSED';
    const locked = !!approved?.receipts?.length;
    const latest = approved?.receipts?.filter(r => !(approved.reversals || []).some(v => v.receiptReference === r.reference)).at(-1);
    byId('statement').innerHTML = quote ? foreclosureStatement(quote, current, lang, approved) : '';
    byId('controls').hidden = memberView || !servicing || closed;
    byId('charge-settings').hidden = !manager || locked;
    for (const choice of selection.elements.method) choice.disabled = locked;
    selection.elements.waiverReason.readOnly = locked;
    byId('actions').hidden = !quote;
    byId('confirm').hidden = memberView || !preview;
    byId('payment-panel').hidden = memberView || !current?.quoteToken || closed;
    byId('adjustment-panel').hidden = !manager || !approved || closed || !servicing;
    byId('reversal-panel').hidden = !manager || !latest;
    if (latest) reversal.elements.receiptReference.value = latest.reference;
    if (!byId('payment-panel').hidden) {
      payment.elements.amount.value = current.remaining;
      payment.elements.amount.max = current.remaining;
      payment.elements.valueDate.value = quote.valueDate;
    }
  }

  function applyLanguage(language) {
    lang = fcLocales[language] ? language : 'en';
    for (const [node, original, text] of originals) node.textContent = original.replace(text, fcText(text, lang));
    if (preview && review.open) updateReview();
    showError(lastError);
    render();
  }

  const fields = form => Object.fromEntries(new FormData(form));
  const quoteRequest = () => ({
    method: selection.elements.method.value, valueDate: selection.elements.valueDate.value,
    waiverReason: selection.elements.waiverReason.value
  });
  byId('back').href = memberView ? '/user/loan.html' : '/admin/loan-details.html?loanId=' + encodeURIComponent(id);
  byId('print').onclick = () => window.print();
  window.addEventListener('languageChanged', event => applyLanguage(event.detail.lang));
  applyLanguage(lang);
  if (!id) { showError(new Error('Open foreclosure from a loan account.')); return; }

  await run(null, async () => {
    const response = await api.request(endpoint);
    approved = memberView ? response : response.settlement;
    if (!memberView) {
      const loan = await api.getLoanById(id);
      servicing = ['ACTIVE', 'PARTIALLY_PAID', 'OVERDUE'].includes(loan.status);
      if (!servicing && approved?.status !== 'CLOSED') {
        showError(new Error('Only servicing loans can be foreclosed.'));
        return;
      }
      if (loan.loanCalculationMode === 'CUSTOMIZE') {
        byId('fixed-principal-method').hidden = false;
        for (const input of selection.querySelectorAll('input[name="method"]')) {
          input.disabled = input.value !== 'CUSTOMIZE_FIXED_PRINCIPAL';
          input.closest('label').hidden = input.disabled;
        }
        selection.elements.method.value = 'CUSTOMIZE_FIXED_PRINCIPAL';
      }
      const policy = loan.foreclosureChargePolicy;
      if (policy) {
        for (const key of ['type', 'value', 'agreementReference', 'permissionBasis']) {
          chargeForm.elements[key].value = policy[key] ?? '';
        }
      }
      selection.elements.valueDate.max = today;
      selection.elements.valueDate.value = approved?.quote.valueDate || today;
      adjustment.elements.valueDate.max = today;
      adjustment.elements.valueDate.value = today;
      if (approved) {
        selection.elements.method.value = approved.quote.method;
        selection.elements.waiverReason.value = approved.quote.charge.waiverReason || '';
      }
    }
    render();
  });

  selection.addEventListener('input', () => {
    preview = null;
    render();
  });
  selection.onsubmit = event => {
    event.preventDefault();
    const request = quoteRequest();
    run(event.submitter, async () => {
      const result = await api.request(endpoint + '/preview', { method: 'POST', body: request });
      if (JSON.stringify(quoteRequest()) !== JSON.stringify(request)) return;
      preview = { ...result, request };
      render();
    });
  };
  chargeForm.onsubmit = event => {
    event.preventDefault();
    run(event.submitter, async () => {
      await api.request(endpoint + '/charge', { method: 'PUT', body: fields(chargeForm) });
      preview = null;
      render();
      byId('charge-settings').open = false;
    });
  };
  function updateReview() {
    const quote = preview.quote;
    byId('review-summary').textContent = fcText(fcMethods[quote.method], lang) + ' · ' + quote.loanId +
      ' · ' + fcText('Value date', lang) + ' ' + fcDate(quote.valueDate, lang) +
      ' · ' + fcText('Total payable', lang) + ' ' + fcMoney(quote.payable, lang);
  }
  byId('confirm').onclick = () => {
    if (!preview || busy) return;
    updateReview();
    review.returnValue = 'cancel';
    review.showModal();
  };
  review.onclose = () => {
    if (review.returnValue !== 'confirm' || !preview) return;
    const { request, token } = preview;
    run(byId('confirm'), async () => {
      approved = await api.request(endpoint + '/confirm', { method: 'POST', body: { request, token } });
      preview = null;
      render();
    });
  };
  payment.onsubmit = event => {
    event.preventDefault();
    const body = { ...fields(payment), foreclosureReference: approved.reference };
    run(event.submitter, async () => {
      approved = await api.request(endpoint + '/payment', { method: 'POST', body });
      preview = null;
      payment.reset();
      render();
    });
  };
  for (const [form, action] of [[adjustment, 'adjustment'], [reversal, 'reversal']]) {
    form.onsubmit = event => {
      event.preventDefault();
      const body = fields(form);
      run(event.submitter, async () => {
        approved = await api.request(endpoint + '/' + action, { method: 'POST', body });
        servicing = true;
        preview = null;
        form.reset();
        adjustment.elements.valueDate.value = today;
        byId(action + '-panel').open = false;
        selection.elements.valueDate.value = action === 'adjustment' ? body.valueDate : approved.quote.valueDate;
        render();
      });
    };
  }
}

if (typeof module !== 'undefined') module.exports = { foreclosureStatement, fcMoney };
if (typeof document !== 'undefined') document.addEventListener('DOMContentLoaded', initForeclosure);
