package com.demo.upimesh.service;

import com.demo.upimesh.model.Transaction;
import com.demo.upimesh.model.TransactionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * AI-powered fraud detection engine.
 * Analyzes transactions for suspicious patterns.
 */
@Service
public class FraudDetectionService {

    @Autowired private TransactionRepository txRepo;

    public static class FraudAlert {
        public String alertId;
        public String type; // "duplicate", "high_frequency", "high_amount", "repeated_transfer"
        public String senderVpa;
        public String receiverVpa;
        public BigDecimal amount;
        public Instant detectedAt;
        public int fraudScore; // 0-100
        public String riskLevel; // "low", "medium", "high", "critical"
        public String message;
        public boolean flagged;

        public FraudAlert(String type, String sender, String receiver, BigDecimal amount, 
                         int score, String riskLevel, String msg) {
            this.alertId = "FD-" + UUID.randomUUID().toString().substring(0, 8);
            this.type = type;
            this.senderVpa = sender;
            this.receiverVpa = receiver;
            this.amount = amount;
            this.detectedAt = Instant.now();
            this.fraudScore = score;
            this.riskLevel = riskLevel;
            this.message = msg;
            this.flagged = score > 60;
        }
    }

    /**
     * Detect fraud alerts from recent transactions.
     */
    public List<FraudAlert> detectFraudAlerts() {
        List<FraudAlert> alerts = new ArrayList<>();
        List<Transaction> recentTxs = txRepo.findTop20ByOrderByIdDesc();
        
        if (recentTxs.isEmpty()) return alerts;

        Map<String, Integer> senderFrequency = new HashMap<>();
        Map<String, Integer> duplicatePatterns = new HashMap<>();
        Map<String, Long> lastTransactionTime = new HashMap<>();

        for (Transaction tx : recentTxs) {
            String sender = tx.getSenderVpa();
            String receiver = tx.getReceiverVpa();
            String pair = sender + "->" + receiver;
            BigDecimal amount = tx.getAmount();
            Instant txTime = tx.getSettledAt();

            // Check for repeated transfers to same receiver
            Map<String, Integer> transfers = new HashMap<>();
            recentTxs.stream()
                .filter(t -> t.getSenderVpa().equals(sender))
                .forEach(t -> {
                    String r = t.getReceiverVpa();
                    transfers.put(r, transfers.getOrDefault(r, 0) + 1);
                });

            if (transfers.getOrDefault(receiver, 0) >= 3) {
                alerts.add(new FraudAlert("repeated_transfer", sender, receiver, amount,
                        70, "high", "Repeated transfers to same recipient (" + transfers.get(receiver) + "x)"));
            }

            // High frequency check (multiple transactions within 30 seconds)
            if (lastTransactionTime.containsKey(sender)) {
                long diffSeconds = ChronoUnit.SECONDS.between(
                    Instant.ofEpochMilli(lastTransactionTime.get(sender)),
                    txTime
                );
                if (diffSeconds < 30) {
                    senderFrequency.put(sender, senderFrequency.getOrDefault(sender, 0) + 1);
                    if (senderFrequency.get(sender) >= 2) {
                        alerts.add(new FraudAlert("high_frequency", sender, receiver, amount,
                                75, "high", "High frequency transactions in short time window"));
                    }
                }
            }
            lastTransactionTime.put(sender, txTime.toEpochMilli());

            // Duplicate transaction check (same amount within 5 minutes)
            long duplicateCount = recentTxs.stream()
                .filter(t -> t.getSenderVpa().equals(sender) 
                    && t.getReceiverVpa().equals(receiver)
                    && t.getAmount().equals(amount)
                    && ChronoUnit.MINUTES.between(t.getSettledAt(), txTime) < 5)
                .count();

            if (duplicateCount > 1) {
                duplicatePatterns.put(pair, (int) duplicateCount);
                alerts.add(new FraudAlert("duplicate", sender, receiver, amount,
                        85, "critical", "Potential duplicate transaction detected (" + duplicateCount + " occurrences)"));
            }

            // High amount transfer check
            if (amount.compareTo(new BigDecimal("5000")) > 0) {
                alerts.add(new FraudAlert("high_amount", sender, receiver, amount,
                        60, "medium", "High value transaction (₹" + amount + ")"));
            }
        }

        // Deduplicate and sort by score
        Map<String, FraudAlert> deduped = new LinkedHashMap<>();
        for (FraudAlert alert : alerts) {
            String key = alert.type + ":" + alert.senderVpa + ":" + alert.receiverVpa;
            if (!deduped.containsKey(key) || alert.fraudScore > deduped.get(key).fraudScore) {
                deduped.put(key, alert);
            }
        }

        return deduped.values().stream()
            .sorted((a, b) -> Integer.compare(b.fraudScore, a.fraudScore))
            .limit(10)
            .toList();
    }

    /**
     * Calculate analytics summary.
     */
    public Map<String, Object> getAnalyticsSummary() {
        List<Transaction> allTxs = txRepo.findTop20ByOrderByIdDesc();
        
        int totalTransactions = allTxs.size();
        int successfulTxs = (int) allTxs.stream().filter(t -> "SETTLED".equals(t.getStatus().toString())).count();
        int failedTxs = (int) allTxs.stream().filter(t -> "REJECTED".equals(t.getStatus().toString())).count();
        
        double successRate = totalTransactions > 0 ? (successfulTxs * 100.0) / totalTransactions : 0;
        
        BigDecimal totalAmount = allTxs.stream()
            .filter(t -> "SETTLED".equals(t.getStatus().toString()))
            .map(Transaction::getAmount)
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        Map<String, Integer> hourlyVolume = new HashMap<>();
        Calendar cal = Calendar.getInstance();
        for (int i = 23; i >= 0; i--) {
            cal.setTime(new Date(System.currentTimeMillis() - (i * 60 * 60 * 1000L)));
            String hour = String.format("%02d:00", cal.get(Calendar.HOUR_OF_DAY));
            hourlyVolume.put(hour, 0);
        }

        for (Transaction tx : allTxs) {
            cal.setTime(new Date(tx.getSettledAt().toEpochMilli()));
            String hour = String.format("%02d:00", cal.get(Calendar.HOUR_OF_DAY));
            if (hourlyVolume.containsKey(hour)) {
                hourlyVolume.put(hour, hourlyVolume.get(hour) + 1);
            }
        }

        return Map.of(
            "totalTransactions", totalTransactions,
            "successfulTransactions", successfulTxs,
            "failedTransactions", failedTxs,
            "successRate", String.format("%.2f", successRate) + "%",
            "totalAmount", totalAmount.toPlainString(),
            "averageAmount", totalTransactions > 0 ? totalAmount.divide(new java.math.BigDecimal(totalTransactions), 2, java.math.RoundingMode.HALF_UP).toPlainString() : "0.00",
            "hourlyVolume", hourlyVolume
        );
    }
}
