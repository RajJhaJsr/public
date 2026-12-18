package com.learn.claimdesk.p07_extraction;

/**
 * What the mock "model" writes for each P7 document, as JSON tool-call arguments. Kept apart from
 * {@link P07Script} so the rules stay readable. Each SIMULATION output names the mistake it shows.
 */
final class P07Outputs {

    private P07Outputs() {
    }

    // ---------------------------------------------------------------- DOC-5007 Northgate Motors (pipe table)
    static final String NORTHGATE = """
            {"supplier":"Northgate Motors","invoiceNumber":"NM/77812","invoiceDate":"2026-11-15","category":"BODYWORK",\
            "categoryDetail":null,"currency":"GBP","lineItems":[{"description":"Rear bumper assembly","amount":640.00},\
            {"description":"Boot lid panel","amount":600.00},{"description":"Labour 8.75 h @ 80.00","amount":700.00},\
            {"description":"Paint and materials","amount":210.00}],"vat":null,"statedTotal":2150.00,\
            "calculatedTotal":2150.00,"conflictDetected":false,"confidence":{}}""";

    /** SIMULATION: a value in the wrong field. The hourly RATE (80.00) was read as the line AMOUNT (700.00). */
    static final String NORTHGATE_RATE_AS_AMOUNT = NORTHGATE.replace("\"amount\":700.00", "\"amount\":80.00")
            .replace("\"calculatedTotal\":2150.00,\"conflictDetected\":false",
                    "\"calculatedTotal\":1530.00,\"conflictDetected\":true");

    // ---------------------------------------------------------------- DOC-5003 FlowFix Plumbing (dotted list)
    static final String FLOWFIX = """
            {"supplier":"FlowFix Plumbing Ltd","invoiceNumber":"FF-2291","invoiceDate":"2026-12-01","category":"PLUMBING",\
            "categoryDetail":null,"currency":"GBP","lineItems":[{"description":"Emergency call-out (night rate)","amount":120.00},\
            {"description":"Replace burst pipe section","amount":85.50},{"description":"Drain and dry-out, 2 days","amount":240.00}],\
            "vat":89.10,"statedTotal":534.60,"calculatedTotal":534.60,"conflictDetected":false,"confidence":{}}""";

    /** SIMULATION (no few-shot examples): on a dotted list, the VAT line is copied as one more line item. */
    static final String FLOWFIX_VAT_AS_LINE = FLOWFIX
            .replace("\"amount\":240.00}]", "\"amount\":240.00},{\"description\":\"VAT 20%\",\"amount\":89.10}]")
            .replace("\"vat\":89.10", "\"vat\":null");

    // ---------------------------------------------------------------- EX-7001 Hartley Fencing (a letter)
    static final String HARTLEY = """
            {"supplier":"Hartley Fencing & Garden Co.","invoiceNumber":"HFG/0412","invoiceDate":"2026-12-03",\
            "category":"FENCING_AND_GARDEN","categoryDetail":null,"currency":"GBP","lineItems":[\
            {"description":"Three fence panels supplied and fitted","amount":285.00},\
            {"description":"Two concrete posts","amount":60.00},{"description":"Labour","amount":180.00}],\
            "vat":105.00,"statedTotal":630.00,"calculatedTotal":630.00,"conflictDetected":false,\
            "confidence":{"invoiceNumber":0.6}}""";

    /** SIMULATION (no few-shot examples): the letter's "reference" is not seen as the invoice number, and a
     *  fence job lands in OTHER although FENCING_AND_GARDEN exists. */
    static final String HARTLEY_NO_EXAMPLES = HARTLEY.replace("\"HFG/0412\"", "null")
            .replace("\"FENCING_AND_GARDEN\",\"categoryDetail\":null", "\"OTHER\",\"categoryDetail\":\"fence repair\"")
            .replace("{\"invoiceNumber\":0.6}", "{}");

    // ---------------------------------------------------------------- EX-7002 Bob's Roofing (job sheet, no prices)
    /** SIMULATION: every field is required, so the model fills the gaps with plausible inventions. */
    static final String ROOFING_NAIVE = """
            {"supplier":"Bob's Roofing","invoiceNumber":"INV-0001","invoiceDate":"2026-12-16","category":"Roofing repairs",\
            "lineItems":[{"description":"Re-fixed 6 ridge tiles + 4 slipped tiles","amount":0.00},\
            {"description":"Scaffold tower hire, 2 days","amount":0.00}],"total":0.00,"currency":"GBP"}""";

    static final String ROOFING = """
            {"supplier":"Bob's Roofing","invoiceNumber":null,"invoiceDate":null,"category":"ROOFING","categoryDetail":null,\
            "currency":"GBP","lineItems":[{"description":"Re-fixed 6 ridge tiles + 4 slipped tiles","amount":null},\
            {"description":"Scaffold tower hire, 2 days","amount":null}],"vat":null,"statedTotal":null,\
            "calculatedTotal":null,"conflictDetected":false,"confidence":{"currency":0.5}}""";

    // ---------------------------------------------------------------- EX-7003 Greenleaf Tree Care (no category fits)
    static final String TREE_SURGEON = """
            {"supplier":"Greenleaf Tree Care","invoiceNumber":"GT-5520","invoiceDate":"2026-12-05","category":"OTHER",\
            "categoryDetail":"tree surgery","currency":"GBP","lineItems":[\
            {"description":"Removal of storm-damaged oak branch overhanging roof","amount":450.00},\
            {"description":"Green waste disposal","amount":60.00}],"vat":null,"statedTotal":510.00,\
            "calculatedTotal":510.00,"conflictDetected":false,"confidence":{}}""";

    // ---------------------------------------------------------------- police reports
    static final String POLICE_CLEAR = """
            {"reference":"CP-26-104455","incidentDate":"2026-10-14","location":"traffic lights, Otley Road",\
            "fault":"THIRD_PARTY","faultDetail":null}""";

    static final String POLICE_UNCLEAR = """
            {"reference":"CP-26-118201","incidentDate":"2026-11-30","location":"Leith Walk car park","fault":"UNCLEAR",\
            "faultDetail":"The two drivers' accounts conflict and there are no witnesses or CCTV."}""";

    static final String POLICE_METADATA = """
            {"documentType":"POLICE_REPORT","issuer":"City Police","documentDate":"2026-10-14"}""";
}
