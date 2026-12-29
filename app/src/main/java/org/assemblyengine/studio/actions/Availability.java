package org.assemblyengine.studio.actions;

import java.util.Objects;
import org.jspecify.annotations.Nullable;

/// Whether one action can run now, as every surface that offers it must answer.
///
/// A menu item, a button, a Find action row and a shortcut can all name the same action. Each asks
/// [#of(ActionContext, String)] when it shows the action, and dispatch asks again when the action
/// is invoked, because the site can change in between.
///
/// The cases say what a surface does with the action. [Hidden] leaves it out, because nothing the
/// person does in this site makes it useful. [Blocked] keeps it in place with its reason, because
/// something they can do, or wait for, makes it run.
public sealed interface Availability {
  Availability READY = new Ready();

  /// The action runs when invoked.
  record Ready() implements Availability {}

  /// The action has no use in this kind of site, or no longer exists.
  record Hidden(String reason) implements Availability {
    public Hidden {
      Objects.requireNonNull(reason, "reason");
    }
  }

  /// The action is useful here but cannot run yet.
  record Blocked(String reason) implements Availability {
    public Blocked {
      Objects.requireNonNull(reason, "reason");
    }
  }

  /// Answers for this window. The checks run from the most lasting cause to the most temporary, so
  /// a command that can never run here does not suggest a step that would not help.
  static Availability of(ActionContext context, String id) {
    var hidden = hidden(context, id);
    if (hidden != null) return explained(context, id, hidden);
    var reason = context.unavailableReason(id);
    return reason == null ? READY : new Blocked(reason);
  }

  /// A command left out of this kind of site can still be asked for, from a Find action row listed
  /// before the site changed or a button that names it. Its own reason says what would make it
  /// useful, such as opening a local site, which the general sentence does not, so dispatch reports
  /// that one. A retired action has no binding to ask.
  private static Hidden explained(ActionContext context, String id, Hidden hidden) {
    if (!Actions.has(id)) return hidden;
    var reason = context.unavailableReason(id);
    return reason == null ? hidden : new Hidden(reason);
  }

  /// Answers only whether a surface offers the action at all. A list of every action asks this
  /// first, so it does not work out a reason for a row it will leave out.
  ///
  /// @return why the action is left out, or null when surfaces offer it
  static @Nullable Hidden hidden(ActionContext context, String id) {
    if (!Actions.has(id) && !context.siteActions().has(id)) {
      return new Hidden("This action is no longer available.");
    }
    if (!Actions.visible(id, context.demo())) {
      return new Hidden("This command is not available in this site.");
    }
    return null;
  }

  /// Why the action cannot run, or null when it can.
  default @Nullable String reason() {
    return switch (this) {
      case Ready() -> null;
      case Hidden(var reason) -> reason;
      case Blocked(var reason) -> reason;
    };
  }
}
