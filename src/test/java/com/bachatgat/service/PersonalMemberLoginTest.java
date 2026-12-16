package com.bachatgat.service;

import com.bachatgat.dto.LoginRequest;
import com.bachatgat.exception.InvalidFinancialOperationException;
import com.bachatgat.exception.UnauthorizedException;
import com.bachatgat.model.Group;
import com.bachatgat.model.Member;
import com.bachatgat.model.MemberStatus;
import com.bachatgat.model.Role;
import com.bachatgat.model.User;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.FirestoreGroupRepository;
import com.bachatgat.repository.FirestoreMasterDataRepository;
import com.bachatgat.repository.FirestoreMemberRepository;
import com.bachatgat.repository.FirestoreUserRepository;
import com.bachatgat.security.JwtTokenProvider;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class PersonalMemberLoginTest {
    private final BCryptPasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final FirestoreDataService data = new FirestoreDataService(null, encoder, new ObjectMapper(), false);
    private final AuditService audit = new AuditService(data);
    private final FirestoreGroupRepository groups = new FirestoreGroupRepository(data);
    private final MemberService members = new MemberService(data, new FirestoreMemberRepository(data),
            groups, new FirestoreMasterDataRepository(data), null, audit, encoder,
            new CollectionService(data, null, null, null, null, null));
    private final AuthService auth = new AuthService(data, new FirestoreUserRepository(data), groups, encoder,
            new JwtTokenProvider("local-test-signing-secret-for-personal-member-login", 900000, "test"), audit, "", "");

    @Test
    void personalLoginUsesTheSameSavingsAndKeepsSecretaryCredentialsSeparate() {
        Group group = data.saveGroup(new Group());
        Member member = new Member();
        member.setMemberId("DEMO-M001");
        member.setGroupId(group.getId());
        member.setFullName("Demo Office Bearer");
        member.setStatus(MemberStatus.ACTIVE);
        member.setHasLoginAccount(true);
        member.setLoginUsername("office-example");
        member.setCurrentShareBalance(new BigDecimal("7500"));
        data.saveMember(member);
        User secretary = data.saveUser(new User("office-example", encoder.encode("office-password"), null,
                member.getFullName(), Role.SECRETARY, group.getId(), member.getMemberId()));

        var invalidUsername = assertThrows(InvalidFinancialOperationException.class, () ->
                members.createPersonalMemberLogin(member.getId(), "Demo Office Bearer", "personal-password", "president"));
        assertTrue(invalidUsername.getMessage().contains("no spaces"));
        members.createPersonalMemberLogin(member.getId(), "demo.office.bearer.member", "personal-password", "president");
        var choices = auth.getPublicGroupMembers(group.getId());
        var personal = choices.stream().filter(choice -> choice.isPersonalMemberLogin()).findFirst().orElseThrow();
        assertTrue(choices.stream().anyMatch(choice -> "SECRETARY".equals(choice.getRole())));
        assertEquals("MEMBER", personal.getRole());

        var loggedIn = auth.login(login("demo.office.bearer.member", "personal-password", group.getId(), personal.getId()));
        assertEquals(Role.MEMBER, loggedIn.getRole());
        assertEquals(Role.MEMBER, auth.login(login("demo.office.bearer.member", "personal-password", group.getId(), null)).getRole());
        assertTrue(loggedIn.isFirstLogin());
        assertEquals(new BigDecimal("7500"),
                data.findMemberByMemberId(loggedIn.getMemberId()).orElseThrow().getCurrentShareBalance());
        assertThrows(UnauthorizedException.class,
                () -> auth.login(login("demo.office.bearer.member", "personal-password", group.getId(), member.getMemberId())));
        assertThrows(InvalidFinancialOperationException.class,
                () -> members.createPersonalMemberLogin(member.getId(), "second-personal", "another-password", "president"));

        members.resetMemberPassword(member.getId(), "new-personal-password", "president");
        assertTrue(encoder.matches("office-password", secretary.getPassword()));
        assertEquals(Role.SECRETARY,
                auth.login(login("office-example", "office-password", group.getId(), member.getMemberId())).getRole());
        assertEquals(Role.MEMBER,
                auth.login(login("demo.office.bearer.member", "new-personal-password", group.getId(), personal.getId())).getRole());
        assertEquals("office-example", member.getLoginUsername());
        assertEquals(secretary.getId(), data.findUserByMemberId(member.getMemberId()).orElseThrow().getId());
    }

    @Test
    void signsInWithinSelectedGroupByUsernameLoginIdOrMobile() {
        Group first = data.saveGroup(new Group());
        Group second = data.saveGroup(new Group());
        User a = new User("office-a", encoder.encode("password-a"), null,
                "Office A", Role.PRESIDENT, first.getId(), null);
        a.setMobileNumber("9999999999");
        data.saveUser(a);
        User b = new User("office-b", encoder.encode("password-b"), null,
                "Office B", Role.PRESIDENT, second.getId(), null);
        b.setMobileNumber("9999999999");
        data.saveUser(b);

        assertEquals(first.getId(), auth.login(login("office-a", "password-a", first.getId(), null)).getGroupId());
        assertEquals(first.getId(), auth.login(login(a.getId(), "password-a", first.getId(), null)).getGroupId());
        assertEquals(second.getId(), auth.login(login("9999999999", "password-b", second.getId(), null)).getGroupId());
        assertThrows(UnauthorizedException.class, () -> auth.login(login("9999999999", "password-a", second.getId(), null)));
        assertThrows(UnauthorizedException.class, () -> auth.login(login("office-a", "password-a", null, null)));
    }

    private LoginRequest login(String username, String password, String groupId, String selection) {
        LoginRequest request = new LoginRequest(groupId, selection, password);
        request.setUsername(username);
        return request;
    }
}
