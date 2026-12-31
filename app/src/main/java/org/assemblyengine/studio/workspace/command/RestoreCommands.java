package org.assemblyengine.studio.workspace.command;

import java.util.Set;

/// Site commands that can write or solve while a restore is waiting. Navigation, inspection,
/// copying text and the restore's own confirmation must stay available.
public final class RestoreCommands {
  private static final Set<String> READING =
      Set.of(
          "edit.copy",
          "edit.find",
          "edit.select-all",
          "edit.check-format",
          "inspector.openFile",
          "inspector.open-blocking-finding",
          "inspector.retry-settings",
          "inspector.cancelPick",
          "inspector.cancelSettingDraft",
          "kit.switch-view",
          "annotations.frame",
          "annotations.copy",
          "annotations.refresh",
          "annotations.toggle-through-terrain");

  private RestoreCommands() {}

  public static boolean blocked(String id) {
    if (READING.contains(id) || id.startsWith("kit.orbit-")) return false;
    if (id.startsWith("edit.")
        || id.startsWith("inspector.")
        || id.startsWith("kit.")
        || id.startsWith("annotations.")) return true;
    return switch (id) {
      case "file.save",
          "file.save-all",
          "file.keep-my-version",
          "file.new-design",
          "file.add-example-design",
          "finding.move-block",
          "finding.fix",
          "finding.apply-reviewed-fix",
          "scene.retry-edit",
          "solve.last-element",
          "solve.out-of-date",
          "solve.for-plan",
          "agent.start",
          "agent.configure",
          "agent.new-conversation",
          "agent.send",
          "agent.retry-review-send",
          "agent.allow",
          "agent.allow-always",
          "plan.repeat",
          "plan.staging",
          "server.fetch-world",
          "server.settle",
          "server.apply",
          "server.rollback" ->
          true;
      default -> false;
    };
  }
}
