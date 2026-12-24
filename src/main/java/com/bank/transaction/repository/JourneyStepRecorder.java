package com.bank.transaction.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class JourneyStepRecorder {
    private final JdbcTemplate jdbc;

    public JourneyStepRecorder(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void createTransaction(String txId, String corrId, String from, String to, double amount) {
        jdbc.update(
                "INSERT INTO transactions (transaction_id, correlation_id, from_account, to_account, amount, status) VALUES (?, ?, ?, ?, ?, ?)",
                txId, corrId, from, to, amount, "PENDING"
        );
    }

    public void recordStep(String txId, int stepNum, String service, String operation,
                           String result, Integer durationMs, Integer httpStatus, String errorDetail) {
        jdbc.update(
                "INSERT INTO transaction_steps (transaction_id, step_number, service_name, operation, result, duration_ms, http_status, error_detail) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                txId, stepNum, service, operation, result, durationMs, httpStatus, errorDetail
        );
    }

    public void finalizeTransaction(String txId, String status, String failureReason, String notificationStatus) {
        jdbc.update(
                "UPDATE transactions SET status = ?, failure_reason = ?, notification_status = ? WHERE transaction_id = ?",
                status, failureReason, notificationStatus, txId
        );
    }
}

