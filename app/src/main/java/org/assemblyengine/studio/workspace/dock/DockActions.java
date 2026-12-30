package org.assemblyengine.studio.workspace.dock;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.SiteActions.SiteAction;
import org.assemblyengine.studio.lifecycle.BackgroundRead;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.ProblemDetails;
import org.jspecify.annotations.Nullable;

/// The docking commands of one workspace window: focusing, cycling, moving, floating, closing,
/// maximizing and saving the layout of its panes.
///
/// They live in the window's [SiteActions] layer, not in the built-in registry, because the focus
/// actions are one per registered pane and the pane list belongs to the window. They share every
/// registration rule with the built-ins. None changes a world or runs an `ae` command.
///
/// Moving is one action per region rather than one action that asks for a region. A chooser would
/// be a second keyboard surface to learn, while each region's key works from any focus and still
/// shows in the palette and in View › Layout.
///
/// Every handler reads the host when it runs, and the layer closes with the window, so an action
/// never reaches a host after its window is gone.
public final class DockActions {
  public static final String FOCUS_NEXT = "pane.focus-next";
  public static final String FOCUS_PREVIOUS = "pane.focus-previous";
  public static final String FLOAT = "pane.float";
  public static final String DOCK = "pane.dock";
  public static final String CLOSE = "pane.close";
  public static final String REOPEN = "pane.reopen";
  public static final String MAXIMIZE = "pane.maximize";
  public static final String RESTORE = "pane.restore";
  public static final String SAVE_LAYOUT = "window.save-layout";
  public static final String RESTORE_LAYOUT = "window.restore-layout";

  private static final String LAYOUT = "Layout";
  private static final String GO = "Go";
  private static final String NO_PANE = "Focus a pane first.";

  private final PaneRegistry registry;
  private final DockHost dock;
  private final LayoutStore layouts;
  private final Consumer<String> status;
  private final Runnable arranged;
  private final SiteActions layer;
  private boolean savedLayout;
  private boolean checkingLayout;
  private long layoutVersion;
  private boolean restoring;

  private DockActions(
      SiteActions layer,
      PaneRegistry registry,
      DockHost dock,
      LayoutStore layouts,
      Consumer<String> status,
      Runnable arranged) {
    this.layer = layer;
    this.registry = registry;
    this.dock = dock;
    this.layouts = layouts;
    this.status = status;
    this.arranged = arranged;
  }

  /// The id of the action that focuses a pane.
  public static String focusId(String paneId) {
    return "pane.focus." + paneId;
  }

  /// The id of the action that moves the focused pane to a region.
  public static String moveId(PaneRegion region) {
    return "pane.move-" + region.name().toLowerCase(Locale.ROOT);
  }

  /// Adds the docking actions to a window's layer.
  ///
  /// @param arranged runs after an action changes the arrangement, so the window can bring the
  ///   state it keeps beside the host, such as the findings button, in line with it
  public static void register(
      SiteActions layer,
      PaneRegistry registry,
      DockHost dock,
      LayoutStore layouts,
      Consumer<String> status,
      Runnable arranged) {
    new DockActions(layer, registry, dock, layouts, status, arranged).registerAll();
  }

  private void registerAll() {
    registerFocusActions();
    registerMoveActions();
    registerPaneActions();
    registerLayoutActions();
    checkSavedLayout();
  }

  private void registerFocusActions() {
    var panes = registry.panes();
    for (int i = 0; i < panes.size(); i++) {
      var spec = panes.get(i);
      var action =
          new SiteAction(
              focusId(spec.id()),
              "Go to "
                  + spec.title().substring(0, 1).toLowerCase(Locale.ROOT)
                  + spec.title().substring(1),
              // Digits follow registration order. Past nine there is no digit, only the palette.
              i < 9 ? "ctrl alt " + (i + 1) : null,
              i < 9 ? "ctrl shift " + (i + 1) : null,
              GO,
              () -> dock.focusPane(spec.id()),
              () -> null);
      layer.register(action);
    }
    layer.register(
        new SiteAction(
            FOCUS_NEXT,
            "Go to next pane",
            "alt meta CLOSE_BRACKET",
            "ctrl shift CLOSE_BRACKET",
            GO,
            () -> cycle(1),
            () -> openPanes().size() < 2 ? "Fewer than two panes are open." : null));
    layer.register(
        new SiteAction(
            FOCUS_PREVIOUS,
            "Go to previous pane",
            "alt meta OPEN_BRACKET",
            "ctrl shift OPEN_BRACKET",
            GO,
            () -> cycle(-1),
            () -> openPanes().size() < 2 ? "Fewer than two panes are open." : null));
  }

  private void registerMoveActions() {
    for (var region : PaneRegion.values()) {
      var arrow =
          switch (region) {
            case LEFT -> "LEFT";
            case RIGHT -> "RIGHT";
            case BOTTOM -> "DOWN";
            case CENTER -> "UP";
          };
      layer.register(
          new SiteAction(
              moveId(region),
              "Move pane to " + region.name().toLowerCase(Locale.ROOT),
              "ctrl alt shift " + arrow,
              "alt shift " + arrow,
              LAYOUT,
              () -> arrange(id -> dock.movePane(id, region), () -> movable("moved")),
              () -> movable("moved")));
    }
  }

  private void registerPaneActions() {
    registerFocusedArrangement(FLOAT, "Float pane", "F", id -> dock.floatPane(id), this::floatable);
    registerFocusedArrangement(DOCK, "Dock pane", "D", id -> dock.dockPane(id), this::dockable);
    registerFocusedArrangement(CLOSE, "Close pane", "W", id -> dock.closePane(id), this::closable);
    layer.register(
        new SiteAction(
            REOPEN,
            "Open last closed pane",
            "ctrl alt T",
            "ctrl shift T",
            LAYOUT,
            () -> {
              var closed = dock.closedPanes();
              if (!closed.isEmpty()) {
                dock.focusPane(closed.getFirst());
                arranged.run();
              }
            },
            this::reopenable));
    registerFocusedArrangement(
        MAXIMIZE, "Maximize pane", "M", id -> dock.maximizePane(id), this::maximizable);
    layer.register(
        new SiteAction(
            RESTORE,
            "Restore maximized pane",
            "ctrl alt shift M",
            "ctrl alt shift M",
            LAYOUT,
            () -> {
              var maximized = dock.maximizedPane();
              if (maximized != null) {
                dock.restorePane(maximized);
                arranged.run();
              }
            },
            this::restorable));
  }

  private void registerFocusedArrangement(
      String id,
      String name,
      String key,
      Consumer<String> change,
      Supplier<@Nullable String> unavailable) {
    layer.register(
        new SiteAction(
            id,
            name,
            "ctrl alt " + key,
            "ctrl shift " + key,
            LAYOUT,
            () -> arrange(change, unavailable),
            unavailable::get));
  }

  private void registerLayoutActions() {
    layer.register(
        new SiteAction(
            SAVE_LAYOUT,
            "Save layout",
            "ctrl alt shift S",
            "ctrl alt shift S",
            LAYOUT,
            this::saveLayout,
            this::savable));
    layer.register(
        new SiteAction(
            RESTORE_LAYOUT,
            "Restore saved layout",
            "ctrl alt shift L",
            "ctrl alt shift L",
            LAYOUT,
            this::restoreLayout,
            this::restorableLayout));
  }

  /// The panes in a window now, in registration order.
  private List<String> openPanes() {
    var open = new ArrayList<String>();
    for (var spec : registry.panes()) {
      if (dock.isOpen(spec.id())) open.add(spec.id());
    }
    return open;
  }

  private void cycle(int step) {
    var open = openPanes();
    if (open.isEmpty()) return;
    int from = open.indexOf(dock.focusedPane());
    int to = from < 0 ? (step > 0 ? 0 : open.size() - 1) : Math.floorMod(from + step, open.size());
    dock.focusPane(open.get(to));
  }

  /// Runs an arrangement on the focused pane, then lets the window follow it. The action's own
  /// availability is read again, so a caller that skipped the check cannot move a pinned pane.
  private void arrange(Consumer<String> change, Supplier<@Nullable String> unavailable) {
    var id = dock.focusedPane();
    if (id == null || unavailable.get() != null) return;
    change.accept(id);
    arranged.run();
  }

  private @Nullable String arrangeReason() {
    return dock.arrangeUnavailable();
  }

  private @Nullable PaneSpec focusedSpec() {
    var id = dock.focusedPane();
    return id == null ? null : registry.find(id);
  }

  private @Nullable String movable(String verb) {
    var reason = arrangeReason();
    if (reason != null) return reason;
    var spec = focusedSpec();
    if (spec == null) return NO_PANE;
    // A pane that cannot be closed cannot leave its window, and moving it takes it out first.
    return spec.closable() ? null : "The " + spec.title() + " pane cannot be " + verb + ".";
  }

  private @Nullable String closable() {
    return movable("closed");
  }

  private @Nullable String floatable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    var spec = focusedSpec();
    if (spec == null) return NO_PANE;
    if (!spec.floatable() || !spec.closable()) {
      return "The " + spec.title() + " pane cannot be floated.";
    }
    return dock.isFloating(spec.id()) ? "The " + spec.title() + " pane is already floating." : null;
  }

  private @Nullable String dockable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    var spec = focusedSpec();
    if (spec == null) return NO_PANE;
    return dock.isFloating(spec.id())
        ? null
        : "The " + spec.title() + " pane is not in a window of its own.";
  }

  private @Nullable String reopenable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    return dock.closedPanes().isEmpty() ? "No closed panes to open." : null;
  }

  private @Nullable String maximizable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    var spec = focusedSpec();
    if (spec == null) return NO_PANE;
    if (dock.maximizedPane() != null) return "Restore the maximized pane first.";
    return dock.isFloating(spec.id()) ? "This pane is already in its own window." : null;
  }

  private @Nullable String restorable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    return dock.maximizedPane() == null ? "No pane is maximized." : null;
  }

  private @Nullable String savable() {
    var reason = arrangeReason();
    if (reason != null) return reason;
    return layouts.file() == null ? "No folder is available for saving layouts." : null;
  }

  private @Nullable String restorableLayout() {
    var reason = savable();
    if (reason != null) return reason;
    if (restoring) return "Reading this site’s saved layout.";
    if (checkingLayout) return "Checking for this site’s saved layout.";
    return null;
  }

  private void checkSavedLayout() {
    if (layouts.file() == null) return;
    long version = ++layoutVersion;
    checkingLayout = true;
    new BackgroundRead<>(BackgroundRead.readers(), Duration.ofSeconds(10), layouts::exists)
        .result()
        .whenCompleteAsync(
            (found, failure) -> {
              if (!layer.has(RESTORE_LAYOUT) || version != layoutVersion) return;
              checkingLayout = false;
              savedLayout = failure != null || found;
              arranged.run();
            },
            SwingUtilities::invokeLater);
  }

  private void saveLayout() {
    try {
      var snapshot = dock.captureLayout();
      layouts
          .save(snapshot)
          .whenCompleteAsync(
              (ignored, failure) -> {
                if (!layer.has(SAVE_LAYOUT)) return;
                if (failure == null) {
                  layoutVersion++;
                  checkingLayout = false;
                  savedLayout = true;
                  status.accept("Saved the layout of this site.");
                  arranged.run();
                } else {
                  showLayoutProblem(
                      "Save layout",
                      "Studio couldn’t save the layout for this site.",
                      failure,
                      SAVE_LAYOUT,
                      "Retry");
                }
              },
              SwingUtilities::invokeLater);
    } catch (IOException failure) {
      showLayoutProblem(
          "Save layout",
          "Studio couldn’t save the layout for this site.",
          failure,
          SAVE_LAYOUT,
          "Retry");
    }
  }

  private void restoreLayout() {
    if (!savedLayout) {
      showLayoutProblem(
          "Restore saved layout",
          "No layout is saved for this site.",
          null,
          SAVE_LAYOUT,
          "Save layout");
      return;
    }
    restoring = true;
    status.accept("Reading this site’s saved layout…");
    new BackgroundRead<>(BackgroundRead.readers(), Duration.ofSeconds(10), layouts::read)
        .result()
        .whenCompleteAsync(
            (layout, failure) -> {
              restoring = false;
              if (!layer.has(RESTORE_LAYOUT)) return;
              if (failure != null) {
                showLayoutProblem(
                    "Restore saved layout",
                    "Studio couldn’t read the saved layout for this site.",
                    failure,
                    SAVE_LAYOUT,
                    "Save layout");
                return;
              }
              try {
                dock.applyLayout(layout);
                arranged.run();
                status.accept("Restored the saved layout.");
              } catch (IOException invalid) {
                showLayoutProblem(
                    "Restore saved layout",
                    "Studio couldn’t restore the saved layout.",
                    invalid,
                    SAVE_LAYOUT,
                    "Save layout");
              }
            },
            SwingUtilities::invokeLater);
  }

  private void showLayoutProblem(
      String title,
      String message,
      @Nullable Throwable failure,
      String actionId,
      String actionLabel) {
    status.accept(message);
    var parent = dock.component();
    if (!parent.isShowing()) return;
    var panel =
        layoutProblem(
            message,
            failure,
            actionId,
            actionLabel,
            () -> {
              if (layer.has(actionId) && layer.unavailableReason(actionId) == null)
                layer.run(actionId);
            });
    panel.showModal(parent, title);
  }

  public static DialogScaffold layoutProblem(
      String message,
      @Nullable Throwable failure,
      String actionId,
      String actionLabel,
      Runnable recover) {
    var panel =
        new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
            .heading(message);
    if (failure != null) {
      var exact = new StringWriter();
      failure.printStackTrace(new PrintWriter(exact));
      panel.body(ProblemDetails.disclosure("layoutFailureDetails", exact.toString()));
    }
    var button = panel.primary(actionLabel);
    button.putClientProperty("studio.actionId", actionId);
    button.addActionListener(event -> {
      panel.dismiss();
      recover.run();
    });
    return panel;
  }
}
