# Online Shopping & Inventory System

A Java 17+ / Spring Boot 3.5.16 Maven project (project reference sheet no. 10: "Cart, checkout with stock control, order tracking, cancellation and returns"). All application logic is Java. The server renders Thymeleaf HTML and CSS; no JavaScript, Node or Python is needed.

## Run
1. Install JDK 17 or 21 and Apache Maven 3.6.3+.
2. Open the `online-shop-inventory` directory in IntelliJ IDEA, Eclipse or VS Code as a Maven project.
3. Run `mvn spring-boot:run` from that directory.
4. Open http://localhost:8080 and sign in with `admin` / `shop123`.

The first Maven build needs internet to download dependencies. The app binds to localhost only. Set `SHOP_USER` and `SHOP_PASSWORD` environment variables to change the demo login.

Tests: `mvn test` · Executable JAR: `mvn clean package` then `java -jar target/online-shop-inventory-1.0.0.jar`

## Workflow
Add to cart → Checkout → PACKED → SHIPPED → DELIVERED → Return
Statuses: `PLACED`, `PACKED`, `SHIPPED`, `DELIVERED`, `RETURNED`, `CANCELLED` (stock restored)

## Business rules (all in `ShopService`)
- Cart cannot be empty at checkout.
- Quantity cannot exceed available stock (counting what is already in the cart; checked again at checkout).
- Checkout is one transaction: order + order lines are saved, the price is copied into each line, stock is reduced, the cart is cleared. If anything fails, nothing is saved.
- Cancel only when `PLACED` or `PACKED`; stock is restored.
- Return only `DELIVERED` orders; stock is restored and the refund is only simulated (the amount is recorded in the order history).

## Pages
| Page | URL | What it does |
|---|---|---|
| Login | `/login` | Admin sign-in, "Wrong username or password" message |
| Dashboard | `/` | Record count per module, order status summary, low-stock alert, recent orders |
| Products list | `/products` | Search by name/category, add to cart, quick stock update |
| Product form | `/products/new`, `/products/{id}/edit` | Add / edit with server validation (errors shown on the form) |
| Cart | `/cart` | Edit quantity, remove, checkout form |
| Orders list | `/orders` | Search by number/customer, filter by status |
| Order details | `/orders/{id}` | Record, order lines, status steps, action buttons, history |
| Invoice | `/orders/{id}/invoice` | Printable invoice (Ctrl+P) |
| Report | `/reports` | Category-wise sales |

## Stand-out features included
- Low-stock product alert (dashboard + LOW/OUT badges on the product list; limit set by `app.low-stock`, default 5).
- Category-wise sales report (ignores cancelled and returned orders).
- Printable order invoice.

## Database tables (schema.sql)
`products (id PK, name, category, price, stock)` · `cart (product_id PK+FK, quantity)` · `orders (id PK, customer, address, created_at, status, total)` · `order_lines (id PK, order_id FK, product_id FK, name, quantity, unit_price)`.
One extra table, `order_history`, stores the status changes shown in the History section. `shop_lock` is a one-row table used to run stock-changing actions one at a time.
Data is kept in the embedded H2 file database in `data/` (no separate install). Starter data: 8 products in 4 categories (two are low on stock).

## Routes
```
GET  /login  /  /products  /products/new  /products/{id}/edit  /cart  /orders  /orders/{id}  /orders/{id}/invoice  /reports
POST /products                 name, category, price, stock
POST /products/{id}            name, category, price, stock
POST /products/{id}/stock      stock
POST /cart/add                 productId, quantity
POST /cart/{productId}/update  quantity
POST /cart/{productId}/remove
POST /checkout                 customer, address
POST /orders/{id}/advance | /cancel | /return
POST /logout
```
Every POST form carries a CSRF token automatically (Thymeleaf + Spring Security).

## Structure (follows the build order)
| Step | File |
|---|---|
| 1 | `schema.sql` - tables & keys |
| 2 | `Models.java` - model classes |
| 3 | `ShopService.java` - rules + JdbcTemplate |
| 4 | `ShopController.java` - GET / POST, `SecurityConfig.java` - login & CSRF |
| 5 | `templates/*.html`, `static/style.css` - Thymeleaf pages & login |
| 6 | `ShopTests.java` - JUnit tests; run the demo |

## Tests (ShopTests)
The three test cases from the sheet:
1. 2 × ₹799 + 1 × ₹1,299 → total ₹2,897 (`checkoutTotalIsCalculatedAndStockReduced`)
2. Cancel a SHIPPED order → rejected (`cancelShippedOrderIsRejected`)
3. Return a DELIVERED order → stock goes back up (`returnDeliveredOrderRestoresStock`)

Plus: cancel restores stock, empty-cart checkout, quantity vs stock, price saved in order line, product validation and search, low-stock and category report, status summary, two checkouts racing for the last unit, login with wrong password, CSRF and page checks.

## Team split (4 members)
- **M1 Lead - Controller:** routes, GET/POST actions, joins all parts → `ShopController.java`, `SecurityConfig.java`
- **M2 Service:** validation, status moves, calculations → `ShopService.java`
- **M3 Database:** schema.sql, keys, SQL queries → `schema.sql`, the queries in `ShopService.java`
- **M4 Views, Tests, Docs:** Thymeleaf pages, JUnit tests, planning document → `templates/`, `ShopTests.java`, `docs/PLANNING.md`

## Out of scope
Payment gateway, courier API, customer login. The shop has one admin who places orders on behalf of customers; there is a single shared cart. Pages update on load/refresh. For public hosting add TLS, managed secrets, backups and a production database.
