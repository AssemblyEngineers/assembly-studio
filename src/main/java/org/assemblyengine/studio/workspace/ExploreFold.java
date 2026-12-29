package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

/// The label of Explore's fold, which holds the tools that cannot run now.
///
/// The fold is named by what its tools are waiting for when they all wait for the same thing, so a
/// builder on the sample reads one cause instead of the same sentence under every tool. Reasons
/// that name a local site are worded differently by each command ("requires a local site", "Open a
/// local site first.") and count as one cause. Any other mix gets a general label, because naming
/// one cause would misstate why the others are blocked.
final class ExploreFold {
  static final String LOCAL_SITE = "Needs a local site";
  static final String MIXED = "Not available now";

  private ExploreFold() {}

  /// @param reasons the reason of each folded tool, none of them blank
  /// @return the fold's label, with the number of tools it holds
  static String label(List<String> reasons) {
    return cause(reasons) + " (" + reasons.size() + ")";
  }

  static String cause(List<String> reasons) {
    if (reasons.isEmpty()) return MIXED;
    String shared = null;
    for (var reason : reasons) {
      String cause = causeOf(reason);
      if (shared == null) shared = cause;
      else if (!shared.equals(cause)) return MIXED;
    }
    // There is at least one reason, so the loop set it.
    return Objects.requireNonNull(shared);
  }

  private static String causeOf(String reason) {
    if (reason.toLowerCase(Locale.ROOT).contains("local site")) return LOCAL_SITE;
    String text = reason.strip();
    // A reason is a sentence. As a label it drops its closing period.
    return text.endsWith(".") ? text.substring(0, text.length() - 1) : text;
  }
}
