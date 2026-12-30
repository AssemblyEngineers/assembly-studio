package org.assemblyengine.studio.workspace.command;

import org.jspecify.annotations.Nullable;

/// The next action a blocked command can offer once its inputs and engine are available.
enum CommandRemedy {
  INSPECT_RECORDS("server.recovery", "Inspect records"),
  REFRESH_SITE("file.refresh-site", "Refresh site files"),
  CREATE_PLAN("plan.again", "Create plan…"),
  RENDER("plan.render", "Render…"),
  APPLY("server.apply", "Apply plan…"),
  FETCH_WORLD("server.fetch-world", "Fetch world…"),
  ENGINE_SETTINGS("engine.settings", "Engine settings");

  private final String actionId;
  private final String label;

  CommandRemedy(String actionId, String label) {
    this.actionId = actionId;
    this.label = label;
  }

  String actionId() {
    return actionId;
  }

  String label() {
    return label;
  }

  /// A command still using the site takes precedence over any action to find missing inputs.
  static @Nullable CommandRemedy forBlockedCommand(
      String operation, @Nullable CommandDefaults choices, boolean siteInUse) {
    if (siteInUse) return INSPECT_RECORDS;
    if (choices == null) return REFRESH_SITE;
    boolean noPlan = choices.plans().ids().isEmpty();
    return switch (operation) {
      case "renderAll" -> noPlan ? CREATE_PLAN : null;
      case "receiptNote" -> noPlan ? CREATE_PLAN : RENDER;
      case "applyDryRun" -> noPlan ? CREATE_PLAN : REFRESH_SITE;
      case "checkEvidence" ->
          choices.receipts().all().ids().isEmpty() ? (noPlan ? CREATE_PLAN : APPLY) : FETCH_WORLD;
      case "planGeneration" ->
          choices.snapshots().ids().isEmpty() || choices.registries().ids().isEmpty()
              ? FETCH_WORLD
              : null;
      default -> REFRESH_SITE;
    };
  }
}
