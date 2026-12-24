package org.assemblyengine.studio.workspace;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.workspace.inspector.ElementKits;

/// How many elements use each kit, as a kit pane's title says it. An unused kit's title says
/// nothing, and so does every title when the engine fails to answer for any element.
///
/// The event thread calls every method.
final class KitUseTitles {
  private final LanguageServer lsp;
  private final ElementKits kits;
  private final Runnable retitle;
  private Map<Path, Integer> uses = Map.of();
  private boolean counting;
  private boolean again;

  /// @param retitle gives each pane its title again, after the counts change
  KitUseTitles(LanguageServer lsp, ElementKits kits, Runnable retitle) {
    this.lsp = lsp;
    this.kits = kits;
    this.retitle = retitle;
  }

  /// What follows the title of the pane of the kit at `file`, or nothing.
  String suffix(Path file) {
    int count;
    try {
      count = uses.getOrDefault(file.toRealPath(), 0);
    } catch (IOException gone) {
      return "";
    }
    return count == 0 ? "" : " · " + count + (count == 1 ? " element" : " elements");
  }

  /// Counts again, unless the engine has yet to answer for the text now open: the counts shown stay
  /// until it has.
  void refresh() {
    if (lsp.answeredCompile().isEmpty()) return;
    if (counting) {
      again = true;
      return;
    }
    counting = true;
    kits.of(lsp.elements())
        .whenComplete((used, failure) ->
            SwingUtilities.invokeLater(
                () -> counted(failure == null ? used : List.<Set<Path>>of())));
  }

  private void counted(List<Set<Path>> used) {
    var counts = new HashMap<Path, Integer>();
    for (var files : used) for (var file : files) counts.merge(file, 1, Integer::sum);
    counting = false;
    if (!counts.equals(uses)) {
      uses = counts;
      retitle.run();
    }
    if (again) {
      again = false;
      refresh();
    }
  }
}
