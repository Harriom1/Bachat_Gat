package com.bachatgat.service;

import com.bachatgat.model.LoanSlabConfiguration;
import com.bachatgat.model.LoanSlabConfiguration.Slab;

import java.math.BigDecimal;
import java.util.List;

public final class DefaultLoanSlabs {
    private DefaultLoanSlabs() {}

    public static final LoanSlabConfiguration GLOBAL = new LoanSlabConfiguration("global", 1, null, "system",
            List.of(slab(0, 50000, 1000), slab(50001, 100000, 2000), slab(100001, 150000, 3000),
                    slab(150001, 200000, 4000), slab(200001, 250000, 5000), slab(250001, 300000, 6000),
                    slab(300001, 350000, 7500), slab(350001, 400000, 8000)));
    // Administrators can add further slabs through settings. There is no catch-all slab.

    private static Slab slab(long min, long max, long principal) {
        return new Slab(BigDecimal.valueOf(min), BigDecimal.valueOf(max), BigDecimal.valueOf(principal));
    }
}
