package com.vekalet.user;

import com.vekalet.delegation.DelegationDtos.GraphNode;
import com.vekalet.delegation.DelegationGraphGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Seeds the three enterprise roles and local-dev demo accounts when app.demo.seed-enabled=true.
 * Disabled in production profile (application-prod.properties).
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final DelegationGraphGateway graphGateway;
    private final Clock clock;
    private final boolean seedEnabled;
    private final String demoPassword;

    public DemoDataSeeder(
            RoleRepository roleRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            DelegationGraphGateway graphGateway,
            Clock clock,
            @Value("${app.demo.seed-enabled:true}") boolean seedEnabled,
            @Value("${app.demo.password:Demo1234!}") String demoPassword
    ) {
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.graphGateway = graphGateway;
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

        UserEntity tl = createUser("tl", "Emir", "Yilmaz", "tl@vekalet.local", demoPassword, RoleName.TEAM_LEAD);
        UserEntity tl2 = createUser("tl_selin", "Selin", "Kaya", "selin@vekalet.local", demoPassword, RoleName.TEAM_LEAD);
        UserEntity po = createUser("po", "Ayse", "Demir", "po@vekalet.local", demoPassword, RoleName.PO);
        UserEntity po2 = createUser("po_can", "Can", "Ozturk", "can@vekalet.local", demoPassword, RoleName.PO);
        UserEntity member = createUser("user", "Mehmet", "Aydin", "user@vekalet.local", demoPassword, RoleName.USER);

        List<UserEntity> seededUsers = List.of(tl, tl2, po, po2, member);
        try {
            for (UserEntity user : seededUsers) {
                graphGateway.upsertPerson(
                        user.getId(),
                        user.getUsername(),
                        user.getFullName(),
                        user.getRole().getName().name()
                );
            }
            LocalDateTime nowUtc = LocalDateTime.now(clock);
            if (graphGateway.findAllDelegations(nowUtc).isEmpty()) {
                graphGateway.createDelegation(
                        UUID.randomUUID().toString(),
                        new GraphNode(tl.getId(), tl.getUsername(), tl.getFullName(), tl.getRole().getName().name()),
                        new GraphNode(po.getId(), po.getUsername(), po.getFullName(), po.getRole().getName().name()),
                        nowUtc.minusHours(1),
                        nowUtc.plusDays(3),
                        "Yillik izin suresince sprint ve release onay yetkisi devri",
                        nowUtc
                );
            }
            log.info("Lokal demo kullanicilar ve ornek vekalet Neo4j ile senkronize edildi (UTC).");
        } catch (Exception ex) {
            log.warn("Neo4j su an erisilebilir degil; demo kullanicilar H2'ye yazildi ({})", ex.getMessage());
        }
    }

    private UserEntity createUser(
            String username,
            String firstName,
            String lastName,
            String email,
            String rawPassword,
            RoleName roleName
    ) {
        RoleEntity role = roleRepository.findByName(roleName).orElseThrow();
        return userRepository.save(new UserEntity(
                username,
                firstName,
                lastName,
                email,
                passwordEncoder.encode(rawPassword),
                role
        ));
    }
}
