package com.example.shop;

import com.example.shop.Models.BatchAllocation;
import com.example.shop.Models.Product;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** FIFO batches, stock movement history, dead stock detection, comparison and recommendations. */
@Service
public class InventoryService {
    private static final Map<String, String> DEFAULT_SPECS = Map.of(
        "Wireless Mouse", "Connectivity: 2.4GHz Wireless; Sensor: 1600 DPI Optical; Battery: 1x AA (12 months); Weight: 85g",
        "Mechanical Keyboard", "Switches: Tactile Blue; Layout: 87-Key TKL; Backlight: White LED; Connection: USB-C Wired",
        "Cotton T-Shirt", "Material: 100% Combed Cotton; Fit: Regular; GSM: 180 GSM; Care: Machine Wash",
        "Running Shoes", "Upper: Breathable Mesh; Sole: EVA Cushion; Weight: 260g; Closure: Lace-Up",
        "Backpack", "Capacity: 28L; Laptop Sleeve: Up to 15.6 inch; Material: Water-Resistant Polyester; Pockets: 4",
        "Steel Water Bottle", "Capacity: 750ml; Material: 304 Stainless Steel; Insulation: Double-Wall 12h; Cap: Leak-Proof",
        "Desk Lamp", "Light Source: 9W LED; Color Temp: 3000K-6000K; Brightness: 3 Levels; Power: USB-C",
        "Notebook Pack (5)", "Pages: 160 per book; Paper: 70 GSM Ruled; Size: A5; Binding: Softcover"
    );

    private final JdbcTemplate db;
    private final ZoneId zone;

    public InventoryService(JdbcTemplate db, @Value("${app.zone:Asia/Kolkata}") String zone) {
        this.db = db;
        this.zone = ZoneId.of(zone);
    }

    /** Makes batches match products.stock. Extra stock creates a FIFO batch; missing stock consumes oldest batches first. */
    public void sync(long productId, String kind, Long orderId) {
        sync(productId, kind, orderId, defaultNote(kind, orderId));
    }

    public void sync(long productId, String kind, Long orderId, String note) {
        int currentStock = db.queryForObject("SELECT stock FROM products WHERE id=?", Integer.class, productId);
        int diff = currentStock - batchTotal(productId);
        if (diff == 0) return;
        if (diff > 0) {
            addBatch(productId, diff, OffsetDateTime.now(zone));
        } else {
            int need = -diff;
            for (var b : db.queryForList(
                    "SELECT id, qty_left FROM stock_batches WHERE product_id=? AND qty_left>0 ORDER BY added_at ASC, id ASC",
                    productId)) {
                int take = Math.min(need, ((Number) b.get("QTY_LEFT")).intValue());
                db.update("UPDATE stock_batches SET qty_left=qty_left-? WHERE id=?", take, b.get("ID"));
                if (orderId != null) {
                    db.update("INSERT INTO batch_use(order_id,batch_id,qty) VALUES(?,?,?)", orderId, b.get("ID"), take);
                }
                need -= take;
                if (need == 0) break;
            }
        }
        log(productId, kind, diff, orderId, note);
    }

    /** Adds a new FIFO stock batch with explicit quantity, entry timestamp and note. */
    @Transactional
    public long restockBatch(long productId, int addQty, OffsetDateTime entryAt, String note) {
        if (addQty < 1 || addQty > 100000) {
            throw new IllegalArgumentException("Restock quantity must be between 1 and 100000.");
        }
        db.queryForObject("SELECT id FROM shop_lock WHERE id=1 FOR UPDATE", Integer.class);
        Integer count = db.queryForObject("SELECT COUNT(*) FROM products WHERE id=?", Integer.class, productId);
        if (count == null || count == 0) throw new IllegalArgumentException("Product not found.");
        OffsetDateTime ts = entryAt == null ? OffsetDateTime.now(zone) : entryAt;
        db.update("UPDATE products SET stock = stock + ? WHERE id=?", addQty, productId);
        long batchId = addBatch(productId, addQty, ts);
        String msg = (note == null || note.isBlank()) ? "Batch B-" + String.format("%04d", batchId) + " added" : note.trim();
        log(productId, "ADDED", addQty, null, msg);
        return batchId;
    }

    /** Cancel / verified return: units go back to the exact batches they were allocated from, preserving FIFO dates. */
    public void restore(long orderId, long productId, String kind) {
        var used = db.queryForList(
            "SELECT u.batch_id, u.qty, b.batch_code FROM batch_use u JOIN stock_batches b ON b.id=u.batch_id WHERE u.order_id=? AND b.product_id=?",
            orderId, productId);
        int restoredTotal = 0;
        for (var u : used) {
            int qty = ((Number) u.get("QTY")).intValue();
            db.update("UPDATE stock_batches SET qty_left=qty_left+? WHERE id=?", qty, u.get("BATCH_ID"));
            restoredTotal += qty;
        }
        if (restoredTotal > 0) {
            log(productId, kind, restoredTotal, orderId, defaultNote(kind, orderId));
        }
        sync(productId, kind, orderId, defaultNote(kind, orderId));
    }

    private int batchTotal(long productId) {
        return db.queryForObject("SELECT COALESCE(SUM(qty_left),0) FROM stock_batches WHERE product_id=?", Integer.class, productId);
    }

    private long addBatch(long productId, int qty, OffsetDateTime addedAt) {
        KeyHolder keys = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement(
                "INSERT INTO stock_batches(product_id,batch_code,initial_qty,qty_left,added_at) VALUES(?,?,?,?,?)",
                new String[]{"ID"});
            ps.setLong(1, productId);
            ps.setString(2, "PENDING");
            ps.setInt(3, qty);
            ps.setInt(4, qty);
            ps.setObject(5, addedAt);
            return ps;
        }, keys);
        long batchId = keys.getKey().longValue();
        String code = String.format("B-%04d", batchId);
        db.update("UPDATE stock_batches SET batch_code=? WHERE id=?", code, batchId);
        return batchId;
    }

    private void log(long productId, String kind, int change, Long orderId, String note) {
        db.update(
            "INSERT INTO stock_movements(product_id,kind,change_qty,order_id,moved_at,note) VALUES(?,?,?,?,?,?)",
            productId, kind, change, orderId, OffsetDateTime.now(zone), note == null ? "" : note);
    }

    private static String defaultNote(String kind, Long orderId) {
        return switch (kind) {
            case "OPENING" -> "Opening inventory";
            case "ADDED" -> "New stock added";
            case "SOLD" -> orderId != null ? "Allocated for order #" + orderId : "Order checkout";
            case "CANCELLED" -> orderId != null ? "Restored from cancelled order #" + orderId : "Order cancelled";
            case "RETURNED" -> orderId != null ? "Restored from verified return #" + orderId : "Verified return";
            case "ADJUSTED" -> "Manual stock adjustment";
            default -> kind;
        };
    }

    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void openingStock() {
        db.queryForObject("SELECT id FROM shop_lock WHERE id=1 FOR UPDATE", Integer.class);
        db.update("UPDATE stock_batches SET initial_qty = qty_left WHERE initial_qty = 0 AND qty_left > 0");
        db.update("UPDATE stock_batches SET batch_code = CONCAT('B-', LPAD(CAST(id AS VARCHAR), 4, '0')) WHERE batch_code = '' OR batch_code = 'PENDING'");
        DEFAULT_SPECS.forEach((name, specs) ->
            db.update("UPDATE products SET specs=? WHERE name=? AND (specs IS NULL OR specs='')", specs, name));
        db.queryForList("SELECT id FROM products", Long.class).forEach(id -> sync(id, "OPENING", null, "Opening inventory"));
    }

    // ================= Stock Movement History & In/Out =================
    public List<Map<String, Object>> movements() {
        return movements(null, null);
    }

    public List<Map<String, Object>> movements(String kind, Long productId) {
        StringBuilder sql = new StringBuilder(
            "SELECT m.id, m.product_id, p.name, p.category, m.kind, m.change_qty, m.order_id, m.note, "
            + "FORMATDATETIME(m.moved_at,'dd MMM yyyy') AS move_date, "
            + "FORMATDATETIME(m.moved_at,'HH:mm:ss') AS move_time, "
            + "FORMATDATETIME(m.moved_at,'dd-MM-yyyy HH:mm') AS moved "
            + "FROM stock_movements m JOIN products p ON p.id=m.product_id WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (kind != null && !kind.isBlank()) {
            sql.append(" AND m.kind=?");
            args.add(kind.trim().toUpperCase(Locale.ROOT));
        }
        if (productId != null) {
            sql.append(" AND m.product_id=?");
            args.add(productId);
        }
        sql.append(" ORDER BY m.id DESC LIMIT 200");
        return db.queryForList(sql.toString(), args.toArray());
    }

    public List<Map<String, Object>> inOut() {
        return db.queryForList(
            "SELECT p.id, p.name, p.category, p.stock, "
            + "COALESCE(SUM(CASE WHEN m.change_qty>0 AND m.kind IN ('ADDED','OPENING','ADJUSTED') THEN m.change_qty END),0) AS added_in, "
            + "COALESCE(SUM(CASE WHEN m.change_qty>0 AND m.kind IN ('CANCELLED','RETURNED') THEN m.change_qty END),0) AS returned_in, "
            + "COALESCE(SUM(CASE WHEN m.change_qty>0 THEN m.change_qty END),0) AS stock_in, "
            + "COALESCE(-SUM(CASE WHEN m.change_qty<0 THEN m.change_qty END),0) AS stock_out, "
            + "(SELECT COUNT(*) FROM stock_batches b WHERE b.product_id=p.id AND b.qty_left>0) AS active_batches "
            + "FROM products p LEFT JOIN stock_movements m ON m.product_id=p.id "
            + "GROUP BY p.id, p.name, p.category, p.stock ORDER BY p.name");
    }

    public List<Map<String, Object>> batches() {
        return batches(false);
    }

    public List<Map<String, Object>> batches(boolean includeEmpty) {
        String filter = includeEmpty ? "" : "WHERE b.qty_left>0 ";
        List<Map<String, Object>> rows = db.queryForList(
            "SELECT b.id, b.product_id, b.batch_code, p.name, p.category, b.initial_qty, b.qty_left, "
            + "FORMATDATETIME(b.added_at,'dd MMM yyyy') AS added_date, "
            + "FORMATDATETIME(b.added_at,'HH:mm') AS added_time, "
            + "FORMATDATETIME(b.added_at,'dd-MM-yyyy HH:mm') AS added "
            + "FROM stock_batches b JOIN products p ON p.id=b.product_id "
            + filter
            + "ORDER BY p.name ASC, b.added_at ASC, b.id ASC");
        Set<Long> seenActiveProduct = new HashSet<>();
        for (var r : rows) {
            long pid = ((Number) r.get("PRODUCT_ID")).longValue();
            int left = ((Number) r.get("QTY_LEFT")).intValue();
            int init = ((Number) r.get("INITIAL_QTY")).intValue();
            boolean isOldestActive = left > 0 && seenActiveProduct.add(pid);
            r.put("OLDEST_ACTIVE", isOldestActive);
            int pct = init > 0 ? Math.min(100, Math.round(left * 100f / init)) : (left > 0 ? 100 : 0);
            r.put("PCT_LEFT", pct);
        }
        return rows;
    }

    public List<BatchAllocation> orderAllocations(long orderId) {
        return db.query(
            "SELECT u.batch_id, b.batch_code, b.product_id, p.name AS product_name, u.qty, b.added_at "
            + "FROM batch_use u JOIN stock_batches b ON b.id=u.batch_id JOIN products p ON p.id=b.product_id "
            + "WHERE u.order_id=? ORDER BY p.name, b.added_at ASC, b.id ASC",
            (rs, i) -> new BatchAllocation(
                rs.getLong("batch_id"),
                rs.getString("batch_code"),
                rs.getLong("product_id"),
                rs.getString("product_name"),
                rs.getInt("qty"),
                rs.getObject("added_at", OffsetDateTime.class)),
            orderId);
    }

    // ================= Dead Stock Detection & Promo Discounts =================
    public List<Map<String, Object>> deadStock(int days) {
        return deadStock(days, null);
    }

    /** Not sold for the given days. Discount: under 60 days 10%, 60-89 20%, 90 or more 30%. */
    public List<Map<String, Object>> deadStock(int days, String category) {
        int threshold = Math.max(0, days);
        StringBuilder sql = new StringBuilder(
            "SELECT p.id, p.name, p.category, p.stock, p.price, p.original_price, p.discount_pct, "
            + "COALESCE("
            + "  (SELECT MAX(o.created_at) FROM orders o JOIN order_lines l ON l.order_id=o.id WHERE l.product_id=p.id AND o.status NOT IN ('CANCELLED','RETURNED')),"
            + "  (SELECT MIN(m.moved_at) FROM stock_movements m WHERE m.product_id=p.id),"
            + "  (SELECT MIN(b.added_at) FROM stock_batches b WHERE b.product_id=p.id)"
            + ") AS last_activity, "
            + "DATEDIFF('DAY', COALESCE("
            + "  (SELECT MAX(o.created_at) FROM orders o JOIN order_lines l ON l.order_id=o.id WHERE l.product_id=p.id AND o.status NOT IN ('CANCELLED','RETURNED')),"
            + "  (SELECT MIN(m.moved_at) FROM stock_movements m WHERE m.product_id=p.id),"
            + "  (SELECT MIN(b.added_at) FROM stock_batches b WHERE b.product_id=p.id)"
            + "), CURRENT_TIMESTAMP) AS idle "
            + "FROM products p WHERE p.stock>0");
        List<Object> args = new ArrayList<>();
        if (category != null && !category.isBlank()) {
            sql.append(" AND LOWER(p.category)=LOWER(?)");
            args.add(category.trim());
        }
        sql.append(" ORDER BY idle DESC, p.name");

        var rows = db.queryForList(sql.toString(), args.toArray());
        rows.removeIf(r -> r.get("IDLE") == null || ((Number) r.get("IDLE")).intValue() < threshold);
        rows.forEach(r -> {
            int idle = ((Number) r.get("IDLE")).intValue();
            int off = idle >= 90 ? 30 : idle >= 60 ? 20 : 10;
            String tier = idle >= 90 ? "Deep Clearance" : idle >= 60 ? "Seasonal Markdown" : "Clearance Starter";
            BigDecimal price = (BigDecimal) r.get("PRICE");
            BigDecimal basePrice = r.get("ORIGINAL_PRICE") != null ? (BigDecimal) r.get("ORIGINAL_PRICE") : price;
            int stock = ((Number) r.get("STOCK")).intValue();
            BigDecimal offer = basePrice.multiply(BigDecimal.valueOf(100 - off)).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
            r.put("OFF", off);
            r.put("TIER", tier);
            r.put("OFFER", offer);
            r.put("TIED_VALUE", price.multiply(BigDecimal.valueOf(stock)).setScale(2, RoundingMode.HALF_UP));
            r.put("RECOVERY_VALUE", offer.multiply(BigDecimal.valueOf(stock)).setScale(2, RoundingMode.HALF_UP));
        });
        return rows;
    }

    @Transactional
    public void applyPromotionalDiscount(long productId, int discountPct) {
        if (discountPct < 5 || discountPct > 75) {
            throw new IllegalArgumentException("Promotional discount must be between 5% and 75%.");
        }
        db.queryForObject("SELECT id FROM shop_lock WHERE id=1 FOR UPDATE", Integer.class);
        var rows = db.queryForList("SELECT price, original_price FROM products WHERE id=?", productId);
        if (rows.isEmpty()) throw new IllegalArgumentException("Product not found.");
        BigDecimal currentPrice = (BigDecimal) rows.get(0).get("PRICE");
        BigDecimal orig = rows.get(0).get("ORIGINAL_PRICE") != null ? (BigDecimal) rows.get(0).get("ORIGINAL_PRICE") : currentPrice;
        BigDecimal discounted = orig.multiply(BigDecimal.valueOf(100 - discountPct)).movePointLeft(2).setScale(2, RoundingMode.HALF_UP);
        if (discounted.compareTo(new BigDecimal("0.01")) < 0) {
            discounted = new BigDecimal("0.01");
        }
        db.update("UPDATE products SET original_price=?, price=?, discount_pct=? WHERE id=?", orig, discounted, discountPct, productId);
    }

    @Transactional
    public void clearPromotionalDiscount(long productId) {
        db.queryForObject("SELECT id FROM shop_lock WHERE id=1 FOR UPDATE", Integer.class);
        var rows = db.queryForList("SELECT original_price FROM products WHERE id=?", productId);
        if (rows.isEmpty()) throw new IllegalArgumentException("Product not found.");
        BigDecimal orig = (BigDecimal) rows.get(0).get("ORIGINAL_PRICE");
        if (orig != null) {
            db.update("UPDATE products SET price=?, original_price=NULL, discount_pct=0 WHERE id=?", orig, productId);
        }
    }

    public List<Map<String, Object>> refunds() {
        return db.queryForList(
            "SELECT r.order_id, o.customer, r.amount, r.reason, FORMATDATETIME(r.refunded_at,'dd-MM-yyyy HH:mm') AS done "
            + "FROM refunds r JOIN orders o ON o.id=r.order_id ORDER BY r.refunded_at DESC");
    }

    // ================= Product Comparison =================
    private static final String WITH_SOLD =
        "SELECT p.*, (SELECT COALESCE(SUM(l.quantity),0) FROM order_lines l JOIN orders o ON o.id=l.order_id "
        + "WHERE l.product_id=p.id AND o.status NOT IN ('CANCELLED','RETURNED')) AS sold FROM products p ";

    public List<Map<String, Object>> compare(List<Long> ids) {
        if (ids == null) return List.of();
        List<Map<String, Object>> list = ids.stream()
            .filter(Objects::nonNull)
            .distinct()
            .limit(4)
            .flatMap(id -> db.queryForList(WITH_SOLD + "WHERE p.id=?", id).stream())
            .toList();
        for (var r : list) {
            String specs = (String) r.get("SPECS");
            Product temp = new Product(
                ((Number) r.get("ID")).longValue(),
                (String) r.get("NAME"),
                (String) r.get("CATEGORY"),
                (BigDecimal) r.get("PRICE"),
                ((Number) r.get("STOCK")).intValue(),
                specs,
                (BigDecimal) r.get("ORIGINAL_PRICE"),
                ((Number) r.get("DISCOUNT_PCT")).intValue()
            );
            r.put("SPEC_MAP", temp.specMap());
            r.put("AVAILABILITY", temp.availabilityLabel());
        }
        return list;
    }

    public List<String> comparisonSpecKeys(List<Map<String, Object>> compared) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        for (var r : compared) {
            @SuppressWarnings("unchecked")
            Map<String, String> specMap = (Map<String, String>) r.get("SPEC_MAP");
            if (specMap != null) keys.addAll(specMap.keySet());
        }
        return new ArrayList<>(keys);
    }

    // ================= Purchase-Based Recommendations =================
    public List<String> knownCustomers() {
        return db.queryForList("SELECT DISTINCT customer FROM orders ORDER BY customer", String.class);
    }

    public List<Map<String, Object>> customerCategoryAffinity(String customer) {
        if (customer == null || customer.isBlank()) return List.of();
        return db.queryForList(
            "SELECT p.category, COUNT(DISTINCT o.id) AS orders_count, SUM(ol.quantity) AS units_bought, "
            + "SUM(ol.quantity * ol.unit_price) AS total_spent "
            + "FROM orders o JOIN order_lines ol ON ol.order_id=o.id JOIN products p ON p.id=ol.product_id "
            + "WHERE LOWER(o.customer)=LOWER(?) AND o.status NOT IN ('CANCELLED','RETURNED') "
            + "GROUP BY p.category ORDER BY units_bought DESC, orders_count DESC, p.category",
            customer.trim());
    }

    /** Recommends in-stock products in the customer's frequently purchased categories, excluding items already bought. */
    public List<Map<String, Object>> recommend(String customer) {
        if (customer == null || customer.isBlank()) return List.of();
        String name = customer.trim();
        var affinity = customerCategoryAffinity(name);
        if (affinity.isEmpty()) return List.of();

        Map<String, Integer> categoryRank = new LinkedHashMap<>();
        Map<String, Integer> categoryUnits = new LinkedHashMap<>();
        int rank = 0;
        for (var row : affinity) {
            String cat = (String) row.get("CATEGORY");
            categoryRank.put(cat, rank++);
            categoryUnits.put(cat, ((Number) row.get("UNITS_BOUGHT")).intValue());
        }

        String mine = "SELECT l.product_id FROM order_lines l JOIN orders o ON o.id=l.order_id "
            + "WHERE LOWER(o.customer)=LOWER(?) AND o.status NOT IN ('CANCELLED','RETURNED')";
        List<Map<String, Object>> candidates = db.queryForList(
            WITH_SOLD + "WHERE p.stock>0 AND p.category IN (SELECT category FROM products WHERE id IN (" + mine + ")) "
            + "AND p.id NOT IN (" + mine + ") ORDER BY sold DESC, p.name",
            name, name);

        candidates.sort(Comparator
            .<Map<String, Object>>comparingInt(r -> categoryRank.getOrDefault((String) r.get("CATEGORY"), Integer.MAX_VALUE))
            .thenComparing((a, b) -> Long.compare(((Number) b.get("SOLD")).longValue(), ((Number) a.get("SOLD")).longValue()))
            .thenComparing(r -> (String) r.get("NAME")));

        List<Map<String, Object>> top = candidates.stream().limit(6).toList();
        for (var r : top) {
            String cat = (String) r.get("CATEGORY");
            int units = categoryUnits.getOrDefault(cat, 0);
            r.put("REASON", "Frequently purchased category: " + cat + " (" + units + " unit" + (units == 1 ? "" : "s") + " bought)");
        }
        return top;
    }

    public List<Map<String, Object>> trendingFallback(String customer, int limit) {
        String name = customer == null ? "" : customer.trim();
        if (name.isEmpty()) {
            return db.queryForList(WITH_SOLD + "WHERE p.stock>0 ORDER BY sold DESC, p.name LIMIT ?", limit);
        }
        String mine = "SELECT l.product_id FROM order_lines l JOIN orders o ON o.id=l.order_id "
            + "WHERE LOWER(o.customer)=LOWER(?) AND o.status NOT IN ('CANCELLED','RETURNED')";
        return db.queryForList(WITH_SOLD + "WHERE p.stock>0 AND p.id NOT IN (" + mine + ") ORDER BY sold DESC, p.name LIMIT ?", name, limit);
    }
}
