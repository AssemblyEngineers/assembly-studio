package org.assemblyengine.studio.api;

import java.util.function.Supplier;

/// Services and contributions scoped to one module in one site. IDs are module-local; Studio
/// namespaces them and rejects duplicates. IDs are lower-case dotted words, with digits and hyphens
/// inside words. Close is idempotent and releases all contributed UI, callbacks, owned jobs and
/// tasks. Calls after close are rejected with IllegalStateException.
public interface StudioContext extends AutoCloseable {
  Registration pane(Contributions.Pane pane);

  /// One group per module, after Studio's fixed commands; inactive groups appear in overflow.
  Registration toolbar(Contributions.ToolbarGroup group);

  /// Sections appear below Studio's own, labelled by Studio with the extension's name.
  Registration inspector(Contributions.InspectorSection section);

  /// Every action is available in the palette. Actions cannot change a world or launch arbitrary
  /// ae.
  Registration action(Contributions.Action action);

  /// Signals Studio on the EDT to reread registered actions' unavailable reasons for the current
  /// toolbar, independently of any change to the drawing.
  void refreshActionAvailability();

  /// Shares the same selected element state with the title toolbar. Publish on the EDT before
  /// calling [#refreshActionAvailability]. An empty status means this module has no selected solve.
  default void publishSolveStatus(java.util.Optional<Contributions.SolveStatus> status) {}

  /// Sets the names shown for the built-in cell roles when this module's element is selected.
  /// Unlisted roles keep Studio's defaults. Call on the event thread.
  default void cellRoleNames(java.util.Map<Viewport.CellRole, String> names) {}

  /// Supplies the reachable range for level settings such as a pad's level, one source per module.
  /// Call on the event thread. Closing the registration, or registering another source, ends this
  /// one.
  default Registration levelRanges(Contributions.LevelRanges ranges) {
    return () -> {};
  }

  /// Supplies pictures for the element settings this module chooses, shown as tiles when a builder
  /// picks an element name for one of them. Call on the event thread. Closing the registration, or
  /// registering again, ends this one.
  default Registration pictures(Contributions.ElementPictures pictures) {
    return () -> {};
  }

  /// Supplies the kit file format this module reads and writes, so Studio's grid editor can paint
  /// the sections of a kit file. Call on the event thread. Closing the registration, or registering
  /// again, ends this one.
  default Registration kitFormat(Contributions.KitFormat format) {
    return () -> {};
  }

  /// Registers a member shape tool on the event thread. It uses Studio's Inspector drawing flow for
  /// the named member when one of the declared element kinds is selected.
  Registration shapeTool(Contributions.ShapeTool tool);

  Viewport.ToolRegistration tool(Viewport.Tool tool);

  /// Supplies an immutable drawing and key on the event thread, outside painting, at most once per
  /// change. Return a prepared snapshot quickly; do not read files or wait. If a supplier stops
  /// responding, Studio turns it off for the session and offers Turn on again.
  Registration overlay(String id, Supplier<Viewport.Overlay> overlay);

  /// Draws the source's lines on the shared profile chart. Closing the registration removes its
  /// lines and releases the source listener.
  Registration profile(String id, ProfileSource source);

  /// EDT. Opens the shared Profile view after a builder explicitly draws or requests a section.
  void showProfile();

  /// Includes a component-owned directory in future checkpoints for this site, including all
  /// regular files below it. Use a site-relative path such as `.ae/earthworks`, without a trailing
  /// slash. The components directory and symbolic links are not checkpointable. Register on the EDT
  /// before the checkpoint is taken; closing does not change checkpoints already taken. This does
  /// not grant write access or widen the allowed targets for proposed edits.
  Registration checkpointStore(String directory);

  Workspace.Selection selection();

  /// Live compile diagnostics, independent of Problems filters and recorded plan results.
  Workspace.Findings findings();

  Workspace.Camera camera();

  SiteFiles siteFiles();

  Jobs jobs();

  ProposedEdits proposedEdits();

  Tokens tokens();

  /// Creates controls from Studio's shared, theme-aware Inspector kit. Create and update them on
  /// the EDT; their components may be placed in any contributed Swing surface.
  Controls controls();

  Background background();

  @Override
  void close();
}
