package com.bachatgat.service;

import com.bachatgat.model.Group;
import com.bachatgat.model.GroupExpense;
import com.bachatgat.model.GroupIncome;
import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanStatus;
import com.bachatgat.model.Member;
import com.bachatgat.model.MemberStatus;
import com.bachatgat.model.Transaction;
import com.bachatgat.model.TransactionType;
import com.bachatgat.repository.FirestoreDataService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

/**
 * Single backend calculation for the group's cash available for new lending.
 * The ledger is preferred; the entity aggregates are used only for legacy data
 * that predates ledger entries.
 */
@Service
public class GroupFundService {

    private static final Set<TransactionType> CREDIT_TYPES = EnumSet.of(
            TransactionType.SHARE_CONTRIBUTION,
            TransactionType.SHARE_COLLECTION,
            TransactionType.MEMBER_SAVING,
            TransactionType.LOAN_PRINCIPAL_PAYMENT,
            TransactionType.LOAN_PRINCIPAL_REPAYMENT,
            TransactionType.LOAN_REPAYMENT,
            TransactionType.LOAN_EXTRA_PAYMENT,
            TransactionType.EXTRA_LOAN_PAYMENT,
            TransactionType.LOAN_INTEREST_PAYMENT,
            TransactionType.LOAN_INTEREST_INCOME,
            TransactionType.LOAN_INTEREST,
            TransactionType.LOAN_PENALTY_INCOME,
            TransactionType.PENALTY_INCOME,
            TransactionType.SHARE_LATE_FEE,
            TransactionType.OTHER_INCOME
    );

    private static final Set<TransactionType> DEBIT_TYPES = EnumSet.of(
            TransactionType.LOAN_DISBURSEMENT,
            TransactionType.EXPENSE,
            TransactionType.OTHER_EXPENSE,
            TransactionType.BANK_WITHDRAWAL,
            // Exit refunds reserve group cash immediately. Bank processing later
            // updates only the refund status and must not debit cash twice.
            TransactionType.REFUND
    );

    private static final ZoneId REPORT_ZONE = ZoneId.of("Asia/Kolkata");

    private final FirestoreDataService dataService;

    public GroupFundService(FirestoreDataService dataService) {
        this.dataService = dataService;
    }

    public BigDecimal getAvailableFund(String groupId) {
        return getFundBreakdown(groupId).availableFund();
    }

    /**
     * Amount that can safely be lent. Reporting keeps a signed balance so a
     * shortfall is visible, while lending and refund checks cannot use a
     * negative balance as if it were available capacity.
     */
    public BigDecimal getLendingCapacity(String groupId) {
        return getAvailableFund(groupId).max(BigDecimal.ZERO);
    }

    BigDecimal getCurrentLendingCapacity(String groupId) {
        return getFundBreakdown(groupId, dataService.getGroupTransactionsForLending(groupId)).availableFund().max(BigDecimal.ZERO);
    }

    public BigDecimal getAvailableFundBefore(String groupId, LocalDate date) {
        if (date == null) return getAvailableFund(groupId);
        List<Transaction> ledger = dataService.getTransactionsByGroupId(groupId);
        return ledger.stream()
                .filter(t -> t.getDate() != null && t.getDate().isBefore(date))
                .filter(this::isSuccessful).filter(this::countsTowardGroupFund)
                .map(this::signedAmount).reduce(BigDecimal.ZERO, BigDecimal::add)
                .add(unpostedOtherIncome(groupId, ledger, date));
    }

    /**
     * Single source of truth for the dashboard accounting breakdown. Every
     * displayed component and the final available fund are derived from the
     * same successful ledger entries, so the numbers cannot drift apart.
     */
    public FundBreakdown getFundBreakdown(String groupId) {
        return getFundBreakdown(groupId, dataService.getTransactionsByGroupId(groupId));
    }

    FundBreakdown getFundBreakdown(String groupId, List<Transaction> ledger) {
        List<Transaction> transactions = ledger.stream()
                .filter(t -> isSuccessful(t) && countsTowardGroupFund(t)).toList();
        BigDecimal unpostedIncome = unpostedOtherIncome(groupId, ledger, null);
        if (!transactions.isEmpty()) {
            BigDecimal savings = BigDecimal.ZERO;
            BigDecimal interest = BigDecimal.ZERO;
            BigDecimal otherIncome = BigDecimal.ZERO;
            BigDecimal expenses = BigDecimal.ZERO;
            BigDecimal disbursed = BigDecimal.ZERO;
            BigDecimal principalRepaid = BigDecimal.ZERO;
            BigDecimal refunds = BigDecimal.ZERO;

            for (Transaction transaction : transactions) {
                TransactionType type = transaction.getType();
                BigDecimal amount = nz(transaction.getAmount());
                BigDecimal principal = nz(transaction.getPrincipalAmount());
                BigDecimal interestComponent = nz(transaction.getInterestAmount());
                if (type == null) continue;
                if (type == TransactionType.SHARE_CONTRIBUTION || type == TransactionType.SHARE_COLLECTION || type == TransactionType.MEMBER_SAVING) {
                    savings = savings.add(amount);
                } else if (type == TransactionType.LOAN_DISBURSEMENT) {
                    disbursed = disbursed.add(amount);
                } else if (type == TransactionType.EXPENSE || type == TransactionType.OTHER_EXPENSE || type == TransactionType.BANK_WITHDRAWAL) {
                    expenses = expenses.add(amount);
                } else if (type == TransactionType.REFUND) {
                    refunds = refunds.add(amount);
                } else if (isLoanRepayment(type)) {
                    principalRepaid = principalRepaid.add((principal.signum() != 0 || "LOAN_FORECLOSURE_REVERSAL".equals(transaction.getCategory())) ? principal : amount.subtract(interestComponent).max(BigDecimal.ZERO));
                    interest = interest.add(interestComponent);
                } else if (type == TransactionType.LOAN_INTEREST_PAYMENT || type == TransactionType.LOAN_INTEREST_INCOME || type == TransactionType.LOAN_INTEREST) {
                    interest = interest.add(amount);
                } else if (isOtherIncome(type)) {
                    otherIncome = otherIncome.add(amount);
                }
            }
            // Some older loans were created before the central ledger entry was
            // introduced. Reconcile those loan records without double-counting
            // loans that already have a matching disbursement transaction.
            disbursed = reconcileDisbursedLoans(groupId, transactions, disbursed);
            // Keep historical member balances as a compatibility fallback, but do
            // not allow a stale member balance to hide newer verified collections.
            // This is important after a payment: the central ledger is updated
            // with the full amount while an older member balance may lag behind.
            LegacyFundValues legacy = getLegacyFundValues(groupId);
            if (legacy.savings().compareTo(savings) > 0) {
                savings = legacy.savings();
            } else {
                // Ledger savings include refund entries only when they are part
                // of the ledger total, so reserve those refunds in that path.
                savings = savings.subtract(refunds).max(BigDecimal.ZERO);
            }
            if (interest.signum() == 0) interest = legacy.interest();
            otherIncome = otherIncome.add(unpostedIncome);
            // Expenses without a matching cash transaction predate the ledger.
            expenses = expenses.add(unpostedExpenses(groupId, transactions));
            if (disbursed.signum() == 0) disbursed = legacy.disbursed();
            if (principalRepaid.signum() == 0) principalRepaid = legacy.principalRepaid();
            return new FundBreakdown(savings, interest, otherIncome, expenses, disbursed, principalRepaid, refunds);
        }

        // Compatibility path for legacy records which predate the central ledger.
        Group group = dataService.findGroupById(groupId).orElse(null);
        if (group == null && unpostedIncome.signum() == 0) return new FundBreakdown(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO);
        LegacyFundValues legacy = getLegacyFundValues(groupId);
        return new FundBreakdown(legacy.savings(), legacy.interest(), unpostedIncome,
                legacy.expenses(), legacy.disbursed(), legacy.principalRepaid(), BigDecimal.ZERO);
    }

    BigDecimal totalSavingsIncludingMemberAllocations(String groupId, FundBreakdown fund) {
        BigDecimal memberAllocations = dataService.getMembersByGroupIdIncludingArchived(groupId).stream()
                .filter(member -> member.getStatus() != MemberStatus.EXITED)
                .map(member -> member.overallSavingsBalance().subtract(member.bachatCapitalBeforeExpenses()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return fund.savings().add(memberAllocations);
    }

    private LegacyFundValues getLegacyFundValues(String groupId) {
        BigDecimal savings = dataService.getMembersByGroupIdIncludingArchived(groupId).stream()
                // Suspended balances remain financially owned by the member;
                // only exited members are removed from this legacy aggregate.
                .filter(m -> m.getStatus() == null || m.getStatus() != MemberStatus.EXITED)
                .map(Member::bachatCapitalBeforeExpenses)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal principalRepaid = dataService.getLoansByGroupId(groupId).stream()
                .map(l -> nz(l.getPrincipalPaid())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal interest = dataService.getLoansByGroupId(groupId).stream()
                .map(l -> nz(l.getInterestPaid())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal expenses = dataService.getExpensesByGroupId(groupId).stream()
                .map(e -> nz(e.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal disbursed = dataService.getLoansByGroupId(groupId).stream()
                .filter(l -> l.getStatus() != LoanStatus.PENDING && l.getStatus() != LoanStatus.APPROVED && l.getStatus() != LoanStatus.CANCELLED)
                .map(l -> nz(l.getTopUpAmount() != null ? l.getTopUpAmount() : l.getPrincipalAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
        return new LegacyFundValues(savings, interest, expenses, disbursed, principalRepaid);
    }

    private BigDecimal unpostedOtherIncome(String groupId, List<Transaction> ledger, LocalDate before) {
        return unpostedIncomeRecords(groupId, ledger).stream()
                .filter(income -> before == null || income.getIncomeDate() != null && income.getIncomeDate().isBefore(before))
                .map(income -> nz(income.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private List<GroupIncome> unpostedIncomeRecords(String groupId, List<Transaction> ledger) {
        // Match each receipt to at most one older income record, including failed
        // receipts so a recorded failure cannot reappear as a legacy credit.
        List<Transaction> receipts = new ArrayList<>(ledger.stream().filter(t -> isOtherIncome(t.getType())).toList());
        List<GroupIncome> unposted = new ArrayList<>();
        for (GroupIncome income : dataService.getIncomesByGroupId(groupId)) {
            if ("LOAN_INTEREST".equalsIgnoreCase(income.getCategory())) continue;
            Transaction receipt = receipts.stream().filter(t -> matchesIncome(t, income)).findFirst().orElse(null);
            if (receipt != null) {
                receipts.remove(receipt);
            } else {
                unposted.add(income);
            }
        }
        return unposted;
    }

    private boolean matchesIncome(Transaction transaction, GroupIncome income) {
        String reference = transaction.getReference();
        boolean sameReference = reference == null || reference.isBlank()
                ? income.getReference() == null || income.getReference().isBlank()
                : reference.equalsIgnoreCase(income.getId()) || reference.equalsIgnoreCase(income.getReference());
        return sameReference
                && (transaction.getType() == TransactionType.OTHER_INCOME || "PENALTY".equalsIgnoreCase(income.getCategory()))
                && sameDateAndAmount(transaction.getDate(), transaction.getAmount(), income.getIncomeDate(), income.getAmount());
    }

    private boolean isOtherIncome(TransactionType type) {
        return type == TransactionType.OTHER_INCOME || type == TransactionType.PENALTY_INCOME
                || type == TransactionType.LOAN_PENALTY_INCOME || type == TransactionType.SHARE_LATE_FEE;
    }

    private BigDecimal unpostedExpenses(String groupId, List<Transaction> transactions) {
        List<Transaction> cashExpenses = transactions.stream()
                .filter(t -> t.getType() == TransactionType.OTHER_EXPENSE || t.getType() == TransactionType.EXPENSE)
                .toList();
        return dataService.getExpensesByGroupId(groupId).stream()
                .filter(expense -> cashExpenses.stream().noneMatch(t -> matchesExpense(t, expense)))
                .map(expense -> nz(expense.getAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private BigDecimal reconcileDisbursedLoans(String groupId, List<Transaction> transactions,
                                               BigDecimal ledgerDisbursed) {
        Set<String> ledgerLoanIds = transactions.stream()
                .filter(t -> t.getType() == TransactionType.LOAN_DISBURSEMENT)
                .map(Transaction::getLoanId)
                .filter(id -> id != null && !id.isBlank())
                .collect(java.util.stream.Collectors.toSet());

        BigDecimal missingLegacyDisbursements = getUniqueLoans(groupId).stream()
                .filter(this::isDisbursedLoan)
                .filter(loan -> loan.getLoanId() == null || !ledgerLoanIds.contains(loan.getLoanId()))
                .map(loan -> nz(loan.getTopUpAmount() != null ? loan.getTopUpAmount() : loan.getPrincipalAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        return ledgerDisbursed.add(missingLegacyDisbursements);
    }

    private List<Loan> getUniqueLoans(String groupId) {
        return dataService.getLoansByGroupId(groupId).stream()
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toMap(
                        loan -> loan.getId() != null ? loan.getId() : loan.getLoanId(),
                        loan -> loan,
                        (first, duplicate) -> first))
                .values().stream().toList();
    }

    private boolean isDisbursedLoan(Loan loan) {
        if (loan == null || loan.getStatus() == null) return false;
        return loan.getStatus() != LoanStatus.PENDING
                && loan.getStatus() != LoanStatus.APPROVED
                && loan.getStatus() != LoanStatus.CANCELLED;
    }

    private record LegacyFundValues(BigDecimal savings, BigDecimal interest,
                                    BigDecimal expenses, BigDecimal disbursed, BigDecimal principalRepaid) {}

    /**
     * Dated cash ledger report. Undated lifetime balances cannot establish historical openings.
     * Build the monthly totals from one load of each relevant group record collection.
     */
    public PeriodComparison comparePeriods(String groupId, String from, String to) {
        if (from == null || to == null || !from.matches("[0-9]{4}-(0[1-9]|1[0-2])") || !to.matches("[0-9]{4}-(0[1-9]|1[0-2])")
                || from.startsWith("0000") || to.startsWith("0000")) {
            throw new IllegalArgumentException("Choose a valid start and end month.");
        }
        YearMonth first = YearMonth.parse(from);
        YearMonth last = YearMonth.parse(to);
        LocalDate today = LocalDate.now(REPORT_ZONE);
        if (last.isAfter(YearMonth.from(today))) {
            throw new IllegalArgumentException("Choose months up to the current month.");
        }
        long distance = ChronoUnit.MONTHS.between(first, last);
        if (distance < 0 || distance >= 120) {
            throw new IllegalArgumentException("Choose a start before or equal to the end, covering at most 120 months.");
        }

        LocalDate end = last.equals(YearMonth.from(today)) ? today : last.atEndOfMonth();
        return compareDatedPeriods(groupId, first.atDay(1), end, false);
    }

    public PeriodComparison compareLatestWeek(String groupId) {
        LocalDate today = LocalDate.now(REPORT_ZONE);
        return compareDatedPeriods(groupId, today.minusDays(6), today, true);
    }

    private PeriodComparison compareDatedPeriods(String groupId, LocalDate first, LocalDate last, boolean daily) {
        Map<LocalDate, CashMovement> movements = new HashMap<>();
        List<Transaction> ledger = dataService.getTransactionsByGroupId(groupId);
        for (Transaction transaction : ledger) {
            if (transaction.getDate() == null || !isSuccessful(transaction) || !countsTowardGroupFund(transaction)) continue;
            if (transaction.getDate().isAfter(last)) continue;
            LocalDate bucket = periodBucket(transaction.getDate(), first, daily);
            CashMovement movement = movements.computeIfAbsent(bucket, ignored -> new CashMovement());
            BigDecimal amount = nz(transaction.getAmount());
            TransactionType type = transaction.getType();
            if (isLoanRepayment(type)) {
                BigDecimal interest = nz(transaction.getInterestAmount());
                movement.add(CashLine.INTEREST, interest);
                movement.add(CashLine.PRINCIPAL, amount.subtract(interest));
                continue;
            }
            switch (type) {
                case SHARE_CONTRIBUTION, SHARE_COLLECTION, MEMBER_SAVING -> movement.add(CashLine.SAVINGS, amount);
                case LOAN_INTEREST_PAYMENT, LOAN_INTEREST_INCOME, LOAN_INTEREST -> movement.add(CashLine.INTEREST, amount);
                case LOAN_PENALTY_INCOME, PENALTY_INCOME, SHARE_LATE_FEE -> movement.add(CashLine.PENALTIES, amount);
                case OTHER_INCOME -> movement.add(CashLine.OTHER_INCOME, amount);
                case EXPENSE, OTHER_EXPENSE -> movement.add(CashLine.EXPENSES, amount);
                case LOAN_DISBURSEMENT -> movement.add(CashLine.LOANS_DISBURSED, amount);
                case REFUND -> movement.add(CashLine.REFUNDS, amount);
                case BANK_WITHDRAWAL -> movement.add(CashLine.WITHDRAWALS, amount);
                default -> { }
            }
        }

        for (GroupIncome income : unpostedIncomeRecords(groupId, ledger)) {
            CashLine line = "PENALTY".equalsIgnoreCase(income.getCategory()) ? CashLine.PENALTIES : CashLine.OTHER_INCOME;
            addDatedMovement(movements, first, last, daily, income.getIncomeDate(), line, income.getAmount());
        }
        List<Transaction> expenseReceipts = new ArrayList<>(ledger.stream()
                .filter(t -> t.getType() == TransactionType.EXPENSE || t.getType() == TransactionType.OTHER_EXPENSE)
                .toList());
        for (GroupExpense expense : dataService.getExpensesByGroupId(groupId)) {
            Transaction match = expenseReceipts.stream().filter(t -> matchesExpense(t, expense)).findFirst().orElse(null);
            if (match != null) expenseReceipts.remove(match);
            else addDatedMovement(movements, first, last, daily, expense.getExpenseDate(), CashLine.EXPENSES, expense.getAmount());
        }

        BigDecimal opening = movements.entrySet().stream().filter(entry -> entry.getKey().isBefore(first))
                .map(entry -> entry.getValue().net()).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal balance = opening;
        BigDecimal previousIncome = null;
        CashMovement totals = new CashMovement();
        List<PeriodRow> months = new ArrayList<>();
        for (LocalDate day = first; !day.isAfter(last); day = daily ? day.plusDays(1) : day.plusMonths(1)) {
            CashMovement movement = movements.getOrDefault(day, new CashMovement());
            BigDecimal close = balance.add(movement.net());
            BigDecimal incomeChange = previousIncome == null ? null : movement.income().subtract(previousIncome);
            months.add(new PeriodRow(daily ? day.toString() : YearMonth.from(day).toString(), balance, close, movement.inflow(), movement.outflow(),
                    movement.get(CashLine.INTEREST), movement.get(CashLine.PENALTIES), movement.get(CashLine.OTHER_INCOME),
                    movement.income(), incomeChange));
            movement.amounts.forEach(totals::add);
            previousIncome = movement.income();
            balance = close;
        }
        return new PeriodComparison(daily ? first.toString() : YearMonth.from(first).toString(),
                daily ? last.toString() : YearMonth.from(last).toString(), opening, balance, totals.inflow(), totals.outflow(),
                Map.copyOf(totals.amounts), List.copyOf(months));
    }

    private LocalDate periodBucket(LocalDate date, LocalDate first, boolean daily) {
        if (date.isBefore(first)) return first.minusDays(1);
        return daily ? date : date.withDayOfMonth(1);
    }

    private void addDatedMovement(Map<LocalDate, CashMovement> movements, LocalDate first, LocalDate last,
                                  boolean daily, LocalDate date, CashLine line, BigDecimal amount) {
        if (date == null || date.isAfter(last)) return;
        LocalDate bucket = periodBucket(date, first, daily);
        movements.computeIfAbsent(bucket, ignored -> new CashMovement()).add(line, nz(amount));
    }

    public enum CashLine { SAVINGS, PRINCIPAL, INTEREST, PENALTIES, OTHER_INCOME, EXPENSES, LOANS_DISBURSED, REFUNDS, WITHDRAWALS }

    private static final class CashMovement {
        private final Map<CashLine, BigDecimal> amounts = new EnumMap<>(CashLine.class);

        void add(CashLine line, BigDecimal amount) { amounts.merge(line, amount, BigDecimal::add); }
        BigDecimal get(CashLine line) { return amounts.getOrDefault(line, BigDecimal.ZERO); }
        BigDecimal income() { return get(CashLine.INTEREST).add(get(CashLine.PENALTIES)).add(get(CashLine.OTHER_INCOME)); }
        BigDecimal inflow() { return get(CashLine.SAVINGS).add(get(CashLine.PRINCIPAL)).add(income()); }
        BigDecimal outflow() { return get(CashLine.EXPENSES).add(get(CashLine.LOANS_DISBURSED)).add(get(CashLine.REFUNDS)).add(get(CashLine.WITHDRAWALS)); }
        BigDecimal net() { return inflow().subtract(outflow()); }
    }

    public record PeriodComparison(String from, String to, BigDecimal opening, BigDecimal closing,
                                   BigDecimal inflow, BigDecimal outflow, Map<CashLine, BigDecimal> totals,
                                   List<PeriodRow> months) {}

    public record PeriodRow(String month, BigDecimal opening, BigDecimal closing, BigDecimal inflow,
                            BigDecimal outflow, BigDecimal interest, BigDecimal penalties, BigDecimal otherIncome,
                            BigDecimal income, BigDecimal incomeChange) {}

    private boolean isLoanRepayment(TransactionType type) {
        return type == TransactionType.LOAN_REPAYMENT || type == TransactionType.LOAN_PRINCIPAL_PAYMENT
                || type == TransactionType.LOAN_PRINCIPAL_REPAYMENT || type == TransactionType.LOAN_EXTRA_PAYMENT
                || type == TransactionType.EXTRA_LOAN_PAYMENT;
    }

    public record FundBreakdown(BigDecimal savings, BigDecimal interest, BigDecimal otherIncome,
                                BigDecimal expenses, BigDecimal loansDisbursed,
                                BigDecimal principalRepaid, BigDecimal refunds) {
        public BigDecimal availableFund() {
            return savings.add(interest).add(otherIncome).add(principalRepaid)
                    .subtract(expenses).subtract(loansDisbursed);
        }
    }

    public BigDecimal getBalanceByPaymentMethod(String groupId, boolean bank) {
        return getBalanceByPaymentMethod(dataService.getTransactionsByGroupId(groupId), bank);
    }

    BigDecimal getBalanceByPaymentMethod(List<Transaction> ledger, boolean bank) {
        return ledger.stream()
                .filter(this::isSuccessful)
                .filter(t -> isBankPayment(t) == bank)
                .map(this::signedAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .max(BigDecimal.ZERO);
    }

    private BigDecimal signedAmount(Transaction transaction) {
        BigDecimal amount = nz(transaction.getAmount());
        if (CREDIT_TYPES.contains(transaction.getType())) return amount;
        if (DEBIT_TYPES.contains(transaction.getType())) return amount.negate();
        return BigDecimal.ZERO;
    }

    private boolean isSuccessful(Transaction transaction) {
        return transaction.getPaymentStatus() == null || "SUCCESS".equalsIgnoreCase(transaction.getPaymentStatus());
    }

    /**
     * Internal distribution entries adjust member balances. The original
     * expense remains the cash debit after its member allocations are posted.
     */
    private boolean countsTowardGroupFund(Transaction transaction) {
        if (transaction == null || transaction.getType() == null) return false;
        if (transaction.getType() == TransactionType.MEMBER_INCOME_DISTRIBUTION
                || transaction.getType() == TransactionType.MEMBER_EXPENSE_DISTRIBUTION) {
            return false;
        }
        return true;
    }

    private boolean matchesExpense(Transaction transaction, GroupExpense expense) {
        String reference = transaction.getReference();
        return sameDateAndAmount(transaction.getDate(), transaction.getAmount(), expense.getExpenseDate(), expense.getAmount())
                && (reference == null || reference.isBlank() || reference.equalsIgnoreCase(expense.getId())
                        || reference.equalsIgnoreCase(expense.getReference()));
    }

    private boolean sameDateAndAmount(LocalDate firstDate, BigDecimal firstAmount,
                                      LocalDate secondDate, BigDecimal secondAmount) {
        return java.util.Objects.equals(firstDate, secondDate)
                && nz(firstAmount).compareTo(nz(secondAmount)) == 0;
    }

    private boolean isBankPayment(Transaction transaction) {
        String method = transaction.getPaymentMethod();
        if (method == null) return false;
        String normalized = method.toUpperCase();
        return normalized.contains("BANK") || normalized.contains("UPI") || normalized.contains("ONLINE") || normalized.contains("CARD") || normalized.contains("WALLET");
    }

    private BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }
}
