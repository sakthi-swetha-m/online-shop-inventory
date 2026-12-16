package com.example.shop;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/** Model classes for the online shopping & inventory system. */
public final class Models {
    private Models() {}

    public record Product(
        long id,
        String name,
        String category,
        BigDecimal price,
        int stock,
        String specs,
        BigDecimal originalPrice,
        int discountPct
    ) {
        public Map<String, String> specMap() {
            Map<String, String> map = new LinkedHashMap<>();
            if (specs == null || specs.isBlank()) return map;
            for (String part : specs.split(";")) {
                String trimmed = part.trim();
                if (trimmed.isEmpty()) continue;
                int idx = trimmed.indexOf(':');
                if (idx > 0 && idx < trimmed.length() - 1) {
                    map.put(trimmed.substring(0, idx).trim(), trimmed.substring(idx + 1).trim());
                } else {
                    map.put("Detail", trimmed);
                }
            }
            return map;
        }

        public String availabilityLabel() {
            if (stock <= 0) return "Out of Stock";
            if (stock <= 5) return "Low Stock";
            return "In Stock";
        }
    }

    /** A cart row joined with its product (current price and stock). */
    public record CartLine(long productId, String name, BigDecimal price, int quantity, int stock) {
        public BigDecimal lineTotal() { return price.multiply(BigDecimal.valueOf(quantity)); }
    }

    public record Order(long id, String customer, String address, OffsetDateTime createdAt, String status, BigDecimal total) {}

    public record OrderLine(long id, long orderId, long productId, String name, int quantity, BigDecimal unitPrice) {
        public BigDecimal lineTotal() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
    }

    public record History(String status, OffsetDateTime changedAt, String note) {}

    /** One row of the category-wise sales report. pct is the bar width (0-100). */
    public record CategorySales(String category, long units, BigDecimal revenue, int pct) {}

    public record ReturnRequest(
        long id,
        long orderId,
        String customer,
        String reason,
        BigDecimal amount,
        String requestStatus,
        String refundStatus,
        String adminNote,
        OffsetDateTime requestedAt,
        OffsetDateTime reviewedAt,
        OffsetDateTime verifiedAt,
        OffsetDateTime refundedAt
    ) {}

    public record BatchAllocation(long batchId, String batchCode, long productId, String productName, int qty, OffsetDateTime addedAt) {}
}
