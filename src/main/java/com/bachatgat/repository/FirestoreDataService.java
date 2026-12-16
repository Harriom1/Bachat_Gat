package com.bachatgat.repository;

import com.bachatgat.model.*;
import com.bachatgat.util.FinancialCalculator;
import com.bachatgat.service.CustomizeLoanCalculator;
import com.bachatgat.service.DefaultLoanSlabs;
import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.DocumentSnapshot;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import jakarta.annotation.PostConstruct;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

@Service
public class FirestoreDataService {

    private static final Logger log = LoggerFactory.getLogger(FirestoreDataService.class);

    private final Firestore firestore;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;
    private final FirestorePersistenceSupport persistenceSupport;
    private final FirestoreCollectionLoader collectionLoader;
    private final boolean demoDataEnabled;
    private final boolean normalizeRegistrationIdsOnStartup;
    private final Set<String> loadedCollections = ConcurrentHashMap.newKeySet();
    private final Object collectionLoadLock = new Object();

    // In-memory synchronized stores ensuring zero downtime and offline/local compatibility
    private final Map<String, User> users = new ConcurrentHashMap<>();
    private final Map<String, Group> groups = new ConcurrentHashMap<>();
    private final Map<String, Member> members = new ConcurrentHashMap<>();
    private final Map<String, CollectionRecord> collections = new ConcurrentHashMap<>();
    private final Map<String, LoanApplication> loanApplications = new ConcurrentHashMap<>();
    private final Map<String, LoanForeclosure.Settlement> foreclosures = new ConcurrentHashMap<>();
    private final Map<String, Loan> loans = new ConcurrentHashMap<>();
    private final Map<String, List<LoanRepaymentSchedule>> loanSchedules = new ConcurrentHashMap<>();
    private final Map<String, Transaction> transactions = new ConcurrentHashMap<>();
    private final Map<String, AuditLog> auditLogs = new ConcurrentHashMap<>();
    private final Map<String, SystemNotification> notifications = new ConcurrentHashMap<>();
    private final Map<String, DocumentRecord> documents = new ConcurrentHashMap<>();
    private final Map<String, GroupExpense> expenses = new ConcurrentHashMap<>();
    private final Map<String, MeetingRecord> meetings = new ConcurrentHashMap<>();
    private final Map<String, GroupIncome> incomes = new ConcurrentHashMap<>();
    private final Map<String, MemberAdjustment> adjustments = new ConcurrentHashMap<>();
    private final Map<String, MemberRefund> memberRefunds = new ConcurrentHashMap<>();
    private final Map<String, GroupMasterData> masterDataMap = new ConcurrentHashMap<>();
    private final Map<String, PaymentOrder> paymentOrders = new ConcurrentHashMap<>();
    private final Map<String, OtpChallenge> otpChallenges = new ConcurrentHashMap<>();

    @Autowired

    public FirestoreDataService(@Autowired(required = false) Firestore firestore,
                                PasswordEncoder passwordEncoder,
                                ObjectMapper objectMapper,
                                @org.springframework.beans.factory.annotation.Value("${app.demo-data.enabled:false}") boolean demoDataEnabled,
                                @org.springframework.beans.factory.annotation.Value("${app.data.normalize-registration-ids-on-startup:false}") boolean normalizeRegistrationIdsOnStartup) {
        this.firestore = firestore;
        this.passwordEncoder = passwordEncoder;
        this.objectMapper = objectMapper;
        this.persistenceSupport = new FirestorePersistenceSupport(firestore, objectMapper);
        this.collectionLoader = new FirestoreCollectionLoader(
                firestore, objectMapper, loadedCollections, collectionLoadLock);
        this.demoDataEnabled = demoDataEnabled;
        this.normalizeRegistrationIdsOnStartup = normalizeRegistrationIdsOnStartup;
    }

    /** Compatibility constructor used by focused unit tests. */
    public FirestoreDataService(Firestore firestore, PasswordEncoder passwordEncoder, ObjectMapper objectMapper,
                                boolean demoDataEnabled) {
        this(firestore, passwordEncoder, objectMapper, demoDataEnabled, false);
    }

    /** Compatibility constructor used by focused unit tests. */
    public FirestoreDataService(Firestore firestore, PasswordEncoder passwordEncoder, ObjectMapper objectMapper) {
        this(firestore, passwordEncoder, objectMapper, false, false);
    }

    @PostConstruct
    public void init() {
        log.info("Initializing Bachat Gat repository...");
        if (firestore != null) {
            // A request for the public HTML does not need any Firestore documents.
            // Only explicit demo initialization and migration need startup reads.
            if (demoDataEnabled || normalizeRegistrationIdsOnStartup) ensureLoaded("groups");
            if (demoDataEnabled && groups.isEmpty()) {
                ensureLoaded("users");
                log.info("No Firestore groups found and demo data is enabled; creating development seed data.");
                seedInitialDemoData();
                persistAllToFirestore();
            }
        } else {
            // Unit tests and explicitly offline development may use the in-memory fixture.
            seedInitialDemoData();
        }
        if (normalizeRegistrationIdsOnStartup) normalizeLegacyRegistrationIds();
        log.info("Repository initialized. Total groups: {}, Total members: {}, Total users: {}",
                groups.size(), members.size(), users.size());
    }

    /**
     * Loads the persisted application state into the cache once at startup.
     * Firestore remains the durable source of truth; the maps only avoid
     * repeating the same read for every service call during this migration.
     */
    private void loadPersistedData() {
        loadCollection("users", User.class, users, User::setId);
        loadCollection("groups", Group.class, groups, FirestoreDataService::loadGroup);
        loadCollection("members", Member.class, members, Member::setId);
        loadCollection("collections", CollectionRecord.class, collections, CollectionRecord::setId);
        loadCollection("loanApplications", LoanApplication.class, loanApplications, LoanApplication::setId);
        loadCollection("loans", Loan.class, loans, Loan::setId);
        loadCollection("transactions", Transaction.class, transactions, Transaction::setId);
        loadCollection("auditLogs", AuditLog.class, auditLogs, AuditLog::setId);
        loadCollection("notifications", SystemNotification.class, notifications, SystemNotification::setId);
        loadCollection("documents", DocumentRecord.class, documents, DocumentRecord::setId);
        loadCollection("expenses", GroupExpense.class, expenses, GroupExpense::setId);
        loadCollection("meetings", MeetingRecord.class, meetings, MeetingRecord::setId);
        loadCollection("incomes", GroupIncome.class, incomes, GroupIncome::setId);
        loadCollection("adjustments", MemberAdjustment.class, adjustments, MemberAdjustment::setId);
        loadCollection("memberRefunds", MemberRefund.class, memberRefunds, MemberRefund::setId);
        loadCollection("groupMasterData", GroupMasterData.class, masterDataMap, FirestoreDataService::loadGroupMasterData);
        loadCollection("paymentOrders", PaymentOrder.class, paymentOrders, PaymentOrder::setOrderId);
        loadLoanSchedules();
    }

    private <T> void loadCollection(String collectionName, Class<T> type,
                                    Map<String, T> target, BiConsumer<T, String> idSetter) {
        collectionLoader.loadCollection(collectionName, type, target, idSetter);
    }

    private <T> void loadCollectionOnce(String collectionName, Class<T> type,
                                        Map<String, T> target, BiConsumer<T, String> idSetter) {
        collectionLoader.loadCollectionOnce(collectionName, type, target, idSetter);
    }

    private void ensureLoaded(String collectionName) {
        switch (collectionName) {
            case "users" -> loadCollectionOnce(collectionName, User.class, users, User::setId);
            case "groups" -> loadCollectionOnce(collectionName, Group.class, groups, FirestoreDataService::loadGroup);
            case "members" -> loadCollectionOnce(collectionName, Member.class, members, Member::setId);
            case "collections" -> loadCollectionOnce(collectionName, CollectionRecord.class, collections, CollectionRecord::setId);
            case "loanApplications" -> loadCollectionOnce(collectionName, LoanApplication.class, loanApplications, LoanApplication::setId);
            case "loans" -> loadCollectionOnce(collectionName, Loan.class, loans, Loan::setId);
            case "transactions" -> loadCollectionOnce(collectionName, Transaction.class, transactions, Transaction::setId);
            case "auditLogs" -> loadCollectionOnce(collectionName, AuditLog.class, auditLogs, AuditLog::setId);
            case "notifications" -> loadCollectionOnce(collectionName, SystemNotification.class, notifications, SystemNotification::setId);
            case "documents" -> loadCollectionOnce(collectionName, DocumentRecord.class, documents, DocumentRecord::setId);
            case "expenses" -> loadCollectionOnce(collectionName, GroupExpense.class, expenses, GroupExpense::setId);
            case "meetings" -> loadCollectionOnce(collectionName, MeetingRecord.class, meetings, MeetingRecord::setId);
            case "incomes" -> loadCollectionOnce(collectionName, GroupIncome.class, incomes, GroupIncome::setId);
            case "adjustments" -> loadCollectionOnce(collectionName, MemberAdjustment.class, adjustments, MemberAdjustment::setId);
            case "memberRefunds" -> loadCollectionOnce(collectionName, MemberRefund.class, memberRefunds, MemberRefund::setId);
            case "groupMasterData" -> loadCollectionOnce(collectionName, GroupMasterData.class, masterDataMap, FirestoreDataService::loadGroupMasterData);
            case "paymentOrders" -> loadCollectionOnce(collectionName, PaymentOrder.class, paymentOrders, PaymentOrder::setOrderId);
            case "otpChallenges" -> loadCollectionOnce(collectionName, OtpChallenge.class, otpChallenges, OtpChallenge::setId);
            default -> throw new IllegalArgumentException("Unknown Firestore collection: " + collectionName);
        }
    }

    static void loadGroup(Group group, String id) {
        group.setId(id);
        if (group.isLoanLimitDefaultsUpdated()) return;
        group.setMaxLoanAmount(upgradeLegacyLimit(group.getMaxLoanAmount(), 50_000, 75_000, 100_000));
        group.setMaxLoanAmountPerMember(upgradeLegacyLimit(group.getMaxLoanAmountPerMember(), 50_000, 75_000, 100_000));
        group.setMaxOutstandingLoanAmount(upgradeLegacyLimit(group.getMaxOutstandingLoanAmount(), 80_000, 120_000, 150_000));
        group.setLoanLimitDefaultsUpdated(true);
    }

    static void loadGroupMasterData(GroupMasterData rules, String id) {
        rules.setId(id);
        if (rules.isLoanLimitDefaultsUpdated()
                || (rules.getEffectiveTo() != null && rules.getEffectiveTo().isBefore(LocalDate.now()))) return;
        rules.setMaxLoanAmount(upgradeLegacyLimit(rules.getMaxLoanAmount(), 50_000, 75_000, 100_000));
        rules.setMaxLoanAmountPerMember(upgradeLegacyLimit(rules.getMaxLoanAmountPerMember(), 50_000, 75_000, 100_000));
        rules.setMaxOutstandingLoanAmount(upgradeLegacyLimit(rules.getMaxOutstandingLoanAmount(), 80_000, 120_000, 150_000));
        rules.setLoanLimitDefaultsUpdated(true);
    }

    private static BigDecimal upgradeLegacyLimit(BigDecimal limit, long... oldDefaults) {
        if (limit == null) return Group.DEFAULT_LOAN_LIMIT;
        for (long oldDefault : oldDefaults) {
            if (limit.compareTo(BigDecimal.valueOf(oldDefault)) == 0) return Group.DEFAULT_LOAN_LIMIT;
        }
        return limit;
    }

    private void loadLoanSchedules() {
        if (firestore == null) return;
        try {
            for (DocumentSnapshot snapshot : firestore.collection("loanSchedules").get().get().getDocuments()) {
                if (!snapshot.exists()) continue;
                Object rawSchedule = snapshot.get("schedule");
                if (rawSchedule == null) continue;
                List<LoanRepaymentSchedule> schedule = objectMapper.convertValue(
                        rawSchedule, new TypeReference<List<LoanRepaymentSchedule>>() {});
                loanSchedules.put(snapshot.getId(), schedule);
                findLoanById(snapshot.getId()).ifPresent(loan -> {
                    loanSchedules.put(loan.getId(), schedule);
                    if (loan.getLoanId() != null) loanSchedules.put(loan.getLoanId(), schedule);
                });
            }
        } catch (Exception ex) {
            throw new IllegalStateException("Could not load Firestore loanSchedules collection.", ex);
        }
    }

    private void persistAllToFirestore() {
        users.forEach((id, value) -> persistToFirestore("users", id, value));
        groups.forEach((id, value) -> persistToFirestore("groups", id, value));
        members.forEach((id, value) -> persistToFirestore("members", id, value));
        collections.forEach((id, value) -> persistToFirestore("collections", id, value));
        loanApplications.forEach((id, value) -> persistToFirestore("loanApplications", id, value));
        uniqueLoans().forEach(value -> persistToFirestore("loans", value.getId(), value));
        transactions.forEach((id, value) -> persistToFirestore("transactions", id, value));
        auditLogs.forEach((id, value) -> persistToFirestore("auditLogs", id, value));
        notifications.forEach((id, value) -> persistToFirestore("notifications", id, value));
        documents.forEach((id, value) -> persistToFirestore("documents", id, value));
        expenses.forEach((id, value) -> persistToFirestore("expenses", id, value));
        meetings.forEach((id, value) -> persistToFirestore("meetings", id, value));
        incomes.forEach((id, value) -> persistToFirestore("incomes", id, value));
        adjustments.forEach((id, value) -> persistToFirestore("adjustments", id, value));
        memberRefunds.forEach((id, value) -> persistToFirestore("memberRefunds", id, value));
        masterDataMap.forEach((id, value) -> persistToFirestore("groupMasterData", id, value));
        paymentOrders.forEach((id, value) -> persistToFirestore("paymentOrders", id, value));
        loanSchedules.forEach((loanId, schedule) -> {
            if (findLoanById(loanId).map(Loan::getId).orElse(loanId).equals(loanId)) {
                persistLoanSchedule(loanId, schedule);
            }
        });
    }

    /** One-time-safe migration: make legacy registration numbers group-local. */
    private void normalizeLegacyRegistrationIds() {
        int year = LocalDate.now().getYear();
        for (String groupId : groups.keySet()) {
            List<Member> groupMembers = getMembersByGroupId(groupId);
            groupMembers.sort(Comparator.comparing(Member::getMemberId, Comparator.nullsLast(String::compareTo)));
            int sequence = 1;
            for (Member member : groupMembers) {
                String expected = String.format("MEM-%d-%06d", year, sequence++);
                if (!expected.equals(member.getRegistrationId())) {
                    member.setRegistrationId(expected);
                    members.put(member.getId(), member);
                    persistToFirestore("members", member.getId(), member);
                }
            }
        }
    }

    // ==========================================
    // USER OPERATIONS
    // ==========================================
    public Optional<User> findUserByUsername(String identifier) {
        ensureLoaded("users");
        if (identifier == null || identifier.isBlank()) return Optional.empty();
        String cleanId = identifier.trim();
        String digitsOnly = cleanId.replaceAll("[^0-9]", "");
        return users.values().stream()
                .filter(u -> (u.getUsername() != null && u.getUsername().equalsIgnoreCase(cleanId))
                        || (u.getEmail() != null && u.getEmail().equalsIgnoreCase(cleanId))
                        || (u.getMobileNumber() != null && (u.getMobileNumber().equalsIgnoreCase(cleanId)
                                || (!digitsOnly.isEmpty() && digitsOnly.length() >= 10 && u.getMobileNumber().replaceAll("[^0-9]", "").endsWith(digitsOnly))))
                        || (u.getMemberId() != null && u.getMemberId().equalsIgnoreCase(cleanId)))
                .findFirst();
    }

    public Optional<OtpChallenge> findOtpChallengeById(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        if (firestore == null) return Optional.ofNullable(otpChallenges.get(id));
        try {
            DocumentSnapshot snapshot = firestore.collection("otpChallenges").document(id).get().get();
            if (!snapshot.exists()) return Optional.empty();
            OtpChallenge challenge = objectMapper.convertValue(snapshot.getData(), OtpChallenge.class);
            challenge.setId(snapshot.getId());
            return Optional.of(challenge);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not read OTP challenge.", ex);
        }
    }

    public OtpChallenge saveOtpChallenge(OtpChallenge challenge) {
        if (challenge.getId() == null || challenge.getId().isBlank()) {
            challenge.setId(UUID.randomUUID().toString());
        }
        otpChallenges.put(challenge.getId(), challenge);
        persistToFirestore("otpChallenges", challenge.getId(), challenge);
        return challenge;
    }

    public boolean claimMemberMobileProof(String id, java.time.Instant expiresAt) {
        if (firestore == null) {
            // Only the local, in-memory profile uses this map.
            OtpChallenge proof = new OtpChallenge();
            proof.setId(id);
            proof.setExpiresAt(expiresAt);
            return otpChallenges.putIfAbsent(id, proof) == null;
        }
        var document = firestore.collection("otpChallenges").document(id);
        return awaitLoanRead(firestore.runTransaction(tx -> {
            if (tx.get(document).get().exists()) return false;
            tx.create(document, Map.of("channel", "MEMBER_PHONE_PROOF",
                    "expiresAt", com.google.cloud.Timestamp.ofTimeSecondsAndNanos(expiresAt.getEpochSecond(), 0)));
            return true;
        }));
    }

    public synchronized boolean resetPasswordWithMobileProof(User expected, String passwordHash,
                                                              String proofId, java.time.Instant expiresAt) {
        var updatedAt = LocalDateTime.now();
        if (firestore == null) {
            User current = users.get(expected.getId());
            if (!sameRecoveryAccount(expected, current) || !claimMemberMobileProof(proofId, expiresAt)) return false;
            current.setPassword(passwordHash);
            current.setFirstLogin(false);
            current.setUpdatedAt(updatedAt);
            return true;
        }
        var userRef = firestore.collection("users").document(expected.getId());
        var proofRef = firestore.collection("otpChallenges").document(proofId);
        boolean reset = awaitLoanRead(firestore.runTransaction(tx -> {
            var userSnapshot = tx.get(userRef).get();
            if (!userSnapshot.exists() || tx.get(proofRef).get().exists()
                    || !expiresAt.isAfter(java.time.Instant.now())) return false;
            var current = fromSnapshot(userSnapshot, User.class, User::setId);
            if (!sameRecoveryAccount(expected, current)) return false;
            tx.create(proofRef, Map.of("channel", "PASSWORD_RESET_PROOF",
                    "expiresAt", com.google.cloud.Timestamp.ofTimeSecondsAndNanos(expiresAt.getEpochSecond(), 0)));
            tx.update(userRef, Map.of("password", passwordHash, "firstLogin", false,
                    "updatedAt", objectMapper.convertValue(updatedAt, Object.class)));
            return true;
        }));
        if (reset) {
            expected.setPassword(passwordHash);
            expected.setFirstLogin(false);
            expected.setUpdatedAt(updatedAt);
            users.put(expected.getId(), expected);
        }
        return reset;
    }

    private boolean sameRecoveryAccount(User expected, User current) {
        return current != null && current.isActive()
                && Objects.equals(expected.getMobileNumber(), current.getMobileNumber())
                && Objects.equals(expected.getUsername(), current.getUsername())
                && Objects.equals(expected.getMemberId(), current.getMemberId())
                && Objects.equals(expected.getGroupId(), current.getGroupId())
                && Objects.equals(expected.getPassword(), current.getPassword());
    }

    public Optional<User> findUserByIdentifier(String identifier) {
        return findUserByUsername(identifier);
    }

    public List<User> findUsersByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) return java.util.Collections.emptyList();
        ensureLoaded("users");
        String cleanId = identifier.trim();
        String digitsOnly = cleanId.matches("[+0-9() .-]+") ? cleanId.replaceAll("[^0-9]", "") : "";
        return users.values().stream()
                .filter(u -> cleanId.equalsIgnoreCase(u.getId()) || (u.getUsername() != null && u.getUsername().equalsIgnoreCase(cleanId))
                        || (u.getEmail() != null && u.getEmail().equalsIgnoreCase(cleanId))
                        || (u.getMobileNumber() != null && (u.getMobileNumber().equalsIgnoreCase(cleanId)
                                || (!digitsOnly.isEmpty() && digitsOnly.length() >= 10 && u.getMobileNumber().replaceAll("[^0-9]", "").endsWith(digitsOnly))))
                        || (u.getMemberId() != null && u.getMemberId().equalsIgnoreCase(cleanId)))
                .collect(Collectors.toList());
    }

    public Optional<User> findUserById(String id) {
        ensureLoaded("users");
        return Optional.ofNullable(users.get(id));
    }

    public Optional<User> findUserByMemberId(String memberId) {
        ensureLoaded("users");
        return users.values().stream()
                .filter(u -> memberId != null && memberId.equalsIgnoreCase(u.getMemberId()))
                .min(Comparator.comparing(User::isPersonalMemberLogin));
    }

    public void createPersonalMemberUser(User user, String memberDocumentId) {
        user.setId("personal-member-" + memberDocumentId);
        if (firestore == null) {
            if (users.putIfAbsent(user.getId(), user) != null) {
                throw new com.bachatgat.exception.DuplicateRecordException("A personal member login already exists.");
            }
            return;
        }
        var reference = firestore.collection("users").document(user.getId());
        boolean created = awaitLoanRead(firestore.runTransaction(tx -> {
            if (tx.get(reference).get().exists()) return false;
            tx.create(reference, loanDocument(user));
            return true;
        }));
        if (!created) throw new com.bachatgat.exception.DuplicateRecordException("A personal member login already exists.");
        users.put(user.getId(), user);
    }

    public User saveUser(User user) {
        if (user.getId() == null) {
            user.setId(UUID.randomUUID().toString());
        }
        user.setUpdatedAt(LocalDateTime.now());
        users.put(user.getId(), user);
        persistToFirestore("users", user.getId(), user);
        return user;
    }

    /**
     * Creates the first production super administrator using a fixed document
     * id and a Firestore transaction so concurrent bootstrap requests cannot
     * create duplicate administrators. The caller must verify the bootstrap
     * token; this method never receives or stores a plain-text password.
     */
    public User createInitialSuperAdmin(User user) {
        final String bootstrapId = "usr-superadmin-primary";
        user.setId(bootstrapId);

        if (firestore == null) {
            synchronized (users) {
                if (users.values().stream().anyMatch(existing -> existing.getRole() == Role.SUPER_ADMIN)) {
                    throw new IllegalStateException("A super administrator already exists.");
                }
                if (users.containsKey(bootstrapId)) {
                    throw new IllegalStateException("The initial super administrator has already been created.");
                }
                users.put(bootstrapId, user);
                return user;
            }
        }

        try {
            com.google.cloud.firestore.DocumentReference reference = firestore.collection("users").document(bootstrapId);
            firestore.runTransaction(transaction -> {
                DocumentSnapshot snapshot = transaction.get(reference).get();
                if (snapshot.exists()) {
                    throw new IllegalStateException("The initial super administrator has already been created.");
                }
                transaction.create(reference, user);
                return null;
            }).get();
            users.put(bootstrapId, user);
            return user;
        } catch (IllegalStateException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Could not create the initial super administrator.", ex);
        }
    }

    // ==========================================
    // GROUP OPERATIONS
    // ==========================================
    public List<Group> getAllGroups() {
        ensureLoaded("groups");
        return groups.values().stream()
                .filter(this::isVisibleGroup)
                .sorted(Comparator.comparing(Group::getId))
                .collect(Collectors.toList());
    }


    private final Map<String, LoanSlabConfiguration> loanSlabs = new ConcurrentHashMap<>();
    private final Map<String, LoanSlabConfiguration> slabVersions = new ConcurrentHashMap<>();

    private com.google.cloud.firestore.DocumentReference slabDocument(String groupId) {
        return groupId == null ? firestore.collection("loanCalculationConfig").document("global")
                : firestore.collection("loanCalculationConfig").document("groups").collection("settings").document(groupId);
    }

    private String slabScope(String groupId) { return groupId == null ? "global" : "group:" + groupId; }

    private LoanSlabConfiguration readSlabs(DocumentSnapshot snapshot) {
        return objectMapper.convertValue(snapshot.getData(), LoanSlabConfiguration.class);
    }

    public LoanSlabConfiguration applicableLoanSlabs(String groupId) {
        if (groupId != null) {
            var groupConfig = currentLoanSlabs(groupId);
            if (groupConfig != null) return groupConfig;
        }
        var global = currentLoanSlabs(null);
        return global == null ? DefaultLoanSlabs.GLOBAL : global;
    }

    private LoanSlabConfiguration currentLoanSlabs(String groupId) {
        if (firestore == null) return loanSlabs.get(slabScope(groupId));
        var snapshot = awaitLoanRead(slabDocument(groupId).get());
        return snapshot.exists() ? readSlabs(snapshot) : null;
    }

    public List<LoanSlabConfiguration> loanSlabHistory(String groupId) {
        String scope = slabScope(groupId);
        var versions = firestore == null ? slabVersions.values().stream().filter(version -> scope.equals(version.scope())).toList()
                : awaitLoanRead(slabDocument(groupId).collection("versions").get()).getDocuments().stream()
                    .map(this::readSlabs).toList();
        if (groupId == null && versions.isEmpty()) return List.of(DefaultLoanSlabs.GLOBAL);
        return versions.stream().sorted(Comparator.comparingLong(LoanSlabConfiguration::configurationVersion).reversed()).toList();
    }

    public synchronized LoanSlabConfiguration saveLoanSlabs(String groupId, List<LoanSlabConfiguration.Slab> requested,
            long expectedVersion, String actor) {
        List<LoanSlabConfiguration.Slab> slabs = CustomizeLoanCalculator.validateSlabs(requested);
        String scope = slabScope(groupId);
        LocalDateTime now = LocalDateTime.now();
        if (firestore == null) {
            var previous = loanSlabs.get(scope);
            if (previous == null && groupId == null) previous = DefaultLoanSlabs.GLOBAL;
            long version = nextSlabVersion(previous, expectedVersion);
            var result = new LoanSlabConfiguration(scope, version, now, actor, slabs);
            if (previous != null) slabVersions.putIfAbsent(scope + "/" + previous.configurationVersion(), previous);
            slabVersions.put(scope + "/" + version, result);
            loanSlabs.put(scope, result);
            return result;
        }
        var document = slabDocument(groupId);
        return awaitLoanRead(firestore.runTransaction(transaction -> {
            var saved = transaction.get(document).get();
            var previous = saved.exists() ? readSlabs(saved) : groupId == null ? DefaultLoanSlabs.GLOBAL : null;
            long version = nextSlabVersion(previous, expectedVersion);
            var result = new LoanSlabConfiguration(scope, version, now, actor, slabs);
            if (!saved.exists() && previous != null) {
                transaction.create(document.collection("versions").document("1"), loanDocument(previous));
            }
            transaction.create(document.collection("versions").document(Long.toString(version)), loanDocument(result));
            transaction.set(document, loanDocument(result));
            return result;
        }));
    }

    private long nextSlabVersion(LoanSlabConfiguration previous, long expectedVersion) {
        long current = previous == null ? 0 : previous.configurationVersion();
        if (current != expectedVersion) throw new IllegalArgumentException("Slabs changed since they were loaded. Reload the settings before saving.");
        return current + 1;
    }

    public long countActiveGroups() {
        if (firestore == null) {
            return groups.values().stream().filter(group -> "ACTIVE".equalsIgnoreCase(group.getStatus())).count();
        }

        // Read only status from Firestore so counts reflect changes made by any server instance.
        try {
            return firestore.collection("groups").select("status").get().get(4, TimeUnit.SECONDS)
                    .getDocuments().stream()
                    .filter(document -> document.get("status") instanceof String status && "ACTIVE".equalsIgnoreCase(status))
                    .count();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Active group count was interrupted.", ex);
        } catch (ExecutionException | TimeoutException ex) {
            throw new IllegalStateException("Could not read active group count.", ex);
        }
    }

    /** Super-admin recovery view; archived groups are intentionally retained. */
    public List<Group> getArchivedGroups() {
        ensureLoaded("groups");
        return groups.values().stream()
                .filter(g -> g != null && isArchivedStatus(g.getStatus()))
                .sorted(Comparator.comparing(Group::getDeletedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());
    }

    public Optional<Group> findGroupById(String id) {
        ensureLoaded("groups");
        return Optional.ofNullable(groups.get(id)).filter(this::isVisibleGroup);
    }

    public Optional<Group> findGroupByIdIncludingArchived(String id) {
        ensureLoaded("groups");
        return Optional.ofNullable(groups.get(id));
    }

    public Optional<Group> findGroupByRegistrationId(String regId) {
        ensureLoaded("groups");
        return groups.values().stream()
                .filter(g -> g.getRegistrationId() != null && g.getRegistrationId().equalsIgnoreCase(regId))
                .filter(this::isVisibleGroup)
                .findFirst();
    }

    private final Map<String, String> writtenGroupRules = new ConcurrentHashMap<>();

    public String getWrittenGroupRules(String groupId) {
        if (firestore == null) return writtenGroupRules.getOrDefault(groupId, "");
        var snapshot = awaitLoanRead(firestore.collection("groupWrittenRules").document(groupId).get());
        return snapshot.exists() ? Objects.toString(snapshot.getString("text"), "") : "";
    }

    public void saveWrittenGroupRules(String groupId, String text) {
        if (firestore == null) {
            writtenGroupRules.put(groupId, text);
        } else {
            awaitLoanRead(firestore.collection("groupWrittenRules").document(groupId).set(Map.of("text", text)));
        }
    }

    public Group saveGroup(Group group) {
        if (group.getId() == null) {
            group.setId("group-" + UUID.randomUUID().toString().substring(0, 8));
        }
        group.setUpdatedAt(LocalDateTime.now());
        group.setLoanLimitDefaultsUpdated(true);
        groups.put(group.getId(), group);
        persistToFirestore("groups", group.getId(), group);
        return group;
    }

    public Optional<Group> findGroupByGroupCode(String code) {
        ensureLoaded("groups");
        if (code == null) return Optional.empty();
        return groups.values().stream()
                .filter(g -> g.getGroupCode() != null && g.getGroupCode().equalsIgnoreCase(code))
                .filter(this::isVisibleGroup)
                .findFirst();
    }

    public List<User> findUsersByRole(Role role) {
        ensureLoaded("users");
        return users.values().stream()
                .filter(u -> u.getRole() == role)
                .sorted(Comparator.comparing(User::getUsername))
                .collect(Collectors.toList());
    }

    public List<User> getAllUsers() {
        ensureLoaded("users");
        return new ArrayList<>(users.values());
    }

    public synchronized String generateNextGroupCode() {
        ensureLoaded("groups");
        return RegistrationIdGenerator.nextGroupCode(groups.values());
    }

    public synchronized String generateNextGroupRegistrationId() {
        ensureLoaded("groups");
        return RegistrationIdGenerator.nextGroupRegistrationId(groups.values());
    }

    public synchronized String generateNextMemberRegistrationId() {
        return RegistrationIdGenerator.nextMemberRegistrationId(members.values());
    }

    /**
     * Registration numbers are human-facing numbers and are scoped to a
     * Bachat Gat. A member in every group can therefore start at 000001.
     */
    public synchronized String generateNextMemberRegistrationId(String groupId) {
        return RegistrationIdGenerator.nextMemberRegistrationId(groupId, this::getMembersByGroupId);
    }

    // ==========================================
    // MEMBER OPERATIONS
    // ==========================================
    public List<Member> getMembersByGroupId(String groupId) {
        ensureLoaded("members");
        return members.values().stream()
                .filter(m -> groupId == null || m.getGroupId().equals(groupId))
                .filter(this::isVisibleMember)
                .sorted(Comparator.comparing(Member::getMemberId))
                .collect(Collectors.toList());
    }

    /** Historical/reporting path; unlike normal member lists it retains archived members. */
    public List<Member> getMembersByGroupIdIncludingArchived(String groupId) {
        ensureLoaded("members");
        return members.values().stream()
                .filter(m -> groupId == null || groupId.equals(m.getGroupId()))
                .sorted(Comparator.comparing(Member::getMemberId, Comparator.nullsLast(String::compareTo)))
                .collect(Collectors.toList());
    }

    public Optional<Member> findMemberById(String id) {
        ensureLoaded("members");
        return Optional.ofNullable(members.get(id)).filter(this::isVisibleMember);
    }

    public Optional<Member> findMemberByIdIncludingArchived(String id) {
        ensureLoaded("members");
        return Optional.ofNullable(members.get(id));
    }

    public Member getMemberById(String idOrMemberId) {
        ensureLoaded("members");
        if (idOrMemberId == null) return null;
        Member m = members.get(idOrMemberId);
        if (m != null && !isVisibleMember(m)) return null;
        if (m != null) return m;
        return findMemberByMemberId(idOrMemberId).orElse(null);
    }

    public List<Member> getAllMembers() {
        ensureLoaded("members");
        return members.values().stream()
                .filter(this::isVisibleMember)
                .sorted(Comparator.comparing(Member::getFullName))
                .collect(Collectors.toList());
    }

    public boolean deleteMember(String id) {
        ensureLoaded("groups");
        Member m = members.remove(id);
        if (m != null) {
            Group group = groups.get(m.getGroupId());
            if (group != null) {
                long count = members.values().stream()
                        .filter(mem -> mem.getGroupId().equals(group.getId()) && mem.getStatus() == MemberStatus.ACTIVE)
                        .count();
                group.setActiveMembersCount((int) count);
                saveGroup(group);
            }
            return true;
        }
        return false;
    }

    public Optional<Member> findMemberByMemberId(String memberId) {
        ensureLoaded("members");
        return members.values().stream()
                .filter(m -> m.getMemberId().equalsIgnoreCase(memberId))
                .filter(this::isVisibleMember)
                .findFirst();
    }

    public Group archiveGroup(String id, String deletedBy) {
        Group group = findGroupByIdIncludingArchived(id)
                .orElseThrow(() -> new NoSuchElementException("Group not found with ID: " + id));
        group.setStatus("ARCHIVED");
        group.setDeletedAt(LocalDateTime.now());
        group.setDeletedBy(deletedBy);
        saveGroup(group);

        // A deactivated group must not leave active members in global member lists.
        ensureLoaded("members");
        for (Member member : members.values()) {
            if (id.equals(member.getGroupId()) && member.getStatus() != MemberStatus.ARCHIVED) {
                member.setStatus(MemberStatus.ARCHIVED);
                member.setDeletedAt(group.getDeletedAt());
                member.setDeletedBy(deletedBy);
                member.setArchivedWithGroup(true);
                saveMember(member);
            }
        }
        group.setActiveMembersCount(0);
        return saveGroup(group);
    }

    public Group restoreGroup(String id) {
        Group group = findGroupByIdIncludingArchived(id)
                .orElseThrow(() -> new NoSuchElementException("Group not found with ID: " + id));
        group.setStatus("ACTIVE");
        group.setDeletedAt(null);
        group.setDeletedBy(null);
        saveGroup(group);

        // Restore only members archived by the group archive operation. Members
        // archived manually before that operation remain archived.
        ensureLoaded("members");
        for (Member member : members.values()) {
            if (id.equals(member.getGroupId()) && member.isArchivedWithGroup()) {
                member.setStatus(MemberStatus.ACTIVE);
                member.setDeletedAt(null);
                member.setDeletedBy(null);
                member.setArchivedWithGroup(false);
                saveMember(member);
            }
        }
        return saveGroup(group);
    }

    public Member archiveMember(String idOrMemberId, String deletedBy) {
        Member member = findMemberByIdIncludingArchived(idOrMemberId)
                .or(() -> findMemberByMemberIdIncludingArchived(idOrMemberId))
                .orElseThrow(() -> new NoSuchElementException("Member not found with ID: " + idOrMemberId));
        member.setStatus(MemberStatus.ARCHIVED);
        member.setDeletedAt(LocalDateTime.now());
        member.setDeletedBy(deletedBy);
        member.setArchivedWithGroup(false);
        return saveMember(member);
    }

    public Member restoreMember(String idOrMemberId) {
        Member member = findMemberByIdIncludingArchived(idOrMemberId)
                .or(() -> findMemberByMemberIdIncludingArchived(idOrMemberId))
                .orElseThrow(() -> new NoSuchElementException("Member not found with ID: " + idOrMemberId));
        member.setStatus(MemberStatus.ACTIVE);
        member.setDeletedAt(null);
        member.setDeletedBy(null);
        member.setArchivedWithGroup(false);
        return saveMember(member);
    }

    public Optional<Member> findMemberByMemberIdIncludingArchived(String memberId) {
        ensureLoaded("members");
        return members.values().stream()
                .filter(m -> m.getMemberId() != null && m.getMemberId().equalsIgnoreCase(memberId))
                .findFirst();
    }

    private boolean isVisibleGroup(Group group) {
        return group != null && !isArchivedStatus(group.getStatus());
    }

    private boolean isVisibleMember(Member member) {
        return member != null
                && member.getStatus() != MemberStatus.ARCHIVED
                && member.getGroupId() != null
                && findGroupById(member.getGroupId()).isPresent();
    }

    private boolean isArchivedStatus(String status) {
        return "ARCHIVED".equalsIgnoreCase(status) || "DELETED".equalsIgnoreCase(status);
    }

    // ==========================================
    // MEMBER EXIT REFUND OPERATIONS
    // ==========================================
    public List<MemberRefund> getMemberRefundsByGroupId(String groupId) {
        ensureLoaded("memberRefunds");
        return memberRefunds.values().stream()
                .filter(r -> groupId == null || groupId.equals(r.getGroupId()))
                .sorted(Comparator.comparing(MemberRefund::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());
    }

    public List<MemberRefund> getMemberRefundsByMemberId(String memberId) {
        ensureLoaded("memberRefunds");
        return memberRefunds.values().stream()
                .filter(r -> memberId != null && memberId.equalsIgnoreCase(r.getMemberId()))
                .sorted(Comparator.comparing(MemberRefund::getCreatedAt, Comparator.nullsLast(Comparator.reverseOrder())))
                .collect(Collectors.toList());
    }

    public Optional<MemberRefund> findMemberRefundByMemberId(String memberId) {
        ensureLoaded("memberRefunds");
        return memberRefunds.values().stream()
                .filter(r -> memberId != null && memberId.equalsIgnoreCase(r.getMemberId())
                        && !"FAILED".equalsIgnoreCase(r.getStatus()))
                .findFirst();
    }

    /** Commits the exit, refund and ledger reservation as one write. */
    public synchronized MemberRefund reserveMemberRefund(Member original, MemberRefund refund, Transaction reservation,
            java.util.function.Supplier<BigDecimal> availableFunds) {
        ensureLoaded("groups");
        DocumentSnapshot memberVersion = null;
        DocumentSnapshot groupVersion = null;
        Member member;
        Group group;
        if (firestore == null) {
            member = members.get(original.getId());
            group = groups.get(original.getGroupId());
        } else {
            memberVersion = awaitLoanRead(firestore.collection("members").document(original.getId()).get());
            groupVersion = awaitLoanRead(firestore.collection("groups").document(original.getGroupId()).get());
            member = memberVersion.exists() ? fromSnapshot(memberVersion, Member.class, Member::setId) : null;
            group = groupVersion.exists() ? fromSnapshot(groupVersion, Group.class, FirestoreDataService::loadGroup) : null;
        }
        if (member == null || group == null || member.getStatus() != MemberStatus.ACTIVE
                || !original.getGroupId().equals(member.getGroupId())
                || !Objects.equals(original.getUpdatedAt(), member.getUpdatedAt())) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException(
                    "The member or group changed while preparing the refund. Refresh and retry.");
        }

        if (refund.getAmount().compareTo(availableFunds.get()) > 0) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException(
                    "The group does not currently have enough available funds to reserve this refund.");
        }

        String key = UUID.randomUUID().toString();
        refund.setId("refund-" + key);
        refund.setRefundId("REF-" + key.substring(0, 8).toUpperCase(Locale.ROOT));
        LocalDateTime now = LocalDateTime.now();
        refund.setUpdatedAt(now);
        BigDecimal groupSavings = aggregateAfter(group.getTotalSavingsBalance(), refund.getAmount().negate());
        int activeCount = Math.max(0, group.getActiveMembersCount() - 1);
        if (firestore != null) {
            var batch = firestore.batch();
            batch.update(memberVersion.getReference(), Map.of(
                    "status", MemberStatus.EXITED.name(), "totalSavingsBalance", 0,
                    "currentShareBalance", 0, "pendingSavings", 0,
                    "updatedAt", objectMapper.convertValue(now, Object.class)), loanVersion(memberVersion));
            batch.update(groupVersion.getReference(), Map.of("totalSavings", objectMapper.convertValue(groupSavings, Object.class),
                    "totalSavingsBalance", objectMapper.convertValue(groupSavings, Object.class),
                    "activeMembersCount", activeCount), loanVersion(groupVersion));
            batch.create(firestore.collection("transactions").document(reservation.getId()), loanDocument(reservation));
            batch.create(firestore.collection("memberRefunds").document(refund.getId()), loanDocument(refund));
            awaitLoanRead(batch.commit());
        }
        member.setTotalSavingsBalance(BigDecimal.ZERO);
        member.setCurrentShareBalance(BigDecimal.ZERO);
        member.setPendingSavings(BigDecimal.ZERO);
        member.setStatus(MemberStatus.EXITED);
        member.setUpdatedAt(now);
        group.setTotalSavingsBalance(groupSavings);
        group.setActiveMembersCount(activeCount);
        members.put(member.getId(), member);
        groups.put(group.getId(), group);
        transactions.put(reservation.getId(), reservation);
        memberRefunds.put(refund.getId(), refund);
        return refund;
    }

    public MemberRefund saveMemberRefund(MemberRefund refund) {
        if (refund.getId() == null) refund.setId("refund-" + UUID.randomUUID().toString().substring(0, 8));
        if (refund.getRefundId() == null) refund.setRefundId("REF-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        refund.setUpdatedAt(LocalDateTime.now());
        memberRefunds.put(refund.getId(), refund);
        persistToFirestore("memberRefunds", refund.getId(), refund);
        return refund;
    }

    public Member saveMember(Member member) {
        ensureLoaded("groups");
        if (member.getId() == null) {
            member.setId("mem-" + UUID.randomUUID().toString().substring(0, 8));
        }
        member.setUpdatedAt(LocalDateTime.now());
        members.put(member.getId(), member);
        persistToFirestore("members", member.getId(), member);

        // Update group active member count
        Group group = groups.get(member.getGroupId());
        if (group != null) {
            long count = members.values().stream()
                    .filter(m -> m.getGroupId().equals(group.getId()) && m.getStatus() == MemberStatus.ACTIVE)
                    .count();
            group.setActiveMembersCount((int) count);
            saveGroup(group);
        }
        return member;
    }

    // ==========================================
    // COLLECTION OPERATIONS
    // ==========================================
    public List<CollectionRecord> getCollectionsByGroupId(String groupId) {
        ensureLoaded("collections");
        return collections.values().stream()
                .filter(c -> groupId == null || c.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(CollectionRecord::getYear).reversed()
                        .thenComparing(CollectionRecord::getMonth).reversed())
                .collect(Collectors.toList());
    }

    public List<CollectionRecord> getCollectionsByMemberId(String memberId) {
        ensureLoaded("collections");
        return collections.values().stream()
                .filter(c -> c.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(CollectionRecord::getYear).reversed()
                        .thenComparing(CollectionRecord::getMonth).reversed())
                .collect(Collectors.toList());
    }

    public Optional<CollectionRecord> findCollectionByBusinessKey(String businessKey) {
        ensureLoaded("collections");
        CollectionRecord record = collections.get(businessKey);
        if (record == null) {
            record = collections.values().stream().filter(c -> businessKey.equals(c.getBusinessKey()))
                    .findFirst().orElse(null);
        }
        return Optional.ofNullable(record).filter(c -> c.getStatus() != CollectionStatus.VOID_PRE_START);
    }

    /** Create a deterministic monthly record without overwriting another instance's record or payment. */
    public synchronized boolean createMonthlyCollection(CollectionRecord record) {
        if (findCollectionByBusinessKey(record.getBusinessKey()).isPresent()) return false;
        if (firestore == null) {
            saveCollection(record);
            return true;
        }
        var document = firestore.collection("collections").document(record.getId());
        try {
            boolean created = firestore.runTransaction(tx -> {
                var snapshot = tx.get(document).get();
                if (snapshot.exists() && !CollectionStatus.VOID_PRE_START.name().equals(snapshot.getString("status"))) {
                    return false;
                }
                tx.set(document, objectMapper.convertValue(record, new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
                return true;
            }).get();
            if (created) {
                collections.put(record.getId(), record);
            } else {
                var snapshot = document.get().get();
                if (snapshot.exists()) {
                    CollectionRecord existing = objectMapper.convertValue(snapshot.getData(), CollectionRecord.class);
                    existing.setId(snapshot.getId());
                    collections.put(existing.getId(), existing);
                }
            }
            return created;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while generating monthly Bachat.", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IllegalStateException("Could not generate monthly Bachat.", ex);
        }
    }

    /** Persist the correction only if the authoritative document still has no payment evidence. */
    public synchronized boolean voidPreStartCollection(CollectionRecord record) {
        if (!record.canVoidPreStart()) return false;
        if (firestore != null) {
            var document = firestore.collection("collections").document(record.getId());
            try {
                boolean updated = firestore.runTransaction(tx -> {
                    var snapshot = tx.get(document).get();
                    if (!snapshot.exists()) return false;
                    CollectionRecord current = objectMapper.convertValue(snapshot.getData(), CollectionRecord.class);
                    if (!current.canVoidPreStart()) return false;
                    tx.update(document, Map.of("status", CollectionStatus.VOID_PRE_START.name(),
                            "expectedAmount", 0, "pendingAmount", 0, "lateFeeAmount", 0, "daysLate", 0));
                    return true;
                }).get();
                if (!updated) return false;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while correcting a pre-start collection.", ex);
            } catch (java.util.concurrent.ExecutionException ex) {
                throw new IllegalStateException("Could not correct a pre-start collection.", ex);
            }
        }
        record.setStatus(CollectionStatus.VOID_PRE_START);
        record.setExpectedAmount(BigDecimal.ZERO);
        record.setPendingAmount(BigDecimal.ZERO);
        record.setLateFeeAmount(BigDecimal.ZERO);
        record.setDaysLate(0);
        return true;
    }

    public CollectionRecord saveCollection(CollectionRecord record) {
        if (record.getId() == null) {
            record.setId(record.getBusinessKey());
        }
        record.setUpdatedAt(LocalDateTime.now());
        collections.put(record.getId(), record);
        persistToFirestore("collections", record.getId(), record);
        return record;
    }

    // ==========================================
    // LOAN APPLICATION OPERATIONS
    // ==========================================
    public List<LoanApplication> getLoanApplicationsByGroupId(String groupId) {
        if (firestore != null && groupId != null) {
            return awaitLoanRead(firestore.collection("loanApplications").whereEqualTo("groupId", groupId).get())
                    .getDocuments().stream().map(snapshot -> fromSnapshot(snapshot, LoanApplication.class, LoanApplication::setId))
                    .sorted(Comparator.comparing(LoanApplication::getCreatedAt).reversed()).toList();
        }
        ensureLoaded("loanApplications");
        return loanApplications.values().stream()
                .filter(la -> groupId == null || la.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(LoanApplication::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public List<LoanApplication> getLoanApplicationsByMemberId(String memberId) {
        if (firestore != null) {
            return awaitLoanRead(firestore.collection("loanApplications").whereEqualTo("memberId", memberId).get())
                    .getDocuments().stream().map(snapshot -> fromSnapshot(snapshot, LoanApplication.class, LoanApplication::setId))
                    .sorted(Comparator.comparing(LoanApplication::getCreatedAt).reversed()).toList();
        }
        ensureLoaded("loanApplications");
        return loanApplications.values().stream()
                .filter(la -> la.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(LoanApplication::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public Optional<LoanApplication> findLoanApplicationById(String id) {
        if (firestore != null) {
            var snapshot = awaitLoanRead(firestore.collection("loanApplications").document(id).get());
            if (!snapshot.exists()) return Optional.empty();
            return Optional.of(fromSnapshot(snapshot, LoanApplication.class, LoanApplication::setId));
        }
        ensureLoaded("loanApplications");
        return Optional.ofNullable(loanApplications.get(id));
    }

    public LoanApplication saveLoanApplication(LoanApplication app) {
        if (app.getId() == null) {
            app.setId("la-" + UUID.randomUUID().toString().substring(0, 8));
        }
        app.setUpdatedAt(LocalDateTime.now());
        loanApplications.put(app.getId(), app);
        persistToFirestore("loanApplications", app.getId(), app);
        return app;
    }

    // ==========================================
    // LOAN OPERATIONS
    // ==========================================
    public List<Loan> getLoansByGroupId(String groupId) {
        ensureLoaded("loans");
        return uniqueLoans().stream()
                .filter(l -> groupId == null || l.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(Loan::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public Optional<Loan> findLoanById(String id) {
        ensureLoaded("loans");
        if (id == null || id.isBlank()) return Optional.empty();
        Loan l = loans.get(id);
        if (l != null) return Optional.of(l);
        return loans.values().stream()
                .filter(loan -> id.equalsIgnoreCase(loan.getId()) || id.equalsIgnoreCase(loan.getLoanId()))
                .findFirst();
    }

    public Optional<Loan> findLoanByLoanId(String loanId) {
        ensureLoaded("loans");
        return findLoanById(loanId);
    }

    public Optional<Loan> findActiveLoanByMemberId(String memberId) {
        ensureLoaded("loans");
        return uniqueLoans().stream()
                .filter(l -> l.getMemberId().equalsIgnoreCase(memberId) && 
                        (l.getStatus() == LoanStatus.ACTIVE || l.getStatus() == LoanStatus.PARTIALLY_PAID || l.getStatus() == LoanStatus.OVERDUE))
                .findFirst();
    }

    public List<Loan> getLoansByMemberId(String memberId) {
        ensureLoaded("loans");
        return uniqueLoans().stream()
                .filter(l -> l.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(Loan::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    /**
     * A loan is indexed by both its Firestore/internal id and its human-facing
     * loan number.  List queries must collapse those aliases or summaries and
     * tables will double-count one disbursement.
     */
    private Collection<Loan> uniqueLoans() {
        return loans.values().stream()
                .filter(Objects::nonNull)
                .collect(Collectors.toMap(
                        loan -> loan.getId() != null ? loan.getId() : loan.getLoanId(),
                        loan -> loan,
                        (first, duplicate) -> first,
                        LinkedHashMap::new))
                .values();
    }

    public Loan saveLoan(Loan loan) {
        if (loan.getId() == null) {
            loan.setId("loan-" + UUID.randomUUID().toString().substring(0, 8));
        }
        loan.setUpdatedAt(LocalDateTime.now());
        loans.put(loan.getId(), loan);
        if (loan.getLoanId() != null) {
            loans.put(loan.getLoanId(), loan);
        }
        persistToFirestore("loans", loan.getId(), loan);
        return loan;
    }

    public List<LoanRepaymentSchedule> getLoanSchedule(String loanId) {
        if (loanId == null) return new ArrayList<>();
        refreshLoanSchedule(loanId);
        List<LoanRepaymentSchedule> s = loanSchedules.get(loanId);
        if (s != null && !s.isEmpty()) {
            Optional<Loan> storedLoan = findLoanById(loanId);
            if (storedLoan.isPresent() && !"FLAT".equalsIgnoreCase(storedLoan.get().getInterestType())) {
                Loan l = storedLoan.get();
                if (CustomizeLoanCalculator.appliesTo(l) && l.getStatus() == LoanStatus.CLOSED && l.getReplacementLoanId() == null) {
                    List<LoanRepaymentSchedule> history = objectMapper.convertValue(s, new TypeReference<>() {});
                    for (LoanRepaymentSchedule row : history) {
                        if (row.getStatus() == RepaymentStatus.PAID) continue;
                        row.setStatus(RepaymentStatus.SETTLED);
                        row.setOutstandingAmount(BigDecimal.ZERO);
                        row.setPendingPrincipal(BigDecimal.ZERO);
                        row.setPendingInterest(BigDecimal.ZERO);
                        row.setRemainingPendingPrincipal(BigDecimal.ZERO);
                        row.setRemainingPendingInterest(BigDecimal.ZERO);
                    }
                    return history;
                }
                if (l.getReplacementLoanId() != null || l.getStatus() == LoanStatus.CLOSED || l.isForeclosurePaymentStarted()) return s;
                if (l.getStartDate() != null) l = objectMapper.convertValue(l, Loan.class);
                LocalDate asOf = l.getStartDate() == null ? LocalDate.now() : LoanScheduleCalculatorSupport.today();
                List<LoanRepaymentSchedule> recalculated = LoanScheduleCalculatorSupport.rebuild(l, s, asOf);
                reconcileReducingLoanSummary(l, recalculated);
                if (LoanScheduleCalculatorSupport.isServicing(l) || l.getStatus() == LoanStatus.COMPLETED) {
                    applyLoanPenalties(l, recalculated, asOf);
                }
                if (l.getStartDate() != null) return recalculated;
                loanSchedules.put(l.getId(), recalculated);
                if (l.getLoanId() != null) loanSchedules.put(l.getLoanId(), recalculated);
                return recalculated;
            }
            if (storedLoan.isPresent() && !storedLoan.get().isForeclosurePaymentStarted()
                    && storedLoan.get().getReplacementLoanId() == null) {
                Loan loan = objectMapper.convertValue(storedLoan.get(), Loan.class);
                List<LoanRepaymentSchedule> rows = objectMapper.convertValue(s, new TypeReference<>() {});
                if (LoanScheduleCalculatorSupport.isServicing(loan) || loan.getStatus() == LoanStatus.COMPLETED) {
                    applyLoanPenalties(loan, rows, LoanScheduleCalculatorSupport.today());
                }
                return rows;
            }
            return s;
        }
        Optional<Loan> loanOpt = findLoanById(loanId);
        if (loanOpt.isPresent()) {
            Loan l = loanOpt.get();
            if (l.getStatus() == LoanStatus.CLOSED) return List.of();
            if (loanSchedules.containsKey(l.getId()) && !loanSchedules.get(l.getId()).isEmpty()) {
                return loanSchedules.get(l.getId());
            }
            if (l.getLoanId() != null && loanSchedules.containsKey(l.getLoanId()) && !loanSchedules.get(l.getLoanId()).isEmpty()) {
                return loanSchedules.get(l.getLoanId());
            }

            if (!"FLAT".equalsIgnoreCase(l.getInterestType())) {
                return getLoanScheduleForSettlement(beginLoanPayment(l), LoanScheduleCalculatorSupport.today());
            }

            // Auto-generate the schedule on the fly using the loan's selected
            // interest type. Older seeded/persisted loans may not have a
            // stored schedule, so ignoring FLAT here would make the detail
            // page disagree with the loan's totalInterest value.
            BigDecimal principal = l.getPrincipalAmount() != null ? l.getPrincipalAmount() : BigDecimal.ZERO;
            BigDecimal rate = l.getInterestRate() != null ? l.getInterestRate() : BigDecimal.valueOf(12.0);
            if (CustomizeLoanCalculator.appliesTo(l)) return getLoanScheduleForSettlement(beginLoanPayment(l), LoanScheduleCalculatorSupport.today());
            int duration = l.getDurationMonths() > 0 ? l.getDurationMonths() : 12;
            LocalDate startDate = l.getDisbursementDate() != null ? l.getDisbursementDate() : LocalDate.now();
            boolean flatInterest = "FLAT".equalsIgnoreCase(l.getInterestType());
            List<LoanRepaymentSchedule> generated = flatInterest
                    ? generateFlatSchedule(principal, annualRateForFlatSchedule(l), duration, startDate, l.getTotalInterest(), l.getMonthlyInstallment())
                    : com.bachatgat.util.FinancialCalculator.generateReducingScheduleWithPayments(principal, rate,
                            "MONTHLY".equalsIgnoreCase(l.getInterestRateBasis()), duration, startDate, new ArrayList<>());

            if (!flatInterest) {
                reconcileReducingLoanSummary(l, generated);
                loanSchedules.put(l.getId(), generated);
                if (l.getLoanId() != null) loanSchedules.put(l.getLoanId(), generated);
                return generated;
            }

            // Reconcile status and reducing balances strictly based on actual payments
            BigDecimal runningPrincipal = principal.setScale(0, java.math.RoundingMode.HALF_UP);
            BigDecimal remainingPaid = l.getTotalPaid() != null ? l.getTotalPaid() : BigDecimal.ZERO;
            boolean isMonthlyRate = "MONTHLY".equalsIgnoreCase(l.getInterestRateBasis());
            BigDecimal monthlyRateFactor = isMonthlyRate
                    ? rate.divide(BigDecimal.valueOf(100), 8, java.math.RoundingMode.HALF_UP)
                    : rate.divide(BigDecimal.valueOf(1200), 8, java.math.RoundingMode.HALF_UP);
            BigDecimal defaultMonthlyPrincipal = duration > 0 ? principal.divide(BigDecimal.valueOf(duration), 0, java.math.RoundingMode.DOWN) : BigDecimal.ZERO;

            for (int i = 0; i < generated.size(); i++) {
                LoanRepaymentSchedule item = generated.get(i);
                item.setOpeningPrincipal(runningPrincipal);
                BigDecimal interest;
                BigDecimal targetPrincipal;
                BigDecimal emi;
                if (flatInterest) {
                    interest = item.getInterestAmount() != null ? item.getInterestAmount() : BigDecimal.ZERO;
                    targetPrincipal = item.getPrincipalAmount() != null ? item.getPrincipalAmount() : BigDecimal.ZERO;
                    emi = item.getEmiAmount() != null ? item.getEmiAmount() : targetPrincipal.add(interest);
                } else {
                    interest = runningPrincipal.multiply(monthlyRateFactor).setScale(0, java.math.RoundingMode.HALF_UP);
                    targetPrincipal = (i == generated.size() - 1)
                            ? runningPrincipal
                            : defaultMonthlyPrincipal.min(runningPrincipal);
                    emi = targetPrincipal.add(interest);
                    item.setInterestAmount(interest);
                    item.setPrincipalAmount(targetPrincipal);
                    item.setEmiAmount(emi);
                    item.setTotalDue(emi);
                }

                if (remainingPaid.compareTo(BigDecimal.ZERO) > 0) {
                    if (remainingPaid.compareTo(emi) >= 0) {
                        item.setPaidAmount(emi);
                        item.setStatus(com.bachatgat.model.RepaymentStatus.PAID);
                        item.setOutstandingAmount(BigDecimal.ZERO);
                        remainingPaid = remainingPaid.subtract(emi);
                        runningPrincipal = runningPrincipal.subtract(targetPrincipal).max(BigDecimal.ZERO);
                        item.setClosingPrincipal(runningPrincipal);
                    } else {
                        // Partial payment on this installment
                        BigDecimal paid = remainingPaid;
                        item.setPaidAmount(paid);
                        item.setOutstandingAmount(emi.subtract(paid));
                        item.setStatus(com.bachatgat.model.RepaymentStatus.PARTIAL);
                        remainingPaid = BigDecimal.ZERO;

                        // Paid amount covers interest first, remaining portion covers principal
                        BigDecimal interestPaid = paid.min(interest);
                        BigDecimal principalPaid = paid.subtract(interestPaid).max(BigDecimal.ZERO);
                        runningPrincipal = runningPrincipal.subtract(principalPaid).max(BigDecimal.ZERO);
                        item.setClosingPrincipal(runningPrincipal);
                    }
                } else {
                    // Future upcoming installment
                    item.setPaidAmount(BigDecimal.ZERO);
                    item.setOutstandingAmount(emi);
                    item.setStatus(com.bachatgat.model.RepaymentStatus.UPCOMING);
                    runningPrincipal = runningPrincipal.subtract(targetPrincipal).max(BigDecimal.ZERO);
                    item.setClosingPrincipal(runningPrincipal);
                }
            }

            loanSchedules.put(l.getId(), generated);
            if (l.getLoanId() != null) {
                loanSchedules.put(l.getLoanId(), generated);
            }
            applyLoanPenalties(objectMapper.convertValue(l, Loan.class), generated, LoanScheduleCalculatorSupport.today());
            return generated;
        }
        return new ArrayList<>();
    }

    public Member getMemberForLending(String memberId, String groupId) {
        if (firestore == null) {
            return findMemberByMemberId(memberId).filter(member -> groupId == null || groupId.equals(member.getGroupId()))
                    .orElseThrow(() -> new com.bachatgat.exception.ResourceNotFoundException("Member not found: " + memberId));
        }
        var query = firestore.collection("members").whereEqualTo("memberId", memberId);
        if (groupId != null) query = query.whereEqualTo("groupId", groupId);
        return awaitLoanRead(query.get()).getDocuments().stream()
                .map(snapshot -> fromSnapshot(snapshot, Member.class, Member::setId))
                .filter(this::isVisibleMember)
                .findFirst()
                .orElseThrow(() -> new com.bachatgat.exception.ResourceNotFoundException("Member not found: " + memberId));
    }

    public Group getGroupForLending(String groupId) {
        Group group = findGroupById(groupId)
                .orElseThrow(() -> new com.bachatgat.exception.ResourceNotFoundException("Group not found: " + groupId));
        if (firestore == null) return group;
        return fromSnapshot(awaitLoanRead(firestore.collection("groups").document(groupId).get()),
                Group.class, FirestoreDataService::loadGroup);
    }

    public List<Transaction> getGroupTransactionsForLending(String groupId) {
        if (firestore == null) return getTransactionsByGroupId(groupId);
        return awaitLoanRead(firestore.collection("transactions").whereEqualTo("groupId", groupId).get())
                .getDocuments().stream().map(snapshot -> fromSnapshot(snapshot, Transaction.class, Transaction::setId)).toList();
    }

    public List<Loan> getGroupLoansForLending(String groupId) {
        if (firestore == null || groupId == null) return getLoansByGroupId(groupId);
        return awaitLoanRead(firestore.collection("loans").whereEqualTo("groupId", groupId).get())
                .getDocuments().stream().map(snapshot -> fromSnapshot(snapshot, Loan.class, Loan::setId))
                .sorted(Comparator.comparing(Loan::getCreatedAt).reversed()).toList();
    }

    private <T> T fromSnapshot(DocumentSnapshot snapshot, Class<T> type, BiConsumer<T, String> idSetter) {
        if (!snapshot.exists()) {
            throw new com.bachatgat.exception.ResourceNotFoundException("Record not found: " + snapshot.getId());
        }
        T value = objectMapper.convertValue(snapshot.getData(), type);
        idSetter.accept(value, snapshot.getId());
        return value;
    }

    private <T> T awaitLoanRead(java.util.concurrent.Future<T> future) {
        try {
            return future.get();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Loan operation was interrupted.", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IllegalStateException("Could not complete the loan operation. Refresh before retrying.", ex);
        }
    }

    public void updateMemberLoanCapacity(Member member, BigDecimal capacity, AuditLog audit) {
        if (firestore != null) {
            var batch = firestore.batch();
            var snapshot = awaitLoanRead(firestore.collection("members").document(member.getId()).get());
            Member latest = fromSnapshot(snapshot, Member.class, Member::setId);
            audit.setOldValue(String.valueOf(latest.getLoanCapacity()));
            var update = new HashMap<String, Object>();
            update.put("loanCapacity", capacity == null ? null : capacity.doubleValue());
            batch.update(snapshot.getReference(), update, loanVersion(snapshot));
            batch.create(firestore.collection("auditLogs").document(audit.getId()), loanDocument(audit));
            awaitLoanRead(batch.commit());
        }
        member.setLoanCapacity(capacity);
        members.computeIfPresent(member.getId(), (id, cached) -> {
            cached.setLoanCapacity(capacity);
            return cached;
        });
        auditLogs.put(audit.getId(), audit);
    }

    public record LoanApprovalState(LoanApplication application, Member member, Group group,
                                    DocumentSnapshot applicationVersion, DocumentSnapshot memberVersion,
                                    DocumentSnapshot groupVersion) {}

    public LoanApprovalState beginLoanApproval(LoanApplication application) {
        Member member = getMemberForLending(application.getMemberId(), application.getGroupId());
        Group group = getGroupForLending(application.getGroupId());
        if (firestore == null) return new LoanApprovalState(objectMapper.convertValue(application, LoanApplication.class),
                member, group, null, null, null);
        var appVersion = awaitLoanRead(firestore.collection("loanApplications").document(application.getId()).get());
        var groupVersion = awaitLoanRead(firestore.collection("groups").document(group.getId()).get());
        var memberVersion = awaitLoanRead(firestore.collection("members").document(member.getId()).get());
        return new LoanApprovalState(fromSnapshot(appVersion, LoanApplication.class, LoanApplication::setId),
                fromSnapshot(memberVersion, Member.class, Member::setId),
                fromSnapshot(groupVersion, Group.class, FirestoreDataService::loadGroup),
                appVersion, memberVersion, groupVersion);
    }

    public synchronized void confirmLoanApproval(LoanApprovalState approval, Loan loan,
            List<LoanRepaymentSchedule> rows, LoanPaymentState source, List<LoanRepaymentSchedule> sourceSchedule,
            List<Transaction> entries, AuditLog audit, BigDecimal groupDelta, BigDecimal memberOutstanding) {
        LoanApplication application = approval.application();
        Group group = approval.group();
        Member member = approval.member();
        if (firestore != null) {
            var batch = firestore.batch();
            batch.update(approval.applicationVersion().getReference(), loanDocument(application), loanVersion(approval.applicationVersion()));
            var groupUpdate = new HashMap<String, Object>();
            groupUpdate.put("updatedAt", loanDocument(loan).get("updatedAt"));
            var memberUpdate = new HashMap<String, Object>();
            memberUpdate.put("updatedAt", loanDocument(loan).get("updatedAt"));
            if (memberOutstanding != null) {
                groupUpdate.put("totalLoanOutstanding", Objects.requireNonNullElse(group.getTotalLoanOutstanding(), BigDecimal.ZERO).add(groupDelta).max(BigDecimal.ZERO));
                memberUpdate.put("activeLoanId", loan.getLoanId());
                memberUpdate.put("currentLoanOutstanding", memberOutstanding);
            }
            batch.update(approval.groupVersion().getReference(), groupUpdate, loanVersion(approval.groupVersion()));
            batch.update(approval.memberVersion().getReference(), memberUpdate, loanVersion(approval.memberVersion()));
            batch.create(firestore.collection("loans").document(loan.getId()), loanDocument(loan));
            batch.create(firestore.collection("loanSchedules").document(loan.getId()), loanScheduleDocument(loan, rows));
            if (source != null) {
                var closed = source.loan();
                batch.update(source.loanVersion().getReference(), loanDocument(closed), loanVersion(source.loanVersion()));
                var snapshot = source.scheduleVersion();
                var schedule = loanScheduleDocument(closed, sourceSchedule);
                if (snapshot.exists()) batch.update(snapshot.getReference(), schedule, loanVersion(snapshot));
                else batch.create(snapshot.getReference(), schedule);
            }
            for (Transaction entry : entries) {
                batch.create(firestore.collection("transactions").document(entry.getId()), loanDocument(entry));
            }
            batch.create(firestore.collection("auditLogs").document(audit.getId()), loanDocument(audit));
            awaitLoanRead(batch.commit());
        } else {
            if (loanApplications.get(application.getId()).getStatus() != LoanApplicationStatus.PENDING) {
                throw new com.bachatgat.exception.InvalidFinancialOperationException("Application has already been reviewed.");
            }
            if (source != null) verifyInMemoryLoanVersion(source);
        }
        loanApplications.put(application.getId(), application);
        cacheApprovedLoan(loan, rows);
        if (source != null) cacheApprovedLoan(source.loan(), sourceSchedule);
        entries.forEach(entry -> transactions.put(entry.getId(), entry));
        auditLogs.put(audit.getId(), audit);
        if (memberOutstanding != null) {
            member.setActiveLoanId(loan.getLoanId());
            member.setCurrentLoanOutstanding(memberOutstanding);
            group.setTotalLoanOutstanding(Objects.requireNonNullElse(group.getTotalLoanOutstanding(), BigDecimal.ZERO).add(groupDelta).max(BigDecimal.ZERO));
            members.put(member.getId(), member);
            groups.put(group.getId(), group);
        }
    }

    public synchronized LoanApplication rejectLoanApplication(LoanApprovalState state, AuditLog audit) {
        var app = state.application();
        if (firestore != null) {
            var batch = firestore.batch();
            batch.update(state.applicationVersion().getReference(), loanDocument(app), loanVersion(state.applicationVersion()));
            batch.create(firestore.collection("auditLogs").document(audit.getId()), loanDocument(audit));
            awaitLoanRead(batch.commit());
        } else if (loanApplications.get(app.getId()).getStatus() != LoanApplicationStatus.PENDING) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException("Application has already been reviewed.");
        }
        loanApplications.put(app.getId(), app);
        auditLogs.put(audit.getId(), audit);
        return app;
    }

    private void cacheApprovedLoan(Loan loan, List<LoanRepaymentSchedule> rows) {
        loans.put(loan.getId(), loan);
        loanSchedules.put(loan.getId(), rows);
        if (loan.getLoanId() != null) {
            loans.put(loan.getLoanId(), loan);
            loanSchedules.put(loan.getLoanId(), rows);
        }
    }

    private Map<String, Object> loanDocument(Object value) {
        return objectMapper.convertValue(value, new TypeReference<Map<String, Object>>() {});
    }

    private Map<String, Object> loanScheduleDocument(Loan loan, List<LoanRepaymentSchedule> schedule) {
        return Map.of("loanId", loan.getId(), "schedule",
                objectMapper.convertValue(schedule, new TypeReference<List<Map<String, Object>>>() {}));
    }

    private com.google.cloud.firestore.Precondition loanVersion(DocumentSnapshot snapshot) {
        return com.google.cloud.firestore.Precondition.updatedAt(snapshot.getUpdateTime());
    }

    private void refreshLoanSchedule(String loanId) {
        if (firestore == null) return;
        Optional<Loan> storedLoan = findLoanById(loanId);
        String documentId = storedLoan.map(Loan::getId).orElse(loanId);
        String legacyId = storedLoan.map(Loan::getLoanId).orElse(loanId);
        try {
            var collection = firestore.collection("loanSchedules");
            Object schedule = collection.document(documentId).get().get().get("schedule");
            if (schedule == null && !documentId.equals(legacyId)) {
                schedule = collection.document(legacyId).get().get().get("schedule");
            }
            if (schedule == null) return;
            List<LoanRepaymentSchedule> rows = objectMapper.convertValue(
                    schedule, new TypeReference<List<LoanRepaymentSchedule>>() {});
            loanSchedules.put(loanId, rows);
            loanSchedules.put(documentId, rows);
            loanSchedules.put(legacyId, rows);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while loading a Firestore loan schedule.", ex);
        } catch (Exception ex) {
            throw new IllegalStateException("Could not load a Firestore loan schedule.", ex);
        }
    }

    private void reconcileReducingLoanSummary(Loan loan, List<LoanRepaymentSchedule> schedule) {
        LoanScheduleCalculatorSupport.reconcileReducingLoanSummary(loan, schedule);
    }

    private static BigDecimal annualRateForFlatSchedule(Loan loan) {
        BigDecimal rate = loan.getInterestRate();
        if (rate == null) return BigDecimal.valueOf(12);
        return "MONTHLY".equalsIgnoreCase(loan.getInterestRateBasis()) ? rate.multiply(BigDecimal.valueOf(12)) : rate;
    }

    private List<LoanRepaymentSchedule> generateFlatSchedule(
            BigDecimal principal,
            BigDecimal rate,
            int duration,
            LocalDate startDate,
            BigDecimal storedTotalInterest,
            BigDecimal storedMonthlyInstallment) {
        return LoanScheduleCalculatorSupport.generateFlatSchedule(
                principal, rate, duration, startDate, storedTotalInterest, storedMonthlyInstallment);
    }

    public Map<String, RepaymentStatus> getInstallmentStatuses(List<Loan> groupLoans, java.time.YearMonth period) {
        List<Loan> servicing = groupLoans.stream().filter(LoanScheduleCalculatorSupport::isServicing)
                .filter(loan -> loan.getFirstEmiDueDate() == null || !loan.getFirstEmiDueDate().isAfter(period.atEndOfMonth()))
                .toList();
        Map<String, Object> schedules = new HashMap<>();
        if (firestore != null && !servicing.isEmpty()) {
            var collection = firestore.collection("loanSchedules");
            var references = servicing.stream().map(loan -> collection.document(loan.getId()))
                    .toArray(com.google.cloud.firestore.DocumentReference[]::new);
            for (var document : awaitLoanRead(firestore.getAll(references))) {
                if (document.exists()) schedules.put(document.getId(), document.get("schedule"));
            }
        }
        Map<String, RepaymentStatus> statuses = new HashMap<>();
        LocalDate today = LoanScheduleCalculatorSupport.today();
        for (Loan loan : servicing) {
            Object stored = schedules.get(loan.getId());
            List<LoanRepaymentSchedule> rows = stored == null ? getLoanSchedule(loan.getId())
                    : objectMapper.convertValue(stored, new TypeReference<List<LoanRepaymentSchedule>>() {});
            RepaymentStatus status = LoanScheduleCalculatorSupport.installmentStatus(rows, period, today);
            if (status != null) statuses.put(loan.getId(), status);
        }
        return statuses;
    }

    public Loan getCurrentLoanView(Loan cached) {
        var state = beginLoanPayment(cached);
        Loan loan = state.loan();
        if (firestore != null) {
            loans.put(loan.getId(), loan);
            if (loan.getLoanId() != null) loans.put(loan.getLoanId(), loan);
        }
        if (loan.isForeclosurePaymentStarted() || !LoanScheduleCalculatorSupport.isServicing(loan)) return loan;
        // Keep the persisted balances used for write deltas separate from the read-only projection.
        Loan view = objectMapper.convertValue(loan, Loan.class);
        var projection = new LoanPaymentState(view, state.loanVersion(), state.scheduleVersion(),
                state.originalUpdate(), state.originalOutstanding());
        LocalDate today = LoanScheduleCalculatorSupport.today();
        var rows = getLoanScheduleForPayment(projection, today);
        view.setInstallmentStatus(LoanScheduleCalculatorSupport.installmentStatus(rows, java.time.YearMonth.from(today), today));
        int overdue = LoanScheduleCalculatorSupport.overdueInstallments(rows, today, 0);
        view.setOverdueInstallments(overdue);
        if (overdue > 0) view.setStatus(LoanStatus.OVERDUE);
        return view;
    }

    public List<LoanRepaymentSchedule> getLoanScheduleForSettlement(LoanPaymentState state, LocalDate asOf) {
        var calculation = new LoanPaymentState(objectMapper.convertValue(state.loan(), Loan.class), state.loanVersion(),
                state.scheduleVersion(), state.originalUpdate(), state.originalOutstanding());
        return getLoanScheduleForPayment(calculation, asOf);
    }

    public List<LoanRepaymentSchedule> getLoanScheduleForPayment(LoanPaymentState state, LocalDate asOf) {
        Loan loan = state.loan();
        DocumentSnapshot version = state.scheduleVersion();
        Object stored = version == null ? loanSchedules.get(loan.getId()) : version.get("schedule");
        if (stored == null && loan.getLoanId() != null && !loan.getId().equals(loan.getLoanId())) {
            stored = firestore == null ? loanSchedules.get(loan.getLoanId())
                    : awaitLoanRead(firestore.collection("loanSchedules").document(loan.getLoanId()).get()).get("schedule");
        }
        List<LoanRepaymentSchedule> rows;
        if (stored != null) {
            rows = objectMapper.convertValue(stored, new TypeReference<>() {});
        } else if ("FLAT".equalsIgnoreCase(loan.getInterestType())) {
            LocalDate start = loan.getStartDate() != null ? loan.getStartDate() : loan.getDisbursementDate();
            rows = generateFlatSchedule(loan.getPrincipalAmount(), annualRateForFlatSchedule(loan), Math.max(1, loan.getDurationMonths()),
                    start == null ? asOf : start, loan.isActual365FirstInstallment() ? null : loan.getTotalInterest(),
                    loan.isActual365FirstInstallment() ? null : loan.getMonthlyInstallment());
            if (loan.isActual365FirstInstallment() && loan.getFirstEmiDueDate() != null) {
                rows.forEach(row -> row.setDueDate(FinancialCalculator.monthlyDueDate(
                        loan.getFirstEmiDueDate(), loan.getEmiDueDay(), row.getInstallmentNo() - 1)));
            }
        } else {
            rows = List.of();
        }
        if (!CustomizeLoanCalculator.appliesTo(loan) && (stored == null || rows.isEmpty())) {
            rows = legacyPayments(loan, rows, asOf);
        }
        if (CustomizeLoanCalculator.appliesTo(loan) && rows.isEmpty() && loan.getTotalPaid().signum() > 0) {
            throw new IllegalStateException("The CUSTOMIZE payment schedule is missing for a loan with recorded repayments.");
        }
        rows = LoanScheduleCalculatorSupport.rebuild(loan, rows, asOf);
        if (!"FLAT".equalsIgnoreCase(loan.getInterestType())) reconcileReducingLoanSummary(loan, rows);
        applyLoanPenalties(loan, rows, asOf);
        return rows;
    }

    // Older loans can have verified component totals without individual installment receipts.
    private List<LoanRepaymentSchedule> legacyPayments(Loan loan, List<LoanRepaymentSchedule> rows, LocalDate asOf) {
        BigDecimal principal = Objects.requireNonNullElse(loan.getPrincipalPaid(), BigDecimal.ZERO);
        BigDecimal interest = Objects.requireNonNullElse(loan.getInterestPaid(), BigDecimal.ZERO);
        if (principal.add(interest).signum() == 0) return rows;
        if (rows.isEmpty()) rows = LoanScheduleCalculatorSupport.rebuild(loan, rows, asOf);
        BigDecimal opening = loan.getPrincipalAmount();
        for (LoanRepaymentSchedule row : rows) {
            if (principal.add(interest).signum() == 0) break;
            BigDecimal periodInterest = "FLAT".equalsIgnoreCase(loan.getInterestType()) ? row.getInterestAmount()
                    : FinancialCalculator.calculateReducingMonthlyInterest(opening, loan.getInterestRate(),
                            "MONTHLY".equalsIgnoreCase(loan.getInterestRateBasis()));
            BigDecimal scheduledPrincipal = row.getScheduledPrincipalAmount();
            // The forecast can carry arrears into later rows. Fill the last row with the remaining verified principal.
            if (row == rows.getLast()) scheduledPrincipal = opening;
            BigDecimal paidPrincipal = principal.min(scheduledPrincipal);
            BigDecimal paidInterest = interest.min(periodInterest);
            row.setPaidPrincipalAmount(paidPrincipal);
            row.setPaidInterestAmount(paidInterest);
            row.setPaidAmount(paidPrincipal.add(paidInterest));
            principal = principal.subtract(paidPrincipal);
            interest = interest.subtract(paidInterest);
            opening = opening.subtract(paidPrincipal);
        }
        return rows;
    }

    public BigDecimal loanPenaltyForDueDate(Group group, LocalDate dueDate) {
        return loanPenaltyForDueDate(getLoanRuleVersions(group.getId()), dueDate, group.getLoanLatePenalty());
    }

    public void applyLoanPenalties(Loan loan, List<LoanRepaymentSchedule> rows, LocalDate asOf) {
        Group group = loan.getGroupId() == null ? null : findGroupById(loan.getGroupId()).orElse(null);
        boolean hasPastDueDate = rows.stream().anyMatch(row -> row.getDueDate().isBefore(asOf));
        List<GroupMasterData> rules = group != null && hasPastDueDate ? getLoanRuleVersions(group.getId()) : List.of();
        BigDecimal defaultPenalty = group == null ? Objects.requireNonNullElse(loan.getEmiLatePenalty(), BigDecimal.ZERO)
                : group.getLoanLatePenalty();
        LoanScheduleCalculatorSupport.applyPenalties(loan, rows, asOf,
                dueDate -> loanPenaltyForDueDate(rules, dueDate, defaultPenalty));
    }

    private BigDecimal loanPenaltyForDueDate(List<GroupMasterData> rules, LocalDate dueDate, BigDecimal fallback) {
        return rules.stream().filter(rule -> rule.getLoanLatePenalty() != null && isEffectiveOn(rule, dueDate))
                .max(Comparator.comparingInt(GroupMasterData::getVersion)).map(GroupMasterData::getLoanLatePenalty)
                .orElse(fallback);
    }

    public List<LoanRepaymentSchedule> getLoanScheduleForPayment(String loanId) {
        return objectMapper.convertValue(getLoanSchedule(loanId), new TypeReference<List<LoanRepaymentSchedule>>() {});
    }

    public record LoanPaymentState(Loan loan, DocumentSnapshot loanVersion, DocumentSnapshot scheduleVersion,
                                   LocalDateTime originalUpdate, BigDecimal originalOutstanding) {}

    public LoanPaymentState beginLoanPayment(Loan cached) {
        if (firestore == null) {
            Loan latest = loans.getOrDefault(cached.getId(), cached);
            return new LoanPaymentState(objectMapper.convertValue(latest, Loan.class), null, null,
                    latest.getUpdatedAt(), latest.getTotalOutstanding());
        }
        try {
            var loan = firestore.collection("loans").document(cached.getId()).get().get();
            var schedule = firestore.collection("loanSchedules").document(cached.getId()).get().get();
            Loan latest = fromSnapshot(loan, Loan.class, Loan::setId);
            return new LoanPaymentState(latest, loan, schedule, latest.getUpdatedAt(), latest.getTotalOutstanding());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while loading the loan.", ex);
        } catch (java.util.concurrent.ExecutionException ex) {
            throw new IllegalStateException("Could not load the loan for payment.", ex);
        }
    }

    public List<LoanRepaymentSchedule> priceDisbursement(Loan loan, LocalDate disbursed) {
        LoanScheduleCalculatorSupport.validateDisbursementDate(disbursed, null, LoanScheduleCalculatorSupport.today());
        if (loan.getStartDate() == null || loan.getStartDate().isBefore(disbursed)) loan.setStartDate(disbursed);
        if (!loan.isActual365FirstInstallment() && !CustomizeLoanCalculator.appliesTo(loan)) return List.of();

        LocalDate firstDue = loan.getFirstEmiDueDate();
        if (!firstDue.isAfter(loan.getStartDate())) {
            int offset = (int) java.time.temporal.ChronoUnit.MONTHS.between(
                    java.time.YearMonth.from(firstDue), java.time.YearMonth.from(loan.getStartDate()));
            LocalDate next = FinancialCalculator.monthlyDueDate(firstDue, loan.getEmiDueDay(), offset);
            loan.setFirstEmiDueDate(next.isAfter(loan.getStartDate()) ? next
                    : FinancialCalculator.monthlyDueDate(firstDue, loan.getEmiDueDay(), offset + 1));
        }
        var rows = getLoanScheduleForSettlement(beginLoanPayment(loan), disbursed);
        if ("FLAT".equalsIgnoreCase(loan.getInterestType())) {
            rows.forEach(row -> row.setDueDate(FinancialCalculator.monthlyDueDate(
                    loan.getFirstEmiDueDate(), loan.getEmiDueDay(), row.getInstallmentNo() - 1)));
        }
        loan.setDisbursementDate(disbursed);
        rows = LoanScheduleCalculatorSupport.rebuild(loan, rows, disbursed);
        BigDecimal interest = rows.stream().map(LoanRepaymentSchedule::getInterestAmount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        loan.setTotalInterest(interest);
        loan.setOutstandingInterest(interest);
        loan.setTotalPayable(loan.getPrincipalAmount().add(interest));
        loan.setTotalOutstanding(loan.getTotalPayable());
        if (rows.size() == 1 || CustomizeLoanCalculator.appliesTo(loan)) loan.setMonthlyInstallment(rows.getFirst().getEmiAmount());
        return rows;
    }

    public void saveLoanDueCheck(LoanPaymentState state, List<LoanRepaymentSchedule> schedule) {
        commitLoanAndSchedule(state, schedule, List.of());
    }

    public Loan saveLoanPayment(LoanPaymentState state, List<LoanRepaymentSchedule> schedule, Transaction entry) {
        return saveLoanPayments(state, schedule, List.of(entry));
    }

    public Loan saveLoanDisbursement(LoanPaymentState state, List<LoanRepaymentSchedule> schedule, Transaction entry, AuditLog audit) {
        return commitLoanAndSchedule(state, schedule, List.of(entry), null, false, audit);
    }

    public Loan saveLoanPayments(LoanPaymentState state, List<LoanRepaymentSchedule> schedule, List<Transaction> entries) {
        return commitLoanAndSchedule(state, schedule, entries);
    }

    private void verifyInMemoryLoanVersion(LoanPaymentState state) {
        Loan latest = loans.get(state.loan().getId());
        if (latest == null || !Objects.equals(latest.getUpdatedAt(), state.originalUpdate())) {
            throw new IllegalStateException("The loan changed. Refresh before retrying.");
        }
    }

    private synchronized Loan commitLoanAndSchedule(LoanPaymentState state, List<LoanRepaymentSchedule> schedule,
                                                    List<Transaction> entries) {
        return commitLoanAndSchedule(state, schedule, entries, null, false, null);
    }

    public Optional<LoanForeclosure.Settlement> findForeclosure(String reference) {
        if (reference == null) return Optional.empty();
        if (firestore == null) return Optional.ofNullable(foreclosures.get(reference));
        var snapshot = awaitLoanRead(firestore.collection("loanForeclosures").document(reference).get());
        if (!snapshot.exists()) return Optional.empty();
        return Optional.of(readForeclosure(snapshot));
    }

    public Loan saveForeclosure(LoanPaymentState state, List<LoanRepaymentSchedule> schedule,
                                List<Transaction> entries, LoanForeclosure.Settlement settlement, boolean create) {
        return commitLoanAndSchedule(state, schedule, entries, settlement, create, null);
    }

    public Loan saveForeclosure(LoanPaymentState state, List<Transaction> entries,
                                LoanForeclosure.Settlement settlement, AuditLog audit) {
        return commitLoanAndSchedule(state, null, entries, settlement, false, audit);
    }

    private synchronized Loan commitLoanAndSchedule(LoanPaymentState state, List<LoanRepaymentSchedule> schedule,
            List<Transaction> entries, LoanForeclosure.Settlement settlement, boolean create, AuditLog audit) {
        Loan loan = state.loan();
        loan.setUpdatedAt(LocalDateTime.now());
        BigDecimal delta = loan.getTotalOutstanding().subtract(state.originalOutstanding());
        boolean customizeDisbursement = CustomizeLoanCalculator.appliesTo(loan)
                && entries.stream().anyMatch(entry -> entry.getType() == TransactionType.LOAN_DISBURSEMENT);
        if (customizeDisbursement) delta = loan.getTotalOutstanding();
        boolean updateAggregates = settlement == null ? schedule != null && loan.getStartDate() != null : !create && (!entries.isEmpty() || settlement.status() == LoanForeclosure.Status.CLOSED || audit != null && "FORECLOSURE_RECEIPT_REVERSED".equals(audit.getAction()));
        BigDecimal receivedInterest = entries.stream().map(Transaction::getInterestAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        Member member = updateAggregates ? getMemberForLending(loan.getMemberId(), loan.getGroupId()) : null;
        Group group = updateAggregates ? getGroupForLending(loan.getGroupId()) : null;
        ForeclosureDividend dividend = settlement != null && !create && receivedInterest.signum() > 0
                ? prepareForeclosureDividend(loan, entries, receivedInterest) : null;
        boolean reversal = audit != null && "FORECLOSURE_RECEIPT_REVERSED".equals(audit.getAction());
        if (reversal && receivedInterest.signum() < 0) dividend = prepareDividendReversal(loan, entries, receivedInterest);
        BigDecimal savingsDelta = dividend == null ? BigDecimal.ZERO : dividend.shares().values().stream()
                .map(DividendShare::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (firestore != null) {
            var batch = firestore.batch();
            var version = state.scheduleVersion();
            if (schedule != null) {
                var scheduleData = loanScheduleDocument(loan, schedule);
                if (version.exists()) batch.update(version.getReference(), scheduleData, loanVersion(version));
                else batch.create(version.getReference(), scheduleData);
            }
            if (settlement != null) {
                var document = firestore.collection("loanForeclosures").document(settlement.reference());
                if (create) batch.create(document, foreclosureDocument(settlement));
                else batch.update(document, foreclosureDocument(settlement));
            }
            batch.update(state.loanVersion().getReference(), loanDocument(loan), loanVersion(state.loanVersion()));
            for (Transaction entry : entries) {
                batch.create(firestore.collection("transactions").document(entry.getId()), loanDocument(entry));
            }
            if (updateAggregates) {
                var memberDoc = awaitLoanRead(firestore.collection("members").document(member.getId()).get());
                member = fromSnapshot(memberDoc, Member.class, Member::setId);
                Map<String, Object> update = new HashMap<>();
                update.put("currentLoanOutstanding", aggregateAfter(member.getCurrentLoanOutstanding(), delta));
                if (loan.getLoanId().equals(member.getActiveLoanId())) {
                    if (loan.getStatus() == LoanStatus.COMPLETED || loan.getStatus() == LoanStatus.CLOSED) update.put("activeLoanId", otherActiveLoanId(loan));
                }
                if (receivedInterest.signum() != 0) {
                    update.put("totalLoanInterestPaid", aggregateAfter(member.getTotalLoanInterestPaid(), receivedInterest));
                }
                if (dividend != null) {
                    DividendShare borrowerShare = dividend.shares().get(memberDoc.getId());
                    if (borrowerShare != null) {
                        if (!memberDoc.getUpdateTime().equals(borrowerShare.version().getUpdateTime())) {
                            throw new IllegalStateException("The borrower changed while preparing interest allocation. Retry the payment.");
                        }
                        update.putAll(interestSavingsUpdate(member, borrowerShare.amount()));
                    }
                    batch.create(firestore.collection("incomes").document(dividend.income().getId()),
                            loanDocument(dividend.income()));
                    for (DividendShare share : dividend.shares().values()) {
                        if (!share.member().getId().equals(memberDoc.getId())) {
                            batch.update(share.version().getReference(), interestSavingsUpdate(share.member(), share.amount()),
                                    loanVersion(share.version()));
                        }
                        batch.create(firestore.collection("transactions").document(share.entry().getId()),
                                loanDocument(share.entry()));
                    }
                }
                if (customizeDisbursement || reversal && member.getActiveLoanId() == null) update.put("activeLoanId", loan.getLoanId());
                batch.update(memberDoc.getReference(), update, loanVersion(memberDoc));
                var groupDoc = awaitLoanRead(firestore.collection("groups").document(group.getId()).get());
                group = fromSnapshot(groupDoc, Group.class, FirestoreDataService::loadGroup);
                Map<String, Object> groupUpdate = new HashMap<>();
                groupUpdate.put("totalLoanOutstanding", aggregateAfter(group.getTotalLoanOutstanding(), delta));
                if (dividend != null && !dividend.shares().isEmpty()) {
                    groupUpdate.put("totalSavings", aggregateAfter(group.getTotalSavings(), savingsDelta));
                }
                batch.update(groupDoc.getReference(), groupUpdate, loanVersion(groupDoc));
            }
            if (audit != null) batch.create(firestore.collection("auditLogs").document(audit.getId()), loanDocument(audit));
            awaitLoanRead(batch.commit());
        } else {
            verifyInMemoryLoanVersion(state);
            if (entries.stream().anyMatch(entry -> transactions.containsKey(entry.getId()))) {
                throw new IllegalStateException("A payment with this reference already exists.");
            }
        }
        if (schedule != null) {
            cacheApprovedLoan(loan, schedule);
        } else {
            loans.put(loan.getId(), loan);
            if (loan.getLoanId() != null) loans.put(loan.getLoanId(), loan);
        }
        if (settlement != null) foreclosures.put(settlement.reference(), settlement);
        entries.forEach(entry -> transactions.put(entry.getId(), entry));
        if (audit != null) auditLogs.put(audit.getId(), audit);
        if (updateAggregates) {
            member.setCurrentLoanOutstanding(aggregateAfter(member.getCurrentLoanOutstanding(), delta));
            if (loan.getLoanId().equals(member.getActiveLoanId())) {
                if (loan.getStatus() == LoanStatus.COMPLETED || loan.getStatus() == LoanStatus.CLOSED) member.setActiveLoanId(otherActiveLoanId(loan));
            }
            if (customizeDisbursement || reversal && member.getActiveLoanId() == null) member.setActiveLoanId(loan.getLoanId());
            member.setTotalLoanInterestPaid(aggregateAfter(member.getTotalLoanInterestPaid(), receivedInterest));
            group.setTotalLoanOutstanding(aggregateAfter(group.getTotalLoanOutstanding(), delta));
            if (dividend != null) {
                incomes.put(dividend.income().getId(), dividend.income());
                for (DividendShare share : dividend.shares().values()) {
                    Member recipient = share.member().getId().equals(member.getId()) ? member : share.member();
                    Map<String, Object> update = interestSavingsUpdate(recipient, share.amount());
                    recipient.setTotalLoanInterestReceived((BigDecimal) update.get("totalLoanInterestReceived"));
                    recipient.setTotalSavingsBalance((BigDecimal) update.get("totalSavingsBalance"));
                    recipient.setCurrentShareBalance((BigDecimal) update.get("currentShareBalance"));
                    members.put(recipient.getId(), recipient);
                    transactions.put(share.entry().getId(), share.entry());
                }
                if (!dividend.shares().isEmpty()) {
                    group.setTotalSavings(aggregateAfter(group.getTotalSavings(), savingsDelta));
                }
            }
            members.put(member.getId(), member);
            groups.put(group.getId(), group);
        }
        return loan;
    }

    private Map<String, Object> foreclosureDocument(LoanForeclosure.Settlement record) {
        try {
            return Map.of("loanDocumentId", record.loanDocumentId(), "groupId", record.groupId(),
                    "status", record.status().name(), "snapshot", objectMapper.writeValueAsString(record));
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not save the foreclosure snapshot.", ex);
        }
    }

    private LoanForeclosure.Settlement readForeclosure(DocumentSnapshot snapshot) {
        try {
            return objectMapper.readValue(snapshot.getString("snapshot"), LoanForeclosure.Settlement.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not read the foreclosure snapshot.", ex);
        }
    }

    private record DividendShare(Member member, DocumentSnapshot version, BigDecimal amount, Transaction entry) {}
    private record ForeclosureDividend(GroupIncome income, Map<String, DividendShare> shares) {}

    private ForeclosureDividend prepareForeclosureDividend(Loan loan, List<Transaction> entries, BigDecimal interest) {
        Transaction source = entries.stream().filter(entry -> entry.getInterestAmount().signum() > 0).findFirst().orElseThrow();
        String groupId = loan.getGroupId();
        GroupIncome income = new GroupIncome(groupId, "LOAN_REPAYMENT_INTEREST",
                "Foreclosure interest received for loan " + loan.getLoanId(), interest, source.getDate(),
                "INTERNAL_ALLOCATION", source.getId(), "EQUAL_ACTIVE_MEMBERS", source.getCreatedBy());
        income.setId(source.getId() + "-INCOME");
        income.setCategory("LOAN_INTEREST");
        income.setDistributed(true);
        income.setDistributedAmount(interest);
        Map<String, DocumentSnapshot> versions = new HashMap<>();
        List<Member> candidates;
        if (firestore == null) {
            candidates = getMembersByGroupId(groupId);
        } else {
            var documents = awaitLoanRead(firestore.collection("members").whereEqualTo("groupId", groupId).get());
            candidates = documents.getDocuments().stream().map(document -> {
                versions.put(document.getId(), document);
                return fromSnapshot(document, Member.class, Member::setId);
            }).toList();
        }
        List<Member> active = candidates.stream().filter(this::isVisibleMember)
                .filter(member -> member.getStatus() == MemberStatus.ACTIVE)
                .sorted(Comparator.comparing(Member::getMemberId)).toList();
        var amounts = FinancialCalculator.splitEqually(interest, active.size());
        Map<String, DividendShare> shares = new LinkedHashMap<>();
        for (int i = 0; i < active.size(); i++) {
            Member member = active.get(i);
            BigDecimal amount = amounts.get(i);
            if (amount.signum() == 0) continue;
            Transaction entry = new Transaction(source.getId() + "-DIV-" + (i + 1), groupId, member.getMemberId(),
                    member.getFullName(), loan.getLoanId(), TransactionType.MEMBER_INCOME_DISTRIBUTION,
                    amount, BigDecimal.ZERO, BigDecimal.ZERO, source.getDate(), income.getId(),
                    "Foreclosure interest dividend for loan " + loan.getLoanId(), "INTERNAL_ALLOCATION", source.getCreatedBy());
            entry.setCategory("DISTRIBUTION");
            shares.put(member.getId(), new DividendShare(member, versions.get(member.getId()), amount, entry));
        }
        return new ForeclosureDividend(income, shares);
    }

    private ForeclosureDividend prepareDividendReversal(Loan loan, List<Transaction> entries, BigDecimal interest) {
        Transaction inverse = entries.stream().filter(entry -> entry.getInterestAmount().signum() < 0).findFirst().orElseThrow();
        String originalId = inverse.getIdempotencyKey().substring("REVERSAL:".length());
        GroupIncome income = new GroupIncome(loan.getGroupId(), "LOAN_REPAYMENT_INTEREST",
                "Foreclosure interest reversal for loan " + loan.getLoanId(), interest, inverse.getDate(),
                "INTERNAL_ALLOCATION", inverse.getId(), "EQUAL_ACTIVE_MEMBERS", inverse.getCreatedBy());
        income.setId(inverse.getId() + "-INCOME");
        income.setCategory("LOAN_INTEREST");
        income.setDistributed(true);
        income.setDistributedAmount(interest);
        Map<String, DividendShare> shares = new LinkedHashMap<>();
        for (Transaction original : getGroupTransactionsForLending(loan.getGroupId())) {
            if (original.getType() != TransactionType.MEMBER_INCOME_DISTRIBUTION
                    || !Objects.equals(original.getReference(), originalId + "-INCOME")) continue;
            Member recipient = getMemberForLending(original.getMemberId(), loan.getGroupId());
            DocumentSnapshot version = firestore == null ? null
                    : awaitLoanRead(firestore.collection("members").document(recipient.getId()).get());
            if (version != null) recipient = fromSnapshot(version, Member.class, Member::setId);
            BigDecimal amount = original.getAmount().negate();
            Transaction reversal = new Transaction(original.getId() + "-REVERSAL", loan.getGroupId(), original.getMemberId(),
                    original.getMemberName(), loan.getLoanId(), TransactionType.MEMBER_INCOME_DISTRIBUTION, amount,
                    BigDecimal.ZERO, BigDecimal.ZERO, inverse.getDate(), income.getId(), "Foreclosure interest dividend reversal",
                    "INTERNAL_ALLOCATION", inverse.getCreatedBy());
            reversal.setCategory("DISTRIBUTION");
            interestSavingsUpdate(recipient, amount);
            shares.put(recipient.getId(), new DividendShare(recipient, version, amount, reversal));
        }
        return new ForeclosureDividend(income, shares);
    }


    private Map<String, Object> interestSavingsUpdate(Member member, BigDecimal share) {
        if (share.signum() < 0 && (member.getStatus() == MemberStatus.EXITED
                || aggregateAfter(member.getTotalLoanInterestReceived(), BigDecimal.ZERO).compareTo(share.negate()) < 0
                || aggregateAfter(member.getTotalSavingsBalance(), BigDecimal.ZERO).compareTo(share.negate()) < 0
                || member.overallSavingsBalance().compareTo(share.negate()) < 0)) {
            throw new com.bachatgat.exception.InvalidFinancialOperationException(
                    "A dividend recipient has exited or has insufficient savings for reversal.");
        }
        return Map.of("totalLoanInterestReceived", aggregateAfter(member.getTotalLoanInterestReceived(), share),
                "totalSavingsBalance", aggregateAfter(member.getTotalSavingsBalance(), share),
                "currentShareBalance", member.overallSavingsBalance().add(share));
    }

    private BigDecimal aggregateAfter(BigDecimal balance, BigDecimal delta) {
        return Objects.requireNonNullElse(balance, BigDecimal.ZERO).add(delta).max(BigDecimal.ZERO);
    }

    private String otherActiveLoanId(Loan settled) {
        return getGroupLoansForLending(settled.getGroupId()).stream()
                .filter(loan -> !loan.getId().equals(settled.getId()) && loan.getMemberId().equals(settled.getMemberId())
                        && LoanScheduleCalculatorSupport.isServicing(loan))
                .map(Loan::getLoanId).findFirst().orElse(null);
    }

    public void saveLoanSchedule(String loanId, List<LoanRepaymentSchedule> schedule) {
        loanSchedules.put(loanId, schedule);
        findLoanById(loanId).ifPresent(l -> {
            loanSchedules.put(l.getId(), schedule);
            if (l.getLoanId() != null) loanSchedules.put(l.getLoanId(), schedule);
            persistLoanSchedule(l.getId(), schedule);
        });
        if (findLoanById(loanId).isEmpty()) {
            persistLoanSchedule(loanId, schedule);
        }
    }

    // ==========================================
    // TRANSACTIONS LEDGER
    // ==========================================
    public List<Transaction> getTransactionsByGroupId(String groupId) {
        ensureLoaded("transactions");
        return transactions.values().stream()
                .filter(t -> groupId == null || t.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public List<Transaction> getTransactionsByMemberId(String memberId) {
        ensureLoaded("transactions");
        return transactions.values().stream()
                .filter(t -> t.getMemberId() != null && t.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(Transaction::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public Transaction saveTransaction(Transaction txn) {
        if (txn.getId() == null) {
            txn.setId("TXN-" + System.currentTimeMillis() + "-" + UUID.randomUUID().toString().substring(0, 4));
        }
        transactions.put(txn.getId(), txn);
        persistToFirestore("transactions", txn.getId(), txn);
        return txn;
    }

    public Optional<Transaction> findTransactionByIdempotencyKey(String idempotencyKey) {
        ensureLoaded("transactions");
        if (idempotencyKey == null || idempotencyKey.isBlank()) return Optional.empty();
        return transactions.values().stream()
                .filter(t -> idempotencyKey.equalsIgnoreCase(t.getIdempotencyKey()))
                .findFirst();
    }

    public Optional<Transaction> findTransactionByReference(String reference) {
        ensureLoaded("transactions");
        if (reference == null || reference.isBlank()) return Optional.empty();
        return transactions.values().stream()
                .filter(t -> reference.equalsIgnoreCase(t.getReference()))
                .findFirst();
    }


    // ==========================================
    // AUDIT LOGS
    // ==========================================
    public List<AuditLog> getAuditLogsByGroupId(String groupId) {
        ensureLoaded("auditLogs");
        return auditLogs.values().stream()
                .filter(a -> groupId == null || a.getGroupId() == null || a.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(AuditLog::getTimestamp).reversed())
                .collect(Collectors.toList());
    }

    public void saveAuditLog(AuditLog logRecord) {
        if (logRecord.getId() == null) {
            logRecord.setId(UUID.randomUUID().toString());
        }
        auditLogs.put(logRecord.getId(), logRecord);
        persistToFirestore("auditLogs", logRecord.getId(), logRecord);
    }

    // ==========================================
    // NOTIFICATIONS
    // ==========================================
    public List<SystemNotification> getNotificationsForUser(String userId, String role, String groupId) {
        ensureLoaded("notifications");
        return notifications.values().stream()
                .filter(n -> n.getGroupId() == null || n.getGroupId().equals(groupId))
                .filter(n -> n.getTargetUserId() != null
                        ? n.getTargetUserId().equals(userId)
                        : n.getTargetRole() != null && (n.getTargetRole().equals(role)
                            || ("ADMIN".equals(n.getTargetRole()) && "PRESIDENT".equals(role))
                            || ("USER".equals(n.getTargetRole()) && "MEMBER".equals(role))))
                .sorted(Comparator.comparing(SystemNotification::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public SystemNotification saveNotification(SystemNotification notification) {
        if (notification.getId() == null) {
            notification.setId(UUID.randomUUID().toString());
        }
        notifications.put(notification.getId(), notification);
        persistToFirestore("notifications", notification.getId(), notification);
        return notification;
    }

    // ==========================================
    // DOCUMENTS
    // ==========================================
    public List<DocumentRecord> getDocumentsByMemberId(String memberId) {
        ensureLoaded("documents");
        return documents.values().stream()
                .filter(d -> d.getMemberId() != null && d.getMemberId().equalsIgnoreCase(memberId))
                .collect(Collectors.toList());
    }

    public List<DocumentRecord> getDocumentsByGroupId(String groupId) {
        ensureLoaded("documents");
        return documents.values().stream()
                .filter(d -> groupId == null || d.getGroupId().equals(groupId))
                .collect(Collectors.toList());
    }

    public Optional<DocumentRecord> findDocumentById(String id) {
        ensureLoaded("documents");
        return Optional.ofNullable(documents.get(id));
    }

    public DocumentRecord saveDocument(DocumentRecord doc) {
        if (doc.getId() == null) {
            doc.setId("DOC-" + UUID.randomUUID().toString().substring(0, 8));
        }
        documents.put(doc.getId(), doc);
        persistToFirestore("documents", doc.getId(), doc);
        return doc;
    }

    // ==========================================
    // EXPENSES & MEETINGS
    // ==========================================
    public List<GroupExpense> getExpensesByGroupId(String groupId) {
        ensureLoaded("expenses");
        return expenses.values().stream()
                .filter(e -> groupId == null || e.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(GroupExpense::getExpenseDate).reversed())
                .collect(Collectors.toList());
    }

    public GroupExpense saveExpense(GroupExpense expense) {
        if (expense.getId() == null) {
            expense.setId("EXP-" + UUID.randomUUID().toString().substring(0, 8));
        }
        expenses.put(expense.getId(), expense);
        persistToFirestore("expenses", expense.getId(), expense);
        return expense;
    }

    public List<MeetingRecord> getMeetingsByGroupId(String groupId) {
        ensureLoaded("meetings");
        return meetings.values().stream()
                .filter(m -> groupId == null || m.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(MeetingRecord::getMeetingDate).reversed())
                .collect(Collectors.toList());
    }

    public MeetingRecord saveMeeting(MeetingRecord meeting) {
        if (meeting.getId() == null) {
            meeting.setId("MTG-" + UUID.randomUUID().toString().substring(0, 8));
        }
        meetings.put(meeting.getId(), meeting);
        persistToFirestore("meetings", meeting.getId(), meeting);
        return meeting;
    }

    // ==========================================
    // OTHER INCOME OPERATIONS (Section 14 & 16)
    // ==========================================
    public List<GroupIncome> getIncomesByGroupId(String groupId) {
        ensureLoaded("incomes");
        return incomes.values().stream()
                .filter(i -> groupId == null || i.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(GroupIncome::getIncomeDate).reversed())
                .collect(Collectors.toList());
    }

    public Optional<GroupIncome> findIncomeById(String id) {
        ensureLoaded("incomes");
        return Optional.ofNullable(incomes.get(id));
    }

    public GroupIncome saveIncome(GroupIncome income) {
        if (income.getId() == null) {
            income.setId("INC-" + UUID.randomUUID().toString().substring(0, 8));
        }
        incomes.put(income.getId(), income);
        persistToFirestore("incomes", income.getId(), income);
        return income;
    }

    // ==========================================
    // MEMBER ADJUSTMENT OPERATIONS (Section 16 & 17)
    // ==========================================
    public List<MemberAdjustment> getAdjustmentsByGroupId(String groupId) {
        ensureLoaded("adjustments");
        return adjustments.values().stream()
                .filter(a -> groupId == null || a.getGroupId().equals(groupId))
                .sorted(Comparator.comparing(MemberAdjustment::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public List<MemberAdjustment> getAdjustmentsByMemberId(String memberId) {
        ensureLoaded("adjustments");
        return adjustments.values().stream()
                .filter(a -> a.getMemberId() != null && a.getMemberId().equalsIgnoreCase(memberId))
                .sorted(Comparator.comparing(MemberAdjustment::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public MemberAdjustment saveAdjustment(MemberAdjustment adjustment) {
        if (adjustment.getId() == null) {
            adjustment.setId("ADJ-" + UUID.randomUUID().toString().substring(0, 8));
        }
        adjustments.put(adjustment.getId(), adjustment);
        persistToFirestore("adjustments", adjustment.getId(), adjustment);
        return adjustment;
    }

    // ==========================================
    // MASTER DATA OPERATIONS (Section 7, 8, 9, 58)
    // ==========================================
    public Optional<GroupMasterData> getLatestMasterDataByGroupId(String groupId) {
        ensureLoaded("groupMasterData");
        return masterDataMap.values().stream()
                .filter(m -> m.getGroupId().equals(groupId) && m.isActive())
                .max(Comparator.comparingInt(GroupMasterData::getVersion));
    }

    /** Selects the rule version that applied to a collection month. */
    public Optional<GroupMasterData> getMasterDataForDate(String groupId, LocalDate collectionDate) {
        ensureLoaded("groupMasterData");
        LocalDate date = collectionDate != null ? collectionDate : LocalDate.now();
        return masterDataMap.values().stream()
                .filter(m -> m.getGroupId().equals(groupId))
                .filter(m -> isEffectiveOn(m, date))
                .max(Comparator.comparingInt(GroupMasterData::getVersion));
    }

    /** Lending decisions must see rules saved by another Cloud Run instance. */
    public Optional<GroupMasterData> getCurrentLoanRules(String groupId) {
        return getLoanRulesForDate(groupId, LoanScheduleCalculatorSupport.today());
    }

    public Optional<GroupMasterData> getLoanRulesForDate(String groupId, LocalDate date) {
        return getLoanRuleVersions(groupId).stream()
                .filter(rules -> isEffectiveOn(rules, date)).max(Comparator.comparingInt(GroupMasterData::getVersion));
    }

    private List<GroupMasterData> getLoanRuleVersions(String groupId) {
        if (firestore == null) return getAllMasterDataVersions(groupId);
        return awaitLoanRead(firestore.collection("groupMasterData").whereEqualTo("groupId", groupId).get())
                .getDocuments().stream()
                .map(snapshot -> fromSnapshot(snapshot, GroupMasterData.class, FirestoreDataService::loadGroupMasterData))
                .toList();
    }

    private static boolean isEffectiveOn(GroupMasterData rules, LocalDate date) {
        return (rules.getEffectiveFrom() == null || !rules.getEffectiveFrom().isAfter(date))
                && (rules.getEffectiveTo() == null || !rules.getEffectiveTo().isBefore(date));
    }

    public List<GroupMasterData> getAllMasterDataVersions(String groupId) {
        ensureLoaded("groupMasterData");
        return masterDataMap.values().stream()
                .filter(m -> m.getGroupId().equals(groupId))
                .sorted(Comparator.comparingInt(GroupMasterData::getVersion).reversed())
                .collect(Collectors.toList());
    }

    public GroupMasterData saveMasterData(GroupMasterData md) {
        if (md.getId() == null) {
            md.setId(md.getGroupId() + "_v" + md.getVersion());
        }
        md.setLoanLimitDefaultsUpdated(true);
        masterDataMap.put(md.getId(), md);
        persistToFirestore("groupMasterData", md.getId(), md);
        return md;
    }

    // ==========================================
    // PAYMENT ORDER OPERATIONS
    // ==========================================
    public Optional<PaymentOrder> findPaymentOrderById(String orderId) {
        ensureLoaded("paymentOrders");
        if (orderId == null) return Optional.empty();
        return Optional.ofNullable(paymentOrders.get(orderId));
    }

    public Optional<PaymentOrder> findPaymentOrderByReceiptNumber(String receiptNumber) {
        ensureLoaded("paymentOrders");
        if (receiptNumber == null) return Optional.empty();
        return paymentOrders.values().stream()
                .filter(o -> receiptNumber.equalsIgnoreCase(o.getReceiptNumber()))
                .findFirst();
    }

    public List<PaymentOrder> getPaymentOrdersByGroupId(String groupId) {
        ensureLoaded("paymentOrders");
        return paymentOrders.values().stream()
                .filter(o -> groupId == null || groupId.equals(o.getGroupId()))
                .sorted(Comparator.comparing(PaymentOrder::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public List<PaymentOrder> getPaymentOrdersByMemberId(String memberId) {
        ensureLoaded("paymentOrders");
        return paymentOrders.values().stream()
                .filter(o -> memberId != null && memberId.equalsIgnoreCase(o.getMemberId()))
                .sorted(Comparator.comparing(PaymentOrder::getCreatedAt).reversed())
                .collect(Collectors.toList());
    }

    public PaymentOrder savePaymentOrder(PaymentOrder order) {
        if (order.getOrderId() == null) {
            order.setOrderId("ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        }
        order.setUpdatedAt(LocalDateTime.now());
        paymentOrders.put(order.getOrderId(), order);
        persistToFirestore("paymentOrders", order.getOrderId(), order);
        return order;
    }


    // ==========================================
    // FIRESTORE DURABLE WRITER
    // ==========================================
    private void persistToFirestore(String collectionName, String documentId, Object object) {
        persistenceSupport.persist(collectionName, documentId, object);
    }

    private void persistLoanSchedule(String loanId, List<LoanRepaymentSchedule> schedule) {
        persistenceSupport.persistLoanSchedule(loanId, schedule);
    }

    // ==========================================
    // DEMO DATA SEEDING (Section 64)
    // ==========================================
    public synchronized void seedInitialDemoData() {
        users.clear();
        groups.clear();
        members.clear();
        collections.clear();
        loanApplications.clear();
        loans.clear();
        loanSchedules.clear();
        transactions.clear();
        auditLogs.clear();
        notifications.clear();
        documents.clear();
        expenses.clear();
        meetings.clear();
        incomes.clear();
        adjustments.clear();
        memberRefunds.clear();
        masterDataMap.clear();

        // 1. Create Default Group
        Group group = new Group();
        group.setId("bg-001");
        group.setGroupName("Mahila Pragati Bachat Gat");
        group.setGroupNameMr("महिला प्रगती बचत गट");
        group.setGroupNameHi("महिला प्रगति बचत समूह");
        group.setRegistrationId("GR-2026-000001");
        group.setBachatGatRegNumber("MH/SHG/12345");
        group.setGroupCode("BG-2026-000001");
        group.setOrganizationId("MAVIM-PUNE-88");
        group.setFormationDate(LocalDate.of(2023, 1, 15));
        group.setRegistrationDate(LocalDate.of(2023, 3, 10));
        group.setVillage("Shirur");
        group.setTaluka("Shirur");
        group.setDistrict("Pune");
        group.setState("Maharashtra");
        group.setPinCode("412210");
        group.setMeetingDay("Every 1st Sunday");
        group.setMeetingTime("10:30 AM");
        group.setMeetingLocation("Gram Panchayat Hall, Shirur");
        group.setMonthlyShareAmount(BigDecimal.valueOf(5000));
        group.setDefaultInterestRate(BigDecimal.valueOf(12.0));
        group.setGracePeriodDays(5);
        group.setLateFeeAmount(BigDecimal.valueOf(100));
        group.setCollectionDueDay(10);
        group.setPresident("Shalini Deshmukh");
        group.setPresidentNameMr("शालिनी देशमुख");
        group.setPresidentNameHi("शालिनी देशमुख");
        group.setSecretary("Rekha Shinde");
        group.setTreasurer("Anita More");
        group.setContactNumber("9823012345");
        group.setEmail("mahila.pragati@bachatgat.org");
        group.setAssignedAdminId("usr-groupadmin-01");
        group.setAssignedAdminName("Shalini Deshmukh");
        group.setBankName("Bank of Maharashtra");
        group.setBranch("Shirur Main");
        group.setAccountNumber("60123456789");
        group.setIfsc("MAHB0000123");
        group.setUpiDetails("mahilapragati@mahb");
        group.setStatus("ACTIVE");
        group.setActiveMembersCount(20);
        // Reconciled from the seeded member contributions below.
        group.setTotalSavingsBalance(BigDecimal.ZERO);
        group.setTotalLoanOutstanding(BigDecimal.valueOf(65000));
        groups.put(group.getId(), group);

        // 2. Create System Super Admin and Group Admin Users
        User superAdmin = new User("superadmin", passwordEncoder.encode("admin123"), "superadmin@bachatgat.org", "System Super Admin", Role.SUPER_ADMIN, null, null);
        superAdmin.setId("usr-superadmin-01");
        superAdmin.setFullNameMr("सिस्टम सुपर ॲडमिन");
        superAdmin.setFullNameHi("सिस्टम सुपर एडमिन");
        superAdmin.setDesignation("SUPER_ADMIN");
        users.put(superAdmin.getId(), superAdmin);

        // Legacy system admin user (authorized for group 1 maintenance & automated test suites)
        User legacyAdmin = new User("admin", passwordEncoder.encode("admin123"), "admin@bachatgat.org", "System Administrator", Role.ADMIN, group.getId(), null);
        legacyAdmin.setId("usr-admin-01");
        legacyAdmin.setFullNameMr("सिस्टम प्रशासक");
        legacyAdmin.setFullNameHi("सिस्टम प्रशासक");
        legacyAdmin.setDesignation("ADMIN");
        users.put(legacyAdmin.getId(), legacyAdmin);

        // Client / Group Admin / President dedicated for Group 1 (bg-001)
        User groupAdmin = new User("groupadmin", passwordEncoder.encode("admin123"), "groupadmin@bachatgat.org", "Shalini Deshmukh", Role.PRESIDENT, group.getId(), null);
        groupAdmin.setId("usr-groupadmin-01");
        groupAdmin.setFullNameMr("शालिनी देशमुख");
        groupAdmin.setFullNameHi("शालिनी देशमुख");
        groupAdmin.setMobileNumber("9823012345");
        groupAdmin.setDesignation("PRESIDENT");
        groupAdmin.setFirstLogin(false);
        users.put(groupAdmin.getId(), groupAdmin);

        // Dedicated President Login (Requirements 1, 2, 3, 4)
        User presidentUser = new User("president", passwordEncoder.encode("admin123"), "president@bachatgat.org", "Shalini Deshmukh", Role.PRESIDENT, group.getId(), null);
        presidentUser.setId("usr-president-01");
        presidentUser.setFullNameMr("शालिनी देशमुख");
        presidentUser.setFullNameHi("शालिनी देशमुख");
        presidentUser.setMobileNumber("9823012345");
        presidentUser.setDesignation("PRESIDENT");
        presidentUser.setFirstLogin(false);
        users.put(presidentUser.getId(), presidentUser);

        // Dedicated Secretary Login (Requirements 1, 2, 3, 4)
        User secretaryUser = new User("secretary", passwordEncoder.encode("admin123"), "secretary@bachatgat.org", "Rekha Sanjay Shinde", Role.SECRETARY, group.getId(), "MPBG-M002");
        secretaryUser.setId("usr-secretary-01");
        secretaryUser.setFullNameMr("रेखा संजय शिंदे");
        secretaryUser.setFullNameHi("रेखा संजय शिंदे");
        secretaryUser.setMobileNumber("9823023456");
        secretaryUser.setDesignation("SECRETARY");
        secretaryUser.setFirstLogin(false);
        users.put(secretaryUser.getId(), secretaryUser);

        // Dedicated Treasurer Login (Requirements 1, 2, 3, 4)
        User treasurerUser = new User("treasurer", passwordEncoder.encode("admin123"), "treasurer@bachatgat.org", "Anita Vijay More", Role.TREASURER, group.getId(), "MPBG-M003");
        treasurerUser.setId("usr-treasurer-01");
        treasurerUser.setFullNameMr("अनिता विजय मोरे");
        treasurerUser.setFullNameHi("अनीता विजय मोरे");
        treasurerUser.setMobileNumber("9823034567");
        treasurerUser.setDesignation("TREASURER");
        treasurerUser.setFirstLogin(false);
        users.put(treasurerUser.getId(), treasurerUser);

        // 3. Seed 20 Members with English, Marathi, Hindi Names and Registration IDs
        String[] memberNames = {
            "Sunita Ramesh Patil", "Rekha Sanjay Shinde", "Anita Vijay More", "Savita Ashok Deshmukh",
            "Mangal Prakash Kadam", "Sujata Dilip Jadhav", "Vandana Ganesh Pawar", "Meena Suresh Bhosale",
            "Sharda Vilas Chavan", "Usha Mohan Gaikwad", "Lata Datta Salunkhe", "Kavita Raju Jagtap",
            "Surekha Balu Thorat", "Geeta Arun Shirole", "Pratibha Sandeep Tambe", "Pooja Santosh Lande",
            "Archana Nitin Bhandari", "Chhaya Sunil Sonawane", "Swati Sachin Bankar", "Vaishali Dipak Gawade"
        };

        String[] memberNamesMr = {
            "सुनिता रमेश पाटील", "रेखा संजय शिंदे", "अनिता विजय मोरे", "सविता अशोक देशमुख",
            "मंगल प्रकाश कदम", "सुजाता दिलीप जाधव", "वंदना गणेश पवार", "मीना सुरेश भोसले",
            "शारदा विलास चव्हाण", "उषा मोहन गायकवाड", "लता दत्ता साळुंखे", "कविता राजू जगताप",
            "सुरेखा बाळू थोरात", "गीता अरुण शिरोळे", "प्रतिभा संदीप तांबे", "पूजा संतोष लांडे",
            "अर्चना नितीन भंडारी", "छाया सुनील सोनावणे", "स्वाती सचिन बनकर", "वैशाली दीपक गावडे"
        };

        String[] memberNamesHi = {
            "सुनीता रमेश पाटिल", "रेखा संजय शिंदे", "अनीता विजय मोरे", "सविता अशोक देशमुख",
            "मंगल प्रकाश कदम", "सुजाता दिलीप जाधव", "वंदना गणेश पवार", "मीना सुरेश भोसले",
            "शारदा विलास चव्हाण", "उषा मोहन गायकवाड़", "लता दत्ता सालुंखे", "कविता राजू जगताप",
            "सुरेखा बालू थोरात", "गीता अरुण शिरोले", "प्रतिभा संदीप तांबे", "पूजा संतोष लांडे",
            "अर्चना नितिन भंडारी", "छाया सुनील सोनवणे", "स्वाति सचिन बनकर", "वैशाली दीपक गावड़े"
        };

        String[] phoneNumbers = {
            "9823012345", "9823023456", "9823034567", "9823045678", "9823056789",
            "9823067890", "9823078901", "9823089012", "9823090123", "9823001234",
            "9823112345", "9823123456", "9823134567", "9823145678", "9823156789",
            "9823167890", "9823178901", "9823189012", "9823190123", "9823201234"
        };

        for (int i = 0; i < 20; i++) {
            String mId = String.format("MPBG-M%03d", (i + 1));
            String memberKey = "mem-" + (i + 1);
            Member m = new Member();
            m.setId(memberKey);
            m.setMemberId(mId);
            m.setRegistrationId(String.format("MEM-2026-%06d", (i + 1)));
            m.setGroupId(group.getId());
            m.setGroupName(group.getGroupName());
            m.setFullName(memberNames[i]);
            m.setFullNameMr(memberNamesMr[i]);
            m.setFullNameHi(memberNamesHi[i]);
            m.setGuardianName(memberNames[i].split(" ")[1] + " " + memberNames[i].split(" ")[2]);
            m.setGender("FEMALE");
            m.setDob(LocalDate.of(1985 + (i % 10), (i % 12) + 1, (i % 25) + 1));
            m.setMobileNumber(phoneNumbers[i]);
            m.setAlternateMobile("97650" + (10000 + i));
            m.setEmail("member." + (i + 1) + "@bachatgat.org");
            m.setAddress("House No. " + (10 + i) + ", Ward No. 2, Shirur");
            m.setVillage("Shirur");
            m.setTaluka("Shirur");
            m.setDistrict("Pune");
            m.setState("Maharashtra");
            m.setPinCode("412210");
            m.setOccupation((i % 2 == 0) ? "Dairy Farming" : "Agri-business / Tailoring");
            m.setJoiningDate(LocalDate.of(2023, 1, 15));
            m.setStatus(MemberStatus.ACTIVE);
            m.setMonthlyShareAmount(BigDecimal.valueOf(5000));
            m.setInitialShareAmount(BigDecimal.valueOf(2000));
            m.setCurrentShareBalance(m.getInitialShareAmount());
            m.setMembershipFee(BigDecimal.valueOf(200));
            m.setTotalSavingsBalance(m.getInitialShareAmount());
            m.setPendingSavings(i % 5 == 0 ? BigDecimal.valueOf(5000) : BigDecimal.ZERO);
            m.setPanNumber("ABCDE" + (1000 + i) + "F");
            m.setAadhaarReference("XXXXXXXX" + (1000 + i));
            m.setNomineeName(m.getGuardianName());
            m.setNomineeRelation("Spouse");
            m.setNomineeMobile(m.getAlternateMobile());
            m.setNomineeAddress(m.getAddress());
            m.setBankName("Bank of Maharashtra");
            m.setAccountNumber("6098765" + (1000 + i));
            m.setIfsc("MAHB0000123");
            m.setBranch("Shirur Main");
            m.setCreatedBy("admin");

            // Create Member User Account for the first member: user/user123, member/user123 and sunita/user123
            if (i == 0) {
                m.setHasLoginAccount(true);
                m.setLoginUsername("user");
                User memberUser = new User("user", passwordEncoder.encode("user123"), m.getEmail(), m.getFullName(), Role.MEMBER, group.getId(), m.getMemberId());
                memberUser.setId("usr-member-01");
                memberUser.setFullNameMr(m.getFullNameMr());
                memberUser.setFullNameHi(m.getFullNameHi());
                memberUser.setMobileNumber(m.getMobileNumber());
                memberUser.setDesignation("MEMBER");
                users.put(memberUser.getId(), memberUser);

                User directMemberUser = new User("member", passwordEncoder.encode("user123"), m.getEmail(), m.getFullName(), Role.MEMBER, group.getId(), m.getMemberId());
                directMemberUser.setId("usr-member-direct-01");
                directMemberUser.setFullNameMr(m.getFullNameMr());
                directMemberUser.setFullNameHi(m.getFullNameHi());
                directMemberUser.setMobileNumber(m.getMobileNumber());
                directMemberUser.setDesignation("MEMBER");
                users.put(directMemberUser.getId(), directMemberUser);

                User sunitaUser = new User("sunita", passwordEncoder.encode("user123"), m.getEmail(), m.getFullName(), Role.MEMBER, group.getId(), m.getMemberId());
                sunitaUser.setId("usr-sunita-01");
                sunitaUser.setFullNameMr(m.getFullNameMr());
                sunitaUser.setFullNameHi(m.getFullNameHi());
                sunitaUser.setMobileNumber(m.getMobileNumber());
                sunitaUser.setDesignation("MEMBER");
                users.put(sunitaUser.getId(), sunitaUser);
            }

            // Also seed demo user with firstLogin=true to test requirement 14 & 17 force password change
            if (i == 1) {
                m.setHasLoginAccount(true);
                m.setLoginUsername("newmember");
                User newMemberUser = new User("newmember", passwordEncoder.encode("tempPass123"), m.getEmail(), m.getFullName(), Role.USER, group.getId(), m.getMemberId());
                newMemberUser.setId("usr-newmember-02");
                newMemberUser.setFullNameMr(m.getFullNameMr());
                newMemberUser.setFullNameHi(m.getFullNameHi());
                newMemberUser.setMobileNumber(m.getMobileNumber());
                newMemberUser.setFirstLogin(true); // REQUIRED FIRST LOGIN FLAG
                users.put(newMemberUser.getId(), newMemberUser);
            } else if (i >= 2) {
                m.setHasLoginAccount(true);
                m.setLoginUsername(m.getMobileNumber());
                User genericMemberUser = new User(m.getMobileNumber(), passwordEncoder.encode("tempPass123"), m.getEmail(), m.getFullName(), Role.USER, group.getId(), m.getMemberId());
                genericMemberUser.setId("usr-member-" + (i + 1));
                genericMemberUser.setFullNameMr(m.getFullNameMr());
                genericMemberUser.setFullNameHi(m.getFullNameHi());
                genericMemberUser.setMobileNumber(m.getMobileNumber());
                genericMemberUser.setFirstLogin(true); // Mandatory first-login password change
                users.put(genericMemberUser.getId(), genericMemberUser);
            }

            members.put(m.getId(), m);
        }

        // 4. Seed Monthly Collection Records (Current Year 2026, Months: 1 through 10 - January to October)
        int currentYear = 2026;
        for (int month = 1; month <= 10; month++) {
            for (Member m : members.values()) {
                String bKey = group.getId() + "_" + m.getMemberId() + "_" + month + "_" + currentYear;
                CollectionRecord col = new CollectionRecord(group.getId(), m.getMemberId(), m.getFullName(), month, currentYear, BigDecimal.valueOf(5000));
                col.setId(bKey);
                col.setBusinessKey(bKey);
                col.setDueDate(LocalDate.of(currentYear, month, 10));

                if (month <= 6) {
                    // Keep the March record for M001 open so the manual
                    // payment flow has an unambiguous historical example.
                    if (month == 3 && m.getMemberId().endsWith("001")) {
                        col.setPaidAmount(BigDecimal.ZERO);
                        col.setPendingAmount(BigDecimal.valueOf(5000));
                        col.setStatus(CollectionStatus.PENDING);
                    } else {
                        col.setPaidAmount(BigDecimal.valueOf(5000));
                        col.setPendingAmount(BigDecimal.ZERO);
                        col.setStatus(CollectionStatus.PAID);
                        col.setPaymentDate(LocalDate.of(currentYear, month, 5));
                        col.setPaymentMethod(month % 2 == 0 ? "UPI" : "CASH");
                        col.setRecordedBy("admin");
                    }
                } else if (month == 7 || month == 8 || month == 9) {
                    // Leave M001 and M003 open in their exercised periods so
                    // payment and idempotency flows start from a clean state.
                    if (m.getMemberId().endsWith("001") || (month == 9 && m.getMemberId().endsWith("003"))) {
                        col.setPaidAmount(BigDecimal.ZERO);
                        col.setPendingAmount(BigDecimal.valueOf(5000));
                        col.setStatus(CollectionStatus.PENDING);
                    } else {
                        col.setPaidAmount(BigDecimal.valueOf(5000));
                        col.setPendingAmount(BigDecimal.ZERO);
                        col.setStatus(CollectionStatus.PAID);
                        col.setPaymentDate(LocalDate.of(currentYear, month, 6));
                        col.setPaymentMethod("UPI");
                        col.setRecordedBy("admin");
                    }
                } else {
                    // Month 10 (Current Month: October 2026)
                    if (m.getMemberId().endsWith("002")) {
                        col.setPaidAmount(BigDecimal.valueOf(5000));
                        col.setPendingAmount(BigDecimal.ZERO);
                        col.setStatus(CollectionStatus.PAID);
                        col.setPaymentDate(LocalDate.of(currentYear, month, 4));
                        col.setPaymentMethod("UPI");
                        col.setRecordedBy("admin");
                    } else if (m.getMemberId().endsWith("003")) {
                        col.setPaidAmount(BigDecimal.valueOf(3000));
                        col.setPendingAmount(BigDecimal.valueOf(2000));
                        col.setStatus(CollectionStatus.PARTIAL);
                        col.setPaymentDate(LocalDate.of(currentYear, month, 5));
                        col.setPaymentMethod("CASH");
                        col.setRecordedBy("admin");
                    } else {
                        col.setPaidAmount(BigDecimal.ZERO);
                        col.setPendingAmount(BigDecimal.valueOf(5000));
                        col.setStatus(CollectionStatus.PENDING);
                    }
                }
                collections.put(col.getId(), col);
            }
        }

        // 5. Seed Loan 1: Active Loan for Sunita Patil (MPBG-M001)
        Member sunita = members.get("mem-1");
        Loan loan1 = new Loan();
        loan1.setId("loan-001");
        loan1.setLoanId("LN-2026-001");
        loan1.setApplicationId("LA-2026-001");
        loan1.setGroupId(group.getId());
        loan1.setGroupName(group.getGroupName());
        loan1.setMemberId(sunita.getMemberId());
        loan1.setMemberName(sunita.getFullName());
        loan1.setPrincipalAmount(BigDecimal.valueOf(40000));
        loan1.setInterestRate(BigDecimal.valueOf(12.0));
        loan1.setDurationMonths(10);
        loan1.setInterestType("FLAT");
        
        // Calculations:
        // Flat interest: 40000 * 0.12 * (10/12) = 4000
        BigDecimal totalInterest1 = FinancialCalculator.calculateFlatInterest(BigDecimal.valueOf(40000), BigDecimal.valueOf(12.0), 10);
        loan1.setTotalInterest(totalInterest1);
        loan1.setTotalPayable(BigDecimal.valueOf(44000));
        loan1.setMonthlyInstallment(BigDecimal.valueOf(4400));
        loan1.setPrincipalPaid(BigDecimal.valueOf(16000));
        loan1.setInterestPaid(BigDecimal.valueOf(1600));
        loan1.setTotalPaid(BigDecimal.valueOf(17600));
        loan1.setOutstandingPrincipal(BigDecimal.valueOf(24000));
        loan1.setOutstandingInterest(BigDecimal.valueOf(2400));
        loan1.setTotalOutstanding(BigDecimal.valueOf(26400));
        loan1.setDisbursementDate(LocalDate.of(2025, 11, 10));
        loan1.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan1.setStatus(LoanStatus.ACTIVE);
        loan1.setPurpose("Dairy Buffalo Purchase / दुग्ध व्यवसाय");
        loan1.setCreatedBy("admin");
        loans.put(loan1.getId(), loan1);

        sunita.setActiveLoanId(loan1.getLoanId());
        sunita.setCurrentLoanOutstanding(loan1.getTotalOutstanding());
        sunita.setTotalLoanInterestPaid(loan1.getInterestPaid());

        // Repayment schedule for Loan 1
        List<LoanRepaymentSchedule> schedule1 = new ArrayList<>();
        for (int inst = 1; inst <= 10; inst++) {
            LoanRepaymentSchedule s = new LoanRepaymentSchedule();
            s.setId("sch-" + loan1.getId() + "-" + inst);
            s.setLoanId(loan1.getId());
            s.setGroupId(group.getId());
            s.setMemberId(sunita.getMemberId());
            s.setInstallmentNo(inst);
            s.setDueDate(loan1.getDisbursementDate().plusMonths(inst));
            s.setPrincipalAmount(BigDecimal.valueOf(4000));
            s.setInterestAmount(BigDecimal.valueOf(400));
            s.setTotalDue(BigDecimal.valueOf(4400));

            if (inst <= 4) {
                s.setPaidAmount(BigDecimal.valueOf(4400));
                s.setOutstandingAmount(BigDecimal.ZERO);
                s.setStatus(RepaymentStatus.PAID);
                s.setPaidDate(s.getDueDate().minusDays(2));
            } else if (inst == 5) {
                s.setPaidAmount(BigDecimal.ZERO);
                s.setOutstandingAmount(BigDecimal.valueOf(4400));
                s.setStatus(RepaymentStatus.DUE);
            } else {
                s.setPaidAmount(BigDecimal.ZERO);
                s.setOutstandingAmount(BigDecimal.valueOf(4400));
                s.setStatus(RepaymentStatus.UPCOMING);
            }
            schedule1.add(s);
        }
        loanSchedules.put(loan1.getId(), schedule1);

        // Seed Loan 2 for Group 1: Rekha Sanjay Shinde (MPBG-M002)
        Member rekha = members.get("mem-2");
        Loan loan2 = new Loan();
        loan2.setId("loan-002");
        loan2.setLoanId("LN-2026-002");
        loan2.setApplicationId("LA-2026-003");
        loan2.setGroupId(group.getId());
        loan2.setGroupName(group.getGroupName());
        loan2.setMemberId(rekha.getMemberId());
        loan2.setMemberName(rekha.getFullName());
        loan2.setPrincipalAmount(BigDecimal.valueOf(60000));
        loan2.setInterestRate(BigDecimal.valueOf(12.0));
        loan2.setDurationMonths(12);
        loan2.setInterestType("FLAT");
        loan2.setTotalInterest(BigDecimal.valueOf(7200));
        loan2.setTotalPayable(BigDecimal.valueOf(67200));
        loan2.setMonthlyInstallment(BigDecimal.valueOf(5600));
        loan2.setPrincipalPaid(BigDecimal.valueOf(20000));
        loan2.setInterestPaid(BigDecimal.valueOf(2400));
        loan2.setTotalPaid(BigDecimal.valueOf(22400));
        loan2.setOutstandingPrincipal(BigDecimal.valueOf(40000));
        loan2.setOutstandingInterest(BigDecimal.valueOf(4800));
        loan2.setTotalOutstanding(BigDecimal.valueOf(44800));
        loan2.setDisbursementDate(LocalDate.of(2025, 12, 10));
        loan2.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan2.setStatus(LoanStatus.ACTIVE);
        loan2.setPurpose("Agriculture Drip Irrigation / ठिबक सिंचन खरेदी");
        loan2.setCreatedBy("admin");
        loans.put(loan2.getId(), loan2);

        List<LoanRepaymentSchedule> schedule2 = com.bachatgat.util.FinancialCalculator.generateAmortizationSchedule(
                loan2.getPrincipalAmount(),
                loan2.getInterestRate(),
                loan2.getDurationMonths(),
                loan2.getDisbursementDate()
        );
        BigDecimal remPaid2 = loan2.getTotalPaid();
        for (LoanRepaymentSchedule item : schedule2) {
            if (remPaid2.compareTo(BigDecimal.ZERO) > 0) {
                if (remPaid2.compareTo(item.getTotalDue()) >= 0) {
                    item.setPaidAmount(item.getTotalDue());
                    item.setStatus(RepaymentStatus.PAID);
                    item.setOutstandingAmount(BigDecimal.ZERO);
                    remPaid2 = remPaid2.subtract(item.getTotalDue());
                } else {
                    item.setPaidAmount(remPaid2);
                    item.setOutstandingAmount(item.getTotalDue().subtract(remPaid2));
                    item.setStatus(RepaymentStatus.PARTIAL);
                    remPaid2 = BigDecimal.ZERO;
                }
            }
        }
        loanSchedules.put(loan2.getId(), schedule2);
        loanSchedules.put(loan2.getLoanId(), schedule2);

        rekha.setActiveLoanId(loan2.getLoanId());
        rekha.setCurrentLoanOutstanding(loan2.getTotalOutstanding());
        rekha.setTotalLoanInterestPaid(loan2.getInterestPaid());

        // Seed Loan 3 for Group 1: Vandana Pawar (MPBG-M007) - CLOSED Loan
        Member vandana = members.get("mem-7");
        Loan loan3 = new Loan();
        loan3.setId("loan-003");
        loan3.setLoanId("LN-2026-003");
        loan3.setApplicationId("LA-2025-099");
        loan3.setGroupId(group.getId());
        loan3.setGroupName(group.getGroupName());
        loan3.setMemberId(vandana.getMemberId());
        loan3.setMemberName(vandana.getFullName());
        loan3.setPrincipalAmount(BigDecimal.valueOf(25000));
        loan3.setInterestRate(BigDecimal.valueOf(12.0));
        loan3.setDurationMonths(6);
        loan3.setInterestType("FLAT");
        loan3.setTotalInterest(BigDecimal.valueOf(1500));
        loan3.setTotalPayable(BigDecimal.valueOf(26500));
        loan3.setMonthlyInstallment(BigDecimal.valueOf(4417));
        loan3.setPrincipalPaid(BigDecimal.valueOf(25000));
        loan3.setInterestPaid(BigDecimal.valueOf(1500));
        loan3.setTotalPaid(BigDecimal.valueOf(26500));
        loan3.setOutstandingPrincipal(BigDecimal.ZERO);
        loan3.setOutstandingInterest(BigDecimal.ZERO);
        loan3.setTotalOutstanding(BigDecimal.ZERO);
        loan3.setDisbursementDate(LocalDate.of(2025, 6, 10));
        loan3.setNextDueDate(null);
        loan3.setStatus(LoanStatus.CLOSED);
        loan3.setPurpose("Sewing & Tailoring Business / शिलाई व्यवसाय");
        loan3.setCreatedBy("admin");
        loans.put(loan3.getId(), loan3);

        // 6. Seed Loan Application (Pending Approval from Member Anita More)
        Member anita = members.get("mem-3");
        LoanApplication app1 = new LoanApplication();
        app1.setId("la-002");
        app1.setApplicationId("LA-2026-002");
        app1.setGroupId(group.getId());
        app1.setGroupName(group.getGroupName());
        app1.setMemberId(anita.getMemberId());
        app1.setMemberName(anita.getFullName());
        app1.setRequestedAmount(BigDecimal.valueOf(50000));
        app1.setPurpose("Higher Education for Daughter (Engineering Fees)");
        app1.setPreferredDurationMonths(12);
        app1.setOptionalMessage("Kindly sanction as early as possible. College fee submission deadline is next month.");
        app1.setStatus(LoanApplicationStatus.PENDING);
        app1.setCreatedAt(LocalDateTime.now().minusDays(3));
        loanApplications.put(app1.getId(), app1);

        // 7. Seed Transactions Ledger for Group 1
        Transaction t1 = new Transaction("TXN-2026-0001", group.getId(), sunita.getMemberId(), sunita.getFullName(),
                null, TransactionType.MEMBER_SAVING, BigDecimal.valueOf(5000), BigDecimal.valueOf(5000), BigDecimal.ZERO,
                LocalDate.of(2026, 3, 4), "CASH-REC-01", "March 2026 Monthly Regular Share Collection", "CASH", "admin");
        transactions.put(t1.getId(), t1);

        Transaction t2 = new Transaction("TXN-2026-0002", group.getId(), sunita.getMemberId(), sunita.getFullName(),
                loan1.getLoanId(), TransactionType.LOAN_REPAYMENT, BigDecimal.valueOf(4400), BigDecimal.valueOf(4000), BigDecimal.valueOf(400),
                LocalDate.of(2026, 3, 8), "UPI-UTR-98765432", "Installment #4 for Loan LN-2026-001", "UPI", "admin");
        transactions.put(t2.getId(), t2);

        Transaction t3 = new Transaction("TXN-2026-0003", group.getId(), null, null,
                null, TransactionType.EXPENSE, BigDecimal.valueOf(850), BigDecimal.ZERO, BigDecimal.ZERO,
                LocalDate.of(2026, 3, 1), "REC-STN-99", "Group meeting stationery and registers purchase", "CASH", "admin");
        transactions.put(t3.getId(), t3);

        // =========================================================================
        // GROUP 2: Savitribai Phule Mahila Bachat Gat (Baramati, Pune)
        // =========================================================================
        Group group2 = new Group();
        group2.setId("bg-002");
        group2.setGroupName("Savitribai Phule Bachat Gat");
        group2.setGroupNameMr("सावित्रीबाई फुले बचत गट");
        group2.setGroupNameHi("सावित्रीबाई फुले बचत समूह");
        group2.setRegistrationId("GR-2026-000002");
        group2.setBachatGatRegNumber("MH/SHG/45892");
        group2.setGroupCode("BG-2026-000002");
        group2.setOrganizationId("MAVIM-BARAMATI-12");
        group2.setFormationDate(LocalDate.of(2023, 6, 10));
        group2.setRegistrationDate(LocalDate.of(2023, 8, 15));
        group2.setVillage("Baramati");
        group2.setTaluka("Baramati");
        group2.setDistrict("Pune");
        group2.setState("Maharashtra");
        group2.setPinCode("413102");
        group2.setMeetingDay("Every 2nd Saturday");
        group2.setMeetingTime("11:00 AM");
        group2.setMeetingLocation("Mahila Vikas Bhavan, Baramati");
        group2.setMonthlyShareAmount(BigDecimal.valueOf(3000));
        group2.setDefaultInterestRate(BigDecimal.valueOf(12.0));
        group2.setGracePeriodDays(5);
        group2.setLateFeeAmount(BigDecimal.valueOf(50));
        group2.setCollectionDueDay(5);
        group2.setPresident("Meenakshi Shinde");
        group2.setPresidentNameMr("मीनाक्षी शिंदे");
        group2.setPresidentNameHi("मीनाक्षी शिंदे");
        group2.setSecretary("Priyanka Suresh Gholap");
        group2.setTreasurer("Jayashree Prakash Jagdale");
        group2.setContactNumber("9823311111");
        group2.setEmail("savitribai.shg@bachatgat.org");
        group2.setBankName("State Bank of India");
        group2.setBranch("Baramati Main");
        group2.setAccountNumber("38992014567");
        group2.setIfsc("SBIN0000321");
        group2.setUpiDetails("savitribaiphule@sbi");
        group2.setStatus("ACTIVE");
        group2.setActiveMembersCount(10);
        group2.setTotalSavingsBalance(BigDecimal.ZERO);
        group2.setTotalLoanOutstanding(BigDecimal.valueOf(61500));

        // Group 2 Dedicated Admin
        User group2Admin = new User("groupadmin2", passwordEncoder.encode("admin123"), "group2admin@bachatgat.org", "Meenakshi Shinde", Role.ADMIN, group2.getId(), null);
        group2Admin.setId("usr-groupadmin-02");
        group2Admin.setFullNameMr("मीनाक्षी शिंदे");
        group2Admin.setFullNameHi("मीनाक्षी शिंदे");
        group2Admin.setMobileNumber("9823311111");
        group2Admin.setDesignation("PRESIDENT");
        group2Admin.setFirstLogin(false);
        users.put(group2Admin.getId(), group2Admin);
        group2.setAssignedAdminId(group2Admin.getId());
        group2.setAssignedAdminName("Meenakshi Shinde");

        groups.put(group2.getId(), group2);

        // Group 2 Master Data
        GroupMasterData md2 = new GroupMasterData(group2.getId(), 1,
                BigDecimal.valueOf(3000), BigDecimal.valueOf(3000), BigDecimal.valueOf(12.0),
                Group.DEFAULT_LOAN_LIMIT, BigDecimal.valueOf(50), 10, 5, "SYSTEM_INIT");
        md2.setFinancialYear("2025-2026");
        md2.setDefaultLanguage("mr");
        masterDataMap.put(md2.getId(), md2);

        // Seed 10 Members for Group 2
        String[] g2Names = {
            "Meenakshi Anand Shinde", "Priyanka Suresh Gholap", "Jayashree Prakash Jagdale", "Sangita Deepak Kate",
            "Rupali Sandip Mane", "Rohini Vijay Gaikwad", "Manisha Rajendra Thorat", "Archana Sanjay Salunke",
            "Shobha Balasaheb Kokare", "Ashwini Ganesh Chavan"
        };
        String[] g2Phones = {
            "9823311111", "9823322222", "9823333333", "9823344444", "9823355555",
            "9823366666", "9823377777", "9823388888", "9823399999", "9823300000"
        };

        for (int i = 0; i < 10; i++) {
            String mId = String.format("SPBG-M%03d", (i + 1));
            String memberKey = "mem-g2-" + (i + 1);
            Member m = new Member();
            m.setId(memberKey);
            m.setMemberId(mId);
            m.setGroupId(group2.getId());
            m.setGroupName(group2.getGroupName());
            m.setFullName(g2Names[i]);
            m.setGuardianName(g2Names[i].split(" ")[1] + " " + g2Names[i].split(" ")[2]);
            m.setGender("FEMALE");
            m.setDob(LocalDate.of(1987 + (i % 8), (i % 12) + 1, (i % 26) + 1));
            m.setMobileNumber(g2Phones[i]);
            m.setEmail("member.g2." + (i + 1) + "@bachatgat.org");
            m.setAddress("Gat No. " + (20 + i) + ", Baramati Rural");
            m.setVillage("Baramati");
            m.setTaluka("Baramati");
            m.setDistrict("Pune");
            m.setState("Maharashtra");
            m.setPinCode("413102");
            m.setOccupation((i % 2 == 0) ? "Goat / Dairy Farming" : "Small Scale Agribusiness");
            m.setJoiningDate(LocalDate.of(2023, 6, 10));
            m.setStatus(MemberStatus.ACTIVE);
            m.setMonthlyShareAmount(BigDecimal.valueOf(3000));
            m.setInitialShareAmount(BigDecimal.valueOf(1500));
            m.setCurrentShareBalance(m.getInitialShareAmount());
            m.setMembershipFee(BigDecimal.valueOf(200));
            m.setTotalSavingsBalance(m.getInitialShareAmount());
            m.setPendingSavings(BigDecimal.ZERO);
            m.setPanNumber("SPBGM" + (2000 + i) + "K");
            m.setAadhaarReference("XXXXXXXX" + (2000 + i));
            m.setNomineeName(m.getGuardianName());
            m.setNomineeRelation("Spouse");
            m.setBankName("State Bank of India");
            m.setAccountNumber("389920" + (1000 + i));
            m.setIfsc("SBIN0000321");
            m.setBranch("Baramati Main");
            m.setCreatedBy("admin");
            members.put(m.getId(), m);

            // User account for Meenakshi (Group 2 President)
            if (i == 0) {
                User g2User = new User("meenakshi", passwordEncoder.encode("user123"), m.getEmail(), m.getFullName(), Role.USER, group2.getId(), m.getMemberId());
                g2User.setId("usr-meenakshi-01");
                g2User.setMobileNumber(m.getMobileNumber());
                users.put(g2User.getId(), g2User);
            }

            // Group 2 Monthly Collections (Months 1 through 10)
            for (int month = 1; month <= 10; month++) {
                String bKey = group2.getId() + "_" + m.getMemberId() + "_" + month + "_" + currentYear;
                CollectionRecord col = new CollectionRecord(group2.getId(), m.getMemberId(), m.getFullName(), month, currentYear, BigDecimal.valueOf(3000));
                col.setId(bKey);
                col.setBusinessKey(bKey);
                if (month < 10 || m.getMemberId().endsWith("001")) {
                    col.setPaidAmount(BigDecimal.valueOf(3000));
                    col.setPendingAmount(BigDecimal.ZERO);
                    col.setStatus(CollectionStatus.PAID);
                    col.setPaymentDate(LocalDate.of(currentYear, month, 4));
                    col.setPaymentMethod("UPI");
                    col.setRecordedBy("admin");
                } else {
                    col.setPaidAmount(BigDecimal.ZERO);
                    col.setPendingAmount(BigDecimal.valueOf(3000));
                    col.setStatus(CollectionStatus.PENDING);
                }
                collections.put(col.getId(), col);
            }
        }

        // Dedicated Secretary Login for Group 2, matching the President demo profile.
        User group2Secretary = new User("secretary2", passwordEncoder.encode("admin123"),
                "secretary2@bachatgat.org", "Priyanka Suresh Gholap", Role.SECRETARY,
                group2.getId(), "SPBG-M002");
        group2Secretary.setId("usr-secretary-02");
        group2Secretary.setFullNameMr("प्रियंका सुरेश घोलप");
        group2Secretary.setFullNameHi("प्रियंका सुरेश घोलप");
        group2Secretary.setMobileNumber("9823322222");
        group2Secretary.setDesignation("SECRETARY");
        group2Secretary.setFirstLogin(false);
        users.put(group2Secretary.getId(), group2Secretary);

        // Group 2 Loans:
        // Loan 4: Meenakshi Shinde (SPBG-M001)
        Member meenakshi = members.get("mem-g2-1");
        Loan loan4 = new Loan();
        loan4.setId("loan-011");
        loan4.setLoanId("LN-2026-011");
        loan4.setApplicationId("LA-2026-011");
        loan4.setGroupId(group2.getId());
        loan4.setGroupName(group2.getGroupName());
        loan4.setMemberId(meenakshi.getMemberId());
        loan4.setMemberName(meenakshi.getFullName());
        loan4.setPrincipalAmount(BigDecimal.valueOf(50000));
        loan4.setInterestRate(BigDecimal.valueOf(12.0));
        loan4.setDurationMonths(10);
        loan4.setInterestType("FLAT");
        loan4.setTotalInterest(BigDecimal.valueOf(5000));
        loan4.setTotalPayable(BigDecimal.valueOf(55000));
        loan4.setMonthlyInstallment(BigDecimal.valueOf(5500));
        loan4.setPrincipalPaid(BigDecimal.valueOf(20000));
        loan4.setInterestPaid(BigDecimal.valueOf(2000));
        loan4.setTotalPaid(BigDecimal.valueOf(22000));
        loan4.setOutstandingPrincipal(BigDecimal.valueOf(30000));
        loan4.setOutstandingInterest(BigDecimal.valueOf(3000));
        loan4.setTotalOutstanding(BigDecimal.valueOf(33000));
        loan4.setDisbursementDate(LocalDate.of(2025, 12, 10));
        loan4.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan4.setStatus(LoanStatus.ACTIVE);
        loan4.setPurpose("Goat Farming Setup / शेळीपालन व्यवसाय");
        loan4.setCreatedBy("admin");
        loans.put(loan4.getId(), loan4);

        meenakshi.setActiveLoanId(loan4.getLoanId());
        meenakshi.setCurrentLoanOutstanding(loan4.getTotalOutstanding());
        meenakshi.setTotalLoanInterestPaid(loan4.getInterestPaid());

        // Loan 5: Priyanka Gholap (SPBG-M002)
        Member priyanka = members.get("mem-g2-2");
        Loan loan5 = new Loan();
        loan5.setId("loan-012");
        loan5.setLoanId("LN-2026-012");
        loan5.setApplicationId("LA-2026-012");
        loan5.setGroupId(group2.getId());
        loan5.setGroupName(group2.getGroupName());
        loan5.setMemberId(priyanka.getMemberId());
        loan5.setMemberName(priyanka.getFullName());
        loan5.setPrincipalAmount(BigDecimal.valueOf(30000));
        loan5.setInterestRate(BigDecimal.valueOf(12.0));
        loan5.setDurationMonths(6);
        loan5.setInterestType("FLAT");
        loan5.setTotalInterest(BigDecimal.valueOf(1800));
        loan5.setTotalPayable(BigDecimal.valueOf(31800));
        loan5.setMonthlyInstallment(BigDecimal.valueOf(5300));
        loan5.setPrincipalPaid(BigDecimal.valueOf(15000));
        loan5.setInterestPaid(BigDecimal.valueOf(900));
        loan5.setTotalPaid(BigDecimal.valueOf(15900));
        loan5.setOutstandingPrincipal(BigDecimal.valueOf(15000));
        loan5.setOutstandingInterest(BigDecimal.valueOf(900));
        loan5.setTotalOutstanding(BigDecimal.valueOf(15900));
        loan5.setDisbursementDate(LocalDate.of(2026, 1, 10));
        loan5.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan5.setStatus(LoanStatus.ACTIVE);
        loan5.setPurpose("Flour Mill Machinery / घरगुती पिठाची गिरणी");
        loan5.setCreatedBy("admin");
        loans.put(loan5.getId(), loan5);

        priyanka.setActiveLoanId(loan5.getLoanId());
        priyanka.setCurrentLoanOutstanding(loan5.getTotalOutstanding());
        priyanka.setTotalLoanInterestPaid(loan5.getInterestPaid());

        // Loan 6: Rupali Mane (SPBG-M005)
        Member rupali = members.get("mem-g2-5");
        Loan loan6 = new Loan();
        loan6.setId("loan-013");
        loan6.setLoanId("LN-2026-013");
        loan6.setApplicationId("LA-2026-013");
        loan6.setGroupId(group2.getId());
        loan6.setGroupName(group2.getGroupName());
        loan6.setMemberId(rupali.getMemberId());
        loan6.setMemberName(rupali.getFullName());
        loan6.setPrincipalAmount(BigDecimal.valueOf(20000));
        loan6.setInterestRate(BigDecimal.valueOf(12.0));
        loan6.setDurationMonths(5);
        loan6.setInterestType("FLAT");
        loan6.setTotalInterest(BigDecimal.valueOf(1000));
        loan6.setTotalPayable(BigDecimal.valueOf(21000));
        loan6.setMonthlyInstallment(BigDecimal.valueOf(4200));
        loan6.setPrincipalPaid(BigDecimal.valueOf(8000));
        loan6.setInterestPaid(BigDecimal.valueOf(400));
        loan6.setTotalPaid(BigDecimal.valueOf(8400));
        loan6.setOutstandingPrincipal(BigDecimal.valueOf(12000));
        loan6.setOutstandingInterest(BigDecimal.valueOf(600));
        loan6.setTotalOutstanding(BigDecimal.valueOf(12600));
        loan6.setDisbursementDate(LocalDate.of(2026, 1, 15));
        loan6.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan6.setStatus(LoanStatus.ACTIVE);
        loan6.setPurpose("Children Education & School Fees / मुलांचे शैक्षणिक शुल्क");
        loan6.setCreatedBy("admin");
        loans.put(loan6.getId(), loan6);

        rupali.setActiveLoanId(loan6.getLoanId());
        rupali.setCurrentLoanOutstanding(loan6.getTotalOutstanding());
        rupali.setTotalLoanInterestPaid(loan6.getInterestPaid());

        // =========================================================================
        // GROUP 3: Laxmi Samruddhi Bachat Gat (Haveli / Hadapsar, Pune)
        // =========================================================================
        Group group3 = new Group();
        group3.setId("bg-003");
        group3.setGroupName("Laxmi Samruddhi Bachat Gat");
        group3.setGroupNameMr("लक्ष्मी समृद्धी बचत गट");
        group3.setGroupNameHi("लक्ष्मी समृद्धि बचत समूह");
        group3.setRegistrationId("GR-2026-000003");
        group3.setBachatGatRegNumber("MH/SHG/78914");
        group3.setGroupCode("BG-2026-000003");
        group3.setOrganizationId("MAVIM-HAVELI-45");
        group3.setFormationDate(LocalDate.of(2024, 1, 20));
        group3.setRegistrationDate(LocalDate.of(2024, 3, 5));
        group3.setVillage("Hadapsar");
        group3.setTaluka("Haveli");
        group3.setDistrict("Pune");
        group3.setState("Maharashtra");
        group3.setPinCode("411028");
        group3.setMeetingDay("Every 3rd Sunday");
        group3.setMeetingTime("03:00 PM");
        group3.setMeetingLocation("Samaj Mandir, Hadapsar");
        group3.setMonthlyShareAmount(BigDecimal.valueOf(2000));
        group3.setDefaultInterestRate(BigDecimal.valueOf(12.0));
        group3.setGracePeriodDays(5);
        group3.setLateFeeAmount(BigDecimal.valueOf(50));
        group3.setCollectionDueDay(5);
        group3.setPresident("Suman Gaikwad");
        group3.setPresidentNameMr("सुमन गायकवाड");
        group3.setPresidentNameHi("सुमन गायकवाड");
        group3.setSecretary("Surekha Maruti Jagtap");
        group3.setTreasurer("Vimal Pandurang Kamble");
        group3.setContactNumber("9823411111");
        group3.setEmail("laxmi.samruddhi@bachatgat.org");
        group3.setBankName("Bank of Baroda");
        group3.setBranch("Hadapsar Branch");
        group3.setAccountNumber("451201998877");
        group3.setIfsc("BARB0HADAPS");
        group3.setUpiDetails("laxmisamruddhi@barodampay");
        group3.setStatus("ACTIVE");
        group3.setActiveMembersCount(10);
        group3.setTotalSavingsBalance(BigDecimal.ZERO);
        group3.setTotalLoanOutstanding(BigDecimal.valueOf(36875));

        // Group 3 Dedicated Admin
        User group3Admin = new User("groupadmin3", passwordEncoder.encode("admin123"), "group3admin@bachatgat.org", "Suman Gaikwad", Role.ADMIN, group3.getId(), null);
        group3Admin.setId("usr-groupadmin-03");
        group3Admin.setFullNameMr("सुमन गायकवाड");
        group3Admin.setFullNameHi("सुमन गायकवाड");
        group3Admin.setMobileNumber("9823411111");
        group3Admin.setDesignation("PRESIDENT");
        group3Admin.setFirstLogin(false);
        users.put(group3Admin.getId(), group3Admin);
        group3.setAssignedAdminId(group3Admin.getId());
        group3.setAssignedAdminName("Suman Gaikwad");

        groups.put(group3.getId(), group3);

        // Group 3 Master Data
        GroupMasterData md3 = new GroupMasterData(group3.getId(), 1,
                BigDecimal.valueOf(2000), BigDecimal.valueOf(2000), BigDecimal.valueOf(12.0),
                Group.DEFAULT_LOAN_LIMIT, BigDecimal.valueOf(50), 10, 5, "SYSTEM_INIT");
        md3.setFinancialYear("2025-2026");
        md3.setDefaultLanguage("mr");
        masterDataMap.put(md3.getId(), md3);

        // Seed 10 Members for Group 3
        String[] g3Names = {
            "Suman Dattatray Gaikwad", "Surekha Maruti Jagtap", "Vimal Pandurang Kamble", "Renuka Santosh Nalawade",
            "Pallavi Sunil Shitole", "Sarika Balu Gholap", "Anuradha Anil Kadam", "Deepali Vilas Magar",
            "Shital Mohan Tupe", "Rohini Dnyaneshwar Landge"
        };
        String[] g3Phones = {
            "9823411111", "9823422222", "9823433333", "9823444444", "9823455555",
            "9823466666", "9823477777", "9823488888", "9823499999", "9823400000"
        };

        for (int i = 0; i < 10; i++) {
            String mId = String.format("LSBG-M%03d", (i + 1));
            String memberKey = "mem-g3-" + (i + 1);
            Member m = new Member();
            m.setId(memberKey);
            m.setMemberId(mId);
            m.setGroupId(group3.getId());
            m.setGroupName(group3.getGroupName());
            m.setFullName(g3Names[i]);
            m.setGuardianName(g3Names[i].split(" ")[1] + " " + g3Names[i].split(" ")[2]);
            m.setGender("FEMALE");
            m.setDob(LocalDate.of(1989 + (i % 7), (i % 12) + 1, (i % 27) + 1));
            m.setMobileNumber(g3Phones[i]);
            m.setEmail("member.g3." + (i + 1) + "@bachatgat.org");
            m.setAddress("Galli No. " + (5 + i) + ", Hadapsar, Pune");
            m.setVillage("Hadapsar");
            m.setTaluka("Haveli");
            m.setDistrict("Pune");
            m.setState("Maharashtra");
            m.setPinCode("411028");
            m.setOccupation((i % 2 == 0) ? "Vegetable & Fruit Retail" : "Home-made Food / Papad Masala");
            m.setJoiningDate(LocalDate.of(2024, 1, 20));
            m.setStatus(MemberStatus.ACTIVE);
            m.setMonthlyShareAmount(BigDecimal.valueOf(2000));
            m.setInitialShareAmount(BigDecimal.valueOf(1000));
            m.setCurrentShareBalance(m.getInitialShareAmount());
            m.setMembershipFee(BigDecimal.valueOf(200));
            m.setTotalSavingsBalance(m.getInitialShareAmount());
            m.setPendingSavings(BigDecimal.ZERO);
            m.setPanNumber("LSBGM" + (3000 + i) + "P");
            m.setAadhaarReference("XXXXXXXX" + (3000 + i));
            m.setNomineeName(m.getGuardianName());
            m.setNomineeRelation("Spouse");
            m.setBankName("Bank of Baroda");
            m.setAccountNumber("451201" + (1000 + i));
            m.setIfsc("BARB0HADAPS");
            m.setBranch("Hadapsar Branch");
            m.setCreatedBy("admin");
            members.put(m.getId(), m);

            // User account for Suman (Group 3 President)
            if (i == 0) {
                User g3User = new User("suman", passwordEncoder.encode("user123"), m.getEmail(), m.getFullName(), Role.USER, group3.getId(), m.getMemberId());
                g3User.setId("usr-suman-01");
                g3User.setMobileNumber(m.getMobileNumber());
                users.put(g3User.getId(), g3User);
            }

            // Group 3 Monthly Collections (Months 1 through 10)
            for (int month = 1; month <= 10; month++) {
                String bKey = group3.getId() + "_" + m.getMemberId() + "_" + month + "_" + currentYear;
                CollectionRecord col = new CollectionRecord(group3.getId(), m.getMemberId(), m.getFullName(), month, currentYear, BigDecimal.valueOf(2000));
                col.setId(bKey);
                col.setBusinessKey(bKey);
                if (month < 10 || m.getMemberId().endsWith("001")) {
                    col.setPaidAmount(BigDecimal.valueOf(2000));
                    col.setPendingAmount(BigDecimal.ZERO);
                    col.setStatus(CollectionStatus.PAID);
                    col.setPaymentDate(LocalDate.of(currentYear, month, 2));
                    col.setPaymentMethod("CASH");
                    col.setRecordedBy("admin");
                } else {
                    col.setPaidAmount(BigDecimal.ZERO);
                    col.setPendingAmount(BigDecimal.valueOf(2000));
                    col.setStatus(CollectionStatus.PENDING);
                }
                collections.put(col.getId(), col);
            }
        }

        // Reconcile all demo balances after every seeded collection has been
        // created. Only paid monthly bachat is included; pending amounts are
        // deliberately excluded from accumulated savings.
        reconcileSeededSavingsFromCollections();

        // Dedicated Secretary Login for Group 3, matching the President demo profile.
        User group3Secretary = new User("secretary3", passwordEncoder.encode("admin123"),
                "secretary3@bachatgat.org", "Surekha Maruti Jagtap", Role.SECRETARY,
                group3.getId(), "LSBG-M002");
        group3Secretary.setId("usr-secretary-03");
        group3Secretary.setFullNameMr("सुरेखा मारुती जगताप");
        group3Secretary.setFullNameHi("सुरेखा मारुती जगताप");
        group3Secretary.setMobileNumber("9823422222");
        group3Secretary.setDesignation("SECRETARY");
        group3Secretary.setFirstLogin(false);
        users.put(group3Secretary.getId(), group3Secretary);

        // Group 3 Loans:
        // Loan 7: Suman Gaikwad (LSBG-M001)
        Member suman = members.get("mem-g3-1");
        Loan loan7 = new Loan();
        loan7.setId("loan-021");
        loan7.setLoanId("LN-2026-021");
        loan7.setApplicationId("LA-2026-021");
        loan7.setGroupId(group3.getId());
        loan7.setGroupName(group3.getGroupName());
        loan7.setMemberId(suman.getMemberId());
        loan7.setMemberName(suman.getFullName());
        loan7.setPrincipalAmount(BigDecimal.valueOf(35000));
        loan7.setInterestRate(BigDecimal.valueOf(12.0));
        loan7.setDurationMonths(8);
        loan7.setInterestType("REDUCING");
        loan7.setTotalInterest(BigDecimal.valueOf(1751));
        loan7.setTotalPayable(BigDecimal.valueOf(36751));
        loan7.setMonthlyInstallment(BigDecimal.valueOf(4725));
        loan7.setPrincipalPaid(BigDecimal.valueOf(13125));
        loan7.setInterestPaid(BigDecimal.valueOf(1050));
        loan7.setTotalPaid(BigDecimal.valueOf(14175));
        loan7.setOutstandingPrincipal(BigDecimal.valueOf(21875));
        loan7.setOutstandingInterest(BigDecimal.valueOf(701));
        loan7.setTotalOutstanding(BigDecimal.valueOf(22576));
        loan7.setDisbursementDate(LocalDate.of(2025, 12, 20));
        loan7.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan7.setStatus(LoanStatus.ACTIVE);
        loan7.setPurpose("Vegetable Retail Stall / भाजीपाला व फळे किरकोळ व्यवसाय");
        loan7.setCreatedBy("admin");
        loans.put(loan7.getId(), loan7);

        suman.setActiveLoanId(loan7.getLoanId());
        suman.setCurrentLoanOutstanding(loan7.getTotalOutstanding());
        suman.setTotalLoanInterestPaid(loan7.getInterestPaid());

        // Loan 8: Surekha Jagtap (LSBG-M002)
        Member surekha = members.get("mem-g3-2");
        Loan loan8 = new Loan();
        loan8.setId("loan-022");
        loan8.setLoanId("LN-2026-022");
        loan8.setApplicationId("LA-2026-022");
        loan8.setGroupId(group3.getId());
        loan8.setGroupName(group3.getGroupName());
        loan8.setMemberId(surekha.getMemberId());
        loan8.setMemberName(surekha.getFullName());
        loan8.setPrincipalAmount(BigDecimal.valueOf(25000));
        loan8.setInterestRate(BigDecimal.valueOf(12.0));
        loan8.setDurationMonths(6);
        loan8.setInterestType("REDUCING");
        loan8.setTotalInterest(BigDecimal.valueOf(875));
        loan8.setTotalPayable(BigDecimal.valueOf(25875));
        loan8.setMonthlyInstallment(BigDecimal.valueOf(4417));
        loan8.setPrincipalPaid(BigDecimal.valueOf(12500));
        loan8.setInterestPaid(BigDecimal.valueOf(750));
        loan8.setTotalPaid(BigDecimal.valueOf(13250));
        loan8.setOutstandingPrincipal(BigDecimal.valueOf(12500));
        loan8.setOutstandingInterest(BigDecimal.valueOf(125));
        loan8.setTotalOutstanding(BigDecimal.valueOf(12625));
        loan8.setDisbursementDate(LocalDate.of(2026, 1, 20));
        loan8.setNextDueDate(LocalDate.of(2026, 4, 10));
        loan8.setStatus(LoanStatus.ACTIVE);
        loan8.setPurpose("Home Spices & Papad Processing / गृह उद्योग मसाला व पापड");
        loan8.setCreatedBy("admin");
        loans.put(loan8.getId(), loan8);

        surekha.setActiveLoanId(loan8.getLoanId());
        surekha.setCurrentLoanOutstanding(loan8.getTotalOutstanding());
        surekha.setTotalLoanInterestPaid(loan8.getInterestPaid());

        // 8. Seed Audit Log
        AuditLog al1 = new AuditLog(group.getId(), "usr-admin-01", "admin", "LOAN_APPROVED", "LOAN",
                "LN-2026-001", "PENDING_APPROVAL", "ACTIVE - Rs 40,000 sanctioned", "127.0.0.1");
        auditLogs.put(al1.getId(), al1);

        // 9. Seed System Notifications
        SystemNotification notif1 = new SystemNotification(group.getId(), null, "ADMIN",
                "New Loan Application Received", "Member Anita More has submitted loan application for ₹50,000.", "LOAN_APPLICATION");
        notifications.put(notif1.getId(), notif1);

        SystemNotification notif2 = new SystemNotification(group.getId(), "usr-member-01", "USER",
                "Monthly Bachat Due Reminder", "March monthly bachat collection of ₹5,000 is due on 10th March.", "COLLECTION_DUE");
        notifications.put(notif2.getId(), notif2);

        // 10. Seed Group Expense
        GroupExpense exp1 = new GroupExpense(group.getId(), "STATIONERY", "Register, Passbooks and receipt books purchase",
                BigDecimal.valueOf(850), LocalDate.of(2026, 3, 1), "CASH", "Patil Stationery Mart", "admin");
        expenses.put(exp1.getId(), exp1);

        // 11. Seed Meeting
        MeetingRecord mtg1 = new MeetingRecord();
        mtg1.setId("mtg-001");
        mtg1.setGroupId(group.getId());
        mtg1.setMeetingDate(LocalDate.of(2026, 3, 1));
        mtg1.setMeetingTime("10:30 AM");
        mtg1.setLocation("Gram Panchayat Hall, Shirur");
        mtg1.setAgenda("Monthly share collection, review of education loan application, and annual audit preparation");
        mtg1.setMinutes("All 18 present members deposited their monthly bachat. Loan application of Anita More discussed and scheduled for sanction.");
        mtg1.setConductedBy("Sunita Patil (President)");
        for (int i = 1; i <= 18; i++) {
            mtg1.getAttendeeMemberIds().add(String.format("MPBG-M%03d", i));
        }
        meetings.put(mtg1.getId(), mtg1);

        // 12. Seed Group Master Data (Version 1)
        GroupMasterData md1 = new GroupMasterData(group.getId(), 1,
                BigDecimal.valueOf(5000), BigDecimal.valueOf(4100), BigDecimal.valueOf(12.0),
                Group.DEFAULT_LOAN_LIMIT, BigDecimal.valueOf(100), 10, 5, "SYSTEM_INIT");
        md1.setFinancialYear("2025-2026");
        md1.setDefaultLanguage("mr");
        masterDataMap.put(md1.getId(), md1);

        // 13. Seed Other Group Income
        GroupIncome inc1 = new GroupIncome(group.getId(), "BANK_INTEREST", "Bank savings account quarterly interest credited",
                BigDecimal.valueOf(1850), LocalDate.of(2026, 2, 28), "BANK_TRANSFER", "BANK-INT-Q4-2026", "GROUP_LEVEL_ONLY", "admin");
        incomes.put(inc1.getId(), inc1);
    }

    /**
     * Keeps demo balances consistent with the seeded collection ledger.
     * Monthly bachat is a recurring amount; accumulated savings is the initial
     * contribution plus paid collection amounts, not a hard-coded multiple of
     * the monthly amount.
     */
    private void reconcileSeededSavingsFromCollections() {
        for (Member member : members.values()) {
            BigDecimal initial = member.getInitialShareAmount() != null
                    ? member.getInitialShareAmount() : BigDecimal.ZERO;
            BigDecimal paidBachat = collections.values().stream()
                    .filter(collection -> member.getGroupId().equals(collection.getGroupId())
                            && member.getMemberId().equals(collection.getMemberId()))
                    .map(CollectionRecord::getPaidAmount)
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);

            BigDecimal accumulatedSavings = initial.add(paidBachat);
            member.setCurrentShareBalance(accumulatedSavings);
            member.setTotalSavingsBalance(accumulatedSavings);

            BigDecimal pending = collections.values().stream()
                    .filter(collection -> member.getGroupId().equals(collection.getGroupId())
                            && member.getMemberId().equals(collection.getMemberId()))
                    .map(CollectionRecord::getPendingAmount)
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            member.setPendingSavings(pending);
        }

        for (Group group : groups.values()) {
            BigDecimal groupSavings = members.values().stream()
                    .filter(member -> group.getId().equals(member.getGroupId()))
                    .map(Member::getTotalSavingsBalance)
                    .filter(Objects::nonNull)
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            group.setTotalSavingsBalance(groupSavings);
        }
    }
}

