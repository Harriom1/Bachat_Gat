package com.bachatgat.service;

import com.bachatgat.dto.GroupDTO;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.Group;
import com.bachatgat.model.LoanCalculationMode;
import com.bachatgat.model.Role;
import com.bachatgat.model.User;
import com.bachatgat.repository.FirestoreDataService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.firebase.auth.FirebaseAuth;
import com.google.firebase.auth.FirebaseToken;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MobileVerificationFlowsTest {
    private static final String MOBILE = "9876543210";
    private static final String OTHER_MOBILE = "9876543211";
    private static final String TOKEN = "firebase-token";
    private static final String PASSWORD = "new-password-2026";

    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final FirestoreDataService data = new FirestoreDataService(null, encoder, new ObjectMapper(), false);
    private final FirebaseAuth firebase = mock(FirebaseAuth.class);
    private final AuditService audit = new AuditService(data);
    private final OtpVerificationService otp = new OtpVerificationService(data, null, provider(), "", "");
    private final PasswordRecoveryService recovery = new PasswordRecoveryService(data, otp, encoder, audit);

    @Test
    void resetsAnExistingAccountAndRejectsReuseAcrossOperations() throws Exception {
        User member = createUser(MOBILE);
        firebaseProof(MOBILE, "phone", Instant.now());
        recovery.reset("MEM-LOGIN-ID", null, MOBILE, TOKEN, PASSWORD, PASSWORD);

        assertTrue(encoder.matches(PASSWORD, member.getPassword()));
        assertFalse(member.isFirstLogin());
        assertThrows(InvalidFinancialOperationException.class,
                () -> recovery.reset("member-user", null, MOBILE, TOKEN, PASSWORD, PASSWORD));
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(TOKEN, MOBILE));
    }

    @Test
    void rejectsRecoveryWithOtpForADifferentRegisteredNumber() throws Exception {
        User member = createUser(OTHER_MOBILE);
        firebaseProof(MOBILE, "phone", Instant.now());
        assertThrows(InvalidFinancialOperationException.class,
                () -> recovery.reset("member-user", null, MOBILE, TOKEN, PASSWORD, PASSWORD));
        assertTrue(encoder.matches("previous-password", member.getPassword()));
    }

    @Test
    void memberCreationRequiresFreshPhoneOtpForTheSubmittedNumber() throws Exception {
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(null, MOBILE));

        firebaseProof(MOBILE, "password", Instant.now());
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(TOKEN, MOBILE));

        firebaseProof(MOBILE, "phone", Instant.now().minusSeconds(301));
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(TOKEN, MOBILE));

        firebaseProof(MOBILE, "phone", Instant.now());
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(TOKEN, OTHER_MOBILE));
        otp.consumeMemberMobileProof(TOKEN, MOBILE);
        assertThrows(InvalidFinancialOperationException.class, () -> otp.consumeMemberMobileProof(TOKEN, MOBILE));
    }

    @Test
    void groupRegistrationPersistsCustomizeModeAndInterestRate() {
        GroupDTO request = new GroupDTO();
        request.setGroupName("Test group");
        request.setPresident("Group President");
        request.setPresidentPassword(PASSWORD);
        request.setPresidentUsername("test-president");
        request.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
        request.setCustomizeMonthlyInterestPercent(BigDecimal.ONE);
        Group created = new GroupService(data, audit, encoder).createGroup(request, "superadmin");
        Group saved = data.findGroupById(created.getId()).orElseThrow();
        assertEquals(LoanCalculationMode.CUSTOMIZE, saved.getLoanCalculationMode());
        assertEquals(0, BigDecimal.ONE.compareTo(saved.getCustomizeMonthlyInterestPercent()));
    }

    @Test
    void firestoreCommitsPasswordAndProofTogether() throws Exception {
        String host = System.getenv("FIRESTORE_EMULATOR_HOST");
        org.junit.jupiter.api.Assumptions.assumeTrue(host != null && host.startsWith("127.0.0.1:"));
        try (var firestore = com.google.cloud.firestore.FirestoreOptions.newBuilder()
                .setProjectId("demo-mobile-verification").setEmulatorHost(host).build().getService()) {
            var repository = new FirestoreDataService(firestore, encoder,
                    new ObjectMapper().findAndRegisterModules(), false);
            var user = new User("emulator-" + java.util.UUID.randomUUID(), encoder.encode("old-password"),
                    null, "Member", Role.MEMBER, null, null);
            user.setMobileNumber(MOBILE);
            repository.saveUser(user);
            String proof = "test-mobile-" + java.util.UUID.randomUUID();
            Instant expiresAt = Instant.now().plusSeconds(60);
            assertTrue(repository.resetPasswordWithMobileProof(user, encoder.encode(PASSWORD), proof, expiresAt));
            assertFalse(repository.resetPasswordWithMobileProof(user, encoder.encode("different-password"), proof, expiresAt));
            var stored = firestore.collection("users").document(user.getId()).get().get();
            assertTrue(encoder.matches(PASSWORD, stored.getString("password")));
            assertTrue(firestore.collection("otpChallenges").document(proof).get().get().exists());
        }
    }

    private User createUser(String mobile) {
        Group group = data.saveGroup(new Group());
        User user = new User("member-user", encoder.encode("previous-password"), null,
                "Member", Role.MEMBER, group.getId(), "MEM-LOGIN-ID");
        user.setMobileNumber(mobile);
        user.setFirstLogin(true);
        return data.saveUser(user);
    }

    private void firebaseProof(String mobile, String provider, Instant authenticatedAt) throws Exception {
        FirebaseToken claims = mock(FirebaseToken.class);
        when(claims.getUid()).thenReturn("firebase-user");
        when(claims.getClaims()).thenReturn(Map.of("firebase", Map.of("sign_in_provider", provider),
                "phone_number", "+91" + mobile, "auth_time", authenticatedAt.getEpochSecond()));
        when(firebase.verifyIdToken(TOKEN)).thenReturn(claims);
    }

    @SuppressWarnings("unchecked")
    private ObjectProvider<FirebaseAuth> provider() {
        ObjectProvider<FirebaseAuth> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(firebase);
        return provider;
    }
}
