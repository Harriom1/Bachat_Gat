package com.bachatgat.service;

import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.User;
import com.bachatgat.repository.FirestoreDataService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;

@Service
public class PasswordRecoveryService {
    private final FirestoreDataService dataService;
    private final OtpVerificationService otpService;
    private final PasswordEncoder passwordEncoder;
    private final AuditService auditService;

    public PasswordRecoveryService(FirestoreDataService dataService, OtpVerificationService otpService,
                                   PasswordEncoder passwordEncoder, AuditService auditService) {
        this.dataService = dataService;
        this.otpService = otpService;
        this.passwordEncoder = passwordEncoder;
        this.auditService = auditService;
    }

    public record SignInDetails(String username, String groupId, String memberId) {}

    public SignInDetails reset(String identifier, String groupId, String mobile, String token, String password, String confirmation) {
        if (!password.equals(confirmation) || password.isBlank()
                || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new InvalidFinancialOperationException("Passwords must match and be at most 72 bytes.");
        }

        var proof = otpService.verifyFreshMobile(token, mobile);
        String verifiedMobile = OtpVerificationService.normalizePhone(mobile);
        var matching = dataService.findUsersByIdentifier(identifier).stream()
                .filter(User::isActive)
                .filter(user -> groupId == null || groupId.isBlank() || groupId.equals(user.getGroupId()))
                .filter(user -> hasMobile(user, verifiedMobile))
                .toList();
        if (matching.size() != 1) throw recoveryFailed();

        User account = matching.getFirst();
        if (account.getGroupId() != null && !account.getGroupId().isBlank()
                && dataService.findGroupById(account.getGroupId())
                    .filter(group -> "ACTIVE".equalsIgnoreCase(group.getStatus())).isEmpty()) {
            throw recoveryFailed();
        }
        if (!dataService.resetPasswordWithMobileProof(account, passwordEncoder.encode(password),
                proof.id(), proof.expiresAt())) throw recoveryFailed();

        auditService.log(account.getGroupId(), account.getId(), account.getUsername(),
                "PASSWORD_RESET_MOBILE", "USER", account.getId(), null, "Password reset after mobile verification", null);
        String selection = account.isPersonalMemberLogin() || account.getMemberId() == null
                ? account.getId() : account.getMemberId();
        return new SignInDetails(account.getUsername(), account.getGroupId(), selection);
    }

    private boolean hasMobile(User user, String verifiedMobile) {
        try {
            return verifiedMobile.equals(OtpVerificationService.normalizePhone(user.getMobileNumber()));
        } catch (InvalidFinancialOperationException ex) {
            return false;
        }
    }

    private InvalidFinancialOperationException recoveryFailed() {
        return new InvalidFinancialOperationException(
                "Unable to reset the password. Check your login ID and registered mobile, or request a new code.");
    }
}
