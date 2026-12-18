package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import io.temporal.workflow.*;

@WorkflowInterface
public interface ReviewWorkflow {
  @WorkflowMethod(name = "ContractReview")
  ReviewOutcome review(ReviewInput input);
}
