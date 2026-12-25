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

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Seeds the three enterprise roles and realistic demo accounts on startup so the
 * project is immediately demonstrable after boot.
 */
@Component
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final DelegationGraphGateway graphGateway;
    private final boolean seedEnabled;

    public DemoDataSeeder(
            RoleRepository roleRepository,
            UserRepository userRepository,
            PasswordEncoder passwordEncoder,
            DelegationGraphGateway graphGateway,
            @Value("${app.demo.seed-enabled:true}") boolean seedEnabled
    ) {
        this.roleRepository = roleRepository;
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.graphGateway = graphGateway;
        this.seedEnabled = seedEnabled;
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

        UserEntity tl = createUser("tl", "Emir", "Yilmaz", "tl@vekalet.local", "Demo1234!", RoleName.TEAM_LEAD);
        UserEntity tl2 = createUser("tl_selin", "Selin", "Kaya", "selin@vekalet.local", "Demo1234!", RoleName.TEAM_LEAD);
        UserEntity po = createUser("po", "Ayse", "Demir", "po@vekalet.local", "Demo1234!", RoleName.PO);
        UserEntity po2 = createUser("po_can", "Can", "Ozturk", "can@vekalet.local", "Demo1234!", RoleName.PO);
        UserEntity member = createUser("user", "Mehmet", "Aydin", "user@vekalet.local", "Demo1234!", RoleName.USER);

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
            if (graphGateway.findAllDelegations(LocalDateTime.now()).isEmpty()) {
                LocalDateTime now = LocalDateTime.now();
                graphGateway.createDelegation(
                        UUID.randomUUID().toString(),
                        new GraphNode(tl.getId(), tl.getUsername(), tl.getFullName(), tl.getRole().getName().name()),
                        new GraphNode(po.getId(), po.getUsername(), po.getFullName(), po.getRole().getName().name()),
                        now.minusHours(1),
                        now.plusDays(3),
                        "Yillik izin suresince sprint ve release onay yetkisi devri",
                        now
                );
            }
            log.info("Demo kullanicilar ve ornek vekalet Neo4j ile senkronize edildi.");
        } catch (Exception ex) {
            log.warn("Neo4j su an erisilebilir degil; demo kullanicilar H2'ye yazildi, Neo4j acildiginda islemler senkronize edilecektir ({})",
                    ex.getMessage());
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
