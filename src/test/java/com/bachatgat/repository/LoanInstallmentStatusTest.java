package com.bachatgat.repository;

import com.bachatgat.model.LoanRepaymentSchedule;
import com.bachatgat.model.RepaymentStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class LoanInstallmentStatusTest {
    private static final YearMonth DECEMBER = YearMonth.of(2026, 12);
    private static final LocalDate TODAY = DECEMBER.atDay(11);

    @Test
    void fullDecemberEmiRemainsPaidWhenJanuaryIsUpcoming() {
        var december = installment(DECEMBER.atDay(10), RepaymentStatus.PAID, "7480");
        var january = installment(DECEMBER.plusMonths(1).atDay(10), RepaymentStatus.UPCOMING, "0");
        var rows = List.of(december, january);
        assertEquals(RepaymentStatus.PAID, LoanScheduleCalculatorSupport.installmentStatus(rows, DECEMBER, TODAY));
        assertEquals(RepaymentStatus.UPCOMING, LoanScheduleCalculatorSupport.installmentStatus(rows, DECEMBER.plusMonths(1), TODAY));
        assertNull(LoanScheduleCalculatorSupport.installmentStatus(rows, DECEMBER.minusMonths(1), TODAY));
    }

    @Test
    void interestOnlyOrPrincipalOnlyPaymentIsPartialEvenAfterDueDate() {
        var interest = installment(DECEMBER.atDay(10), RepaymentStatus.OVERDUE, "2480");
        var principal = installment(DECEMBER.atDay(10), RepaymentStatus.PARTIAL, "5000");
        var unpaid = installment(DECEMBER.atDay(10), RepaymentStatus.UPCOMING, "0");
        assertEquals(RepaymentStatus.PARTIAL, LoanScheduleCalculatorSupport.installmentStatus(List.of(interest), DECEMBER, TODAY));
        assertEquals(RepaymentStatus.PARTIAL, LoanScheduleCalculatorSupport.installmentStatus(List.of(principal), DECEMBER, TODAY));
        assertEquals(RepaymentStatus.OVERDUE, LoanScheduleCalculatorSupport.installmentStatus(List.of(unpaid), DECEMBER, TODAY));
    }

    private static LoanRepaymentSchedule installment(LocalDate dueDate, RepaymentStatus status, String paid) {
        var row = new LoanRepaymentSchedule();
        row.setDueDate(dueDate);
        row.setStatus(status);
        row.setPaidAmount(new BigDecimal(paid));
        return row;
    }
}
