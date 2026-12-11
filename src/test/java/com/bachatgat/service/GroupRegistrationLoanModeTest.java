package com.bachatgat.service;

import com.bachatgat.dto.GroupDTO;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.model.Group;
import com.bachatgat.model.LoanCalculationMode;
import com.bachatgat.repository.FirestoreDataService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class GroupRegistrationLoanModeTest {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final FirestoreDataService data = new FirestoreDataService(null, encoder, new ObjectMapper(), false);
    private final GroupService service = new GroupService(data, new AuditService(data), encoder);

    @Test
    void standardRemainsTheDefaultAndCustomizePersistsTheSelectedRate() {
        Group standard = service.createGroup(request("standard-president"), "superadmin");
        assertEquals(LoanCalculationMode.STANDARD, standard.getLoanCalculationMode());

        GroupDTO custom = request("custom-president");
        custom.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
        custom.setCustomizeMonthlyInterestPercent(new BigDecimal("1.25"));
        Group created = service.createGroup(custom, "superadmin");
        Group saved = data.findGroupById(created.getId()).orElseThrow();
        assertEquals(LoanCalculationMode.CUSTOMIZE, saved.getLoanCalculationMode());
        assertEquals(0, new BigDecimal("1.25").compareTo(saved.getCustomizeMonthlyInterestPercent()));
    }

    @Test
    void rejectsAnInvalidCustomizeRate() {
        GroupDTO request = request("invalid-president");
        request.setLoanCalculationMode(LoanCalculationMode.CUSTOMIZE);
        request.setCustomizeMonthlyInterestPercent(BigDecimal.ZERO);
        assertThrows(InvalidFinancialOperationException.class, () -> service.createGroup(request, "superadmin"));
    }

    private GroupDTO request(String username) {
        GroupDTO dto = new GroupDTO();
        dto.setGroupName(username + " group");
        dto.setPresident("Test President");
        dto.setPresidentPassword("example-password");
        dto.setPresidentUsername(username);
        return dto;
    }
}

