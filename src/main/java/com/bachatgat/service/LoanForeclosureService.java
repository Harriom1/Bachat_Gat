package com.bachatgat.service;

import com.bachatgat.exception.ForbiddenException;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.exception.ResourceNotFoundException;
import com.bachatgat.model.*;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.FirestoreDataService.LoanPaymentState;
import com.bachatgat.repository.LoanScheduleCalculatorSupport;
import com.bachatgat.security.GroupSecurityService;
import com.bachatgat.security.UserPrincipal;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static com.bachatgat.service.LoanForeclosureCalculator.money;
import static java.math.BigDecimal.ZERO;

@Service
public class LoanForeclosureService {
    private static final Set<Role> OPERATORS = Set.of(Role.ADMIN, Role.PRESIDENT, Role.SECRETARY, Role.SUPER_ADMIN);
    private static final Set<String> PAYMENT_METHODS = Set.of("CASH", "UPI", "BANK_TRANSFER", "CHEQUE");

    private final FirestoreDataService data;
    private final GroupSecurityService security;
    private final ObjectMapper mapper;

    public LoanForeclosureService(FirestoreDataService data, GroupSecurityService security, ObjectMapper mapper) {
        this.data = data;
        this.security = security;
        this.mapper = mapper;
    }

    public Preview preview(String id, QuoteRequest request, UserPrincipal user) {
        return calculate(state(id, user), request, user);
    }

    public Settlement current(String id, UserPrincipal user) {
        return current(state(id, user).loan());
    }

    public Settlement receiptForMember(String id, UserPrincipal user) {
        Loan cached = data.findLoanById(id).orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + id));
        if (user == null || user.getGroupId() == null || !user.getGroupId().equalsIgnoreCase(cached.getGroupId())
                || user.getMemberId() == null || !user.getMemberId().equalsIgnoreCase(cached.getMemberId())) {
            throw new ForbiddenException("You may view only your own foreclosure receipt.");
        }
        Settlement settlement = current(data.beginLoanPayment(cached).loan());
        if (settlement == null || settlement.receipts().isEmpty()) {
            throw new ResourceNotFoundException("Foreclosure receipt not found: " + id);
        }
        return settlement;
    }

    public ChargePolicy configure(String id, ChargePolicy requested, UserPrincipal user) {
        LoanPaymentState state = state(id, user);
        require(user.getRole() != Role.SECRETARY, "Only the group president or administrator can configure charges.");
        require(LoanScheduleCalculatorSupport.isServicing(state.loan()) && !state.loan().isForeclosurePaymentStarted(),
                "Charge configuration requires a servicing loan without a posted foreclosure receipt.");
        require(requested != null && requested.type() != null, "Select a foreclosure charge type.");
        BigDecimal value = requested.type() == ChargeType.NONE ? ZERO : requested.value();
        require(value != null && value.signum() >= 0 && value.stripTrailingZeros().scale() <= 4,
                "Enter a valid non-negative charge with at most four decimal places.");
        if (requested.type() == ChargeType.PERCENTAGE) {
            require(value.compareTo(BigDecimal.valueOf(100)) <= 0, "The percentage cannot exceed 100.");
        }
        if (requested.type() == ChargeType.FIXED) {
            require(value.stripTrailingZeros().scale() <= 2, "A fixed charge must use whole paise.");
        }
        if (value.signum() > 0) {
            require(validText(requested.agreementReference()) && validText(requested.permissionBasis()),
                    "Record both the loan agreement clause and the applicable permission for this charge.");
        }
        ChargePolicy policy = new ChargePolicy(requested.type(), value, requested.agreementReference(),
                requested.permissionBasis(), user.getUsername());
        state.loan().setForeclosureChargePolicy(policy);
        data.saveForeclosure(state, null, List.of(), null, false);
        return policy;
    }

    public Settlement confirm(String id, Confirmation confirmation, UserPrincipal user) {
        var state = state(id, user);
        Loan loan = state.loan();
        require(confirmation != null && confirmation.token() != null, "Preview the calculation before confirming.");
        Settlement current = current(loan);
        if (current != null && confirmation.token().equals(current.quoteToken()) && loan.isForeclosurePaymentStarted()) {
            return current;
        }
        Preview preview = calculate(state, confirmation.request(), user);
        require(preview.token().equals(confirmation.token()), "The calculation has changed. Preview it again.");
        if (current != null && preview.token().equals(current.quoteToken())) return current;
        LocalDateTime now = LocalDateTime.now();
        boolean create = current == null;
        var revision = new Revision(preview.quote(), preview.token(), user.getUsername(), user.getRole(), now);
        Settlement approved = create
                ? new Settlement("FC-" + UUID.randomUUID(), loan.getId(), loan.getGroupId(), Status.CONFIRMED,
                        preview.quote(), preview.token(), user.getUsername(), user.getRole(), now,
                        user.getUsername(), user.getRole(), now, List.of(), money(ZERO), preview.quote().payable(),
                        null, preview.quote(), List.of(revision), List.of(), List.of())
                : new Settlement(current.reference(), loan.getId(), loan.getGroupId(), current.status(),
                        preview.quote(), preview.token(), current.initiatedBy(), current.initiatedRole(), now,
                        user.getUsername(), user.getRole(), now, current.receipts(), current.amountReceived(),
                        preview.quote().payable(), null, loan.isForeclosurePaymentStarted() ? current.initialQuote() : preview.quote(),
                        append(current.revisions(), revision), current.adjustments(), current.reversals());
        loan.setForeclosureReference(approved.reference());
        data.saveForeclosure(state, null, List.of(), approved, create);
        return approved;
    }

    public Settlement recordPayment(String id, Payment payment, UserPrincipal user) {
        var state = state(id, user);
        Loan loan = state.loan();
        Settlement approved = current(loan);
        require(approved != null && payment != null && approved.reference().equals(payment.foreclosureReference()),
                "Confirm the current foreclosure calculation before posting a payment.");
        require(validText(payment.reference()) && validMoney(payment.amount(), true),
                "Enter a unique payment reference and a non-negative amount in whole paise.");
        String reference = payment.reference().trim();
        String method = Objects.requireNonNullElse(payment.paymentMethod(), "").trim().toUpperCase(Locale.ROOT);
        require(PAYMENT_METHODS.contains(method), "Select a supported payment method.");
        BigDecimal amount = money(payment.amount());
        for (Receipt receipt : approved.receipts()) {
            if (receipt.reference().equalsIgnoreCase(reference)) {
                require(receipt.amount().compareTo(amount) == 0 && method.equals(receipt.paymentMethod())
                                && receipt.valueDate().equals(payment.valueDate())
                                && approved.effectiveReceipts().contains(receipt),
                        "This payment reference already belongs to a different or reversed receipt.");
                return approved;
            }
        }
        require(LoanScheduleCalculatorSupport.isServicing(loan) && approved.status() != Status.CLOSED,
                "The loan is already closed or unavailable for payment.");
        Quote approvedQuote = approved.quote();
        require(approved.quoteToken() != null && approvedQuote.valueDate().equals(payment.valueDate()),
                "Confirm a payoff for the verified receipt's value date.");
        var existing = loanTransactions(loan);
        require(existing.stream().noneMatch(t -> reference.equalsIgnoreCase(t.getReference())),
                "This reference has already been posted to the loan.");
        QuoteRequest request = new QuoteRequest(approvedQuote.method(), approvedQuote.valueDate(), approvedQuote.charge().waiverReason());
        boolean started = loan.isForeclosurePaymentStarted();
        var calculated = started ? continuation(loan, approved, request) : initial(state, request, user, approvedQuote.charge(), existing, approved);
        require(started || calculated.token().equals(approved.quoteToken()),
                "A payment or loan change made the quote stale. Reconfirm before posting.");
        Quote quote = calculated.quote();
        require((amount.signum() > 0 || quote.payable().signum() == 0) && amount.compareTo(quote.payable()) <= 0,
                "Payment must be within the remaining amount.");

        Balance gross = LoanForeclosureCalculator.balance(quote);
        BigDecimal creditTotal = calculated.adjustments().stream().map(CreditUse::amount).reduce(ZERO, BigDecimal::add);
        Balance concession = gross.allocate(creditTotal);
        Balance cash = gross.minus(concession).allocate(amount);
        Balance unpaid = gross.minus(concession).minus(cash);
        require(gross.principal().compareTo(loan.getOutstandingPrincipal()) == 0,
                "The outstanding principal changed. Refresh the loan.");
        boolean closed = unpaid.total().signum() == 0;
        List<Transaction> entries = new ArrayList<>();
        if (cash.principal().add(cash.interest()).signum() > 0) {
            entries.add(entry(loan, quote, TransactionType.LOAN_REPAYMENT, cash.principal().add(cash.interest()),
                    cash.principal(), cash.interest(), reference, method, user, approved.reference()));
        }
        if (cash.penalties().signum() > 0) {
            entries.add(entry(loan, quote, TransactionType.LOAN_PENALTY_INCOME, cash.penalties(), ZERO,
                    ZERO, reference, method, user, approved.reference()));
        }
        if (cash.charge().signum() > 0) {
            entries.add(entry(loan, quote, TransactionType.OTHER_INCOME, cash.charge(), ZERO,
                    ZERO, reference, method, user, approved.reference()));
        }
        if (creditTotal.signum() > 0) {
            Transaction credit = entry(loan, quote, TransactionType.ADJUSTMENT, creditTotal, concession.principal(),
                    ZERO, reference, "NON_CASH", user, approved.reference());
            credit.setCategory("LOAN_FORECLOSURE_CREDIT");
            entries.add(credit);
        }
        LocalDateTime now = LocalDateTime.now();
        var receipt = new Receipt(reference, method, user.getUsername(), user.getRole(), now, quote.valueDate(), amount,
                cash.principal(), cash.interest(), cash.penalties(), cash.charge(), entries.stream().map(Transaction::getId).toList(),
                quote, cash, concession, calculated.adjustments());
        Settlement updated = update(approved, closed ? Status.CLOSED : Status.PARTIALLY_PAID, quote,
                approved.quoteToken(), append(approved.receipts(), receipt), approved.adjustments(),
                approved.reversals(), approved.amountReceived().add(amount), unpaid.total(), closed ? now : null);
        loan.setPrincipalPaid(loan.getPrincipalPaid().add(cash.principal()));
        loan.setInterestPaid(loan.getInterestPaid().add(cash.interest()));
        loan.setTotalPaid(loan.getTotalPaid().add(amount));
        applyBalance(loan, unpaid, closed, quote.valueDate());
        data.saveForeclosure(state, null, entries, updated, false);
        return updated;
    }

    public Settlement addAdjustment(String id, AdjustmentRequest request, UserPrincipal user) {
        var state = state(id, user);
        requireManager(user);
        var loan = state.loan();
        var settlement = current(loan);
        require(settlement != null && settlement.status() != Status.CLOSED && LoanScheduleCalculatorSupport.isServicing(loan),
                "Confirm a payoff before approving a credit on an open settlement.");
        require(request != null && validText(request.reference()) && validText(request.reason())
                        && validMoney(request.amount(), false) && request.valueDate() != null,
                "Enter a credit reference, reason, value date and positive amount in whole paise.");
        String reference = request.reference().trim();
        for (Adjustment existing : settlement.adjustments()) {
            if (existing.reference().equalsIgnoreCase(reference)) {
                require(existing.amount().compareTo(request.amount()) == 0 && existing.reason().equals(request.reason().trim())
                                && existing.valueDate().equals(request.valueDate()), "This credit reference is already in use.");
                return settlement;
            }
        }
        Quote quote = settlement.quote();
        Preview priced = calculate(state, new QuoteRequest(quote.method(), request.valueDate(), quote.charge().waiverReason()), user);
        require(request.amount().compareTo(priced.quote().payable()) <= 0, "The credit exceeds the remaining payoff.");
        var credit = new Adjustment(reference, money(request.amount()), request.valueDate(), request.reason().trim(),
                user.getUsername(), user.getRole(), LocalDateTime.now());
        Settlement updated = update(settlement, settlement.status(), quote, null, settlement.receipts(),
                append(settlement.adjustments(), credit), settlement.reversals(), settlement.amountReceived(),
                settlement.remaining(), null);
        data.saveForeclosure(state, List.of(), updated, audit(user, loan, "FORECLOSURE_CREDIT_APPROVED",
                settlement.reference(), null, reference + " | " + credit.amount() + " | " + credit.valueDate() + " | " + credit.reason()));
        return updated;
    }

    public Settlement reverse(String id, ReversalRequest request, UserPrincipal user) {
        var state = state(id, user);
        requireManager(user);
        Loan loan = state.loan();
        Settlement settlement = current(loan);
        require(settlement != null && request != null && validText(request.receiptReference())
                        && validText(request.reference()) && validText(request.reason()),
                "Enter the original receipt reference, a reversal reference and a reason.");
        String reference = request.reference().trim();
        for (Reversal existing : settlement.reversals()) {
            if (existing.reference().equalsIgnoreCase(reference)) {
                require(existing.receiptReference().equalsIgnoreCase(request.receiptReference().trim())
                        && existing.reason().equals(request.reason().trim()), "This reversal reference is already in use.");
                return settlement;
            }
        }
        var effective = settlement.effectiveReceipts();
        require(!effective.isEmpty(), "There is no posted receipt to reverse.");
        Receipt receipt = effective.getLast();
        require(receipt.reference().equalsIgnoreCase(request.receiptReference().trim()),
                "Reverse the latest posted receipt before reversing an earlier receipt.");
        List<Transaction> existing = loanTransactions(loan);
        require(existing.stream().noneMatch(t -> reference.equalsIgnoreCase(t.getReference())),
                "This reversal reference is already in use.");
        List<Transaction> entries = new ArrayList<>();
        Quote basis = receipt.basis() == null ? settlement.initialQuote() : receipt.basis();
        for (String transactionId : receipt.transactionIds()) {
            Transaction original = existing.stream().filter(t -> transactionId.equals(t.getId())).findFirst()
                    .orElseThrow(() -> new InvalidFinancialOperationException("An original ledger entry is missing."));
            Transaction inverse = entry(loan, basis, original.getType(), original.getAmount().negate(),
                    original.getPrincipalAmount().negate(), original.getInterestAmount().negate(),
                    reference, original.getPaymentMethod(), user, settlement.reference());
            inverse.setCategory("LOAN_FORECLOSURE_REVERSAL");
            inverse.setIdempotencyKey("REVERSAL:" + original.getId());
            entries.add(inverse);
        }
        var reversal = new Reversal(receipt.reference(), reference, request.reason().trim(), user.getUsername(),
                user.getRole(), LocalDateTime.now(), receipt.amount(), entries.stream().map(Transaction::getId).toList());
        var reversed = append(settlement.reversals(), reversal);
        Settlement provisional = update(settlement, Status.PARTIALLY_PAID, basis, null, settlement.receipts(),
                settlement.adjustments(), reversed, settlement.amountReceived().subtract(receipt.amount()), ZERO, null);
        loan.setPrincipalPaid(loan.getPrincipalPaid().subtract(receipt.principal()));
        loan.setInterestPaid(loan.getInterestPaid().subtract(receipt.interest()));
        loan.setTotalPaid(loan.getTotalPaid().subtract(receipt.amount()));
        Preview repriced = continuation(loan, provisional, new QuoteRequest(basis.method(), receipt.valueDate(), basis.charge().waiverReason()));
        // Credits remain available, but the book balance only changes when a credit is used again.
        applyBalance(loan, LoanForeclosureCalculator.balance(repriced.quote()), false, null);
        Settlement updated = update(provisional, Status.PARTIALLY_PAID, repriced.quote(), null, provisional.receipts(),
                provisional.adjustments(), reversed, provisional.amountReceived(), repriced.quote().payable(), null);
        data.saveForeclosure(state, entries, updated, audit(user, loan, "FORECLOSURE_RECEIPT_REVERSED",
                settlement.reference(), receipt.reference() + " | " + receipt.amount(), reference + " | " + reversal.reason()));
        return updated;
    }

    private static void applyBalance(Loan loan, Balance remaining, boolean closed, LocalDate date) {
        loan.setForeclosurePaymentStarted(true);
        loan.setTotalInterest(loan.getInterestPaid().add(remaining.interest()));
        loan.setTotalPayable(loan.getTotalPaid().add(remaining.total()));
        loan.setOutstandingPrincipal(remaining.principal());
        loan.setOutstandingInterest(remaining.interest());
        loan.setPendingInterest(remaining.interest());
        loan.setPendingPrincipal(ZERO);
        loan.setOutstandingPenalty(remaining.penalties());
        loan.setTotalOutstanding(remaining.total());
        loan.setStatus(closed ? LoanStatus.CLOSED : LoanStatus.PARTIALLY_PAID);
        loan.setNextDueDate(null);
        loan.setOverdueInstallments(0);
        loan.setSettlementDate(closed ? date : null);
    }

    private static Settlement update(Settlement old, Status status, Quote quote, String token, List<Receipt> receipts,
                                     List<Adjustment> credits, List<Reversal> reversals, BigDecimal received,
                                     BigDecimal remaining, LocalDateTime closed) {
        return new Settlement(old.reference(), old.loanDocumentId(), old.groupId(), status, quote, token,
                old.initiatedBy(), old.initiatedRole(), old.calculatedAt(), old.confirmedBy(), old.confirmedRole(), old.confirmedAt(),
                receipts, received, remaining, closed, old.initialQuote(), old.revisions(), credits, reversals);
    }

    private static <T> List<T> append(List<T> entries, T entry) {
        var updated = new ArrayList<>(entries);
        updated.add(entry);
        return List.copyOf(updated);
    }

    private static AuditLog audit(UserPrincipal user, Loan loan, String action, String reference, String before, String after) {
        return new AuditLog(loan.getGroupId(), user.getId(), user.getUsername(), action, "LOAN_FORECLOSURE",
                reference, before, after, null);
    }

    private static void requireManager(UserPrincipal user) {
        if (user.getRole() == Role.SECRETARY) {
            throw new ForbiddenException("Only the group president or an administrator can approve credits and reversals.");
        }
    }

    private static boolean validMoney(BigDecimal amount, boolean allowZero) {
        return amount != null && amount.stripTrailingZeros().scale() <= 2
                && (allowZero ? amount.signum() >= 0 : amount.signum() > 0);
    }


    private Transaction entry(Loan loan, Quote quote, TransactionType type, BigDecimal amount, BigDecimal principal,
                              BigDecimal interest, String reference, String method, UserPrincipal user, String foreclosure) {
        String key = loan.getId() + ":" + type + ":" + reference.toLowerCase(Locale.ROOT);
        String id = "TXN-" + UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        Transaction transaction = new Transaction(id, loan.getGroupId(), loan.getMemberId(), loan.getMemberName(),
                loan.getLoanId(), type, amount, principal, interest, quote.valueDate(), reference,
                "Foreclosure " + foreclosure + " (" + quote.method() + ")", method, user.getUsername());
        transaction.setCategory("LOAN_FORECLOSURE");
        transaction.setIdempotencyKey(key);
        return transaction;
    }

    private Preview calculate(LoanPaymentState state, QuoteRequest request, UserPrincipal user) {
        require(request != null && request.method() != null && request.valueDate() != null, "Select a method and value date.");
        var loan = state.loan();
        var settlement = current(loan);
        require(LoanScheduleCalculatorSupport.isServicing(loan), "The loan is unavailable for a new payoff.");
        return loan.isForeclosurePaymentStarted()
                ? continuation(loan, settlement, request)
                : initial(state, request, user, null, loanTransactions(loan), settlement);
    }

    private Preview continuation(Loan loan, Settlement settlement, QuoteRequest request) {
        Quote initial = settlement.initialQuote();
        require(initial.method() == request.method()
                        && Objects.equals(initial.charge().waiverReason(), blankToNull(request.waiverReason())),
                "Use the confirmed method and waiver after a settlement payment.");
        var receipts = settlement.effectiveReceipts();
        Receipt last = receipts.isEmpty() ? null : receipts.getLast();
        LocalDate from = last == null ? initial.valueDate() : last.valueDate();
        require(!request.valueDate().isBefore(from) && !request.valueDate().isAfter(LoanScheduleCalculatorSupport.today()),
                "The payoff date must be on or after the last effective receipt and no later than today.");
        Quote basis = last != null && last.basis() != null ? last.basis() : initial;
        Balance previous = LoanForeclosureCalculator.balance(basis);
        if (last != null && last.paid() != null) {
            previous = previous.minus(last.concession()).minus(last.paid());
        } else if (last != null) {
            // Older settlements posted every receipt against the same approved value date.
            BigDecimal paid = receipts.stream().map(Receipt::amount).reduce(ZERO, BigDecimal::add);
            previous = previous.minus(previous.allocate(paid));
        }
        Quote quote = LoanForeclosureCalculator.reprice(basis, previous, from, request.valueDate(), loan);
        return withCredits(loan, quote, settlement, receipts);
    }

    private Preview withCredits(Loan loan, Quote quote, Settlement settlement, List<Receipt> receipts) {
        List<CreditUse> applied = new ArrayList<>();
        BigDecimal remaining = quote.payable();
        var credits = settlement == null ? List.<Adjustment>of() : settlement.adjustments();
        for (Adjustment credit : credits) {
            if (credit.valueDate().isAfter(quote.valueDate())) continue;
            BigDecimal used = receipts.stream().flatMap(receipt -> receipt.credits().stream())
                    .filter(use -> use.reference().equals(credit.reference()))
                    .map(CreditUse::amount).reduce(ZERO, BigDecimal::add);
            BigDecimal portion = credit.amount().subtract(used).min(remaining);
            if (portion.signum() > 0) {
                applied.add(new CreditUse(credit.reference(), portion));
                remaining = remaining.subtract(portion);
            }
        }
        Quote net = LoanForeclosureCalculator.withPayable(quote, remaining);
        return new Preview(net, token(loan.getId(), net, applied, receipts,
                settlement == null ? List.of() : settlement.reversals()), List.copyOf(applied));
    }

    private String token(Object... parts) {
        try {
            byte[] bytes = mapper.writeValueAsBytes(parts);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (JsonProcessingException | NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Could not fingerprint the foreclosure quote.", ex);
        }
    }

    private static String blankToNull(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }


    private Preview initial(LoanPaymentState state, QuoteRequest request, UserPrincipal user,
                              Charge approvedCharge, List<Transaction> existing, Settlement settlement) {
        Loan loan = state.loan();
        require(LoanScheduleCalculatorSupport.isServicing(loan) && !loan.isForeclosurePaymentStarted(),
                "A new quote requires an active loan without a posted foreclosure receipt.");
        LocalDate date = request.valueDate();
        require(!date.isAfter(LoanScheduleCalculatorSupport.today()) && loan.getDisbursementDate() != null
                        && !date.isBefore(loan.getDisbursementDate())
                        && (loan.getStartDate() == null || !date.isBefore(loan.getStartDate())),
                "The value date must be between the loan start, disbursement, and today.");
        var paymentEntries = existing.stream().filter(t -> switch (t.getType()) {
            case LOAN_REPAYMENT, LOAN_PRINCIPAL_PAYMENT, LOAN_PRINCIPAL_REPAYMENT,
                    LOAN_INTEREST_PAYMENT, LOAN_INTEREST_INCOME, LOAN_PENALTY_INCOME,
                    LOAN_EXTRA_PAYMENT, EXTRA_LOAN_PAYMENT -> true;
            default -> false;
        }).toList();
        var rows = data.getLoanScheduleForSettlement(state, date);
        require(paymentEntries.stream().noneMatch(t -> t.getDate().isAfter(date))
                        && rows.stream().noneMatch(r -> r.getPaidDate() != null && r.getPaidDate().isAfter(date)),
                "The value date precedes a posted loan payment.");
        Charge charge = calculateCharge(loan, request, user, approvedCharge);
        require(CustomizeLoanCalculator.appliesTo(loan) || request.method() != Method.CUSTOMIZE_FIXED_PRINCIPAL,
                "Fixed-principal foreclosure is only available for CUSTOMIZE loans.");
        Quote quote = CustomizeLoanCalculator.appliesTo(loan)
                ? CustomizeLoanCalculator.foreclosure(loan, rows, date, charge)
                : LoanForeclosureCalculator.calculate(loan, rows, paymentEntries, request, charge);
        Preview priced = withCredits(loan, quote, settlement, List.of());
        return new Preview(priced.quote(), token(priced.token(), paymentEntries.stream().map(Transaction::getId).sorted().toList()),
                priced.adjustments());
    }

    private Charge calculateCharge(Loan loan, QuoteRequest request, UserPrincipal user, Charge approved) {
        ChargePolicy policy = loan.getForeclosureChargePolicy();
        if (policy == null) policy = new ChargePolicy(ChargeType.NONE, ZERO, null, null, null);
        BigDecimal base = money(loan.getOutstandingPrincipal());
        BigDecimal calculated = money(switch (policy.type()) {
            case NONE -> ZERO;
            case FIXED -> policy.value();
            case PERCENTAGE -> base.multiply(policy.value().movePointLeft(2));
        });
        String reason = request.waiverReason();
        if (reason == null || reason.isBlank()) return new Charge(policy, base, calculated, calculated, null, null);
        require(validText(reason) && calculated.signum() > 0, "A charge waiver needs an existing charge and a reason.");
        return new Charge(policy, base, calculated, money(ZERO), reason.trim(),
                approved == null ? user.getUsername() : approved.waivedBy());
    }

    private List<Transaction> loanTransactions(Loan loan) {
        return data.getGroupTransactionsForLending(loan.getGroupId()).stream()
                .filter(t -> t.getLoanId() != null && (t.getLoanId().equals(loan.getLoanId()) || t.getLoanId().equals(loan.getId())))
                .filter(t -> t.getType() != null && t.getDate() != null)
                .filter(t -> t.getPaymentStatus() == null || "SUCCESS".equalsIgnoreCase(t.getPaymentStatus()))
                .toList();
    }

    private LoanPaymentState state(String id, UserPrincipal user) {
        if (user == null || !OPERATORS.contains(user.getRole())) {
            throw new ForbiddenException("Only the president, administrator or secretary can manage foreclosure.");
        }
        Loan cached = data.findLoanById(id).orElseThrow(() -> new ResourceNotFoundException("Loan not found: " + id));
        require(cached.getGroupId() != null && !cached.getGroupId().isBlank(), "The loan has no assigned group.");
        security.validateGroupAccess(user, cached.getGroupId());
        LoanPaymentState state = data.beginLoanPayment(cached);
        security.validateGroupAccess(user, state.loan().getGroupId());
        return state;
    }

    private Settlement current(Loan loan) {
        return data.findForeclosure(loan.getForeclosureReference())
                .filter(record -> loan.getId().equals(record.loanDocumentId()) && loan.getGroupId().equals(record.groupId()))
                .orElse(null);
    }

    private static boolean validText(String value) {
        return value != null && !value.isBlank() && value.length() <= 500;
    }

    private static void require(boolean valid, String error) {
        if (!valid) throw new InvalidFinancialOperationException(error);
    }
}
