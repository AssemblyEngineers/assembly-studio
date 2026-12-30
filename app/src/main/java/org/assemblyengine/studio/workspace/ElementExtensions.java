package org.assemblyengine.studio.workspace;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.tools.ToolSession;
import org.assemblyengine.studio.workspace.inspector.ReportedStop;
import org.jspecify.annotations.Nullable;

/// What the parts of a window ask the loaded extension modules about an element. The answers come
/// from the modules and their jobs alone, so they are "none" before a module loads and in a window
/// that hosts no extensions.
interface ElementExtensions {
  /// The pictures for the setting `member` of a `kind` element of `component`: the ones of that
  /// component's module, else of the first loaded module that pictures the setting, else empty.
  Optional<Function<String, Optional<Contributions.Picture>>> pictures(
      String component, String kind, String member);

  /// Runs `listener` on the event thread after the answers of [#pictures] may have changed: a
  /// module published or withdrew pictures, or finished loading. It runs in a later turn than the
  /// change, once for all the changes of one turn.
  void onPicturesChanged(Runnable listener);

  /// The names the module `component` gives the cell roles, or none.
  Map<Viewport.CellRole, String> cellRoleNames(String component);

  /// A range reader bound to one address, or null if its extension contributes no ranges.
  ToolSession.@Nullable LevelReach levelReach(String component, Jobs.Subject address);

  /// The stops a module's last solve reported for `element`, or none.
  List<ReportedStop> stopsFor(String element);
}
