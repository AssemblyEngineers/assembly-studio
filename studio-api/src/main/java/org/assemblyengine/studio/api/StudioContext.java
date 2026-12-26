package org.assemblyengine.studio.api;

import java.util.function.Supplier;

/// Services and contributions scoped to one module in one site. Use the context on the EDT. Site
/// reads and background work have their own thread rules.
///
/// Use module-local contribution IDs matching `[a-z][a-z0-9-]*(\.[a-z0-9][a-z0-9-]*)*`. Studio
/// qualifies them and rejects duplicate registrations within a module. References to contributed
/// actions, such as toolbar entries, use the local action IDs.
public interface StudioContext extends AutoCloseable {
  /// Adds a pane to the workspace.
  ///
  /// @param pane the pane's title, location and content factory
  /// @return a registration that removes the pane
  Registration pane(Contributions.Pane pane);

  /// Adds this module's single toolbar group after Studio's fixed commands. Inactive groups appear
  /// in overflow.
  ///
  /// @param group the group with its actions in display order
  /// @return a registration that removes the group while leaving its actions registered
  /// @throws IllegalArgumentException if the module already has a toolbar group
  Registration toolbar(Contributions.ToolbarGroup group);

  /// Adds an Inspector section below Studio's own sections, labelled with the extension's name.
  ///
  /// @param section the contribution describing the section and its content
  /// @return a registration that removes the section
  Registration inspector(Contributions.InspectorSection section);

  /// Asks the builder a question in a dialog of Studio's: the question's title and content, a
  /// button with its confirming word and Cancel. Enter confirms and Escape cancels, keyboard focus
  /// starts in the content's first field and goes back where it was when the dialog closes, and the
  /// rest of Studio stays usable. Call on the EDT.
  ///
  /// A module has one question open at a time. Asking again cancels the one before it. Closing the
  /// returned registration or the context, closing the site and closing the window cancel the
  /// question. A canceled question runs nothing.
  ///
  /// The selection and the design can change while the question is open. Keep what you asked about
  /// and use that once it is confirmed, or refuse in [Contributions.Question#refusal()] once it has
  /// changed. Studio asks the refusal again when the selection changes. For a change of the design
  /// or anything else the refusal reads, call [#refreshActionAvailability()].
  ///
  /// @param question what to ask
  /// @return a registration that cancels the question while it is open
  /// @throws UnsupportedOperationException if this Studio can't ask a module's question
  /// @throws IllegalStateException if a question's refusal calls it
  default Registration ask(Contributions.Question question) {
    throw new UnsupportedOperationException(
        "This version of Studio can't ask a module's question.");
  }

  /// Publishes a command in the action registry so the palette and toolbar can share it.
  ///
  /// @param action the command and its availability and invocation callbacks
  /// @return a registration that removes the action
  Registration action(Contributions.Action action);

  /// Asks Studio to reread action availability for the current toolbar. Call when a condition used
  /// by an availability callback changes independently of the drawing. It also asks an open
  /// question's refusal again.
  void refreshActionAvailability();

  /// Runs one of Studio's own kit commands, for a module's toolbar item to call from its invoke
  /// callback. The ids are `kit.open`, `kit.new`, `kit.new-section`, `kit.duplicate-section`,
  /// `kit.rename-section`, `kit.delete-section` and `kit.add-role`. Studio runs the command as its
  /// menu does, after this call returns, so the command's dialog never opens inside the module's
  /// callback. `kit.open` asks which kit to open, as Studio's Open kit does. The section and role
  /// commands act on the kit on screen. A command that can't run then says why in the status line.
  /// Call on the EDT.
  ///
  /// @param actionId one of the ids above
  /// @throws IllegalArgumentException if the id is not one of them
  default void runHostAction(String actionId) {}

  /// Why one of the commands [#runHostAction(String)] takes can't run now, for a module's action to
  /// report as its own reason. Call on the EDT, such as from an availability callback.
  ///
  /// @param actionId one of the ids [#runHostAction(String)] takes
  /// @return the sentence Studio's own menu gives, or empty while the command can run
  /// @throws IllegalArgumentException if the id is not one of them
  default java.util.Optional<String> hostActionUnavailableReason(String actionId) {
    return java.util.Optional.of("This version of Studio has no such command.");
  }

  /// Runs `kit.open` or `kit.new-section` on the kit the module names, such as the selected
  /// structure's, whatever else is on screen. Studio runs it after this call returns. A command
  /// that can't run then says why in the status line. Call on the EDT.
  ///
  /// `kit` is the text an element's kit member holds, as [Workspace.Selection#dataFile(String,
  /// String)] gives it: `kits/stone.aekit` for a file under the site's `data`, or
  /// `library:kits/stone.aekit` for a file of a locked library. Studio opens only a file that its
  /// Open kit command lists.
  ///
  /// `kit.open` opens the kit's pane and gives it the keyboard. A kit that is open already is shown
  /// as it is, and unsaved changes to it stay in its text. A kit of a locked library opens
  /// read-only, says why, and offers a copy as a new kit of the site.
  ///
  /// `kit.new-section` opens the kit that way and then asks for the section in Studio's usual
  /// dialog, for that kit. Canceling the dialog leaves the kit open and changes nothing.
  ///
  /// @param actionId `kit.open` or `kit.new-section`
  /// @param kit the kit as a design names it
  /// @throws IllegalArgumentException if the id is neither of those
  default void runHostAction(String actionId, String kit) {}

  /// Why [#runHostAction(String, String)] can't run `actionId` on `kit` now, for a module's action
  /// to report as its own reason. Call on the EDT, such as from an availability callback. It is
  /// answered without searching the site, so a file that is there but that Studio doesn't open, and
  /// a kit that doesn't read, are only refused when the command runs, in the status line.
  ///
  /// @param actionId `kit.open` or `kit.new-section`
  /// @param kit the kit as a design names it
  /// @return the reason, or empty while Studio knows of none. A locked library's kit can be opened
  ///   and can't be given a section.
  /// @throws IllegalArgumentException if the id is neither of those
  default java.util.Optional<String> hostActionUnavailableReason(String actionId, String kit) {
    return java.util.Optional.of("This version of Studio has no such command.");
  }

  /// Reports this module's solve status for the selected element to the title toolbar. Call
  /// [#refreshActionAvailability()] after publishing so the toolbar rereads it.
  ///
  /// @param status the selected element's solve status, or empty to clear this module's report
  default void publishSolveStatus(java.util.Optional<Contributions.SolveStatus> status) {}

  /// Replaces the cell role names shown when an element of this module's component is selected.
  ///
  /// @param names a map of overrides. Studio copies it and uses default names for omitted roles.
  /// @throws IllegalArgumentException if an override is blank
  default void cellRoleNames(java.util.Map<Viewport.CellRole, String> names) {}

  /// Installs or replaces this module's provider of reachable levels for drawing and picking.
  ///
  /// @param ranges the source Studio consults for the setting being edited
  /// @return a registration that removes this source if it is still installed
  default Registration levelRanges(Contributions.LevelRanges ranges) {
    return () -> {};
  }

  /// Installs or replaces this module's picture provider for element pickers. When more than one
  /// module pictures a setting, Studio asks the module of the component that declares the element's
  /// kind, and failing that the first in module order: a required module before the one that
  /// requires it, then by component id.
  ///
  /// @param pictures the source of tiles for the settings the module chooses to illustrate
  /// @return a registration that removes this source if it is still installed
  default Registration pictures(Contributions.ElementPictures pictures) {
    return () -> {};
  }

  /// Registers an action that opens Studio's Inspector drawing flow for a particular member when an
  /// element of an eligible kind is selected.
  ///
  /// @param tool the action, eligible element kinds and member to draw
  /// @return a registration that removes the action
  Registration shapeTool(Contributions.ShapeTool tool);

  /// Registers a viewport drawing tool and its action.
  ///
  /// @param tool the declaration of the component's published drawing tool to use
  /// @return a registration for requesting activation, observing finished drawings and removal
  Viewport.ToolRegistration tool(Viewport.Tool tool);

  /// Adds a viewport overlay. Studio reads the supplier on the EDT outside painting, coalesces
  /// refreshes and reuses the last snapshot between them. If the supplier fails or is too slow,
  /// Studio can keep the last snapshot marked out of date and offer to retry.
  ///
  /// Each overlay is a layer the builder can switch off in the key. Studio names the layer there
  /// from the ID, with hyphens and dots as spaces, so `work-limit` reads Work limit. The supplier
  /// is read the same whether the layer is on or off.
  ///
  /// @param id a unique module-local contribution ID
  /// @param overlay a supplier of prepared immutable snapshots. Return quickly without waiting or
  ///   reading files. Use an empty overlay to clear the geometry.
  /// @return a registration that removes the overlay and stops future reads
  Registration overlay(String id, Supplier<Viewport.Overlay> overlay);

  /// Draws what the source supplies on the shared profile chart: its lines, bands and markers. The
  /// chart shows in the preview's Profile view and in the profile panel. Closing the registration
  /// removes what the source drew and releases its listener.
  ///
  /// @param id a unique module-local contribution ID
  /// @param source the snapshot and change feed for this section
  /// @return a registration for removing this feed
  Registration profile(String id, ProfileSource source);

  /// Opens the shared Profile view if this module has registered a source. Call after a builder
  /// explicitly draws or requests a section.
  void showProfile();

  /// Includes the regular files beneath a component-owned directory in future checkpoints. Symbolic
  /// links within the tree cause checkpoint creation to fail. This registration controls checkpoint
  /// coverage only.
  ///
  /// @param directory a canonical site-relative path with no trailing slash, such as
  ///   `data/stores/earthworks` or `.ae/earthworks`. The `.ae/components` directory is excluded.
  /// @return a registration that removes this declaration from future checkpoints. Saved
  ///   checkpoints keep their original contents.
  /// @throws IllegalArgumentException if the path is outside the supported store locations or is
  ///   malformed
  Registration checkpointStore(String directory);

  /// {@return the site's read-only selection and its change notifications}
  Workspace.Selection selection();

  /// {@return live compile findings by element, independent of Problems filters and recorded plan
  /// results}
  Workspace.Findings findings();

  /// {@return access to the viewport camera and requests to move it}
  Workspace.Camera camera();

  /// {@return the site's read-only file and receipt services}
  SiteFiles siteFiles();

  /// {@return the service for starting and observing this component's published solvers}
  Jobs jobs();

  /// {@return the service for submitting guarded local file changes}
  ProposedEdits proposedEdits();

  /// {@return the current theme's color, typography and size lookups}
  Tokens tokens();

  /// Controls created here can be placed in any contributed Swing surface. Create and update them
  /// on the EDT.
  ///
  /// @return Studio's shared, theme-aware Inspector controls
  Controls controls();

  /// {@return the context-owned executor for background tasks with EDT completion callbacks}
  Background background();

  /// Releases contributed UI and subscriptions, requests cancellation of jobs and background tasks,
  /// and suppresses their later callbacks. Repeated close is harmless. Subsequent calls to obtain a
  /// service or add a contribution throw [IllegalStateException].
  @Override
  void close();
}
