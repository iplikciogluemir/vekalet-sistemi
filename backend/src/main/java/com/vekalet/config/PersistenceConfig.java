package com.vekalet.config;

import jakarta.persistence.EntityManagerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

@Configuration
@EnableJpaRepositories(
        basePackages = {
                "com.vekalet.user",
                "com.vekalet.organization",
                "com.vekalet.audit",
                "com.vekalet.config",
                "com.vekalet.outbox",
                "com.vekalet.delegation.store"
        },
        transactionManagerRef = "transactionManager"
)
public class PersistenceConfig {

    @Bean("transactionManager")
    @Primary
    public PlatformTransactionManager transactionManager(EntityManagerFactory emf) {
        return new JpaTransactionManager(emf);
    }
}
