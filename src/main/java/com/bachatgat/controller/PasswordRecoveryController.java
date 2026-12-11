package com.bachatgat.controller;

import com.bachatgat.dto.ApiResponse;
import com.bachatgat.service.PasswordRecoveryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/auth")
public class PasswordRecoveryController {
    private final PasswordRecoveryService recoveryService;

    public PasswordRecoveryController(PasswordRecoveryService recoveryService) {
        this.recoveryService = recoveryService;
    }

    @PostMapping("/forgot-password/reset")
    public ApiResponse<PasswordRecoveryService.SignInDetails> reset(@Valid @RequestBody MobileResetRequest request) {
        var account = recoveryService.reset(request.identifier(), request.groupId(), request.mobileNumber(),
                request.mobileVerificationToken(), request.newPassword(), request.confirmPassword());
        return ApiResponse.ok("Password updated. Sign in with your new password.", account);
    }

    public record MobileResetRequest(
            @NotBlank @Size(max = 150) String identifier,
            @Size(max = 150) String groupId,
            @NotBlank @Pattern(regexp = "^[6-9][0-9]{9}$") String mobileNumber,
            @NotBlank @Size(max = 8192) String mobileVerificationToken,
            @NotBlank @Size(min = 8, max = 72) String newPassword,
            @NotBlank @Size(min = 8, max = 72) String confirmPassword) {}
}
