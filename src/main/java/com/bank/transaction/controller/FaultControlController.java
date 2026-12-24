package com.bank.transaction.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@CrossOrigin(origins = "*")
@RestController
@RequestMapping("/api/faults")
public class FaultControlController {

    private final RestTemplate restTemplate;
    // Track active faults in memory
    private final Map<String, Boolean> activeFaults = new ConcurrentHashMap<>(Map.of(
            "FRAUD_TIMEOUT", false,
            "PAYMENT_500", false,
            "ACCOUNT_503", false,
            "SMS_FAILURE", false,
            "CORE_BANKING_ERROR", false
    ));

    public FaultControlController(RestTemplate restTemplate) {
        this.restTemplate = restTemplate;
    }

    // Called by your UI Fault Injection buttons
    @PostMapping("/inject/{faultType}")
    public ResponseEntity<Map<String, Object>> injectFault(@PathVariable String faultType) {
        activeFaults.put(faultType.toUpperCase(), true);
        broadcastFaultsToDownstreamServices();
        return ResponseEntity.ok(Map.of("status", "INJECTED", "fault", faultType, "activeFaults", activeFaults));
    }

    // Called by your green "Reset All Faults" button
    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> resetAllFaults() {
        activeFaults.replaceAll((k, v) -> false);
        broadcastFaultsToDownstreamServices();
        return ResponseEntity.ok(Map.of("status", "ALL_CLEARED", "activeFaults", activeFaults));
    }

    @GetMapping
    public Map<String, Boolean> getFaultStatus() {
        return activeFaults;
    }

    private void broadcastFaultsToDownstreamServices() {
        // Forward activeFaults map to Account (8082), Payment (8083), Notification (8084), and Mock Core/Fraud
        // Example: restTemplate.postForEntity("http://localhost:8083/internal/faults", activeFaults, Void.class);
    }
}
