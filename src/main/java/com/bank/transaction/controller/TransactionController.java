package com.bank.transaction.controller;

import io.micrometer.tracing.Tracer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestTemplate;
import com.bank.transaction.repository.JourneyStepRecorder;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;

@CrossOrigin(origins = "*")
@RestController
public class TransactionController {
    private static final Logger log = LoggerFactory.getLogger(TransactionController.class);

    private final RestTemplate restTemplate;
    private final JourneyStepRecorder recorder;
    private final JdbcTemplate jdbc;
    private final Tracer tracer;

    private final String accountUrl;
    private final String paymentUrl;
    private final String notificationUrl;

    public TransactionController(RestTemplate restTemplate,
                                 JourneyStepRecorder recorder,
                                 JdbcTemplate jdbc,
                                 Tracer tracer,
                                 @Value("${services.account-url}") String accountUrl,
                                 @Value("${services.payment-url}") String paymentUrl,
                                 @Value("${services.notification-url}") String notificationUrl) {
        this.restTemplate = restTemplate;
        this.recorder = recorder;
        this.jdbc = jdbc;
        this.tracer = tracer;
        this.accountUrl = accountUrl;
        this.paymentUrl = paymentUrl;
        this.notificationUrl = notificationUrl;
    }

    @PostMapping("/transfer/initiate")
    public ResponseEntity<Map<String, Object>> initiateTransfer(@RequestBody Map<String, Object> payload) {
        String txId = "TX-" + ThreadLocalRandom.current().nextInt(100000, 999999);
        String corrId = "CORR-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String traceId = (tracer.currentSpan() != null) ? tracer.currentSpan().context().traceId() : "N/A";

        String fromAccount = String.valueOf(payload.getOrDefault("fromAccount", "ACC-1001"));
        String toAccount = String.valueOf(payload.getOrDefault("toAccount", "ACC-2002"));
        double amount = Double.parseDouble(String.valueOf(payload.getOrDefault("amount", 5000.0)));

        log.info("[{}] Initiating transfer {} -> {} amount={} traceId={}", corrId, fromAccount, toAccount, amount, traceId);
        recorder.createTransaction(txId, corrId, fromAccount, toAccount, amount);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Correlation-ID", corrId);
        Map<String, Object> body = Map.of(
                "transactionId", txId,
                "fromAccount", fromAccount,
                "toAccount", toAccount,
                "amount", amount
        );
        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);

        // Step 1: Transaction Initiated
        recorder.recordStep(txId, 1, "transaction-service", "POST /transfer/initiate", "SUCCESS", 5, 200, null);

        // Step 2: Account Validation (Service B -> E1)
        long t2 = System.currentTimeMillis();
        try {
            restTemplate.postForEntity(accountUrl + "/account/validate", entity, Map.class);
            recorder.recordStep(txId, 2, "account-service", "POST /account/validate", "SUCCESS",
                    (int) (System.currentTimeMillis() - t2), 200, null);
        } catch (Exception ex) {
            int dur = (int) (System.currentTimeMillis() - t2);
            int statusCode = (ex instanceof HttpStatusCodeException httpEx) ? httpEx.getStatusCode().value() : 503;
            String errorBody = (ex instanceof HttpStatusCodeException httpEx) ? httpEx.getResponseBodyAsString() : ex.getMessage();
            String status = (statusCode == 422) ? "BUSINESS_REJECTED" : "FAILED";

            recorder.recordStep(txId, 2, "account-service", "POST /account/validate", status, dur, statusCode, errorBody);
            recorder.recordStep(txId, 3, "payment-service", "POST /payment/process", "NOT_EXECUTED", 0, null, "Skipped due to Step 2 failure");
            recorder.recordStep(txId, 4, "notification-service", "POST /notification/send", "NOT_EXECUTED", 0, null, "Skipped due to Step 2 failure");
            recorder.finalizeTransaction(txId, status, "Account validation failed (" + statusCode + ")", "SKIPPED");

            return ResponseEntity.status(statusCode).body(Map.of(
                    "transactionId", txId, "correlationId", corrId, "traceId", traceId, "status", status
            ));
        }

        // Step 3 with 2 retries on transient 5xx/connection errors
        long t3 = System.currentTimeMillis();
        int maxAttempts = 3;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                restTemplate.postForEntity(paymentUrl + "/payment/process", entity, Map.class);
                recorder.recordStep(txId, 3, "payment-service", "POST /payment/process", "SUCCESS",
                        (int) (System.currentTimeMillis() - t3), 200, null);
                break; // Success! Exit retry loop
            } catch (Exception ex) {
                if (attempt == maxAttempts) {
                    int dur = (int) (System.currentTimeMillis() - t3);
                    int statusCode = (ex instanceof HttpStatusCodeException httpEx) ? httpEx.getStatusCode().value() : 503;
                    String stepResult = (statusCode == 504) ? "TIMEOUT" : "FAILED";
                    String errorBody = (ex instanceof HttpStatusCodeException httpEx) ? httpEx.getResponseBodyAsString() : ex.getMessage();

                    recorder.recordStep(txId, 3, "payment-service", "POST /payment/process", stepResult, dur, statusCode, errorBody);
                    recorder.recordStep(txId, 4, "notification-service", "POST /notification/send", "NOT_EXECUTED", 0, null, "Skipped due to Step 3 failure");
                    recorder.finalizeTransaction(txId, "FAILED", "Payment processing failed (" + statusCode + ")", "SKIPPED");
                    return ResponseEntity.status(statusCode).body(Map.of(
                            "transactionId", txId, "correlationId", corrId, "traceId", traceId, "status", "FAILED", "detail", errorBody
                    ));
                }
                try { Thread.sleep(300L * attempt); } catch (InterruptedException ie) { Thread.currentThread().interrupt(); }
            }
        }

        // Step 4: Notification Dispatch (Service D -> E3 SMS Gateway - Non-Blocking)
        long t4 = System.currentTimeMillis();
        String notifStatus = "SENT";
        try {
            ResponseEntity<Map> notifResp = restTemplate.postForEntity(notificationUrl + "/notification/send", entity, Map.class);
            int dur = (int) (System.currentTimeMillis() - t4);
            if (notifResp.getBody() != null && "FAILED".equals(notifResp.getBody().get("notificationStatus"))) {
                notifStatus = "FAILED";
                recorder.recordStep(txId, 4, "notification-service", "POST /notification/send", "FAILED", dur, 200,
                        String.valueOf(notifResp.getBody().get("error")));
            } else {
                recorder.recordStep(txId, 4, "notification-service", "POST /notification/send", "SUCCESS", dur, 200, null);
            }
        } catch (Exception ex) {
            notifStatus = "FAILED";
            recorder.recordStep(txId, 4, "notification-service", "POST /notification/send", "FAILED",
                    (int) (System.currentTimeMillis() - t4), 500, ex.getMessage());
        }

        recorder.finalizeTransaction(txId, "SUCCESS", null, notifStatus);
        return ResponseEntity.ok(Map.of(
                "transactionId", txId,
                "correlationId", corrId,
                "traceId", traceId,
                "status", "SUCCESS",
                "notificationStatus", notifStatus
        ));
    }

    // Read API for Transaction Journey Explorer
    @GetMapping("/api/transactions")
    public List<Map<String, Object>> listTransactions() {
        return jdbc.queryForList("SELECT * FROM transactions ORDER BY created_at DESC LIMIT 50");
    }

    @GetMapping("/api/transactions/{txId}")
    public Map<String, Object> getTransactionJourney(@PathVariable String txId) {
        Map<String, Object> tx = jdbc.queryForMap("SELECT * FROM transactions WHERE transaction_id = ?", txId);
        List<Map<String, Object>> steps = jdbc.queryForList(
                "SELECT * FROM transaction_steps WHERE transaction_id = ? ORDER BY step_number ASC", txId
        );
        return Map.of("transaction", tx, "steps", steps);
    }

    // Read API for Business Impact Metrics
    @GetMapping("/api/metrics/summary")
    public Map<String, Object> getBusinessSummary() {
        return jdbc.queryForMap("""
            SELECT
                COUNT(*) AS total_transactions,
                COUNT(*) FILTER (WHERE status = 'SUCCESS') AS successful_transactions,
                COUNT(*) FILTER (WHERE status = 'FAILED') AS failed_transactions,
                COUNT(*) FILTER (WHERE status = 'BUSINESS_REJECTED') AS business_rejected_transactions,
                COALESCE(SUM(amount) FILTER (WHERE status = 'FAILED'), 0) AS failed_amount_inr,
                COALESCE(SUM(amount) FILTER (WHERE status = 'SUCCESS'), 0) AS settled_amount_inr
            FROM transactions
        """);
    }
}

