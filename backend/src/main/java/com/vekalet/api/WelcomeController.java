package com.vekalet.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/api")
@Tag(name = "Sistem", description = "Baslangic ve sistem durum uclari")
public class WelcomeController {

    @GetMapping("/welcome")
    @Operation(summary = "Hos geldin mesaji", description = "Proje sozlesmesinin ilk API adimi")
    public Map<String, Object> welcome() {
        return Map.of(
                "message", "Merhaba, sisteme hoş geldin!",
                "project", "Merkezi Vekalet Yönetimi Sistemi",
                "javaVersion", System.getProperty("java.version"),
                "virtualThreadsEnabled", Thread.currentThread().isVirtual(),
                "timestamp", Instant.now().toString()
        );
    }
}
