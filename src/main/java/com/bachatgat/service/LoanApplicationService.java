package com.bachatgat.service;

import com.bachatgat.dto.LoanApplicationRequest;
import com.bachatgat.dto.LoanApprovalRequest;
import com.bachatgat.dto.LoanRepaymentPreview;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.exception.InsufficientGroupFundsException;
import com.bachatgat.exception.ResourceNotFoundException;
import com.bachatgat.model.*;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.LoanScheduleCalculatorSupport;

import java.util.Map;
import com.bachatgat.util.FinancialCalculator;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class LoanApplicationService {

    private final FirestoreDataService dataService;
    private final TransactionService transactionService;
    private final NotificationService notificationService;
    private final AuditService auditService;
    private final GroupFundService groupFundService;

    @org.springframework.beans.factory.annotation.Autowired
    public LoanApplicationService(FirestoreDataService dataService, TransactionService transactionService,
                                  NotificationService notificationService, AuditService auditService,
                                  GroupFundService groupFundService) {
        this.dataService = dataService;
        this.transactionService = transactionService;
        this.notificationService = notificationService;
        this.auditService = auditService;
        this.groupFundService = groupFundService;
    }

    public List<LoanApplication> getApplicationsByGroupId(String groupId) {
        return dataService.getLoanApplicationsByGroupId(groupId);
    }

    public List<LoanApplication> getApplicationsByMemberId(String memberId) {
        return dataService.getLoanApplicationsByMemberId(memberId);
    }

    public LoanApplication getApplicationById(String id) {
        return dataService.findLoanApplicationById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Loan application not found with ID: " + id));
    }

    public LoanRepaymentPreview previewRepayment(String memberId, BigDecimal amount, int durationMonths) {
        return previewRepayment(memberId, amount, durationMonths, null);
    }

    public LoanRepaymentPreview previewRepayment(String memberId, BigDecimal amount, int durationMonths, String topUpLoanId) {
        return previewRepayment(memberId, null, amount, durationMonths, topUpLoanId);
    }

    public LoanRepaymentPreview previewRepayment(String memberId, String groupId, BigDecimal amount, int durationMonths, String topUpLoanId) {
        LendingContext context = lendingContext(memberId, groupId);
        Loan source = topUpLoanId == null ? null : topUpSource(context, topUpLoanId);
        BigDecimal additional = positiveAmount(amount);
        validateLoanAmount(additional, context, source);
        var snapshot = calculationSnapshot(context.group(), additional.add(sourcePrincipal(source)));
        if (snapshot != null) {
            LocalDate today = LoanScheduleCalculatorSupport.today();
            return customizePlan(snapshot, today.plusMonths(1), today.getDayOfMonth(), today).preview();
        }
        validateDuration(durationMonths);
        return calculateRepayment(additional.add(sourcePrincipal(source)), defaultMonthlyRate(context.group(), context.rules()),
                true, durationMonths, interestType(context, source), LoanScheduleCalculatorSupport.today(), null, null, null).preview();
    }

    /**
     * Submits a new loan application by the logged-in Member/User.
     */
    public LoanApplication submitApplication(String memberId, LoanApplicationRequest request) {
        return submitApplication(memberId, null, request);
    }

    public synchronized LoanApplication submitApplication(String memberId, String groupId, LoanApplicationRequest request) {
        LendingContext context = lendingContext(memberId, groupId);
        Member member = context.member();
        Group group = context.group();
        BigDecimal additional = positiveAmount(request.getRequestedAmount());
        if (group.getLoanCalculationMode() == LoanCalculationMode.STANDARD) validateDuration(request.getPreferredDurationMonths());
        Loan source = request.getTopUpLoanId() == null ? null : topUpSource(context, request.getTopUpLoanId());
        validateBorrower(context, source);
        validateLoanAmount(additional, context, source);
        calculationSnapshot(group, additional.add(sourcePrincipal(source)));
        validateAvailableFund(group.getId(), additional);

        if (dataService.getLoanApplicationsByMemberId(memberId).stream()
                .anyMatch(app -> app.getGroupId().equals(group.getId()) && app.getStatus() == LoanApplicationStatus.PENDING)) {
            throw new InvalidFinancialOperationException("You already have a pending loan application under review.");
        }

        String appId = "LA-" + LocalDate.now().getYear() + "-" + String.format("%03d", (dataService.getLoanApplicationsByGroupId(member.getGroupId()).size() + 1));
        LoanApplication app = new LoanApplication();
        app.setApplicationId(appId);
        app.setGroupId(member.getGroupId());
        app.setGroupName(member.getGroupName());
        app.setMemberId(member.getMemberId());
        app.setMemberName(member.getFullName());
        app.setRequestedAmount(additional);
        if (source != null) app.setTopUpLoanId(source.getId());
        app.setPurpose(request.getPurpose());
        app.setPreferredDurationMonths(group.getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE ? 0 : request.getPreferredDurationMonths());
        app.setOptionalMessage(request.getOptionalMessage());
        app.setSupportingDocPath(request.getSupportingDocPath());
        app.setStatus(LoanApplicationStatus.PENDING);

        LoanApplication saved = dataService.saveLoanApplication(app);

        // Notify Admin
        notificationService.sendNotification(member.getGroupId(), null, "ADMIN",
                "New Loan Application: " + member.getFullName(),
                member.getFullName() + " has applied for a loan of ₹" + request.getRequestedAmount() + " for: " + request.getPurpose(),
                "LOAN_APPLICATION");

        auditService.log(member.getGroupId(), member.getMemberId(), member.getFullName(),
                "LOAN_APPLICATION_SUBMITTED", "LOAN_APPLICATION", saved.getApplicationId(),
                null, "Requested ₹" + request.getRequestedAmount(), "127.0.0.1");

        return saved;
    }

    /**
     * Admin approves a loan application, determining the final approved amount,
     * interest rate, duration, and automatically creating the Loan, Repayment Schedule,
     * Disbursement Transaction, and Member balance.
     */
    public synchronized Loan approveApplication(String applicationId, LoanApprovalRequest request, String adminUsername) {
        var approval = dataService.beginLoanApproval(getApplicationById(applicationId));
        LoanApplication app = approval.application();
        if (app.getStatus() != LoanApplicationStatus.PENDING) {
            throw new InvalidFinancialOperationException("Application is already " + app.getStatus());
        }
        LendingContext context = lendingContext(approval.member(), approval.group());
        Loan selected = app.getTopUpLoanId() == null ? null : topUpSource(context, app.getTopUpLoanId());
        var source = selected == null ? null : dataService.beginLoanPayment(selected);
        Loan previous = source == null ? null : source.loan();
        validateBorrower(context, previous);
        LocalDate today = LoanScheduleCalculatorSupport.today();
        List<LoanRepaymentSchedule> previousRows = previous == null ? List.of()
                : dataService.getLoanScheduleForSettlement(source, today);
        if (previous != null) {
            if (previous.isForeclosurePaymentStarted()) {
                throw new InvalidFinancialOperationException("Finish the partial foreclosure settlement before approving a top-up.");
            }
            if (!LoanScheduleCalculatorSupport.isServicing(previous) || previous.getOutstandingPrincipal().signum() <= 0) {
                throw new InvalidFinancialOperationException("The loan selected for top-up is no longer active.");
            }
            if (previousRows.stream().anyMatch(row -> !row.getDueDate().isAfter(today)
                    && row.getTotalDue().compareTo(row.getPaidAmount()) > 0)) {
                throw new InvalidFinancialOperationException("Settle all due installments and penalties before approving a top-up.");
            }
            if (request.getExpectedOutstandingPrincipal() == null
                    || request.getExpectedOutstandingPrincipal().compareTo(previous.getOutstandingPrincipal()) != 0) {
                throw new InvalidFinancialOperationException("The outstanding principal changed. Refresh the top-up calculation before approval.");
            }
        }
        ApprovalTerms terms = approvalTerms(context, previous, request);
        if (request.getExpectedCustomize() != null && (terms.customize() == null
                || !matchesCustomizePreview(request.getExpectedCustomize(), terms.customize()))) {
            throw new InvalidFinancialOperationException("The calculation settings changed. Refresh the repayment preview before approval.");
        }
        LocalDate disbursementDate = terms.disbursed();
        if (previous != null && dataService.getGroupTransactionsForLending(app.getGroupId()).stream()
                .anyMatch(entry -> previous.getLoanId().equals(entry.getLoanId()) && entry.getDate() != null
                        && entry.getDate().isAfter(disbursementDate))) {
            throw new InvalidFinancialOperationException("Top-up start date cannot precede a recorded loan transaction.");
        }
        boolean disburseNow = request.getDisburseImmediately();
        if (previous != null && !disburseNow) {
            throw new InvalidFinancialOperationException("A top-up must be disbursed when its existing loan is settled.");
        }
        if (disburseNow || context.group().getUseAvailableCashForGroupLoanLimit()) {
            validateAvailableFund(app.getGroupId(), terms.additional());
        }

        RepaymentPlan plan = repaymentPlan(terms);
        Loan loan = new Loan();
        loan.setId("loan-" + UUID.randomUUID());
        loan.setLoanId("LN-" + today.getYear() + "-" + String.format("%03d", context.groupLoans().size() + 1));
        loan.setApplicationId(app.getApplicationId());
        loan.setGroupId(app.getGroupId());
        loan.setGroupName(app.getGroupName());
        loan.setMemberId(app.getMemberId());
        loan.setMemberName(app.getMemberName());
        loan.setPurpose(app.getPurpose() != null ? app.getPurpose() : "Member Personal / Household Need");
        loan.setChequeNumber(normalizeChequeNumber(request.getChequeNumber()));
        loan.setPrincipalAmount(terms.principal());
        loan.setInterestRate(terms.rate());
        loan.setInterestRateBasis("MONTHLY");
        loan.setDurationMonths(terms.months());
        if (terms.customize() != null) {
            loan.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
            loan.setSlabConfigurationSnapshot(terms.customize());
        }
        loan.setInterestType(terms.type());
        loan.setTotalInterest(plan.preview().totalInterest());
        loan.setTotalPayable(plan.preview().totalRepayment());
        loan.setOutstandingPrincipal(terms.principal());
        loan.setOutstandingInterest(plan.preview().totalInterest());
        loan.setTotalOutstanding(plan.preview().totalRepayment());
        var recurring = plan.schedules().get(terms.customize() != null ? 0 : Math.min(1, plan.schedules().size() - 1));
        loan.setMonthlyInstallment(recurring.getEmiAmount());
        loan.setActual365FirstInstallment(terms.customize() == null);
        loan.setStartDate(terms.start());
        loan.setFirstEmiDueDate(terms.firstDue());
        loan.setEmiDueDay(terms.dueDay());
        loan.setNextDueDate(terms.firstDue());
        loan.setEmiLatePenalty(terms.penalty());
        loan.setCreatedBy(adminUsername);
        loan.setStatus(disburseNow ? LoanStatus.ACTIVE : LoanStatus.APPROVED);
        if (!disburseNow) loan.setPlannedDisbursementDate(disbursementDate);
        loan.setDisbursementDate(disburseNow ? disbursementDate : null);

        app.setApprovedAmount(terms.additional());
        app.setApprovedInterestRate(terms.rate());
        app.setApprovedDurationMonths(terms.months());
        app.setInterestType(terms.type());
        app.setAdminNotes(request.getAdminNotes());
        app.setReviewedBy(adminUsername);
        app.setReviewedAt(LocalDateTime.now());
        app.setUpdatedAt(app.getReviewedAt());
        app.setStatus(LoanApplicationStatus.APPROVED);
        app.setGeneratedLoanId(loan.getLoanId());

        List<LoanRepaymentSchedule> rows = plan.schedules();
        for (LoanRepaymentSchedule row : rows) {
            row.setId("sch-" + loan.getId() + "-" + row.getInstallmentNo());
            row.setLoanId(loan.getId());
            row.setGroupId(loan.getGroupId());
            row.setMemberId(loan.getMemberId());
        }
        List<Transaction> entries = new ArrayList<>();
        BigDecimal previousOutstanding = source == null ? BigDecimal.ZERO : source.originalOutstanding();
        BigDecimal transferred = sourcePrincipal(previous);
        if (previous != null) {
            entries.add(settleForTopUp(previous, loan, transferred, disbursementDate, adminUsername));
            previousRows.stream().filter(row -> row.getStatus() != RepaymentStatus.PAID).forEach(row -> {
                row.setStatus(RepaymentStatus.SETTLED);
                row.setOutstandingAmount(BigDecimal.ZERO);
                row.setPendingPrincipal(BigDecimal.ZERO);
                row.setPendingInterest(BigDecimal.ZERO);
                row.setRemainingPendingPrincipal(BigDecimal.ZERO);
                row.setRemainingPendingInterest(BigDecimal.ZERO);
            });
        }
        if (disburseNow) {
            entries.add(approvalEntry(loan, TransactionType.LOAN_DISBURSEMENT, terms.additional(),
                    loan.getDisbursementDate(), "DISB-" + loan.getLoanId(),
                    previous == null ? "Loan disbursement" : "Additional cash disbursed for loan top-up",
                    "BANK_TRANSFER", adminUsername));
        }
        BigDecimal groupDelta = loan.getTotalOutstanding().subtract(previousOutstanding);
        BigDecimal memberOutstanding = context.memberLoans().stream()
                .filter(LoanScheduleCalculatorSupport::isServicing)
                .filter(existing -> selected == null || !existing.getId().equals(selected.getId()))
                .map(Loan::getTotalOutstanding).reduce(loan.getTotalOutstanding(), BigDecimal::add);
        String action = previous != null ? "LOAN_TOP_UP_APPROVED"
                : disburseNow ? "LOAN_APPROVED_AND_DISBURSED" : "LOAN_APPROVED";
        AuditLog audit = new AuditLog(app.getGroupId(), adminUsername, adminUsername, action, "LOAN", loan.getLoanId(),
                previous == null ? "Requested " + app.getRequestedAmount()
                        : previous.getLoanId() + " principal transferred: " + transferred,
                "Principal " + terms.principal() + ", additional " + terms.additional() + ", start " + terms.start()
                        + ", first EMI " + terms.firstDue() + ", penalty " + terms.penalty()
                        + ", duration " + terms.months() + ", rate " + terms.rate(), "127.0.0.1");
        dataService.confirmLoanApproval(approval, loan, rows, source, previousRows, entries, audit,
                groupDelta, disburseNow ? memberOutstanding : null);

        dataService.findUserByMemberId(app.getMemberId()).ifPresent(user ->
                notificationService.sendNotification(app.getGroupId(), user.getId(), "USER",
                        previous != null ? "Loan top-up approved" : disburseNow ? "Loan sanctioned and disbursed" : "Loan sanctioned",
                        "Approved amount: ₹" + terms.additional() + ". Loan ID: " + loan.getLoanId(), "LOAN_APPROVED"));
        return loan;
    }

    private Transaction settleForTopUp(Loan previous, Loan replacement, BigDecimal amount, LocalDate date, String admin) {
        replacement.setRefinancedLoanId(previous.getLoanId());
        replacement.setTopUpAmount(replacement.getPrincipalAmount().subtract(amount));
        previous.setReplacementLoanId(replacement.getLoanId());
        previous.setSettlementDate(date);
        previous.setStatus(LoanStatus.CLOSED);
        previous.setOutstandingPrincipal(BigDecimal.ZERO);
        previous.setOutstandingInterest(BigDecimal.ZERO);
        previous.setOutstandingPenalty(BigDecimal.ZERO);
        previous.setPendingPrincipal(BigDecimal.ZERO);
        previous.setPendingInterest(BigDecimal.ZERO);
        previous.setTotalOutstanding(BigDecimal.ZERO);
        previous.setNextDueDate(null);
        previous.setOverdueInstallments(0);
        previous.setUpdatedAt(LocalDateTime.now());
        Transaction entry = approvalEntry(previous, TransactionType.ADJUSTMENT, amount, date,
                "TOPUP-" + replacement.getLoanId(), "Outstanding principal transferred to " + replacement.getLoanId()
                        + "; future interest ended at settlement", "NON_CASH", admin);
        entry.setCategory("LOAN_TOP_UP_SETTLEMENT");
        return entry;
    }

    private Transaction approvalEntry(Loan loan, TransactionType type, BigDecimal amount, LocalDate date,
                                      String reference, String description, String method, String admin) {
        return new Transaction("TXN-" + UUID.randomUUID(), loan.getGroupId(), loan.getMemberId(), loan.getMemberName(),
                loan.getLoanId(), type, amount, amount, BigDecimal.ZERO, date, reference, description, method, admin);
    }

    public Map<String, Object> getApprovalDetails(LoanApplication application) {
        LendingContext context = lendingContext(application.getMemberId(), application.getGroupId());
        Loan source = application.getTopUpLoanId() == null ? null : topUpSource(context, application.getTopUpLoanId());
        Group group = context.group();
        Map<String, Object> details = new java.util.HashMap<>(Map.of(
                "maxAdditional", approvalCapacity(context, source), "outstandingPrincipal", sourcePrincipal(source),
                "monthlyLoanInterestRate", defaultMonthlyRate(group, context.rules()), "interestType", interestType(context, source),
                "dueDay", group.getLoanDueDay(), "penalty", group.getLoanLatePenalty(),
                "today", LoanScheduleCalculatorSupport.today().toString()));
        details.put("loanCalculationMode", group.getLoanCalculationMode());
        if (group.getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE) {
            details.put("monthlyLoanInterestRate", group.getCustomizeMonthlyInterestPercent());
        }
        if (group.getDefaultLoanStartDate() != null && group.getDefaultFirstEmiDueDate() != null) {
            details.put("defaultLoanStartDate", group.getDefaultLoanStartDate().toString());
            details.put("defaultFirstEmiDueDate", group.getDefaultFirstEmiDueDate().toString());
        }
        return details;
    }

    public Map<String, Object> previewApproval(LoanApplication application, LoanApprovalRequest request) {
        LendingContext context = lendingContext(application.getMemberId(), application.getGroupId());
        Loan source = application.getTopUpLoanId() == null ? null : topUpSource(context, application.getTopUpLoanId());
        ApprovalTerms terms = approvalTerms(context, source, request);
        RepaymentPlan plan = repaymentPlan(terms);
        return Map.of("principal", terms.principal(), "outstandingPrincipal", sourcePrincipal(source),
                "monthlyLoanInterestRate", terms.rate(), "summary", plan.preview(), "schedule", plan.schedules().stream().map(ApprovalRow::from).toList());
    }

    public record ApprovalRow(int installmentNo, LocalDate dueDate, BigDecimal emiAmount,
                              BigDecimal principalAmount, BigDecimal interestAmount, BigDecimal closingPrincipal) {
        private static ApprovalRow from(LoanRepaymentSchedule row) {
            return new ApprovalRow(row.getInstallmentNo(), row.getDueDate(), row.getEmiAmount(),
                    row.getPrincipalAmount(), row.getInterestAmount(), row.getClosingPrincipal());
        }
    }

    private record ApprovalTerms(BigDecimal additional, BigDecimal principal, BigDecimal rate,
                                 int months, String type, LocalDate start, LocalDate firstDue, int dueDay, BigDecimal penalty, LocalDate disbursed,
                                 LoanSlabConfiguration.Snapshot customize) {}

    private ApprovalTerms approvalTerms(LendingContext context, Loan source, LoanApprovalRequest request) {
        BigDecimal additional = positiveAmount(request.getApprovedAmount());
        validateLoanAmount(additional, context, source);
        var customize = calculationSnapshot(context.group(), additional.add(sourcePrincipal(source)));
        if (customize == null) validateDuration(request.getDurationMonths());
        LocalDate start = request.getStartDate();
        LocalDate firstDue = request.getFirstEmiDueDate();
        if (start == null || firstDue == null || !firstDue.isAfter(start)) {
            throw new InvalidFinancialOperationException("Select a loan start date and a first EMI due date after it.");
        }
        LocalDate today = LoanScheduleCalculatorSupport.today();
        LocalDate disbursed = request.getDisbursementDate() != null ? request.getDisbursementDate()
                : start.isAfter(today) ? today : start;
        if (disbursed.isAfter(start)) {
            throw new InvalidFinancialOperationException("Loan start date must be on or after the disbursement date.");
        }
        if (request.getDisburseImmediately()) {
            LoanScheduleCalculatorSupport.validateDisbursementDate(disbursed, firstDue, today);
        }
        var effectiveRules = dataService.getLoanRulesForDate(context.group().getId(), disbursed).orElse(null);
        BigDecimal rate = defaultMonthlyRate(context.group(), effectiveRules);
        int dueDay = request.getEmiDueDay() == null ? firstDue.getDayOfMonth() : request.getEmiDueDay();
        if (dueDay < 1 || dueDay > 31 || !FinancialCalculator.monthlyDueDate(firstDue, dueDay, 0).equals(firstDue)) {
            throw new InvalidFinancialOperationException("The first EMI date must match the selected recurring due day.");
        }
        LocalDate sourceStart = source == null ? null : source.getStartDate() != null ? source.getStartDate() : source.getDisbursementDate();
        if (sourceStart != null && start.isBefore(sourceStart)) {
            throw new InvalidFinancialOperationException("Top-up start cannot precede the existing loan start.");
        }
        BigDecimal penalty = dataService.loanPenaltyForDueDate(context.group(), firstDue);
        String type = source != null || request.getInterestType() == null || request.getInterestType().isBlank()
                ? interestType(context, source) : normalizeInterestType(request.getInterestType());
        return new ApprovalTerms(additional, additional.add(sourcePrincipal(source)),
                customize == null ? rate : customize.monthlyInterestPercent(),
                customize == null ? request.getDurationMonths() : 0, customize == null ? type : "REDUCING",
                start, firstDue, dueDay, penalty, disbursed, customize);
    }

    private LoanSlabConfiguration.Snapshot calculationSnapshot(Group group, BigDecimal principal) {
        if (group.getLoanCalculationMode() != LoanCalculationMode.CUSTOMIZE) return null;
        return CustomizeLoanCalculator.snapshot(principal, group.getCustomizeMonthlyInterestPercent(),
                dataService.applicableLoanSlabs(group.getId()), LocalDateTime.now());
    }

    private boolean matchesCustomizePreview(LoanRepaymentPreview.CustomizeTerms expected, LoanSlabConfiguration.Snapshot saved) {
        return expected.monthlyInterestPercent() != null
                && saved.monthlyInterestPercent().compareTo(expected.monthlyInterestPercent()) == 0
                && saved.configuration().scope().equals(expected.scope())
                && saved.configuration().configurationVersion() == expected.configurationVersion();
    }

    private RepaymentPlan customizePlan(LoanSlabConfiguration.Snapshot snapshot, LocalDate firstDue, int dueDay, LocalDate asOf) {
        var schedule = CustomizeLoanCalculator.schedule(snapshot, firstDue, dueDay, List.of(), asOf);
        BigDecimal interest = schedule.stream().map(LoanRepaymentSchedule::getInterestAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        var preview = new LoanRepaymentPreview(schedule.getFirst().getEmiAmount(), schedule.getLast().getEmiAmount(),
                interest, snapshot.originalLoanAmount().add(interest),
                new LoanRepaymentPreview.CustomizeTerms(snapshot.monthlyInterestPercent(), snapshot.applicableSlab(),
                        snapshot.configuration().scope(), snapshot.configuration().configurationVersion()));
        return new RepaymentPlan(preview, schedule);
    }

    private RepaymentPlan repaymentPlan(ApprovalTerms terms) {
        if (terms.customize() != null) {
            return customizePlan(terms.customize(), terms.firstDue(), terms.dueDay(), terms.start());
        }
        return calculateRepayment(terms.principal(), terms.rate(), true, terms.months(), terms.type(),
                terms.start(), terms.firstDue(), terms.dueDay(), terms.disbursed());
    }

    private String normalizeChequeNumber(String chequeNumber) {
        if (chequeNumber == null) return null;
        String normalized = chequeNumber.trim();
        return normalized.isBlank() ? null : normalized;
    }

    private static void validateDuration(Integer months) {
        if (months == null || months < 1 || months > LoanRepaymentPreview.MAX_DURATION_MONTHS) {
            throw new InvalidFinancialOperationException(
                    "Loan duration must be between 1 and " + LoanRepaymentPreview.MAX_DURATION_MONTHS + " months.");
        }
    }

    private static BigDecimal defaultMonthlyRate(Group group, GroupMasterData rules) {
        if (rules != null && (rules.getMonthlyLoanInterestRate() != null || rules.getLoanInterestRate() != null)) {
            return FinancialCalculator.monthlyRate(rules.getMonthlyLoanInterestRate(), rules.getLoanInterestRate());
        }
        return FinancialCalculator.monthlyRate(group.getMonthlyLoanInterestRate(), group.getDefaultInterestRate());
    }

    private static String defaultInterestType(Group group, GroupMasterData rules) {
        if (rules != null && rules.getLoanInterestType() != null) return rules.getLoanInterestType();
        return group.getLoanInterestType() != null ? group.getLoanInterestType() : "REDUCING_BALANCE";
    }

    private static String normalizeInterestType(String type) {
        return "FLAT".equalsIgnoreCase(type.trim()) ? "FLAT" : "REDUCING";
    }

    private record RepaymentPlan(LoanRepaymentPreview preview, List<LoanRepaymentSchedule> schedules) {}

    private static RepaymentPlan calculateRepayment(BigDecimal principal, BigDecimal rate, boolean monthlyRate,
                                                    int months, String interestType, LocalDate startDate, LocalDate firstDueDate, Integer dueDay, LocalDate disbursed) {
        List<LoanRepaymentSchedule> schedule = "FLAT".equals(interestType)
                ? flatSchedule(principal, monthlyRate ? rate.multiply(BigDecimal.valueOf(12)) : rate, months, startDate)
                : FinancialCalculator.generateAmortizationSchedule(principal, rate, monthlyRate, months, startDate);
        if (firstDueDate != null) {
            schedule.forEach(row -> row.setDueDate(FinancialCalculator.monthlyDueDate(firstDueDate, dueDay, row.getInstallmentNo() - 1)));
        }
        if (disbursed != null) FinancialCalculator.priceFirstInstallment(schedule.getFirst(), rate, monthlyRate, disbursed);
        BigDecimal interest = schedule.stream().map(LoanRepaymentSchedule::getInterestAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal total = schedule.stream().map(LoanRepaymentSchedule::getTotalDue)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new RepaymentPlan(new LoanRepaymentPreview(schedule.getFirst().getEmiAmount(),
                schedule.getLast().getEmiAmount(), interest, total), schedule);
    }

    private static List<LoanRepaymentSchedule> flatSchedule(BigDecimal principal, BigDecimal annualRate,
                                                            int months, LocalDate startDate) {
        BigDecimal totalInterest = FinancialCalculator.calculateFlatInterest(principal, annualRate, months);
        BigDecimal emi = FinancialCalculator.calculateFlatMonthlyPayment(principal, totalInterest, months);
        BigDecimal regularPrincipal = principal.divide(BigDecimal.valueOf(months), 2, FinancialCalculator.ROUNDING);
        BigDecimal remainingPrincipal = principal;
        BigDecimal remainingInterest = totalInterest;
        List<LoanRepaymentSchedule> schedule = new ArrayList<>(months);

        for (int i = 1; i <= months; i++) {
            BigDecimal principalDue = i == months ? remainingPrincipal : regularPrincipal.min(remainingPrincipal);
            BigDecimal interestDue = i == months ? remainingInterest : emi.subtract(principalDue).min(remainingInterest);
            BigDecimal due = principalDue.add(interestDue);
            LoanRepaymentSchedule item = new LoanRepaymentSchedule();
            item.setInstallmentNo(i);
            item.setDueDate(startDate.plusMonths(i));
            item.setOpeningPrincipal(remainingPrincipal);
            item.setEmiAmount(due);
            item.setPrincipalAmount(principalDue);
            item.setInterestAmount(interestDue);
            item.setPenaltyAmount(BigDecimal.ZERO);
            item.setTotalDue(due);
            item.setPaidAmount(BigDecimal.ZERO);
            item.setOutstandingAmount(due);
            remainingPrincipal = remainingPrincipal.subtract(principalDue);
            remainingInterest = remainingInterest.subtract(interestDue);
            item.setClosingPrincipal(remainingPrincipal);
            item.setStatus(i == 1 ? RepaymentStatus.DUE : RepaymentStatus.UPCOMING);
            schedule.add(item);
        }
        return schedule;
    }

    private record LendingContext(Member member, Group group, GroupMasterData rules, List<Loan> groupLoans,
                                  List<Loan> memberLoans, BigDecimal groupLimit, BigDecimal memberLimit,
                                  BigDecimal outstandingLimit) {}

    private LendingContext lendingContext(String memberId, String groupId) {
        Member member = dataService.getMemberForLending(memberId, groupId);
        return lendingContext(member, dataService.getGroupForLending(member.getGroupId()));
    }

    private LendingContext lendingContext(Member member, Group group) {
        GroupMasterData rules = dataService.getCurrentLoanRules(group.getId()).orElse(null);
        List<Loan> groupLoans = dataService.getGroupLoansForLending(group.getId());
        List<Loan> memberLoans = groupLoans.stream().filter(LoanApplicationService::countsTowardLimits)
                .filter(loan -> member.getMemberId().equals(loan.getMemberId())).toList();
        BigDecimal groupLimit = limit(rules == null ? null : rules.getMaxLoanAmount(), group.getMaxLoanAmount());
        BigDecimal memberLimit = limit(member.getLoanCapacity(),
                limit(rules == null ? null : rules.getMaxLoanAmountPerMember(), group.getMaxLoanAmountPerMember()));
        BigDecimal outstandingLimit = limit(rules == null ? null : rules.getMaxOutstandingLoanAmount(), group.getMaxOutstandingLoanAmount());
        return new LendingContext(member, group, rules, groupLoans, memberLoans, groupLimit, memberLimit, outstandingLimit);
    }

    private static BigDecimal limit(BigDecimal preferred, BigDecimal fallback) {
        return preferred != null ? preferred : fallback != null ? fallback : Group.DEFAULT_LOAN_LIMIT;
    }

    private static boolean countsTowardLimits(Loan loan) {
        return LoanScheduleCalculatorSupport.isServicing(loan) || loan.getStatus() == LoanStatus.APPROVED;
    }

    private static BigDecimal positiveAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2) {
            throw new InvalidFinancialOperationException("Loan amount must be positive with at most two decimals.");
        }
        return FinancialCalculator.round(amount);
    }

    private static BigDecimal sourcePrincipal(Loan source) {
        return source == null ? BigDecimal.ZERO : source.getOutstandingPrincipal();
    }

    private static BigDecimal outstandingPrincipal(List<Loan> loans) {
        return loans.stream().map(Loan::getOutstandingPrincipal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private record Capacity(BigDecimal amount, String rule) {
        private Capacity limitedBy(BigDecimal remaining, String limitingRule) {
            BigDecimal allowed = remaining.max(BigDecimal.ZERO);
            return allowed.compareTo(amount) < 0 ? new Capacity(allowed, limitingRule) : this;
        }
    }

    private Capacity lendingCapacity(LendingContext context, Loan source) {
        BigDecimal memberOpen = outstandingPrincipal(context.memberLoans());
        BigDecimal individualExposure = context.member().getLoanCapacity() == null ? sourcePrincipal(source) : memberOpen;
        Capacity capacity = new Capacity(context.memberLimit().subtract(individualExposure).max(BigDecimal.ZERO),
                "your individual loan limit")
                .limitedBy(context.outstandingLimit().subtract(memberOpen), "your total outstanding principal limit");
        if (context.group().getUseAvailableCashForGroupLoanLimit()) return capacity;
        BigDecimal groupOpen = context.groupLoans().stream().filter(LoanApplicationService::countsTowardLimits)
                .map(Loan::getOutstandingPrincipal).reduce(BigDecimal.ZERO, BigDecimal::add);
        return capacity.limitedBy(context.groupLimit().subtract(groupOpen), "the group's total lending cap");
    }

    private BigDecimal approvalCapacity(LendingContext context, Loan source) {
        Capacity capacity = lendingCapacity(context, source);
        if (context.group().getUseAvailableCashForGroupLoanLimit()) {
            capacity = capacity.limitedBy(groupFundService.getCurrentLendingCapacity(context.group().getId()),
                    "the group's available cash");
        }
        return capacity.amount();
    }

    private void validateLoanAmount(BigDecimal amount, LendingContext context, Loan source) {
        Capacity capacity = lendingCapacity(context, source);
        if (amount.compareTo(capacity.amount()) > 0) {
            throw new InvalidFinancialOperationException("You can request up to ₹" + capacity.amount()
                    + " under " + capacity.rule() + ".");
        }
    }

    private record LoanEligibility(boolean eligible, String reason, BigDecimal maxAdditional) {}

    private LoanEligibility eligibility(LendingContext context, Loan source, BigDecimal cash) {
        Capacity capacity = lendingCapacity(context, source).limitedBy(cash, "the group's available cash");
        String reason = borrowingBlock(context, source);
        if (reason == null && capacity.amount().signum() == 0) {
            reason = "No additional amount is available under " + capacity.rule() + ".";
        }
        return new LoanEligibility(reason == null, reason == null ? "Eligible to apply for a loan." : reason, capacity.amount());
    }

    private Loan topUpSource(LendingContext context, String loanId) {
        return context.memberLoans().stream().filter(LoanScheduleCalculatorSupport::isServicing)
                .filter(loan -> loanId.equals(loan.getId()))
                .filter(loan -> sourcePrincipal(loan).signum() > 0)
                .findFirst().orElseThrow(() -> new InvalidFinancialOperationException("Select one of your active loans for a top-up."));
    }

    private int maxActiveLoans(Group group) {
        return group.isAllowMultipleLoans() ? (group.getMaxActiveLoans() > 0 ? group.getMaxActiveLoans() : 2) : 1;
    }

    private String borrowingBlock(LendingContext context, Loan source) {
        if (context.member().getStatus() != MemberStatus.ACTIVE) return "Member profile is not active.";
        if (context.memberLoans().stream().anyMatch(loan -> loan.getStatus() == LoanStatus.OVERDUE || loan.getOverdueInstallments() > 0)) {
            return "Overdue loan installments must be cleared first.";
        }
        if (source == null && context.memberLoans().size() >= maxActiveLoans(context.group())) {
            return context.group().isAllowMultipleLoans() ? "Reached the group limit for active or approved loans."
                    : "Your group allows one active or approved loan. You can request a top-up on an active loan.";
        }
        return null;
    }

    private void validateBorrower(LendingContext context, Loan source) {
        String blocked = borrowingBlock(context, source);
        if (blocked != null) throw new InvalidFinancialOperationException(blocked);
    }

    private static String interestType(LendingContext context, Loan source) {
        return source != null ? "REDUCING" : normalizeInterestType(defaultInterestType(context.group(), context.rules()));
    }

    /**
     * Executes separate disbursement step for an already approved loan.
     * Section 26: Loan Disbursement
     * Flow: Loan Request -> Approval -> Approved -> Disbursement -> Loan Active.
     * Reduces group available cash fund and increases member loan principal outstanding.
     */
    public Loan disburseLoan(String loanId, LocalDate disbursementDate, String paymentMethod, String referenceNumber, String adminUsername) {
        Loan loan = dataService.findLoanById(loanId)
                .or(() -> dataService.findLoanByLoanId(loanId))
                .orElseThrow(() -> new ResourceNotFoundException("Loan record not found with ID: " + loanId));

        if (loan.getStatus() != LoanStatus.APPROVED && loan.getStatus() != LoanStatus.PENDING) {
            throw new InvalidFinancialOperationException("Loan is already in status: " + loan.getStatus() + ". Only APPROVED loans can be disbursed.");
        }

        LocalDate disbDate = disbursementDate != null ? disbursementDate : LoanScheduleCalculatorSupport.today();
        validateAvailableFund(loan.getGroupId(), loan.getPrincipalAmount());
        String method = (paymentMethod != null && !paymentMethod.isBlank()) ? paymentMethod : "BANK_TRANSFER";
        String ref = (referenceNumber != null && !referenceNumber.isBlank()) ? referenceNumber : ("DISB-" + loan.getLoanId());

        var schedule = dataService.priceDisbursement(loan, disbDate);
        loan.setStatus(LoanStatus.ACTIVE);
        loan.setDisbursementDate(disbDate);
        loan.setNextDueDate(loan.getFirstEmiDueDate() != null ? loan.getFirstEmiDueDate() : disbDate.plusMonths(1));
        Loan savedLoan = dataService.saveLoan(loan);
        if (!schedule.isEmpty()) dataService.saveLoanSchedule(savedLoan.getId(), schedule);

        // Update Member profile
        Member member = dataService.findMemberByMemberId(loan.getMemberId()).orElse(null);
        if (member != null) {
            member.setActiveLoanId(savedLoan.getLoanId());
            member.setCurrentLoanOutstanding(savedLoan.getTotalOutstanding());
            dataService.saveMember(member);
        }

        // Update Group aggregate outstanding
        Group group = dataService.findGroupById(loan.getGroupId()).orElse(null);
        if (group != null) {
            BigDecimal grpLoan = group.getTotalLoanOutstanding() != null ? group.getTotalLoanOutstanding() : BigDecimal.ZERO;
            group.setTotalLoanOutstanding(grpLoan.add(savedLoan.getTotalOutstanding()));
            dataService.saveGroup(group);
        }

        // Record Disbursement Transaction in Ledger
        transactionService.recordTransaction(
                loan.getGroupId(), loan.getMemberId(), loan.getMemberName(), savedLoan.getLoanId(),
                TransactionType.LOAN_DISBURSEMENT, savedLoan.getPrincipalAmount(), savedLoan.getPrincipalAmount(), BigDecimal.ZERO,
                disbDate, ref,
                "Disbursement for sanctioned loan " + savedLoan.getLoanId() + " via " + method,
                method, adminUsername
        );

        // Notify member
        dataService.findUserByMemberId(loan.getMemberId()).ifPresent(u ->
                notificationService.sendNotification(loan.getGroupId(), u.getId(), "USER",
                        "Loan Disbursed!",
                        "Your sanctioned loan of ₹" + savedLoan.getPrincipalAmount() + " (ID: " + savedLoan.getLoanId() + 
                                ") has been successfully disbursed.",
                        "LOAN_DISBURSED")
        );

        // Audit log
        auditService.log(loan.getGroupId(), adminUsername, adminUsername, "LOAN_DISBURSED", "LOAN",
                savedLoan.getLoanId(), "APPROVED", "DISBURSED ₹" + savedLoan.getPrincipalAmount() + " via " + method, "127.0.0.1");

        return savedLoan;
    }

    private void validateAvailableFund(String groupId, BigDecimal requestedAmount) {
        BigDecimal availableFund = groupFundService.getCurrentLendingCapacity(groupId);
        if (requestedAmount.compareTo(availableFund) > 0) {
            throw new InsufficientGroupFundsException(availableFund, requestedAmount);
        }
    }

    public synchronized LoanApplication rejectApplication(String applicationId, String rejectionReason, String adminUsername) {
        var review = dataService.beginLoanApproval(getApplicationById(applicationId));
        LoanApplication app = review.application();

        if (app.getStatus() != LoanApplicationStatus.PENDING) {
            throw new InvalidFinancialOperationException("Application is already " + app.getStatus());
        }

        app.setStatus(LoanApplicationStatus.REJECTED);
        app.setRejectionReason(rejectionReason);
        app.setReviewedBy(adminUsername);
        app.setReviewedAt(LocalDateTime.now());

        app.setUpdatedAt(app.getReviewedAt());
        AuditLog audit = new AuditLog(app.getGroupId(), adminUsername, adminUsername, "LOAN_REJECTED", "LOAN_APPLICATION",
                app.getApplicationId(), "PENDING", "REJECTED: " + rejectionReason, "127.0.0.1");
        LoanApplication saved = dataService.rejectLoanApplication(review, audit);

        // Notify member
        dataService.findUserByMemberId(app.getMemberId()).ifPresent(u ->
                notificationService.sendNotification(app.getGroupId(), u.getId(), "USER",
                        "Loan Application Update",
                        "Your loan application has been rejected. Reason: " + rejectionReason,
                        "LOAN_REJECTED")
        );

        return saved;
    }

    public Map<String, Object> getLoanEligibility(String memberId) {
        return getLoanEligibility(memberId, null);
    }

    public Map<String, Object> getLoanEligibility(String memberId, String groupId) {
        LendingContext context = lendingContext(memberId, groupId);
        List<Loan> active = context.memberLoans().stream().filter(LoanScheduleCalculatorSupport::isServicing).toList();
        BigDecimal cash = groupFundService.getCurrentLendingCapacity(context.group().getId());
        LoanEligibility newLoan = eligibility(context, null, cash);
        var topUps = active.stream().filter(loan -> sourcePrincipal(loan).signum() > 0)
                .map(loan -> {
                    LoanEligibility topUp = eligibility(context, loan, cash);
                    return Map.of("id", loan.getId(), "loanId", loan.getLoanId(),
                            "outstandingPrincipal", sourcePrincipal(loan), "maxAdditional", topUp.maxAdditional(),
                            "eligible", topUp.eligible(), "reason", topUp.reason());
                }).toList();
        Map<String, Object> result = new java.util.HashMap<>();
        result.put("loanCalculationMode", context.group().getLoanCalculationMode());
        if (context.group().getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE) {
            result.put("customizeMonthlyInterestPercent", context.group().getCustomizeMonthlyInterestPercent());
        }
        result.put("eligible", newLoan.eligible());
        result.put("reason", newLoan.reason());
        result.put("activeLoanCount", active.size());
        result.put("activeLoans", active);
        result.put("topUpOptions", topUps);
        result.put("totalOutstanding", outstandingPrincipal(active));
        result.put("allowMultipleLoans", context.group().isAllowMultipleLoans());
        result.put("maxActiveLoans", maxActiveLoans(context.group()));
        result.put("maxPerMember", context.memberLimit());
        result.put("maxIndividualLoanLimit", context.memberLimit());
        result.put("maxLoanAmountPerMember", context.memberLimit());
        result.put("maxAdditional", newLoan.maxAdditional());
        result.put("maxLoanAmount", context.groupLimit());
        result.put("maxGroupLoanCapacity", context.groupLimit());
        result.put("maxOutstandingLoanAmount", context.outstandingLimit());
        result.put("maxOutstandingLimit", context.outstandingLimit());
        result.put("availableGroupFund", cash);
        result.put("useAvailableCashForGroupLoanLimit", context.group().getUseAvailableCashForGroupLoanLimit());
        BigDecimal rate = defaultMonthlyRate(context.group(), context.rules());
        String type = interestType(context, null);
        result.put("monthlyLoanInterestRate", context.group().getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE
                ? context.group().getCustomizeMonthlyInterestPercent() : rate);
        result.put("defaultInterestRate", rate.multiply(BigDecimal.valueOf(12)));
        result.put("interestRate", rate.multiply(BigDecimal.valueOf(12)));
        result.put("loanInterestType", type);
        result.put("interestType", context.group().getLoanCalculationMode() == LoanCalculationMode.CUSTOMIZE ? "REDUCING" : type);
        return result;
    }
}
