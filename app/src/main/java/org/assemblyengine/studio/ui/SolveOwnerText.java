package org.assemblyengine.studio.ui;

import java.util.List;

/// Owner references say where to find the solve controls. Solve standing is reported separately. An
/// empty list has no guidance.
public final class SolveOwnerText {
  private SolveOwnerText() {}

  /// The preview's Go to element action navigates directly or opens a picker for several owners.
  public static String preview(List<String> owners) {
    return instruction("Go to", "this element", owners);
  }

  /// The disabled Solve control names the selection and the elements the builder can select.
  public static String disabledSolve(String selection, List<String> owners) {
    return instruction("Select", selection, owners);
  }

  private static String instruction(String verb, String selection, List<String> owners) {
    if (owners.isEmpty()) return "";
    return "%s %s for %s’s solve controls.".formatted(verb, destinations(owners), selection);
  }

  private static String destinations(List<String> owners) {
    return switch (owners.size()) {
      case 1 -> owners.getFirst();
      case 2 -> owners.getFirst() + " or " + owners.getLast();
      default ->
          String.join(", ", owners.subList(0, owners.size() - 1)) + ", or " + owners.getLast();
    };
  }
}
