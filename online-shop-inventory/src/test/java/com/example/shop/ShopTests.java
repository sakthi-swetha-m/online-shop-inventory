package com.example.shop;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.math.BigDecimal;
import java.util.concurrent.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** Step 6 - JUnit tests. Uses an in-memory H2 database that is reset before every test. */
@SpringBootTest(properties = {"spring.datasource.url=jdbc:h2:mem:shoptest;DB_CLOSE_DELAY=-1"})
@AutoConfigureMockMvc
class ShopTests {
    @Autowired ShopService service;
    @Autowired InventoryService inventory;
    @Autowired JdbcTemplate db;
    @Autowired MockMvc mvc;
    long mouse, keyboard, bottle;   // Wireless Mouse (799), Mechanical Keyboard (1299), Steel Water Bottle (350, stock 4)

    @BeforeEach void reset() {
        db.update("DELETE FROM return_requests"); db.update("DELETE FROM refunds");
        db.update("DELETE FROM batch_use"); db.update("DELETE FROM stock_batches"); db.update("DELETE FROM stock_movements");
        db.update("DELETE FROM order_history"); db.update("DELETE FROM order_lines"); db.update("DELETE FROM orders");
        db.update("DELETE FROM cart"); db.update("DELETE FROM products");
        service.seed();
        mouse = id("Wireless Mouse"); keyboard = id("Mechanical Keyboard"); bottle = id("Steel Water Bottle");
    }
    long id(String name) { return db.queryForObject("SELECT id FROM products WHERE name=?", Long.class, name); }
    int stock(long productId) { return db.queryForObject("SELECT stock FROM products WHERE id=?", Integer.class, productId); }
    static void assertMoney(String expected, BigDecimal actual) { assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual); }
    long placeSampleOrder() {
        service.addToCart(mouse, 2); service.addToCart(keyboard, 1);
        return service.checkout("Arun Kumar", "12 Main Street, Madurai");
    }

    // ---- Test case 1 from the sheet: 2 x 799 + 1 x 1,299 -> total 2,897 ----
    @Test void checkoutTotalIsCalculatedAndStockReduced() {
        long orderId = placeSampleOrder();
        assertMoney("2897", service.order(orderId).total());
        assertEquals("PLACED", service.order(orderId).status());
        assertEquals(2, service.lines(orderId).size());
        assertEquals(23, stock(mouse)); assertEquals(14, stock(keyboard));
        assertTrue(service.cart().isEmpty());
        assertEquals(1, service.history(orderId).size());
    }

    // ---- Test case 2 from the sheet: cancel a SHIPPED order -> rejected ----
    @Test void cancelShippedOrderIsRejected() {
        long orderId = placeSampleOrder();
        service.advance(orderId); service.advance(orderId);   // PACKED, SHIPPED
        assertEquals("SHIPPED", service.order(orderId).status());
        assertThrows(IllegalArgumentException.class, () -> service.cancel(orderId));
        assertEquals("SHIPPED", service.order(orderId).status());
        assertEquals(23, stock(mouse));                        // stock unchanged
    }

    // ---- Test case 3 from the sheet: return a DELIVERED order -> stock goes back up ----
    @Test void returnDeliveredOrderRestoresStock() {
        long orderId = placeSampleOrder();
        service.advance(orderId); service.advance(orderId); service.advance(orderId);
        assertEquals("DELIVERED", service.order(orderId).status());
        assertMoney("2897", service.returnOrder(orderId));     // simulated refund
        assertEquals("RETURNED", service.order(orderId).status());
        assertEquals(25, stock(mouse)); assertEquals(15, stock(keyboard));
        assertThrows(IllegalArgumentException.class, () -> service.returnOrder(orderId));   // cannot return twice
    }

    @Test void cancelPlacedOrPackedRestoresStock() {
        long a = placeSampleOrder();
        service.cancel(a);
        assertEquals("CANCELLED", service.order(a).status()); assertEquals(25, stock(mouse));
        long b = placeSampleOrder(); service.advance(b);        // PACKED
        service.cancel(b);
        assertEquals(25, stock(mouse)); assertEquals(15, stock(keyboard));
        assertThrows(IllegalArgumentException.class, () -> service.cancel(b));   // already cancelled
        assertThrows(IllegalArgumentException.class, () -> service.advance(b));  // cannot move forward
    }

    @Test void returnOnlyAfterDelivery() {
        long orderId = placeSampleOrder();
        assertThrows(IllegalArgumentException.class, () -> service.returnOrder(orderId));
        assertEquals(23, stock(mouse));
    }

    @Test void checkoutNeedsItemsAndValidDetails() {
        assertThrows(IllegalArgumentException.class, () -> service.checkout("Arun Kumar", "12 Main Street, Madurai"));   // empty cart
        service.addToCart(mouse, 1);
        assertThrows(IllegalArgumentException.class, () -> service.checkout("<script>", "12 Main Street, Madurai"));
        assertThrows(IllegalArgumentException.class, () -> service.checkout("Arun Kumar", "x"));
        assertEquals(1, service.cart().size());                                           // nothing was lost by the failed attempts
        assertTrue(service.orders(null, null).isEmpty());
    }

    @Test void quantityCannotExceedStock() {
        assertThrows(IllegalArgumentException.class, () -> service.addToCart(bottle, 5));   // only 4 in stock
        service.addToCart(bottle, 3);
        assertThrows(IllegalArgumentException.class, () -> service.addToCart(bottle, 2));   // 3 + 2 > 4
        assertThrows(IllegalArgumentException.class, () -> service.setCartQuantity(bottle, 5));
        assertThrows(IllegalArgumentException.class, () -> service.addToCart(bottle, 0));
        service.setCartQuantity(bottle, 4);
        assertEquals(4, service.cart().get(0).quantity());
        service.removeFromCart(bottle);
        assertTrue(service.cart().isEmpty());
    }

    @Test void stockChangedAfterAddingToCartIsCaughtAtCheckout() {
        service.addToCart(bottle, 4);
        service.updateStock(bottle, 2);
        assertThrows(IllegalArgumentException.class, () -> service.checkout("Arun Kumar", "12 Main Street, Madurai"));
        assertEquals(2, stock(bottle));
    }

    @Test void priceIsSavedInTheOrderLine() {
        long orderId = placeSampleOrder();
        service.updateProduct(mouse, "Wireless Mouse", "Electronics", "999.00", "23");
        var line = service.lines(orderId).stream().filter(l -> l.productId() == mouse).findFirst().orElseThrow();
        assertMoney("799", line.unitPrice());
        assertMoney("2897", service.order(orderId).total());
    }

    @Test void productValidationSearchAndStockUpdate() {
        assertThrows(IllegalArgumentException.class, () -> service.addProduct("Wireless Mouse", "Electronics", "10", "5"));   // duplicate
        assertThrows(IllegalArgumentException.class, () -> service.addProduct("Pen", "Stationery", "-5", "5"));
        assertThrows(IllegalArgumentException.class, () -> service.addProduct("Pen", "Stationery", "abc", "5"));
        assertThrows(IllegalArgumentException.class, () -> service.addProduct("Pen", "Stationery", "5", "-1"));
        assertThrows(IllegalArgumentException.class, () -> service.addProduct("Pen", "12345", "5", "1"));
        long pen = service.addProduct("Gel Pen", "Stationery", "20.50", "100");
        assertMoney("20.50", service.product(pen).price());
        assertEquals(1, service.products("gel").size());
        assertEquals(2, service.products("ELECTRONICS").size());
        service.updateStock(pen, 7); assertEquals(7, stock(pen));
        assertThrows(IllegalArgumentException.class, () -> service.updateStock(pen, -3));
    }

    @Test void lowStockAndCategoryReport() {
        assertEquals(2, service.lowStock().size());            // Steel Water Bottle (4) and Desk Lamp (3)
        service.addToCart(bottle, 4); service.checkout("Priya", "5 Lake Road, Madurai");
        assertEquals(0, stock(bottle));
        assertEquals(2, service.lowStock().size());
        placeSampleOrder();
        var sales = service.categorySales();
        assertEquals("Electronics", sales.get(0).category());
        assertMoney("2897", sales.get(0).revenue()); assertEquals(100, sales.get(0).pct());
        assertEquals(3, sales.get(0).units());
        assertMoney("1400", sales.get(1).revenue());           // Home: 4 x 350
        // cancelled orders are not counted
        long last = service.orders(null, null).get(0).id(); service.cancel(last);
        assertEquals(1, service.categorySales().size());
        assertMoney("1400", service.revenue());
    }

    @Test void statusSummaryAndOrderSearch() {
        long a = placeSampleOrder(); service.advance(a);
        service.addToCart(mouse, 1); long b = service.checkout("Priya Dharshini", "5 Lake Road, Madurai");
        var summary = service.statusSummary();
        assertEquals(1, summary.get("PACKED")); assertEquals(1, summary.get("PLACED")); assertEquals(0, summary.get("DELIVERED"));
        assertEquals(1, service.orders("priya", null).size());
        assertEquals(1, service.orders("#" + a, null).size());
        assertEquals(1, service.orders(null, "PACKED").size());
        assertEquals(2, service.orders("", "").size());
        assertEquals(2, service.counts().get("orders")); assertEquals(3, service.counts().get("lines"));
    }

    @Test void onlyOneCheckoutWinsTheLastUnit() throws Exception {
        db.update("UPDATE products SET stock=1 WHERE id=?", mouse);
        service.addToCart(mouse, 1);
        ExecutorService pool = Executors.newFixedThreadPool(2); CountDownLatch start = new CountDownLatch(1);
        Callable<Boolean> task = () -> { start.await(); try { service.checkout("Racer One", "12 Main Street, Madurai"); return true; } catch (IllegalArgumentException e) { return false; } };
        try {
            var a = pool.submit(task); var b = pool.submit(task); start.countDown();
            assertNotEquals(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertEquals(1, service.orders(null, null).size()); assertEquals(0, stock(mouse));
        } finally { pool.shutdownNow(); }
    }

    // ---- Login, CSRF and pages ----
    @Test void loginWrongPasswordAndProtectedPages() throws Exception {
        mvc.perform(get("/")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/login")).andExpect(status().isOk());
        mvc.perform(formLogin().user("admin").password("wrong")).andExpect(redirectedUrl("/login?error"));
        mvc.perform(get("/login").param("error", "")).andExpect(content().string(containsString("Wrong username or password")));
        mvc.perform(formLogin().user("admin").password("shop123")).andExpect(redirectedUrl("/"));
    }

    @Test void pagesAndActionsWork() throws Exception {
        mvc.perform(get("/").with(user("admin"))).andExpect(status().isOk()).andExpect(content().string(containsString("Low-stock alert")));
        mvc.perform(get("/products").with(user("admin")).param("q", "mouse")).andExpect(status().isOk()).andExpect(content().string(containsString("Wireless Mouse")));
        mvc.perform(get("/products/new").with(user("admin"))).andExpect(status().isOk());
        mvc.perform(get("/reports").with(user("admin"))).andExpect(status().isOk());
        mvc.perform(post("/cart/add").with(user("admin")).param("productId", "" + mouse).param("quantity", "1")).andExpect(status().isForbidden());   // no CSRF token
        mvc.perform(post("/cart/add").with(user("admin")).with(csrf()).param("productId", "" + mouse).param("quantity", "2")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/cart/add").with(user("admin")).with(csrf()).param("productId", "" + keyboard).param("quantity", "1")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/cart").with(user("admin"))).andExpect(content().string(containsString("2,897.00")));
        mvc.perform(post("/checkout").with(user("admin")).with(csrf()).param("customer", "Gokul").param("address", "7 Temple Street, Madurai")).andExpect(status().is3xxRedirection());
        long orderId = service.orders(null, null).get(0).id();
        mvc.perform(get("/orders/" + orderId).with(user("admin"))).andExpect(content().string(containsString("Gokul"))).andExpect(content().string(containsString("Mark as PACKED")));
        mvc.perform(get("/orders/" + orderId + "/invoice").with(user("admin"))).andExpect(status().isOk()).andExpect(content().string(containsString("INV-")));
        // server validation: bad product form is shown again with the message
        mvc.perform(post("/products").with(user("admin")).with(csrf()).param("name", "Pen").param("category", "Stationery").param("price", "abc").param("stock", "5"))
            .andExpect(status().isOk()).andExpect(content().string(containsString("Price must be")));
        // a rejected action returns to the page with an error flash message
        mvc.perform(post("/orders/" + orderId + "/return").with(user("admin")).with(csrf())).andExpect(status().is3xxRedirection()).andExpect(flash().attributeExists("error"));
    }

    // ---- 1. Product Comparison ----
    @Test void productComparisonIncludesSpecsPriceCategoryAndStock() throws Exception {
        long pad = service.addProduct("Gaming Desk Mat", "Electronics", "599", "10", "Size: Extended XL; Surface: Micro-weave");
        var compared = inventory.compare(java.util.List.of(mouse, keyboard, pad));
        assertEquals(3, compared.size());
        assertEquals("In Stock", compared.get(0).get("AVAILABILITY"));
        @SuppressWarnings("unchecked")
        var specs = (java.util.Map<String, String>) compared.get(2).get("SPEC_MAP");
        assertEquals("Extended XL", specs.get("Size"));

        mvc.perform(get("/compare").with(user("admin")).param("id", "" + mouse, "" + keyboard, "" + pad))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Wireless Mouse")))
            .andExpect(content().string(containsString("Mechanical Keyboard")))
            .andExpect(content().string(containsString("Extended XL")));
    }

    // ---- 2. Return & Refund Request Workflow ----
    @Test void returnRequestApproveRejectVerifyAndRefundWorkflow() throws Exception {
        long o1 = placeSampleOrder();
        service.advance(o1); service.advance(o1); service.advance(o1); // DELIVERED
        assertEquals(23, stock(mouse));

        long req1 = service.requestReturn(o1, "Defective mouse wheel");
        assertEquals("DELIVERED", service.order(o1).status());
        assertEquals(23, stock(mouse)); // stock NOT updated before verification

        service.approveReturnRequest(req1, "Approved for inspection");
        assertEquals("APPROVED", service.returnRequest(req1).requestStatus());
        assertEquals("PROCESSING", service.returnRequest(req1).refundStatus());
        assertEquals(23, stock(mouse)); // still NOT updated until verified

        service.verifyAndRestockReturn(req1, false);
        assertEquals("VERIFIED", service.returnRequest(req1).requestStatus());
        assertEquals("PROCESSING", service.returnRequest(req1).refundStatus());
        assertEquals("RETURNED", service.order(o1).status());
        assertEquals(25, stock(mouse)); // stock restored after verification!
        assertEquals(15, stock(keyboard));

        service.completeRefund(req1);
        assertEquals("REFUNDED", service.returnRequest(req1).refundStatus());
        assertEquals(1, inventory.refunds().size());

        // Rejection path does not change stock
        service.addToCart(mouse, 1);
        long o2 = service.checkout("Meena Devi", "44 South Street, Madurai");
        service.advance(o2); service.advance(o2); service.advance(o2);
        long req2 = service.requestReturn(o2, "Changed mind");
        service.rejectReturnRequest(req2, "Outside return policy");
        assertEquals("REJECTED", service.returnRequest(req2).requestStatus());
        assertEquals("REJECTED", service.returnRequest(req2).refundStatus());
        assertEquals("DELIVERED", service.order(o2).status());
        assertEquals(24, stock(mouse));

        mvc.perform(get("/returns").with(user("admin"))).andExpect(status().isOk())
            .andExpect(content().string(containsString("Defective mouse wheel")))
            .andExpect(content().string(containsString("REFUNDED")));
    }

    // ---- 3. Dead Stock Detection & Promo Discounts ----
    @Test void deadStockDetectionAndPromoDiscount() throws Exception {
        long lamp = id("Desk Lamp");
        db.update("UPDATE stock_movements SET moved_at = DATEADD('DAY', -75, CURRENT_TIMESTAMP) WHERE product_id=?", lamp);
        db.update("UPDATE stock_batches SET added_at = DATEADD('DAY', -75, CURRENT_TIMESTAMP) WHERE product_id=?", lamp);

        var dead30 = inventory.deadStock(30);
        assertEquals(1, dead30.size());
        assertEquals("Desk Lamp", dead30.get(0).get("NAME"));
        assertEquals(20, dead30.get(0).get("OFF")); // 60-89 days -> 20%
        assertTrue(inventory.deadStock(90).isEmpty());

        inventory.applyPromotionalDiscount(lamp, 20);
        var updated = service.product(lamp);
        assertMoney("719.20", updated.price());
        assertMoney("899.00", updated.originalPrice());
        assertEquals(20, updated.discountPct());

        inventory.clearPromotionalDiscount(lamp);
        assertMoney("899.00", service.product(lamp).price());
        assertEquals(0, service.product(lamp).discountPct());

        mvc.perform(get("/dead-stock").with(user("admin")).param("days", "30"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Desk Lamp")))
            .andExpect(content().string(containsString("20% OFF")));
    }

    // ---- 4 & 6. Stock Movement History and Stock In / Stock Out ----
    @Test void stockMovementHistoryAndInOutTracking() {
        long o1 = placeSampleOrder(); // -2 mouse, -1 keyboard (SOLD)
        service.cancel(o1);           // +2 mouse, +1 keyboard (CANCELLED)
        long o2 = placeSampleOrder(); // -2 mouse, -1 keyboard (SOLD)
        service.advance(o2); service.advance(o2); service.advance(o2);
        service.returnOrder(o2, "Damaged"); // +2 mouse, +1 keyboard (RETURNED)

        assertFalse(inventory.movements("ADDED", mouse).isEmpty());
        assertEquals(2, inventory.movements("SOLD", mouse).size());
        assertEquals(1, inventory.movements("CANCELLED", mouse).size());
        assertEquals(1, inventory.movements("RETURNED", mouse).size());

        var mouseSummary = inventory.inOut().stream()
            .filter(r -> "Wireless Mouse".equals(r.get("NAME")))
            .findFirst().orElseThrow();
        assertEquals(25L, ((Number) mouseSummary.get("ADDED_IN")).longValue());
        assertEquals(4L, ((Number) mouseSummary.get("RETURNED_IN")).longValue());
        assertEquals(4L, ((Number) mouseSummary.get("STOCK_OUT")).longValue());
        assertEquals(25, ((Number) mouseSummary.get("STOCK")).intValue());
    }

    // ---- 5. Purchase-Based Product Recommendations ----
    @Test void purchaseBasedRecommendationsPrioritizeFrequentCategories() {
        long notebook = id("Notebook Pack (5)");
        service.addToCart(mouse, 3);       // Electronics x3
        service.addToCart(notebook, 1);    // Stationery x1
        service.checkout("Kavya Nair", "9 Anna Salai, Chennai");

        var affinity = inventory.customerCategoryAffinity("Kavya Nair");
        assertEquals("Electronics", affinity.get(0).get("CATEGORY"));

        var recs = inventory.recommend("Kavya Nair");
        assertFalse(recs.isEmpty());
        assertEquals("Mechanical Keyboard", recs.get(0).get("NAME")); // Electronics unpurchased item
        assertTrue(recs.stream().noneMatch(r -> "Wireless Mouse".equals(r.get("NAME"))));
    }

    // ---- 7. FIFO Stock Management ----
    @Test void fifoStockManagementAllocatesOldestBatchFirst() {
        // Make initial 25-unit batch 10 days old, then add a newer 10-unit batch
        db.update("UPDATE stock_batches SET added_at = DATEADD('DAY', -10, CURRENT_TIMESTAMP) WHERE product_id=?", mouse);
        long newerBatchId = inventory.restockBatch(mouse, 10, null, "Second shipment");
        assertEquals(35, stock(mouse));

        service.addToCart(mouse, 28);
        long orderId = service.checkout("Vikram Rao", "21 MG Road, Bengaluru");
        assertEquals(7, stock(mouse));

        var allocs = inventory.orderAllocations(orderId);
        assertEquals(2, allocs.size());
        assertEquals(25, allocs.get(0).qty()); // Oldest batch fully consumed first
        assertEquals(3, allocs.get(1).qty());  // Remaining 3 from newer batch
        assertEquals(newerBatchId, allocs.get(1).batchId());

        Integer newerLeft = db.queryForObject("SELECT qty_left FROM stock_batches WHERE id=?", Integer.class, newerBatchId);
        assertEquals(7, newerLeft);

        // Cancel restores exact quantities back to original FIFO batches
        service.cancel(orderId);
        assertEquals(35, stock(mouse));
        Integer restoredNewerLeft = db.queryForObject("SELECT qty_left FROM stock_batches WHERE id=?", Integer.class, newerBatchId);
        assertEquals(10, restoredNewerLeft);
    }

    // ---- Customer Role & Storefront Access ----
    @Test void customerRoleAccessAndStorefrontRoutes() throws Exception {
        mvc.perform(formLogin().user("customer").password("customer123"))
            .andExpect(redirectedUrl("/shop"));
        mvc.perform(get("/shop").with(user("customer").roles("CUSTOMER")))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Wireless Mouse")));
        mvc.perform(get("/inventory").with(user("customer").roles("CUSTOMER")))
            .andExpect(status().isForbidden());
        mvc.perform(get("/dead-stock").with(user("customer").roles("CUSTOMER")))
            .andExpect(status().isForbidden());
    }
}
