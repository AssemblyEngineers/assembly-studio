package org.assemblyengine.studio.workspace.review;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.lsp.SolveStanding;
import org.assemblyengine.studio.proposal.Review;
import org.assemblyengine.studio.review.DesignChanges;
import org.assemblyengine.studio.serve.DesignCellsFile;
import org.assemblyengine.studio.serve.Span;
import org.jspecify.annotations.Nullable;

/// Projects pending solves into a comparison of placed cells. Undo uses the solve standing at
/// acceptance so an engine check of the restored design cannot rewrite the held comparison.
final class ReviewSolveStanding {
  private ReviewSolveStanding() {}

  record Saved(Set<String> elements, Set<String> pending) {}

  static Saved capture(LanguageServer lsp) {
    var names =
        lsp.elements().stream()
            .map(LanguageServer.Element::name)
            .collect(Collectors.toUnmodifiableSet());
    var pending =
        lsp.diagnostics().stream()
            .filter(d -> SolveStanding.of(d).needed())
            .map(LanguageServer.Diagnostic::namedPart)
            .filter(Objects::nonNull)
            .collect(Collectors.toUnmodifiableSet());
    return new Saved(names, pending);
  }

  static Review project(Review made, boolean reopened, @Nullable Saved saved, LanguageServer lsp) {
    var compared =
        made.design().filter(design -> design.outcome() == DesignChanges.Outcome.COMPARED);
    // A check of the restored files cannot complete a held cell comparison.
    if (reopened && compared.isEmpty()) return made;
    if (lsp.checkingDesign() || reopened && !lsp.designCurrent())
      return made.withDesign(
          Optional.empty(), "The engine is still checking the design.", made.after());
    if (compared.isEmpty()) return made;
    var original = compared.get();
    var live = lsp.elements();
    if (reopened
        && saved == null
        && original.elements().stream()
            .anyMatch(element ->
                element.kind() == DesignChanges.Kind.REMOVED
                    && live.stream().anyMatch(current -> current.name().equals(element.name()))))
      return made.withDesign(
          Optional.empty(),
          "The saved change has no cells to compare. Review the file changes instead.",
          made.after());
    var pending =
        saved == null
            ? livePendingSolves(made, original, live, lsp.diagnostics())
            : savedPendingSolves(made, original, live, saved);
    int unchanged = unchangedWithoutPendingSolves(made, original, pending);
    var elements = reviewElementsWithPendingSolves(original, live, saved, pending);
    var design = new DesignChanges(original.outcome(), original.compared(), elements, unchanged);
    var note = made.designNote();
    if (!pending.isEmpty()) {
      if (!note.isEmpty()) note += " ";
      note += "Keep changes, then solve " + String.join(", ", pending) + " to compare the cells.";
    }
    return made.withDesign(Optional.of(design), note, made.after());
  }

  private static Set<String> livePendingSolves(
      Review made,
      DesignChanges original,
      List<LanguageServer.Element> live,
      List<LanguageServer.Diagnostic> diagnostics) {
    var pending = new TreeSet<String>();
    for (var diagnostic : diagnostics) {
      if (!SolveStanding.of(diagnostic).needed() || diagnostic.namedPart() == null) continue;
      if (made.files().stream().noneMatch(file -> file.path().equals(diagnostic.file()))
          && original.elements().stream()
              .noneMatch(element -> element.name().equals(diagnostic.namedPart()))) continue;
      if (live.stream().anyMatch(element -> element.name().equals(diagnostic.namedPart())))
        pending.add(diagnostic.namedPart());
    }
    return pending;
  }

  private static Set<String> savedPendingSolves(
      Review made, DesignChanges original, List<LanguageServer.Element> live, Saved saved) {
    var pending = new TreeSet<String>();
    for (var name : saved.pending())
      if (original.elements().stream().anyMatch(element -> element.name().equals(name))
          || live.stream()
              .anyMatch(element ->
                  element.name().equals(name)
                      && made.files().stream()
                          .anyMatch(file -> file.path().equals(element.path())))) pending.add(name);
    return pending;
  }

  private static int unchangedWithoutPendingSolves(
      Review made, DesignChanges original, Set<String> pending) {
    int unchanged = original.unchangedElements();
    for (var name : pending) {
      if (original.elements().stream().anyMatch(element -> element.name().equals(name))) continue;
      var box = original.compared().orElseThrow();
      if (made.before().stream()
              .flatMap(file -> file.runs().stream())
              .anyMatch(run -> inBox(run, name, box))
          && made.after().stream()
              .flatMap(file -> file.runs().stream())
              .anyMatch(run -> inBox(run, name, box))) unchanged--;
    }
    return unchanged;
  }

  private static List<DesignChanges.ElementChange> reviewElementsWithPendingSolves(
      DesignChanges original,
      List<LanguageServer.Element> live,
      @Nullable Saved saved,
      Set<String> pending) {
    var elements = new ArrayList<DesignChanges.ElementChange>();
    for (var element : original.elements()) {
      if (pending.contains(element.name())) continue;
      if (element.kind() == DesignChanges.Kind.REMOVED
          && (saved != null
              ? saved.elements().contains(element.name())
              : live.stream().anyMatch(current -> current.name().equals(element.name())))) {
        elements.add(
            new DesignChanges.ElementChange(
                element.name(),
                DesignChanges.Kind.CHANGED,
                element.cellsAdded(),
                element.cellsRemoved(),
                element.cellsChanged(),
                element.cells()));
      } else elements.add(element);
    }
    // A changed row with no cells means the current solve is pending, not a zero-cell diff.
    for (var name : pending)
      elements.add(
          new DesignChanges.ElementChange(name, DesignChanges.Kind.CHANGED, 0, 0, 0, List.of()));
    elements.sort(Comparator.comparing(DesignChanges.ElementChange::name));
    return elements;
  }

  private static boolean inBox(DesignCellsFile.Run run, String name, Span box) {
    return run.elements().contains(name)
        && run.x() <= box.max().x()
        && run.lastX() >= box.min().x()
        && run.y() >= box.min().y()
        && run.y() <= box.max().y()
        && run.z() >= box.min().z()
        && run.z() <= box.max().z();
  }
}
