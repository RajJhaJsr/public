package com.example.nfr.core;

import static com.example.nfr.core.Types.*;

/** Domain extension: proposals and mutations remain outside the model's tool registry. */
public interface BusinessActions {
  Proposal propose(RunInput input, Answer answer);

  String execute(RunInput input, Proposal proposal, Approval approval);
}
