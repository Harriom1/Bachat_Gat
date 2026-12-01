package com.bachatgat.service;

import com.bachatgat.dto.MasterDataDTO;
import com.bachatgat.exception.ResourceNotFoundException;
import com.bachatgat.model.Group;
import com.bachatgat.model.GroupMasterData;
import com.bachatgat.model.Member;
import com.bachatgat.repository.FirestoreDataService;
import com.bachatgat.util.FinancialCalculator;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@Service
public class MasterDataService {

    private final FirestoreDataService dataService;
    private final AuditService auditService;

    public MasterDataService(FirestoreDataService dataService, AuditService auditService) {
        this.dataService = dataService;
        this.auditService = auditService;
    }

    public GroupMasterData getMasterData(String groupId) {
        return getLatestMasterData(groupId);
    }

    public GroupMasterData getLatestMasterData(String groupId) {
        return dataService.getLatestMasterDataByGroupId(groupId)
                .orElseGet(() -> dataService.saveMasterData(initialRules(groupId)));
    }

    private GroupMasterData initialRules(String groupId) {
        Group group = dataService.findGroupById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Group not found with ID: " + groupId));
        GroupMasterData rules = new GroupMasterData(groupId, 1, group.getMonthlyShareAmount(),
                BigDecimal.valueOf(4100), group.getDefaultInterestRate(), group.getMaxLoanAmount(),
                group.getLateFeeAmount(), group.getCollectionDueDay(), group.getGracePeriodDays(), "AUTO_INITIALIZED");
        rules.setLoanInterestType(group.getLoanInterestType());
        rules.setMonthlyLoanInterestRate(group.getMonthlyLoanInterestRate());
        rules.setLoanLatePenalty(group.getLoanLatePenalty());
        rules.setMaxLoanAmountPerMember(group.getMaxLoanAmountPerMember());
        rules.setMaxOutstandingLoanAmount(group.getMaxOutstandingLoanAmount());
        rules.setAllowMultipleLoans(group.isAllowMultipleLoans());
        rules.setMaxActiveLoans(group.getMaxActiveLoans());
        return rules;
    }

    public List<GroupMasterData> getMasterDataHistory(String groupId) {
        List<GroupMasterData> list = dataService.getAllMasterDataVersions(groupId);
        if (list.isEmpty()) {
            getLatestMasterData(groupId);
            return dataService.getAllMasterDataVersions(groupId);
        }
        return list;
    }

    public GroupMasterData getMasterDataForDate(String groupId, LocalDate collectionDate) {
        return dataService.getMasterDataForDate(groupId, collectionDate)
                .orElseGet(() -> getLatestMasterData(groupId));
    }

    public GroupMasterData getCurrentLoanRules(String groupId) {
        return dataService.getCurrentLoanRules(groupId).orElseGet(() -> initialRules(groupId));
    }

    public GroupMasterData updateMasterData(String groupId, MasterDataDTO dto, String adminUsername) {
        MonthlyBachatCalendar.validateDueDay(dto.getCollectionDueDay());
        GroupMasterData current = getLatestMasterData(groupId);
        int nextVersion = current.getVersion() + 1;

        BigDecimal groupLoanCapacity = dto.getMaxLoanAmount() != null
                ? dto.getMaxLoanAmount() : current.getMaxLoanAmount();
        BigDecimal memberLoanLimit = dto.getMaxLoanAmountPerMember() != null
                ? dto.getMaxLoanAmountPerMember() : current.getMaxLoanAmountPerMember();
        if (groupLoanCapacity != null && groupLoanCapacity.signum() <= 0) {
            throw new IllegalArgumentException("Maximum group loan capacity must be greater than zero.");
        }
        if (memberLoanLimit != null && memberLoanLimit.signum() <= 0) {
            throw new IllegalArgumentException("Maximum loan per member must be greater than zero.");
        }
        if (dto.getMaxOutstandingLoanAmount() != null && dto.getMaxOutstandingLoanAmount().signum() <= 0) {
            throw new IllegalArgumentException("Maximum outstanding loan balance must be greater than zero.");
        }
        boolean groupCapacityChanged = dto.getMaxLoanAmount() != null
                && (current.getMaxLoanAmount() == null
                    || dto.getMaxLoanAmount().compareTo(current.getMaxLoanAmount()) != 0);
        if (groupCapacityChanged && dto.getMaxLoanAmountPerMember() == null && memberLoanLimit != null) {
            // Older callers send only a group ceiling. Keep their single-ceiling updates valid.
            memberLoanLimit = memberLoanLimit.min(groupLoanCapacity);
        }
        boolean memberLimitChanged = dto.getMaxLoanAmountPerMember() != null
                && (current.getMaxLoanAmountPerMember() == null
                    || dto.getMaxLoanAmountPerMember().compareTo(current.getMaxLoanAmountPerMember()) != 0);
        // Older data may already contain an inconsistent pair. Do not block an
        // unrelated monthly-bachat change, but reject any new loan-limit change
        // that would create or preserve an invalid relationship.
        if ((groupCapacityChanged || memberLimitChanged)
                && groupLoanCapacity != null && memberLoanLimit != null
                && memberLoanLimit.compareTo(groupLoanCapacity) > 0) {
            throw new IllegalArgumentException("Maximum loan per member cannot exceed the group's maximum loan capacity.");
        }

        LocalDate effectiveFrom = dto.getEffectiveFrom() != null
                ? dto.getEffectiveFrom().withDayOfMonth(1)
                : LocalDate.now().plusMonths(1).withDayOfMonth(1);
        LocalDate currentEffectiveMonth = current.getEffectiveFrom() != null
                ? current.getEffectiveFrom().withDayOfMonth(1) : LocalDate.now().withDayOfMonth(1);
        if (effectiveFrom.isBefore(currentEffectiveMonth)) {
            throw new IllegalArgumentException("Monthly Bachat changes cannot start before the current configuration");
        }

        BigDecimal penalty = dto.getLoanLatePenalty();
        BigDecimal previousPenalty = current.getLoanLatePenalty() != null ? current.getLoanLatePenalty()
                : dataService.findGroupById(groupId).orElseThrow().getLoanLatePenalty();
        if (penalty != null && (penalty.signum() < 0 || penalty.stripTrailingZeros().scale() > 2)) {
            throw new IllegalArgumentException("Overdue EMI penalty must be a non-negative amount in whole paise.");
        }
        if (penalty != null && penalty.compareTo(previousPenalty) != 0
                && effectiveFrom.isBefore(MonthlyBachatCalendar.today().plusMonths(1).withDayOfMonth(1))) {
            throw new IllegalArgumentException("Overdue EMI penalty changes take effect from a future month.");
        }

        BigDecimal previousRate;
        if (current.getMonthlyLoanInterestRate() == null && current.getLoanInterestRate() == null) {
            Group registeredGroup = dataService.findGroupById(groupId).orElseThrow();
            previousRate = FinancialCalculator.monthlyRate(registeredGroup.getMonthlyLoanInterestRate(), registeredGroup.getDefaultInterestRate());
        } else {
            previousRate = FinancialCalculator.monthlyRate(current.getMonthlyLoanInterestRate(), current.getLoanInterestRate());
        }
        BigDecimal proposedRate = dto.getMonthlyLoanInterestRate() != null
                ? FinancialCalculator.validateMonthlyRate(dto.getMonthlyLoanInterestRate())
                : dto.getLoanInterestRate() != null
                    ? FinancialCalculator.monthlyRate(null, dto.getLoanInterestRate()) : previousRate;
        if (proposedRate.signum() < 0) throw new IllegalArgumentException("Loan interest must be non-negative.");
        if (proposedRate.compareTo(previousRate) != 0
                && effectiveFrom.isBefore(MonthlyBachatCalendar.today().plusMonths(1).withDayOfMonth(1))) {
            throw new IllegalArgumentException("Loan interest rate changes take effect from a future month.");
        }

        // Build the replacement before archiving the current version. This keeps
        // one active rule available if persistence of the new version fails.
        GroupMasterData newMd = new GroupMasterData();
        newMd.setId(groupId + "_v" + nextVersion);
        newMd.setGroupId(groupId);
        newMd.setVersion(nextVersion);
        newMd.setEffectiveFrom(effectiveFrom);
        newMd.setActive(true);
        newMd.setCreatedBy(adminUsername);

        newMd.setMonthlyBachatAmount(dto.getMonthlyBachatAmount() != null ? dto.getMonthlyBachatAmount() : current.getMonthlyBachatAmount());
        newMd.setDefaultLoanEmiAmount(dto.getDefaultLoanEmiAmount() != null ? dto.getDefaultLoanEmiAmount() : current.getDefaultLoanEmiAmount());
        newMd.setMonthlyLoanInterestRate(proposedRate);
        newMd.setLoanInterestRate(proposedRate.multiply(BigDecimal.valueOf(12)));
        newMd.setLoanInterestType(dto.getLoanInterestType() != null ? dto.getLoanInterestType() : current.getLoanInterestType());
        newMd.setDefaultLoanDurationMonths(dto.getDefaultLoanDurationMonths() != null ? dto.getDefaultLoanDurationMonths() : current.getDefaultLoanDurationMonths());
        newMd.setMaxLoanAmount(groupLoanCapacity);
        newMd.setMaxLoanAmountPerMember(memberLoanLimit);
        newMd.setMaxOutstandingLoanAmount(dto.getMaxOutstandingLoanAmount() != null ? dto.getMaxOutstandingLoanAmount() : current.getMaxOutstandingLoanAmount());
        newMd.setAllowMultipleLoans(current.isAllowMultipleLoans());
        newMd.setMaxActiveLoans(current.getMaxActiveLoans());
        newMd.setLoanLatePenalty(penalty != null ? penalty : previousPenalty);
        newMd.setLatePaymentFee(dto.getLatePaymentFee() != null ? dto.getLatePaymentFee() : current.getLatePaymentFee());
        newMd.setCollectionDueDay(dto.getCollectionDueDay() != null ? dto.getCollectionDueDay() : current.getCollectionDueDay());
        newMd.setGracePeriodDays(dto.getGracePeriodDays() != null ? dto.getGracePeriodDays() : current.getGracePeriodDays());
        newMd.setMembershipFee(dto.getMembershipFee() != null ? dto.getMembershipFee() : current.getMembershipFee());
        newMd.setFinancialYear(dto.getFinancialYear() != null ? dto.getFinancialYear() : current.getFinancialYear());
        newMd.setCurrency(dto.getCurrency() != null ? dto.getCurrency() : current.getCurrency());
        newMd.setDefaultLanguage(dto.getDefaultLanguage() != null ? dto.getDefaultLanguage() : current.getDefaultLanguage());
        newMd.setUpdateScope(dto.getUpdateScope() != null ? dto.getUpdateScope() : "FUTURE_ONLY");
        newMd.setNotes(dto.getNotes());

        GroupMasterData saved = dataService.saveMasterData(newMd);

        // Archive previous version only after the replacement is stored.
        current.setActive(false);
        current.setEffectiveTo(effectiveFrom.minusDays(1));
        dataService.saveMasterData(current);

        // Keep the Group fields as the currently effective fallback. A future
        // version must not change today's UI or calculations before its
        // effective month; date-based master-data lookup handles the future.
        Group group = dataService.findGroupById(groupId).orElse(null);
        boolean effectiveNow = !effectiveFrom.isAfter(LocalDate.now().withDayOfMonth(1));
        if (group != null && effectiveNow) {
            if (newMd.getMonthlyBachatAmount() != null) group.setMonthlyBachatAmount(newMd.getMonthlyBachatAmount());
            if (newMd.getLoanInterestType() != null) group.setLoanInterestType(newMd.getLoanInterestType());
            if (newMd.getMaxLoanAmount() != null) group.setMaxLoanAmount(newMd.getMaxLoanAmount());
            if (newMd.getMaxLoanAmountPerMember() != null) group.setMaxLoanAmountPerMember(newMd.getMaxLoanAmountPerMember());
            if (newMd.getMaxOutstandingLoanAmount() != null) group.setMaxOutstandingLoanAmount(newMd.getMaxOutstandingLoanAmount());
            if (newMd.getLatePaymentFee() != null) group.setLateFeeAmount(newMd.getLatePaymentFee());
            if (newMd.getGracePeriodDays() > 0) group.setGracePeriodDays(newMd.getGracePeriodDays());
            dataService.saveGroup(group);
        }

        // BEHAVIOUR HANDLING (Section 8)
        // If update scope applies to existing records or both:
        String scope = newMd.getUpdateScope();
        if (effectiveNow && ("EXISTING_ONLY".equalsIgnoreCase(scope) || "BOTH".equalsIgnoreCase(scope))) {
            // Update active members' monthly bachat amount without corrupting historical collections
            List<Member> activeMembers = dataService.getMembersByGroupId(groupId);
            for (Member m : activeMembers) {
                if (dto.getMonthlyBachatAmount() != null) {
                    m.setMonthlyBachatAmount(dto.getMonthlyBachatAmount());
                }
                dataService.saveMember(m);
            }
        }

        auditService.log(
                groupId, adminUsername, adminUsername,
                "MASTER_DATA_CHANGED", "GroupMasterData",
                saved.getId(), "v" + current.getVersion(),
                "v" + saved.getVersion() + " (Scope: " + scope + ", Monthly Bachat: ₹" + saved.getMonthlyBachatAmount() +
                        ", Rate: " + saved.getMonthlyLoanInterestRate() + "% per month)",
                "127.0.0.1"
        );

        return saved;
    }
}
