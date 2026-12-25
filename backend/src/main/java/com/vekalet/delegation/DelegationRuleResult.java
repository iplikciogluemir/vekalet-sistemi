package com.vekalet.delegation;

import com.vekalet.user.RoleName;

/**
 * Java 25 sealed hierarchy representing authorization & delegation rule outcomes,
 * evaluated via exhaustive pattern-matching switch expressions.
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
            boolean validTimeWindow
    ) {
        if (fromUserId.equals(toUserId)) {
            return new Denied("SELF_DELEGATION", "Kullanıcı kendisine vekalet veremez.");
        }
        if (fromRole != RoleName.TEAM_LEAD) {
            return new Denied(
                    "GRANTOR_NOT_TEAM_LEAD",
                    "Sadece TEAM_LEAD rolündeki kullanıcılar vekalet verebilir. Mevcut rol: " + fromRole
            );
        }
        if (toRole != RoleName.PO) {
            return new Denied(
                    "DELEGATE_NOT_PO",
                    "Vekalet yalnızca PO rolündeki kullanıcılara verilebilir. Hedef rol: " + toRole
            );
        }
        if (!validTimeWindow) {
            return new Denied(
                    "INVALID_TIME_WINDOW",
                    "Bitiş tarihi başlangıç tarihinden sonra olmalıdır."
            );
        }
        return new Allowed();
    }
}
