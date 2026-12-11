package com.bachatgat.service;

import com.bachatgat.dto.MemberDTO;
import com.bachatgat.exception.DuplicateRecordException;
import com.bachatgat.exception.ResourceNotFoundException;
import com.bachatgat.model.*;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.repository.GroupRepository;
import com.bachatgat.repository.MasterDataRepository;
import com.bachatgat.repository.MemberRepository;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;

@Service
public class MemberService {

    private final FirestoreDataService dataService;
    private final MemberRepository memberRepository;
    private final GroupRepository groupRepository;
    private final MasterDataRepository masterDataRepository;
    private final TransactionService transactionService;
    private final AuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final CollectionService collectionService;

    public MemberService(FirestoreDataService dataService, MemberRepository memberRepository, GroupRepository groupRepository,
                         MasterDataRepository masterDataRepository, TransactionService transactionService,
                         AuditService auditService, PasswordEncoder passwordEncoder, CollectionService collectionService) {
        this.dataService = dataService;
        this.memberRepository = memberRepository;
        this.groupRepository = groupRepository;
        this.masterDataRepository = masterDataRepository;
        this.transactionService = transactionService;
        this.auditService = auditService;
        this.passwordEncoder = passwordEncoder;
        this.collectionService = collectionService;
    }

    public List<Member> getAllMembers() {
        List<Member> members = memberRepository.findAll();
        members.forEach(this::alignMonthlyBachatWithGroupRule);
        return members;
    }

    public List<Member> getMembers(String groupId) {
        List<Member> members = memberRepository.findByGroupId(groupId);
        members.forEach(this::alignMonthlyBachatWithGroupRule);
        return members;
    }

    public List<Member> getMembersByGroupId(String groupId) {
        return getMembers(groupId);
    }

    public Member getMemberById(String id) {
        Member member = memberRepository.findById(id)
                .or(() -> memberRepository.findByMemberId(id))
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + id));
        return alignMonthlyBachatWithGroupRule(member);
    }

    private Member getMemberIncludingArchived(String id) {
        return dataService.findMemberByIdIncludingArchived(id)
                .or(() -> dataService.findMemberByMemberIdIncludingArchived(id))
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + id));
    }

    public Member getMemberLoanCapacity(Member member) {
        return dataService.getMemberForLending(member.getMemberId(), member.getGroupId());
    }

    public Member updateLoanCapacity(Member member, BigDecimal capacity, String actor) {
        if (capacity != null && (capacity.signum() < 0 || capacity.scale() > 2
                || capacity.compareTo(new BigDecimal("999999999999.99")) > 0)) {
            throw new IllegalArgumentException("Loan capacity must be non-negative with at most two decimals.");
        }
        Member latest = getMemberLoanCapacity(member);
        AuditLog audit = new AuditLog(latest.getGroupId(), actor, actor, "MEMBER_LOAN_CAPACITY_UPDATED",
                "MEMBER", latest.getMemberId(), String.valueOf(latest.getLoanCapacity()), String.valueOf(capacity), "127.0.0.1");
        dataService.updateMemberLoanCapacity(latest, capacity, audit);
        return latest;
    }

    public Member archiveMember(String id, String actor) {
        Member current = getMemberById(id);
        if (!dataService.findGroupById(current.getGroupId()).isPresent()) {
            throw new ResourceNotFoundException("Member must belong to an active group.");
        }
        Member archived = dataService.archiveMember(id, actor);
        auditService.log(archived.getGroupId(), actor, actor, "MEMBER_ARCHIVED", "MEMBER",
                archived.getMemberId(), "ACTIVE", "ARCHIVED", "127.0.0.1");
        return archived;
    }

    public Member restoreMember(String id, String actor) {
        Member current = getMemberIncludingArchived(id);
        if (!dataService.findGroupById(current.getGroupId()).isPresent()) {
            throw new ResourceNotFoundException("Member must belong to an active group.");
        }
        Member restored = dataService.restoreMember(id);
        auditService.log(restored.getGroupId(), actor, actor, "MEMBER_RESTORED", "MEMBER",
                restored.getMemberId(), "ARCHIVED", "ACTIVE", "127.0.0.1");
        return restored;
    }

    public Member getMemberForArchiveAction(String id) {
        return getMemberIncludingArchived(id);
    }

    public Member getMemberByMemberId(String memberId) {
        Member member = memberRepository.findByMemberId(memberId)
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with Member ID: " + memberId));
        return alignMonthlyBachatWithGroupRule(member);
    }

    public Member createMember(MemberDTO dto, String createdBy) {
        Group group = groupRepository.findById(dto.getGroupId())
                .orElseThrow(() -> new ResourceNotFoundException("Group not found with ID: " + dto.getGroupId()));

        // Check duplicate mobile or PAN in the same group
        List<Member> existing = memberRepository.findByGroupId(dto.getGroupId());
        for (Member m : existing) {
            if (m.getMobileNumber() != null && m.getMobileNumber().equalsIgnoreCase(dto.getMobileNumber().trim())) {
                throw new DuplicateRecordException("Member with mobile number " + dto.getMobileNumber() + " already exists in this group");
            }
            if (dto.getPanNumber() != null && m.getPanNumber() != null && m.getPanNumber().equalsIgnoreCase(dto.getPanNumber().trim())) {
                throw new DuplicateRecordException("Member with PAN " + dto.getPanNumber() + " already exists in this group");
            }
        }

        String username = (dto.getLoginUsername() != null && !dto.getLoginUsername().isBlank())
                ? dto.getLoginUsername().trim() : dto.getMobileNumber().trim();
        Optional<User> existingUser = dataService.findUserByUsername(username);
        if (dto.getMobileVerificationToken() != null && existingUser.isPresent()) {
            throw new DuplicateRecordException("That login is already in use. Use the existing member enrollment workflow or choose another login.");
        }

        // Auto-generate Member Registration ID if not provided
        if (dto.getRegistrationId() == null || dto.getRegistrationId().isBlank()) {
            dto.setRegistrationId(memberRepository.generateNextRegistrationId(dto.getGroupId()));
        }

        // Generate auto Member ID: e.g. MPBG-M021
        int nextNum = existing.size() + 1;
        String prefix = group.getGroupCode() != null ? group.getGroupCode() : "SHG";
        String memberIdCode = String.format("%s-M%03d", prefix, nextNum);

        Member member = new Member();
        mapDtoToMember(dto, member);
        member.setMemberId(memberIdCode);
        member.setRegistrationId(dto.getRegistrationId());
        member.setGroupId(group.getId());
        member.setGroupName(group.getGroupName());
        member.setStatus(MemberStatus.ACTIVE);
        member.setCreatedBy(createdBy);

        // Monthly Bachat is a group rule. The member form cannot override the
        // amount configured by the group's President in Master Data.
        BigDecimal groupMonthlyBachat = getEffectiveGroupMonthlyBachat(group);
        member.setMonthlyBachatAmount(groupMonthlyBachat);
        member.setTotalSavingsTarget(groupMonthlyBachat.multiply(BigDecimal.valueOf(12)));
        alignMonthlySchedule(member, group);

        // Initial financial setup
        BigDecimal initialShare = dto.getInitialShareAmount() != null ? dto.getInitialShareAmount() : BigDecimal.ZERO;
        member.setInitialShareAmount(initialShare);
        member.setCurrentShareBalance(initialShare);
        member.setTotalSavingsBalance(initialShare);

        Member saved = memberRepository.save(member);

        // Record initial share contribution transaction if > 0
        if (initialShare.compareTo(BigDecimal.ZERO) > 0) {
            transactionService.recordTransaction(
                    group.getId(), saved.getMemberId(), saved.getFullName(), null,
                    TransactionType.SHARE_CONTRIBUTION, initialShare, initialShare, BigDecimal.ZERO,
                    LocalDate.now(), "INIT-CONTRIB", "Initial share contribution during registration",
                    "CASH", createdBy
            );
        }

        // Provision member login credentials with proper password validation & secure hashing
        String memberPassword = (dto.getPassword() != null && !dto.getPassword().isBlank())
                ? dto.getPassword().trim()
                : ((dto.getTemporaryPassword() != null && !dto.getTemporaryPassword().isBlank())
                    ? dto.getTemporaryPassword().trim() : null);

        if (dto.isCreateLoginAccount() || memberPassword != null) {
            if (memberPassword == null || memberPassword.isBlank()) {
                memberPassword = "tempPass123";
            }
            if (dto.getConfirmPassword() != null && !dto.getConfirmPassword().isBlank()
                    && !memberPassword.equals(dto.getConfirmPassword().trim())) {
                throw new com.bachatgat.exception.InvalidFinancialOperationException("Member password and confirm password do not match");
            }
            if (memberPassword.length() < 6) {
                throw new com.bachatgat.exception.InvalidFinancialOperationException("Member password must be at least 6 characters long");
            }

            boolean isExplicitPassword = dto.getPassword() != null && !dto.getPassword().isBlank();
            User user;
            if (existingUser.isPresent()) {
                user = existingUser.get();
                user.setPassword(passwordEncoder.encode(memberPassword));
                user.setGroupId(group.getId());
                user.setMemberId(saved.getMemberId());
                user.setFullName(saved.getFullName());
                user.setMobileNumber(saved.getMobileNumber());
                user.setEmail(saved.getEmail());
                user.setRole(Role.MEMBER);
                user.setDesignation("MEMBER");
                user.setActive(true);
                user.setFirstLogin(!isExplicitPassword);
            } else {
                user = new User(username, passwordEncoder.encode(memberPassword), saved.getEmail(),
                        saved.getFullName(), Role.MEMBER, group.getId(), saved.getMemberId());
                user.setFullNameMr(saved.getFullNameMr());
                user.setFullNameHi(saved.getFullNameHi());
                user.setMobileNumber(saved.getMobileNumber());
                user.setDesignation("MEMBER");
                user.setFirstLogin(!isExplicitPassword);
            }
            dataService.saveUser(user);

            saved.setHasLoginAccount(true);
            saved.setLoginUsername(username);
            memberRepository.save(saved);
        }

        auditService.log(group.getId(), createdBy, createdBy, "MEMBER_CREATED", "MEMBER",
                saved.getMemberId(), null, saved.getFullName() + " registered", "127.0.0.1");

        return saved;
    }

    public Member enrollExistingMember(String groupId, String memberIdOrId, BigDecimal monthlyShare,
                                       BigDecimal committedAmount, LocalDate startDate, LocalDate endDate,
                                       String enrolledBy) {
        Group group = groupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Group not found with ID: " + groupId));

        Member member = memberRepository.findById(memberIdOrId)
                .or(() -> memberRepository.findByMemberId(memberIdOrId))
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + memberIdOrId));

        if (groupId.equals(member.getGroupId()) && member.getStatus() == MemberStatus.ACTIVE) {
            throw new DuplicateRecordException("Member " + member.getFullName() + " (" + member.getMemberId() + ") is already an active member of " + group.getGroupName());
        }

        String oldGroup = member.getGroupName();
        member.setGroupId(group.getId());
        member.setGroupName(group.getGroupName());
        member.setStatus(MemberStatus.ACTIVE);

        // Ignore member-specific amounts. The active group Master Data rule is
        // the only amount used for all members' current/future dues.
        BigDecimal groupMonthlyBachat = getEffectiveGroupMonthlyBachat(group);
        member.setMonthlyBachatAmount(groupMonthlyBachat);
        member.setTotalSavingsTarget(groupMonthlyBachat.multiply(BigDecimal.valueOf(12)));
        if (startDate != null) {
            member.setBachatStartDate(startDate);
        }
        if (endDate != null) {
            member.setBachatEndDate(endDate);
        }
        alignMonthlySchedule(member, group);

        Member updated = memberRepository.save(member);

        dataService.findUserByUsername(member.getMobileNumber()).ifPresent(u -> {
            u.setGroupId(group.getId());
            dataService.saveUser(u);
        });

        auditService.log(group.getId(), enrolledBy, enrolledBy, "MEMBER_ENROLLED", "MEMBER",
                member.getMemberId(), oldGroup, "Enrolled into " + group.getGroupName(), "127.0.0.1");

        return updated;
    }

    public void removeMemberFromGroup(String groupId, String memberIdOrId, String removedBy) {
        Member member = memberRepository.findById(memberIdOrId)
                .or(() -> memberRepository.findByMemberId(memberIdOrId))
                .orElseThrow(() -> new ResourceNotFoundException("Member not found with ID: " + memberIdOrId));

        if (!groupId.equals(member.getGroupId())) {
            throw new IllegalArgumentException("Member does not belong to group ID: " + groupId);
        }

        if (member.getCurrentLoanOutstanding() != null && member.getCurrentLoanOutstanding().compareTo(BigDecimal.ZERO) > 0) {
            throw new IllegalStateException("Cannot remove member with outstanding loan balance of ₹" + member.getCurrentLoanOutstanding() + ". Please settle loan first.");
        }

        if (member.getTotalSavingsBalance() == null || member.getTotalSavingsBalance().compareTo(BigDecimal.ZERO) <= 0) {
            memberRepository.deleteById(member.getId());
        } else {
            member.setStatus(MemberStatus.EXITED);
            memberRepository.save(member);
        }

        auditService.log(groupId, removedBy, removedBy, "MEMBER_REMOVED", "MEMBER",
                member.getMemberId(), "ACTIVE", "REMOVED/EXITED", "127.0.0.1");
    }

    public Member updateMember(String id, MemberDTO dto, String updatedBy) {
        Member member = getMemberById(id);
        String oldState = member.getFullName() + " | " + member.getMobileNumber();

        // Update editable fields without overwriting financial balances
        member.setFullName(dto.getFullName());
        member.setGuardianName(dto.getGuardianName());
        member.setGender(dto.getGender());
        member.setDob(dto.getDob());
        member.setMobileNumber(dto.getMobileNumber());
        member.setAlternateMobile(dto.getAlternateMobile());
        member.setEmail(dto.getEmail());
        member.setAddress(dto.getAddress());
        member.setVillage(dto.getVillage());
        member.setTaluka(dto.getTaluka());
        member.setDistrict(dto.getDistrict());
        member.setState(dto.getState());
        member.setPinCode(dto.getPinCode());
        member.setOccupation(dto.getOccupation());
        
        member.setPanNumber(dto.getPanNumber());
        member.setAadhaarReference(dto.getAadhaarReference());
        member.setOtherIdType(dto.getOtherIdType());
        member.setOtherIdReference(dto.getOtherIdReference());

        member.setNomineeName(dto.getNomineeName());
        member.setNomineeRelation(dto.getNomineeRelation());
        member.setNomineeMobile(dto.getNomineeMobile());
        member.setNomineeAddress(dto.getNomineeAddress());

        member.setBankName(dto.getBankName());
        member.setAccountNumber(dto.getAccountNumber());
        member.setIfsc(dto.getIfsc());
        member.setBranch(dto.getBranch());

        // Monthly Bachat is controlled by the group, not by an individual
        // member profile edit.
        Group memberGroup = groupRepository.findById(member.getGroupId()).orElse(null);
        if (memberGroup != null) {
            BigDecimal groupMonthlyBachat = getEffectiveGroupMonthlyBachat(memberGroup);
            member.setMonthlyBachatAmount(groupMonthlyBachat);
            member.setTotalSavingsTarget(groupMonthlyBachat.multiply(BigDecimal.valueOf(12)));
        }
        if (dto.getTotalSavingsTarget() != null) {
            member.setTotalSavingsTarget(dto.getTotalSavingsTarget());
        }
        if (dto.getBachatStartDate() != null) {
            member.setBachatStartDate(dto.getBachatStartDate());
        }
        if (dto.getBachatEndDate() != null) {
            member.setBachatEndDate(dto.getBachatEndDate());
        }
        if (dto.getNextDueDate() != null) {
            member.setNextDueDate(dto.getNextDueDate());
        }

        Member updated = memberRepository.save(member);
        String newState = updated.getFullName() + " | " + updated.getMobileNumber();

        auditService.log(member.getGroupId(), updatedBy, updatedBy, "MEMBER_UPDATED", "MEMBER",
                member.getMemberId(), oldState, newState, "127.0.0.1");

        return updated;
    }

    /** Normalize legacy registration numbers for one group to 000001, 000002, ... . */
    public List<Member> renumberGroupRegistrationIds(String groupId, String updatedBy) {
        List<Member> groupMembers = new ArrayList<>(memberRepository.findByGroupId(groupId));
        groupMembers.sort(Comparator.comparing(Member::getMemberId, Comparator.nullsLast(String::compareTo)));
        int sequence = 1;
        int year = LocalDate.now().getYear();
        for (Member member : groupMembers) {
            member.setRegistrationId(String.format("MEM-%d-%06d", year, sequence++));
            memberRepository.save(member);
        }
        if (!groupMembers.isEmpty()) {
            auditService.log(groupId, updatedBy, updatedBy, "MEMBER_REGISTRATION_IDS_NORMALIZED", "GROUP",
                    groupId, "LEGACY/GLOBAL SEQUENCE", "GROUP-LOCAL SEQUENCE", "127.0.0.1");
        }
        return groupMembers;
    }

    BigDecimal getEffectiveGroupMonthlyBachat(Group group) {
        return masterDataRepository.findForDate(group.getId(), LocalDate.now())
                .map(GroupMasterData::getMonthlyBachatAmount)
                .filter(amount -> amount != null && amount.signum() > 0)
                .orElse(group.getMonthlyBachatAmount() != null
                        ? group.getMonthlyBachatAmount() : BigDecimal.valueOf(5000));
    }

    private Member alignMonthlyBachatWithGroupRule(Member member) {
        if (member != null && member.getGroupId() != null) {
            groupRepository.findById(member.getGroupId()).ifPresent(group -> {
                BigDecimal groupMonthlyBachat = getEffectiveGroupMonthlyBachat(group);
                member.setMonthlyBachatAmount(groupMonthlyBachat);
                member.setTotalSavingsTarget(groupMonthlyBachat.multiply(BigDecimal.valueOf(12)));
                alignMonthlySchedule(member, group);
            });
        }
        return member;
    }

    private void alignMonthlySchedule(Member member, Group group) {
        var today = MonthlyBachatCalendar.today();
        var current = java.time.YearMonth.from(today);
        var collections = collectionService.getMemberHistory(member.getMemberId());
        member.setNextDueDate(collectionService.getNextBachatDueDate(group, member, collections, today));
        member.setPendingSavings(collections.stream()
                .filter(record -> group.getId().equals(record.getGroupId()))
                .filter(record -> !java.time.YearMonth.of(record.getYear(), record.getMonth()).isAfter(current))
                .map(CollectionRecord::getPendingAmount).filter(Objects::nonNull)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    public Member updateStatus(String id, MemberStatus newStatus, String updatedBy) {
        Member member = getMemberById(id);
        MemberStatus oldStatus = member.getStatus();
        member.setStatus(newStatus);
        Member updated = memberRepository.save(member);

        auditService.log(member.getGroupId(), updatedBy, updatedBy, "MEMBER_STATUS_CHANGED", "MEMBER",
                member.getMemberId(), oldStatus.name(), newStatus.name(), "127.0.0.1");

        return updated;
    }

    private List<User> linkedMemberLogins(Member member) {
        return dataService.getAllUsers().stream()
                .filter(user -> member.getGroupId().equals(user.getGroupId())
                        && member.getMemberId().equalsIgnoreCase(user.getMemberId()))
                .toList();
    }

    private boolean officeLogin(User user) {
        return user.getRole() == Role.SECRETARY || user.getRole() == Role.TREASURER
                || user.getRole() == Role.PRESIDENT || user.getRole() == Role.ADMIN;
    }

    public synchronized Map<String, Object> createPersonalMemberLogin(
            String idOrMemberId, String username, String temporaryPassword, String adminUsername) {
        Member member = getMemberById(idOrMemberId);
        List<User> accounts = linkedMemberLogins(member);
        if (member.getStatus() != MemberStatus.ACTIVE || accounts.stream().noneMatch(this::officeLogin)
                || accounts.stream().anyMatch(user -> user.getRole() == Role.MEMBER || user.getRole() == Role.USER)) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException("This profile is not eligible for an additional member login.");
        }
        String login = username.trim().toLowerCase(java.util.Locale.ROOT);
        if (!login.matches("[a-z][a-z0-9._-]{4,63}")) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException("Use 5–64 characters, starting with a letter. Use letters, numbers, periods, hyphens or underscores, with no spaces.");
        }
        if (temporaryPassword.length() < 8 || temporaryPassword.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException("Use a temporary password of at least 8 characters and at most 72 bytes.");
        }
        if (dataService.findUserByUsername(login).isPresent()) {
            throw new DuplicateRecordException("This username is already in use.");
        }
        User personal = new User(login, passwordEncoder.encode(temporaryPassword), null,
                member.getFullName(), Role.MEMBER, member.getGroupId(), member.getMemberId());
        personal.setFullNameMr(member.getFullNameMr());
        personal.setFullNameHi(member.getFullNameHi());
        personal.setDesignation("MEMBER");
        personal.setPersonalMemberLogin(true);
        personal.setFirstLogin(true);
        dataService.createPersonalMemberUser(personal, member.getId());
        auditService.log(member.getGroupId(), adminUsername, adminUsername, "PERSONAL_MEMBER_LOGIN_CREATED",
                "USER", personal.getId(), null, member.getMemberId(), "127.0.0.1");
        return Map.of("username", personal.getUsername(), "firstLogin", true);
    }

    public Map<String, Object> getMemberLoginStatus(String idOrMemberId) {
        Member member = getMemberById(idOrMemberId);
        List<User> accounts = linkedMemberLogins(member);
        Optional<User> personal = accounts.stream().filter(User::isPersonalMemberLogin).findFirst();
        Optional<User> userOpt = personal.or(() -> dataService.findUserByMemberId(member.getMemberId()))
                .or(() -> dataService.findUserByUsername(member.getMobileNumber()))
                .or(() -> (member.getLoginUsername() != null && !member.getLoginUsername().isBlank())
                        ? dataService.findUserByUsername(member.getLoginUsername())
                        : Optional.empty());

        Map<String, Object> status = new HashMap<>();
        status.put("memberId", member.getMemberId());
        status.put("fullName", member.getFullName());
        status.put("isPersonalMemberLogin", personal.isPresent());
        status.put("canCreatePersonalLogin", member.getStatus() == MemberStatus.ACTIVE
                && accounts.stream().anyMatch(this::officeLogin)
                && accounts.stream().noneMatch(user -> user.getRole() == Role.MEMBER || user.getRole() == Role.USER));
        if (userOpt.isPresent()) {
            User user = userOpt.get();
            status.put("hasLoginAccount", true);
            status.put("hasLogin", true);
            status.put("username", user.getUsername());
            status.put("active", user.isActive());
            status.put("firstLogin", user.isFirstLogin());
            status.put("userId", user.getId());
        } else {
            status.put("hasLoginAccount", false);
            status.put("hasLogin", false);
            status.put("username", null);
            status.put("active", false);
            status.put("firstLogin", false);
        }
        return status;
    }

    public Map<String, Object> createMemberLogin(String idOrMemberId, String username, String temporaryPassword, String adminUsername) {
        Member member = getMemberById(idOrMemberId);
        if (linkedMemberLogins(member).stream().anyMatch(User::isPersonalMemberLogin)) {
            throw new DuplicateRecordException("A personal member login already exists.");
        }
        String finalUsername = (username != null && !username.isBlank()) ? username.trim() : member.getMobileNumber();

        dataService.findUserByUsername(finalUsername).ifPresent(u -> {
            throw new DuplicateRecordException("Username or mobile '" + finalUsername + "' is already registered as a login account");
        });

        User user = new User(finalUsername, passwordEncoder.encode(temporaryPassword), member.getEmail(),
                member.getFullName(), Role.USER, member.getGroupId(), member.getMemberId());
        user.setFullNameMr(member.getFullNameMr());
        user.setFullNameHi(member.getFullNameHi());
        user.setMobileNumber(member.getMobileNumber());
        user.setFirstLogin(true); // Mandatory first-login password change
        dataService.saveUser(user);

        member.setHasLoginAccount(true);
        member.setLoginUsername(finalUsername);
        memberRepository.save(member);

        auditService.log(member.getGroupId(), adminUsername, adminUsername, "MEMBER_LOGIN_CREATED", "USER",
                user.getId(), null, "Created login account for member " + member.getMemberId(), "127.0.0.1");

        Map<String, Object> res = new HashMap<>();
        res.put("username", finalUsername);
        res.put("firstLogin", true);
        res.put("message", "Login account created successfully. User must change temporary password on first login.");
        return res;
    }

    private List<User> accountsForMemberLoginChange(Member member) {
        Optional<User> personal = linkedMemberLogins(member).stream().filter(User::isPersonalMemberLogin).findFirst();
        if (personal.isPresent()) return List.of(personal.get());
        List<User> userList = new ArrayList<>();
        if (member.getLoginUsername() != null) {
            dataService.findUserByUsername(member.getLoginUsername()).ifPresent(userList::add);
        }
        dataService.findUserByMemberId(member.getMemberId()).ifPresent(u -> {
            if (!userList.contains(u)) userList.add(u);
        });
        dataService.findUserByUsername(member.getMobileNumber()).ifPresent(u -> {
            if (!userList.contains(u)) userList.add(u);
        });
        return userList;
    }

    public void resetMemberPassword(String idOrMemberId, String temporaryPassword, String adminUsername) {
        Member member = getMemberById(idOrMemberId);
        List<User> userList = accountsForMemberLoginChange(member);

        if (userList.isEmpty()) {
            throw new ResourceNotFoundException("No login account found for member " + member.getMemberId());
        }

        String encoded = passwordEncoder.encode(temporaryPassword);
        for (User user : userList) {
            user.setPassword(encoded);
            user.setFirstLogin(true); // Force password change upon next login
            dataService.saveUser(user);
            auditService.log(member.getGroupId(), adminUsername, adminUsername, "MEMBER_PASSWORD_RESET", "USER",
                    user.getId(), null, "Admin reset temporary password for member " + member.getMemberId() + " (user: " + user.getUsername() + ")", "127.0.0.1");
        }
    }

    public void toggleMemberAccountStatus(String idOrMemberId, boolean active, String adminUsername) {
        Member member = getMemberById(idOrMemberId);
        List<User> userList = accountsForMemberLoginChange(member);

        if (userList.isEmpty()) {
            throw new ResourceNotFoundException("No login account found for member " + member.getMemberId());
        }

        for (User user : userList) {
            user.setActive(active);
            dataService.saveUser(user);
            auditService.log(member.getGroupId(), adminUsername, adminUsername, "MEMBER_ACCOUNT_STATUS_TOGGLED", "USER",
                    user.getId(), null, "Account active status set to " + active + " (user: " + user.getUsername() + ")", "127.0.0.1");
        }
    }

    private void mapDtoToMember(MemberDTO dto, Member member) {
        member.setFullName(dto.getFullName());
        if (dto.getFullNameMr() != null) member.setFullNameMr(dto.getFullNameMr());
        if (dto.getFullNameHi() != null) member.setFullNameHi(dto.getFullNameHi());
        if (dto.getRegistrationId() != null) member.setRegistrationId(dto.getRegistrationId());
        member.setGuardianName(dto.getGuardianName());
        member.setGender(dto.getGender() != null ? dto.getGender() : "FEMALE");
        member.setDob(dto.getDob());
        member.setMobileNumber(dto.getMobileNumber());
        member.setAlternateMobile(dto.getAlternateMobile());
        member.setEmail(dto.getEmail());
        member.setAddress(dto.getAddress());
        member.setVillage(dto.getVillage());
        member.setTaluka(dto.getTaluka());
        member.setDistrict(dto.getDistrict());
        member.setState(dto.getState() != null ? dto.getState() : "Maharashtra");
        member.setPinCode(dto.getPinCode());
        member.setOccupation(dto.getOccupation());
        member.setJoiningDate(dto.getJoiningDate() != null ? dto.getJoiningDate() : LocalDate.now());
        member.setMonthlyShareAmount(dto.getMonthlyShareAmount() != null ? dto.getMonthlyShareAmount() : BigDecimal.valueOf(5000));
        member.setMonthlyCommittedAmount(dto.getMonthlyCommittedAmount() != null ? dto.getMonthlyCommittedAmount() : member.getMonthlyShareAmount());
        member.setMembershipFee(dto.getMembershipFee() != null ? dto.getMembershipFee() : BigDecimal.valueOf(200));
        member.setTotalSavingsTarget(dto.getTotalSavingsTarget() != null ? dto.getTotalSavingsTarget() : BigDecimal.valueOf(60000));
        member.setBachatStartDate(dto.getBachatStartDate());
        member.setBachatEndDate(dto.getBachatEndDate() != null ? dto.getBachatEndDate() : LocalDate.now().plusMonths(12));

        member.setPanNumber(dto.getPanNumber());
        member.setAadhaarReference(dto.getAadhaarReference());
        member.setOtherIdType(dto.getOtherIdType());
        member.setOtherIdReference(dto.getOtherIdReference());

        member.setNomineeName(dto.getNomineeName());
        member.setNomineeRelation(dto.getNomineeRelation());
        member.setNomineeMobile(dto.getNomineeMobile());
        member.setNomineeAddress(dto.getNomineeAddress());

        member.setBankName(dto.getBankName());
        member.setAccountNumber(dto.getAccountNumber());
        member.setIfsc(dto.getIfsc());
        member.setBranch(dto.getBranch());
    }
}
