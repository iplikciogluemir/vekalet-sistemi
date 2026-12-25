package com.vekalet.delegation;

import com.vekalet.user.RoleName;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.LocalDateTime;
import java.util.List;

public final class DelegationDtos {

    private DelegationDtos() {
    }

    public record CreateDelegationRequest(
            @NotNull(message = "Vekalet verilecek kullanici secilmelidir")
            Long toUserId,

            @NotNull(message = "Baslangic tarihi zorunludur")
            LocalDateTime startDate,

            @NotNull(message = "Bitis tarihi zorunludur")
            LocalDateTime endDate,

            @Size(max = 250, message = "Aciklama en fazla 250 karakter olabilir")
            String reason
    ) {
    }

    public record RejectDelegationRequest(
            @NotBlank(message = "Red gerekcesi zorunludur")
            @Size(max = 250)
            String reason
    ) {
    }

    public record DelegationView(
            String delegationId,
            Long fromUserId,
            String fromUsername,
            String fromFullName,
            String fromRole,
            Long toUserId,
            String toUsername,
            String toFullName,
            String toRole,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            String storedStatus,
            String effectiveStatus,
            LocalDateTime createdAt,
            Long organizationId,
            String approvalStatus,
            String approverUsername,
            LocalDateTime decidedAt,
            String rejectionReason
    ) {
        public DelegationView(
                String delegationId,
                Long fromUserId,
                String fromUsername,
                String fromFullName,
                String fromRole,
                Long toUserId,
                String toUsername,
                String toFullName,
                String toRole,
                LocalDateTime startDate,
                LocalDateTime endDate,
                String reason,
                String storedStatus,
                String effectiveStatus,
                LocalDateTime createdAt
        ) {
            this(
                    delegationId, fromUserId, fromUsername, fromFullName, fromRole,
                    toUserId, toUsername, toFullName, toRole,
                    startDate, endDate, reason, storedStatus, effectiveStatus, createdAt,
                    null, "APPROVED", null, null, null
            );
        }

        public static String computeEffectiveStatus(
                String storedStatus,
                LocalDateTime startDate,
                LocalDateTime endDate,
                LocalDateTime referenceTime
        ) {
            return computeEffectiveStatus(storedStatus, "APPROVED", startDate, endDate, referenceTime);
        }

        /**
         * Half-open validity interval [startDate, endDate) with approval workflow state:
         *  - REVOKED -> REVOKED
         *  - REJECTED -> REJECTED
         *  - PENDING_APPROVAL -> PENDING_APPROVAL
         *  - referenceTime < startDate -> SCHEDULED
         *  - startDate <= referenceTime < endDate -> ACTIVE
         *  - referenceTime >= endDate -> EXPIRED
         */
        public static String computeEffectiveStatus(
                String storedStatus,
                String approvalStatus,
                LocalDateTime startDate,
                LocalDateTime endDate,
                LocalDateTime referenceTime
        ) {
            if ("REVOKED".equalsIgnoreCase(storedStatus)) {
                return "REVOKED";
            }
            if ("REJECTED".equalsIgnoreCase(approvalStatus) || "REJECTED".equalsIgnoreCase(storedStatus)) {
                return "REJECTED";
            }
            if ("PENDING_APPROVAL".equalsIgnoreCase(approvalStatus)) {
                return "PENDING_APPROVAL";
            }
            if (referenceTime.isBefore(startDate)) {
                return "SCHEDULED";
            }
            if (!referenceTime.isBefore(endDate)) {
                return "EXPIRED";
            }
            return "ACTIVE";
        }
    }

    public record AuthorityCheckResponse(
            Long userId,
            String username,
            String fullName,
            RoleName role,
            LocalDateTime checkedAt,
            boolean hasActiveDelegation,
            boolean hasTeamLeadAuthority,
            String authoritySource,
            List<DelegationView> activeDelegations,
            List<List<String>> authorityChains
    ) {
    }

    public record GraphNode(
            Long userId,
            String username,
            String fullName,
            String role
    ) {
    }

    public record GraphEdge(
            String delegationId,
            Long fromUserId,
            Long toUserId,
            LocalDateTime startDate,
            LocalDateTime endDate,
            String reason,
            String effectiveStatus
    ) {
    }

    public record GraphSnapshot(
            List<GraphNode> nodes,
            List<GraphEdge> edges,
            boolean neo4jConnected
    ) {
    }

    public record ProtectedActionRequest(
            @NotBlank(message = "Islem adi bos olamaz")
            @Size(max = 120)
            String actionName,

            @Size(max = 250)
            String targetResource
    ) {
    }

    public record ProtectedActionResponse(
            boolean authorized,
            String executedBy,
            RoleName role,
            String authoritySource,
            String actionName,
            String targetResource,
            String message,
            LocalDateTime executedAt
    ) {
    }
}
