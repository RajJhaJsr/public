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
}
