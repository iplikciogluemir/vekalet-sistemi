package com.vekalet.user;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Idempotently provisions the initial ADMIN account from environment variables
 * (APP_BOOTSTRAP_ADMIN_USERNAME / EMAIL / PASSWORD) when no ADMIN exists yet.
 * Essential for production deployments where DemoDataSeeder is disabled.
 */
@Component
@Order(20)
public class BootstrapAdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapAdminInitializer.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserService userService;
    private final String username;
    private final String email;
    private final String password;
    private final String firstName;
    private final String lastName;

    public BootstrapAdminInitializer(
            UserRepository userRepository,
            RoleRepository roleRepository,
            UserService userService,
            @Value("${app.bootstrap.admin.username:}") String username,
            @Value("${app.bootstrap.admin.email:}") String email,
            @Value("${app.bootstrap.admin.password:}") String password,
            @Value("${app.bootstrap.admin.first-name:Sistem}") String firstName,
            @Value("${app.bootstrap.admin.last-name:Yoneticisi}") String lastName
    ) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.userService = userService;
        this.username = username;
        this.email = email;
        this.password = password;
        this.firstName = firstName;
        this.lastName = lastName;
    }

    @Override
    public void run(ApplicationArguments args) {
        for (RoleName roleName : RoleName.values()) {
            roleRepository.findByName(roleName)
                    .orElseGet(() -> roleRepository.save(new RoleEntity(roleName, roleName.displayName())));
        }

        if (userRepository.existsByRole_Name(RoleName.ADMIN)) {
            return;
        }

        boolean configured = username != null && !username.isBlank()
                && email != null && !email.isBlank()
                && password != null && !password.isBlank();

        if (!configured) {
            log.warn("Sistemde henuz hicbir ADMIN kullanici yok ve app.bootstrap.admin.* degiskenleri tanimli degil.");
            return;
        }

        String lowerPass = password.toLowerCase(java.util.Locale.ROOT);
        if (password.length() < 12
                || lowerPass.contains("change_me")
                || lowerPass.contains("local-dev")
                || lowerPass.contains("demo")
                || lowerPass.contains("password123")) {
            throw new IllegalStateException(
                    "Bootstrap ADMIN parolasi en az 12 karakter olmali ve ornek/placeholder ifade (change_me, demo, local-dev) icermemelidir.");
        }

        userService.createAccountWithRole(
                username.trim(),
                firstName.trim(),
                lastName.trim(),
                email.trim(),
                password,
                RoleName.ADMIN
        );
        log.info("Ilk kurumsal ADMIN hesabi bootstrap ortam degiskenlerinden olusturuldu: {}", username.trim());
    }
}
