package org.assemblyengine.studio.lsp;

import java.util.Collection;
import org.assemblyengine.studio.api.Workspace.SolveState;
import org.assemblyengine.studio.lsp.LanguageServer.Diagnostic;

/// Keeps expected solve work separate from actual design errors. New engines send standing
/// explicitly; older engines encode an out-of-date solve as an AE3005 error.
public enum SolveStanding {
  NONE,
  ABSENT,
  STALE,
  DEPENDENCY;

  /// The structured finding supplies the solve state until detailed member facts are available.
  public static SolveStanding of(Diagnostic finding) {
    if ("AE3005".equals(finding.code()) && "invalid".equals(finding.cause())) return NONE;
    var direct = of(finding.code(), finding.cause());
    if (finding.standing() == null || finding.standing().isBlank()) return direct;
    if (!"pending".equals(finding.standing())) return NONE;
    return direct.needed() ? direct : DEPENDENCY;
  }

  public static SolveStanding of(String code, String cause) {
    if (!"AE3005".equals(code)) return NONE;
    if ("stale".equals(cause)) return STALE;
    if ("absent".equals(cause)) return ABSENT;
    return NONE;
  }

  public boolean needed() {
    return this != NONE;
  }

  public boolean direct() {
    return this == STALE || this == ABSENT;
  }

  public static boolean needsSolve(SolveState state) {
    return state == SolveState.ABSENT || state == SolveState.STALE;
  }

  /// A known solved member must corroborate whether the output is missing or out of date.
  public boolean matches(Collection<SolveState> states) {
    return direct()
        && (states.isEmpty()
            || states.contains(this == STALE ? SolveState.STALE : SolveState.ABSENT));
  }

  /// Whether a finding keeps the design from being planned, solved or drawn. An error in a kit's
  /// own file does not: a kit no member names refuses nothing (R-LSP-180), and each member that
  /// names a broken one gets its own finding in the design file (R-LSP-181).
  public static boolean designError(Diagnostic finding) {
    return sourceError(finding) && !inKit(finding);
  }

  /// Whether a finding is an error at a place in a file, which that file's editor marks.
  public static boolean sourceError(Diagnostic finding) {
    return finding.error() && !of(finding).needed();
  }

  public static boolean inKit(Diagnostic finding) {
    return finding.file() != null && finding.file().endsWith(".aekit");
  }
}
