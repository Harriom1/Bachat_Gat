package com.bachatgat.service;

import com.bachatgat.exception.ForbiddenException;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.*;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.security.GroupSecurityService;
import com.bachatgat.security.UserPrincipal;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static com.bachatgat.service.LoanForeclosureCalculatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

class LoanForeclosureServiceTest {
    private static final LocalDate VALUE_DATE = LocalDate.of(2024, 2, 11);
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final FirestoreDataService data = new FirestoreDataService(null, null, mapper);
    private final LoanForeclosureService service = new LoanForeclosureService(data, new GroupSecurityService(), mapper);
    private final UserPrincipal president = user(Role.PRESIDENT, "grp", null);
    private final UserPrincipal secretary = user(Role.SECRETARY, "grp", null);
    private Loan loan;

    @BeforeEach
    void createLoan() {
        Group group = new Group();
        group.setId("grp");
        group.setGroupName("Test Group");
        group.setTotalLoanOutstanding(decimal("10100"));
        data.saveGroup(group);
        Member member = new Member();
        member.setId("member-doc");
        member.setMemberId("member");
        member.setGroupId(group.getId());
        member.setActiveLoanId("loan-code");
        member.setCurrentLoanOutstanding(decimal("10100"));
        data.saveMember(member);
        loan = new Loan();
        loan.setId("loan-doc");
        loan.setLoanId("loan-code");
        loan.setMemberId(member.getMemberId());
        loan.setGroupId(group.getId());
        loan.setGroupName(group.getName());
        loan.setStartDate(VALUE_DATE.minusDays(1).minusMonths(1));
        loan.setDisbursementDate(loan.getStartDate());
        loan.setFirstEmiDueDate(VALUE_DATE.minusDays(1));
        loan.setDurationMonths(1);
        loan.setInterestRate(decimal("12"));
        loan.setPrincipalAmount(decimal("10000"));
        loan.setOutstandingPrincipal(decimal("10000"));
        loan.setMonthlyInstallment(decimal("10100"));
        loan.setTotalOutstanding(decimal("10100"));
        data.saveLoan(loan);
    }

    @Test
    void previewDoesNotPostAndPartialReceiptsAreIdempotentUntilClosure() {
        var request = new QuoteRequest(Method.CUSTOM_MONTH_WISE, VALUE_DATE, null);
        var first = service.preview(loan.getId(), request, secretary);
        assertEquals(first, service.preview(loan.getId(), request, secretary));
        assertNull(service.current(loan.getId(), secretary));
        assertEquals(LoanStatus.ACTIVE, data.findLoanById(loan.getId()).orElseThrow().getStatus());

        var confirmation = new Confirmation(request, first.token());
        var settled = service.confirm(loan.getId(), confirmation, secretary);
        assertEquals(settled.reference(), service.confirm(loan.getId(), confirmation, secretary).reference());
        assertMoney("10200", settled.remaining());
        var partialPayment = new Payment(settled.reference(), "receipt-1", "CASH", VALUE_DATE, decimal("2000"));
        var partial = service.recordPayment(loan.getId(), partialPayment, president);
        assertEquals(Status.PARTIALLY_PAID, partial.status());
        assertMoney("8200", partial.remaining());
        assertEquals(partial, service.recordPayment(loan.getId(), partialPayment, president));
        assertMoney("8200", data.findLoanById(loan.getId()).orElseThrow().getOutstandingPrincipal());

        var balance = new Payment(settled.reference(), "receipt-2", "BANK_TRANSFER", VALUE_DATE, decimal("8200"));
        var closed = service.recordPayment(loan.getId(), balance, secretary);
        assertEquals(Status.CLOSED, closed.status());
        assertEquals(closed, service.recordPayment(loan.getId(), balance, secretary));
        assertEquals(Method.CUSTOM_MONTH_WISE, closed.quote().method());
        assertEquals(2, data.getTransactionsByGroupId("grp").stream()
                .filter(t -> t.getType() == TransactionType.LOAN_REPAYMENT).count());
        assertEquals(1, data.getTransactionsByGroupId("grp").stream()
                .filter(t -> t.getType() == TransactionType.MEMBER_INCOME_DISTRIBUTION).count());
        assertMoney("200", data.findMemberByMemberId("member").orElseThrow().getTotalLoanInterestReceived());
        var stored = data.findLoanById(loan.getId()).orElseThrow();
        assertEquals(LoanStatus.CLOSED, stored.getStatus());
        assertMoney("0", stored.getTotalOutstanding());
        assertMoney("0", data.findGroupById("grp").orElseThrow().getTotalLoanOutstanding());
        assertNull(data.findMemberByMemberId("member").orElseThrow().getActiveLoanId());
        assertEquals(closed, service.receiptForMember(loan.getId(), user(Role.USER, "grp", "member")));
        assertThrows(ForbiddenException.class, () -> service.receiptForMember(loan.getId(), user(Role.USER, "other", "member")));
    }

    @Test
    void roleAndGroupPermissionsAreEnforcedAndNonzeroChargesNeedEvidence() {
        var request = new QuoteRequest(Method.STANDARD_ACTUAL_365, VALUE_DATE, null);
        assertThrows(ForbiddenException.class, () -> service.preview(loan.getId(), request, user(Role.TREASURER, "grp", null)));
        assertThrows(ForbiddenException.class, () -> service.preview(loan.getId(), request, user(Role.SECRETARY, "other", null)));
        var invalid = new ChargePolicy(ChargeType.FIXED, decimal("100"), null, null, null);
        assertThrows(InvalidFinancialOperationException.class, () -> service.configure(loan.getId(), invalid, president));
        var fixed = new ChargePolicy(ChargeType.FIXED, decimal("100"), "Clause 5", "Test permission", null);
        service.configure(loan.getId(), fixed, president);
        assertMoney("100", service.preview(loan.getId(), request, secretary).quote().charge().payable());
        var percent = new ChargePolicy(ChargeType.PERCENTAGE, decimal("2"), "Clause 5", "Test permission", null);
        service.configure(loan.getId(), percent, president);
        assertMoney("200", service.preview(loan.getId(), request, secretary).quote().charge().payable());
        var waiver = new QuoteRequest(request.method(), request.valueDate(), "Approved waiver");
        var charge = service.preview(loan.getId(), waiver, secretary).quote().charge();
        assertMoney("200", charge.calculated());
        assertMoney("0", charge.payable());
        assertEquals(secretary.getUsername(), charge.waivedBy());
    }

    @Test
    void repaymentReferenceAndQuoteAreRecheckedAtPosting() {
        var request = new QuoteRequest(Method.STANDARD_ACTUAL_365, VALUE_DATE, null);
        var preview = service.preview(loan.getId(), request, president);
        var confirmed = service.confirm(loan.getId(), new Confirmation(request, preview.token()), president);
        Transaction posted = new Transaction("txn", "grp", "member", "Borrower", loan.getLoanId(),
                TransactionType.LOAN_REPAYMENT, decimal("100"), decimal("0"), decimal("100"),
                VALUE_DATE, "posted-emi", "EMI", "CASH", "admin");
        data.saveTransaction(posted);
        var payment = new Payment(confirmed.reference(), "new", "CASH", VALUE_DATE, confirmed.remaining());
        assertThrows(InvalidFinancialOperationException.class, () -> service.recordPayment(loan.getId(), payment, president));
        assertEquals(Status.CONFIRMED, service.current(loan.getId(), president).status());
    }

    @Test
    void dailyPayoffUsesReducedPrincipalAfterEachDifferentValueDate() {
        var approved = approve(Method.STANDARD_ACTUAL_365, VALUE_DATE);
        var first = service.recordPayment(loan.getId(),
                new Payment(approved.reference(), "first", "CASH", VALUE_DATE, decimal("2103.29")), secretary);
        assertMoney("8000", first.remaining());
        var date = VALUE_DATE.plusDays(5);
        assertThrows(InvalidFinancialOperationException.class, () -> service.recordPayment(loan.getId(),
                new Payment(first.reference(), "stale-date", "CASH", date, decimal("1000")), secretary));
        approved = approve(Method.STANDARD_ACTUAL_365, date);
        assertMoney("13.15", approved.quote().additionalInterest());
        assertMoney("8013.15", approved.remaining());
        var second = service.recordPayment(loan.getId(),
                new Payment(approved.reference(), "second", "BANK_TRANSFER", date, decimal("1013.15")), secretary);
        assertMoney("7000", second.remaining());
        var thirdDate = date.plusDays(2);
        approved = approve(Method.STANDARD_ACTUAL_365, thirdDate);
        assertMoney("4.60", approved.quote().additionalInterest());
        var closed = service.recordPayment(loan.getId(),
                new Payment(approved.reference(), "third", "CASH", thirdDate, approved.remaining()), president);
        assertEquals(Status.CLOSED, closed.status());
        assertEquals(3, closed.revisions().size());
        assertEquals(thirdDate, data.findLoanById(loan.getId()).orElseThrow().getSettlementDate());
    }

    @Test
    void monthlyPayoffChargesEachCutoffOnceOnRemainingPrincipal() {
        var approved = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE);
        service.recordPayment(loan.getId(), new Payment(approved.reference(), "feb-first", "CASH", VALUE_DATE,
                decimal("2200")), president);
        var lateFebruary = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE.withDayOfMonth(29));
        assertMoney("8000", lateFebruary.remaining());
        var march10 = approve(Method.CUSTOM_MONTH_WISE, LocalDate.of(2024, 3, 10));
        assertMoney("8000", march10.remaining());
        var march11 = approve(Method.CUSTOM_MONTH_WISE, LocalDate.of(2024, 3, 11));
        assertMoney("8080", march11.remaining());
        var next = service.recordPayment(loan.getId(), new Payment(march11.reference(), "march", "CASH",
                march11.quote().valueDate(), decimal("1080")), president);
        assertMoney("7000", next.remaining());
        assertMoney("7070", approve(Method.CUSTOM_MONTH_WISE, LocalDate.of(2024, 4, 11)).remaining());
    }

    @Test
    void auditedCreditAndReversalRestorePrincipalCashAndDividendThenPermitReposting() {
        var start = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE);
        var credit = new AdjustmentRequest("credit-1", decimal("50"), VALUE_DATE, "Approved interest concession");
        assertThrows(ForbiddenException.class, () -> service.addAdjustment(loan.getId(), credit, secretary));
        var adjusted = service.addAdjustment(loan.getId(), credit, president);
        assertNull(adjusted.quoteToken());
        assertEquals(adjusted, service.addAdjustment(loan.getId(), credit, president));
        var payable = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE);
        assertMoney("10150", payable.remaining());
        var payment = new Payment(start.reference(), "payment-1", "CASH", VALUE_DATE, payable.remaining());
        var closed = service.recordPayment(loan.getId(), payment, secretary);
        assertEquals(Status.CLOSED, closed.status());
        assertMoney("150", data.findMemberByMemberId("member").orElseThrow().getTotalLoanInterestReceived());
        var reversal = new ReversalRequest("payment-1", "reverse-1", "Receipt was entered in error");
        assertThrows(ForbiddenException.class, () -> service.reverse(loan.getId(), reversal, secretary));
        var reopened = service.reverse(loan.getId(), reversal, president);
        assertEquals(reopened, service.reverse(loan.getId(), reversal, president));
        assertEquals(0, reopened.effectiveReceipts().size());
        assertMoney("0", reopened.amountReceived());
        assertMoney("10150", reopened.remaining());
        assertMoney("10000", data.findLoanById(loan.getId()).orElseThrow().getOutstandingPrincipal());
        assertMoney("0", data.findMemberByMemberId("member").orElseThrow().getTotalLoanInterestReceived());
        assertMoney("0", new GroupFundService(data).getBalanceByPaymentMethod("grp", false));
        assertMoney("0", new GroupFundService(data).getFundBreakdown("grp").principalRepaid());
        assertEquals(2, data.getAuditLogsByGroupId("grp").stream()
                .filter(audit -> audit.getAction().startsWith("FORECLOSURE_")).count());
        assertThrows(InvalidFinancialOperationException.class, () -> service.recordPayment(loan.getId(), payment, president));
        var revised = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE.plusDays(1));
        assertMoney("10150", revised.remaining());
        assertEquals(Status.CLOSED, service.recordPayment(loan.getId(),
                new Payment(start.reference(), "replacement", "CASH", revised.quote().valueDate(), revised.remaining()), president).status());
    }

    @Test
    void fullNonCashConcessionClosesWithoutCreatingCashOrInterestIncome() {
        var start = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE);
        service.addAdjustment(loan.getId(), new AdjustmentRequest("credit-all", start.remaining(), VALUE_DATE, "Approved correction"), president);
        var approved = approve(Method.CUSTOM_MONTH_WISE, VALUE_DATE);
        assertMoney("0", approved.remaining());
        var closed = service.recordPayment(loan.getId(), new Payment(approved.reference(), "credit-close", "CASH",
                VALUE_DATE, decimal("0")), secretary);
        assertEquals(Status.CLOSED, closed.status());
        assertMoney("0", data.findLoanById(loan.getId()).orElseThrow().getOutstandingPrincipal());
        assertMoney("0", new GroupFundService(data).getBalanceByPaymentMethod("grp", false));
        assertEquals(TransactionType.ADJUSTMENT, data.getTransactionsByGroupId("grp").getFirst().getType());
    }

    private Settlement approve(Method method, LocalDate date) {
        var request = new QuoteRequest(method, date, null);
        var preview = service.preview(loan.getId(), request, secretary);
        return service.confirm(loan.getId(), new Confirmation(request, preview.token()), secretary);
    }


    private UserPrincipal user(Role role, String group, String member) {
        return new UserPrincipal(role.name().toLowerCase(), role.name().toLowerCase(), "", role, group, member);
    }
}
