package com.vekalet.delegation;

import com.vekalet.user.RoleName;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * Java 25 sealed hierarchy representing delegation domain invariant outcomes.
 *
 * Domain invariants:
 *  - Direct delegation only (non-transitive): ONLY TEAM_LEAD -> PO.
 *  - No onward delegation: a PO holding an active delegation cannot delegate further.
 *  - No self-delegation and no graph cycles.
 *  - Half-open validity interval [startDate, endDate) with endDate strictly after startDate.
 *  - Duration bounded by configurable maximum policy (default 90 days).
 *  - No overlapping active delegation for the same (grantor, delegatee) pair.
 */
public sealed interface DelegationRuleResult
        permits DelegationRuleResult.Allowed, DelegationRuleResult.Denied {

    record Allowed() implements DelegationRuleResult {
    }

    record Denied(String code, String message) implements DelegationRuleResult {
    }

    static DelegationRuleResult validateGrant(
            Long fromUserId,
            RoleName fromRole,
            Long toUserId,
            RoleName toRole,
            LocalDateTime startDate,
            LocalDateTime endDate,
            long maxDurationDays,
            boolean createsCycle,
            boolean hasOverlappingDelegation
    ) {
        if (fromUserId.equals(toUserId)) {
            return new Denied("SELF_DELEGATION", "Kullanıcı kendisine vekalet veremez.");
        }
        if (fromRole != RoleName.TEAM_LEAD) {
            return new Denied(
                    "GRANTOR_NOT_TEAM_LEAD",
                    "Sadece TEAM_LEAD rolündeki kullanıcılar vekalet verebilir (alt vekalet devri kapalıdır). Mevcut rol: " + fromRole
            );
        }
        if (toRole != RoleName.PO) {
            return new Denied(
                    "DELEGATE_NOT_PO",
                    "Vekalet yalnızca PO rolündeki kullanıcılara verilebilir. Hedef rol: " + toRole
            );
        }
        if (startDate == null || endDate == null || !endDate.isAfter(startDate)) {
            return new Denied(
                    "INVALID_TIME_WINDOW",
                    "Bitiş tarihi başlangıç tarihinden sonra olmalıdır."
            );
        }
        Duration duration = Duration.between(startDate, endDate);
        if (duration.toDays() > maxDurationDays) {
            return new Denied(
                    "DURATION_EXCEEDS_POLICY",
                    "Vekalet süresi en fazla " + maxDurationDays + " gün olabilir."
            );
        }
        if (createsCycle) {
            return new Denied(
                    "DELEGATION_CYCLE",
                    "Döngüsel vekalet zinciri oluşturulamaz."
            );
        }
        if (hasOverlappingDelegation) {
            return new Denied(
                    "OVERLAPPING_DELEGATION",
                    "Bu kullanıcı için seçilen tarih aralığıyla çakışan aktif bir vekalet zaten mevcut."
            );
        }
        return new Allowed();
    }
}
