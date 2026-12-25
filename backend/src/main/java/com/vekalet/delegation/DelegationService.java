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
import com.vekalet.delegation.store.DelegationEntity;
import com.vekalet.delegation.store.DelegationJpaRepository;
import com.vekalet.outbox.OutboxProcessor;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class DelegationService {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final UserRepository userRepository;
    private final DelegationJpaRepository delegationJpaRepository;
    private final DelegationGraphGateway graphGateway;
    private final OutboxService outboxService;
    private final OutboxProcessor outboxProcessor;
    private final AuditService auditService;
    private final Clock clock;
    private final long maxDurationDays;

    public DelegationService(
            UserRepository userRepository,
            DelegationJpaRepository delegationJpaRepository,
            DelegationGraphGateway graphGateway,
            OutboxService outboxService,
            OutboxProcessor outboxProcessor,
            AuditService auditService,
            Clock clock,
            @Value("${app.delegation.max-duration-days:90}") long maxDurationDays
    ) {
        this.userRepository = userRepository;
        this.delegationJpaRepository = delegationJpaRepository;
        this.graphGateway = graphGateway;
        this.outboxService = outboxService;
        this.outboxProcessor = outboxProcessor;
        this.auditService = auditService;
        this.clock = clock;
        this.maxDurationDays = maxDurationDays;
    }

    /**
     * Authoritative creation inside a single relational DB transaction with a DB-level
     * PESSIMISTIC_WRITE lock on the grantor row so concurrent requests across multiple
     * JVM instances cannot commit overlapping delegations. Neo4j is updated via the
     * transactional outbox pattern.
     */
    @Transactional
    public DelegationView grantDelegation(String actorUsername, CreateDelegationRequest request) {
        UserEntity grantorRef = findUserByUsername(actorUsername);
        // Cross-instance DB row lock serializing concurrent delegation writes for this grantor
        UserEntity grantor = userRepository.findByIdForUpdate(grantorRef.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Oturum kullanicisi bulunamadi."));

        UserEntity delegate = userRepository.findById(request.toUserId())
                .filter(UserEntity::isEnabled)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Vekalet verilecek aktif kullanici bulunamadi."));

        LocalDateTime startDate = request.startDate().truncatedTo(ChronoUnit.MICROS);
        LocalDateTime endDate = request.endDate().truncatedTo(ChronoUnit.MICROS);
        boolean validWindow = endDate.isAfter(startDate);
        boolean createsCycle = validWindow
                && delegationJpaRepository.existsOverlappingActiveEdge(
                delegate.getId(), grantor.getId(), startDate, endDate);
        boolean hasOverlap = validWindow
                && delegationJpaRepository.existsActiveOverlap(
                grantor.getId(), delegate.getId(), startDate, endDate);

        DelegationRuleResult ruleResult = DelegationRuleResult.validateGrant(
                grantor.getId(),
                grantor.getRole().getName(),
                delegate.getId(),
                delegate.getRole().getName(),
                startDate,
                endDate,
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
                    LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

                DelegationEntity saved = delegationJpaRepository.save(new DelegationEntity(
                        delegationId,
                        grantor.getId(),
                        delegate.getId(),
                        startDate,
                        endDate,
                        cleanReason,
                        nowUtc
                ));

                Map<String, Object> outboxPayload = new LinkedHashMap<>();
                outboxPayload.put("delegationId", saved.getId());
                outboxPayload.put("fromUserId", grantor.getId());
                outboxPayload.put("fromUsername", grantor.getUsername());
                outboxPayload.put("fromFullName", grantor.getFullName());
                outboxPayload.put("fromRole", grantor.getRole().getName().name());
                outboxPayload.put("toUserId", delegate.getId());
                outboxPayload.put("toUsername", delegate.getUsername());
                outboxPayload.put("toFullName", delegate.getFullName());
                outboxPayload.put("toRole", delegate.getRole().getName().name());
                outboxPayload.put("startDate", ISO.format(saved.getStartDate()));
                outboxPayload.put("endDate", ISO.format(saved.getEndDate()));
                outboxPayload.put("reason", saved.getReason());
                outboxPayload.put("createdAt", ISO.format(saved.getCreatedAt()));

                outboxService.enqueue("DELEGATION", saved.getId(), OutboxService.EVENT_DELEGATION_CREATED, outboxPayload);

                DelegationView view = toView(saved, grantor, delegate, nowUtc);

                Map<String, Object> auditDetails = new LinkedHashMap<>();
                auditDetails.put("delegationId", view.delegationId());
                auditDetails.put("fromUserId", grantor.getId());
                auditDetails.put("toUserId", delegate.getId());
                auditDetails.put("startDate", view.startDate().toString());
                auditDetails.put("endDate", view.endDate().toString());
                auditDetails.put("reason", view.reason());
                auditDetails.put("effectiveStatus", view.effectiveStatus());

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
                yield view;
            }
        };
    }

    @Transactional
    public DelegationView revokeDelegation(String actorUsername, String delegationId, String revokeReason) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock);

        DelegationEntity existing = delegationJpaRepository.findById(delegationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));

        UserEntity grantor = userRepository.findById(existing.getGrantorId()).orElse(null);
        UserEntity delegate = userRepository.findById(existing.getDelegateId()).orElse(null);
        String delegateUsername = delegate != null ? delegate.getUsername() : "user#" + existing.getDelegateId();

        // Resource-level ownership check: only the granting TEAM_LEAD may revoke their own delegation
        if (actor.getRole().getName() != RoleName.TEAM_LEAD || !existing.getGrantorId().equals(actor.getId())) {
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    actor.getUsername(),
                    delegateUsername,
                    "Yetkisiz vekalet iptal denemesi engellendi.",
                    Map.of(
                            "delegationId", delegationId,
                            "actorUserId", actor.getId(),
                            "ownerUserId", existing.getGrantorId()
                    )
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Yalnizca vekaleti veren TEAM_LEAD kendi vekaletini iptal edebilir."
            );
        }

        // Idempotent revoke: already revoked returns existing view cleanly
        if ("REVOKED".equalsIgnoreCase(existing.getStatus())) {
            return toView(existing, grantor, delegate, nowUtc);
        }

        String cleanRevokeReason = (revokeReason == null || revokeReason.isBlank())
                ? "Vekalet veren tarafindan iptal edildi"
                : revokeReason.trim();

        existing.revoke(nowUtc, cleanRevokeReason);
        DelegationEntity saved = delegationJpaRepository.save(existing);

        outboxService.enqueue(
                "DELEGATION",
                saved.getId(),
                OutboxService.EVENT_DELEGATION_REVOKED,
                Map.of(
                        "delegationId", saved.getId(),
                        "revokedAt", ISO.format(nowUtc),
                        "revokeReason", cleanRevokeReason
                )
        );

        auditService.record(
                AuditEventType.DELEGATION_REVOKED,
                "SUCCESS",
                actor.getUsername(),
                delegateUsername,
                "Vekalet iptal edildi: " + delegationId,
                Map.of(
                        "delegationId", delegationId,
                        "fromUsername", actor.getUsername(),
                        "toUsername", delegateUsername,
                        "revokeReason", cleanRevokeReason
                )
        );
        return toView(saved, grantor, delegate, nowUtc);
    }

    @Transactional(readOnly = true)
    public AuthorityCheckResponse checkAuthority(String actorUsername, Long targetUserId, LocalDateTime referenceTime) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime checkAt = referenceTime != null ? referenceTime : LocalDateTime.now(clock);

        boolean checkingOtherUser = targetUserId != null && !targetUserId.equals(actor.getId());
        boolean canInspectOthers = actor.getRole().getName() == RoleName.TEAM_LEAD
                || actor.getRole().getName() == RoleName.ADMIN;
        if (checkingOtherUser && !canInspectOthers) {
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

        // Cross-database Source-of-Truth verification:
        // 1. Target must be enabled and STILL hold PO.
        // 2. Grantor must exist, be enabled, and STILL hold TEAM_LEAD.
        // 3. Authoritative relational delegation row must exist and remain ACTIVE (instant revocation consistency).
        List<DelegationView> verifiedActive = (target.isEnabled() && target.getRole().getName() == RoleName.PO)
                ? rawActive.stream()
                .filter(d -> delegationJpaRepository.findById(d.delegationId())
                        .map(entity -> "ACTIVE".equalsIgnoreCase(entity.getStatus()))
                        .orElse(false))
                .filter(d -> userRepository.findById(d.fromUserId())
                        .map(u -> u.isEnabled() && u.getRole().getName() == RoleName.TEAM_LEAD)
                        .orElse(false))
                .toList()
                : List.of();

        Set<String> verifiedGrantorUsernames = verifiedActive.stream()
                .map(DelegationView::fromUsername)
                .collect(Collectors.toSet());

        List<List<String>> verifiedChains = rawChains.stream()
                .filter(chain -> chain.size() == 2)
                .filter(chain -> verifiedGrantorUsernames.stream().anyMatch(u -> chain.getFirst().startsWith(u + " ")))
                .toList();

        boolean hasActiveDelegation = !verifiedActive.isEmpty();
        boolean isDirectTeamLead = target.isEnabled() && target.getRole().getName() == RoleName.TEAM_LEAD;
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

    @Transactional(readOnly = true)
    public List<DelegationView> listDelegationsForActor(String actorUsername) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock);
        boolean canViewAll = actor.getRole().getName() == RoleName.TEAM_LEAD
                || actor.getRole().getName() == RoleName.ADMIN;

        List<DelegationEntity> entities = canViewAll
                ? delegationJpaRepository.findAllByOrderByCreatedAtDesc()
                : delegationJpaRepository.findByGrantorIdOrDelegateIdOrderByCreatedAtDesc(actor.getId(), actor.getId());

        Map<Long, UserEntity> usersById = userRepository.findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(UserEntity::getId, Function.identity()));

        return entities.stream()
                .map(e -> toView(e, usersById.get(e.getGrantorId()), usersById.get(e.getDelegateId()), nowUtc))
                .toList();
    }

    @Transactional(readOnly = true)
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

        List<GraphNode> allNodes = healthy
                ? graphGateway.findAllPersons()
                : userRepository.findAllByOrderByIdAsc().stream().map(DelegationService::toGraphNode).toList();

        boolean canViewAll = actor.getRole().getName() == RoleName.TEAM_LEAD
                || actor.getRole().getName() == RoleName.ADMIN;

        List<GraphNode> visibleNodes;
        if (canViewAll) {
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

    /**
     * Rebuilds / reconciles Neo4j projection idempotently from the authoritative relational DB.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> reconcileNeo4jProjection(String adminUsername) {
        int outboxDrained = outboxProcessor.processPendingBatch(100);
        List<UserEntity> users = userRepository.findAllByOrderByIdAsc();
        Map<Long, UserEntity> usersById = users.stream()
                .collect(Collectors.toMap(UserEntity::getId, Function.identity()));

        for (UserEntity user : users) {
            graphGateway.upsertPerson(
                    user.getId(),
                    user.getUsername(),
                    user.getFullName(),
                    user.getRole().getName().name()
            );
        }

        List<DelegationEntity> delegations = delegationJpaRepository.findAllByOrderByCreatedAtDesc();
        for (DelegationEntity d : delegations) {
            UserEntity grantor = usersById.get(d.getGrantorId());
            UserEntity delegate = usersById.get(d.getDelegateId());
            if (grantor == null || delegate == null) {
                continue;
            }
            graphGateway.createDelegation(
                    d.getId(),
                    toGraphNode(grantor),
                    toGraphNode(delegate),
                    d.getStartDate(),
                    d.getEndDate(),
                    d.getReason(),
                    d.getCreatedAt()
            );
            if ("REVOKED".equalsIgnoreCase(d.getStatus())) {
                graphGateway.revokeDelegation(
                        d.getId(),
                        d.getRevokedAt() != null ? d.getRevokedAt() : LocalDateTime.now(clock),
                        d.getRevokeReason()
                );
            }
        }

        Map<String, Object> report = Map.of(
                "outboxDrained", outboxDrained,
                "syncedUsers", users.size(),
                "syncedDelegations", delegations.size(),
                "pendingOutbox", outboxService.pendingCount(),
                "failedOutbox", outboxService.failedCount()
        );
        auditService.record(
                AuditEventType.GRAPH_RECONCILED,
                "SUCCESS",
                adminUsername,
                "neo4j",
                "Neo4j projection authoritative iliskisel DB ile uzlastirildi.",
                report
        );
        return report;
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

    private static DelegationView toView(
            DelegationEntity entity,
            UserEntity grantor,
            UserEntity delegate,
            LocalDateTime referenceTime
    ) {
        return new DelegationView(
                entity.getId(),
                entity.getGrantorId(),
                grantor != null ? grantor.getUsername() : "user#" + entity.getGrantorId(),
                grantor != null ? grantor.getFullName() : "Bilinmeyen Kullanici",
                grantor != null ? grantor.getRole().getName().name() : "UNKNOWN",
                entity.getDelegateId(),
                delegate != null ? delegate.getUsername() : "user#" + entity.getDelegateId(),
                delegate != null ? delegate.getFullName() : "Bilinmeyen Kullanici",
                delegate != null ? delegate.getRole().getName().name() : "UNKNOWN",
                entity.getStartDate(),
                entity.getEndDate(),
                entity.getReason(),
                entity.getStatus(),
                DelegationView.computeEffectiveStatus(
                        entity.getStatus(), entity.getStartDate(), entity.getEndDate(), referenceTime),
                entity.getCreatedAt()
        );
    }
}
