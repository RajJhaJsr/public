package com.example.nfr.core;

import java.util.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/knowledge")
public class KnowledgeApi {
  private final KnowledgeStore store;

  public KnowledgeApi(KnowledgeStore store) {
    this.store = store;
  }

  public record Document(String id, String version, String scope, String text) {}

  @PostMapping
  public Object ingest(@AuthenticationPrincipal Jwt jwt, @RequestBody Document document) {
    var who = SecurityConfiguration.identity(jwt);
    who.require("operate");
    if (!Set.of("investigate", "review").contains(document.scope()))
      throw new Types.Invalid("INVALID_DOCUMENT_SCOPE");
    store.ingest(
        who.tenant(), document.id(), document.version(), document.scope(), document.text());
    return Map.of("status", "INDEXED");
  }

  @GetMapping
  public Object search(
      @AuthenticationPrincipal Jwt jwt,
      @RequestParam String scope,
      @RequestParam String version,
      @RequestParam String query) {
    return store.search(SecurityConfiguration.identity(jwt), scope, version, query);
  }
}
