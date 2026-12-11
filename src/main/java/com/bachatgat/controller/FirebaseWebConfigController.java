package com.bachatgat.controller;

import com.bachatgat.config.FirebaseAuthEnvironment;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Provides the Firebase client configuration without storing it in public source files.
 * These values are client configuration, not server credentials. The API key must still
 * be restricted in Google Cloud by authorized websites and required APIs.
 */
@RestController
@RequestMapping("/api/config")
public class FirebaseWebConfigController {
    private final FirebaseAuthEnvironment environment;
    private final boolean authEnabled;
    private final String applicationProjectId;
    private final String apiKey;
    private final String authDomain;
    private final String projectId;
    private final String storageBucket;
    private final String messagingSenderId;
    private final String appId;

    public FirebaseWebConfigController(
            FirebaseAuthEnvironment environment,
            @Value("${app.firebase.auth.enabled:false}") boolean authEnabled,
            @Value("${gcp.project-id}") String applicationProjectId,
            @Value("${firebase.web.api-key:}") String apiKey,
            @Value("${firebase.web.auth-domain}") String authDomain,
            @Value("${firebase.web.project-id}") String projectId,
            @Value("${firebase.web.storage-bucket}") String storageBucket,
            @Value("${firebase.web.messaging-sender-id}") String messagingSenderId,
            @Value("${firebase.web.app-id}") String appId) {
        this.environment = environment;
        this.authEnabled = authEnabled;
        this.applicationProjectId = applicationProjectId;
        this.apiKey = apiKey;
        this.authDomain = authDomain;
        this.projectId = projectId;
        this.storageBucket = storageBucket;
        this.messagingSenderId = messagingSenderId;
        this.appId = appId;
    }

    @GetMapping("/firebase")
    public ResponseEntity<Map<String, String>> firebaseConfig() {
        if (!authEnabled) {
            return ResponseEntity.status(503).body(Map.of("message", "Mobile verification is disabled on this server."));
        }
        if (environment.emulated()) {
            return ResponseEntity.ok(Map.of("apiKey", "demo-api-key", "projectId", applicationProjectId,
                    "emulatorUrl", environment.browserUrl()));
        }
        if (apiKey.isBlank()) {
            return ResponseEntity.status(503).body(Map.of("message", "Firebase web configuration is missing on this server."));
        }
        Map<String, String> config = new LinkedHashMap<>();
        config.put("apiKey", apiKey);
        config.put("authDomain", authDomain);
        config.put("projectId", projectId);
        config.put("storageBucket", storageBucket);
        config.put("messagingSenderId", messagingSenderId);
        config.put("appId", appId);
        return ResponseEntity.ok(config);
    }
}
