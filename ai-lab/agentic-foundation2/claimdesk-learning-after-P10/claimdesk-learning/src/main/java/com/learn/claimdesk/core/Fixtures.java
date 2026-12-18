package com.learn.claimdesk.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;

import org.springframework.core.io.ClassPathResource;

import com.learn.claimdesk.core.Domain.Claim;
import com.learn.claimdesk.core.Domain.ClaimDocument;
import com.learn.claimdesk.core.Domain.DocumentText;
import com.learn.claimdesk.core.Domain.Policy;
import com.learn.claimdesk.core.Domain.Policyholder;

import tools.jackson.databind.json.JsonMapper;

/**
 * Loads the JSON test data in {@code src/main/resources/fixtures/}. Each file is a JSON array of
 * records. Tools are real Java code over this data: only the models are fake.
 */
public final class Fixtures {

    // Jackson 3 (package tools.jackson), the version Spring AI 2.1 uses. It reads records and
    // java.time types such as LocalDate ("2026-12-10") without extra modules.
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private Fixtures() {
    }

    public static List<Policyholder> policyholders() {
        return load("policyholders.json", Policyholder[].class);
    }

    public static List<Claim> claims() {
        return load("claims.json", Claim[].class);
    }

    public static List<ClaimDocument> claimDocuments() {
        return load("claim-documents.json", ClaimDocument[].class);
    }

    /** The text of each document (P3). Kept apart from the metadata so listings stay short. */
    public static List<DocumentText> documentTexts() {
        return load("claim-document-texts.json", DocumentText[].class);
    }

    /** Policies: cover dates, limit, deductible (P4). */
    public static List<Policy> policies() {
        return load("policies.json", Policy[].class);
    }

    /** Closed claim decisions for QA review (P8). */
    public static List<Domain.ClosedDecision> closedDecisions() {
        return load("closed-decisions.json", Domain.ClosedDecision[].class);
    }

    /** Weather events: storms and cold snaps (P8). */
    public static List<Domain.WeatherEvent> weatherEvents() {
        return load("weather-events.json", Domain.WeatherEvent[].class);
    }

    /** P10 investigation sources: policy changes, payouts, repair shops, their invoices, prior claims. */
    public static List<Domain.PolicyChange> policyChanges() {
        return load("policy-changes.json", Domain.PolicyChange[].class);
    }

    public static List<Domain.Payout> payouts() {
        return load("payouts.json", Domain.Payout[].class);
    }

    public static List<Domain.RepairShop> repairShops() {
        return load("repair-shops.json", Domain.RepairShop[].class);
    }

    public static List<Domain.ShopInvoice> shopInvoices() {
        return load("shop-invoices.json", Domain.ShopInvoice[].class);
    }

    public static List<Domain.PriorClaim> priorClaims() {
        return load("prior-claims.json", Domain.PriorClaim[].class);
    }

    /** Reads {@code fixtures/<fileName>} as an array of records, returned as an unmodifiable list. */
    public static <T> List<T> load(String fileName, Class<T[]> arrayType) {
        ClassPathResource resource = new ClassPathResource("fixtures/" + fileName);
        try (InputStream in = resource.getInputStream()) {
            return List.of(JSON.readValue(in, arrayType));
        }
        catch (IOException e) {
            throw new UncheckedIOException("Cannot read fixture " + resource.getPath(), e);
        }
    }
}
