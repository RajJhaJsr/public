package com.example.nfr.review;

import static com.example.nfr.core.Types.*;

import io.temporal.activity.ActivityInterface;
import java.util.List;

@ActivityInterface
public interface ReviewActivities {
  void prepareReview(ReviewInput input);

  Answer draft(ReviewInput input, List<UnitResult> results, List<String> defects, int revision);

  Grade grade(ReviewInput input, List<UnitResult> results, Answer draft, int revision);

  void finishReview(ReviewInput input, ReviewOutcome outcome);
}
