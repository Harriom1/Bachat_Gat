package com.bachatgat.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import java.time.LocalDate;

public class LoanApprovalRequest {
    private Integer emiDueDay;
    private LocalDate startDate;
    private LocalDate firstEmiDueDate;
    private LocalDate disbursementDate;

    public LocalDate getDisbursementDate() { return disbursementDate; }
    public void setDisbursementDate(LocalDate value) { disbursementDate = value; }
    private BigDecimal emiLatePenalty;
    private BigDecimal expectedOutstandingPrincipal;
    private LoanRepaymentPreview.CustomizeTerms expectedCustomize;

    public LoanRepaymentPreview.CustomizeTerms getExpectedCustomize() { return expectedCustomize; }
    public void setExpectedCustomize(LoanRepaymentPreview.CustomizeTerms value) { expectedCustomize = value; }
    @NotNull(message = "Approved amount is required")
    @Positive(message = "Approved amount must be greater than zero")
    private BigDecimal approvedAmount;

    // Accepted for legacy clients. Approval always applies the group policy.
    private BigDecimal interestRate;

    @Min(value = 1, message = "Duration must be at least 1 month")
    @Max(value = LoanRepaymentPreview.MAX_DURATION_MONTHS)
    private Integer durationMonths = 12;

    private String interestType = "REDUCING"; // FLAT or REDUCING
    private Boolean isMonthlyRate;         // true for e.g. 2% per month, false/null for annual
    private Boolean disburseImmediately = true; // if false, stays in APPROVED status until separate disbursement
    private String chequeNumber;
    private String adminNotes;

    public LoanApprovalRequest() {}

    public Boolean getIsMonthlyRate() { return isMonthlyRate; }
    public void setIsMonthlyRate(Boolean isMonthlyRate) { this.isMonthlyRate = isMonthlyRate; }
    public Boolean getDisburseImmediately() { return disburseImmediately != null ? disburseImmediately : true; }
    public void setDisburseImmediately(Boolean disburseImmediately) { this.disburseImmediately = disburseImmediately; }
    public String getChequeNumber() { return chequeNumber; }
    public void setChequeNumber(String chequeNumber) { this.chequeNumber = chequeNumber; }

    public BigDecimal getApprovedAmount() { return approvedAmount; }
    public void setApprovedAmount(BigDecimal approvedAmount) { this.approvedAmount = approvedAmount; }
    public BigDecimal getInterestRate() { return interestRate; }
    public void setInterestRate(BigDecimal interestRate) { this.interestRate = interestRate; }
    public Integer getDurationMonths() { return durationMonths; }
    public void setDurationMonths(Integer durationMonths) { this.durationMonths = durationMonths; }
    public String getInterestType() { return interestType; }
    public void setInterestType(String interestType) { this.interestType = interestType; }
    public String getAdminNotes() { return adminNotes; }
    public void setAdminNotes(String adminNotes) { this.adminNotes = adminNotes; }

    public LocalDate getStartDate() { return startDate; }
    public void setStartDate(LocalDate value) { this.startDate = value; }
    public LocalDate getFirstEmiDueDate() { return firstEmiDueDate; }
    public void setFirstEmiDueDate(LocalDate value) { this.firstEmiDueDate = value; }
    public BigDecimal getEmiLatePenalty() { return emiLatePenalty; }
    public void setEmiLatePenalty(BigDecimal value) { this.emiLatePenalty = value; }
    public BigDecimal getExpectedOutstandingPrincipal() { return expectedOutstandingPrincipal; }
    public void setExpectedOutstandingPrincipal(BigDecimal value) { this.expectedOutstandingPrincipal = value; }

    public Integer getEmiDueDay() { return emiDueDay; }
    public void setEmiDueDay(Integer value) { this.emiDueDay = value; }
}
