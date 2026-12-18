package com.learn.claimdesk.p04_guardrails;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The after-tool hook: cleans a tool result BEFORE the model sees it.
 * <p>
 * Outside systems speak their own dialects. The garage sends "12/10/2026" (day first, UK) and Unix
 * timestamps; the police system sends ISO instants in UTC and numeric outcome codes. A model
 * reading "12/10/2026" may take it as 10 December; reading "outcomeCode": 4 it can only guess.
 * Code knows each source's format, so code converts once, the same way every time:
 * <pre>
 *   1792510200              -> "2026-10-20"   (Unix seconds, in the insurer's time zone)
 *   "2026-10-14T17:42:00Z"  -> "2026-10-14"
 *   "12/10/2026"            -> "2026-10-12"   (all our sources are UK: day/month/year)
 *   "statusCode": 4         -> "status": "REPAIR_COMPLETE"
 * </pre>
 * Only fields whose NAME marks them as dates or codes are touched, so amounts and ids are safe.
 */
public class ResultNormalizer {

    private static final ZoneId INSURER_ZONE = ZoneId.of("Europe/London");
    private static final DateTimeFormatter UK_DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    /** Code tables per field name. An unknown code becomes UNKNOWN(n): never drop data silently. */
    private static final Map<String, Map<Integer, String>> CODE_TABLES = Map.of(
            "statusCode", Map.of(1, "BOOKED_IN", 2, "PARTS_ORDERED", 3, "IN_REPAIR", 4, "REPAIR_COMPLETE",
                    5, "COLLECTED"),
            "outcomeCode", Map.of(1, "REPORTED", 2, "CRIME_REFERENCE_ISSUED", 3, "UNDER_INVESTIGATION",
                    4, "CLOSED_NO_FURTHER_ACTION"));

    /** Returns the cleaned JSON, or the input unchanged when there was nothing to clean. */
    public String normalize(String json) {
        if (json == null || !json.startsWith("{")) {
            return json;
        }
        Map<String, Object> tree = ToolGuard.parse(json);
        boolean changed = clean(tree);
        return changed ? ToolGuard.json(tree) : json;
    }

    @SuppressWarnings("unchecked")
    private boolean clean(Map<String, Object> node) {
        boolean changed = false;
        Map<String, Object> copy = new LinkedHashMap<>(node);
        node.clear(); // rebuilt in the same order, so renamed fields stay where they were
        for (Map.Entry<String, Object> field : copy.entrySet()) {
            String name = field.getKey();
            Object value = field.getValue();
            if (value instanceof Map<?, ?> child) {
                changed |= clean((Map<String, Object>) child);
            }
            else if (value instanceof List<?> list) {
                changed |= cleanList(list);
            }
            else if (CODE_TABLES.containsKey(name) && value instanceof Number code) {
                String label = CODE_TABLES.get(name).getOrDefault(code.intValue(), "UNKNOWN(" + code + ")");
                node.put(name.substring(0, name.length() - "Code".length()), label); // statusCode -> status
                changed = true;
                continue;
            }
            else if (isDateField(name)) {
                Object date = toIsoDate(value);
                if (date != null && !date.equals(value)) {
                    node.put(name, date);
                    changed = true;
                    continue;
                }
            }
            node.put(name, value);
        }
        return changed;
    }

    @SuppressWarnings("unchecked")
    private boolean cleanList(List<?> list) {
        boolean changed = false;
        for (Object item : new ArrayList<>(list)) {
            if (item instanceof Map<?, ?> child) {
                changed |= clean((Map<String, Object>) child);
            }
        }
        return changed;
    }

    /** Field names like completedAt, partsOrderedOn, lossDate, bookedIn. */
    private static boolean isDateField(String name) {
        return name.endsWith("At") || name.endsWith("On") || name.endsWith("Date") || name.equals("bookedIn");
    }

    private static String toIsoDate(Object value) {
        if (value instanceof Number seconds && seconds.longValue() > 1_000_000_000L) {
            return Instant.ofEpochSecond(seconds.longValue()).atZone(INSURER_ZONE).toLocalDate().toString();
        }
        if (value instanceof String text) {
            if (text.matches("\\d{4}-\\d{2}-\\d{2}T.*")) {
                return OffsetDateTime.parse(text).atZoneSameInstant(INSURER_ZONE).toLocalDate().toString();
            }
            if (text.matches("\\d{2}/\\d{2}/\\d{4}")) {
                return LocalDate.parse(text, UK_DATE).toString();
            }
        }
        return null;
    }
}
