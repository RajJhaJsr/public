package com.learn.claimdesk.core;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The ClaimDesk domain as plain records, loaded from the JSON files in {@code fixtures/} by
 * {@link Fixtures}. Motor and home insurance only. Record component names match the JSON keys.
 * New projects add records here only when they need new kinds of data.
 */
public final class Domain {

    private Domain() {
    }

    public record Policyholder(String policyholderId, String fullName, String email, String phone, String postcode) {
    }

    /**
     * One claim. {@code type} is MOTOR or HOME. {@code status} is one of OPEN, AWAITING_DOCUMENTS,
     * WITH_ASSESSOR, UNDER_INVESTIGATION, APPROVED, SETTLED, DECLINED; {@code statusSince} is the
     * day it entered that status. {@code paidAmount} is null until money has been paid.
     */
    public record Claim(String claimId, String policyholderId, String policyId, String type, String description,
            LocalDate lossDate, LocalDate reportedOn, String status, LocalDate statusSince, BigDecimal claimedAmount,
            BigDecimal paidAmount, String nextStep) {
    }

    /** A document we hold for a claim. Only the metadata for now; contents arrive in later projects. */
    public record ClaimDocument(String documentId, String claimId, String type, String title, LocalDate receivedOn) {
    }

    /** What a document says, as plain text (added in P3). Layouts vary, like real paperwork. */
    public record DocumentText(String documentId, String text) {
    }

    /**
     * An insurance policy (added in P4). {@code product} is MOTOR or HOME and must match the claim type.
     * A loss is covered only between {@code effectiveFrom} and {@code effectiveTo}; the policyholder
     * pays the {@code deductible} (excess) themselves, and we never pay more than {@code coverLimit}.
     */
    public record Policy(String policyId, String policyholderId, String product, String productVersion,
            LocalDate effectiveFrom, LocalDate effectiveTo, BigDecimal coverLimit, BigDecimal deductible) {
    }

    /**
     * A decision on a claim that is now closed (added in P8), kept for QA review. {@code peril} is ESCAPE_OF_WATER,
     * STORM, GLASS, COLLISION or THEFT; {@code outcome} is PAID or DECLINED. The deductible is NOT stored here: it
     * comes from the policy section that applies, so a reviewer must work it out (P8's chain does).
     */
    public record ClosedDecision(String decisionId, String claimId, String customerName, String type, String peril,
            String description, LocalDate lossDate, LocalDate decidedOn, String outcome, BigDecimal paidAmount,
            String repairShop, String invoiceRef, BigDecimal invoiceTotal, String handlerNote, String letterText) {
    }

    /** A recorded weather event (added in P8): storms and cold snaps explain spikes in claims. */
    public record WeatherEvent(String eventId, String kind, String region, LocalDate from, LocalDate to, String detail) {
    }
}
