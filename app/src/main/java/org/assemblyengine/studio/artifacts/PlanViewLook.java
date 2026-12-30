package org.assemblyengine.studio.artifacts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.assemblyengine.studio.json.Json;

/// The look a view is drawn from, which decides the bearing a screen-relative camera pan needs.
///
/// `top` and `iso` are looks and views at once. A view block of the design declares its own look,
/// which the engine writes to the plan's `views.json`.
public final class PlanViewLook {
  public static final String ISO = "iso";
  public static final String TOP = "top";

  private PlanViewLook() {}

  /// The look of `view` in the plan, `top` or `iso`. A view that cannot be read from the plan is
  /// taken as `iso`, the engine's default look, so a pan is at worst off by the difference.
  public static String of(Path site, String planId, String view) {
    if (view.equals(TOP) || view.equals(ISO)) return view;
    try {
      var file = site.resolve(".ae").resolve("plans").resolve(planId).resolve("views.json");
      return look(Files.readString(file), view);
    } catch (IOException | RuntimeException unreadable) {
      return ISO;
    }
  }

  public static String of(WorldFormat world, String planId, String view) {
    if (view.equals(TOP) || view.equals(ISO)) return view;
    try {
      var metadata = WorldPlan.metadata(world, planId);
      return look(metadata.companion("views.json"), view);
    } catch (IOException | RuntimeException unreadable) {
      return ISO;
    }
  }

  private static String look(String text, String view) {
    if (Json.parse(text) instanceof Map<?, ?> root && root.get("views") instanceof List<?> views)
      for (var item : views)
        if (item instanceof Map<?, ?> declared
            && view.equals(declared.get("name"))
            && TOP.equals(declared.get("look"))) return TOP;
    return ISO;
  }
}
