package com.bachatgat.service;

import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.Transaction;
import com.bachatgat.model.TransactionType;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static java.math.BigDecimal.ZERO;

final class LoanForeclosureCalculator {
    private static final int CUTOFF = 10;
    private static final BigDecimal MONTHS = BigDecimal.valueOf(12);
    private static final BigDecimal DAYS = BigDecimal.valueOf(365);
    private static final MathContext PRECISION = MathContext.DECIMAL128;

    private LoanForeclosureCalculator() {}

    static Quote calculate(Loan loan, List<LoanRepaymentSchedule> rows, List<Transaction> receipts,
                           QuoteRequest request, Charge charge) {
        LocalDate date = request.valueDate();
        LocalDate start = loan.getStartDate() == null ? loan.getDisbursementDate() : loan.getStartDate();
        boolean monthly = "MONTHLY".equalsIgnoreCase(loan.getInterestRateBasis());
        BigDecimal annualRate = monthly ? loan.getInterestRate().multiply(MONTHS) : loan.getInterestRate();
        BigDecimal monthlyRate = monthly ? loan.getInterestRate() : annualRate.divide(MONTHS, PRECISION);
        BigDecimal principal = loan.getOutstandingPrincipal();
        BigDecimal interestPool = rows.stream().map(LoanRepaymentSchedule::getPaidInterestAmount)
                .reduce(ZERO, BigDecimal::add);
        BigDecimal principalPool = rows.stream().map(LoanRepaymentSchedule::getPaidPrincipalAmount)
                .reduce(ZERO, BigDecimal::add);
        BigDecimal unpaidInterest = ZERO;
        BigDecimal penalties = ZERO;
        BigDecimal advance = ZERO;
        long paid = 0;
        LocalDate through = loan.isActual365FirstInstallment() ? loan.getDisbursementDate() : start;
        List<Due> dues = new ArrayList<>();
        for (LoanRepaymentSchedule row : rows) {
            BigDecimal scheduledPrincipal = nz(row.getScheduledPrincipalAmount());
            BigDecimal scheduledInterest = nz(row.getInterestAmount());
            BigDecimal emi = scheduledPrincipal.add(scheduledInterest);
            if (row.getDueDate().isAfter(date)) {
                // An advance can already have settled part or all of a future period.
                advance = advance.add(row.getPaidPrincipalAmount()).add(row.getPaidInterestAmount());
                if (row.getPaidInterestAmount().signum() > 0 && interestPool.compareTo(scheduledInterest) >= 0) {
                    through = row.getDueDate();
                    interestPool = interestPool.subtract(scheduledInterest);
                }
                if (emi.signum() > 0 && row.getPaidPrincipalAmount().compareTo(scheduledPrincipal) >= 0
                        && row.getPaidInterestAmount().compareTo(scheduledInterest) >= 0) paid++;
                continue;
            }
            through = row.getDueDate().isAfter(through) ? row.getDueDate() : through;
            BigDecimal settledInterest = interestPool.min(scheduledInterest);
            BigDecimal settledPrincipal = principalPool.min(scheduledPrincipal);
            interestPool = interestPool.subtract(settledInterest);
            principalPool = principalPool.subtract(settledPrincipal);
            BigDecimal openInterest = scheduledInterest.subtract(settledInterest);
            BigDecimal openPrincipal = scheduledPrincipal.subtract(settledPrincipal);
            BigDecimal penalty = row.getPenaltyAmount().subtract(row.getPaidPenaltyAmount()).max(ZERO);
            unpaidInterest = unpaidInterest.add(openInterest);
            penalties = penalties.add(penalty);
            if (openInterest.add(openPrincipal).add(penalty).signum() > 0) {
                dues.add(new Due(row.getInstallmentNo(), row.getDueDate(), emi, scheduledInterest, scheduledPrincipal,
                        row.getOpeningPrincipal(), settledInterest.add(settledPrincipal).add(row.getPaidPenaltyAmount()),
                        openInterest, openPrincipal, openInterest.add(openPrincipal).add(penalty),
                        ChronoUnit.DAYS.between(row.getDueDate(), date), penalty));
            } else if (emi.signum() > 0) {
                paid++;
            }
        }
        boolean standard = request.method() == Method.STANDARD_ACTUAL_365;
        boolean applyMonth = !standard && date.getDayOfMonth() > CUTOFF && principal.signum() > 0
                && !through.isAfter(date);
        List<Accrual> periods = standard ? intervals(through, date, principal, receipts) : List.of();
        BigDecimal additional = standard
                ? periods.stream().map(period -> period.principal().multiply(BigDecimal.valueOf(period.days())))
                        .reduce(ZERO, BigDecimal::add).multiply(annualRate.movePointLeft(2)).divide(DAYS, PRECISION)
                : applyMonth ? principal.multiply(monthlyRate.movePointLeft(2)) : ZERO;
        // Partial advance interest already posted toward the next unearned period offsets new interest.
        BigDecimal credits = money(interestPool.min(additional));
        BigDecimal payable = money(principal.add(unpaidInterest).add(additional).add(penalties)
                .add(charge.payable()).subtract(credits));
        BigDecimal extra = receipts.stream().filter(t -> t.getType() == TransactionType.EXTRA_LOAN_PAYMENT
                        || t.getType() == TransactionType.LOAN_EXTRA_PAYMENT)
                .map(Transaction::getPrincipalAmount).reduce(ZERO, BigDecimal::add);
        extra = extra.max(rows.stream().map(row -> row.getPrincipalPrepayment().add(row.getPostMaturityPrepayment()))
                .reduce(ZERO, BigDecimal::add));
        LocalDate last = rows.stream().filter(row -> nz(row.getPaidAmount()).signum() > 0)
                .map(LoanRepaymentSchedule::getPaidDate).filter(java.util.Objects::nonNull)
                .max(LocalDate::compareTo).orElse(null);
        return new Quote(request.method(), date, loan.getLoanId(), loan.getMemberName(), loan.getGroupName(),
                loan.getPrincipalAmount(), loan.getDisbursementDate(), start, loan.getDurationMonths(),
                loan.getMonthlyInstallment(), monthlyRate, annualRate, monthly ? "MONTHLY" : "ANNUAL",
                rows.size(), paid, last, loan.getPrincipalPaid(), loan.getInterestPaid(), extra, advance, through,
                periods.stream().mapToLong(Accrual::days).sum(), periods, CUTOFF, applyMonth, List.copyOf(dues),
                money(principal), money(unpaidInterest), money(additional), money(penalties), charge, money(ZERO),
                credits, payable, money(ZERO), null, applyMonth ? 1 : 0);
    }

    static Balance balance(Quote quote) {
        return new Balance(quote.principal(), quote.unpaidInterest(),
                quote.additionalInterest().subtract(quote.credits()), quote.penalties(), quote.charge().payable());
    }

    static Quote reprice(Quote basis, Balance before, LocalDate from, LocalDate date, Loan loan) {
        LocalDate through = basis.interestThrough().isAfter(from) ? basis.interestThrough() : from;
        BigDecimal increment = ZERO;
        long months = 0;
        List<Accrual> periods = List.of();
        if (basis.method() == Method.STANDARD_ACTUAL_365 && through.isBefore(date) && before.principal().signum() > 0) {
            long days = ChronoUnit.DAYS.between(through, date);
            periods = List.of(new Accrual(through, date, days, before.principal()));
            increment = before.principal().multiply(basis.annualRate().movePointLeft(2))
                    .multiply(BigDecimal.valueOf(days)).divide(DAYS, PRECISION);
        } else if (basis.method() == Method.CUSTOMIZE_FIXED_PRINCIPAL) {
            var accrual = CustomizeLoanCalculator.foreclosureContinuation(loan, before.principal(), basis.interestThrough(), date);
            through = accrual.through();
            months = accrual.months();
            increment = accrual.interest();
        } else if (basis.method() == Method.CUSTOM_MONTH_WISE && before.principal().signum() > 0) {
            // The monthly charge is earned once when the value-date interval crosses the 11th.
            LocalDate cutoff = through.withDayOfMonth(basis.cutoffDay() + 1);
            if (!cutoff.isAfter(through)) cutoff = cutoff.plusMonths(1);
            months = cutoff.isAfter(date) ? 0 : ChronoUnit.MONTHS.between(cutoff, date) + 1;
            increment = before.principal().multiply(basis.monthlyRate().movePointLeft(2)).multiply(BigDecimal.valueOf(months));
        }
        Charge original = basis.charge();
        Charge charge = new Charge(original.policy(), original.base(), original.calculated(), before.charge(),
                original.waiverReason(), original.waivedBy());
        BigDecimal additional = before.additional().add(money(increment));
        return new Quote(basis.method(), date, basis.loanId(), basis.memberName(), basis.groupName(), basis.originalPrincipal(),
                basis.disbursementDate(), basis.startDate(), basis.tenure(), basis.emi(), basis.monthlyRate(), basis.annualRate(),
                basis.rateBasis(), basis.scheduled(), basis.paid(), basis.lastPaymentDate(), loan.getPrincipalPaid(),
                loan.getInterestPaid(), basis.extraPrincipal(), basis.appliedAdvance(), through, periods.stream().mapToLong(Accrual::days).sum(),
                periods, basis.cutoffDay(), months > 0, basis.dues(), before.principal(), before.contractual(),
                additional, before.penalties(), charge, basis.otherFees(), money(ZERO),
                before.total().add(money(increment)), money(ZERO), money(increment), months);
    }

    static Quote withPayable(Quote quote, BigDecimal payable) {
        return new Quote(quote.method(), quote.valueDate(), quote.loanId(), quote.memberName(), quote.groupName(), quote.originalPrincipal(),
                quote.disbursementDate(), quote.startDate(), quote.tenure(), quote.emi(), quote.monthlyRate(), quote.annualRate(),
                quote.rateBasis(), quote.scheduled(), quote.paid(), quote.lastPaymentDate(), quote.principalPaid(),
                quote.interestPaid(), quote.extraPrincipal(), quote.appliedAdvance(), quote.interestThrough(), quote.elapsedDays(),
                quote.accrualPeriods(), quote.cutoffDay(), quote.monthApplied(), quote.dues(), quote.principal(), quote.unpaidInterest(),
                quote.additionalInterest(), quote.penalties(), quote.charge(), quote.otherFees(), quote.credits(), payable,
                quote.payable().subtract(payable), quote.interestSinceReceipt(), quote.additionalMonths());
    }


    // Value-date convention: the start date is excluded and the end date is included.
    // A principal receipt reduces the balance for days after its value date.
    private static List<Accrual> intervals(LocalDate from, LocalDate through, BigDecimal outstanding,
                                           List<Transaction> receipts) {
        if (!from.isBefore(through)) return List.of();
        var reductions = receipts.stream().filter(t -> t.getDate().isAfter(from) && !t.getDate().isAfter(through))
                .filter(t -> nz(t.getPrincipalAmount()).signum() > 0)
                .sorted(Comparator.comparing(Transaction::getDate)).toList();
        BigDecimal balance = reductions.stream().map(Transaction::getPrincipalAmount).reduce(outstanding, BigDecimal::add);
        List<Accrual> result = new ArrayList<>();
        LocalDate cursor = from;
        for (Transaction receipt : reductions) {
            if (cursor.isBefore(receipt.getDate())) {
                result.add(new Accrual(cursor, receipt.getDate(), ChronoUnit.DAYS.between(cursor, receipt.getDate()), balance));
            }
            balance = balance.subtract(receipt.getPrincipalAmount());
            cursor = receipt.getDate();
        }
        if (cursor.isBefore(through)) {
            result.add(new Accrual(cursor, through, ChronoUnit.DAYS.between(cursor, through), balance));
        }
        return List.copyOf(result);
    }

    static BigDecimal money(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? ZERO : value;
    }
}
