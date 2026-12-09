package com.bachatgat.service;

import com.bachatgat.dto.LoanApplicationRequest;
import com.bachatgat.dto.LoanApprovalRequest;
import com.bachatgat.dto.LoanRepaymentRequest;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.*;
import com.bachatgat.model.LoanSlabConfiguration.Slab;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.LoanScheduleCalculatorSupport;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CustomizeLoanLifecycleTest {
    private final FirestoreDataService data = new FirestoreDataService(null, null, new ObjectMapper().findAndRegisterModules());
    private final AuditService audit = new AuditService(data);
    private final TransactionService transactions = new TransactionService(data);
    private final NotificationService notifications = new NotificationService(data);
    private final LoanApplicationService applications = new LoanApplicationService(data, transactions, notifications, audit, new GroupFundService(data));
    private final LoanService loans = new LoanService(data, transactions, notifications, audit, null, null);
    private final LocalDate today = LoanScheduleCalculatorSupport.today();
    private Group group;

    @BeforeEach
    void setUp() {
        group = new Group();
        group.setGroupName("Test group");
        group.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
        group.setCustomizeMonthlyInterestPercent(BigDecimal.ONE);
        group.setMaxLoanAmount(bd(500000));
        group.setMaxLoanAmountPerMember(bd(500000));
        group.setMaxOutstandingLoanAmount(bd(500000));
        data.saveGroup(group);
        Member borrower = new Member();
        borrower.setMemberId("CUSTOM-BORROWER");
        borrower.setFullName("Borrower");
        borrower.setGroupId(group.getId());
        borrower.setTotalSavingsBalance(bd(1000000));
        data.saveMember(borrower);
    }

    @Test
    void topUpUsesActualPrincipalAndNewVersionWithoutTouchingTheOldSnapshot() {
        Loan old = applications.approveApplication(apply(276000, null).getId(), terms(276000), "admin");
        assertEquals(0, old.getDurationMonths());
        assertEquals(LoanCalculationMode.CUSTOMIZE, old.getLoanCalculationMode());
        assertMoney(6000, old.getSlabConfigurationSnapshot().applicableSlab().monthlyPrincipal());
        loans.recordRepayment(old.getId(), new LoanRepaymentRequest(bd(8760), today, "CASH", "first-custom"), "admin");
        assertMoney(270000, loans.getLoanById(old.getId()).getOutstandingPrincipal());
        assertThrows(InvalidFinancialOperationException.class, () -> loans.recordRepayment(old.getId(),
                new LoanRepaymentRequest(bd(8760), today, "CASH", "first-custom"), "admin"));

        group.setCustomizeMonthlyInterestPercent(bd(2));
        data.saveGroup(group);
        data.saveLoanSlabs(group.getId(), List.of(new Slab(bd(350001), bd(400000), bd(7500))), 0, "admin");
        assertMoney(2700, loans.getLoanSchedule(old.getId()).get(1).getInterestAmount());
        assertThrows(InvalidFinancialOperationException.class, () -> apply(140000, old.getId()));
        assertThrows(IllegalArgumentException.class,
                () -> data.saveLoanSlabs(group.getId(), List.of(new Slab(bd(1), bd(500000), bd(5000))), 0, "admin"));

        var terms = terms(100000);
        terms.setExpectedOutstandingPrincipal(bd(270000));
        Loan replacement = applications.approveApplication(apply(100000, old.getId()).getId(), terms, "admin");
        assertMoney(370000, replacement.getOutstandingPrincipal());
        assertMoney(7500, replacement.getSlabConfigurationSnapshot().applicableSlab().monthlyPrincipal());
        assertMoney(2, replacement.getInterestRate());
        assertEquals(LoanStatus.CLOSED, loans.getLoanById(old.getId()).getStatus());
        assertMoney(6000, loans.getLoanById(old.getId()).getSlabConfigurationSnapshot().applicableSlab().monthlyPrincipal());
        assertTrue(loans.getLoanSchedule(old.getId()).stream().noneMatch(row -> row.getStatus() == RepaymentStatus.UPCOMING));
        assertMoney(370000, data.getLoansByGroupId(group.getId()).stream()
                .filter(LoanScheduleCalculatorSupport::isServicing).map(Loan::getOutstandingPrincipal)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Test
    void delayedDisbursementRetainsMonthlyInterestAndPostsOnlyOnce() {
        var terms = terms(50000);
        terms.setDisburseImmediately(false);
        Loan approved = applications.approveApplication(apply(50000, null).getId(), terms, "admin");
        Loan active = loans.disburseLoan(approved.getId(), today, "CASH", "custom-disbursement", "admin");
        assertEquals(LoanStatus.ACTIVE, active.getStatus());
        assertMoney(500, loans.getLoanSchedule(active.getId()).getFirst().getInterestAmount());
        assertThrows(InvalidFinancialOperationException.class,
                () -> loans.disburseLoan(active.getId(), today, "CASH", "custom-disbursement", "admin"));
    }

    private LoanApplication apply(int amount, String topUp) {
        var request = new LoanApplicationRequest();
        request.setRequestedAmount(bd(amount));
        request.setPurpose("Test");
        request.setTopUpLoanId(topUp);
        return applications.submitApplication("CUSTOM-BORROWER", group.getId(), request);
    }

    private LoanApprovalRequest terms(int amount) {
        var request = new LoanApprovalRequest();
        request.setStartDate(today);
        request.setDisbursementDate(today);
        request.setFirstEmiDueDate(today.plusDays(4));
        request.setApprovedAmount(bd(amount));
        request.setDurationMonths(null);
        return request;
    }

    private static BigDecimal bd(long value) { return BigDecimal.valueOf(value); }
    private static void assertMoney(long expected, BigDecimal actual) {
        assertEquals(0, bd(expected).compareTo(actual), () -> "Expected " + expected + ", received " + actual);
    }
}
