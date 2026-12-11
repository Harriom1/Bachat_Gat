package com.bachatgat.config;

import com.google.auth.oauth2.GoogleCredentials;
import com.google.auth.oauth2.AccessToken;

import java.time.Instant;
import java.util.Date;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.auth.FirebaseAuth;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.annotation.Value;

import java.io.IOException;

@Configuration
@ConditionalOnProperty(name = "app.firebase.auth.enabled", havingValue = "true")
public class FirebaseAdminConfig {
    @Value("${gcp.project-id:bachat-gat-development}")
    private String projectId;

    @Bean
    public FirebaseApp firebaseApp(FirebaseAuthEnvironment environment) throws IOException {
        if (!FirebaseApp.getApps().isEmpty()) return FirebaseApp.getInstance();
        FirebaseOptions options = FirebaseOptions.builder()
                .setCredentials(environment.emulated()
                        ? GoogleCredentials.create(new AccessToken("owner", Date.from(Instant.now().plusSeconds(3600))))
                        : GoogleCredentials.getApplicationDefault())
                .setProjectId(projectId)
                .build();
        return FirebaseApp.initializeApp(options);
    }

    @Bean
    public FirebaseAuth firebaseAuth(FirebaseApp app) {
        return FirebaseAuth.getInstance(app);
    }
}
