package org.assemblyengine.studio.workspace.drawing;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.serve.ToolClient;
import org.jspecify.annotations.Nullable;

/// One site action per discovered drawing tool, for as long as the catalog knows it and no module
/// declares it. Each registration is removed when its tool leaves the catalog or on [#close]. All
/// calls belong on the EDT.
final class DiscoveredToolActions {
  private final SiteActions actions;
  private final Supplier<List<ToolClient.ToolInfo>> known;
  private final Predicate<ToolClient.ToolInfo> declaredByModule;
  private final Function<ToolClient.ToolInfo, @Nullable String> reason;
  private final Consumer<ToolClient.ToolInfo> start;
  private List<ToolClient.ToolInfo> declared = List.of();
  private boolean closed;

  /// @param known the tools the catalog last listed
  /// @param declaredByModule whether a module registered the tool as its own action
  /// @param reason why a tool cannot start now, or null
  /// @param start starts a tool the person chose
  DiscoveredToolActions(
      SiteActions actions,
      Supplier<List<ToolClient.ToolInfo>> known,
      Predicate<ToolClient.ToolInfo> declaredByModule,
      Function<ToolClient.ToolInfo, @Nullable String> reason,
      Consumer<ToolClient.ToolInfo> start) {
    this.actions = actions;
    this.known = known;
    this.declaredByModule = declaredByModule;
    this.reason = reason;
    this.start = start;
  }

  /// Registers an action for each tool newly discovered and removes those that left.
  void refresh() {
    var available =
        closed
            ? List.<ToolClient.ToolInfo>of()
            : known.get().stream().filter(tool -> !declaredByModule.test(tool)).toList();
    if (declared.equals(available)) return;
    for (var tool : declared) actions.remove(declaredId(tool));
    declared = available;
    for (var tool : declared) {
      actions.register(
          SiteActions.SiteAction.of(
                  declaredId(tool), ToolPanel.humanTitle(tool.name()), () -> start.accept(tool))
              .availableWhen(() -> reason.apply(tool)));
    }
  }

  /// Removes every registration. Later refreshes register nothing.
  void close() {
    closed = true;
    refresh();
  }

  /// The id hex-encodes the component and tool name, so any name gives a valid, stable id.
  static String declaredId(ToolClient.ToolInfo tool) {
    return "tools.start.x"
        + HexFormat.of()
            .formatHex((tool.component() + "\0" + tool.name()).getBytes(StandardCharsets.UTF_8));
  }
}
