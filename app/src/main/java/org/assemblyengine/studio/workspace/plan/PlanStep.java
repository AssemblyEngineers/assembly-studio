package org.assemblyengine.studio.workspace.plan;

import org.jspecify.annotations.Nullable;

/// A step that comes before a new plan, as the Plan pane's header offers it.
///
/// @param action the registry action the button runs, with that command's own guards
/// @param label what the button says, which names what waits
/// @param sentence what to say above the button, or null for what is true of the design
public record PlanStep(String action, String label, @Nullable String sentence) {}
