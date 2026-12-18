package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import com.example.nfr.core.Json;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.stereotype.Component;

@Component
public class DocumentPipeline {
  public List<Unit> text(String text) {
    if (text == null || text.isBlank() || text.length() > 250000)
      throw new Invalid("DOCUMENT_SIZE_OR_EMPTY");
    var sections = text.split("(?m)^## +");
    var units = new ArrayList<Unit>();
    int index = 0;
    for (String section : sections) {
      if (section.isBlank()) continue;
      for (int from = 0; from < section.length(); from += 6000) {
        String chunk = section.substring(from, Math.min(section.length(), from + 6000));
        units.add(
            new Unit(
                "section-" + (++index), Json.hash(chunk).substring(0, 16), route(chunk), chunk));
      }
    }
    validate(units);
    return units;
  }

  public List<Unit> pdf(byte[] content) {
    if (content.length > 1_000_000) throw new Invalid("PDF_SIZE_LIMIT");
    try (var document = Loader.loadPDF(content)) {
      if (document.isEncrypted() || document.getNumberOfPages() > 50)
        throw new Invalid("PDF_POLICY_LIMIT");
      var stripper = new PDFTextStripper();
      StringBuilder result = new StringBuilder();
      for (int page = 1; page <= document.getNumberOfPages(); page++) {
        stripper.setStartPage(page);
        stripper.setEndPage(page);
        String text = stripper.getText(document);
        if (text.isBlank()) throw new Invalid("OCR_REQUIRED_PAGE_" + page);
        result.append("\n## Page ").append(page).append('\n').append(text);
      }
      return text(result.toString());
    } catch (Invalid e) {
      throw e;
    } catch (Exception e) {
      throw new Invalid("UNREADABLE_PDF");
    }
  }

  public static void validate(List<Unit> units) {
    if (units == null || units.isEmpty() || units.size() > 50)
      throw new Invalid("REVIEW_UNIT_LIMIT");
    Set<String> ids = new HashSet<>();
    for (Unit u : units) {
      if (u == null
          || u.id() == null
          || !u.id().matches("[A-Za-z0-9_-]{1,64}")
          || !ids.add(u.id())
          || u.version() == null
          || !u.version().matches("[A-Za-z0-9_.-]{1,64}")
          || u.text() == null
          || u.text().isBlank()
          || u.text().length() > 10000
          || !Set.of("commercial", "privacy", "operations").contains(u.specialist()))
        throw new Invalid("INVALID_REVIEW_UNIT");
    }
  }

  private String route(String text) {
    String t = text.toLowerCase(Locale.ROOT);
    if (t.contains("personal data") || t.contains("privacy")) return "privacy";
    if (t.contains("uptime") || t.contains("service level")) return "operations";
    return "commercial";
  }
}
