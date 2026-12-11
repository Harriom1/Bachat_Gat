package com.bachatgat.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

@Component
public class FirebaseAuthEnvironment {
    private final String emulatorHost;

    public FirebaseAuthEnvironment(Environment environment,
                                   @Value("${gcp.project-id}") String projectId,
                                   @Value("${gcp.firestore.emulator.enabled:false}") boolean firestoreEmulator,
                                   @Value("${gcp.firestore.emulator.host}") String firestoreHost,
                                   @Value("${FIREBASE_AUTH_EMULATOR_HOST:}") String authHost) {
        emulatorHost = authHost.trim();
        if (emulated() && (!isLoopback(emulatorHost) || !firestoreEmulator || !isLoopback(firestoreHost)
                || !projectId.startsWith("demo-") || environment.acceptsProfiles(Profiles.of("prod")))) {
            throw new IllegalStateException("Firebase Auth emulator requires a local Firestore emulator, a demo project, and a non-production profile.");
        }
    }

    public boolean emulated() {
        return !emulatorHost.isEmpty();
    }

    public String browserUrl() {
        return "http://" + emulatorHost;
    }

    private boolean isLoopback(String host) {
        return host.matches("(?:127\\.0\\.0\\.1|localhost):[0-9]{1,5}");
    }
}
