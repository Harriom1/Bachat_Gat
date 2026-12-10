package com.bachatgat.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.DecimalMin;
import java.math.BigDecimal;
import java.time.LocalDate;

public class LoanExtraPaymentRequest {
    public static final String MINIMUM_AMOUNT = "100";
    public static final String MINIMUM_MESSAGE = "Extra principal payment must be at least ₹" + MINIMUM_AMOUNT + ".";

    @NotNull(message = "Extra payment amount is required")
    @DecimalMin(value = MINIMUM_AMOUNT, message = MINIMUM_MESSAGE)
    private BigDecimal amount;

    private LocalDate paymentDate = LocalDate.now();
    private String paymentMethod = "CASH";
    private String referenceNumber;
    private String notes;

    public LoanExtraPaymentRequest() {}

    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public LocalDate getPaymentDate() { return paymentDate; }
    public void setPaymentDate(LocalDate paymentDate) { this.paymentDate = paymentDate; }
    public String getPaymentMethod() { return paymentMethod; }
    public void setPaymentMethod(String paymentMethod) { this.paymentMethod = paymentMethod; }
    public String getReferenceNumber() { return referenceNumber; }
    public void setReferenceNumber(String referenceNumber) { this.referenceNumber = referenceNumber; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
