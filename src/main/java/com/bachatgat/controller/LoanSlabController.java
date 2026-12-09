package com.bachatgat.controller;

import com.bachatgat.exception.ForbiddenException;
import com.bachatgat.model.LoanSlabConfiguration;
import com.bachatgat.model.Role;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.security.GroupSecurityService;
import com.bachatgat.security.UserPrincipal;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/admin/loan-slabs")
public class LoanSlabController {
    private final FirestoreDataService data;
    private final GroupSecurityService security;

    public LoanSlabController(FirestoreDataService data, GroupSecurityService security) {
        this.data = data;
        this.security = security;
    }

    @GetMapping
    public ConfigView read(@RequestParam(required = false) String groupId, @AuthenticationPrincipal UserPrincipal user) {
        authorize(user, groupId);
        return new ConfigView(data.applicableLoanSlabs(groupId), data.loanSlabHistory(groupId));
    }

    @PutMapping
    public LoanSlabConfiguration save(@RequestParam(required = false) String groupId,
            @RequestBody Update request, @AuthenticationPrincipal UserPrincipal user) {
        authorize(user, groupId);
        return data.saveLoanSlabs(groupId, request.slabs(), request.expectedVersion(), user.getUsername());
    }

    private void authorize(UserPrincipal user, String groupId) {
        if (groupId == null) {
            if (user == null || user.getRole() != Role.SUPER_ADMIN) {
                throw new ForbiddenException("Only Super Admin can manage global loan slabs.");
            }
            return;
        }
        if (groupId.isBlank()) throw new IllegalArgumentException("Select a group.");
        security.validateGroupAccess(user, groupId);
        if (user.getRole() != Role.SUPER_ADMIN && user.getRole() != Role.ADMIN && user.getRole() != Role.PRESIDENT) {
            throw new ForbiddenException("Only a group administrator or president can manage loan slabs.");
        }
        data.getGroupForLending(groupId);
    }

    public record ConfigView(LoanSlabConfiguration applicable, List<LoanSlabConfiguration> versions) {}
    public record Update(long expectedVersion, List<LoanSlabConfiguration.Slab> slabs) {}
}
