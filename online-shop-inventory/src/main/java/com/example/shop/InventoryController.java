package com.example.shop;

import jakarta.servlet.http.HttpServletRequest;
import java.math.BigDecimal;
import java.net.URI;
import java.util.*;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class InventoryController {
    private final InventoryService inventory;
    private final ShopService shop;

    public InventoryController(InventoryService inventory, ShopService shop) {
        this.inventory = inventory;
        this.shop = shop;
    }

    @ModelAttribute
    public void navContext(Model m, Authentication auth) {
        m.addAttribute("cartCount", shop.cartItemCount());
        m.addAttribute("pendingReturnsCount", shop.pendingReturnsCount());
        boolean isCustomer = auth != null && auth.getAuthorities().stream()
            .anyMatch(g -> "ROLE_CUSTOMER".equals(g.getAuthority()));
        m.addAttribute("isCustomer", isCustomer);
        m.addAttribute("currentUser", auth != null ? auth.getName() : "");
    }

    @GetMapping("/inventory")
    public String inventory(
            @RequestParam(required = false) String kind,
            @RequestParam(required = false) Long productId,
            @RequestParam(required = false, defaultValue = "false") boolean showAllBatches,
            Model m) {
        m.addAttribute("inOut", inventory.inOut());
        m.addAttribute("batches", inventory.batches(showAllBatches));
        m.addAttribute("showAllBatches", showAllBatches);
        m.addAttribute("movements", inventory.movements(kind, productId));
        m.addAttribute("kindFilter", kind == null ? "" : kind);
        m.addAttribute("productFilter", productId);
        m.addAttribute("products", shop.products(null));
        m.addAttribute("movementKinds", List.of("OPENING", "ADDED", "SOLD", "CANCELLED", "RETURNED", "ADJUSTED"));
        return "inventory";
    }

    @GetMapping("/dead-stock")
    public String deadStockDashboard(
            @RequestParam(defaultValue = "30") int days,
            @RequestParam(required = false) String category,
            Model m) {
        var dead = inventory.deadStock(days, category);
        int totalUnits = dead.stream().mapToInt(r -> ((Number) r.get("STOCK")).intValue()).sum();
        BigDecimal tiedValue = dead.stream()
            .map(r -> (BigDecimal) r.get("TIED_VALUE"))
            .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal recoveryValue = dead.stream()
            .map(r -> (BigDecimal) r.get("RECOVERY_VALUE"))
            .reduce(BigDecimal.ZERO, BigDecimal::add);

        m.addAttribute("days", days);
        m.addAttribute("selectedCategory", category == null ? "" : category);
        m.addAttribute("categories", shop.categories());
        m.addAttribute("dead", dead);
        m.addAttribute("deadCount", dead.size());
        m.addAttribute("totalUnits", totalUnits);
        m.addAttribute("tiedValue", tiedValue);
        m.addAttribute("recoveryValue", recoveryValue);
        return "dead-stock";
    }

    @PostMapping("/dead-stock/{id}/discount")
    public String applyDiscount(
            @PathVariable long id,
            @RequestParam int discountPct,
            HttpServletRequest req, RedirectAttributes r) {
        inventory.applyPromotionalDiscount(id, discountPct);
        r.addFlashAttribute("message", "Applied " + discountPct + "% promotional discount.");
        return back(req, "/dead-stock");
    }

    @PostMapping("/dead-stock/{id}/clear-discount")
    public String clearDiscount(@PathVariable long id, HttpServletRequest req, RedirectAttributes r) {
        inventory.clearPromotionalDiscount(id);
        r.addFlashAttribute("message", "Promotional discount removed; original price restored.");
        return back(req, "/dead-stock");
    }

    @GetMapping({"/insights", "/compare"})
    public String insights(
            @RequestParam(required = false) List<Long> id,
            @RequestParam(required = false) String customer,
            Model m) {
        List<Long> selectedIds = id == null ? List.of() : id.stream().filter(Objects::nonNull).distinct().limit(4).toList();
        var compared = inventory.compare(selectedIds);

        Long bestPriceId = compared.stream()
            .min(Comparator.comparing(r -> (BigDecimal) r.get("PRICE")))
            .map(r -> ((Number) r.get("ID")).longValue())
            .orElse(null);
        Long highestStockId = compared.stream()
            .max(Comparator.comparingInt(r -> ((Number) r.get("STOCK")).intValue()))
            .map(r -> ((Number) r.get("ID")).longValue())
            .orElse(null);

        m.addAttribute("products", shop.products(null));
        m.addAttribute("selectedIds", selectedIds);
        m.addAttribute("compared", compared);
        m.addAttribute("specKeys", inventory.comparisonSpecKeys(compared));
        m.addAttribute("bestPriceId", bestPriceId);
        m.addAttribute("highestStockId", highestStockId);

        String cust = customer == null ? "" : customer.trim();
        m.addAttribute("customer", cust);
        m.addAttribute("knownCustomers", inventory.knownCustomers());
        m.addAttribute("affinity", inventory.customerCategoryAffinity(cust));
        m.addAttribute("picks", inventory.recommend(cust));
        m.addAttribute("trending", inventory.trendingFallback(cust, 4));
        return "insights";
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException e, HttpServletRequest req, RedirectAttributes r) {
        r.addFlashAttribute("error", e.getMessage());
        return back(req, "/inventory");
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
