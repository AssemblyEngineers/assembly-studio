package org.assemblyengine.studio.workspace.findings;

import org.assemblyengine.studio.findings.Findings;
import org.assemblyengine.studio.findings.Findings.Finding;

/// How the findings list and the finding detail color and mark a finding by its severity.
///
/// Keeps the list and detail presentation consistent without assigning a missing severity.
public final class SeverityStyle {
  private SeverityStyle() {}

  /// The color token of the finding's severity text and icon.
  public static String textToken(Finding finding) {
    return switch (finding.severity()) {
      case Findings.ERROR -> "danger-text";
      case Findings.WARNING -> "warning-text";
      case Findings.NEEDS_SOLVE -> "text-secondary";
      case Findings.INFO -> "accent-text";
      default -> "text-muted";
    };
  }

  /// The name of the icon that marks the finding's severity.
  public static String iconName(Finding finding) {
    return switch (finding.severity()) {
      case Findings.ERROR -> "error";
      case Findings.WARNING -> "warning";
      case Findings.NEEDS_SOLVE -> "solve";
      default -> "info";
    };
  }
}
