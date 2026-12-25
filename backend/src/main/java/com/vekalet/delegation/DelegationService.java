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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class DelegationService {

    private final UserRepository userRepository;
    private final DelegationGraphGateway graphGateway;
    private final AuditService auditService;
    private final Clock clock;
    private final long maxDurationDays;
    private final ConcurrentHashMap<String, Object> pairLocks = new ConcurrentHashMap<>();

    public DelegationService(
            UserRepository userRepository,
            DelegationGraphGateway graphGateway,
            AuditService auditService,
            Clock clock,
            @Value("${app.delegation.max-duration-days:90}") long maxDurationDays
    ) {
        this.userRepository = userRepository;
        this.graphGateway = graphGateway;
        this.auditService = auditService;
        this.clock = clock;
        this.maxDurationDays = maxDurationDays;
    }

    public DelegationView grantDelegation(String actorUsername, CreateDelegationRequest request) {
        UserEntity grantor = findUserByUsername(actorUsername);
        UserEntity delegate = userRepository.findById(request.toUserId())
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Vekalet verilecek kullanici bulunamadi."));

        String lockKey = grantor.getId() + "->" + delegate.getId();
        Object pairLock = pairLocks.computeIfAbsent(lockKey, _ -> new Object());

        synchronized (pairLock) {
            boolean createsCycle = false;
            boolean hasOverlap = false;
            if (grantor.getRole().getName() == RoleName.TEAM_LEAD
                    && delegate.getRole().getName() == RoleName.PO
                    && !grantor.getId().equals(delegate.getId())
                    && request.endDate().isAfter(request.startDate())) {
                try {
                    createsCycle = graphGateway.wouldCreateCycle(grantor.getId(), delegate.getId());
                    hasOverlap = graphGateway.hasActiveOverlappingDelegation(
                            grantor.getId(), delegate.getId(), request.startDate(), request.endDate());
                } catch (Exception ex) {
                    throw new IllegalStateException("Neo4j dogrulamasi yapilamadi: " + ex.getMessage(), ex);
                }
            }

            DelegationRuleResult ruleResult = DelegationRuleResult.validateGrant(
                    grantor.getId(),
                    grantor.getRole().getName(),
                    delegate.getId(),
                    delegate.getRole().getName(),
                    request.startDate(),
                    request.endDate(),
                    maxDurationDays,
                    createsCycle,
                    hasOverlap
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
                    HttpStatus status = switch (code) {
                        case "OVERLAPPING_DELEGATION", "DELEGATION_CYCLE" -> HttpStatus.CONFLICT;
                        case "INVALID_TIME_WINDOW", "SELF_DELEGATION", "DURATION_EXCEEDS_POLICY" -> HttpStatus.BAD_REQUEST;
                        default -> HttpStatus.FORBIDDEN;
                    };
                    throw new ResponseStatusException(status, message);
                }
                case DelegationRuleResult.Allowed _ -> {
                    String delegationId = UUID.randomUUID().toString();
                    String cleanReason = (request.reason() == null || request.reason().isBlank())
                            ? "Gecici operasyonel yetki devri"
                            : request.reason().trim();
                    LocalDateTime nowUtc = LocalDateTime.now(clock);

                    DelegationView created;
                    try {
                        created = graphGateway.createDelegation(
                                delegationId,
                                toGraphNode(grantor),
                                toGraphNode(delegate),
                                request.startDate(),
                                request.endDate(),
                                cleanReason,
                                nowUtc
                        );
                    } catch (Exception ex) {
                        throw new IllegalStateException("Neo4j vekalet yazimi basarisiz: " + ex.getMessage(), ex);
                    }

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
    }

    public DelegationView revokeDelegation(String actorUsername, String delegationId, String revokeReason) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock);

        DelegationView existing;
        try {
            existing = graphGateway.findDelegationById(delegationId, nowUtc)
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));
        } catch (ResponseStatusException rse) {
            throw rse;
        } catch (Exception ex) {
            throw new IllegalStateException("Neo4j vekalet kaydi okunamadi: " + ex.getMessage(), ex);
        }

        // Resource-level ownership check: only the granting TEAM_LEAD may revoke their own delegation
        if (actor.getRole().getName() != RoleName.TEAM_LEAD || !existing.fromUserId().equals(actor.getId())) {
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    actor.getUsername(),
                    existing.toUsername(),
                    "Yetkisiz vekalet iptal denemesi engellendi.",
                    Map.of(
                            "delegationId", delegationId,
                            "actorUserId", actor.getId(),
                            "ownerUserId", existing.fromUserId()
                    )
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Yalnizca vekaleti veren TEAM_LEAD kendi vekaletini iptal edebilir."
            );
        }

        // Idempotent revoke: if already revoked, return existing safely
        if ("REVOKED".equalsIgnoreCase(existing.storedStatus())) {
            return existing;
        }

        String cleanRevokeReason = (revokeReason == null || revokeReason.isBlank())
                ? "Vekalet veren tarafindan iptal edildi"
                : revokeReason.trim();

        DelegationView revoked = graphGateway.revokeDelegation(delegationId, nowUtc, cleanRevokeReason)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));

        auditService.record(
                AuditEventType.DELEGATION_REVOKED,
                "SUCCESS",
                actor.getUsername(),
                revoked.toUsername(),
                "Vekalet iptal edildi: " + delegationId,
                Map.of(
                        "delegationId", delegationId,
                        "fromUsername", revoked.fromUsername(),
                        "toUsername", revoked.toUsername(),
                        "revokeReason", cleanRevokeReason
                )
        );
        return revoked;
    }

    public AuthorityCheckResponse checkAuthority(String actorUsername, Long targetUserId, LocalDateTime referenceTime) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime checkAt = referenceTime != null ? referenceTime : LocalDateTime.now(clock);

        boolean checkingOtherUser = targetUserId != null && !targetUserId.equals(actor.getId());
        if (checkingOtherUser && actor.getRole().getName() != RoleName.TEAM_LEAD) {
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    actor.getUsername(),
                    "user#" + targetUserId,
                    "Baska bir kullanicinin vekalet durumunu sorgulama denemesi engellendi.",
                    Map.of("actorUserId", actor.getId(), "requestedUserId", targetUserId)
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Baska bir kullanicinin vekalet kayitlarini sorgulama yetkiniz yok."
            );
        }

        UserEntity target = targetUserId != null
                ? userRepository.findById(targetUserId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Kullanici bulunamadi."))
                : actor;

        // Fail-closed: if Neo4j is unreachable, do NOT silently allow; abort safely.
        List<DelegationView> rawActive;
        List<List<String>> rawChains;
        try {
            rawActive = graphGateway.findActiveDelegationsForUser(target.getId(), checkAt);
            rawChains = graphGateway.findActiveAuthorityChains(target.getId(), checkAt);
        } catch (Exception ex) {
            auditService.record(
                    AuditEventType.AUTHORITY_CHECKED,
                    "ERROR_FAIL_CLOSED",
                    actor.getUsername(),
                    target.getUsername(),
                    "Neo4j erisilemedigi icin yetki kontrolu guvenli (fail-closed) reddedildi.",
                    Map.of("targetUserId", target.getId())
            );
            throw new IllegalStateException("Neo4j baglantisi kurulamadi; yetki dogrulanamadi.", ex);
        }

        // Cross-database Source-of-Truth enforcement (H2 is authoritative for active roles):
        // A graph delegation is ONLY honored if target STILL holds PO and grantor STILL exists with TEAM_LEAD in H2.
        List<DelegationView> verifiedActive = target.getRole().getName() == RoleName.PO
                ? rawActive.stream()
                .filter(d -> userRepository.findById(d.fromUserId())
                        .map(u -> u.getRole().getName() == RoleName.TEAM_LEAD)
                        .orElse(false))
                .toList()
                : List.of();

        Set<String> verifiedGrantorUsernames = verifiedActive.stream()
                .map(DelegationView::fromUsername)
                .collect(Collectors.toSet());

        List<List<String>> verifiedChains = rawChains.stream()
                .filter(chain -> chain.size() == 2) // Direct-only policy enforced strictly
                .filter(chain -> verifiedGrantorUsernames.stream().anyMatch(u -> chain.getFirst().startsWith(u + " ")))
                .toList();

        boolean hasActiveDelegation = !verifiedActive.isEmpty();
        boolean isDirectTeamLead = target.getRole().getName() == RoleName.TEAM_LEAD;
        boolean hasTeamLeadAuthority = isDirectTeamLead || hasActiveDelegation;

        String authoritySource = isDirectTeamLead
                ? "DIRECT_ROLE"
                : (hasActiveDelegation ? "DELEGATED_AUTHORITY" : "NONE");

        auditService.record(
                AuditEventType.AUTHORITY_CHECKED,
                hasTeamLeadAuthority ? "AUTHORIZED" : "NO_ACTIVE_DELEGATION",
                actor.getUsername(),
                target.getUsername(),
                "Dinamik Neo4j yetki sorgusu tamamlandi (kaynak: " + authoritySource + ")",
                Map.of(
                        "targetUserId", target.getId(),
                        "targetRole", target.getRole().getName().name(),
                        "checkedAt", checkAt.toString(),
                        "hasActiveDelegation", hasActiveDelegation,
                        "hasTeamLeadAuthority", hasTeamLeadAuthority,
                        "activeDelegationCount", verifiedActive.size(),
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
                verifiedActive,
                verifiedChains
        );
    }

    public ProtectedActionResponse executeProtectedAction(String actorUsername, ProtectedActionRequest request) {
        AuthorityCheckResponse authority = checkAuthority(actorUsername, null, LocalDateTime.now(clock));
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
                LocalDateTime.now(clock)
        );
    }

    public List<DelegationView> listDelegationsForActor(String actorUsername) {
        UserEntity actor = findUserByUsername(actorUsername);
        List<DelegationView> all = graphGateway.findAllDelegations(LocalDateTime.now(clock));
        if (actor.getRole().getName() == RoleName.TEAM_LEAD) {
            return all;
        }
        return all.stream()
                .filter(d -> d.fromUserId().equals(actor.getId()) || d.toUserId().equals(actor.getId()))
                .toList();
    }

    public GraphSnapshot graphSnapshotForActor(String actorUsername) {
        UserEntity actor = findUserByUsername(actorUsername);
        boolean healthy = graphGateway.isHealthy();
        List<DelegationView> visibleDelegations = listDelegationsForActor(actorUsername);
        List<GraphEdge> edges = visibleDelegations.stream()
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

        List<GraphNode> allNodes = graphGateway.findAllPersons();
        List<GraphNode> visibleNodes;
        if (actor.getRole().getName() == RoleName.TEAM_LEAD) {
            visibleNodes = allNodes;
        } else {
            Set<Long> connectedIds = edges.stream()
                    .flatMap(e -> java.util.stream.Stream.of(e.fromUserId(), e.toUserId()))
                    .collect(Collectors.toSet());
            connectedIds.add(actor.getId());
            visibleNodes = allNodes.stream()
                    .filter(n -> connectedIds.contains(n.userId()))
                    .toList();
        }
        return new GraphSnapshot(visibleNodes, edges, healthy);
    }

    private UserEntity findUserByUsername(String username) {
        return userRepository.findByUsernameIgnoreCase(username)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.UNAUTHORIZED, "Oturum kullanicisi bulunamadi."));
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
