package org.assemblyengine.studio.workspace;

import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.workspace.command.CommandFlow;
import org.jspecify.annotations.Nullable;

/// The command an action would run, as the palette and menus show it before it runs.
///
/// A local site's commands are shown exactly by their forms, so here they get a sentence saying
/// where. The demo runs no `ae` command: it shows the action's recorded template with its
/// placeholders filled from what the demo has, and a placeholder it cannot fill stays as written.
///
/// @param exploringSample whether the window shows a recorded sample, which shows no commands
/// @param siteAction whether an id is a layer action, which runs no `ae` command
/// @param currentFile the file open in the editor, or null
record CommandLines(
    DemoSite site,
    boolean exploringSample,
    Predicate<String> siteAction,
    Supplier<@Nullable Path> currentFile) {
  /// The command line for `id`, a sentence on where to see it, or null when there is none.
  @Nullable String line(String id) {
    if (exploringSample) return null;
    // A layer action runs no ae command, so there is nothing to show before it runs.
    if (siteAction.test(id)) return null;
    if (id.equals("server.apply-dry-run"))
      return "Choose a plan and server to see the exact dry-run command.";
    if (id.equals("server.fetch-world"))
      return "Review the world snapshot and block list commands before fetching.";
    if (id.equals("server.check"))
      return "Choose an applied change and a world snapshot, then review the check command.";
    if (id.equals("edit.check-format"))
      return site.isDemo()
          ? null
          : "See the exact command before checking design and kit file formatting.";
    if (id.equals("edit.format"))
      return site.isDemo() ? null : "See the exact command before formatting design and kit files.";
    if (Set.of(CommandFlow.PLAN, CommandFlow.STAGING).contains(id))
      return "Choose the world snapshot, block list and stage limit, then see the exact plan command.";
    if (id.equals("plan.render")) return "Choose the views and see the exact render commands.";
    if (id.equals("plan.note"))
      return "Choose the plan and the renders you checked, then verify the exact command.";
    return site.isDemo() ? recorded(id) : null;
  }

  private @Nullable String recorded(String id) {
    var template = Actions.get(id).command();
    if (template == null) return null;
    var line = template;
    for (var placeholder : placeholderValues().entrySet())
      line = line.replace(placeholder.getKey(), placeholder.getValue());
    return line;
  }

  /// What each `{placeholder}` of a command template stands for in the demo. A placeholder with no
  /// explicit selection, such as `{plan}`, stays as written.
  private Map<String, String> placeholderValues() {
    var receipts = site.receipts();
    var file = currentFile.get();
    return Map.of(
        "{snapshot}", "4c1e09a2",
        "{assets}", "~/assets/1.20.1.zip",
        "{servers}", "~/.config/assembly/servers.json",
        "{server}", "sandbox-1",
        "{receipt}", receipts.isEmpty() ? "{receipt}" : receipts.getFirst(),
        "{who}", "builder",
        "{file}", file == null ? "{file}" : file.toString());
  }
}
