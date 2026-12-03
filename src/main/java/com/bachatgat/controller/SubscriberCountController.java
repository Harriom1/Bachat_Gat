package com.bachatgat.controller;

import com.bachatgat.repository.FirestoreDataService;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class SubscriberCountController {
    private final FirestoreDataService dataService;

    public SubscriberCountController(FirestoreDataService dataService) {
        this.dataService = dataService;
    }

    @GetMapping("/api/config/subscriber-count")
    public ResponseEntity<SubscriberCount> getSubscriberCount() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(new SubscriberCount(dataService.countActiveGroups()));
    }

    public record SubscriberCount(long activeSubscribers) {}
}
