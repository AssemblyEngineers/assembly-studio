package org.assemblyengine.studio.workspace;

import java.awt.Container;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import javax.swing.JTextArea;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.contracts.EngineFinding;
import org.assemblyengine.studio.extensions.ExtensionSession.LoadedModule;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.serve.JobClient;
import org.assemblyengine.studio.view3d.View3dPane;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.worldchange.MutationPanel;

/// Reaches the panes of an open workspace for the capture run, which lives in its own package.
public final class WorkspaceParts {
  private WorkspaceParts() {}

  public static View3dPane preview(WorkspaceView view) {
    return view.view3dPane();
  }

  public static void maximize(WorkspaceView view, String pane) {
    view.dockHost().maximizePane(pane);
  }

  public static void close(WorkspaceView view, String pane) {
    view.dockHost().closePane(pane);
  }

  /// The context of the site's first extension module, once it has loaded.
  public static Optional<ModuleContext> module(WorkspaceView view) {
    return view.extensionSession().loadedModules().stream().findFirst().map(LoadedModule::context);
  }

  /// The site's folder.
  public static Path root(WorkspaceView view) {
    return view.editorPanel().formatSite();
  }

  /// Writes a design file that names `section` of `kit`, and waits for nothing.
  public static void writeBridge(WorkspaceView view, String kit, String section) {
    try {
      Files.writeString(
          root(view).resolve("bridges.ae"),
          """
          structure main_span {
            kit = "%s"
            section = %s
          }
          """
              .formatted(kit, section));
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
    view.run("file.refresh-site");
  }

  /// Opens Add role as Studio does, over a block list of a few blocks.
  public static void askForRole(WorkspaceView view) {
    try {
      var list = Files.createTempFile("studio-blocks", ".json");
      list.toFile().deleteOnExit();
      Files.writeString(
          list,
          """
          {"blocks": {"minecraft:andesite": {}, "minecraft:deepslate_bricks": {},
           "minecraft:oak_planks": {}, "minecraft:polished_andesite": {}, "minecraft:spruce_log": {},
           "minecraft:stone": {}, "minecraft:stone_bricks": {}, "minecraft:stone_brick_wall": {}}}
          """);
      KitDialogs.addRole(
              "wall.aekit",
              Set.of("stone"),
              KitCommands.blocks(list),
              (name, block) -> wanted -> CompletableFuture.completedFuture(Optional.empty()),
              () -> {})
          .dialog()
          .showModal(view, "Add role");
    } catch (IOException failure) {
      throw new UncheckedIOException(failure);
    }
  }

  public static void openText(WorkspaceView view, Path file) {
    view.editorPanel().open(file, 1, 1);
  }

  /// Whether the selected tab is the text of `file`.
  public static boolean showsText(WorkspaceView view, Path file) {
    return file.equals(view.editorPanel().currentFile());
  }

  /// Types `next` over the first `old` of the text on screen that holds it, leaving the caret after
  /// it.
  public static void typeOver(WorkspaceView view, String old, String next) {
    // These tests are compiled without the editor's library, so they take its area as Swing's.
    var area = textArea(view, old);
    int at = area.getText().indexOf(old);
    area.replaceRange(next, at, at + old.length());
    area.setCaretPosition(at + next.length());
  }

  private static JTextArea textArea(Container root, String holding) {
    for (var child : root.getComponents()) {
      if (child instanceof JTextArea area && area.isShowing() && area.getText().contains(holding))
        return area;
      var match = child instanceof Container nested ? textArea(nested, holding) : null;
      if (match != null) return match;
    }
    return null;
  }

  /// An element that waits for a solve, as the engine's finding says it: `cause` is `stale`,
  /// `absent`, or `dependency` for one that waits on another.
  public record Waiting(String element, String cause) {}

  /// Connects a review to the window as opening Apply does, so that its buttons reach the view.
  public static void connectReview(WorkspaceView view, MutationPanel panel) {
    view.mutationFormForTest(panel);
  }

  /// Shows the solve preview over the window as a local site with these findings would, on an
  /// engine that cannot list a solve order. The capture run's site is a recording, which solves
  /// nothing, and starting the solve does nothing here.
  ///
  /// @param element the one element of a single solve, or null for everything out of date
  public static void solvePreview(
      WorkspaceView view, String element, List<Waiting> waiting, String command) {
    var findings =
        waiting.stream()
            .map(item ->
                new LanguageServer.Diagnostic(
                    "site.ae",
                    0,
                    0,
                    1,
                    3,
                    item.cause().equals("dependency") ? "AE3003" : "AE3005",
                    "",
                    item.cause(),
                    "The solved data for " + item.element() + " is out of date.",
                    null,
                    "",
                    "",
                    item.element(),
                    true,
                    "pending"))
            .toList();
    var engine =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("state") ? LanguageServer.State.READY : findings);
    var content =
        element == null
            ? SolveContent.outOfDate(engine, SolveOrder.Answer.Unsupported::new, command, null)
            : SolveContent.element(engine, element, command, null);
    show(view, content);
  }

  /// One element as the engine lists it for a solve.
  ///
  /// @param cause `stale`, `absent`, or `dependency` for one that waits on another
  /// @param solved whether a solver works on its kind
  public record Listed(String element, String cause, boolean solved) {}

  /// Shows the solve preview as an engine that lists its solve order would have it filled.
  ///
  /// @param refusal the cause and name of the `AE8029` finding the run would refuse with, or empty
  public static void solveOrder(
      WorkspaceView view, List<Listed> listed, List<String> refusal, String command) {
    var solves =
        listed.stream()
            .map(item ->
                new JobClient.PendingSolve(
                    item.element(),
                    "earthwork",
                    Optional.of("earthworks").filter(component -> item.solved()),
                    Optional.of("earthwork").filter(solver -> item.solved()),
                    new EngineFinding(
                        item.cause().equals("dependency") ? "AE3003" : "AE3005",
                        item.cause(),
                        "The solved data for " + item.element() + " is out of date.",
                        null,
                        null,
                        null,
                        item.element())))
            .toList();
    var refused =
        refusal.isEmpty()
            ? List.<EngineFinding>of()
            : List.of(
                new EngineFinding(
                    "AE8029",
                    refusal.get(0),
                    "The pending solves cannot run: "
                        + refusal.get(0)
                        + " for "
                        + refusal.get(1)
                        + ".",
                    null,
                    null,
                    null,
                    refusal.get(1)));
    var answer =
        new SolveOrder.Answer.Listed(new JobClient.Pending("", Optional.of(solves), refused));
    var ready =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("state")
                        ? LanguageServer.State.READY
                        : Optional.empty());
    show(view, SolveContent.outOfDate(ready, () -> answer, command, null));
  }

  /// One error of a design, where the engine places it.
  ///
  /// @param line the line as an editor numbers it
  public record Broken(String file, int line, String code, String message) {}

  /// Shows the solve preview as it is for a design the engine could not bind.
  public static void solveErrors(WorkspaceView view, List<Broken> errors, String command) {
    var findings =
        errors.stream()
            .map(error ->
                new LanguageServer.Diagnostic(
                    error.file(),
                    error.line() - 1,
                    0,
                    1,
                    1,
                    error.code(),
                    "",
                    "cause",
                    error.message(),
                    null,
                    "",
                    "",
                    null,
                    true,
                    null))
            .toList();
    var engine =
        (LanguageServer)
            Proxy.newProxyInstance(
                LanguageServer.class.getClassLoader(),
                new Class<?>[] {LanguageServer.class},
                (proxy, method, args) ->
                    method.getName().equals("state") ? LanguageServer.State.READY : findings);
    show(view, SolveContent.outOfDate(engine, SolveOrder.Answer.NotCurrent::new, command, null));
  }

  private static void show(WorkspaceView view, SolveContent content) {
    for (var child : view.getComponents())
      if (child instanceof SolvePreview preview) preview.ask(() -> content, () -> {}, () -> {});
  }

  /// A canvas tool as an extension declares it.
  ///
  /// @param reason why the tool cannot start, or null when it can
  public record Tool(String title, String icon, String reason) {}

  /// Puts tools beside the preview the way a loaded extension's toolbar group does, with the first
  /// one in use. No extension runs, so pressing a tool does nothing.
  public static void extensionTools(WorkspaceView view, String extension, List<Tool> tools) {
    var commands = new ArrayList<ExtensionCommand>();
    for (var tool : tools) {
      var id =
          "extension."
              + extension.toLowerCase(java.util.Locale.ROOT)
              + ".action."
              + tool.title().toLowerCase(java.util.Locale.ROOT).replace(' ', '-');
      boolean inUse = commands.isEmpty();
      view.siteActions()
          .register(
              SiteActions.SiteAction.of(id, tool.title(), () -> {}).availableWhen(tool::reason));
      commands.add(
          new ExtensionCommand(id, tool.title(), tool.title(), tool.icon(), null, () -> inUse));
    }
    view.workspaceToolbar()
        .extensionGroups(
            List.of(new WorkspaceToolbar.ExtensionGroup("sample", extension, commands)));
  }
}
