package org.assemblyengine.studio.cli;

import java.util.ArrayList;
import java.util.List;

/// `ae solve` for one element, as the builder reads it before the solve starts. Studio starts that
/// solve through `ae serve`, so this is the same solve in its command line form.
public final class ElementSolve {
  private ElementSolve() {}

  /// The command for one element.
  ///
  /// @param snapshot the selected snapshot's digest, or null for none
  /// @param registry the selected block list's digest, or null for none
  public static String shown(
      String element, String component, String solver, String snapshot, String registry) {
    var args =
        new ArrayList<>(
            List.of("ae", "solve", element, "--component", component, "--solver", solver));
    StaleSolve.addInputs(args, snapshot, registry);
    return String.join(" ", args);
  }
}
