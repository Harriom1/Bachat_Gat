package com.bachatgat.service;

import com.bachatgat.dto.LoanRepaymentPreview;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanCalculationMode;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.LoanSlabConfiguration;
import com.bachatgat.model.LoanSlabConfiguration.Slab;
import com.bachatgat.model.LoanSlabConfiguration.Snapshot;
import com.bachatgat.model.RepaymentStatus;
import com.bachatgat.util.FinancialCalculator;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static java.math.BigDecimal.ZERO;

/** Fixed-principal monthly calculations. Callers own the loan and payment persistence. */
public final class CustomizeLoanCalculator {
    private CustomizeLoanCalculator() {}

    public static boolean appliesTo(Loan loan) {
        return loan.getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE;
    }

    public static BigDecimal validateRate(BigDecimal rate) {
        if (rate == null || rate.signum() <= 0 || rate.compareTo(BigDecimal.valueOf(100)) > 0
                || rate.stripTrailingZeros().scale() > 6) {
            throw new InvalidFinancialOperationException("Enter a monthly interest percentage above zero and at most 100%, with up to six decimal places.");
        }
        return rate;
    }

    public static List<Slab> validateSlabs(List<Slab> slabs) {
        if (slabs == null || slabs.isEmpty()) throw new InvalidFinancialOperationException("Add at least one principal slab.");
        for (Slab slab : slabs) {
            if (slab == null || !moneyAmount(slab.minimum()) || !moneyAmount(slab.maximum())
                    || !moneyAmount(slab.monthlyPrincipal()) || slab.monthlyPrincipal().signum() <= 0
                    || slab.minimum().compareTo(slab.maximum()) > 0) {
                throw new InvalidFinancialOperationException("Each principal slab needs a valid inclusive range and a positive monthly principal.");
            }
        }
        List<Slab> sorted = slabs.stream().sorted(Comparator.comparing(Slab::minimum)).toList();
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i - 1).maximum().compareTo(sorted.get(i).minimum()) >= 0) {
                throw new InvalidFinancialOperationException("Principal slab ranges cannot overlap.");
            }
        }
        return sorted;
    }

    private static boolean moneyAmount(BigDecimal amount) {
        return amount != null && amount.signum() >= 0 && amount.stripTrailingZeros().scale() <= 2;
    }

    public static Snapshot snapshot(BigDecimal amount, BigDecimal rate, LoanSlabConfiguration config, LocalDateTime timestamp) {
        validateRate(rate);
        if (!moneyAmount(amount) || amount.signum() == 0) {
            throw new InvalidFinancialOperationException("Loan amount must be positive with no more than two decimal places.");
        }
        Slab slab = config.slabs().stream()
                .filter(row -> amount.compareTo(row.minimum()) >= 0 && amount.compareTo(row.maximum()) <= 0)
                .findFirst().orElseThrow(() -> new InvalidFinancialOperationException("No principal slab is defined for this amount."));
        // Both modes store the schedule in one Firestore document. Fail before approval
        // if the configured principal would exceed the existing supported schedule size.
        if (amount.compareTo(slab.monthlyPrincipal().multiply(BigDecimal.valueOf(LoanRepaymentPreview.MAX_DURATION_MONTHS))) > 0) {
            throw new InvalidFinancialOperationException("The fixed monthly principal is too small for this amount. Increase the principal in the applicable slab.");
        }
        return new Snapshot(rate, amount, slab, config, timestamp);
    }

    public static BigDecimal monthlyInterest(BigDecimal principal, BigDecimal percent) {
        return principal.multiply(percent).movePointLeft(2).setScale(0, RoundingMode.HALF_UP);
    }

    public static List<LoanRepaymentSchedule> schedule(Snapshot terms, LocalDate firstDue, Integer dueDay,
            List<LoanRepaymentSchedule> recorded, LocalDate asOf) {
        Map<Integer, LoanRepaymentSchedule> byNumber = new HashMap<>();
        TreeMap<LocalDate, BigDecimal> regularReceipts = new TreeMap<>();
        TreeMap<LocalDate, BigDecimal> extraReceipts = new TreeMap<>();
        int lastRecorded = 0;
        for (LoanRepaymentSchedule row : recorded) {
            byNumber.put(row.getInstallmentNo(), row);
            if (row.getPrincipalReceipts() != null) {
                addReceipts(regularReceipts, row.getPrincipalReceipts());
            } else if (row.getPaidPrincipalAmount().signum() > 0) {
                regularReceipts.merge(row.getPaidDate() == null ? row.getDueDate() : row.getPaidDate(),
                        row.getPaidPrincipalAmount(), BigDecimal::add);
            }
            if (row.getCustomizePrepaymentReceipts() != null) addReceipts(extraReceipts, row.getCustomizePrepaymentReceipts());
            if (row.getPaidAmount().signum() > 0 || row.getCustomizePrepaymentReceipts() != null) {
                lastRecorded = Math.max(lastRecorded, row.getInstallmentNo());
            }
        }
        BigDecimal original = terms.originalLoanAmount();
        BigDecimal fixed = terms.applicableSlab().monthlyPrincipal();
        BigDecimal rate = terms.monthlyInterestPercent();
        BigDecimal scheduledPrincipal = ZERO;
        BigDecimal projected = null;
        BigDecimal interestCarried = ZERO;
        LocalDate previousDue = null;
        List<LoanRepaymentSchedule> result = new ArrayList<>();
        for (int i = 1; ; i++) {
            LocalDate due = FinancialCalculator.monthlyDueDate(firstDue, dueDay, i - 1);
            LoanRepaymentSchedule source = byNumber.get(i);
            boolean actual = !due.isAfter(asOf) || i <= lastRecorded;
            LocalDate through = due.isAfter(asOf) ? asOf : due;
            BigDecimal paidBefore = cumulative(regularReceipts, previousDue);
            BigDecimal extraBefore = cumulative(extraReceipts, previousDue);
            BigDecimal opening = projected == null ? original.subtract(paidBefore).subtract(extraBefore).max(ZERO) : projected;
            BigDecimal paidPrincipal = source == null ? ZERO : source.getPaidPrincipalAmount();
            BigDecimal paidInterest = source == null ? ZERO : source.getPaidInterestAmount();
            BigDecimal extraThrough = cumulative(extraReceipts, through);
            BigDecimal paidThrough = cumulative(regularReceipts, through);
            BigDecimal unallocated = original.subtract(scheduledPrincipal).subtract(extraThrough).max(ZERO);
            BigDecimal principal = fixed.min(unallocated).max(paidPrincipal);
            BigDecimal interest = monthlyInterest(opening, rate).max(paidInterest);
            BigDecimal principalCarried = projected == null
                    ? scheduledPrincipal.subtract(paidBefore).min(opening).max(ZERO) : ZERO;
            if (opening.signum() == 0 && i > lastRecorded) break;
            BigDecimal closing = actual ? original.subtract(paidThrough).subtract(extraThrough).max(ZERO)
                    : opening.min(original.subtract(paidThrough).subtract(extraThrough).max(ZERO))
                            .subtract(projected == null ? scheduledPrincipal.subtract(paidThrough).max(ZERO) : ZERO)
                            .subtract(principal).max(ZERO);
            LoanRepaymentSchedule row = row(source, i, due);
            row.setOpeningPrincipal(opening);
            row.setClosingPrincipal(closing);
            row.setScheduledPrincipalAmount(principal);
            row.setPrincipalAmount(principal);
            row.setInterestAmount(interest);
            row.setEmiAmount(principal.add(interest));
            row.setOriginalScheduledEmi(row.getEmiAmount());
            row.setTotalDue(row.getEmiAmount().add(row.getPenaltyAmount()));
            row.setMonthlyInterestRate(rate);
            row.setAnnualInterestRate(rate.multiply(BigDecimal.valueOf(12)));
            row.setPreviousPendingPrincipal(principalCarried);
            row.setPreviousPendingInterest(projected == null ? interestCarried : ZERO);
            row.setTotalPrincipalDue(principal.add(principalCarried));
            row.setTotalInterestDue(interest.add(row.getPreviousPendingInterest()));
            row.setPaidAmount(paidPrincipal.add(paidInterest).add(row.getPaidPenaltyAmount()));
            BigDecimal pendingPrincipal = principal.subtract(paidPrincipal).max(ZERO);
            BigDecimal pendingInterest = interest.subtract(paidInterest).max(ZERO);
            row.setPendingPrincipal(actual ? pendingPrincipal : ZERO);
            row.setPendingInterest(actual ? pendingInterest : ZERO);
            row.setRemainingPendingPrincipal(row.getPendingPrincipal());
            row.setRemainingPendingInterest(row.getPendingInterest());
            row.setOutstandingAmount((actual ? pendingPrincipal.add(pendingInterest) : ZERO)
                    .add(row.getPenaltyAmount().subtract(row.getPaidPenaltyAmount()).max(ZERO)));
            row.setStatus(!actual ? RepaymentStatus.UPCOMING
                    : row.getOutstandingAmount().signum() == 0 ? RepaymentStatus.PAID
                    : row.getPaidAmount().signum() > 0 ? RepaymentStatus.PARTIAL
                    : due.isBefore(asOf) ? RepaymentStatus.OVERDUE : RepaymentStatus.DUE);
            row.setFinalPrincipalPayment(principal.signum() > 0 && (closing.signum() == 0 || unallocated.compareTo(principal) == 0));
            result.add(row);
            scheduledPrincipal = scheduledPrincipal.add(principal);
            interestCarried = interestCarried.add(pendingInterest);
            previousDue = due;
            if (!actual) projected = closing;
            if (closing.signum() == 0 && i >= lastRecorded) break;
        }
        return result;
    }


    public static void reconcile(Loan loan, List<LoanRepaymentSchedule> rows) {
        BigDecimal totalInterest = ZERO;
        BigDecimal interestPaid = ZERO;
        BigDecimal principalPaid = ZERO;
        BigDecimal pendingPrincipal = ZERO;
        BigDecimal pendingInterest = ZERO;
        for (LoanRepaymentSchedule row : rows) {
            totalInterest = totalInterest.add(row.getInterestAmount());
            interestPaid = interestPaid.add(row.getPaidInterestAmount());
            principalPaid = principalPaid.add(row.getPaidPrincipalAmount());
            if (row.getCustomizePrepaymentReceipts() != null) {
                principalPaid = principalPaid.add(row.getCustomizePrepaymentReceipts().values().stream()
                        .reduce(ZERO, BigDecimal::add));
            }
            pendingPrincipal = pendingPrincipal.add(row.getPendingPrincipal());
            pendingInterest = pendingInterest.add(row.getPendingInterest());
        }
        BigDecimal principal = loan.getPrincipalAmount().subtract(principalPaid).max(ZERO);
        BigDecimal interest = totalInterest.subtract(interestPaid).max(ZERO);
        loan.setPrincipalPaid(principalPaid);
        loan.setInterestPaid(interestPaid);
        loan.setTotalInterest(totalInterest);
        loan.setTotalPayable(loan.getPrincipalAmount().add(totalInterest));
        loan.setTotalPaid(principalPaid.add(interestPaid));
        loan.setOutstandingPrincipal(principal);
        loan.setOutstandingInterest(interest);
        loan.setTotalOutstanding(principal.add(interest));
        loan.setPendingPrincipal(pendingPrincipal.min(principal));
        loan.setPendingInterest(pendingInterest);
        rows.stream().filter(row -> row.getEmiAmount().compareTo(row.getPaidAmount().subtract(row.getPaidPenaltyAmount())) > 0)
                .findFirst().ifPresent(row -> {
                    loan.setMonthlyInstallment(row.getEmiAmount());
                    loan.setNextDueDate(row.getDueDate());
                });
    }


    public static Quote foreclosure(Loan loan, List<LoanRepaymentSchedule> rows, LocalDate date, Charge charge) {
        Snapshot snapshot = loan.getSlabConfigurationSnapshot();
        LocalDate cutoff = dueInMonth(loan, date);
        List<Due> dues = new ArrayList<>();
        BigDecimal unpaidInterest = ZERO;
        BigDecimal penalties = ZERO;
        BigDecimal nextInterestPaid = ZERO;
        LocalDate lastPayment = null;
        long paid = 0;
        BigDecimal currentEmi = ZERO;
        for (LoanRepaymentSchedule row : rows) {
            LocalDate due = row.getDueDate();
            if (row.getPaidDate() != null && (lastPayment == null || row.getPaidDate().isAfter(lastPayment))) {
                lastPayment = row.getPaidDate();
            }
            if (due.isAfter(cutoff)) {
                if (nextInterestPaid.signum() == 0 && due.equals(dueInMonth(loan, cutoff.plusMonths(1)))) {
                    nextInterestPaid = row.getPaidInterestAmount();
                }
                continue;
            }
            BigDecimal interest = row.getInterestAmount().subtract(row.getPaidInterestAmount()).max(ZERO);
            BigDecimal principal = row.getScheduledPrincipalAmount().subtract(row.getPaidPrincipalAmount()).max(ZERO);
            BigDecimal penalty = row.getPenaltyAmount().subtract(row.getPaidPenaltyAmount()).max(ZERO);
            unpaidInterest = unpaidInterest.add(interest);
            penalties = penalties.add(penalty);
            if (row.getStatus() == RepaymentStatus.PAID) paid++;
            if (due.equals(cutoff)) currentEmi = row.getEmiAmount();
            if (due.equals(cutoff) || interest.add(principal).add(penalty).signum() > 0) {
                dues.add(new Due(row.getInstallmentNo(), due, row.getEmiAmount(), row.getInterestAmount(),
                        row.getScheduledPrincipalAmount(), row.getOpeningPrincipal(), row.getPaidAmount(), interest,
                        principal, interest.add(principal).add(penalty), Math.max(0, ChronoUnit.DAYS.between(due, date)), penalty,
                        row.getPaidPrincipalAmount(), snapshot.applicableSlab().monthlyPrincipal()));
            }
        }
        BigDecimal principal = loan.getOutstandingPrincipal();
        boolean addNextMonth = date.isAfter(cutoff) && principal.signum() > 0;
        BigDecimal additional = addNextMonth ? monthlyInterest(principal, snapshot.monthlyInterestPercent()) : ZERO;
        BigDecimal credits = additional.min(nextInterestPaid);
        BigDecimal payable = principal.add(unpaidInterest).add(additional).add(penalties).add(charge.payable()).subtract(credits);
        LocalDate interestThrough = addNextMonth ? dueInMonth(loan, cutoff.plusMonths(1)) : cutoff;
        return new Quote(Method.CUSTOMIZE_FIXED_PRINCIPAL, date, loan.getLoanId(), loan.getMemberName(), loan.getGroupName(),
                loan.getPrincipalAmount(), loan.getDisbursementDate(), loan.getStartDate(), 0, currentEmi,
                snapshot.monthlyInterestPercent(), snapshot.monthlyInterestPercent().multiply(BigDecimal.valueOf(12)), "MONTHLY",
                rows.size(), paid, lastPayment, loan.getPrincipalPaid(), loan.getInterestPaid(), ZERO, ZERO,
                interestThrough, 0, List.of(), cutoff.getDayOfMonth(), addNextMonth, List.copyOf(dues), principal, unpaidInterest,
                additional, penalties, charge, ZERO, credits, payable, ZERO, null, addNextMonth ? 1 : 0);
    }

    private static LocalDate dueInMonth(Loan loan, LocalDate date) {
        LocalDate firstDue = loan.getFirstEmiDueDate();
        int offset = Math.toIntExact(Math.max(0, ChronoUnit.MONTHS.between(YearMonth.from(firstDue), YearMonth.from(date))));
        return FinancialCalculator.monthlyDueDate(firstDue, loan.getEmiDueDay(), offset);
    }

    static MonthlyAccrual foreclosureContinuation(Loan loan, BigDecimal principal, LocalDate paidThrough, LocalDate date) {
        LocalDate cutoff = dueInMonth(loan, date);
        LocalDate newThrough = date.isAfter(cutoff) ? dueInMonth(loan, cutoff.plusMonths(1)) : cutoff;
        long months = principal.signum() == 0 ? 0
                : Math.max(0, ChronoUnit.MONTHS.between(YearMonth.from(paidThrough), YearMonth.from(newThrough)));
        return new MonthlyAccrual(months == 0 ? paidThrough : newThrough, months,
                monthlyInterest(principal, loan.getSlabConfigurationSnapshot().monthlyInterestPercent())
                        .multiply(BigDecimal.valueOf(months)));
    }

    record MonthlyAccrual(LocalDate through, long months, BigDecimal interest) {}

    private static void addReceipts(Map<LocalDate, BigDecimal> target, Map<String, BigDecimal> receipts) {
        receipts.forEach((day, amount) -> target.merge(LocalDate.parse(day), amount, BigDecimal::add));
    }

    private static BigDecimal cumulative(TreeMap<LocalDate, BigDecimal> amounts, LocalDate through) {
        return through == null ? ZERO : amounts.headMap(through, true).values().stream().reduce(ZERO, BigDecimal::add);
    }

    private static LoanRepaymentSchedule row(LoanRepaymentSchedule source, int index, LocalDate due) {
        LoanRepaymentSchedule row = new LoanRepaymentSchedule();
        row.setInstallmentNo(index);
        row.setDueDate(due);
        if (source != null) {
            row.setId(source.getId());
            row.setLoanId(source.getLoanId());
            row.setGroupId(source.getGroupId());
            row.setMemberId(source.getMemberId());
            row.setCreatedAt(source.getCreatedAt());
            row.setPaidPrincipalAmount(source.getPaidPrincipalAmount());
            row.setPaidInterestAmount(source.getPaidInterestAmount());
            row.setPenaltyAmount(source.getPenaltyAmount());
            row.setPaidPenaltyAmount(source.getPaidPenaltyAmount());
            row.setPrincipalReceipts(source.getPrincipalReceipts());
            row.setCustomizePrepaymentReceipts(source.getCustomizePrepaymentReceipts());
            row.setPrincipalPrepayment(source.getPrincipalPrepayment());
            row.setPostMaturityPrepayment(source.getPostMaturityPrepayment());
            row.setPaidDate(source.getPaidDate());
            row.setTransactionId(source.getTransactionId());
            row.setArrangementType(source.getArrangementType());
            row.setExceptionApprovedBy(source.getExceptionApprovedBy());
            row.setExceptionApprovedAt(source.getExceptionApprovedAt());
        }
        return row;
    }
}
