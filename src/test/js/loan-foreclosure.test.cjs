const test = require('node:test');
const assert = require('node:assert/strict');
const { foreclosureStatement, fcMoney } = require('../../main/resources/static/js/loan-foreclosure.js');

const quote = {
  method: 'STANDARD_ACTUAL_365', loanId: 'LN-1', memberName: '<script>alert(1)</script>', valueDate: '2024-02-15',
  tenure: 12, additionalInterest: 15.14, payable: 9226.65, monthlyRate: 1, annualRate: 12, rateBasis: 'MONTHLY',
  interestThrough: '2024-02-10', elapsedDays: 5, cutoffDay: 10, principal: 9211.51,
  accrualPeriods: [{ from: '2024-02-10', through: '2024-02-15', days: 5, principal: 9211.51 }],
  dues: [], charge: { policy: { type: 'NONE', value: 0 }, base: 9211.51, calculated: 0, payable: 0 }
};

test('standard statement shows Actual/365, totals, and safe borrower text', () => {
  const html = foreclosureStatement(quote);
  for (const text of ['Actual/365', 'From (exclusive)', '2024-02-15', '₹15.14', '₹9,226.65', '&lt;script&gt;']) {
    assert.ok(html.includes(text), text);
  }
  assert.ok(!html.includes('<script>'));
  assert.equal(fcMoney(1234567.8), '₹12,34,567.80');
});

test('custom statement shows the cutoff and itemizes overdue EMI separately', () => {
  const html = foreclosureStatement({ ...quote, method: 'CUSTOM_MONTH_WISE', monthApplied: true, accrualPeriods: [],
    dues: [{ dueDate: '2024-02-10', emi: 888.49, interest: 100, principal: 788.49, paid: 0, unpaidInterest: 100,
      unpaidPrincipal: 788.49, remaining: 888.49, penalty: 0, overdueDays: 5 }] });
  for (const text of ['After cutoff', 'Full additional month applied</dt><dd>Yes', '₹888.49',
    'Scheduled principal is included in the payoff principal']) {
    assert.ok(html.includes(text), text);
  }
  assert.ok(!html.includes('Actual/365'));
  assert.ok(!html.includes('+ Unpaid EMI'));
});

test('closed statement identifies the receipt and posted transactions', () => {
  const html = foreclosureStatement(quote, { status: 'CLOSED', reference: 'FC-1', confirmedBy: 'secretary',
    confirmedRole: 'SECRETARY', amountReceived: 9226.65, remaining: 0,
    receipts: [{ reference: 'bank-1', valueDate: quote.valueDate, paymentMethod: 'BANK_TRANSFER', amount: 9226.65,
      principal: 9211.51, interest: 15.14, penalties: 0, charge: 0, transactionIds: ['TXN-1'] }] });
  for (const text of ['Foreclosure receipt', 'FC-1', 'Posted payments', 'bank-1', 'TXN-1']) assert.ok(html.includes(text), text);
});


test('Marathi and Hindi statements translate the payoff, credits and reversal history', () => {
  const payable = { ...quote, payable: 9126.65, adjustmentCredits: 100 };
  const settlement = { status: 'PARTIALLY_PAID', reference: 'FC-1', confirmedBy: 'manager',
    confirmedRole: 'PRESIDENT', amountReceived: 0, remaining: 9126.65,
    adjustments: [{ reference: 'credit-1', valueDate: quote.valueDate, amount: 100, reason: '<b>approved</b>',
      approvedBy: 'manager', role: 'PRESIDENT' }],
    receipts: [], reversals: [{ receiptReference: 'payment-1', reference: 'reverse-1', amount: 100,
      reason: 'Duplicate reference', approvedBy: 'manager', role: 'PRESIDENT', approvedAt: '2024-02-15T14:24:00' }] };
  const mr = foreclosureStatement(payable, settlement, 'mr');
  const hi = foreclosureStatement(payable, settlement, 'hi');
  for (const text of ['एकूण देय रक्कम', 'समायोजन सवलती', 'पावती रद्द नोंदी']) {
    assert.ok(mr.includes(text), text);
  }
  for (const text of ['कुल देय राशि', 'समायोजन क्रेडिट', 'रसीद उलट प्रविष्टियाँ']) {
    assert.ok(hi.includes(text), text);
  }
  for (const html of [mr, hi]) {
    assert.ok(html.includes('credit-1') && html.includes('reverse-1'));
    assert.ok(html.includes('&lt;b&gt;approved&lt;/b&gt;'));
    assert.ok(!html.includes('Total payable'));
  }
});
