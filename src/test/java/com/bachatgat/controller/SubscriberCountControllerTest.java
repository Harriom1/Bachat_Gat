package com.bachatgat.controller;

import com.google.cloud.firestore.DocumentReference;
import com.google.cloud.firestore.Firestore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@EnabledIfEnvironmentVariable(named = "FIRESTORE_EMULATOR_HOST", matches = ".+")
class SubscriberCountControllerTest {
    private static final String ENDPOINT = "/api/config/subscriber-count";

    @Autowired private Firestore firestore;
    @Autowired private MockMvc mvc;

    @Test
    void publicCountTracksStatusChangesAcrossInstances() throws Exception {
        String response = mvc.perform(get(ENDPOINT)).andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString();
        long baseline = ((Number) com.jayway.jsonpath.JsonPath.read(response, "$.activeSubscribers")).longValue();
        DocumentReference active = groupDocument();
        DocumentReference inactive = groupDocument();
        DocumentReference deleted = groupDocument();
        try {
            active.set(Map.of("status", "ACTIVE", "groupName", "Private Example")).get(4, TimeUnit.SECONDS);
            inactive.set(Map.of("status", "INACTIVE")).get(4, TimeUnit.SECONDS);
            deleted.set(Map.of("status", "DELETED")).get(4, TimeUnit.SECONDS);
            verifyCount(baseline + 1);

            active.update("status", "ARCHIVED").get(4, TimeUnit.SECONDS);
            verifyCount(baseline);
            active.update("status", "Active").get(4, TimeUnit.SECONDS);
            verifyCount(baseline + 1);
            active.delete().get(4, TimeUnit.SECONDS);
            verifyCount(baseline);
        } finally {
            active.delete().get(4, TimeUnit.SECONDS);
            inactive.delete().get(4, TimeUnit.SECONDS);
            deleted.delete().get(4, TimeUnit.SECONDS);
        }
    }

    private DocumentReference groupDocument() {
        return firestore.collection("groups").document("subscriber-test-" + UUID.randomUUID());
    }

    private void verifyCount(long expected) throws Exception {
        mvc.perform(get(ENDPOINT))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.activeSubscribers").value(is(expected), Long.class))
                .andExpect(jsonPath("$.length()").value(1));
    }
}
