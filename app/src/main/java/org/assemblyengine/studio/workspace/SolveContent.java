package org.assemblyengine.studio.workspace;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.studio.lsp.LanguageContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.workspace.inspector.FindingCopy;
import org.assemblyengine.studio.workspace.site.EngineReadiness;

/// What the solve preview says about one solve, read from the engine's findings as they stand.
///
/// @param title the heading, such as "Solve grade"
/// @param note what starting the solve does
/// @param rows the elements, in the order the engine's findings name them
/// @param empty what stands in for the elements when there are none
/// @param command the command line form of the solve, or blank when the element has no name yet
/// @param unavailable why the solve can't start now, or null
record SolveContent(
    String title, String note, List<Row> rows, String empty, String command, String unavailable) {
  /// One element and why it waits for a solve.
  ///
  /// @param element the element's name
  /// @param reason why it waits, or null when the engine gives no reason
  /// @param detail the engine's own message, or null
  /// @param waiting whether it waits only because another element does
  record Row(String element, String reason, String detail, boolean waiting) {}

  SolveContent {
    rows = List.copyOf(rows);
  }

  /// The solve of everything out of date. The engine gives no solve order before it runs, so the
  /// elements stand in the order of its findings and the note says the order is the engine's.
  /// Without a connected engine there are no findings to go by, and the solve waits.
  static SolveContent outOfDate(LanguageServer lsp, String command, String unavailable) {
    boolean connected = EngineReadiness.accepts(lsp.state());
    var rows = connected ? pending(lsp) : List.<Row>of();
    var note =
        "The engine decides the solve order. Nothing in the site changes until you accept the"
            + " results in Review.";
    if (rows.stream().anyMatch(Row::waiting))
      note += " Waiting elements run only if the engine has a solver for them.";
    return new SolveContent(
        "Solve everything out of date",
        note,
        rows,
        connected
            ? "The engine names no element that needs a solve."
            : "Studio can’t list the elements until the engine is connected.",
        command,
        connected ? unavailable : "The engine isn’t connected.");
  }

  /// The solve of one element.
  ///
  /// @param element the element's name, or null when the engine has not named it
  /// @param unavailable why the solve can't start now, or null
  static SolveContent element(
      LanguageServer lsp, String element, String command, String unavailable) {
    var rows = new ArrayList<Row>();
    if (element != null)
      rows.add(
          pending(lsp).stream()
              .filter(row -> row.element().equals(element))
              .findFirst()
              .orElse(new Row(element, null, null, false)));
    return new SolveContent(
        element == null ? "Solve" : "Solve " + element,
        "Studio saves changed design files first. Nothing else changes until you accept the"
            + " result.",
        rows,
        "The engine hasn’t named the element yet.",
        command,
        unavailable);
  }

  /// The elements whose findings say they wait for a solve, each once. A finding of the element's
  /// own outranks one that says it waits for another.
  private static List<Row> pending(LanguageServer lsp) {
    var rows = new LinkedHashMap<String, Row>();
    for (var finding : lsp.diagnostics()) {
      var standing = SolveStanding.of(finding);
      var name = finding.namedPart();
      if (!standing.needed() || name == null) continue;
      var row =
          new Row(
              name,
              FindingCopy.solveTitle(standing),
              finding.message(),
              standing == SolveStanding.DEPENDENCY);
      rows.merge(name, row, (first, next) -> first.waiting() && !next.waiting() ? next : first);
    }
    return List.copyOf(rows.values());
  }

  /// The selected world snapshot's digest, or null.
  static String snapshot(LanguageContext context) {
    return context == null || context.snapshot() == null ? null : context.snapshot().selector();
  }

  /// The selected block list's digest, or null.
  static String registry(LanguageContext context) {
    return context == null || context.registry() == null ? null : context.registry().selector();
  }
}
