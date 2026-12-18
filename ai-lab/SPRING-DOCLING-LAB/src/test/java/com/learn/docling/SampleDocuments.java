package com.learn.docling;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/**
 * (Re)generates the two sample documents in samples/. Not a test: run it once if you change the content.
 *
 * <pre>
 *   mvn test-compile exec:java -Dexec.mainClass=com.learn.docling.SampleDocuments -Dexec.classpathScope=test
 * </pre>
 *
 * The PDF is drawn with PDFBox (text placed at x/y positions plus table lines, like a real form: there is
 * no "heading" or "table" in a PDF, Docling's layout and table models have to work that out). The DOCX is
 * written by hand as a zip of XML parts, with real Heading/Title styles and a real table.
 */
public class SampleDocuments {

    public static void main(String[] args) throws IOException {
        Path dir = Path.of(args.length > 0 ? args[0] : "samples");
        Files.createDirectories(dir);
        writeClaimFormPdf(dir.resolve("claim-form-CLM-1001.pdf"));
        writePolicyWordingDocx(dir.resolve("policy-wording-home-2025-v2.docx"));
        System.out.println("Wrote samples to " + dir.toAbsolutePath());
    }

    // ---------------------------------------------------------------- PDF: a filled-in claim form

    static void writeClaimFormPdf(Path file) throws IOException {
        PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
        try (PDDocument pdf = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            pdf.addPage(page);
            try (PDPageContentStream out = new PDPageContentStream(pdf, page)) {
                float y = 790;
                y = text(out, bold, 20, 50, y, "Kestrel Mutual") - 6;
                y = text(out, bold, 15, 50, y, "Home Insurance Claim Form") - 14;

                y = text(out, bold, 13, 50, y, "1. Policyholder details") - 4;
                for (String line : List.of("Name: Priya Shah", "Policyholder ID: PH-001",
                        "Policy number: POL-H-2001", "Postcode: LS6 2AB")) {
                    y = text(out, regular, 11, 50, y, line);
                }
                y -= 12;
                y = text(out, bold, 13, 50, y, "2. Claim details") - 4;
                for (String line : List.of("Claim number: CLM-1001", "Date of loss: 28 November 2026",
                        "Date reported: 29 November 2026",
                        "Cause of loss: Burst pipe under the kitchen sink flooded the kitchen floor.")) {
                    y = text(out, regular, 11, 50, y, line);
                }
                y -= 12;
                y = text(out, bold, 13, 50, y, "3. Items claimed") - 6;
                y = table(out, regular, bold, y, List.of(
                        List.of("Item", "Supplier", "Amount (GBP)"),
                        List.of("Kitchen flooring replacement", "Leeds Floors Ltd", "2,450.00"),
                        List.of("Kitchen base units", "HomeFit Kitchens", "1,180.00"),
                        List.of("Emergency plumber call-out", "AquaFix Plumbing", "320.00"),
                        List.of("Dehumidifier hire (7 days)", "DryRight Hire", "250.00"),
                        List.of("Total", "", "4,200.00"))) - 16;

                y = text(out, bold, 13, 50, y, "4. Declaration") - 4;
                y = text(out, regular, 11, 50, y, "I declare that the information in this form is true and complete.");
                text(out, regular, 11, 50, y, "Signed: Priya Shah        Date: 29 November 2026");
            }
            pdf.save(file.toFile());
        }
    }

    /** Writes one line and returns the y of the next line. */
    private static float text(PDPageContentStream out, PDType1Font font, float size, float x, float y, String s)
            throws IOException {
        out.beginText();
        out.setFont(font, size);
        out.newLineAtOffset(x, y);
        out.showText(s);
        out.endText();
        return y - size * 1.5f;
    }

    /** A ruled table: header row in bold, amounts right-aligned. Returns the y below it. */
    private static float table(PDPageContentStream out, PDType1Font regular, PDType1Font bold, float top,
                               List<List<String>> rows) throws IOException {
        float[] columnX = {50, 250, 420, 545};
        float rowHeight = 20;
        for (int r = 0; r < rows.size(); r++) {
            float rowTop = top - r * rowHeight;
            for (int c = 0; c < 3; c++) {
                String cell = rows.get(r).get(c);
                PDType1Font font = r == 0 || r == rows.size() - 1 ? bold : regular;
                float x = c == 2 ? columnX[3] - 6 - font.getStringWidth(cell) / 1000 * 10 : columnX[c] + 6;
                text(out, font, 10, x, rowTop - 14, cell);
            }
        }
        float bottom = top - rows.size() * rowHeight;
        for (int r = 0; r <= rows.size(); r++) { // horizontal rules
            out.moveTo(columnX[0], top - r * rowHeight);
            out.lineTo(columnX[3], top - r * rowHeight);
        }
        for (float x : columnX) { // vertical rules
            out.moveTo(x, top);
            out.lineTo(x, bottom);
        }
        out.stroke();
        return bottom;
    }

    // ---------------------------------------------------------------- DOCX: policy wording

    static void writePolicyWordingDocx(Path file) throws IOException {
        StringBuilder body = new StringBuilder();
        body.append(paragraph("Title", "Kestrel Mutual Home Insurance - Policy Wording HOME-2025-v2"));
        body.append(paragraph("Heading1", "Section 3: Escape of water"));
        body.append(paragraph(null, "We cover loss or damage to your buildings and contents caused by water suddenly "
                + "escaping from a fixed water or heating installation, for example a burst pipe."));
        body.append(paragraph(null, "We do not cover the cost of repairing the installation itself, or damage "
                + "caused by water that leaked gradually over time."));
        body.append(paragraph("Heading1", "Section 5: Storm"));
        body.append(paragraph(null, "We cover damage caused by storm, meaning wind speeds of at least 48 knots or "
                + "heavy rainfall of at least 25 mm in an hour."));
        body.append(paragraph(null, "We do not cover damage to fences, gates or hedges caused by storm."));
        body.append(paragraph("Heading1", "Excess"));
        body.append(paragraph(null, "The excess is the first part of each claim that you pay. The amounts are:"));
        body.append(table(List.of(
                List.of("Cause of loss", "Excess (GBP)"),
                List.of("Standard (all other claims)", "250"),
                List.of("Escape of water", "500"),
                List.of("Subsidence", "1,000"))));
        body.append(paragraph("Heading1", "How to make a claim"));
        body.append(paragraph(null, "You must report a claim to us within 30 days of the loss."));
        body.append(paragraph(null, "Call 0808 157 0123 or use the ClaimDesk portal. Keep damaged items until "
                + "our assessor has seen them."));

        String document = """
                <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                <w:body>%s<w:sectPr/></w:body></w:document>""".formatted(body);

        try (OutputStream os = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(os)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                    <Default Extension="xml" ContentType="application/xml"/>
                    <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
                    </Types>""");
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
                    </Relationships>""");
            entry(zip, "word/_rels/document.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                    <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
                    </Relationships>""");
            entry(zip, "word/styles.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
                    <w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/></w:style>
                    <w:style w:type="paragraph" w:styleId="Title"><w:name w:val="Title"/><w:basedOn w:val="Normal"/>
                      <w:rPr><w:b/><w:sz w:val="40"/></w:rPr></w:style>
                    <w:style w:type="paragraph" w:styleId="Heading1"><w:name w:val="heading 1"/><w:basedOn w:val="Normal"/>
                      <w:pPr><w:outlineLvl w:val="0"/></w:pPr><w:rPr><w:b/><w:sz w:val="30"/></w:rPr></w:style>
                    <w:style w:type="table" w:styleId="TableGrid"><w:name w:val="Table Grid"/></w:style>
                    </w:styles>""");
            entry(zip, "word/document.xml", document);
        }
    }

    private static String paragraph(String style, String text) {
        String props = style == null ? "" : "<w:pPr><w:pStyle w:val=\"" + style + "\"/></w:pPr>";
        return "<w:p>" + props + "<w:r><w:t xml:space=\"preserve\">" + text + "</w:t></w:r></w:p>\n";
    }

    private static String table(List<List<String>> rows) {
        String border = "w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"000000\"";
        StringBuilder xml = new StringBuilder("<w:tbl><w:tblPr><w:tblStyle w:val=\"TableGrid\"/><w:tblBorders>")
                .append("<w:top ").append(border).append("/><w:left ").append(border).append("/><w:bottom ")
                .append(border).append("/><w:right ").append(border).append("/><w:insideH ").append(border)
                .append("/><w:insideV ").append(border).append("/></w:tblBorders></w:tblPr>")
                .append("<w:tblGrid><w:gridCol w:w=\"5000\"/><w:gridCol w:w=\"2500\"/></w:tblGrid>\n");
        for (List<String> row : rows) {
            xml.append("<w:tr>");
            for (String cell : row) {
                xml.append("<w:tc><w:p><w:r><w:t>").append(cell).append("</w:t></w:r></w:p></w:tc>");
            }
            xml.append("</w:tr>\n");
        }
        return xml.append("</w:tbl>\n").toString();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.strip().getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
