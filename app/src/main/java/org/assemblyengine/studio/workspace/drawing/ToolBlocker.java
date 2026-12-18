package org.assemblyengine.studio.workspace.drawing;

import java.util.Optional;

/// A reason Studio itself gives for a tool that cannot start, with the step that removes it.
///
/// A surface that lists tools shows the reason and, when the person presses the blocked tool, moves
/// to the action named here. A reason from an extension or a transient wait has no entry, so
/// pressing it explains the reason in text.
public enum ToolBlocker {
  SELECT_ELEMENT(
      "Select an element first.", "go.element", "find an element", "Opening Find an element."),
  SELECT_COMPATIBLE(
      "Select a compatible element first.",
      "go.element",
      "find an element",
      "Opening Find an element."),
  NO_DESIGN_FILE(
      "Create a design file to draw in.",
      "file.new-design",
      "create a design file",
      "Opening New design file.");

  private final String text;
  private final String prerequisite;
  private final String step;
  private final String opening;

  ToolBlocker(String text, String prerequisite, String step, String opening) {
    this.text = text;
    this.prerequisite = prerequisite;
    this.step = step;
    this.opening = opening;
  }

  /// The step as a verb phrase, for "Press to ...".
  public String step() {
    return step;
  }

  /// What Studio says once it has moved to the prerequisite.
  public String opening() {
    return opening;
  }

  String text() {
    return text;
  }

  /// The id of the action that satisfies this blocker.
  public String prerequisite() {
    return prerequisite;
  }

  public static Optional<ToolBlocker> of(String reason) {
    for (var blocker : values()) if (blocker.text.equals(reason)) return Optional.of(blocker);
    return Optional.empty();
  }
}
