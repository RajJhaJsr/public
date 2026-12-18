package com.example.review.core;

import java.util.*;

import static com.example.review.core.Domain.*;

/**
 * Model boundary. Each method is one fresh request unless a caller deliberately supplies prior context.
 */
public interface ReviewModel {
    String summarize(String context);

    Routing route(String request);

    Findings local(BusinessDocument source, Criteria criteria);

    Findings integration(List<BusinessDocument> sources, Criteria criteria);

    Verdict verify(Finding finding, List<BusinessDocument> evidence, Criteria criteria);
}
