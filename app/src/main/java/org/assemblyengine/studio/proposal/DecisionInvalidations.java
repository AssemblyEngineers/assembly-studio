package org.assemblyengine.studio.proposal;

import java.util.LinkedHashMap;
import java.util.Map;
import org.assemblyengine.studio.proposal.ProposalState.Decision;

/// Decisions superseded by the file versions observed in one comparison.
public final class DecisionInvalidations {
  private final long checkpoint;
  private final Map<String, Decision> observed;

  DecisionInvalidations(long checkpoint, Map<String, Decision> observed) {
    this.checkpoint = checkpoint;
    this.observed = Map.copyOf(observed);
  }

  public boolean isEmpty() {
    return observed.isEmpty();
  }

  Map<String, Decision> remaining(long current, Map<String, Decision> decisions) {
    if (current != checkpoint || isEmpty()) return decisions;
    var remaining = new LinkedHashMap<>(decisions);
    // A later Keep can reinstate the same digest. Only remove the original decision.
    observed.forEach((path, previous) -> {
      if (remaining.get(path) == previous) remaining.remove(path);
    });
    return remaining;
  }
}
