package com.bachatgat.model;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record LoanSlabConfiguration(String scope, long configurationVersion, LocalDateTime updatedAt,
                                    String updatedBy, List<Slab> slabs) {
    public LoanSlabConfiguration {
        slabs = slabs == null ? List.of() : List.copyOf(slabs);
    }

    public record Slab(BigDecimal minimum, BigDecimal maximum, BigDecimal monthlyPrincipal) {}

    public record Snapshot(BigDecimal monthlyInterestPercent, BigDecimal originalLoanAmount, Slab applicableSlab,
                           LoanSlabConfiguration configuration, LocalDateTime calculatedAt) {}
}
