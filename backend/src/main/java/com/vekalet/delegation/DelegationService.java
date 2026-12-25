package com.vekalet.delegation;

import com.vekalet.audit.AuditEventType;
import com.vekalet.audit.AuditService;
import com.vekalet.delegation.DelegationDtos.AuthorityCheckResponse;
import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationDtos.DelegationView;
import com.vekalet.delegation.DelegationDtos.GraphEdge;
import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationDtos.GraphSnapshot;
import com.vekalet.delegation.DelegationDtos.ProtectedActionRequest;
import com.vekalet.delegation.DelegationDtos.ProtectedActionResponse;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class DelegationService {

    private final UserRepository userRepository;
    private final DelegationGraphGateway graphGateway;
    private final AuditService auditService;

    public DelegationService(
            UserRepository userRepository,
            DelegationGraphGateway graphGateway,
            AuditService auditService
    ) {
        this.userRepository = userRepository;
        this.graphGateway = graphGateway;
        this.auditService = auditService;
    }

    public DelegationView grantDelegation(String actorUsername, CreateDelegationRequest request) {
        UserEntity grantor = findUserByUsername(actorUsername);
        UserEntity delegate = userRepository.findById(request.toUserId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Vekalet verilecek kullanici bulunamadi: " + request.toUserId()));

        boolean validWindow = request.endDate().isAfter(request.startDate());
        DelegationRuleResult ruleResult = DelegationRuleResult.validateGrant(
                grantor.getId(),
                grantor.getRole().getName(),
                delegate.getId(),
                delegate.getRole().getName(),
                validWindow
        );

        return switch (ruleResult) {
            case DelegationRuleResult.Denied(var code, var message) -> {
                auditService.record(
                        AuditEventType.DELEGATION_REJECTED,
                        "DENIED",
                        grantor.getUsername(),
                        delegate.getUsername(),
                        message,
                        Map.of(
                                "reasonCode", code,
                                "grantorRole", grantor.getRole().getName().name(),
                                "delegateRole", delegate.getRole().getName().name(),
                                "startDate", request.startDate().toString(),
                                "endDate", request.endDate().toString()
                        )
                );
                HttpStatus status = "INVALID_TIME_WINDOW".equals(code) || "SELF_DELEGATION".equals(code)
                        ? HttpStatus.BAD_REQUEST
                        : HttpStatus.FORBIDDEN;
                throw new ResponseStatusException(status, message);
            }
            case DelegationRuleResult.Allowed _ -> {
                String delegationId = UUID.randomUUID().toString();
                String cleanReason = (request.reason() == null || request.reason().isBlank())
                        ? "Gecici operasyonel yetki devri"
                        : request.reason().trim();

                DelegationView created = graphGateway.createDelegation(
                        delegationId,
                        toGraphNode(grantor),
                        toGraphNode(delegate),
                        request.startDate(),
                        request.endDate(),
                        cleanReason,
                        LocalDateTime.now()
                );

                Map<String, Object> auditDetails = new LinkedHashMap<>();
                auditDetails.put("delegationId", created.delegationId());
                auditDetails.put("fromUserId", grantor.getId());
                auditDetails.put("toUserId", delegate.getId());
                auditDetails.put("startDate", created.startDate().toString());
                auditDetails.put("endDate", created.endDate().toString());
                auditDetails.put("reason", created.reason());
                auditDetails.put("effectiveStatus", created.effectiveStatus());

                auditService.record(
                        AuditEventType.DELEGATION_GRANTED,
                        "SUCCESS",
                        grantor.getUsername(),
                        delegate.getUsername(),
                        "%s (%s) -> %s (%s) vekalet verildi."
                                .formatted(grantor.getFullName(), grantor.getRole().getName(),
                                        delegate.getFullName(), delegate.getRole().getName()),
                        auditDetails
                );
                yield created;
            }
        };
    }

    public DelegationView revokeDelegation(String actorUsername, String delegationId) {
        UserEntity actor = findUserByUsername(actorUsername);
        if (actor.getRole().getName() != RoleName.TEAM_LEAD) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN, "Yalnizca TEAM_LEAD rolundeki kullanicilar vekalet iptal edebilir.");
        }

        DelegationView revoked = graphGateway.revokeDelegation(delegationId, LocalDateTime.now())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi: " + delegationId));

        auditService.record(
                AuditEventType.DELEGATION_REVOKED,
                "SUCCESS",
                actor.getUsername(),
                revoked.toUsername(),
                "Vekalet iptal edildi: " + delegationId,
                Map.of(
                        "delegationId", delegationId,
                        "fromUsername", revoked.fromUsername(),
                        "toUsername", revoked.toUsername()
                )
        );
        return revoked;
    }

    public AuthorityCheckResponse checkAuthority(String actorUsername, Long targetUserId, LocalDateTime referenceTime) {
        LocalDateTime checkAt = referenceTime != null ? referenceTime : LocalDateTime.now();
        UserEntity target = targetUserId != null
                ? userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Kullanici bulunamadi: " + targetUserId))
                : findUserByUsername(actorUsername);

        List<DelegationView> activeDelegations = graphGateway.findActiveDelegationsForUser(target.getId(), checkAt);
        List<List<String>> chains = graphGateway.findActiveAuthorityChains(target.getId(), checkAt);

        boolean hasActiveDelegation = !activeDelegations.isEmpty();
        boolean isDirectTeamLead = target.getRole().getName() == RoleName.TEAM_LEAD;
        boolean hasTeamLeadAuthority = isDirectTeamLead || hasActiveDelegation;

        String authoritySource = isDirectTeamLead
                ? "DIRECT_ROLE"
                : (hasActiveDelegation ? "DELEGATED_AUTHORITY" : "NONE");

        auditService.record(
                AuditEventType.AUTHORITY_CHECKED,
                hasTeamLeadAuthority ? "AUTHORIZED" : "NO_ACTIVE_DELEGATION",
                actorUsername,
                target.getUsername(),
                "Dinamik Neo4j yetki sorgusu tamamlandi (kaynak: " + authoritySource + ")",
                Map.of(
                        "targetUserId", target.getId(),
                        "targetRole", target.getRole().getName().name(),
                        "checkedAt", checkAt.toString(),
                        "hasActiveDelegation", hasActiveDelegation,
                        "hasTeamLeadAuthority", hasTeamLeadAuthority,
                        "activeDelegationCount", activeDelegations.size(),
                        "authoritySource", authoritySource
                )
        );

        return new AuthorityCheckResponse(
                target.getId(),
                target.getUsername(),
                target.getFullName(),
                target.getRole().getName(),
                checkAt,
                hasActiveDelegation,
                hasTeamLeadAuthority,
                authoritySource,
                activeDelegations,
                chains
        );
    }

    public ProtectedActionResponse executeProtectedAction(String actorUsername, ProtectedActionRequest request) {
        AuthorityCheckResponse authority = checkAuthority(actorUsername, null, LocalDateTime.now());
        String resource = (request.targetResource() == null || request.targetResource().isBlank())
                ? "Production Deployment Pipeline"
                : request.targetResource().trim();

        if (!authority.hasTeamLeadAuthority()) {
            auditService.record(
                    AuditEventType.PROTECTED_ACTION_EXECUTED,
                    "DENIED",
                    actorUsername,
                    actorUsername,
                    "Korumali islem reddedildi: aktif TEAM_LEAD yetkisi veya vekaleti yok (" + request.actionName() + ")",
                    Map.of("actionName", request.actionName(), "targetResource", resource)
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Bu islem icin TEAM_LEAD rolu veya aktif bir TEAM_LEAD vekaleti gereklidir."
            );
        }

        String msg = "DIRECT_ROLE".equals(authority.authoritySource())
                ? "Islem TEAM_LEAD asli yetkisi ile onaylandi."
                : "Islem Neo4j uzerinden dogrulanan aktif VEKALET yetkisi ile onaylandi.";

        auditService.record(
                AuditEventType.PROTECTED_ACTION_EXECUTED,
                "APPROVED",
                actorUsername,
                actorUsername,
                msg + " [" + request.actionName() + "]",
                Map.of(
                        "actionName", request.actionName(),
                        "targetResource", resource,
                        "authoritySource", authority.authoritySource()
                )
        );

        return new ProtectedActionResponse(
                true,
                authority.username(),
                authority.role(),
                authority.authoritySource(),
                request.actionName(),
                resource,
                msg,
                LocalDateTime.now()
        );
    }

    public List<DelegationView> listAllDelegations() {
        return graphGateway.findAllDelegations(LocalDateTime.now());
    }

    public GraphSnapshot graphSnapshot() {
        boolean healthy = graphGateway.isHealthy();
        List<GraphNode> nodes = graphGateway.findAllPersons();
        List<DelegationView> delegations = graphGateway.findAllDelegations(LocalDateTime.now());
        List<GraphEdge> edges = delegations.stream()
                .map(d -> new GraphEdge(
                        d.delegationId(),
                        d.fromUserId(),
                        d.toUserId(),
                        d.startDate(),
                        d.endDate(),
                        d.reason(),
                        d.effectiveStatus()
                ))
                .toList();
        return new GraphSnapshot(nodes, edges, healthy);
    }

    private UserEntity findUserByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Oturum kullanicisi bulunamadi: " + username));
    }

    private static GraphNode toGraphNode(UserEntity user) {
        return new GraphNode(
                user.getId(),
                user.getUsername(),
                user.getFullName(),
                user.getRole().getName().name()
        );
    }
}
