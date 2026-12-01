package com.bachatgat.service;

import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.Transaction;
import com.bachatgat.model.TransactionType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static java.math.BigDecimal.ZERO;
import static org.junit.jupiter.api.Assertions.*;

class LoanForeclosureCalculatorTest {
    private static final LocalDate FIRST = LocalDate.of(2024, 2, 10);

    @ParameterizedTest
    @CsvSource({"1,9211.51", "10,9211.51", "11,9303.63", "15,9303.63", "29,9303.63"})
    void customCutoffAfterPostedEmi(int day, String payable) {
        Loan loan = loan("9211.51");
        var receipt = row(FIRST, true);
        var quote = quote(loan, List.of(receipt), List.of(), Method.CUSTOM_MONTH_WISE, FIRST.withDayOfMonth(day));
        assertMoney(payable, quote.payable());
        assertEquals(day > 10, quote.monthApplied());
        assertEquals(1, quote.paid());
        assertTrue(quote.dues().isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"10,10100.00", "11,10200.00"})
    void missedEmiIsItemizedWithoutAddingPrincipalTwice(int day, String payable) {
        var quote = quote(loan("10000"), List.of(row(FIRST, false)), List.of(),
                Method.CUSTOM_MONTH_WISE, FIRST.withDayOfMonth(day));
        assertMoney(payable, quote.payable());
        assertMoney("888.49", quote.dues().getFirst().emi());
        assertMoney("788.49", quote.dues().getFirst().unpaidPrincipal());
        assertMoney("100", quote.unpaidInterest());
    }

    @ParameterizedTest
    @ValueSource(ints = {2, 3})
    void multipleMissedPeriodsIgnoreCarriedAmounts(int count) {
        var rows = java.util.stream.IntStream.range(0, count).mapToObj(i -> {
            var row = row(FIRST.plusMonths(i), false);
            row.setPrincipalAmount(decimal("788.49").multiply(BigDecimal.valueOf(i + 1)));
            row.setTotalInterestDue(BigDecimal.valueOf(100L * (i + 1)));
            row.setPenaltyAmount(BigDecimal.TEN);
            return row;
        }).toList();
        LocalDate asOf = rows.getLast().getDueDate().plusDays(1);
        for (Method method : Method.values()) {
            var quote = quote(loan("10000"), rows, List.of(), method, asOf);
            assertMoney(String.valueOf(count * 100), quote.unpaidInterest());
            assertMoney(String.valueOf(count * 10), quote.penalties());
            assertMoney("10000", quote.principal());
            assertEquals(count, quote.dues().size());
        }
    }

    @ParameterizedTest
    @CsvSource({"0,9211.51", "1,9214.54", "5,9226.65", "15,9256.94", "30,9302.36"})
    void actual365UsesElapsedDaysEvenInLeapYear(int days, String payoff) {
        var quote = quote(loan("9211.51"), List.of(row(FIRST, true)), List.of(),
                Method.STANDARD_ACTUAL_365, FIRST.plusDays(days));
        assertEquals(days, quote.elapsedDays());
        assertMoney("12", quote.annualRate());
        assertMoney(payoff, quote.payable());
    }

    @Test
    void standardSplitsAccrualWhenAnExtraPrincipalPaymentIsPosted() {
        Transaction extra = new Transaction();
        extra.setType(TransactionType.EXTRA_LOAN_PAYMENT);
        extra.setDate(FIRST.plusDays(2));
        extra.setPrincipalAmount(decimal("1000"));
        var quote = quote(loan("8211.51"), List.of(row(FIRST, true)), List.of(extra),
                Method.STANDARD_ACTUAL_365, FIRST.plusDays(5));
        assertEquals(2, quote.accrualPeriods().size());
        assertMoney("9211.51", quote.accrualPeriods().getFirst().principal());
        assertMoney("8211.51", quote.accrualPeriods().getLast().principal());
        assertMoney("14.16", quote.additionalInterest());
        assertMoney("1000", quote.extraPrincipal());
    }

    @Test
    void appliedAdvancePreventsRechargingItsPeriod() {
        var early = row(FIRST.plusMonths(1), true);
        early.setPaidDate(FIRST.plusDays(1));
        var loan = loan("8423.02");
        for (Method method : Method.values()) {
            var quote = quote(loan, List.of(row(FIRST, true), early), List.of(), method, FIRST.plusDays(5));
            assertMoney("0", quote.additionalInterest());
            assertMoney("888.49", quote.appliedAdvance());
            assertMoney("8423.02", quote.payable());
        }
    }

    private static Quote quote(Loan loan, List<LoanRepaymentSchedule> rows, List<Transaction> receipts,
                               Method method, LocalDate date) {
        return LoanForeclosureCalculator.calculate(loan, rows, receipts, new QuoteRequest(method, date, null),
                new Charge(new ChargePolicy(ChargeType.NONE, ZERO, null, null, null), loan.getOutstandingPrincipal(),
                        ZERO, ZERO, null, null));
    }

    private static Loan loan(String outstanding) {
        var loan = new Loan();
        loan.setStartDate(FIRST.minusMonths(1));
        loan.setDisbursementDate(loan.getStartDate());
        loan.setPrincipalAmount(decimal("10000"));
        loan.setOutstandingPrincipal(decimal(outstanding));
        loan.setInterestRateBasis("MONTHLY");
        loan.setInterestRate(BigDecimal.ONE);
        return loan;
    }

    private static LoanRepaymentSchedule row(LocalDate date, boolean paid) {
        var row = new LoanRepaymentSchedule();
        row.setDueDate(date);
        row.setOpeningPrincipal(decimal("10000"));
        row.setInterestAmount(decimal("100"));
        row.setScheduledPrincipalAmount(decimal("788.49"));
        if (paid) {
            row.setPaidAmount(decimal("888.49"));
            row.setPaidDate(date.isAfter(FIRST) ? FIRST : FIRST.minusDays(10));
            row.setPaidInterestAmount(decimal("100"));
            row.setPaidPrincipalAmount(decimal("788.49"));
        }
        return row;
    }

    static BigDecimal decimal(String amount) {
        return new BigDecimal(amount);
    }

    static void assertMoney(String expected, BigDecimal amount) {
        assertEquals(0, decimal(expected).compareTo(amount), () -> "Expected " + expected + ", got " + amount);
    }
}
