package com.bachatgat.dto;

import com.bachatgat.model.LoanSlabConfiguration;
import com.fasterxml.jackson.annotation.JsonInclude;

import java.math.BigDecimal;

public record LoanRepaymentPreview(BigDecimal monthlyEmi, BigDecimal finalInstallment,
                                   BigDecimal totalInterest, BigDecimal totalRepayment,
                                   @JsonInclude(JsonInclude.Include.NON_NULL) CustomizeTerms customize) {
    public LoanRepaymentPreview(BigDecimal monthlyEmi, BigDecimal finalInstallment,
                               BigDecimal totalInterest, BigDecimal totalRepayment) {
        this(monthlyEmi, finalInstallment, totalInterest, totalRepayment, null);
    }

    public record CustomizeTerms(BigDecimal monthlyInterestPercent, LoanSlabConfiguration.Slab applicableSlab,
                                 String scope, long configurationVersion) {}

    public static final int MAX_DURATION_MONTHS = 360;
}
