package com.example.shop;

import com.example.shop.Models.*;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Business rules (service layer) and JdbcTemplate queries. */
@Service
public class ShopService {
    public static final List<String> STATUSES = List.of("PLACED", "PACKED", "SHIPPED", "DELIVERED", "RETURNED", "CANCELLED");
    /** The normal forward journey of an order. */
    public static final List<String> FLOW = List.of("PLACED", "PACKED", "SHIPPED", "DELIVERED");
    private static final String NAME = "[A-Za-z][A-Za-z .']{1,59}";

    private static final RowMapper<Product> PRODUCT = (rs, i) -> new Product(
        rs.getLong("id"),
        rs.getString("name"),
        rs.getString("category"),
        rs.getBigDecimal("price"),
        rs.getInt("stock"),
        rs.getString("specs") == null ? "" : rs.getString("specs"),
        rs.getBigDecimal("original_price"),
        rs.getInt("discount_pct")
    );
    private static final RowMapper<CartLine> CART_LINE = (rs, i) ->
        new CartLine(rs.getLong("product_id"), rs.getString("name"), rs.getBigDecimal("price"), rs.getInt("quantity"), rs.getInt("stock"));
    private static final RowMapper<Order> ORDER = (rs, i) ->
        new Order(rs.getLong("id"), rs.getString("customer"), rs.getString("address"),
            rs.getObject("created_at", OffsetDateTime.class), rs.getString("status"), rs.getBigDecimal("total"));
    private static final RowMapper<OrderLine> ORDER_LINE = (rs, i) ->
        new OrderLine(rs.getLong("id"), rs.getLong("order_id"), rs.getLong("product_id"), rs.getString("name"), rs.getInt("quantity"), rs.getBigDecimal("unit_price"));
    private static final RowMapper<History> HISTORY = (rs, i) ->
        new History(rs.getString("status"), rs.getObject("changed_at", OffsetDateTime.class), rs.getString("note"));
    private static final RowMapper<ReturnRequest> RETURN_REQUEST = (rs, i) -> new ReturnRequest(
        rs.getLong("id"),
        rs.getLong("order_id"),
        rs.getString("customer"),
        rs.getString("reason"),
        rs.getBigDecimal("amount"),
        rs.getString("request_status"),
        rs.getString("refund_status"),
        rs.getString("admin_note") == null ? "" : rs.getString("admin_note"),
        rs.getObject("requested_at", OffsetDateTime.class),
        rs.getObject("reviewed_at", OffsetDateTime.class),
        rs.getObject("verified_at", OffsetDateTime.class),
        rs.getObject("refunded_at", OffsetDateTime.class)
    );

    private final JdbcTemplate db;
    private final InventoryService inventory;
    private final ZoneId zone;
    private final int lowStockLimit;

    public ShopService(JdbcTemplate db, InventoryService inventory, @Value("${app.zone:Asia/Kolkata}") String zone, @Value("${app.low-stock:5}") int lowStockLimit) {
        this.db = db;
        this.inventory = inventory;
        this.zone = ZoneId.of(zone);
        this.lowStockLimit = lowStockLimit;
    }

    public int lowStockLimit() { return lowStockLimit; }
    private void lock() { db.queryForObject("SELECT id FROM shop_lock WHERE id=1 FOR UPDATE", Integer.class); }

    // ================= Starter data =================
    @EventListener(ApplicationReadyEvent.class)
    @Transactional
    public void seed() {
        lock();
        if (db.queryForObject("SELECT COUNT(*) FROM products", Integer.class) > 0) return;
        insertProduct("Wireless Mouse", "Electronics", new BigDecimal("799"), 25,
            "Connectivity: 2.4GHz Wireless; Sensor: 1600 DPI Optical; Battery: 1x AA (12 months); Weight: 85g");
        insertProduct("Mechanical Keyboard", "Electronics", new BigDecimal("1299"), 15,
            "Switches: Tactile Blue; Layout: 87-Key TKL; Backlight: White LED; Connection: USB-C Wired");
        insertProduct("Cotton T-Shirt", "Fashion", new BigDecimal("499"), 40,
            "Material: 100% Combed Cotton; Fit: Regular; GSM: 180 GSM; Care: Machine Wash");
        insertProduct("Running Shoes", "Fashion", new BigDecimal("2499"), 12,
            "Upper: Breathable Mesh; Sole: EVA Cushion; Weight: 260g; Closure: Lace-Up");
        insertProduct("Backpack", "Fashion", new BigDecimal("1199"), 18,
            "Capacity: 28L; Laptop Sleeve: Up to 15.6 inch; Material: Water-Resistant Polyester; Pockets: 4");
        insertProduct("Steel Water Bottle", "Home", new BigDecimal("350"), 4,
            "Capacity: 750ml; Material: 304 Stainless Steel; Insulation: Double-Wall 12h; Cap: Leak-Proof");
        insertProduct("Desk Lamp", "Home", new BigDecimal("899"), 3,
            "Light Source: 9W LED; Color Temp: 3000K-6000K; Brightness: 3 Levels; Power: USB-C");
        insertProduct("Notebook Pack (5)", "Stationery", new BigDecimal("250"), 60,
            "Pages: 160 per book; Paper: 70 GSM Ruled; Size: A5; Binding: Softcover");
    }

    private void insertProduct(String name, String category, BigDecimal price, int stock, String specs) {
        db.update("INSERT INTO products(name,category,price,stock,specs) VALUES(?,?,?,?,?)", name, category, price, stock, specs);
        long pid = db.queryForObject("SELECT id FROM products WHERE name=?", Long.class, name);
        inventory.sync(pid, "ADDED", null, "Initial stock batch");
    }

    // ================= Products =================
    public List<Product> products(String q) {
        return products(q, null);
    }

    public List<Product> products(String q, String category) {
        StringBuilder sql = new StringBuilder("SELECT * FROM products WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase(Locale.ROOT).replaceAll("[%_\\\\]", "") + "%";
            sql.append(" AND (LOWER(name) LIKE ? OR LOWER(category) LIKE ? OR LOWER(specs) LIKE ?)");
            args.add(like); args.add(like); args.add(like);
        }
        if (category != null && !category.isBlank()) {
            sql.append(" AND LOWER(category)=LOWER(?)");
            args.add(category.trim());
        }
        sql.append(" ORDER BY name");
        return db.query(sql.toString(), PRODUCT, args.toArray());
    }

    public List<String> categories() {
        return db.queryForList("SELECT DISTINCT category FROM products ORDER BY category", String.class);
    }

    public Product product(long id) {
        return db.query("SELECT * FROM products WHERE id=?", PRODUCT, id).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Product not found."));
    }

    public List<Product> lowStock() {
        return db.query("SELECT * FROM products WHERE stock <= ? ORDER BY stock, name", PRODUCT, lowStockLimit);
    }

    @Transactional
    public long addProduct(String rawName, String rawCategory, String rawPrice, String rawStock) {
        return addProduct(rawName, rawCategory, rawPrice, rawStock, "");
    }

    @Transactional
    public long addProduct(String rawName, String rawCategory, String rawPrice, String rawStock, String rawSpecs) {
        String name = cleanName(rawName), category = cleanCategory(rawCategory), specs = cleanSpecs(rawSpecs);
        BigDecimal price = parsePrice(rawPrice);
        int stock = parseStock(rawStock);
        lock();
        if (db.queryForObject("SELECT COUNT(*) FROM products WHERE LOWER(name)=LOWER(?)", Integer.class, name) > 0)
            throw new IllegalArgumentException("A product with this name already exists.");
        insertProduct(name, category, price, stock, specs);
        return db.queryForObject("SELECT id FROM products WHERE name=?", Long.class, name);
    }

    @Transactional
    public void updateProduct(long id, String rawName, String rawCategory, String rawPrice, String rawStock) {
        Product existing = product(id);
        updateProduct(id, rawName, rawCategory, rawPrice, rawStock, existing.specs());
    }

    @Transactional
    public void updateProduct(long id, String rawName, String rawCategory, String rawPrice, String rawStock, String rawSpecs) {
        String name = cleanName(rawName), category = cleanCategory(rawCategory), specs = cleanSpecs(rawSpecs);
        BigDecimal price = parsePrice(rawPrice);
        int stock = parseStock(rawStock);
        lock();
        product(id);
        if (db.queryForObject("SELECT COUNT(*) FROM products WHERE LOWER(name)=LOWER(?) AND id<>?", Integer.class, name, id) > 0)
            throw new IllegalArgumentException("Another product already has this name.");
        db.update("UPDATE products SET name=?, category=?, price=?, stock=?, specs=?, original_price=NULL, discount_pct=0 WHERE id=?",
            name, category, price, stock, specs, id);
        inventory.sync(id, "ADJUSTED", null, "Product edited");
    }

    @Transactional
    public void updateStock(long id, Integer stock) {
        if (stock == null || stock < 0 || stock > 100000)
            throw new IllegalArgumentException("Stock must be a whole number from 0 to 100000.");
        lock();
        product(id);
        db.update("UPDATE products SET stock=? WHERE id=?", stock, id);
        inventory.sync(id, "ADJUSTED", null, "Manual stock update");
    }

    @Transactional
    public void restock(long id, Integer addQty, String rawDateTime, String note) {
        if (addQty == null) throw new IllegalArgumentException("Restock quantity is required.");
        OffsetDateTime entryAt = null;
        if (rawDateTime != null && !rawDateTime.isBlank()) {
            try {
                entryAt = java.time.LocalDateTime.parse(rawDateTime.trim()).atZone(zone).toOffsetDateTime();
            } catch (Exception e) {
                throw new IllegalArgumentException("Invalid batch entry date/time.");
            }
        }
        inventory.restockBatch(id, addQty, entryAt, note);
    }

    // ================= Cart =================
    public List<CartLine> cart() {
        return db.query("SELECT c.product_id, p.name, p.price, c.quantity, p.stock FROM cart c JOIN products p ON p.id=c.product_id ORDER BY p.name", CART_LINE);
    }

    public int cartItemCount() {
        Integer sum = db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM cart", Integer.class);
        return sum == null ? 0 : sum;
    }

    public BigDecimal cartTotal() {
        return cart().stream().map(CartLine::lineTotal).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private int inCart(long productId) {
        return db.query("SELECT quantity FROM cart WHERE product_id=?", (rs, i) -> rs.getInt(1), productId).stream().findFirst().orElse(0);
    }

    /** Rule: quantity cannot exceed available stock (counting what is already in the cart). */
    @Transactional
    public void addToCart(long productId, Integer qty) {
        if (qty == null || qty < 1 || qty > 100) throw new IllegalArgumentException("Quantity must be between 1 and 100.");
        lock();
        Product p = product(productId);
        int already = inCart(productId), wanted = already + qty;
        if (wanted > p.stock())
            throw new IllegalArgumentException(p.stock() == 0 ? p.name() + " is out of stock."
                : "Only " + p.stock() + " of " + p.name() + " in stock" + (already > 0 ? " (" + already + " already in your cart)." : "."));
        if (already == 0) db.update("INSERT INTO cart(product_id,quantity) VALUES(?,?)", productId, wanted);
        else db.update("UPDATE cart SET quantity=? WHERE product_id=?", wanted, productId);
    }

    @Transactional
    public void setCartQuantity(long productId, Integer qty) {
        if (qty == null || qty < 1 || qty > 100) throw new IllegalArgumentException("Quantity must be between 1 and 100. Use Remove to delete the item.");
        lock();
        Product p = product(productId);
        if (inCart(productId) == 0) throw new IllegalArgumentException("That item is not in your cart.");
        if (qty > p.stock()) throw new IllegalArgumentException("Only " + p.stock() + " of " + p.name() + " in stock.");
        db.update("UPDATE cart SET quantity=? WHERE product_id=?", qty, productId);
    }

    @Transactional
    public void removeFromCart(long productId) { db.update("DELETE FROM cart WHERE product_id=?", productId); }

    // ================= Checkout (one transaction) =================
    /** Rules: cart not empty; stock re-checked; price copied into each order line; FIFO batches allocated; stock reduced; cart cleared. */
    @Transactional
    public long checkout(String rawCustomer, String rawAddress) {
        String customer = clean(rawCustomer);
        if (!customer.matches(NAME)) throw new IllegalArgumentException("Enter the customer name (letters only, 2-60 characters).");
        String address = clean(rawAddress);
        if (address.length() < 5 || address.length() > 200) throw new IllegalArgumentException("Enter a delivery address of 5-200 characters.");
        lock();
        List<CartLine> lines = cart();
        if (lines.isEmpty()) throw new IllegalArgumentException("Your cart is empty. Add at least one product before checkout.");
        BigDecimal total = BigDecimal.ZERO;
        for (CartLine l : lines) {
            if (l.quantity() > l.stock())
                throw new IllegalArgumentException("Only " + l.stock() + " of " + l.name() + " left in stock. Reduce the quantity in your cart.");
            total = total.add(l.lineTotal());
        }
        OffsetDateTime now = OffsetDateTime.now(zone);
        final BigDecimal orderTotal = total;
        KeyHolder keys = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement("INSERT INTO orders(customer,address,created_at,status,total) VALUES(?,?,?,'PLACED',?)", new String[]{"ID"});
            ps.setString(1, customer); ps.setString(2, address); ps.setObject(3, now); ps.setBigDecimal(4, orderTotal);
            return ps;
        }, keys);
        long orderId = keys.getKey().longValue();
        for (CartLine l : lines) {
            db.update("INSERT INTO order_lines(order_id,product_id,name,quantity,unit_price) VALUES(?,?,?,?,?)",
                orderId, l.productId(), l.name(), l.quantity(), l.price());
            db.update("UPDATE products SET stock = stock - ? WHERE id=?", l.quantity(), l.productId());
            inventory.sync(l.productId(), "SOLD", orderId, "Allocated FIFO for order #" + orderId);
        }
        writeHistory(orderId, "PLACED", "Order placed");
        db.update("DELETE FROM cart");
        return orderId;
    }

    // ================= Orders =================
    public List<Order> orders(String q, String status) {
        StringBuilder sql = new StringBuilder("SELECT * FROM orders WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (status != null && STATUSES.contains(status)) { sql.append(" AND status=?"); args.add(status); }
        if (q != null && !q.isBlank()) {
            String term = q.trim().replaceAll("[%_\\\\]", "");
            sql.append(" AND (LOWER(customer) LIKE ? OR CAST(id AS VARCHAR) = ?)");
            args.add("%" + term.toLowerCase(Locale.ROOT) + "%"); args.add(term.replace("#", ""));
        }
        sql.append(" ORDER BY id DESC LIMIT 200");
        return db.query(sql.toString(), ORDER, args.toArray());
    }

    public List<Order> recentOrders() { return db.query("SELECT * FROM orders ORDER BY id DESC LIMIT 5", ORDER); }

    public List<Order> deliveredOrdersEligibleForReturn() {
        return db.query(
            "SELECT * FROM orders o WHERE o.status='DELIVERED' "
            + "AND NOT EXISTS (SELECT 1 FROM return_requests r WHERE r.order_id=o.id AND r.request_status IN ('PENDING','APPROVED','VERIFIED')) "
            + "ORDER BY o.id DESC",
            ORDER);
    }

    public Order order(long id) {
        return db.query("SELECT * FROM orders WHERE id=?", ORDER, id).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Order not found."));
    }

    public List<OrderLine> lines(long orderId) { return db.query("SELECT * FROM order_lines WHERE order_id=? ORDER BY id", ORDER_LINE, orderId); }
    public List<History> history(long orderId) { return db.query("SELECT * FROM order_history WHERE order_id=? ORDER BY id", HISTORY, orderId); }

    public static String nextStatus(String status) {
        int i = FLOW.indexOf(status);
        return i >= 0 && i < FLOW.size() - 1 ? FLOW.get(i + 1) : null;
    }

    public static boolean canCancel(String status) { return status.equals("PLACED") || status.equals("PACKED"); }
    public static boolean canReturn(String status) { return status.equals("DELIVERED"); }

    @Transactional
    public String advance(long id) {
        lock();
        Order o = order(id);
        String next = nextStatus(o.status());
        if (next == null) throw new IllegalArgumentException("Order #" + id + " is " + o.status() + " and cannot move forward.");
        setStatus(id, next, null);
        return next;
    }

    @Transactional
    public void cancel(long id) {
        lock();
        Order o = order(id);
        if (!canCancel(o.status()))
            throw new IllegalArgumentException("Only PLACED or PACKED orders can be cancelled. Order #" + id + " is " + o.status() + ".");
        restoreStock(id, "CANCELLED");
        setStatus(id, "CANCELLED", "Stock restored");
    }

    // ================= Return & Refund Request Workflow =================
    @Transactional
    public long requestReturn(long orderId, String rawReason) {
        String reason = clean(rawReason);
        if (reason.length() < 3 || reason.length() > 200)
            throw new IllegalArgumentException("Please enter a return reason between 3 and 200 characters.");
        lock();
        Order o = order(orderId);
        if (!canReturn(o.status()))
            throw new IllegalArgumentException("Only DELIVERED orders can request a return. Order #" + orderId + " is " + o.status() + ".");
        Integer active = db.queryForObject(
            "SELECT COUNT(*) FROM return_requests WHERE order_id=? AND request_status IN ('PENDING','APPROVED','VERIFIED')",
            Integer.class, orderId);
        if (active != null && active > 0)
            throw new IllegalArgumentException("Order #" + orderId + " already has an active return request.");
        OffsetDateTime now = OffsetDateTime.now(zone);
        KeyHolder keys = new GeneratedKeyHolder();
        db.update(con -> {
            var ps = con.prepareStatement(
                "INSERT INTO return_requests(order_id,customer,reason,amount,request_status,refund_status,admin_note,requested_at) "
                + "VALUES(?,?,?,?,'PENDING','PENDING','',?)",
                new String[]{"ID"});
            ps.setLong(1, orderId);
            ps.setString(2, o.customer());
            ps.setString(3, reason);
            ps.setBigDecimal(4, o.total());
            ps.setObject(5, now);
            return ps;
        }, keys);
        writeHistory(orderId, o.status(), "Return requested: " + reason);
        return keys.getKey().longValue();
    }

    @Transactional
    public void approveReturnRequest(long requestId, String rawNote) {
        String note = clean(rawNote);
        if (note.length() > 200) throw new IllegalArgumentException("Admin note must be 200 characters or less.");
        lock();
        ReturnRequest req = returnRequest(requestId);
        if (!"PENDING".equals(req.requestStatus()))
            throw new IllegalArgumentException("Only PENDING return requests can be approved.");
        OffsetDateTime now = OffsetDateTime.now(zone);
        db.update(
            "UPDATE return_requests SET request_status='APPROVED', refund_status='PROCESSING', admin_note=?, reviewed_at=? WHERE id=?",
            note, now, requestId);
        writeHistory(req.orderId(), order(req.orderId()).status(),
            "Return request #" + requestId + " approved" + (note.isEmpty() ? "" : ": " + note));
    }

    @Transactional
    public void rejectReturnRequest(long requestId, String rawNote) {
        String note = clean(rawNote);
        if (note.isEmpty()) note = "Return request rejected by admin";
        if (note.length() > 200) throw new IllegalArgumentException("Admin note must be 200 characters or less.");
        lock();
        ReturnRequest req = returnRequest(requestId);
        if (!"PENDING".equals(req.requestStatus()) && !"APPROVED".equals(req.requestStatus()))
            throw new IllegalArgumentException("Only PENDING or APPROVED return requests can be rejected.");
        OffsetDateTime now = OffsetDateTime.now(zone);
        db.update(
            "UPDATE return_requests SET request_status='REJECTED', refund_status='REJECTED', admin_note=?, reviewed_at=? WHERE id=?",
            note, now, requestId);
        writeHistory(req.orderId(), order(req.orderId()).status(), "Return request #" + requestId + " rejected: " + note);
    }

    /** Verifies physical return, restores product & FIFO batch stock, transitions order to RETURNED, and optionally completes refund. */
    @Transactional
    public void verifyAndRestockReturn(long requestId, boolean completeRefund) {
        lock();
        ReturnRequest req = returnRequest(requestId);
        if (!"APPROVED".equals(req.requestStatus()))
            throw new IllegalArgumentException("Only APPROVED return requests can be verified for restocking.");
        Order o = order(req.orderId());
        if (!canReturn(o.status()))
            throw new IllegalArgumentException("Order #" + o.id() + " is " + o.status() + " and cannot be returned.");

        restoreStock(o.id(), "RETURNED");
        OffsetDateTime now = OffsetDateTime.now(zone);
        if (completeRefund) {
            db.update(
                "UPDATE return_requests SET request_status='VERIFIED', refund_status='REFUNDED', verified_at=?, refunded_at=? WHERE id=?",
                now, now, requestId);
            db.update("MERGE INTO refunds(order_id,amount,reason,refunded_at) KEY(order_id) VALUES(?,?,?,?)",
                o.id(), req.amount(), req.reason(), now);
            setStatus(o.id(), "RETURNED", "Return verified, stock restored; refund of INR " + req.amount() + " completed");
        } else {
            db.update(
                "UPDATE return_requests SET request_status='VERIFIED', refund_status='PROCESSING', verified_at=? WHERE id=?",
                now, requestId);
            setStatus(o.id(), "RETURNED", "Return verified & stock restored; refund pending payout");
        }
    }

    @Transactional
    public void completeRefund(long requestId) {
        lock();
        ReturnRequest req = returnRequest(requestId);
        if (!"VERIFIED".equals(req.requestStatus()))
            throw new IllegalArgumentException("Return must be verified before completing the refund.");
        if ("REFUNDED".equals(req.refundStatus()))
            throw new IllegalArgumentException("Refund for request #" + requestId + " is already completed.");
        OffsetDateTime now = OffsetDateTime.now(zone);
        db.update("UPDATE return_requests SET refund_status='REFUNDED', refunded_at=? WHERE id=?", now, requestId);
        db.update("MERGE INTO refunds(order_id,amount,reason,refunded_at) KEY(order_id) VALUES(?,?,?,?)",
            req.orderId(), req.amount(), req.reason(), now);
        writeHistory(req.orderId(), "RETURNED", "Refund of INR " + req.amount() + " marked REFUNDED");
    }

    /** Direct verified return + refund (preserves existing single-step return behavior). */
    @Transactional
    public BigDecimal returnOrder(long id) { return returnOrder(id, null); }

    @Transactional
    public BigDecimal returnOrder(long id, String rawReason) {
        String reason = clean(rawReason).isEmpty() ? "Not specified" : clean(rawReason);
        if (reason.length() > 100) throw new IllegalArgumentException("Return reason must be 100 characters or less.");
        lock();
        Order o = order(id);
        if (!canReturn(o.status()))
            throw new IllegalArgumentException("Only DELIVERED orders can be returned. Order #" + id + " is " + o.status() + ".");
        restoreStock(id, "RETURNED");
        OffsetDateTime now = OffsetDateTime.now(zone);
        db.update("MERGE INTO refunds(order_id,amount,reason,refunded_at) KEY(order_id) VALUES(?,?,?,?)", id, o.total(), reason, now);
        Integer existing = db.queryForObject(
            "SELECT COUNT(*) FROM return_requests WHERE order_id=? AND request_status IN ('PENDING','APPROVED')",
            Integer.class, id);
        if (existing != null && existing > 0) {
            db.update(
                "UPDATE return_requests SET request_status='VERIFIED', refund_status='REFUNDED', reviewed_at=COALESCE(reviewed_at,?), verified_at=?, refunded_at=? "
                + "WHERE order_id=? AND request_status IN ('PENDING','APPROVED')",
                now, now, now, id);
        } else {
            db.update(
                "INSERT INTO return_requests(order_id,customer,reason,amount,request_status,refund_status,admin_note,requested_at,reviewed_at,verified_at,refunded_at) "
                + "VALUES(?,?,?,?,'VERIFIED','REFUNDED','Direct verified return',?,?,?,?)",
                id, o.customer(), reason, o.total(), now, now, now, now);
        }
        setStatus(id, "RETURNED", "Stock restored; refund of INR " + o.total() + " simulated");
        return o.total();
    }

    public ReturnRequest returnRequest(long requestId) {
        return db.query("SELECT * FROM return_requests WHERE id=?", RETURN_REQUEST, requestId).stream().findFirst()
            .orElseThrow(() -> new IllegalArgumentException("Return request not found."));
    }

    public Optional<ReturnRequest> latestReturnForOrder(long orderId) {
        return db.query("SELECT * FROM return_requests WHERE order_id=? ORDER BY id DESC LIMIT 1", RETURN_REQUEST, orderId)
            .stream().findFirst();
    }

    public List<ReturnRequest> returnRequests(String statusFilter) {
        if (statusFilter != null && !statusFilter.isBlank()) {
            return db.query("SELECT * FROM return_requests WHERE request_status=? ORDER BY id DESC", RETURN_REQUEST, statusFilter.trim().toUpperCase(Locale.ROOT));
        }
        return db.query("SELECT * FROM return_requests ORDER BY id DESC", RETURN_REQUEST);
    }

    public Map<String, Integer> returnSummary() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("PENDING", 0);
        m.put("APPROVED", 0);
        m.put("VERIFIED", 0);
        m.put("REJECTED", 0);
        m.put("REFUNDED", 0);
        db.query("SELECT request_status, COUNT(*) AS n FROM return_requests GROUP BY request_status", rs -> {
            m.put(rs.getString("request_status"), rs.getInt("n"));
        });
        Integer refunded = db.queryForObject("SELECT COUNT(*) FROM return_requests WHERE refund_status='REFUNDED'", Integer.class);
        m.put("REFUNDED", refunded == null ? 0 : refunded);
        return m;
    }

    public int pendingReturnsCount() {
        Integer n = db.queryForObject("SELECT COUNT(*) FROM return_requests WHERE request_status IN ('PENDING','APPROVED')", Integer.class);
        return n == null ? 0 : n;
    }

    private void restoreStock(long orderId, String kind) {
        for (OrderLine l : lines(orderId)) {
            db.update("UPDATE products SET stock = stock + ? WHERE id=?", l.quantity(), l.productId());
            inventory.restore(orderId, l.productId(), kind);
        }
    }

    private void setStatus(long id, String status, String note) {
        db.update("UPDATE orders SET status=? WHERE id=?", status, id);
        writeHistory(id, status, note);
    }

    private void writeHistory(long orderId, String status, String note) {
        db.update("INSERT INTO order_history(order_id,status,changed_at,note) VALUES(?,?,?,?)", orderId, status, OffsetDateTime.now(zone), note);
    }

    // ================= Dashboard and reports =================
    public Map<String, Integer> counts() {
        Map<String, Integer> m = new LinkedHashMap<>();
        m.put("products", db.queryForObject("SELECT COUNT(*) FROM products", Integer.class));
        m.put("cart", db.queryForObject("SELECT COUNT(*) FROM cart", Integer.class));
        m.put("orders", db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
        m.put("lines", db.queryForObject("SELECT COUNT(*) FROM order_lines", Integer.class));
        return m;
    }

    public Map<String, Integer> statusSummary() {
        Map<String, Integer> m = new LinkedHashMap<>();
        STATUSES.forEach(s -> m.put(s, 0));
        db.query("SELECT status, COUNT(*) AS n FROM orders GROUP BY status", rs -> { m.put(rs.getString("status"), rs.getInt("n")); });
        return m;
    }

    public BigDecimal revenue() {
        return db.queryForObject("SELECT COALESCE(SUM(total),0) FROM orders WHERE status NOT IN ('CANCELLED','RETURNED')", BigDecimal.class);
    }

    public List<CategorySales> categorySales() {
        record Row(String category, long units, BigDecimal revenue) {}
        List<Row> rows = db.query(
            "SELECT p.category AS category, SUM(ol.quantity) AS units, SUM(ol.quantity * ol.unit_price) AS revenue "
          + "FROM order_lines ol JOIN orders o ON o.id=ol.order_id JOIN products p ON p.id=ol.product_id "
          + "WHERE o.status NOT IN ('CANCELLED','RETURNED') GROUP BY p.category ORDER BY revenue DESC",
            (rs, i) -> new Row(rs.getString("category"), rs.getLong("units"), rs.getBigDecimal("revenue")));
        BigDecimal max = rows.stream().map(Row::revenue).max(Comparator.naturalOrder()).orElse(BigDecimal.ONE);
        return rows.stream().map(r -> new CategorySales(r.category(), r.units(), r.revenue(),
            max.signum() == 0 ? 0 : r.revenue().multiply(BigDecimal.valueOf(100)).divide(max, 0, java.math.RoundingMode.HALF_UP).intValue())).toList();
    }

    // ================= Validation helpers =================
    private static String clean(String raw) { return raw == null ? "" : raw.trim().replaceAll("\\s+", " "); }
    private static String cleanSpecs(String raw) {
        String s = clean(raw);
        if (s.length() > 500) throw new IllegalArgumentException("Specifications must be 500 characters or less.");
        return s;
    }
    private static String cleanName(String raw) {
        String n = clean(raw);
        if (!n.matches("[A-Za-z0-9][A-Za-z0-9 .&'()/-]{1,79}")) throw new IllegalArgumentException("Product name must be 2-80 characters (letters, digits and simple punctuation).");
        return n;
    }
    private static String cleanCategory(String raw) {
        String c = clean(raw);
        if (!c.matches("[A-Za-z][A-Za-z &-]{1,39}")) throw new IllegalArgumentException("Category must be 2-40 letters.");
        return c;
    }
    private static BigDecimal parsePrice(String raw) {
        try {
            BigDecimal p = new BigDecimal(raw.trim());
            if (p.signum() <= 0 || p.compareTo(new BigDecimal("1000000")) > 0 || p.scale() > 2) throw new NumberFormatException();
            return p.setScale(2);
        } catch (NumberFormatException | NullPointerException e) {
            throw new IllegalArgumentException("Price must be between 0.01 and 1000000 with at most two decimals.");
        }
    }
    private static int parseStock(String raw) {
        try {
            int s = Integer.parseInt(raw.trim());
            if (s < 0 || s > 100000) throw new NumberFormatException();
            return s;
        } catch (NumberFormatException | NullPointerException e) {
            throw new IllegalArgumentException("Stock must be a whole number from 0 to 100000.");
        }
    }
}
