package org.assemblyengine.studio.workspace.extension;

import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.actions.SiteActions;
import org.assemblyengine.studio.actions.StudioAction;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.jspecify.annotations.Nullable;

/// Solve options: the menu of commands the selected solve offers beside Solve, such as undoing its
/// last result.
///
/// An open menu borrows one set of options. It stays open only while the workflow still offers that
/// same set, which it replaces whenever the solve, the selection or a command's registration
/// changes, and while the menu's words are unchanged. A choice runs only if its set is still the
/// one on offer, checked again after each step that can run an extension's code, so a choice made
/// from a stale menu never runs.
public final class SolveOptions {
  /// The toolbar's menu, which the window builds after the commands are bound.
  public interface Menu {
    /// Whether the toolbar that shows the menu has been built.
    boolean ready();

    /// Opens the menu with `actions`, which stays open while `current` holds.
    void show(List<StudioAction> actions, BooleanSupplier current, Consumer<StudioAction> choose);
  }

  private final Supplier<ElementSolveWorkflow.@Nullable Options> offered;
  private final Supplier<@Nullable String> missing;
  private final Menu menu;
  private final SiteActions actions;
  private final Consumer<String> studioCommand;
  private final Runnable commandStarting;

  /// @param offered the options the selected solve offers now, or null. A different object means a
  ///   different solve or different commands, even when it looks the same.
  /// @param missing why the selected solve offers no options
  /// @param actions the site's extension actions, which run a module's option
  /// @param studioCommand runs one of Studio's own commands as a menu item does
  /// @param commandStarting tells the window a command is about to run
  public SolveOptions(
      Supplier<ElementSolveWorkflow.@Nullable Options> offered,
      Supplier<@Nullable String> missing,
      Menu menu,
      SiteActions actions,
      Consumer<String> studioCommand,
      Runnable commandStarting) {
    this.offered = offered;
    this.missing = missing;
    this.menu = menu;
    this.actions = actions;
    this.studioCommand = studioCommand;
    this.commandStarting = commandStarting;
  }

  public void bind(CommandBindings commands) {
    commands.bind("solve.options", this::show, this::unavailableReason);
  }

  @Nullable String unavailableReason() {
    if (!menu.ready()) return "This workspace is still opening.";
    // A registered command can still explain its own refusal in the menu.
    return offered.get() != null ? null : missing.get();
  }

  void show() {
    var options = offered.get();
    if (options != null)
      menu.show(
          options.actions(), () -> options == offered.get(), action -> choose(options, action));
  }

  private void choose(ElementSolveWorkflow.Options options, StudioAction action) {
    if (options != offered.get()) return;
    String id = action.id();
    if (Actions.has(id)) {
      studioCommand.accept(id);
      return;
    }
    commandStarting.run();
    if (options != offered.get()) return;
    var invoke = actions.availableInvocation(id);
    // An extension's availability callback can change selection or replace a registration.
    if (options == offered.get()) invoke.ifPresent(Runnable::run);
  }
}
