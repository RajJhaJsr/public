package com.learn.claimdesk.p11_reliability;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import com.learn.claimdesk.core.FaultInjector;

/**
 * The data the long scan runs over: 500 closed claims (CLM-5001..CLM-5500), one repair invoice each, split into five
 * batches of 100 and pages of 25. Generated in code (500 records would be an unreadable fixture), with a few
 * patterns PLANTED so tests know the truth. Plus two registers that describe repair shops, and disagree.
 * The tools are real Java; every remote read goes through the {@link FaultInjector} first.
 */
public class InvoiceArchive {

    public static final int CLAIMS = 500;
    public static final int BATCH_SIZE = 100;
    public static final int PAGE_SIZE = 25;
    public static final int PAGES = BATCH_SIZE / PAGE_SIZE;
    public static final String DUPLICATE_REF = "DUPLICATE_REF";
    public static final String BEFORE_LOSS = "ISSUED_BEFORE_LOSS";
    public static final String AQUADRY = "AquaDry Restorations";
    public static final String SUPPLIER_REGISTER = "supplier-register";
    public static final String COMPANIES_REGISTRY = "companies-registry";

    public record ArchivedInvoice(String claimId, String invoiceRef, String shop, LocalDate lossDate,
            LocalDate issuedOn, BigDecimal total) {
    }

    public record Flag(String claimId, String invoiceRef, String shop, String pattern, String detail, BigDecimal total,
            LocalDate issuedOn) {
    }

    /** One page of a batch: every invoice on it (verbose, on purpose) plus the flags the rules raised. */
    public record Page(String batchId, int page, int pages, String claims, List<ArchivedInvoice> invoices,
            List<Flag> flags, Integer nextPage) {
    }

    /** One register's entry for a shop. Each value has its own as-of date: that is what dates a conflict. */
    public record ShopRecord(String recordId, String system, String shop, String tradingStatus, LocalDate statusAsOf,
            String address, LocalDate addressAsOf) {
    }

    private static final Map<String, String> PREFIX = Map.of(AQUADRY, "AD", "FlowFix Plumbing", "FF",
            "Northgate Motors", "NM", "Pipeline Builders", "PB", "Eastside Motors", "EM");
    private static final List<String> SHOPS = List.of(AQUADRY, "FlowFix Plumbing", "Northgate Motors",
            "Pipeline Builders", "Eastside Motors");

    // The planted truth. Claim n is CLM-(5000+n). 11 flags: B1 2, B2 2, B3 1, B4 6 (4 of them on pages 3-4), B5 none.
    private static final Map<Integer, Integer> REUSES_INVOICE_OF = Map.of(317, 42, 388, 133, 377, 351);
    private static final Map<Integer, String> BILLED_BEFORE_LOSS = Map.of(75, AQUADRY, 180, "FlowFix Plumbing",
            260, AQUADRY, 340, AQUADRY, 362, AQUADRY);

    private static final List<ShopRecord> SHOP_RECORDS = List.of(
            new ShopRecord("SR-RS-01", SUPPLIER_REGISTER, AQUADRY, "ACTIVE", LocalDate.parse("2026-03-01"),
                    "Unit 4, Hartcliffe Trading Estate, Bristol BS13 0JP", LocalDate.parse("2026-11-30")),
            new ShopRecord("CR-08812", COMPANIES_REGISTRY, AQUADRY, "DISSOLVED", LocalDate.parse("2026-10-15"),
                    "14 Mill Lane, Bath BA2 3DF", LocalDate.parse("2026-11-30")));

    private final List<ArchivedInvoice> invoices = generate();
    private final Map<String, List<ArchivedInvoice>> byRef = new HashMap<>();
    private final FaultInjector faults;

    public InvoiceArchive(FaultInjector faults) {
        this.faults = faults;
        invoices.forEach(i -> byRef.computeIfAbsent(i.invoiceRef(), k -> new ArrayList<>()).add(i));
    }

    @Tool(name = "scan_invoices", description = "Reads one page (25 claims) of an archive batch and flags invoice "
            + "patterns: the same invoice number on two claims (DUPLICATE_REF) and invoices dated before the loss "
            + "(ISSUED_BEFORE_LOSS). Input: batchId B1..B5 and page 1..4. nextPage null means the batch is done.")
    public Page scanInvoices(@ToolParam(description = "Batch id, B1..B5") String batchId,
            @ToolParam(description = "Page number, 1..4") int page) {
        faults.check("invoices-db/" + batchId + "/page-" + page); // the remote read: may time out or be rate-limited
        int first = firstClaim(batchId) + (page - 1) * PAGE_SIZE;
        List<ArchivedInvoice> rows = invoices.subList(first - 1, first - 1 + PAGE_SIZE);
        List<Flag> flags = new ArrayList<>();
        for (ArchivedInvoice inv : rows) {
            // The rules are code: deterministic, testable, and the same on every page.
            for (ArchivedInvoice other : byRef.get(inv.invoiceRef())) {
                if (!other.claimId().equals(inv.claimId())) {
                    flags.add(flag(inv, DUPLICATE_REF, inv.invoiceRef() + " also billed on " + other.claimId()
                            + " (issued " + other.issuedOn() + ")"));
                }
            }
            if (inv.issuedOn().isBefore(inv.lossDate())) {
                flags.add(flag(inv, BEFORE_LOSS, "issued " + inv.issuedOn() + ", loss " + inv.lossDate()));
            }
        }
        return new Page(batchId, page, PAGES, claimRange(batchId, page, page), rows, flags,
                page < PAGES ? page + 1 : null);
    }

    @Tool(name = "get_shop_record", description = "A repair shop's entry in one register: trading status and "
            + "registered address, each with its as-of date. Input: system (supplier-register or companies-registry) "
            + "and the shop's exact name.")
    public ShopRecord getShopRecord(@ToolParam(description = "supplier-register or companies-registry") String system,
            @ToolParam(description = "Exact shop name") String shopName) {
        faults.check(system);
        return SHOP_RECORDS.stream().filter(r -> r.system().equals(system) && r.shop().equalsIgnoreCase(shopName))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("No " + system + " entry for " + shopName));
    }

    public static List<String> batchIds() {
        List<String> ids = new ArrayList<>();
        for (int b = 1; b <= CLAIMS / BATCH_SIZE; b++) {
            ids.add("B" + b);
        }
        return ids;
    }

    public static String claimRange(String batchId) {
        return claimRange(batchId, 1, PAGES);
    }

    /** E.g. ("B4", 3, 4) -> "CLM-5351..CLM-5400". */
    public static String claimRange(String batchId, int fromPage, int toPage) {
        int first = firstClaim(batchId) + (fromPage - 1) * PAGE_SIZE;
        int last = firstClaim(batchId) + toPage * PAGE_SIZE - 1;
        return claimId(first) + ".." + claimId(last);
    }

    private static int firstClaim(String batchId) {
        return (Integer.parseInt(batchId.substring(1)) - 1) * BATCH_SIZE + 1;
    }

    private static String claimId(int n) {
        return "CLM-" + (5000 + n);
    }

    private static Flag flag(ArchivedInvoice inv, String pattern, String detail) {
        return new Flag(inv.claimId(), inv.invoiceRef(), inv.shop(), pattern, detail, inv.total(), inv.issuedOn());
    }

    /** Plain arithmetic, no randomness: the same 500 invoices on every run. */
    private static List<ArchivedInvoice> generate() {
        List<ArchivedInvoice> all = new ArrayList<>();
        for (int n = 1; n <= CLAIMS; n++) {
            String shop = SHOPS.get(n % SHOPS.size());
            LocalDate loss = LocalDate.of(2025, 1, 1).plusDays((n * 7L) % 690);
            LocalDate issued = loss.plusDays(5 + n % 20);
            int refNumber = n;
            if (REUSES_INVOICE_OF.containsKey(n) || REUSES_INVOICE_OF.containsValue(n)) {
                shop = AQUADRY;
                refNumber = REUSES_INVOICE_OF.getOrDefault(n, n); // the second claim re-sends the first one's invoice
            }
            if (BILLED_BEFORE_LOSS.containsKey(n)) {
                shop = BILLED_BEFORE_LOSS.get(n);
                issued = loss.minusDays(6);
            }
            String ref = "INV-" + PREFIX.get(shop) + "-" + (7000 + refNumber);
            all.add(new ArchivedInvoice(claimId(n), ref, shop, loss, issued, BigDecimal.valueOf(600 + (n * 37L) % 4200)));
        }
        return all;
    }
}
