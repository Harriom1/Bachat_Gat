package com.bachatgat.service;

import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanCalculationMode;
import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.LoanSlabConfiguration.Slab;
import com.bachatgat.model.LoanForeclosure.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static java.math.BigDecimal.ZERO;
import static org.junit.jupiter.api.Assertions.*;

class CustomizeLoanCalculatorTest {
    private static final LocalDate FIRST = LocalDate.of(2026, 1, 10);
    private static final Charge NO_FEE = new Charge(
            new ChargePolicy(ChargeType.NONE, ZERO, null, null, null), ZERO, ZERO, ZERO, null, null);

    @Test
    void validatesSlabBoundariesAndIntentionalGaps() {
        for (long[] row : new long[][] {{50000,1000},{50001,2000},{100000,2000},{100001,3000},
                {400000,8000},{370000,8000},{260000,6000}}) {
            assertMoney(row[1], loan(row[0]).getSlabConfigurationSnapshot().applicableSlab().monthlyPrincipal());
        }
        for (long invalid : new long[]{-1,0,400001}) {
            assertThrows(InvalidFinancialOperationException.class, () -> loan(invalid));
        }
        assertThrows(InvalidFinancialOperationException.class, () -> CustomizeLoanCalculator.snapshot(
                new BigDecimal("50000.50"), BigDecimal.ONE, DefaultLoanSlabs.GLOBAL, null));
        assertThrows(InvalidFinancialOperationException.class, () -> CustomizeLoanCalculator.validateSlabs(
                List.of(new Slab(ZERO, bd(100), bd(10)), new Slab(bd(100), bd(200), bd(20)))));
        assertThrows(InvalidFinancialOperationException.class, () -> CustomizeLoanCalculator.validateSlabs(
                List.of(new Slab(bd(100), bd(10), bd(10)))));
        assertThrows(InvalidFinancialOperationException.class, () -> CustomizeLoanCalculator.validateRate(ZERO));
    }

    @Test
    void reproducesEveryPeriodAndCapsTheFinalPrincipal() {
        var rows = schedule(loan(260000), List.of(), FIRST.minusDays(1));
        assertEquals(44, rows.size());
        long opening = 260000;
        for (var row : rows) {
            long interest = opening / 100;
            long principal = Math.min(6000, opening);
            assertMoney(opening, row.getOpeningPrincipal());
            assertMoney(interest, row.getInterestAmount());
            assertMoney(principal, row.getScheduledPrincipalAmount());
            assertMoney(principal + interest, row.getEmiAmount());
            opening -= principal;
            assertMoney(opening, row.getClosingPrincipal());
        }
        assertMoney(2000, rows.getLast().getPrincipalAmount());
        assertTrue(rows.getLast().isFinalPrincipalPayment());
        assertEquals(0, opening);
        assertMoney(123, CustomizeLoanCalculator.monthlyInterest(bd(12345), BigDecimal.ONE));
        assertMoney(124, CustomizeLoanCalculator.monthlyInterest(bd(12350), BigDecimal.ONE));
    }

    @Test
    void carriesMissedPrincipalAndInterestWithoutCompounding() {
        Loan loan = loan(260000);
        var initial = schedule(loan, List.of(), FIRST);
        var first = initial.getFirst();
        first.setPaidDate(FIRST);
        first.setPaidPrincipalAmount(bd(3000));
        first.setPaidInterestAmount(bd(1000));
        first.setPaidAmount(bd(4000));
        var missed = schedule(loan, initial, FIRST.plusMonths(2));
        assertMoney(257000, missed.get(1).getOpeningPrincipal());
        assertMoney(2570, missed.get(1).getInterestAmount());
        assertMoney(3000, missed.get(1).getPreviousPendingPrincipal());
        assertMoney(1600, missed.get(1).getPreviousPendingInterest());
        assertMoney(257000, missed.get(2).getOpeningPrincipal());
        assertMoney(2570, missed.get(2).getInterestAmount());
        assertMoney(9000, missed.get(2).getPreviousPendingPrincipal());
        assertMoney(4170, missed.get(2).getPreviousPendingInterest());
        assertMoney(257000, missed.get(2).getClosingPrincipal());
    }

    @Test
    void pricesForeclosureBeforeOnAndAfterTheContractualDueDate() {
        Loan loan = loan(260000);
        LocalDate third = FIRST.plusMonths(2);
        var rows = schedule(loan, List.of(), FIRST.minusDays(1));
        settle(rows.get(0));
        settle(rows.get(1));
        loan.setOutstandingPrincipal(bd(248000));
        assertMoney(250480, quote(loan, rows, third.minusDays(1)).payable());
        assertMoney(250480, quote(loan, rows, third).payable());
        assertMoney(252960, quote(loan, rows, third.plusDays(1)).payable());
        settle(rows.get(2));
        loan.setOutstandingPrincipal(bd(242000));
        assertMoney(242000, quote(loan, rows, third).payable());
        var after = quote(loan, rows, third.plusDays(1));
        assertMoney(244420, after.payable());
        assertMoney(2420, after.additionalInterest());
        assertMoney(0, after.unpaidInterest());
    }

    private Quote quote(Loan loan, List<LoanRepaymentSchedule> previous, LocalDate date) {
        return CustomizeLoanCalculator.foreclosure(loan, schedule(loan, previous, date), date, NO_FEE);
    }

    private List<LoanRepaymentSchedule> schedule(Loan loan, List<LoanRepaymentSchedule> previous, LocalDate date) {
        return CustomizeLoanCalculator.schedule(loan.getSlabConfigurationSnapshot(), FIRST, 10, previous, date);
    }

    private Loan loan(long amount) {
        Loan loan = new Loan();
        loan.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
        loan.setSlabConfigurationSnapshot(CustomizeLoanCalculator.snapshot(bd(amount), BigDecimal.ONE,
                DefaultLoanSlabs.GLOBAL, LocalDateTime.of(2025, 12, 10, 10, 0)));
        loan.setFirstEmiDueDate(FIRST);
        loan.setEmiDueDay(10);
        loan.setPrincipalAmount(bd(amount));
        loan.setOutstandingPrincipal(bd(amount));
        loan.setStartDate(FIRST.minusMonths(1));
        loan.setDisbursementDate(loan.getStartDate());
        return loan;
    }

    private void settle(LoanRepaymentSchedule row) {
        row.setPaidDate(row.getDueDate());
        row.setPaidAmount(row.getEmiAmount());
        row.setPaidPrincipalAmount(row.getPrincipalAmount());
        row.setPaidInterestAmount(row.getInterestAmount());
    }

    private static BigDecimal bd(long amount) { return BigDecimal.valueOf(amount); }
    private static void assertMoney(long expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), () -> "Expected " + expected + ", received " + actual);
    }
}
