package com.bachatgat.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class LoanForeclosure {
    private LoanForeclosure() {}

    public enum Method { STANDARD_ACTUAL_365, CUSTOM_MONTH_WISE, CUSTOMIZE_FIXED_PRINCIPAL }
    public enum ChargeType { NONE, FIXED, PERCENTAGE }
    public enum Status { CONFIRMED, PARTIALLY_PAID, CLOSED }

    public record ChargePolicy(ChargeType type, BigDecimal value, String agreementReference,
                               String permissionBasis, String configuredBy) {}
    public record Charge(ChargePolicy policy, BigDecimal base, BigDecimal calculated,
                         BigDecimal payable, String waiverReason, String waivedBy) {}
    public record Due(int installment, LocalDate dueDate, BigDecimal emi, BigDecimal interest,
                      BigDecimal principal, BigDecimal openingPrincipal, BigDecimal paid,
                      BigDecimal unpaidInterest, BigDecimal unpaidPrincipal, BigDecimal remaining,
                      long overdueDays, BigDecimal penalty,
                      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) BigDecimal actualPrincipalPaid,
                      @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) BigDecimal fixedMonthlyPrincipal) {
        public Due(int installment, LocalDate dueDate, BigDecimal emi, BigDecimal interest, BigDecimal principal,
                   BigDecimal openingPrincipal, BigDecimal paid, BigDecimal unpaidInterest, BigDecimal unpaidPrincipal,
                   BigDecimal remaining, long overdueDays, BigDecimal penalty) {
            this(installment, dueDate, emi, interest, principal, openingPrincipal, paid, unpaidInterest, unpaidPrincipal,
                    remaining, overdueDays, penalty, null, null);
        }
    }
    public record Accrual(LocalDate from, LocalDate through, long days, BigDecimal principal) {}
    public record Quote(Method method, LocalDate valueDate, String loanId, String memberName, String groupName,
                        BigDecimal originalPrincipal, LocalDate disbursementDate, LocalDate startDate,
                        int tenure, BigDecimal emi, BigDecimal monthlyRate, BigDecimal annualRate, String rateBasis,
                        int scheduled, long paid, LocalDate lastPaymentDate, BigDecimal principalPaid,
                        BigDecimal interestPaid, BigDecimal extraPrincipal, BigDecimal appliedAdvance,
                        LocalDate interestThrough, long elapsedDays, List<Accrual> accrualPeriods,
                        int cutoffDay, boolean monthApplied, List<Due> dues, BigDecimal principal,
                        BigDecimal unpaidInterest, BigDecimal additionalInterest, BigDecimal penalties,
                        Charge charge, BigDecimal otherFees, BigDecimal credits, BigDecimal payable,
                        BigDecimal adjustmentCredits, BigDecimal interestSinceReceipt, long additionalMonths) {}
    public record Balance(BigDecimal principal, BigDecimal contractual, BigDecimal additional,
                          BigDecimal penalties, BigDecimal charge) {
        public BigDecimal total() { return principal.add(contractual).add(additional).add(penalties).add(charge); }
        public BigDecimal interest() { return contractual.add(additional); }

        public Balance allocate(BigDecimal amount) {
            BigDecimal penaltyPart = amount.min(penalties);
            BigDecimal chargePart = amount.subtract(penaltyPart).min(charge);
            BigDecimal afterFees = amount.subtract(penaltyPart).subtract(chargePart);
            BigDecimal contractualPart = afterFees.min(contractual);
            BigDecimal additionalPart = afterFees.subtract(contractualPart).min(additional);
            return new Balance(afterFees.subtract(contractualPart).subtract(additionalPart),
                    contractualPart, additionalPart, penaltyPart, chargePart);
        }

        public Balance minus(Balance other) {
            return new Balance(principal.subtract(other.principal), contractual.subtract(other.contractual),
                    additional.subtract(other.additional), penalties.subtract(other.penalties), charge.subtract(other.charge));
        }
    }

    public record Adjustment(String reference, BigDecimal amount, LocalDate valueDate, String reason,
                             String approvedBy, Role role, LocalDateTime approvedAt) {}
    public record CreditUse(String reference, BigDecimal amount) {}
    public record AdjustmentRequest(String reference, BigDecimal amount, LocalDate valueDate, String reason) {}
    public record ReversalRequest(String receiptReference, String reference, String reason) {}
    public record Reversal(String receiptReference, String reference, String reason, String approvedBy,
                           Role role, LocalDateTime approvedAt, BigDecimal amount, List<String> transactionIds) {}
    public record Revision(Quote quote, String token, String confirmedBy, Role role, LocalDateTime confirmedAt) {}
    public record Preview(Quote quote, String token, List<CreditUse> adjustments) {}
    public record Receipt(String reference, String paymentMethod, String recordedBy, Role role,
                          LocalDateTime postedAt, LocalDate valueDate, BigDecimal amount,
                          BigDecimal principal, BigDecimal interest, BigDecimal penalties,
                          BigDecimal charge, List<String> transactionIds, Quote basis, Balance paid, Balance concession, List<CreditUse> credits) { public Receipt { credits = credits == null ? List.of() : List.copyOf(credits); } }
    public record Settlement(String reference, String loanDocumentId, String groupId, Status status, Quote quote,
                             String quoteToken, String initiatedBy, Role initiatedRole,
                             LocalDateTime calculatedAt, String confirmedBy, Role confirmedRole,
                             LocalDateTime confirmedAt, List<Receipt> receipts, BigDecimal amountReceived,
                             BigDecimal remaining, LocalDateTime closedAt, Quote initialQuote,
                             List<Revision> revisions, List<Adjustment> adjustments, List<Reversal> reversals) {
        public Settlement {
            initialQuote = initialQuote == null ? quote : initialQuote;
            revisions = revisions == null ? List.of() : List.copyOf(revisions);
            adjustments = adjustments == null ? List.of() : List.copyOf(adjustments);
            reversals = reversals == null ? List.of() : List.copyOf(reversals);
        }

        public List<Receipt> effectiveReceipts() {
            return receipts.stream().filter(r -> reversals.stream().noneMatch(v -> v.receiptReference().equals(r.reference()))).toList();
        }
    }
    public record QuoteRequest(Method method, LocalDate valueDate, String waiverReason) {}
    public record Confirmation(QuoteRequest request, String token) {}
    public record Payment(String foreclosureReference, String reference, String paymentMethod, LocalDate valueDate, BigDecimal amount) {}
}
