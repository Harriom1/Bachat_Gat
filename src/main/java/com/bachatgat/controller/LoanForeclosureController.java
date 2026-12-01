package com.bachatgat.controller;

import com.bachatgat.dto.ApiResponse;
import com.bachatgat.model.LoanForeclosure.*;
import com.bachatgat.security.UserPrincipal;
import com.bachatgat.service.LoanForeclosureService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
public class LoanForeclosureController {
    private static final String ADMIN = "/api/admin/loans/{id}/foreclosure";
    private final LoanForeclosureService foreclosure;

    public LoanForeclosureController(LoanForeclosureService foreclosure) {
        this.foreclosure = foreclosure;
    }

    public record CurrentSettlement(Settlement settlement) {}

    @GetMapping(ADMIN)
    public ApiResponse<CurrentSettlement> current(@PathVariable String id, @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(new CurrentSettlement(foreclosure.current(id, user)));
    }

    @PostMapping(ADMIN + "/preview")
    public ApiResponse<Preview> preview(@PathVariable String id, @RequestBody QuoteRequest request,
                                        @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.preview(id, request, user));
    }

    @PutMapping(ADMIN + "/charge")
    public ApiResponse<ChargePolicy> configure(@PathVariable String id, @RequestBody ChargePolicy policy,
                                                @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.configure(id, policy, user));
    }

    @PostMapping(ADMIN + "/confirm")
    public ApiResponse<Settlement> confirm(@PathVariable String id, @RequestBody Confirmation confirmation,
                                            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.confirm(id, confirmation, user));
    }

    @PostMapping(ADMIN + "/payment")
    public ApiResponse<Settlement> payment(@PathVariable String id, @RequestBody Payment payment,
                                            @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.recordPayment(id, payment, user));
    }

    @PostMapping(ADMIN + "/adjustment")
    public ApiResponse<Settlement> adjustment(@PathVariable String id, @RequestBody AdjustmentRequest request,
                                               @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.addAdjustment(id, request, user));
    }

    @PostMapping(ADMIN + "/reversal")
    public ApiResponse<Settlement> reversal(@PathVariable String id, @RequestBody ReversalRequest request,
                                             @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.reverse(id, request, user));
    }

    @GetMapping("/api/me/loans/{id}/foreclosure")
    public ApiResponse<Settlement> memberReceipt(@PathVariable String id, @AuthenticationPrincipal UserPrincipal user) {
        return ApiResponse.ok(foreclosure.receiptForMember(id, user));
    }
}
