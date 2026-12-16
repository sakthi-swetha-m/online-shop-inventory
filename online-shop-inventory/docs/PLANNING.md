# Planning Document - Online Shopping & Inventory System

## 1. Problem
Small online sellers oversell stock, and returns are not added back to inventory.

## 2. Objective
Sell from a cart with stock checks, track orders through delivery, and restock on cancel or return.

## 3. Users
Admin / store operator - manages products and stock, places and updates orders.

## 4. Modules and fields
| Module | Fields | Actions |
|---|---|---|
| Products | Name, Category, Price, Stock | Add, Edit, Update stock |
| Cart | Product (FK), Quantity | Add, Edit, Remove |
| Orders | Customer, Address, Created at, Status, Total | Advance, Cancel, Return |
| Order lines | Order (FK), Product (FK), Name, Quantity, Unit price | - (created at checkout) |

## 5. Workflow and status rules
PLACED → PACKED → SHIPPED → DELIVERED → RETURNED; CANCELLED is allowed only from PLACED or PACKED.
Stock goes down at checkout and comes back on CANCELLED or RETURNED.

## 6. Pages
Login, Dashboard, Product list + form, Cart + checkout, Order list, Order details, Invoice, Category sales report.

## 7. Scope
In: everything above plus low-stock alert, category-wise sales report, printable invoice.
Out: payment gateway, courier API, customer login.

## 8. Build order and owners
| # | Step | Owner |
|---|---|---|
| 1 | schema.sql - tables & keys | M3 |
| 2 | Model classes | M2 |
| 3 | Service - rules + JdbcTemplate | M2 + M3 |
| 4 | Controller - GET / POST | M1 |
| 5 | Thymeleaf pages & login | M4 |
| 6 | JUnit tests & demo run | M4 (all review) |

## 9. Test plan
| Case | Expected |
|---|---|
| 2 × ₹799 + 1 × ₹1,299 checked out | Total ₹2,897; stock reduced; cart empty |
| Cancel a SHIPPED order | Rejected; stock unchanged |
| Return a DELIVERED order | Status RETURNED; stock goes back up; refund simulated |
| Checkout with empty cart | Rejected |
| Add more than available stock | Rejected |
| Wrong admin password | "Wrong username or password" |

## 10. Demo script
1. Sign in (admin / shop123) and show the dashboard with the low-stock alert.
2. Products: search "mouse", add 2 mice and 1 keyboard to the cart.
3. Cart: change a quantity, try to exceed stock (error), then check out → total ₹2,897.
4. Order details: Mark as PACKED → SHIPPED, try Cancel (rejected), Mark as DELIVERED.
5. Return the order; show that stock increased again and the history shows the refund note.
6. Open the invoice and the category-wise sales report.
