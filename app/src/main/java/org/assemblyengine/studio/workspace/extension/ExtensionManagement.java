package org.assemblyengine.studio.workspace.extension;

import java.awt.Component;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import javax.swing.JComboBox;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.extensions.ExtensionSession;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.assemblyengine.studio.ui.FormLayout;
import org.assemblyengine.studio.ui.Messages;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.command.CommandDefaults;
import org.assemblyengine.studio.workspace.site.CommandBindings;
import org.assemblyengine.studio.workspace.site.WorkspaceProblems;
import org.jspecify.annotations.Nullable;

/// Disabling a loaded extension for the next time the site opens, and forgetting a saved decision
/// about one.
///
/// Saved permissions are read and changed off the event thread, and each answer comes back on it.
/// After [#close] every answer is dropped, so a closed site reports no failure, opens no dialog and
/// forgets nothing. An extension disabled here stays loaded until the site closes.
public final class ExtensionManagement {
  private static final String DISABLE = "extensions.disable";
  private static final String MANAGE = "extensions.manage";
  private static final String FORGET = "extensions.forget";

  private final Supplier<@Nullable ExtensionSession> session;
  private final StatusBar status;
  private final WorkspaceProblems problems;
  private final Component parent;
  private boolean closed;

  /// @param session the site's extension session, or null while it has none: a demo site, a window
  ///   with no preferences to keep decisions in, or one that has not finished opening
  /// @param problems reports a failed read or change, with Details and Retry
  /// @param parent the component the choice and confirmation dialogs open over
  public ExtensionManagement(
      Supplier<@Nullable ExtensionSession> session,
      StatusBar status,
      WorkspaceProblems problems,
      Component parent) {
    this.session = session;
    this.status = status;
    this.problems = problems;
    this.parent = parent;
  }

  public void bind(CommandBindings commands) {
    commands.bind(
        "extensions.retry",
        () -> opened().retry(),
        () ->
            session.get() != null && session.get().canRetry()
                ? null
                : "There’s no extension check to retry.");
    commands.bind(
        DISABLE,
        this::disable,
        () ->
            session.get() == null || session.get().loadedModules().isEmpty()
                ? "No loaded Studio extensions in this site."
                : null);
    commands.bind(
        MANAGE,
        this::manage,
        () ->
            session.get() == null
                ? "Open a local site with Studio settings available to change extension permissions."
                : null);
  }

  /// Drops every answer still on its way.
  public void close() {
    closed = true;
  }

  /// Asks the builder to confirm forgetting the saved permission for one extension file. Cancel is
  /// the default, since forgetting cannot be undone from here.
  static DialogScaffold forgetDialog(String name, String fingerprint, Runnable forget) {
    return WorkspaceProblems.dialog(
        DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
        "Forget the saved permission for " + name + "?",
        "Studio will ask before loading this file the next time you open a site that uses it. "
            + "Open sites keep their current extensions.",
        fingerprint,
        MANAGE,
        "Forget decision",
        forget);
  }

  private void disable() {
    var modules = opened().loadedModules();
    if (modules.isEmpty()) return;
    var names = modules.stream().map(ExtensionSession.LoadedModule::name).toList();
    var labels =
        modules.stream().map(module -> label(module.name(), module.fingerprint(), names)).toList();
    int index =
        pick(
            "Disable extension",
            "Which extension should Studio disable for next time? It stays loaded until this site closes.",
            "Extension",
            labels,
            "Disable extension");
    if (index >= 0) disable(modules.get(index));
  }

  private void disable(ExtensionSession.LoadedModule module) {
    whenAnswered(
        opened().disable(module.fingerprint()),
        (unused, failure) -> {
          if (failure == null) {
            status.clearProblem(DISABLE);
            status.message(
                "Studio won’t load this file for "
                    + module.name()
                    + " the next time you open the site.");
          } else {
            problems.report(
                DISABLE,
                "Disable extension",
                "Studio couldn’t disable " + module.name() + ".",
                failure,
                () -> disable(module));
          }
        });
  }

  private void manage() {
    whenAnswered(
        opened().rememberedDecisions(),
        (decisions, failure) -> {
          if (failure != null) {
            problems.report(
                MANAGE,
                "Manage extensions",
                "Studio couldn’t load saved extension permissions.",
                failure,
                this::manage);
            return;
          }
          status.clearProblem(MANAGE);
          if (decisions.isEmpty()) {
            Messages.inform(parent, "Manage extensions", "No remembered extension decisions.");
            return;
          }
          chooseDecisionToForget(decisions);
        });
  }

  private void chooseDecisionToForget(List<ExtensionSession.RememberedDecision> decisions) {
    var names = decisions.stream().map(ExtensionSession.RememberedDecision::name).toList();
    var labels =
        decisions.stream()
            .map(decision ->
                label(decision.name(), decision.fingerprint(), names) + " · " + state(decision))
            .toList();
    int index =
        pick(
            "Manage extensions",
            "Which saved permission do you want to open? It applies to this exact file in every site.",
            "Saved permission",
            labels,
            "Continue");
    if (index < 0) return;
    var selected = decisions.get(index);
    forgetDialog(
            selected.name(),
            selected.fingerprint(),
            () -> {
              // The site can close while the confirmation is open.
              if (!closed) forget(selected);
            })
        .showModal(parent, "Forget extension decision");
  }

  private void forget(ExtensionSession.RememberedDecision decision) {
    whenAnswered(
        opened().forgetDecision(decision.fingerprint()),
        (unused, failure) -> {
          if (failure == null) {
            status.clearProblem(FORGET);
            status.message(
                "Studio will ask before loading "
                    + decision.name()
                    + " the next time you open a site that uses it.");
          } else {
            problems.report(
                FORGET,
                "Forget extension decision",
                "Studio couldn’t forget the saved permission for " + decision.name() + ".",
                failure,
                () -> forget(decision));
          }
        });
  }

  /// The commands are off while the site has no session, and a site keeps the one it gets.
  private ExtensionSession opened() {
    return Objects.requireNonNull(session.get());
  }

  /// Every answer passes through here, so one check drops all of them after [#close].
  private <T> void whenAnswered(
      CompletableFuture<T> answer, BiConsumer<T, @Nullable Throwable> then) {
    answer.whenCompleteAsync(
        (value, failure) -> {
          if (!closed) then.accept(value, failure);
        },
        SwingUtilities::invokeLater);
  }

  /// One of several items, chosen from a list. [Messages] asks for text or a button, not an item.
  ///
  /// @return the selected index, or -1 when the builder cancelled
  private int pick(
      String title, String message, String label, List<String> items, String confirmLabel) {
    var scaffold = new DialogScaffold(DialogScaffold.Width.WIDE, DialogScaffold.Risk.ORDINARY);
    var choices = new JComboBox<>(items.toArray(String[]::new));
    choices.setName("workspaceChoice");
    scaffold.heading(message).body(FormLayout.form().field(label, choices));
    scaffold.closeLabel("Cancel");
    var picked = new int[] {-1};
    scaffold
        .primary(confirmLabel)
        .addActionListener(event -> {
          picked[0] = choices.getSelectedIndex();
          scaffold.dismiss();
        });
    scaffold.showModal(parent, title);
    return picked[0];
  }

  /// The extension's name, with a short fingerprint when another in `names` has the same name.
  private static String label(String name, String fingerprint, List<String> names) {
    return names.indexOf(name) == names.lastIndexOf(name)
        ? name
        : name + " · " + CommandDefaults.shortId(fingerprint);
  }

  private static String state(ExtensionSession.RememberedDecision decision) {
    if (decision.allowed()) {
      return decision.loaded() ? "Loaded in this site" : "Allowed, not loaded in this site";
    }
    return decision.loaded() ? "Disabled for next time; still loaded in this site" : "Not allowed";
  }
}
