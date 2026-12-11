package com.bachatgat.scheduler;

import com.bachatgat.dto.LoanApplicationRequest;
import com.bachatgat.dto.LoanApprovalRequest;
import com.bachatgat.dto.LoanExtraPaymentRequest;
import com.bachatgat.dto.LoanRepaymentRequest;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.*;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.LoanScheduleCalculatorSupport;
import com.bachatgat.service.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LoanDatesTopUpIntegrationTest {
    private final FirestoreDataService data = new FirestoreDataService(null, null, new ObjectMapper().findAndRegisterModules());
    private final AuditService audit = new AuditService(data);
    private final TransactionService transactions = new TransactionService(data);
    private final NotificationService notifications = new NotificationService(data);
    private final GroupFundService funds = new GroupFundService(data);
    private final LoanApplicationService applications = new LoanApplicationService(data, transactions, notifications, audit, funds);
    private final LoanService loans = new LoanService(data, transactions, notifications, audit, null, null);
    private final ScheduledJobsService scheduler = new ScheduledJobsService(data, null, notifications);
    private final LocalDate today = LoanScheduleCalculatorSupport.today();
    private Group group;
    private Member member;

    @BeforeEach
    void setUp() {
        group = group("Bachatgat Mitri Sankpla");
        member = member("MEM-001", group);
    }

    @Test
    void groupDefaultsAndManualDatesAreScopedAndPersistAcrossScheduleRebuilds() {
        Group other = group("Other Bachat Gat");
        other.setLoanDueDay(18);
        other.setLoanLatePenalty(new BigDecimal("25.50"));
        data.saveGroup(other);
        group.setDefaultLoanStartDate(LocalDate.of(2026, 12, 1));
        group.setDefaultFirstEmiDueDate(LocalDate.of(2026, 12, 10));
        data.saveGroup(group);
        LoanApplication app = apply(member, 12_000, null);
        assertEquals("2026-12-01", applications.getApprovalDetails(app).get("defaultLoanStartDate"));
        assertEquals("2026-12-10", applications.getApprovalDetails(app).get("defaultFirstEmiDueDate"));
        assertEquals(10, applications.getApprovalDetails(app).get("dueDay"));
        assertEquals(new BigDecimal("100"), applications.getApprovalDetails(app).get("penalty"));
        LoanApplication otherApp = apply(member("MEM-002", other), 5_000, null);
        assertEquals(18, applications.getApprovalDetails(otherApp).get("dueDay"));
        assertFalse(applications.getApprovalDetails(otherApp).containsKey("defaultLoanStartDate"));
        assertEquals(new BigDecimal("25.50"), applications.getApprovalDetails(otherApp).get("penalty"));

        var request = terms(12_000, 3, today.minusDays(2), today.plusDays(12), "100");
        request.setFirstEmiDueDate(null);
        assertThrows(InvalidFinancialOperationException.class,
                () -> applications.approveApplication(app.getId(), request, "admin"));
        request.setFirstEmiDueDate(today.plusDays(12));
        Loan loan = applications.approveApplication(app.getId(), request, "admin");
        assertEquals(today.minusDays(2), loan.getStartDate());
        assertEquals(today.plusDays(12), loan.getNextDueDate());
        var rows = loans.getLoanSchedule(loan.getId());
        assertEquals(today.plusDays(12).plusMonths(1), rows.get(1).getDueDate());
        assertMoney("55.23", rows.getFirst().getInterestAmount());
    }

    @Test
    void monthlyGroupRateChangesFromTheEffectiveMonthAndOverridesRequestRates() {
        group.setMonthlyLoanInterestRate(new BigDecimal("1.5"));
        data.saveGroup(group);
        var masterData = new MasterDataService(data, audit);
        var nextRules = new com.bachatgat.dto.MasterDataDTO();
        nextRules.setCollectionDueDay(10);
        nextRules.setMonthlyLoanInterestRate(new BigDecimal("2.25"));
        LocalDate nextMonth = today.plusMonths(1).withDayOfMonth(1);
        nextRules.setEffectiveFrom(today);
        assertThrows(IllegalArgumentException.class, () -> masterData.updateMasterData(group.getId(), nextRules, "admin"));
        nextRules.setEffectiveFrom(nextMonth);
        masterData.updateMasterData(group.getId(), nextRules, "admin");

        assertMoney("1.5", data.getLoanRulesForDate(group.getId(), nextMonth.minusDays(1)).orElseThrow().getMonthlyLoanInterestRate());
        assertMoney("2.25", data.getLoanRulesForDate(group.getId(), nextMonth).orElseThrow().getMonthlyLoanInterestRate());

        LoanApplication app = apply(member, 12_000, null);
        LoanApprovalRequest request = terms(12_000, 4, today, today.plusDays(12), "0");
        request.setInterestRate(new BigDecimal("99"));
        var preview = applications.previewApproval(app, request);
        assertMoney("1.5", (BigDecimal) preview.get("monthlyLoanInterestRate"));
        Loan loan = applications.approveApplication(app.getId(), request, "admin");
        assertEquals("MONTHLY", loan.getInterestRateBasis());
        assertMoney("1.5", loan.getInterestRate());
        assertMoney("71.01", loans.getLoanSchedule(loan.getId()).getFirst().getInterestAmount());
    }

    @Test
    void configuredMonthEndDueDayRecoversInLongerMonths() {
        LocalDate firstDue = LocalDate.of(today.getYear() + 1, 2, 1);
        firstDue = firstDue.withDayOfMonth(firstDue.lengthOfMonth());
        LoanApplication app = apply(member, 12_000, null);
        LoanApprovalRequest request = terms(12_000, 3, today, firstDue, "100");
        request.setEmiDueDay(31);
        Loan loan = applications.approveApplication(app.getId(), request, "admin");
        var rows = loans.getLoanSchedule(loan.getId());
        assertEquals(firstDue, rows.getFirst().getDueDate());
        assertEquals(LocalDate.of(firstDue.getYear(), 3, 31), rows.get(1).getDueDate());
        assertEquals(LocalDate.of(firstDue.getYear(), 4, 30), rows.getLast().getDueDate());
    }

    @Test
    void penaltyAccruesOnceAfterDueDateAndPaymentClosesLoanWithSeparateCashLedger() {
        LoanApplication app = apply(member, 12_000, null);
        LocalDate due = today.minusDays(1);
        Loan loan = applications.approveApplication(app.getId(), terms(12_000, 1, due.minusMonths(1), due, "100"), "admin");
        BigDecimal scheduled = loan.getTotalOutstanding();
        scheduler.runLoanDueCheck(due);
        assertMoney("0", data.findLoanById(loan.getId()).orElseThrow().getOutstandingPenalty());
        scheduler.runLoanDueCheck(today);
        scheduler.runLoanDueCheck(today);
        Loan overdue = loans.getLoanById(loan.getId());
        assertEquals(LoanStatus.OVERDUE, overdue.getStatus());
        assertEquals(1, overdue.getOverdueInstallments());
        assertMoney("100", overdue.getOutstandingPenalty());
        assertEquals(0, scheduled.add(new BigDecimal("100")).compareTo(overdue.getTotalOutstanding()));
        assertEquals(0, overdue.getTotalOutstanding().compareTo(data.findGroupById(group.getId()).orElseThrow().getTotalLoanOutstanding()));
        var row = loans.getLoanSchedule(loan.getId()).getFirst();
        assertMoney("100", row.getPenaltyAmount());

        Loan repaid = loans.recordRepayment(loan.getId(),
                new LoanRepaymentRequest(overdue.getTotalOutstanding(), today, "BANK_TRANSFER", "PAY-1"), "admin");
        assertEquals(LoanStatus.COMPLETED, repaid.getStatus());
        assertMoney("0", repaid.getTotalOutstanding());
        assertMoney("0", repaid.getOutstandingPenalty());
        assertNull(repaid.getNextDueDate());
        assertEquals(RepaymentStatus.PAID, loans.getLoanSchedule(loan.getId()).getFirst().getStatus());
        assertMoney("100", loans.getLoanSchedule(loan.getId()).getFirst().getPaidPenaltyAmount());
        assertMoney("100", entries(TransactionType.LOAN_PENALTY_INCOME).getFirst().getAmount());
        assertEquals(0, scheduled.compareTo(entries(TransactionType.LOAN_REPAYMENT).getFirst().getAmount()));
        assertMoney("0", data.findMemberByMemberId(member.getMemberId()).orElseThrow().getCurrentLoanOutstanding());
    }

    @Test
    void backdatedOnTimeReceiptClearsAnUnpaidLateCharge() {
        LocalDate due = today.minusDays(2);
        LoanApplication app = apply(member, 12_000, null);
        Loan loan = applications.approveApplication(app.getId(), terms(12_000, 1, due.minusMonths(1), due, "100"), "admin");
        scheduler.runLoanDueCheck(today);
        assertMoney("100", loans.getLoanById(loan.getId()).getOutstandingPenalty());
        Loan repaid = loans.recordRepayment(loan.getId(), new LoanRepaymentRequest(
                loan.getMonthlyInstallment(), due, "BANK_TRANSFER", "ON-TIME"), "admin");
        assertEquals(LoanStatus.COMPLETED, repaid.getStatus());
        assertMoney("0", repaid.getOutstandingPenalty());
        assertTrue(entries(TransactionType.LOAN_PENALTY_INCOME).isEmpty());
    }

    @Test
    void topUpReplacesPrincipalAndKeepsAdditionalCashAndOriginalHistorySeparate() {
        LoanApplication originalApp = apply(member, 280_000, null);
        Loan original = applications.approveApplication(originalApp.getId(),
                terms(280_000, 18, today.minusDays(2), today.plusDays(20), "100"), "admin");
        LoanExtraPaymentRequest extra = new LoanExtraPaymentRequest();
        extra.setAmount(BigDecimal.valueOf(10_000));
        extra.setPaymentDate(today.minusDays(1));
        extra.setReferenceNumber("PRE-TOPUP-PRINCIPAL");
        Loan paid = loans.recordExtraPayment(original.getId(), extra, "admin");
        assertMoney("270000", paid.getOutstandingPrincipal());
        Member someoneElse = member("MEM-003", group("Other Group"));
        assertThrows(InvalidFinancialOperationException.class, () -> apply(someoneElse, 5_000, original.getId()));
        assertThrows(InvalidFinancialOperationException.class, () -> apply(member, 10_000, null));

        LoanApplication app = apply(member, 100_000, original.getId());
        LocalDate futureStart = today.plusMonths(1);
        LocalDate firstEmi = futureStart.plusMonths(1);
        var request = terms(100_000, 12, futureStart, firstEmi, "100");
        request.setExpectedOutstandingPrincipal(new BigDecimal("269999"));
        assertThrows(InvalidFinancialOperationException.class,
                () -> applications.approveApplication(app.getId(), request, "admin"));
        request.setExpectedOutstandingPrincipal(new BigDecimal("270000"));
        var quote = applications.previewApproval(app, request);
        BigDecimal beforeCash = funds.getAvailableFund(group.getId());
        Loan replacement = applications.approveApplication(app.getId(), request, "admin");

        assertMoney("370000", replacement.getPrincipalAmount());
        assertEquals(0, ((BigDecimal) quote.get("principal")).compareTo(replacement.getPrincipalAmount()));
        assertEquals(original.getLoanId(), replacement.getRefinancedLoanId());
        assertEquals(futureStart, replacement.getStartDate());
        assertEquals(today, replacement.getDisbursementDate());
        assertEquals(firstEmi, replacement.getNextDueDate());
        assertEquals(12, replacement.getDurationMonths());
        var replacementSchedule = loans.getLoanSchedule(replacement.getId());
        long accrualDays = java.time.temporal.ChronoUnit.DAYS.between(today, firstEmi);
        BigDecimal expectedFirstInterest = new BigDecimal("44400").multiply(BigDecimal.valueOf(accrualDays))
                .divide(BigDecimal.valueOf(365), 2, java.math.RoundingMode.HALF_UP);
        assertEquals(expectedFirstInterest, replacementSchedule.getFirst().getInterestAmount());
        assertMoney("0", replacementSchedule.getLast().getClosingPrincipal());
        assertEquals(0, replacement.getTotalInterest().compareTo(replacementSchedule.stream()
                .map(LoanRepaymentSchedule::getInterestAmount).reduce(BigDecimal.ZERO, BigDecimal::add)));

        Loan closed = loans.getLoanById(original.getId());
        assertEquals(LoanStatus.CLOSED, closed.getStatus());
        assertEquals(today, closed.getSettlementDate());
        assertMoney("0", closed.getOutstandingPrincipal());
        assertMoney("10000", closed.getPrincipalPaid());
        assertMoney("10000", entries(TransactionType.EXTRA_LOAN_PAYMENT).getFirst().getAmount());
        assertEquals(replacement.getLoanId(), closed.getReplacementLoanId());
        assertEquals(RepaymentStatus.SETTLED, loans.getLoanSchedule(closed.getId()).getFirst().getStatus());
        assertEquals(0, beforeCash.subtract(new BigDecimal("100000")).compareTo(funds.getAvailableFund(group.getId())));
        assertMoney("270000", entries(TransactionType.ADJUSTMENT).getFirst().getPrincipalAmount());
        assertEquals(today, entries(TransactionType.ADJUSTMENT).getFirst().getDate());
        assertEquals(today, entries(TransactionType.LOAN_DISBURSEMENT).stream()
                .filter(entry -> replacement.getLoanId().equals(entry.getLoanId())).findFirst().orElseThrow().getDate());
        assertMoney("380000", entries(TransactionType.LOAN_DISBURSEMENT).stream()
                .map(Transaction::getAmount).reduce(BigDecimal.ZERO, BigDecimal::add));
        assertEquals(0, replacement.getTotalOutstanding().compareTo(data.findGroupById(group.getId()).orElseThrow().getTotalLoanOutstanding()));
        assertThrows(InvalidFinancialOperationException.class,
                () -> applications.approveApplication(app.getId(), request, "admin"));
        assertEquals(1, entries(TransactionType.ADJUSTMENT).size());
        assertThrows(InvalidFinancialOperationException.class, () -> loans.recordRepayment(closed.getId(),
                new LoanRepaymentRequest(BigDecimal.ONE, today, "CASH", "OLD"), "admin"));
    }

    @Test
    void memberCapacityIsReadAgainAtApprovalAndCannotBypassGroupCapacity() {
        group.setMaxLoanAmount(new BigDecimal("350000"));
        group.setMaxLoanAmountPerMember(new BigDecimal("50000"));
        data.saveGroup(group);
        assertThrows(InvalidFinancialOperationException.class, () -> apply(member, 100_000, null));
        member.setLoanCapacity(new BigDecimal("300000"));
        data.saveMember(member);
        LoanApplication pending = apply(member, 100_000, null);
        assertMoney("300000", (BigDecimal) applications.getLoanEligibility(member.getMemberId()).get("maxAdditional"));

        member.setLoanCapacity(new BigDecimal("70000"));
        data.saveMember(member);
        assertMoney("70000", (BigDecimal) applications.getApprovalDetails(pending).get("maxAdditional"));
        assertThrows(InvalidFinancialOperationException.class, () -> applications.approveApplication(pending.getId(),
                terms(100_000, 12, today, today.plusMonths(1), "100"), "admin"));
        applications.approveApplication(pending.getId(), terms(70_000, 12, today, today.plusMonths(1), "100"), "admin");

        Member another = member("MEM-002", group);
        another.setLoanCapacity(new BigDecimal("400000"));
        data.saveMember(another);
        assertMoney("280000", (BigDecimal) applications.getLoanEligibility(another.getMemberId()).get("maxAdditional"));
        assertThrows(InvalidFinancialOperationException.class, () -> apply(another, 280_001, null));
    }

    @Test
    void exhaustedGroupCapExplainsBothNewLoanAndTopUpRejection() {
        LoanApplication app = apply(member, 270_000, null);
        Loan loan = applications.approveApplication(app.getId(),
                terms(270_000, 12, today, today.plusMonths(1), "100"), "admin");
        group.setMaxLoanAmount(BigDecimal.valueOf(200_000));
        group.setAllowMultipleLoans(true);
        group.setMaxActiveLoans(5);
        data.saveGroup(group);

        var eligibility = applications.getLoanEligibility(member.getMemberId());
        assertEquals(false, eligibility.get("eligible"));
        assertTrue(eligibility.get("reason").toString().contains("group's total lending cap"));
        var options = (List<?>) eligibility.get("topUpOptions");
        var topUp = (java.util.Map<?, ?>) options.getFirst();
        assertEquals(false, topUp.get("eligible"));
        assertTrue(topUp.get("reason").toString().contains("group's total lending cap"));
        var failure = assertThrows(InvalidFinancialOperationException.class, () -> apply(member, 100_000, loan.getId()));
        assertTrue(failure.getMessage().contains("group's total lending cap"));
    }

    @Test
    void availableCashPolicyAllowsTopUpAboveFixedGroupCapWithinMemberLimits() {
        group.setMaxLoanAmount(BigDecimal.valueOf(2_000_000));
        group.setAllowMultipleLoans(true);
        group.setMaxActiveLoans(5);
        data.saveGroup(group);
        Member other = member("OTHER-001", group);
        LoanApplication app = apply(member, 270_000, null);
        Loan loan = applications.approveApplication(app.getId(),
                terms(270_000, 12, today, today.plusMonths(1), "100"), "admin");
        LoanApplication otherApp = apply(other, 300_000, null);
        applications.approveApplication(otherApp.getId(),
                terms(300_000, 12, today, today.plusMonths(1), "100"), "admin");

        group.setMaxLoanAmount(BigDecimal.valueOf(500_000));
        group.setUseAvailableCashForGroupLoanLimit(true);
        data.saveGroup(group);
        var eligibility = applications.getLoanEligibility(member.getMemberId());
        assertEquals(true, eligibility.get("eligible"));
        assertMoney("230000", (BigDecimal) eligibility.get("maxAdditional"));
        assertThrows(InvalidFinancialOperationException.class, () -> apply(member, 230_001, loan.getId()));
        LoanApplication topUp = apply(member, 100_000, loan.getId());
        var topUpTerms = terms(100_000, 36, today.plusDays(5), today.plusDays(14), "100");
        topUpTerms.setExpectedOutstandingPrincipal(BigDecimal.valueOf(270_000));
        BigDecimal cashBefore = funds.getAvailableFund(group.getId());
        Loan replacement = applications.approveApplication(topUp.getId(), topUpTerms, "admin");
        assertMoney("370000", replacement.getPrincipalAmount());
        assertMoney("100000", cashBefore.subtract(funds.getAvailableFund(group.getId())));
    }

    @Test
    void availableCashPolicyStillRejectsRequestsAboveTheCashOnHand() {
        group.setUseAvailableCashForGroupLoanLimit(true);
        data.saveGroup(group);
        LoanApplication app = apply(member, 270_000, null);
        Loan loan = applications.approveApplication(app.getId(),
                terms(270_000, 12, today, today.plusMonths(1), "100"), "admin");
        BigDecimal expense = funds.getAvailableFund(group.getId()).subtract(BigDecimal.valueOf(50_000));
        data.saveTransaction(new Transaction("TXN-TEST-EXPENSE", group.getId(), null, null, null,
                TransactionType.EXPENSE, expense, BigDecimal.ZERO, BigDecimal.ZERO, today,
                "TEST-EXPENSE", "Group expense", "BANK_TRANSFER", "admin"));

        var eligibility = applications.getLoanEligibility(member.getMemberId());
        var topUp = (java.util.Map<?, ?>) ((List<?>) eligibility.get("topUpOptions")).getFirst();
        assertMoney("50000", (BigDecimal) topUp.get("maxAdditional"));
        assertThrows(com.bachatgat.exception.InsufficientGroupFundsException.class,
                () -> apply(member, 100_000, loan.getId()));
    }

    @Test
    void futureLoanShowsItsScheduleButCannotBeIncludedInCheckout() {
        LocalDate start = today.plusMonths(1).withDayOfMonth(1);
        Loan loan = applications.approveApplication(apply(member, 12_000, null).getId(),
                terms(12_000, 3, start, start.plusDays(9), "100"), "admin");
        var collections = org.mockito.Mockito.mock(CollectionService.class);
        var members = org.mockito.Mockito.mock(MemberService.class);
        org.mockito.Mockito.when(members.getMemberByMemberId(member.getMemberId())).thenReturn(member);
        var groups = org.mockito.Mockito.mock(GroupService.class);
        org.mockito.Mockito.when(groups.getGroupById(group.getId())).thenReturn(group);
        var dashboard = new DashboardService(data, funds, collections, members).getUserDashboard(member.getMemberId());
        assertEquals(loan.getId(), dashboard.getActiveLoan().getId());
        assertEquals(start.plusDays(9), dashboard.getNextPaymentDueDate());
        assertMoney("0", dashboard.getCurrentEmi());
        assertFalse(dashboard.isLoanPaymentAvailable());
        assertTrue(LoanScheduleCalculatorSupport.acceptsPaymentsOn(loan, start));

        var security = new com.bachatgat.security.GroupSecurityService();
        var principal = new com.bachatgat.security.UserPrincipal("u", "u", "", Role.MEMBER, group.getId(), member.getMemberId());
        var payments = new PaymentService(data, collections, members, groups, loans,
                new MasterDataService(data, audit), security, audit, "test-secret");
        var request = new com.bachatgat.dto.PaymentOrderRequest();
        request.setLoanId(loan.getId());
        request.setPaymentType("COMBINED");
        request.setAmount(BigDecimal.valueOf(5000));
        assertThrows(InvalidFinancialOperationException.class, () -> payments.createPaymentOrder(request, principal));

        request.setPaymentType("MONTHLY_SAVINGS");
        var savings = payments.createPaymentOrder(request, principal);
        assertNull(savings.getLoanId());
        assertMoney("0", savings.getLoanPrincipalAmount().add(savings.getLoanInterestAmount()));
    }

    @Test
    void penaltyUsesGroupVersionForEachDueMonthAndRejectsRetroactivePolicyChanges() {
        group.setLoanLatePenalty(new BigDecimal("35.50"));
        data.saveGroup(group);
        LocalDate nextMonth = today.plusMonths(1).withDayOfMonth(1);
        LocalDate firstDue = nextMonth.minusMonths(1).withDayOfMonth(10);
        Loan loan = applications.approveApplication(apply(member, 12_000, null).getId(),
                terms(12_000, 2, firstDue.minusMonths(1), firstDue, "999"), "admin");
        assertMoney("35.50", loan.getEmiLatePenalty());

        var policies = new MasterDataService(data, audit);
        var request = new com.bachatgat.dto.MasterDataDTO();
        request.setLoanLatePenalty(new BigDecimal("80"));
        request.setEffectiveFrom(today.withDayOfMonth(1));
        assertThrows(IllegalArgumentException.class, () -> policies.updateMasterData(group.getId(), request, "admin"));
        request.setEffectiveFrom(nextMonth);
        policies.updateMasterData(group.getId(), request, "admin");

        var state = data.beginLoanPayment(loan);
        var due = data.getLoanScheduleForSettlement(state, nextMonth.plusDays(9));
        assertMoney("35.50", due.getFirst().getPenaltyAmount());
        assertMoney("0", due.getLast().getPenaltyAmount());
        var overdue = data.getLoanScheduleForSettlement(state, nextMonth.plusDays(10));
        assertMoney("35.50", overdue.getFirst().getPenaltyAmount());
        assertMoney("80", overdue.getLast().getPenaltyAmount());
        assertEquals(RepaymentStatus.OVERDUE, overdue.getFirst().getStatus());
    }

    @Test
    void foreclosureIncludesPastDueChargesOnLegacyLoansWithoutPenaltyOrPaymentRows() {
        group.setLoanLatePenalty(new BigDecimal("40"));
        data.saveGroup(group);
        Loan loan = new Loan();
        loan.setGroupId(group.getId());
        loan.setMemberId(member.getMemberId());
        loan.setPrincipalAmount(new BigDecimal("10000"));
        loan.setPrincipalPaid(new BigDecimal("3300"));
        loan.setInterestPaid(new BigDecimal("100"));
        loan.setOutstandingPrincipal(new BigDecimal("6700"));
        loan.setDisbursementDate(today.minusMonths(4));
        loan.setDurationMonths(3);
        data.saveLoan(loan);
        var service = new LoanForeclosureService(data, new com.bachatgat.security.GroupSecurityService(),
                new ObjectMapper().findAndRegisterModules());
        var principal = new com.bachatgat.security.UserPrincipal("admin", "admin", "", Role.PRESIDENT, group.getId(), null);
        var quote = service.preview(loan.getId(), new LoanForeclosure.QuoteRequest(
                LoanForeclosure.Method.STANDARD_ACTUAL_365, today, null), principal).quote();
        assertMoney("6700", quote.principal());
        assertEquals(2, quote.dues().size());
        assertMoney("80", quote.penalties());
        assertMoney("3300", quote.principalPaid());
    }

    @Test
    void firstEmiUsesActualDisbursementDaysInPreviewAndPersistedSchedule() {
        LocalDate disbursed = LocalDate.of(2025, 12, 29);
        LocalDate start = LocalDate.of(2026, 1, 1);
        LocalDate firstDue = LocalDate.of(2026, 1, 10);
        var app = apply(member, 55_000, null);
        var request = terms(55_000, 80, start, firstDue, "0");
        request.setDisbursementDate(disbursed);
        var preview = applications.previewApproval(app, request);
        var previewRows = (List<?>) preview.get("schedule");
        var firstPreview = (LoanApplicationService.ApprovalRow) previewRows.getFirst();
        assertMoney("216.99", firstPreview.interestAmount());
        Loan loan = applications.approveApplication(app.getId(), request, "admin");
        var saved = loans.getLoanSchedule(loan.getId());
        assertEquals(disbursed, loan.getDisbursementDate());
        assertEquals(start, loan.getStartDate());
        assertEquals(firstDue, saved.getFirst().getDueDate());
        assertMoney("216.99", saved.getFirst().getInterestAmount());
        assertEquals(firstPreview.emiAmount(), saved.getFirst().getEmiAmount());
        var projected = data.getLoanScheduleForSettlement(data.beginLoanPayment(loan), disbursed);
        assertMoney("452", saved.getFirst().getScheduledPrincipalAmount());
        assertMoney("668.99", saved.getFirst().getEmiAmount());
        assertMoney("545.48", projected.get(1).getInterestAmount());
        var repayment = new LoanRepaymentRequest(new BigDecimal("668.99"), firstDue, "CASH", "FIRST-EMI-12-DAYS");
        var posted = loans.recordRepayment(loan.getId(), repayment, "admin");
        assertMoney("216.99", posted.getInterestPaid());
        assertMoney("452", posted.getPrincipalPaid());
        assertMoney("54548", posted.getOutstandingPrincipal());
    }

    @Test
    void futureReleaseCanBePlannedButCannotBePostedAndStartCannotPrecedeIt() {
        var application = apply(member, 12_000, null);
        LocalDate planned = today.plusDays(3);
        var request = terms(12_000, 3, planned.minusDays(1), planned.plusDays(8), "0");
        request.setDisbursementDate(planned);
        assertThrows(InvalidFinancialOperationException.class, () -> applications.previewApproval(application, request));
        request.setStartDate(planned);
        assertThrows(InvalidFinancialOperationException.class, () -> applications.approveApplication(application.getId(), request, "admin"));
        request.setDisburseImmediately(false);
        applications.previewApproval(application, request);
        Loan approved = applications.approveApplication(application.getId(), request, "admin");
        assertEquals(LoanStatus.APPROVED, approved.getStatus());
        assertNull(approved.getDisbursementDate());
        assertEquals(planned, approved.getPlannedDisbursementDate());
        assertThrows(InvalidFinancialOperationException.class, () -> loans.disburseLoan(approved.getId(), planned, "CASH", "future", "admin"));
    }

    @Test
    void exactFirstPaymentLeavesSecondInstallmentUnpaidAtItsScheduledAmount() {
        var loan = approveShortFirstInstallment();
        loans.recordRepayment(loan.getId(), new LoanRepaymentRequest(new BigDecimal("4481.66"), today, "CASH", "exact-first"), "admin");
        var rows = loans.getLoanSchedule(loan.getId());
        assertMoney("144.66", rows.getFirst().getPaidInterestAmount());
        assertMoney("4337", rows.getFirst().getPaidPrincipalAmount());
        assertMoney("506.63", rows.get(1).getInterestAmount());
        assertMoney("0", rows.get(1).getPaidAmount());
        assertMoney("0", rows.get(1).getPendingInterest());
    }

    @Test
    void advanceCreditDoesNotCreateArrearsBeforeSecondInstallmentIsDue() {
        var loan = approveShortFirstInstallment();
        loans.recordRepayment(loan.getId(), new LoanRepaymentRequest(new BigDecimal("4887"), today, "CASH", "advance"), "admin");
        var rows = loans.getLoanSchedule(loan.getId());
        assertMoney("405.34", rows.get(1).getPaidAmount());
        assertMoney("4481.66", rows.get(1).getTotalDue().subtract(rows.get(1).getPaidAmount()));
        assertMoney("0", rows.get(1).getPendingInterest());
        assertMoney("0", rows.get(1).getPendingPrincipal());
        assertMoney("46282.63", rows.get(2).getOpeningPrincipal());
        assertMoney("4887", rows.get(2).getTotalDue());
        var afterDue = data.getLoanScheduleForSettlement(data.beginLoanPayment(loan), rows.get(1).getDueDate().plusDays(1));
        assertMoney("101.29", afterDue.get(1).getPendingInterest());
    }

    private Loan approveShortFirstInstallment() {
        var app = apply(member, 55_000, null);
        return applications.approveApplication(app.getId(), terms(55_000, 12, today, today.plusDays(8), "0"), "admin");
    }

    @Test
    void deferredDisbursementRepricesTheFirstFlatInterestUsingTheActualReleaseDate() {
        LocalDate approvedStart = today.minusDays(12);
        LocalDate firstDue = today.plusDays(10);
        Loan approved = new Loan();
        approved.setLoanId("LN-LEGACY-FLAT");
        approved.setGroupId(member.getGroupId());
        approved.setMemberId(member.getMemberId());
        approved.setMemberName(member.getFullName());
        approved.setPrincipalAmount(new BigDecimal("10000.00"));
        approved.setOutstandingPrincipal(approved.getPrincipalAmount());
        approved.setInterestType("FLAT");
        approved.setInterestRate(BigDecimal.ONE);
        approved.setInterestRateBasis("MONTHLY");
        approved.setDurationMonths(2);
        approved.setActual365FirstInstallment(true);
        approved.setStartDate(approvedStart);
        approved.setFirstEmiDueDate(firstDue);
        approved.setEmiDueDay(firstDue.getDayOfMonth());
        approved.setDisbursementDate(null);
        approved.setStatus(LoanStatus.APPROVED);
        data.saveLoan(approved);
        assertNull(approved.getDisbursementDate());
        Loan active = loans.disburseLoan(approved.getId(), today, "CASH", "actual-release", "admin");
        assertEquals(today, active.getDisbursementDate());
        assertEquals(today, active.getStartDate());
        assertMoney("32.88", loans.getLoanSchedule(active.getId()).getFirst().getInterestAmount());
        assertMoney("132.88", active.getTotalInterest());
    }

    @Test
    void delayedReleaseAfterFirstDueMovesItToTheNextRecurringDueDay() {
        LocalDate oldDue = today.minusDays(2);
        LocalDate nextDue = oldDue.plusMonths(1);
        var app = apply(member, 12_000, null);
        var request = terms(12_000, 3, oldDue.minusDays(2), oldDue, "0");
        request.setDisburseImmediately(false);
        Loan approved = applications.approveApplication(app.getId(), request, "admin");
        Loan active = loans.disburseLoan(approved.getId(), today, "CASH", "delayed-release", "admin");
        assertEquals(today, active.getStartDate());
        assertEquals(nextDue, active.getFirstEmiDueDate());
        assertEquals(nextDue, loans.getLoanSchedule(active.getId()).getFirst().getDueDate());
    }

    private Group group(String name) {
        Group group = new Group();
        group.setGroupName(name);
        return data.saveGroup(group);
    }

    private Member member(String id, Group group) {
        Member member = new Member();
        member.setMemberId(id);
        member.setFullName(id);
        member.setGroupId(group.getId());
        member.setTotalSavingsBalance(new BigDecimal("1000000"));
        return data.saveMember(member);
    }

    private LoanApplication apply(Member borrower, int amount, String topUpLoanId) {
        var request = new LoanApplicationRequest();
        request.setRequestedAmount(BigDecimal.valueOf(amount));
        request.setPreferredDurationMonths(12);
        request.setPurpose("Medical");
        request.setTopUpLoanId(topUpLoanId);
        return applications.submitApplication(borrower.getMemberId(), request);
    }

    private LoanApprovalRequest terms(int amount, int months, LocalDate start, LocalDate firstDue, String penalty) {
        var request = new LoanApprovalRequest();
        request.setApprovedAmount(BigDecimal.valueOf(amount));
        request.setDurationMonths(months);
        request.setInterestRate(BigDecimal.ONE);
        request.setIsMonthlyRate(true);
        request.setStartDate(start);
        request.setFirstEmiDueDate(firstDue);
        request.setEmiLatePenalty(new BigDecimal(penalty));
        return request;
    }

    private List<Transaction> entries(TransactionType type) {
        return data.getTransactionsByGroupId(group.getId()).stream().filter(entry -> entry.getType() == type).toList();
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), () -> "Expected " + expected + ", got " + actual);
    }
}
