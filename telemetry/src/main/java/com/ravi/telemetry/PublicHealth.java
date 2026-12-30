package com.ravi.telemetry;

import java.util.Map;
import org.springframework.boot.actuate.health.HealthEndpoint;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Preserve the existing health probe when metrics move to a private port. */
@RestController
@ConditionalOnProperty(name="management.server.port",havingValue="9095")
public class PublicHealth {
    private final HealthEndpoint health;
    public PublicHealth(HealthEndpoint health) { this.health=health; }

    @GetMapping("/actuator/health")
    public ResponseEntity<Map<String,String>> health() {
        String status=health.health().getStatus().getCode();
        return ResponseEntity.status(status.equals("UP")?200:503).body(Map.of("status",status));
    }
}
