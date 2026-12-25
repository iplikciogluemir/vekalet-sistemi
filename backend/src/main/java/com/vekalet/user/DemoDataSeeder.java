package com.vekalet.user;

import com.vekalet.delegation.DelegationDtos.CreateDelegationRequest;
import com.vekalet.delegation.DelegationService;
import com.vekalet.delegation.store.DelegationJpaRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * Seeds enterprise roles and local-dev demo accounts when app.demo.seed-enabled=true.
 * Disabled in production profile (application-prod.properties).
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final DelegationService delegationService;
    private final DelegationJpaRepository delegationJpaRepository;
    private final Clock clock;
    private final boolean seedEnabled;
    private final String demoPassword;

    public DemoDataSeeder(
            RoleRepository roleRepository,
            UserRepository userRepository,
            UserService userService,
            DelegationService delegationService,
            DelegationJpaRepository delegationJpaRepository,
            Clock clock,
            @Value("${app.demo.seed-enabled:true}") boolean seedEnabled,
            @Value("${app.demo.password:Demo1234!}") String demoPassword
    ) {
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.userService = userService;
        this.delegationService = delegationService;
        this.delegationJpaRepository = delegationJpaRepository;
        this.clock = clock;
        this.seedEnabled = seedEnabled;
        this.demoPassword = demoPassword;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (RoleName roleName : RoleName.values()) {
            roleRepository.findByName(roleName)
                    .orElseGet(() -> roleRepository.save(new RoleEntity(roleName, roleName.displayName())));
        }

        if (!seedEnabled || userRepository.count() > 0) {
            return;
        }

        userService.createAccountWithRole("admin", "Sistem", "Yoneticisi", "admin@vekalet.local", demoPassword, RoleName.ADMIN);
        UserEntity tl = userService.createAccountWithRole("tl", "Emir", "Yilmaz", "tl@vekalet.local", demoPassword, RoleName.TEAM_LEAD);
        userService.createAccountWithRole("tl_selin", "Selin", "Kaya", "selin@vekalet.local", demoPassword, RoleName.TEAM_LEAD);
        UserEntity po = userService.createAccountWithRole("po", "Ayse", "Demir", "po@vekalet.local", demoPassword, RoleName.PO);
        userService.createAccountWithRole("po_can", "Can", "Ozturk", "can@vekalet.local", demoPassword, RoleName.PO);
        userService.createAccountWithRole("user", "Mehmet", "Aydin", "user@vekalet.local", demoPassword, RoleName.USER);

        if (delegationJpaRepository.count() == 0) {
            LocalDateTime nowUtc = LocalDateTime.now(clock);
            delegationService.grantDelegation(
                    tl.getUsername(),
                    new CreateDelegationRequest(
                            po.getId(),
                            nowUtc.minusHours(1),
                            nowUtc.plusDays(3),
                            "Yillik izin suresince sprint ve release onay yetkisi devri"
                    )
            );
        }
        log.info("Lokal demo kullanicilar (admin, tl, po, user) ve ornek vekalet Outbox uzerinden olusturuldu.");
    }
}
