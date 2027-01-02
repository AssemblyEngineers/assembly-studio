package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentClient;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.agent.AgentProtocol.Refusal;
import org.assemblyengine.studio.agent.AgentProtocol.Session;
import org.assemblyengine.studio.agent.AgentSaid;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.jspecify.annotations.Nullable;

/// The options the agent advertises for the open session, as the pane shows them: its model, its
/// thinking level and its mode.
///
/// A change is shown at once and sent to the agent. If the agent refuses it, the value the agent
/// has in force comes back with a line that says why. What the agent answers for a session that has
/// since ended is ignored. Owned by the event thread.
final class AgentOptions {
  private static final String MODE = "mode";
  private final Supplier<@Nullable StudioPreferences> preferences;
  private final Runnable changed;
  private final Consumer<String> problem;
  private final Consumer<String> overridden;
  private Supplier<@Nullable String> held = () -> null;
  private final Map<String, Long> latest = new HashMap<>();
  // The values Studio chose this session that the agent took, by option, until the agent moves
  // off one on its own. An agent may switch models mid-turn (a fallback when a quota runs out),
  // and the chip must not change from the builder's choice to another without a word.
  private final Map<String, String> taken = new HashMap<>();
  // Options whose newest choice the agent has not answered yet.
  private final Set<String> waiting = new HashSet<>();
  // How many choices of each option are out, older ones included.
  private final Map<String, Integer> unanswered = new HashMap<>();
  // Replies can come back in another order than the choices were sent. Both are by option, and
  // hold the number of a choice: the latest one the agent answered without a refusal, and the one
  // whose reply last said the value in force.
  private final Map<String, Long> answeredUpTo = new HashMap<>();
  private final Map<String, Long> saidBy = new HashMap<>();
  // The value the agent last said each option has. What is shown runs ahead of it while a choice
  // is on its way, so a refused choice goes back to this and not to what was shown before it.
  private final Map<String, String> inForce = new HashMap<>();
  private @Nullable AgentClient client;
  private @Nullable Session session;
  private String agent = "";
  private String memory = "";
  private List<ConfigOption> options = List.of();
  private long sent;
  private long applied;
  // How many updates the agent has sent, so a reply can tell whether one came after it was asked.
  private long updates;
  // Whether the builder answered a request of the agent's in the current turn.
  private boolean answered;

  /// @param preferences where the builder's choices are remembered, which may answer null when
  ///   there are none to keep, and is asked when a choice is made or a session starts
  /// @param changed runs after the options or a value of one of them changes
  /// @param problem takes the one line to show when a change was refused, or an empty line to clear
  ///   it
  AgentOptions(
      Supplier<@Nullable StudioPreferences> preferences,
      Runnable changed,
      Consumer<String> problem) {
    this(preferences, changed, problem, says -> {});
  }

  /// @param overridden takes the line to keep in the conversation when the agent answers a choice
  ///   with another value, or later replaces a value Studio chose with one of its own
  AgentOptions(
      Supplier<@Nullable StudioPreferences> preferences,
      Runnable changed,
      Consumer<String> problem,
      Consumer<String> overridden) {
    this.preferences = preferences;
    this.changed = changed;
    this.problem = problem;
    this.overridden = overridden;
  }

  /// Starts on a session's options. The last value the builder chose for an option is chosen again
  /// when the agent still offers it and has another one in force, so a new session does not start
  /// over with the agent's default model.
  ///
  /// The mode is the exception: it is never remembered and never chosen again. A mode such as
  /// accepting edits lets the agent change files without asking Studio, so it must not come back in
  /// a later session or on another site that the builder did not choose it for.
  ///
  /// @param agentName the agent as Studio names it, for what is shown
  /// @param memoryKey what remembered choices are kept under: the agent's resolved command. The
  ///   name is not enough, since every custom command is named alike, and agents that offer
  ///   different models would share choices.
  void open(AgentClient opened, Session created, String agentName, String memoryKey) {
    client = opened;
    session = created;
    agent = agentName;
    memory = memoryKey;
    options = created.options();
    latest.clear();
    taken.clear();
    waiting.clear();
    forgetReplies();
    confirm(options);
    problem.accept("");
    changed.run();
    var saved = preferences.get();
    if (saved == null) return;
    for (var option : List.copyOf(options)) {
      if (!keptForLater(option)) continue;
      var remembered = saved.agentChoices(memory, option.id()).stream().findFirst();
      if (remembered.isPresent()
          && !remembered.get().equals(option.currentValue())
          && offered(option, remembered.get())) send(option, remembered.get(), false);
    }
  }

  /// Forgets the session, so nothing the agent still says about it is taken.
  void close() {
    client = null;
    session = null;
    options = List.of();
    latest.clear();
    taken.clear();
    waiting.clear();
    forgetReplies();
    problem.accept("");
    changed.run();
  }

  private void forgetReplies() {
    unanswered.clear();
    answeredUpTo.clear();
    saidBy.clear();
    inForce.clear();
  }

  boolean isOpen() {
    return session != null;
  }

  /// The agent's name, as Studio names it.
  String agent() {
    return agent;
  }

  List<ConfigOption> all() {
    return options;
  }

  Optional<ConfigOption> find(String id) {
    return find(options, id);
  }

  /// The first option of a category, in the agent's order.
  Optional<ConfigOption> first(String category) {
    return options.stream().filter(option -> option.category().equals(category)).findFirst();
  }

  /// The values the builder chose lately for an option, newest first. A mode has none.
  List<String> recent(String id) {
    var saved = preferences.get();
    if (saved == null || find(id).filter(AgentOptions::keptForLater).isEmpty()) return List.of();
    return saved.agentChoices(memory, id);
  }

  /// Whether a choice for the option is kept for later sessions. Every session starts in the manual
  /// mode Studio sets, and the builder may change it there.
  private static boolean keptForLater(ConfigOption option) {
    return !option.category().equals(MODE);
  }

  /// The builder sent a new message, so a request they answer from here on is of this turn.
  void turnStarted() {
    answered = false;
  }

  /// The builder answered one of the agent's requests in this turn. An agent may change an option
  /// because of the answer: an approved plan takes it out of the plan mode.
  void requestAnswered() {
    answered = true;
  }

  /// The agent changed its options. They replace what is shown, and a value Studio chose that the
  /// agent has since replaced is said once.
  ///
  /// An option with a choice still on its way keeps showing that choice. The update may have left
  /// the agent before the choice reached it, and the reply to the choice says what the agent made
  /// of it. Showing the update's value would put back the value the builder just changed.
  void replace(List<ConfigOption> updated) {
    updates++;
    confirm(updated);
    var shown = new ArrayList<ConfigOption>(updated.size());
    for (var option : updated) {
      var asked = pending(option.id()) ? find(option.id()) : Optional.<ConfigOption>empty();
      shown.add(asked.map(choice -> option.with(choice.currentValue())).orElse(option));
    }
    options = List.copyOf(shown);
    changed.run();
    sayOverrides();
  }

  /// Says once each value Studio chose and the agent took that the agent has since replaced. The
  /// line says the agent did it on its own only when the builder answered none of its requests this
  /// turn, since an answer can be what moved it.
  private void sayOverrides() {
    for (var option : options) {
      var chosen = taken.get(option.id());
      // A choice still on its way to the agent settles on its own reply. So does an older one,
      // which the agent may have taken without its reply being in yet.
      if (chosen == null
          || unanswered.getOrDefault(option.id(), 0) > 0
          || chosen.equals(option.currentValue())) continue;
      taken.remove(option.id());
      overridden.accept(
          agent
              + " changed "
              + AgentOptionRows.optionName(option)
              + " from "
              + AgentOptionRows.distinctLabel(option.with(chosen))
              + " to "
              + AgentOptionRows.distinctLabel(option)
              + (answered
                  ? " after you answered its request."
                  : " on its own. Studio didn’t ask for this change."));
    }
  }

  private void confirm(List<ConfigOption> said) {
    for (var option : said) inForce.put(option.id(), option.currentValue());
  }

  private boolean pending(String id) {
    return waiting.contains(id);
  }

  /// Whether a choice Studio sent has not been answered yet.
  boolean waiting() {
    return !waiting.isEmpty();
  }

  /// Why the first option of a category cannot be chosen now, or null.
  @Nullable String unavailableReason(String category) {
    if (session == null) return "Connect an agent first.";
    if (first(category).isPresent()) return null;
    return "This agent offers no " + noun(category) + " choice.";
  }

  private static String noun(String category) {
    return switch (category) {
      case "thought_level" -> "thinking";
      default -> category.replace('_', ' ');
    };
  }

  /// Sets why no choice goes to the agent now, or null.
  void holdWhile(Supplier<@Nullable String> reason) {
    held = reason;
  }

  /// Chooses a value for an option. The builder's choice is remembered once the agent has taken it.
  void choose(String id, String value) {
    var option = find(id);
    if (session == null || option.isEmpty() || option.get().currentValue().equals(value)) return;
    var waiting = held.get();
    if (waiting != null) problem.accept(waiting);
    else send(option.get(), value, true);
  }

  private static boolean offered(ConfigOption option, String value) {
    return AgentOptionRows.choices(option).stream()
        .anyMatch(choice -> choice.value().equals(value));
  }

  /// A change that was sent, as it stood when it was sent.
  ///
  /// @param updates how many updates from the agent had been taken by then
  private record Change(
      @Nullable Session target,
      ConfigOption option,
      String value,
      long number,
      boolean remember,
      long updates) {}

  private void send(ConfigOption option, String value, boolean remember) {
    var change = new Change(session, option, value, ++sent, remember, updates);
    latest.put(option.id(), change.number());
    waiting.add(option.id());
    unanswered.merge(option.id(), 1, Integer::sum);
    show(option.id(), value);
    problem.accept("");
    try {
      Objects.requireNonNull(client)
          .setConfigOption(Objects.requireNonNull(change.target()), option.id(), value)
          .whenComplete(
              (all, failure) -> SwingUtilities.invokeLater(() -> settle(change, all, failure)));
    } catch (RuntimeException superseded) {
      settle(change, null, superseded);
    }
  }

  private void settle(
      Change change, @Nullable List<ConfigOption> all, @Nullable Throwable failure) {
    // The session may have ended, or been replaced, while the agent thought about it.
    if (session != change.target()) return;
    var option = change.option();
    boolean newest = Objects.requireNonNull(latest.get(option.id())) == change.number();
    if (newest) waiting.remove(option.id());
    unanswered.merge(option.id(), -1, Integer::sum);
    if (failure == null) {
      // A reply without a failure lists the options; one that does not is a failure.
      accept(change, Objects.requireNonNull(all), newest);
      return;
    }
    // A newer choice still out is the one to show, whatever became of this one.
    if (pending(option.id())) return;
    show(option.id(), inForce.getOrDefault(option.id(), option.currentValue()));
    // An older refusal is not said: the builder has chosen again since.
    if (newest)
      problem.accept(
          "Studio couldn’t change "
              + (option.name().isBlank() ? AgentSaid.code(option.id()) : option.name().code())
              + ": "
              + why(failure));
    // An update taken while a choice was on its way may have moved off a value Studio chose
    // earlier, which only now comes on show.
    sayOverrides();
  }

  /// Takes the agent's answer to a choice it did not fail.
  private void accept(Change change, List<ConfigOption> all, boolean newest) {
    var id = change.option().id();
    // A value the agent answered with another one was refused, so it is not one to restore.
    boolean refused = newest && !took(change, all);
    // An older choice the agent took is still one Studio asked for, unless a later one has been
    // answered already.
    if (!newest
        && change.number() > answeredUpTo.getOrDefault(id, 0L)
        && find(all, id).map(reply -> reply.currentValue().equals(change.value())).orElse(true))
      taken.put(id, change.value());
    answeredUpTo.merge(id, change.number(), Math::max);
    // Only the latest list holds. The reply and an update from the agent reach the event thread by
    // different paths, so a reply that was sent before an update that has been taken since is
    // older than that update and must not put its list back. Its value for the option it answers
    // still holds: updates taken while the choice was on its way kept the choice on show rather
    // than their value.
    if (change.number() > applied && change.updates() == updates) {
      applied = change.number();
      options = List.copyOf(all);
      confirm(options);
      for (var option : options) saidBy.put(option.id(), change.number());
      changed.run();
    } else {
      find(all, id)
          .filter(reply -> change.number() > saidBy.getOrDefault(id, 0L))
          .ifPresent(reply -> {
            inForce.put(id, reply.currentValue());
            saidBy.put(id, change.number());
          });
      if (!pending(id)) show(id, inForce.getOrDefault(id, change.value()));
    }
    // An update taken since an older choice was sent may have moved off a value that was held back
    // while the choice was out. [#took] does the same for the newest choice.
    if (!newest && change.updates() != updates) sayOverrides();
    var saved = preferences.get();
    if (change.remember() && !refused && saved != null && keptForLater(change.option()))
      saved.rememberAgentChoice(memory, id, change.value());
  }

  /// The agent answered a choice without an error. Its reply lists every option as it then stood,
  /// and one that answers with another value than the one asked for refused it without saying so,
  /// which is said here. An update taken since the choice was sent may already have moved off it,
  /// which `replace` would have said had the reply been in by then.
  ///
  /// @return whether the agent took the value it was asked for
  private boolean took(Change change, List<ConfigOption> all) {
    var id = change.option().id();
    var answered = find(all, id);
    if (answered.isPresent() && !answered.get().currentValue().equals(change.value())) {
      taken.remove(id);
      overridden.accept(
          agent
              + " kept "
              + AgentOptionRows.optionName(answered.get())
              + " at "
              + AgentOptionRows.distinctLabel(answered.get())
              + " when Studio asked for "
              + AgentOptionRows.distinctLabel(answered.get().with(change.value()))
              + ".");
      return false;
    }
    taken.put(id, change.value());
    if (change.updates() != updates) sayOverrides();
    return true;
  }

  private static Optional<ConfigOption> find(List<ConfigOption> all, String id) {
    return all.stream().filter(option -> option.id().equals(id)).findFirst();
  }

  private static String why(Throwable failure) {
    var cause =
        failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null
            ? failure.getCause()
            : failure;
    var reason = cause instanceof Refusal refusal ? refusal.reason() : Optional.<AgentSaid>empty();
    return reason.map(said -> said.codeLine(120)).orElse("the agent did not accept it.");
  }

  private void show(String id, String value) {
    var shown = new ArrayList<ConfigOption>();
    for (var option : options) shown.add(option.id().equals(id) ? option.with(value) : option);
    options = shown;
    changed.run();
  }
}
