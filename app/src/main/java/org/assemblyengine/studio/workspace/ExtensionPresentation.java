package org.assemblyengine.studio.workspace;

import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.ProfileSource;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.api.Viewport;
import org.assemblyengine.studio.extensions.ExtensionCalls;
import org.assemblyengine.studio.extensions.ModuleContext;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.shapes.MemberNames;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Ui;
import org.assemblyengine.studio.workspace.dock.PaneRegion;
import org.assemblyengine.studio.workspace.dock.PaneSpec;
import org.assemblyengine.studio.workspace.dock.ToolWindow;
import org.assemblyengine.studio.workspace.drawing.ExtensionCommand;
import org.assemblyengine.studio.workspace.site.ElementSelection;

/// Mounts each module's owned records into the same per-window registries as Studio's own UI.
final class ExtensionPresentation implements AutoCloseable {
  private final ExtensionPlaces places;
  private final ActionContext commands;
  private final Runnable refreshAvailability;
  private final Map<String, Mount> modules = new LinkedHashMap<>();
  private final Runnable stopSelection;
  private final Runnable stopLanguage;
  private final Runnable stopToolbarAvailability;
  private boolean closed;

  ExtensionPresentation(
      ExtensionPlaces places,
      ActionContext commands,
      Runnable refreshAvailability,
      ElementSelection selection,
      LanguageServer language) {
    this.places = places;
    this.commands = commands;
    this.refreshAvailability = refreshAvailability;
    stopSelection = selection.onChange(unused -> refreshAvailability.run());
    stopLanguage =
        language.onChange(() -> {
          if (SwingUtilities.isEventDispatchThread()) refreshAvailability.run();
          else SwingUtilities.invokeLater(refreshAvailability);
        });
    stopToolbarAvailability = commands.onAvailabilityChanged(this::refreshToolbarAvailability);
  }

  /// @param place the module's place among the site's modules, which need not mount in that order
  void mount(String componentId, int place, ModuleContext context) {
    if (closed) throw new IllegalStateException("The extension presentation is closed");
    if (modules.containsKey(componentId))
      throw new IllegalArgumentException("Duplicate module " + componentId);
    Mount mount = new Mount(componentId, place, context);
    modules.put(componentId, mount);
    try {
      mount.refresh();
    } catch (RuntimeException | LinkageError failure) {
      mount.close();
      throw failure;
    }
  }

  void unmount(String componentId) {
    var mounted = modules.get(componentId);
    if (mounted != null) mounted.close();
  }

  void fallbackSolveState(String componentId, Contributions.SolveStanding standing) {
    for (var module : modules.values()) {
      if (module.componentId.equals(componentId)) module.fallbackSolveState(standing);
      else if (module.fallbackSolve != null) module.fallbackSolve.setVisible(false);
    }
  }

  static String actionId(String componentId, String localId) {
    return ModuleContext.actionId(componentId, localId);
  }

  static String paneActionId(String componentId, String localId) {
    return ModuleContext.paneActionId(componentId, localId);
  }

  private void refreshToolbar() {
    if (closed) return;
    List<WorkspaceToolbar.ExtensionGroup> groups = new ArrayList<>();
    var placed = new ArrayList<>(modules.values());
    placed.sort(Comparator.comparingInt(module -> module.order));
    for (var module : placed) {
      if (module.closed || module.context.isClosed()) continue;
      for (var group : module.context.toolbarGroups()) {
        var commands = new ArrayList<ExtensionCommand>();
        for (String localId : group.actionIds()) {
          String id = actionId(module.componentId, localId);
          var action = this.commands.siteActions().find(id);
          if (action.isEmpty()) continue;
          var contribution = module.actions.get(localId);
          var tool = places.toolCommands().apply(id);
          if (tool != null) {
            // Registered tools need their live session state instead of the static action
            // contribution.
            commands.add(tool);
          } else if (contribution != null) {
            var declared = contribution.value();
            commands.add(
                new ExtensionCommand(
                    id,
                    declared.title(),
                    declared.description(),
                    declared.icon().orElse("inspect"),
                    action.get().keyText(),
                    null));
          }
        }
        if (!commands.isEmpty())
          groups.add(
              new WorkspaceToolbar.ExtensionGroup(module.componentId, group.title(), commands));
      }
    }
    places.toolbar().extensionGroups(groups);
    refreshAvailability.run();
  }

  private void refreshToolbarAvailability() {
    if (closed) return;
    if (SwingUtilities.isEventDispatchThread()) places.toolbar().refreshExtensionAvailability();
    else SwingUtilities.invokeLater(this::refreshToolbarAvailability);
  }

  @Override
  public void close() {
    if (closed) return;
    closed = true;
    stopSelection.run();
    stopLanguage.run();
    stopToolbarAvailability.run();
    for (var module : List.copyOf(modules.values())) module.close();
    modules.clear();
    places.toolbar().extensionGroups(List.of());
  }

  private record Mounted<T>(T value, Registration release) {}

  private record MountedKit(
      ModuleContext.Publication<Contributions.KitFormat> publication, KitPanes.Offer offer) {}

  private final class Mount implements AutoCloseable {
    private final String componentId;
    private final int order;
    private final String extensionLabel;
    private final ModuleContext context;
    private final Map<String, Mounted<Contributions.Action>> actions = new LinkedHashMap<>();
    private final Map<String, Mounted<Contributions.Pane>> panes = new LinkedHashMap<>();
    private final Map<String, Mounted<Contributions.InspectorSection>> sections =
        new LinkedHashMap<>();
    private final Map<String, Mounted<Supplier<Viewport.Overlay>>> overlays = new LinkedHashMap<>();
    private final Map<String, Mounted<ProfileSource>> profiles = new LinkedHashMap<>();
    private MountedKit kit;
    private final Registration changes;
    private final Registration availability;
    private final Registration profileRequests;
    private JLabel fallbackSolve;
    private Registration fallbackRegistration;
    private boolean refreshingKit;
    private boolean closed;

    Mount(String componentId, int place, ModuleContext context) {
      this.componentId = componentId;
      order = place;
      extensionLabel = MemberNames.label(componentId.substring(componentId.lastIndexOf('.') + 1));
      this.context = context;
      changes = context.onContributionsChanged(this::refresh);
      availability = context.onActionAvailabilityChanged(refreshAvailability);
      profileRequests =
          context.onProfileRequested(() -> MenuBars.dispatch(commands, "scene.mode-profile"));
    }

    void refresh() {
      if (closed) return;
      if (context.isClosed()) {
        close();
        return;
      }
      try {
        refreshControls();
      } finally {
        // A failing pane or profile must not strand a retired kit action or editor.
        refreshKit();
      }
      refreshToolbar();
    }

    private void refreshControls() {
      sync(actions, context.actions(), Contributions.Action::id, this::action);
      sync(panes, context.panes(), Contributions.Pane::id, this::pane);
      sync(
          sections,
          fallbackSolve == null
              ? context.inspectorSections()
              : context.inspectorSections().stream()
                  .filter(section -> !section.stateLine())
                  .toList(),
          Contributions.InspectorSection::id,
          this::section);
      sync(
          overlays,
          context.overlays(),
          (id, supplier) ->
              places
                  .overlays()
                  .add(
                      componentId,
                      order,
                      id,
                      () ->
                          ExtensionCalls.call(
                              componentId, "viewport overlay " + id, supplier::get, () -> null),
                      picked -> ExtensionCalls.run(componentId, "action overlay pick", picked)));
      sync(profiles, context.profiles(), this::profile);
    }

    private void refreshKit() {
      if (refreshingKit) return;
      refreshingKit = true;
      try {
        while (!closed) {
          var requested = context.kitFormatPublication().orElse(null);
          if (kit != null) {
            if (kit.publication() == requested) return;
            // Unloading edits can enter a modal loop. Re-read the request after releasing the kit.
            releaseKit();
          } else if (requested != null) {
            var offer =
                places
                    .kits()
                    .get()
                    .offer(
                        componentId,
                        extensionLabel,
                        () -> closed || context.isClosed() ? Optional.empty() : requested.value());
            kit = new MountedKit(requested, offer);
            if (closed) releaseKit();
          } else {
            return;
          }
        }
      } finally {
        refreshingKit = false;
      }
    }

    private void releaseKit() {
      var mounted = kit;
      if (mounted == null) return;
      try {
        release(mounted.offer(), componentId);
      } finally {
        kit = null;
      }
    }

    private Registration profile(String id, ProfileSource source) {
      return places
          .profiles()
          .add(
              componentId + "/" + id,
              new ProfileSource() {
                @Override
                public List<Line> lines() {
                  return ExtensionCalls.call(
                      componentId, "profile " + id, () -> List.copyOf(source.lines()), List::of);
                }

                @Override
                public boolean sideOn() {
                  return ExtensionCalls.call(
                      componentId, "profile " + id, source::sideOn, () -> false);
                }

                @Override
                public Registration listen(Runnable changed) {
                  var subscription =
                      ExtensionCalls.call(
                          componentId,
                          "subscribe to profile " + id,
                          () -> Objects.requireNonNull(source.listen(changed)),
                          () -> null);
                  return () -> {
                    if (subscription != null)
                      ExtensionCalls.run(componentId, "close profile " + id, subscription::close);
                  };
                }
              });
    }

    private Registration action(Contributions.Action action) {
      String id = actionId(componentId, action.id());
      String key = action.shortcut().orElse(null);
      String mac = key == null ? null : key.replaceAll("\\bprimary\\b", "meta");
      String other = key == null ? null : key.replaceAll("\\bprimary\\b", "ctrl");
      commands
          .siteActions()
          .register(
              new SiteActions.SiteAction(
                  id,
                  action.title() + " (" + componentId + ")",
                  mac,
                  other,
                  null,
                  () -> {
                    ExtensionCalls.run(componentId, "action " + action.id(), action.run());
                  },
                  () ->
                      context.isClosed()
                          ? "This extension is closed."
                          : ExtensionCalls.call(
                              componentId,
                              "availability " + action.id(),
                              () -> action.unavailableReason().get().orElse(null),
                              () ->
                                  "Studio couldn’t check whether this extension action is available.")));
      return () -> commands.siteActions().remove(id);
    }

    private Registration pane(Contributions.Pane pane) {
      String id = "extension." + componentId + "." + pane.id();
      String action = paneActionId(componentId, pane.id());
      PaneRegion region;
      try {
        region = PaneRegion.valueOf(pane.region().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException invalid) {
        throw new ExtensionCalls.PaneProblem(
            "Studio couldn’t open a pane from " + extensionLabel + ".",
            "Unknown extension pane region " + pane.region(),
            invalid);
      }
      var window = new ToolWindow(id, pane.title(), "inspect");
      window.body().add(content(pane.content(), "pane " + pane.title()), BorderLayout.CENTER);
      commands
          .siteActions()
          .register(
              SiteActions.SiteAction.of(
                      action,
                      "Go to "
                          + (pane.title().isEmpty()
                              ? ""
                              : pane.title().substring(0, 1).toLowerCase(Locale.ROOT)
                                  + pane.title().substring(1))
                          + " ("
                          + extensionLabel
                          + ")",
                      () -> {
                        places.dock().focusPane(id);
                      })
                  .inMenu("View"));
      try {
        places
            .panes()
            .register(
                new PaneSpec(
                    id,
                    pane.title(),
                    "inspect",
                    region,
                    1_000 + order,
                    true,
                    true,
                    action,
                    window));
      } catch (RuntimeException | LinkageError failure) {
        commands.siteActions().remove(action);
        throw failure;
      }
      return () -> {
        places.panes().remove(id);
        commands.siteActions().remove(action);
      };
    }

    private Registration section(Contributions.InspectorSection section) {
      return places
          .sections()
          .add(
              componentId + "/" + section.id(),
              componentId,
              order,
              section.title(),
              content(section.content(), "inspector section " + section.title()),
              section.stateLine(),
              section.message());
    }

    private void fallbackSolveState(Contributions.SolveStanding standing) {
      if (fallbackSolve == null) {
        sections
            .values()
            .removeIf(installed -> {
              if (!installed.value().stateLine()) return false;
              installed.release().close();
              return true;
            });
        fallbackSolve = Ui.label("", "text-primary");
        fallbackSolve.setName("inspectorFallbackSolveState");
        fallbackRegistration =
            places
                .sections()
                .add(
                    "host-fallback/" + componentId,
                    componentId,
                    order,
                    "Solve state",
                    fallbackSolve,
                    true,
                    false);
      }
      fallbackSolve.setVisible(standing != null);
      if (standing != null) {
        fallbackSolve.setText(standing.label());
        StudioTheme.fg(
            fallbackSolve,
            standing == Contributions.SolveStanding.STOPPED ? "warning-text" : "text-primary");
      }
    }

    private JComponent content(Supplier<JComponent> factory, String label) {
      return ExtensionCalls.pane(componentId, label, factory);
    }

    @Override
    public void close() {
      boolean alreadyClosed = closed;
      closed = true;
      // A nested unmount can finish module shutdown before an unload prompt returns.
      if (kit != null) kit.offer().discardRetiringEditors();
      if (alreadyClosed) return;
      changes.close();
      availability.close();
      profileRequests.close();
      if (fallbackRegistration != null) fallbackRegistration.close();
      release(profiles, componentId);
      releaseKit();
      release(overlays, componentId);
      release(sections, componentId);
      release(panes, componentId);
      release(actions, componentId);
      modules.remove(componentId, this);
      refreshToolbar();
    }
  }

  private static <T> void sync(
      Map<String, Mounted<T>> mounted,
      List<T> requested,
      Function<T, String> key,
      Function<T, Registration> register) {
    Map<String, T> values = new LinkedHashMap<>();
    for (T value : requested) values.put(key.apply(value), value);
    sync(mounted, values, (id, value) -> register.apply(value));
  }

  private static <T> void sync(
      Map<String, Mounted<T>> mounted,
      Map<String, T> requested,
      BiFunction<String, T, Registration> register) {
    var iterator = mounted.entrySet().iterator();
    while (iterator.hasNext()) {
      var entry = iterator.next();
      if (requested.get(entry.getKey()) != entry.getValue().value()) {
        entry.getValue().release().close();
        iterator.remove();
      }
    }
    for (var entry : requested.entrySet()) {
      if (!mounted.containsKey(entry.getKey())) {
        mounted.put(
            entry.getKey(),
            new Mounted<>(entry.getValue(), register.apply(entry.getKey(), entry.getValue())));
      }
    }
  }

  private void release(Map<?, ? extends Mounted<?>> mounted, String componentId) {
    for (var entry : List.copyOf(mounted.values())) release(entry.release(), componentId);
    mounted.clear();
  }

  private void release(Registration registration, String componentId) {
    try {
      registration.close();
    } catch (RuntimeException | LinkageError failure) {
      places
          .problems()
          .report(
              "extension-remove-" + componentId,
              "Extension controls",
              "Studio couldn’t remove the extension’s controls.",
              failure,
              null);
    }
  }
}
