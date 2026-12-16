package com.example.shop;

import com.example.shop.Models.Product;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.util.Map;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** Main web controller for dashboard, storefront, products, cart, orders, returns and reports. */
@Controller
public class ShopController {
    private final ShopService service;
    private final InventoryService inventory;

    public ShopController(ShopService service, InventoryService inventory) {
        this.service = service;
        this.inventory = inventory;
    }

    @ModelAttribute
    public void navContext(Model m, Authentication auth) {
        m.addAttribute("cartCount", service.cartItemCount());
        m.addAttribute("pendingReturnsCount", service.pendingReturnsCount());
        boolean isCustomer = auth != null && auth.getAuthorities().stream()
            .anyMatch(g -> "ROLE_CUSTOMER".equals(g.getAuthority()));
        m.addAttribute("isCustomer", isCustomer);
        m.addAttribute("currentUser", auth != null ? auth.getName() : "");
    }

    // ---------- Login & dashboard ----------
    @GetMapping("/login")
    public String login() { return "login"; }

    @GetMapping("/")
    public String dashboard(Model m) {
        m.addAttribute("counts", service.counts());
        m.addAttribute("statusSummary", service.statusSummary());
        m.addAttribute("revenue", service.revenue());
        m.addAttribute("lowStock", service.lowStock());
        m.addAttribute("limit", service.lowStockLimit());
        m.addAttribute("recent", service.recentOrders());
        m.addAttribute("deadStockCount", inventory.deadStock(30).size());
        m.addAttribute("returnSummary", service.returnSummary());
        return "dashboard";
    }

    // ---------- Customer Storefront ----------
    @GetMapping("/shop")
    public String shop(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) String customer,
            Model m) {
        m.addAttribute("products", service.products(q, category));
        m.addAttribute("categories", service.categories());
        m.addAttribute("q", q == null ? "" : q);
        m.addAttribute("selectedCategory", category == null ? "" : category);
        m.addAttribute("limit", service.lowStockLimit());
        m.addAttribute("knownCustomers", inventory.knownCustomers());
        m.addAttribute("customer", customer == null ? "" : customer);
        m.addAttribute("picks", inventory.recommend(customer));
        return "shop";
    }

    // ---------- Products ----------
    @GetMapping("/products")
    public String products(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String category,
            Model m) {
        m.addAttribute("products", service.products(q, category));
        m.addAttribute("categories", service.categories());
        m.addAttribute("q", q == null ? "" : q);
        m.addAttribute("selectedCategory", category == null ? "" : category);
        m.addAttribute("limit", service.lowStockLimit());
        return "products";
    }

    @GetMapping("/products/new")
    public String newProduct(Model m) {
        return form(m, "Add product", "/products",
            Map.of("name", "", "category", "", "price", "", "stock", "0", "specs", ""));
    }

    @GetMapping("/products/{id}/edit")
    public String editProduct(@PathVariable long id, Model m) {
        Product p = service.product(id);
        return form(m, "Edit product #" + id, "/products/" + id,
            Map.of(
                "name", p.name(),
                "category", p.category(),
                "price", p.price().toPlainString(),
                "stock", String.valueOf(p.stock()),
                "specs", p.specs() == null ? "" : p.specs()));
    }

    @PostMapping("/products")
    public String addProduct(
            @RequestParam String name,
            @RequestParam String category,
            @RequestParam String price,
            @RequestParam String stock,
            @RequestParam(required = false, defaultValue = "") String specs,
            Model m, RedirectAttributes r) {
        try {
            service.addProduct(name, category, price, stock, specs);
            r.addFlashAttribute("message", "Product added and initial FIFO batch created.");
            return "redirect:/products";
        } catch (IllegalArgumentException e) {
            m.addAttribute("error", e.getMessage());
            return form(m, "Add product", "/products",
                Map.of("name", name, "category", category, "price", price, "stock", stock, "specs", specs));
        }
    }

    @PostMapping("/products/{id}")
    public String updateProduct(
            @PathVariable long id,
            @RequestParam String name,
            @RequestParam String category,
            @RequestParam String price,
            @RequestParam String stock,
            @RequestParam(required = false, defaultValue = "") String specs,
            Model m, RedirectAttributes r) {
        try {
            service.updateProduct(id, name, category, price, stock, specs);
            r.addFlashAttribute("message", "Product updated.");
            return "redirect:/products";
        } catch (IllegalArgumentException e) {
            m.addAttribute("error", e.getMessage());
            return form(m, "Edit product #" + id, "/products/" + id,
                Map.of("name", name, "category", category, "price", price, "stock", stock, "specs", specs));
        }
    }

    @PostMapping("/products/{id}/stock")
    public String updateStock(@PathVariable long id, @RequestParam Integer stock, HttpServletRequest req, RedirectAttributes r) {
        service.updateStock(id, stock);
        r.addFlashAttribute("message", "Stock updated.");
        return back(req, "/products");
    }

    @PostMapping("/products/{id}/restock")
    public String restockProduct(
            @PathVariable long id,
            @RequestParam Integer addQty,
            @RequestParam(required = false) String addedAt,
            @RequestParam(required = false) String note,
            HttpServletRequest req, RedirectAttributes r) {
        service.restock(id, addQty, addedAt, note);
        r.addFlashAttribute("message", "Added " + addQty + " units as a new FIFO stock batch.");
        return back(req, "/inventory");
    }

    private String form(Model m, String title, String action, Map<String, String> values) {
        m.addAttribute("title", title);
        m.addAttribute("action", action);
        m.addAttribute("f", values);
        return "product-form";
    }

    // ---------- Cart & checkout ----------
    @GetMapping("/cart")
    public String cart(@RequestParam(required = false) String customer, Model m) {
        m.addAttribute("lines", service.cart());
        m.addAttribute("total", service.cartTotal());
        m.addAttribute("knownCustomers", inventory.knownCustomers());
        m.addAttribute("customer", customer == null ? "" : customer);
        m.addAttribute("picks", inventory.recommend(customer));
        return "cart";
    }

    @PostMapping("/cart/add")
    public String addToCart(@RequestParam long productId, @RequestParam Integer quantity, HttpServletRequest req, RedirectAttributes r) {
        service.addToCart(productId, quantity);
        r.addFlashAttribute("message", "Added to cart.");
        return back(req, "/products");
    }

    @PostMapping("/cart/{productId}/update")
    public String updateCart(@PathVariable long productId, @RequestParam Integer quantity, RedirectAttributes r) {
        service.setCartQuantity(productId, quantity);
        r.addFlashAttribute("message", "Cart updated.");
        return "redirect:/cart";
    }

    @PostMapping("/cart/{productId}/remove")
    public String removeFromCart(@PathVariable long productId, RedirectAttributes r) {
        service.removeFromCart(productId);
        r.addFlashAttribute("message", "Item removed from cart.");
        return "redirect:/cart";
    }

    @PostMapping("/checkout")
    public String checkout(@RequestParam String customer, @RequestParam String address, RedirectAttributes r) {
        long id = service.checkout(customer, address);
        r.addFlashAttribute("message", "Order #" + id + " placed. Stock allocated from oldest FIFO batches.");
        return "redirect:/orders/" + id;
    }

    // ---------- Orders ----------
    @GetMapping("/orders")
    public String orders(@RequestParam(required = false) String q, @RequestParam(required = false) String status, Model m) {
        m.addAttribute("orders", service.orders(q, status));
        m.addAttribute("q", q == null ? "" : q);
        m.addAttribute("status", status == null ? "" : status);
        m.addAttribute("statuses", ShopService.STATUSES);
        return "orders";
    }

    @GetMapping("/orders/{id}")
    public String orderDetails(@PathVariable long id, Model m) {
        var o = service.order(id);
        m.addAttribute("o", o);
        m.addAttribute("lines", service.lines(id));
        m.addAttribute("history", service.history(id));
        m.addAttribute("allocations", inventory.orderAllocations(id));
        m.addAttribute("returnReq", service.latestReturnForOrder(id).orElse(null));
        m.addAttribute("next", ShopService.nextStatus(o.status()));
        m.addAttribute("canCancel", ShopService.canCancel(o.status()));
        m.addAttribute("canReturn", ShopService.canReturn(o.status()));
        m.addAttribute("flow", ShopService.FLOW);
        m.addAttribute("flowIdx", ShopService.FLOW.indexOf(o.status()));
        return "order";
    }

    @PostMapping("/orders/{id}/advance")
    public String advance(@PathVariable long id, RedirectAttributes r) {
        r.addFlashAttribute("message", "Order #" + id + " is now " + service.advance(id) + ".");
        return "redirect:/orders/" + id;
    }

    @PostMapping("/orders/{id}/cancel")
    public String cancel(@PathVariable long id, RedirectAttributes r) {
        service.cancel(id);
        r.addFlashAttribute("message", "Order #" + id + " cancelled and stock restored.");
        return "redirect:/orders/" + id;
    }

    @PostMapping("/orders/{id}/return")
    public String returnOrder(@PathVariable long id, @RequestParam(required = false) String reason, RedirectAttributes r) {
        r.addFlashAttribute("message", "Order #" + id + " returned. Stock restored; refund of INR " + service.returnOrder(id, reason) + " simulated.");
        return "redirect:/orders/" + id;
    }

    @GetMapping("/orders/{id}/invoice")
    public String invoice(@PathVariable long id, Model m) {
        m.addAttribute("o", service.order(id));
        m.addAttribute("lines", service.lines(id));
        return "invoice";
    }

    // ---------- Return & Refund Management ----------
    @GetMapping("/returns")
    public String returns(@RequestParam(required = false) String status, Model m) {
        m.addAttribute("requests", service.returnRequests(status));
        m.addAttribute("statusFilter", status == null ? "" : status);
        m.addAttribute("summary", service.returnSummary());
        m.addAttribute("eligibleOrders", service.deliveredOrdersEligibleForReturn());
        m.addAttribute("refunds", inventory.refunds());
        return "returns";
    }

    @PostMapping("/orders/{id}/request-return")
    public String requestReturn(@PathVariable long id, @RequestParam String reason, HttpServletRequest req, RedirectAttributes r) {
        long reqId = service.requestReturn(id, reason);
        r.addFlashAttribute("message", "Return request #" + reqId + " submitted for Order #" + id + ". Stock will update after admin verification.");
        return back(req, "/orders/" + id);
    }

    @PostMapping("/returns/{requestId}/approve")
    public String approveReturn(@PathVariable long requestId, @RequestParam(required = false, defaultValue = "") String adminNote, HttpServletRequest req, RedirectAttributes r) {
        service.approveReturnRequest(requestId, adminNote);
        r.addFlashAttribute("message", "Return request #" + requestId + " approved. Verify received items to restore stock.");
        return back(req, "/returns");
    }

    @PostMapping("/returns/{requestId}/reject")
    public String rejectReturn(@PathVariable long requestId, @RequestParam(required = false, defaultValue = "") String adminNote, HttpServletRequest req, RedirectAttributes r) {
        service.rejectReturnRequest(requestId, adminNote);
        r.addFlashAttribute("message", "Return request #" + requestId + " rejected. Stock unchanged.");
        return back(req, "/returns");
    }

    @PostMapping("/returns/{requestId}/verify")
    public String verifyReturn(
            @PathVariable long requestId,
            @RequestParam(required = false, defaultValue = "false") boolean completeRefund,
            HttpServletRequest req, RedirectAttributes r) {
        service.verifyAndRestockReturn(requestId, completeRefund);
        r.addFlashAttribute("message", completeRefund
            ? "Return #" + requestId + " verified, stock restored, and refund completed."
            : "Return #" + requestId + " verified and stock restored. Refund is ready to complete.");
        return back(req, "/returns");
    }

    @PostMapping("/returns/{requestId}/refund")
    public String completeRefund(@PathVariable long requestId, HttpServletRequest req, RedirectAttributes r) {
        service.completeRefund(requestId);
        r.addFlashAttribute("message", "Refund completed for return request #" + requestId + ".");
        return back(req, "/returns");
    }

    // ---------- Report ----------
    @GetMapping("/reports")
    public String reports(Model m) {
        m.addAttribute("sales", service.categorySales());
        m.addAttribute("revenue", service.revenue());
        return "reports";
    }

    // ---------- Error handling ----------
    @ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException e, HttpServletRequest req, RedirectAttributes r) {
        r.addFlashAttribute("error", e.getMessage());
        return back(req, "/");
    }

    @ExceptionHandler({MethodArgumentTypeMismatchException.class, MissingServletRequestParameterException.class})
    public String badInput(Exception e, HttpServletRequest req, RedirectAttributes r) {
        r.addFlashAttribute("error", "Please check the form values and try again.");
        return back(req, "/");
    }

    private String back(HttpServletRequest req, String fallback) {
        String ref = req.getHeader("Referer");
        if (ref != null) {
            try {
                URI u = URI.create(ref);
                String path = u.getPath();
                if (req.getServerName().equals(u.getHost()) && path != null && path.startsWith("/") && !path.startsWith("//") && !path.startsWith("/login"))
                    return "redirect:" + path + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());
            } catch (IllegalArgumentException ignored) { /* fall through */ }
        }
        return "redirect:" + fallback;
    }
}
