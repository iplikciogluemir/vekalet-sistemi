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
import com.vekalet.organization.OrganizationEntity;
import com.vekalet.organization.OrganizationRepository;
import com.vekalet.outbox.OutboxProcessor;
import com.vekalet.outbox.OutboxService;
import com.vekalet.user.RoleName;
import com.vekalet.user.UserEntity;
import com.vekalet.user.UserRepository;
import io.micrometer.core.instrument.MeterRegistry;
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
    private final OrganizationRepository organizationRepository;
    private final DelegationJpaRepository delegationJpaRepository;
    private final DelegationGraphGateway graphGateway;
    private final OutboxService outboxService;
    private final OutboxProcessor outboxProcessor;
    private final AuditService auditService;
    private final MeterRegistry meterRegistry;
    private final Clock clock;
    private final long defaultMaxDurationDays;

    public DelegationService(
            UserRepository userRepository,
            OrganizationRepository organizationRepository,
            DelegationJpaRepository delegationJpaRepository,
            DelegationGraphGateway graphGateway,
            OutboxService outboxService,
            OutboxProcessor outboxProcessor,
            AuditService auditService,
            MeterRegistry meterRegistry,
            Clock clock,
            @Value("${app.delegation.max-duration-days:90}") long defaultMaxDurationDays
    ) {
        this.userRepository = userRepository;
        this.organizationRepository = organizationRepository;
        this.delegationJpaRepository = delegationJpaRepository;
        this.graphGateway = graphGateway;
        this.outboxService = outboxService;
        this.outboxProcessor = outboxProcessor;
        this.auditService = auditService;
        this.meterRegistry = meterRegistry;
        this.clock = clock;
        this.defaultMaxDurationDays = defaultMaxDurationDays;
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public DelegationView grantDelegation(String actorUsername, CreateDelegationRequest request) {
        UserEntity grantorRef = findUserByUsername(actorUsername);
        UserEntity grantor = userRepository.findByIdForUpdate(grantorRef.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Oturum kullanicisi bulunamadi."));

        OrganizationEntity org = organizationRepository.findById(grantor.getOrganizationId())
                .filter(OrganizationEntity::isActive)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.FORBIDDEN, "Organizasyon aktif degil; vekalet islemi yapilamaz."));

        UserEntity delegate = userRepository.findById(request.toUserId())
                .filter(UserEntity::isEnabled)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Vekalet verilecek aktif kullanici bulunamadi."));

        // Multi-organization tenant isolation: cannot delegate across organizations
        if (!grantor.getOrganizationId().equals(delegate.getOrganizationId())) {
            meterRegistry.counter("vekalet.delegation.denied", "reason", "CROSS_ORG").increment();
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    grantor.getUsername(),
                    delegate.getUsername(),
                    "Farkli organizasyondaki kullaniciya vekalet verme denemesi engellendi.",
                    Map.of("grantorOrgId", grantor.getOrganizationId(), "delegateOrgId", delegate.getOrganizationId()),
                    grantor.getOrganizationId()
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Baska bir organizasyondaki kullaniciya vekalet verilemez."
            );
        }

        LocalDateTime startDate = request.startDate().truncatedTo(ChronoUnit.MICROS);
        LocalDateTime endDate = request.endDate().truncatedTo(ChronoUnit.MICROS);
        boolean validWindow = endDate.isAfter(startDate);
        boolean createsCycle = validWindow
                && delegationJpaRepository.existsOverlappingActiveEdge(
                delegate.getId(), grantor.getId(), startDate, endDate);
        boolean hasOverlap = validWindow
                && delegationJpaRepository.existsActiveOverlap(
                grantor.getId(), delegate.getId(), startDate, endDate);

        long effectiveMaxDays = Math.min(defaultMaxDurationDays, org.getMaxDelegationDays());

        DelegationRuleResult ruleResult = DelegationRuleResult.validateGrant(
                grantor.getId(),
                grantor.getRole().getName(),
                delegate.getId(),
                delegate.getRole().getName(),
                startDate,
                endDate,
                effectiveMaxDays,
                createsCycle,
                hasOverlap
        );

        return switch (ruleResult) {
            case DelegationRuleResult.Denied(var code, var message) -> {
                meterRegistry.counter("vekalet.delegation.denied", "reason", code).increment();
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
                                "startDate", startDate.toString(),
                                "endDate", endDate.toString()
                        ),
                        grantor.getOrganizationId()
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
                String initialApproval = org.isApprovalRequired() ? "PENDING_APPROVAL" : "APPROVED";

                DelegationEntity saved = delegationJpaRepository.save(new DelegationEntity(
                        delegationId,
                        org.getId(),
                        grantor.getId(),
                        delegate.getId(),
                        startDate,
                        endDate,
                        cleanReason,
                        initialApproval,
                        nowUtc
                ));

                // Only project APPROVED delegations into Neo4j active graph
                if ("APPROVED".equals(initialApproval)) {
                    enqueueDelegationCreatedOutbox(saved, grantor, delegate);
                }

                meterRegistry.counter("vekalet.delegation.granted", "approval", initialApproval).increment();
                DelegationView view = toView(saved, grantor, delegate, null, nowUtc);

                Map<String, Object> auditDetails = new LinkedHashMap<>();
                auditDetails.put("delegationId", view.delegationId());
                auditDetails.put("fromUserId", grantor.getId());
                auditDetails.put("toUserId", delegate.getId());
                auditDetails.put("startDate", view.startDate().toString());
                auditDetails.put("endDate", view.endDate().toString());
                auditDetails.put("approvalStatus", initialApproval);
                auditDetails.put("reason", view.reason());
                auditDetails.put("effectiveStatus", view.effectiveStatus());

                auditService.record(
                        AuditEventType.DELEGATION_GRANTED,
                        "APPROVED".equals(initialApproval) ? "SUCCESS" : "PENDING_APPROVAL",
                        grantor.getUsername(),
                        delegate.getUsername(),
                        "%s (%s) -> %s (%s) vekalet %s."
                                .formatted(grantor.getFullName(), grantor.getRole().getName(),
                                        delegate.getFullName(), delegate.getRole().getName(),
                                        "APPROVED".equals(initialApproval) ? "verildi" : "onay bekliyor"),
                        auditDetails,
                        org.getId()
                );
                yield view;
            }
        };
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public DelegationView approveDelegation(String approverUsername, String delegationId) {
        UserEntity approver = findUserByUsername(approverUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

        DelegationEntity existing = delegationJpaRepository.findById(delegationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));

        validateApprovalAuthority(approver, existing, nowUtc);

        if (!"ACTIVE".equalsIgnoreCase(existing.getStatus())
                || !"PENDING_APPROVAL".equalsIgnoreCase(existing.getApprovalStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Bu vekalet kaydi onaylanabilir durumda degil (durum=" + existing.getStatus()
                            + ", onay=" + existing.getApprovalStatus() + ")."
            );
        }

        // Lock grantor row to prevent concurrent approval overlap races
        UserEntity grantor = userRepository.findByIdForUpdate(existing.getGrantorId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Vekalet veren kullanici artik mevcut degil."));
        UserEntity delegate = userRepository.findById(existing.getDelegateId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Vekil kullanici artik mevcut degil."));
        OrganizationEntity org = organizationRepository.findById(existing.getOrganizationId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Organizasyon bulunamadi."));

        // Re-validate all domain invariants at approval time
        if (!org.isActive()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Organizasyon aktif degil; talep onaylanamaz.");
        }
        if (!grantor.isEnabled() || grantor.getRole().getName() != RoleName.TEAM_LEAD
                || !grantor.getOrganizationId().equals(existing.getOrganizationId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Vekalet veren kullanicinin aktif TEAM_LEAD yetkisi veya organizasyon uyeligi degismis.");
        }
        if (!delegate.isEnabled() || delegate.getRole().getName() != RoleName.PO
                || !delegate.getOrganizationId().equals(existing.getOrganizationId())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Vekil kullanicinin aktif PO rolu veya organizasyon uyeligi degismis.");
        }
        if (!existing.getEndDate().isAfter(nowUtc)) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Vekalet bitis tarihi gecmis oldugu icin talep artik onaylanamaz.");
        }
        if (delegationJpaRepository.existsActiveApprovedOverlapExcluding(
                grantor.getId(), delegate.getId(), existing.getId(), existing.getStartDate(), existing.getEndDate())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Bu tarih araliginda zaten onaylanmis baska bir vekalet bulunuyor.");
        }
        if (delegationJpaRepository.existsOverlappingActiveEdge(
                delegate.getId(), grantor.getId(), existing.getStartDate(), existing.getEndDate())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Onay isleminde dongusel vekalet tespit edildi.");
        }

        existing.approve(approver.getId(), nowUtc);
        DelegationEntity saved = delegationJpaRepository.save(existing);
        enqueueDelegationCreatedOutbox(saved, grantor, delegate);

        auditService.record(
                AuditEventType.DELEGATION_APPROVED,
                "SUCCESS",
                approver.getUsername(),
                delegate.getUsername(),
                "Vekalet talebi onaylandi: " + delegationId,
                Map.of("delegationId", delegationId, "grantorUsername", grantor.getUsername()),
                saved.getOrganizationId()
        );
        return toView(saved, grantor, delegate, approver, nowUtc);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public DelegationView rejectDelegation(String approverUsername, String delegationId, String rejectionReason) {
        UserEntity approver = findUserByUsername(approverUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

        DelegationEntity existing = delegationJpaRepository.findById(delegationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));

        validateApprovalAuthority(approver, existing, nowUtc);

        if (!"ACTIVE".equalsIgnoreCase(existing.getStatus())
                || !"PENDING_APPROVAL".equalsIgnoreCase(existing.getApprovalStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Bu vekalet kaydi reddedilebilir durumda degil (durum=" + existing.getStatus()
                            + ", onay=" + existing.getApprovalStatus() + ")."
            );
        }

        existing.reject(approver.getId(), nowUtc, rejectionReason.trim());
        DelegationEntity saved = delegationJpaRepository.save(existing);

        UserEntity grantor = userRepository.findById(saved.getGrantorId()).orElse(null);
        UserEntity delegate = userRepository.findById(saved.getDelegateId()).orElse(null);

        auditService.record(
                AuditEventType.DELEGATION_REJECTED,
                "REJECTED",
                approver.getUsername(),
                delegate != null ? delegate.getUsername() : "user#" + saved.getDelegateId(),
                "Vekalet talebi reddedildi: " + rejectionReason.trim(),
                Map.of("delegationId", delegationId, "rejectionReason", rejectionReason.trim()),
                saved.getOrganizationId()
        );
        return toView(saved, grantor, delegate, approver, nowUtc);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public DelegationView revokeDelegation(String actorUsername, String delegationId, String revokeReason) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

        DelegationEntity existing = delegationJpaRepository.findById(delegationId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Vekalet kaydi bulunamadi."));

        UserEntity grantor = userRepository.findById(existing.getGrantorId()).orElse(null);
        UserEntity delegate = userRepository.findById(existing.getDelegateId()).orElse(null);
        UserEntity approver = existing.getApproverId() != null
                ? userRepository.findById(existing.getApproverId()).orElse(null)
                : null;
        String delegateUsername = delegate != null ? delegate.getUsername() : "user#" + existing.getDelegateId();

        boolean isAdmin = actor.getRole().getName() == RoleName.ADMIN;
        boolean isOwnerTeamLead = actor.getRole().getName() == RoleName.TEAM_LEAD
                && existing.getGrantorId().equals(actor.getId());

        if (!isAdmin && !isOwnerTeamLead) {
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
                    ),
                    actor.getOrganizationId()
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Yalnizca vekaleti veren TEAM_LEAD veya sistem yoneticisi (ADMIN) bu vekaleti iptal edebilir."
            );
        }

        if ("REJECTED".equalsIgnoreCase(existing.getStatus())
                || "REJECTED".equalsIgnoreCase(existing.getApprovalStatus())) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "Reddedilmis bir vekalet kaydi iptal edilemez.");
        }

        if ("REVOKED".equalsIgnoreCase(existing.getStatus())) {
            return toView(existing, grantor, delegate, approver, nowUtc);
        }

        String cleanRevokeReason = (revokeReason == null || revokeReason.isBlank())
                ? (isAdmin ? "Sistem yoneticisi (ADMIN) tarafindan iptal edildi" : "Vekalet veren tarafindan iptal edildi")
                : revokeReason.trim();

        boolean wasProjectedToGraph = "APPROVED".equalsIgnoreCase(existing.getApprovalStatus());
        existing.revoke(nowUtc, cleanRevokeReason);
        DelegationEntity saved = delegationJpaRepository.save(existing);

        if (wasProjectedToGraph) {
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
        }
        meterRegistry.counter("vekalet.delegation.revoked").increment();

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
                ),
                saved.getOrganizationId()
        );
        return toView(saved, grantor, delegate, approver, nowUtc);
    }

    @Transactional(noRollbackFor = {ResponseStatusException.class, GraphServiceUnavailableException.class})
    public AuthorityCheckResponse checkAuthority(String actorUsername, Long targetUserId, LocalDateTime referenceTime) {
        UserEntity actor = findUserByUsername(actorUsername);
        LocalDateTime checkAt = (referenceTime != null ? referenceTime : LocalDateTime.now(clock))
                .truncatedTo(ChronoUnit.MICROS);

        boolean checkingOtherUser = targetUserId != null && !targetUserId.equals(actor.getId());
        boolean isAdmin = actor.getRole().getName() == RoleName.ADMIN;
        boolean isTeamLead = actor.getRole().getName() == RoleName.TEAM_LEAD;
        if (checkingOtherUser && !isAdmin && !isTeamLead) {
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    actor.getUsername(),
                    "user#" + targetUserId,
                    "Baska bir kullanicinin vekalet durumunu sorgulama denemesi engellendi.",
                    Map.of("actorUserId", actor.getId(), "requestedUserId", targetUserId),
                    actor.getOrganizationId()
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

        // Multi-org isolation: TEAM_LEAD cannot inspect another organization's users
        if (checkingOtherUser && !isAdmin && !actor.getOrganizationId().equals(target.getOrganizationId())) {
            auditService.record(
                    AuditEventType.AUTHORIZATION_DENIED,
                    "DENIED",
                    actor.getUsername(),
                    target.getUsername(),
                    "Organizasyonlar arasi yetki sorgulama denemesi engellendi.",
                    Map.of("actorOrgId", actor.getOrganizationId(), "targetOrgId", target.getOrganizationId()),
                    actor.getOrganizationId()
            );
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Farkli bir organizasyondaki kullanicinin yetki durumunu sorgulayamazsiniz."
            );
        }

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
                    Map.of("targetUserId", target.getId()),
                    target.getOrganizationId()
            );
            throw new GraphServiceUnavailableException("Neo4j baglantisi kurulamadi; yetki dogrulanamadi.", ex);
        }

        boolean orgActive = organizationRepository.findById(target.getOrganizationId())
                .map(OrganizationEntity::isActive)
                .orElse(false);

        List<DelegationView> verifiedActive = (orgActive && target.isEnabled() && target.getRole().getName() == RoleName.PO)
                ? rawActive.stream()
                .filter(d -> delegationJpaRepository.findById(d.delegationId())
                        .map(entity -> "ACTIVE".equalsIgnoreCase(entity.getStatus())
                                && "APPROVED".equalsIgnoreCase(entity.getApprovalStatus())
                                && entity.getOrganizationId().equals(target.getOrganizationId()))
                        .orElse(false))
                .filter(d -> userRepository.findById(d.fromUserId())
                        .map(u -> u.isEnabled()
                                && u.getRole().getName() == RoleName.TEAM_LEAD
                                && u.getOrganizationId().equals(target.getOrganizationId()))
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
        boolean isDirectTeamLead = orgActive && target.isEnabled() && target.getRole().getName() == RoleName.TEAM_LEAD;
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
                ),
                target.getOrganizationId()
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
        UserEntity actor = findUserByUsername(actorUsername);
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
                    Map.of("actionName", request.actionName(), "targetResource", resource),
                    actor.getOrganizationId()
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
                ),
                actor.getOrganizationId()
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
        LocalDateTime nowUtc = LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);

        List<DelegationEntity> entities = switch (actor.getRole().getName()) {
            case ADMIN -> delegationJpaRepository.findAllByOrderByCreatedAtDesc();
            case TEAM_LEAD -> delegationJpaRepository.findByOrganizationIdOrderByCreatedAtDesc(actor.getOrganizationId());
            case PO, USER -> delegationJpaRepository.findByGrantorIdOrDelegateIdOrderByCreatedAtDesc(actor.getId(), actor.getId());
        };

        Map<Long, UserEntity> usersById = userRepository.findAllByOrderByIdAsc().stream()
                .collect(Collectors.toMap(UserEntity::getId, Function.identity()));

        return entities.stream()
                .map(e -> toView(
                        e,
                        usersById.get(e.getGrantorId()),
                        usersById.get(e.getDelegateId()),
                        e.getApproverId() != null ? usersById.get(e.getApproverId()) : null,
                        nowUtc
                ))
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

        List<UserEntity> scopedUsers = switch (actor.getRole().getName()) {
            case ADMIN -> userRepository.findAllByOrderByIdAsc();
            case TEAM_LEAD -> userRepository.findByOrganizationIdOrderByIdAsc(actor.getOrganizationId());
            case PO, USER -> {
                Set<Long> connectedIds = edges.stream()
                        .flatMap(e -> java.util.stream.Stream.of(e.fromUserId(), e.toUserId()))
                        .collect(Collectors.toSet());
                connectedIds.add(actor.getId());
                yield userRepository.findAllById(connectedIds);
            }
        };

        List<GraphNode> visibleNodes = scopedUsers.stream()
                .map(DelegationService::toGraphNode)
                .toList();
        return new GraphSnapshot(visibleNodes, edges, healthy);
    }

    @Transactional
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
        Set<String> validProjectedIds = new java.util.HashSet<>();
        int syncedApproved = 0;
        for (DelegationEntity d : delegations) {
            if (!"APPROVED".equalsIgnoreCase(d.getApprovalStatus())) {
                continue;
            }
            UserEntity grantor = usersById.get(d.getGrantorId());
            UserEntity delegate = usersById.get(d.getDelegateId());
            if (grantor == null || delegate == null) {
                continue;
            }
            validProjectedIds.add(d.getId());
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
            syncedApproved++;
        }

        // Safe orphan pruning (Item E): re-verify every candidate orphan against authoritative DB
        // right before deletion so concurrently newly approved delegations are NEVER mistakenly pruned!
        Set<String> graphIds = graphGateway.findAllDelegationIds();
        Set<String> confirmedOrphans = new java.util.HashSet<>();
        for (String graphId : graphIds) {
            if (validProjectedIds.contains(graphId)) {
                continue;
            }
            boolean stillApprovedInDb = delegationJpaRepository.findById(graphId)
                    .map(d -> "APPROVED".equalsIgnoreCase(d.getApprovalStatus()))
                    .orElse(false);
            if (!stillApprovedInDb) {
                confirmedOrphans.add(graphId);
            }
        }
        int prunedDelegations = graphGateway.deleteDelegationsByIds(confirmedOrphans);

        Map<String, Object> report = Map.of(
                "outboxDrained", outboxDrained,
                "syncedUsers", users.size(),
                "syncedDelegations", syncedApproved,
                "prunedDelegations", prunedDelegations,
                "pendingOutbox", outboxService.pendingCount(),
                "failedOutbox", outboxService.failedCount()
        );
        auditService.record(
                AuditEventType.GRAPH_RECONCILED,
                "SUCCESS",
                adminUsername,
                "neo4j",
                "Neo4j projection authoritative iliskisel DB ile uzlastirildi (silinen fazlalik: " + prunedDelegations + ").",
                report,
                null
        );
        return report;
    }

    /**
     * Reusable authorization gate for real domain actions (e.g. creating org teams, approving colleague delegations):
     * returns true if actor is ADMIN, direct TEAM_LEAD, or a PO with an active, verified TEAM_LEAD delegation in the org.
     */
    @Transactional(noRollbackFor = {ResponseStatusException.class, GraphServiceUnavailableException.class})
    public boolean hasActiveTeamLeadAuthorityInOrg(String actorUsername, Long organizationId) {
        UserEntity actor = findUserByUsername(actorUsername);
        if (actor.getRole().getName() == RoleName.ADMIN) {
            return true;
        }
        if (!actor.getOrganizationId().equals(organizationId)) {
            return false;
        }
        AuthorityCheckResponse authority = checkAuthority(actorUsername, null, LocalDateTime.now(clock));
        return authority.hasTeamLeadAuthority();
    }

    private void validateApprovalAuthority(UserEntity approver, DelegationEntity existing, LocalDateTime nowUtc) {
        boolean isAdmin = approver.getRole().getName() == RoleName.ADMIN;
        boolean isSameOrgLead = approver.getRole().getName() == RoleName.TEAM_LEAD
                && approver.getOrganizationId().equals(existing.getOrganizationId());
        boolean isDelegatedDeputyPo = false;
        boolean onlyDelegatedByRequester = false;
        if (!isAdmin && !isSameOrgLead
                && approver.getRole().getName() == RoleName.PO
                && approver.getOrganizationId().equals(existing.getOrganizationId())) {
            // Real delegated workflow: a PO holding an active verified TEAM_LEAD delegation can act as Deputy TL,
            // EXCEPT when their delegated authority comes solely from the requester (two-person SoD rule).
            AuthorityCheckResponse authCheck = checkAuthority(approver.getUsername(), null, nowUtc);
            if (authCheck.hasActiveDelegation()) {
                boolean hasIndependentGrantor = authCheck.activeDelegations().stream()
                        .anyMatch(d -> !d.fromUserId().equals(existing.getGrantorId()));
                if (hasIndependentGrantor) {
                    isDelegatedDeputyPo = true;
                } else {
                    onlyDelegatedByRequester = true;
                }
            }
        }
        if (onlyDelegatedByRequester) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Yetkisini talebi acan kisiden alan vekil, ayni kisinin talebini onaylayamaz veya reddedemez (Separation of Duties)."
            );
        }
        if (!isAdmin && !isSameOrgLead && !isDelegatedDeputyPo) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Vekalet onay/ret yetkisi yalnizca ayni organizasyondaki TEAM_LEAD, bagimsiz vekaletli PO veya ADMIN rolune aittir."
            );
        }
        // Separation of Duties: neither the requester nor the beneficiary may approve/reject the delegation
        if (existing.getGrantorId().equals(approver.getId()) || existing.getDelegateId().equals(approver.getId())) {
            throw new ResponseStatusException(
                    HttpStatus.FORBIDDEN,
                    "Vekalet talebinin taraflari kendi taleplerini onaylayamaz veya reddedemez (Separation of Duties)."
            );
        }
    }

    private void enqueueDelegationCreatedOutbox(DelegationEntity saved, UserEntity grantor, UserEntity delegate) {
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
            UserEntity approver,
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
                        entity.getStatus(), entity.getApprovalStatus(),
                        entity.getStartDate(), entity.getEndDate(), referenceTime),
                entity.getCreatedAt(),
                entity.getOrganizationId(),
                entity.getApprovalStatus(),
                approver != null ? approver.getUsername() : null,
                entity.getDecidedAt(),
                entity.getRejectionReason()
        );
    }
}
