const assert = require('node:assert/strict');
const fs = require('node:fs');
const { join } = require('node:path');
const test = require('node:test');
const vm = require('node:vm');

const root = join(__dirname, '../../main/resources/static');
const window = {};
const document = { readyState: 'loading', addEventListener() {} };
vm.runInNewContext(fs.readFileSync(join(root, 'js/common.js'), 'utf8'), { window, document });
const common = window.Common;

test('loan badges show full status labels and highlight settled loans', () => {
  assert.match(common.getLoanStatusBadge('UPCOMING'), /loan-status-waiting[^>]*>Upcoming/);
  assert.match(common.getLoanStatusBadge('OVERDUE'), /loan-status-late[^>]*>Overdue/);
  assert.match(common.getLoanStatusBadge('COMPLETED'), /loan-status-complete.+✓.+Completed/);
  assert.match(common.getLoanStatusBadge('CLOSED'), /loan-status-complete.+Closed/);
  assert.ok(common.isCompletedLoan({ status: 'CLOSED', totalOutstanding: 0 }));
  assert.ok(!common.isCompletedLoan({ status: 'ACTIVE', totalOutstanding: 0 }));
  assert.ok(!common.isCompletedLoan({ status: 'COMPLETED', totalOutstanding: 50 }));
});

test('record repayment suggests the outstanding installment instead of the regular monthly EMI', () => {
  const first = { status: 'UPCOMING', totalDue: 4481.66, outstandingAmount: 0, paidAmount: 0 };
  const second = { status: 'UPCOMING', totalDue: 4887, outstandingAmount: 0, paidAmount: 0 };
  assert.equal(common.nextInstallmentBalance([first, second]), 4481.66);
  assert.equal(common.nextInstallmentBalance([{ ...first, status: 'PAID', paidAmount: 4481.66 },
    { ...second, status: 'PARTIAL', paidAmount: 405.34 }]), 4481.66);
});
