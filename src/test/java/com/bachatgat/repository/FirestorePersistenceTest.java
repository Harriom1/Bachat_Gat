package com.bachatgat.repository;

import com.bachatgat.dto.LoanApplicationRequest;
import com.bachatgat.dto.LoanApprovalRequest;
import com.bachatgat.model.AuditLog;
import com.bachatgat.model.Group;
import com.bachatgat.model.Loan;
import com.bachatgat.model.LoanStatus;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.security.GroupSecurityService;
import com.bachatgat.security.UserPrincipal;
import com.bachatgat.service.LoanForeclosureService;
import com.bachatgat.model.Member;
import com.bachatgat.model.Role;
import com.bachatgat.model.TransactionType;
import com.bachatgat.service.AuditService;
import com.bachatgat.service.GroupFundService;
import com.bachatgat.service.LoanApplicationService;
import com.bachatgat.service.NotificationService;
import com.bachatgat.service.TransactionService;
import com.bachatgat.model.User;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.cloud.firestore.Firestore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that a record survives replacement of the repository instance.
 * This test is enabled only when FIRESTORE_EMULATOR_HOST is explicitly set.
 */
@SpringBootTest
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "FIRESTORE_EMULATOR_HOST", matches = ".+")
class FirestorePersistenceTest {

    @Autowired
    private Firestore firestore;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private FirestoreDataService dataService;

    @Test
    void topUpAndCapacityChangesAreVisibleToAnotherRepositoryInstance() {
        Group group = new Group();
        group.setGroupName("Top-up persistence test");
        dataService.saveGroup(group);
        Member member = new Member();
        member.setMemberId("test-member-" + UUID.randomUUID());
        member.setFullName("Test borrower");
        member.setGroupId(group.getId());
        member.setTotalSavingsBalance(BigDecimal.valueOf(1_000_000));
        dataService.saveMember(member);

        FirestoreDataService other = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        LoanApplicationService originating = loanApplicationService(dataService);
        LoanApplicationService reviewing = loanApplicationService(other);
        LocalDate start = LoanScheduleCalculatorSupport.today();
        var firstRequest = new LoanApplicationRequest();
        firstRequest.setRequestedAmount(BigDecimal.valueOf(270_000));
        firstRequest.setPreferredDurationMonths(24);
        firstRequest.setPurpose("Housing");
        var app = originating.submitApplication(member.getMemberId(), firstRequest);
        Loan original = reviewing.approveApplication(app.getId(), terms(270_000, start), "test-admin");

        BigDecimal capacity = new BigDecimal("400000");
        dataService.updateMemberLoanCapacity(member, capacity, new AuditLog(group.getId(), "test-admin",
                "test-admin", "MEMBER_LOAN_CAPACITY_UPDATED", "MEMBER", member.getMemberId(), null, "400000", null));
        assertEquals(0, capacity.compareTo((BigDecimal) reviewing.getLoanEligibility(member.getMemberId()).get("maxIndividualLoanLimit")));
        var topUp = new LoanApplicationRequest();
        topUp.setRequestedAmount(BigDecimal.valueOf(100_000));
        topUp.setPreferredDurationMonths(12);
        topUp.setPurpose("Housing");
        topUp.setTopUpLoanId(original.getId());
        var topUpApp = originating.submitApplication(member.getMemberId(), topUp);
        var approval = terms(100_000, start);
        approval.setExpectedOutstandingPrincipal(BigDecimal.valueOf(270_000));
        Loan replacement = reviewing.approveApplication(topUpApp.getId(), approval, "test-admin");

        FirestoreDataService reopened = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        assertEquals(LoanStatus.CLOSED, reopened.findLoanById(original.getId()).orElseThrow().getStatus());
        assertEquals(0, BigDecimal.valueOf(370_000).compareTo(reopened.findLoanById(replacement.getId()).orElseThrow().getPrincipalAmount()));
        assertEquals(12, reopened.getLoanSchedule(replacement.getId()).size());
        assertEquals(2, reopened.getTransactionsByGroupId(group.getId()).stream()
                .filter(entry -> entry.getType() == TransactionType.LOAN_DISBURSEMENT).count());
        assertEquals(1, reopened.getTransactionsByGroupId(group.getId()).stream()
                .filter(entry -> entry.getType() == TransactionType.ADJUSTMENT).count());
    }

    @Test
    void foreclosureOnAToppedUpLoanPreservesTheQuoteAndLedgerAcrossRepositoryInstances() {
        Group group = new Group();
        group.setGroupName("Foreclosure persistence test");
        dataService.saveGroup(group);
        Member member = new Member();
        member.setMemberId("foreclosure-member-" + UUID.randomUUID());
        member.setFullName("Foreclosure borrower");
        member.setGroupId(group.getId());
        member.setTotalSavingsBalance(BigDecimal.valueOf(1_000_000));
        dataService.saveMember(member);

        var lending = loanApplicationService(dataService);
        LocalDate valueDate = LoanScheduleCalculatorSupport.today();
        LocalDate start = valueDate.minusDays(2);
        var request = new LoanApplicationRequest();
        request.setRequestedAmount(BigDecimal.valueOf(20_000));
        request.setPreferredDurationMonths(12);
        request.setPurpose("Housing");
        var app = lending.submitApplication(member.getMemberId(), request);
        Loan source = lending.approveApplication(app.getId(), terms(20_000, start), "test-admin");
        request.setRequestedAmount(BigDecimal.valueOf(10_000));
        request.setTopUpLoanId(source.getId());
        var topUpApp = lending.submitApplication(member.getMemberId(), request);
        var approval = terms(10_000, start);
        approval.setExpectedOutstandingPrincipal(BigDecimal.valueOf(20_000));
        Loan loan = lending.approveApplication(topUpApp.getId(), approval, "test-admin");

        var principal = new UserPrincipal("operator", "operator", "", Role.SECRETARY, group.getId(), null);
        var security = new GroupSecurityService();
        var foreclosure = new LoanForeclosureService(dataService, security, objectMapper);
        var firstRequest = new QuoteRequest(Method.STANDARD_ACTUAL_365, valueDate.minusDays(1), null);
        var firstQuote = foreclosure.preview(loan.getId(), firstRequest, principal);
        var first = foreclosure.confirm(loan.getId(), new Confirmation(firstRequest, firstQuote.token()), principal);
        FirestoreDataService other = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        var reopened = new LoanForeclosureService(other, security, objectMapper);
        var partial = reopened.recordPayment(loan.getId(), new Payment(first.reference(), "first-receipt", "CASH",
                firstRequest.valueDate(), BigDecimal.valueOf(1000).add(first.quote().additionalInterest())), principal);
        assertEquals(0, BigDecimal.valueOf(29_000).compareTo(partial.remaining()));

        var manager = new UserPrincipal("president", "president", "", Role.PRESIDENT, group.getId(), null);
        var credit = new AdjustmentRequest("credit-1", BigDecimal.valueOf(2), valueDate, "Test concession");
        foreclosure.addAdjustment(loan.getId(), credit, manager);
        var quoteRequest = new QuoteRequest(Method.STANDARD_ACTUAL_365, valueDate, null);
        var preview = reopened.preview(loan.getId(), quoteRequest, principal);
        var confirmed = reopened.confirm(loan.getId(), new Confirmation(quoteRequest, preview.token()), principal);
        var payment = new Payment(confirmed.reference(), "final-receipt", "CASH", valueDate, confirmed.remaining());
        var closed = foreclosure.recordPayment(loan.getId(), payment, principal);
        assertEquals(Status.CLOSED, closed.status());
        assertEquals(closed.receipts(), reopened.recordPayment(loan.getId(), payment, principal).receipts());
        assertEquals(0, BigDecimal.valueOf(29_000).compareTo(closed.quote().principal()));
        assertEquals(0, closed.amountReceived().compareTo(closed.receipts().stream().map(Receipt::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)));
        assertEquals(LoanStatus.CLOSED, dataService.findLoanById(loan.getId()).orElseThrow().getStatus());
        assertEquals(12, dataService.getLoanSchedule(loan.getId()).size());

        var correction = new ReversalRequest("final-receipt", "reverse-final", "Incorrect remittance");
        var reversed = reopened.reverse(loan.getId(), correction, manager);
        assertEquals(1, reversed.effectiveReceipts().size());
        assertEquals(1, reversed.reversals().size());
        assertEquals(reversed.reversals(), foreclosure.reverse(loan.getId(), correction, manager).reversals());
        assertEquals(0, first.quote().additionalInterest().compareTo(other.getMemberForLending(
                member.getMemberId(), group.getId()).getTotalLoanInterestReceived()));
        FirestoreDataService restarted = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        assertEquals(1, restarted.getAuditLogsByGroupId(group.getId()).stream()
                .filter(log -> "FORECLOSURE_RECEIPT_REVERSED".equals(log.getAction())).count());
        assertEquals(1, restarted.getAuditLogsByGroupId(group.getId()).stream()
                .filter(log -> "FORECLOSURE_CREDIT_APPROVED".equals(log.getAction())).count());

    }

    @Test
    void loanPenaltyUsesTheDueMonthEvenWhenAnotherInstancePublishedThePolicy() {
        Group group = new Group();
        group.setGroupName("Loan penalty policy test");
        group.setLoanLatePenalty(BigDecimal.valueOf(40));
        dataService.saveGroup(group);
        LocalDate future = LoanScheduleCalculatorSupport.today().plusMonths(1).withDayOfMonth(1);
        var masterData = new com.bachatgat.service.MasterDataService(dataService, new AuditService(dataService));
        masterData.getLatestMasterData(group.getId());
        FirestoreDataService other = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        assertEquals(0, BigDecimal.valueOf(40).compareTo(other.loanPenaltyForDueDate(group, future)));
        var edit = new com.bachatgat.dto.MasterDataDTO();
        edit.setLoanLatePenalty(BigDecimal.valueOf(65));
        edit.setEffectiveFrom(future);
        masterData.updateMasterData(group.getId(), edit, "test-president");
        assertEquals(0, BigDecimal.valueOf(40).compareTo(other.loanPenaltyForDueDate(group, future.minusDays(1))));
        assertEquals(0, BigDecimal.valueOf(65).compareTo(other.loanPenaltyForDueDate(group, future)));
    }


    @Test
    void customizeSlabVersionsAndLoanSnapshotSurviveRestartAndForeclosure() {
        Group group = new Group();
        group.setGroupName("Customize persistence test");
        group.setLoanCalculationMode(com.bachatgat.model.LoanCalculationMode.CUSTOMIZE);
        group.setCustomizeMonthlyInterestPercent(BigDecimal.ONE);
        dataService.saveGroup(group);
        Member member = new Member();
        member.setMemberId("CUSTOM-" + UUID.randomUUID());
        member.setFullName("Example member");
        member.setGroupId(group.getId());
        member.setTotalSavingsBalance(BigDecimal.valueOf(50000));
        dataService.saveMember(member);
        var original = dataService.saveLoanSlabs(group.getId(), java.util.List.of(
                new com.bachatgat.model.LoanSlabConfiguration.Slab(BigDecimal.ZERO,
                        BigDecimal.valueOf(50000), BigDecimal.valueOf(1000))), 0, "admin");
        var origin = loanApplicationService(dataService);
        var request = new LoanApplicationRequest();
        request.setPurpose("Test");
        request.setRequestedAmount(BigDecimal.valueOf(12000));
        var app = origin.submitApplication(member.getMemberId(), request);
        LocalDate today = LoanScheduleCalculatorSupport.today();
        var terms = terms(12000, today);
        terms.setDurationMonths(null);
        Loan loan = origin.approveApplication(app.getId(), terms, "admin");

        FirestoreDataService fresh = new FirestoreDataService(firestore, passwordEncoder, objectMapper);
        fresh.saveLoanSlabs(group.getId(), java.util.List.of(
                new com.bachatgat.model.LoanSlabConfiguration.Slab(BigDecimal.ZERO,
                        BigDecimal.valueOf(50000), BigDecimal.valueOf(2000))), 1, "admin");
        assertEquals(java.util.List.of(2L, 1L), fresh.loanSlabHistory(group.getId()).stream()
                .map(com.bachatgat.model.LoanSlabConfiguration::configurationVersion).toList());
        Loan saved = fresh.findLoanById(loan.getId()).orElseThrow();
        assertEquals(original.configurationVersion(), saved.getSlabConfigurationSnapshot().configuration().configurationVersion());
        assertEquals(0, BigDecimal.valueOf(1120).compareTo(fresh.getLoanSchedule(saved.getId()).getFirst().getEmiAmount()));

        var operator = new UserPrincipal("president", "president", "", Role.PRESIDENT, group.getId(), null);
        var foreclosure = new LoanForeclosureService(fresh, new GroupSecurityService(), objectMapper);
        var quoteRequest = new QuoteRequest(Method.STANDARD_ACTUAL_365, today, null);
        var preview = foreclosure.preview(saved.getId(), quoteRequest, operator);
        assertEquals(Method.CUSTOMIZE_FIXED_PRINCIPAL, preview.quote().method());
        assertEquals(0, BigDecimal.valueOf(12120).compareTo(preview.quote().payable()));
        var confirmed = foreclosure.confirm(saved.getId(), new Confirmation(quoteRequest, preview.token()), operator);
        var payment = new Payment(confirmed.reference(), "custom-close", "CASH", today, confirmed.remaining());
        var closed = foreclosure.recordPayment(saved.getId(), payment, operator);
        assertEquals(Status.CLOSED, closed.status());
        assertEquals(closed.receipts(), foreclosure.recordPayment(saved.getId(), payment, operator).receipts());
        assertTrue(fresh.getLoanSchedule(saved.getId()).stream()
                .noneMatch(row -> row.getStatus() == com.bachatgat.model.RepaymentStatus.UPCOMING));
    }

    private LoanApplicationService loanApplicationService(FirestoreDataService repository) {
        return new LoanApplicationService(repository, new TransactionService(repository), new NotificationService(repository),
                new AuditService(repository), new GroupFundService(repository));
    }

    private LoanApprovalRequest terms(long amount, LocalDate start) {
        var request = new LoanApprovalRequest();
        request.setApprovedAmount(BigDecimal.valueOf(amount));
        request.setDurationMonths(12);
        request.setStartDate(start);
        request.setFirstEmiDueDate(start.plusMonths(1));
        request.setEmiLatePenalty(BigDecimal.valueOf(100));
        return request;
    }

    @Test
    void savedUserSurvivesRepositoryRestart() throws Exception {
        String id = "test-restart-" + UUID.randomUUID();
        User saved = new User("restart-user-" + UUID.randomUUID(),
                passwordEncoder.encode("test-password"),
                "restart@example.test", "Restart Test User", Role.MEMBER, "test-group", "test-member");
        saved.setId(id);

        dataService.saveUser(saved);

        FirestoreDataService restarted = new FirestoreDataService(
                firestore, passwordEncoder, objectMapper, false);
        restarted.init();

        assertTrue(restarted.findUsersByIdentifier(saved.getUsername()).stream()
                .anyMatch(user -> id.equals(user.getId())));
        assertTrue(restarted.findUserById(id).isPresent());
        assertEquals(saved.getUsername(), restarted.findUserById(id).orElseThrow().getUsername());

        firestore.collection("users").document(id).delete().get();
    }
}
