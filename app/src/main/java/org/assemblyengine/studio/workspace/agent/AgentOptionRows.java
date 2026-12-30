package org.assemblyengine.studio.workspace.agent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigChoice;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.agent.AgentSaid;

/// The rows of the menu for one option, as a function of what is typed and which groups are open.
///
/// An agent can offer hundreds of choices, so the choices are grouped once and a list of rows is a
/// single pass over them. No component is made here: the menu shows what this says.
final class AgentOptionRows {
  /// Choices past which a menu offers a filter and a Recent section. Fewer fit in the window at a
  /// glance.
  static final int FILTER_AFTER = 12;

  /// Choices the Recent section holds, however many were chosen lately.
  static final int RECENT = 3;

  /// One line of the menu.
  sealed interface Row permits Heading, Group, Choice {}

  /// A line that names the rows below it. It cannot be chosen.
  record Heading(String text) implements Row {}

  /// A group of choices, closed or open. Choosing it opens or closes it.
  record Group(String name, int count, boolean open) implements Row {}

  /// One choice.
  ///
  /// @param place where the choice is, shown beside it when a filter has taken it out of its group,
  ///   or empty
  /// @param indented whether it sits in an open group
  record Choice(ConfigChoice choice, boolean current, String place, boolean indented)
      implements Row {
    /// What the choice is called: the agent's name for it, or its value when it gave none.
    String label() {
      return choice.name().isBlank() ? AgentSaid.code(choice.value()) : choice.name().code();
    }
  }

  /// The choices of an option, apart into the ones in no group and the groups, in the agent's
  /// order.
  ///
  /// @param loose the choices in no group
  /// @param groups the groups by name, each with its choices
  /// @param byValue the name of the group each choice value is in
  record Grouping(
      List<ConfigChoice> loose,
      Map<String, List<ConfigChoice>> groups,
      Map<String, String> byValue) {
    /// The group a choice is in, or an empty string.
    String groupOf(ConfigChoice choice) {
      return byValue.getOrDefault(choice.value(), "");
    }
  }

  private AgentOptionRows() {}

  /// The choices an option offers. One that is on or off offers those two words.
  static List<ConfigChoice> choices(ConfigOption option) {
    if (!option.isBoolean()) return option.choices();
    return List.of(
        new ConfigChoice("true", AgentSaid.of("On"), AgentSaid.nothing(), AgentSaid.nothing()),
        new ConfigChoice("false", AgentSaid.of("Off"), AgentSaid.nothing(), AgentSaid.nothing()));
  }

  /// Groups the choices. The names the agent gave to groups are used when it gave any. Otherwise
  /// values of the form `provider/model` are grouped by what comes before the slash, when there are
  /// at least two of those. Anything else is one flat list.
  static Grouping group(List<ConfigChoice> choices) {
    boolean named = choices.stream().anyMatch(choice -> !choice.group().isBlank());
    if (!named && prefixes(choices) < 2)
      return new Grouping(List.copyOf(choices), Map.of(), Map.of());
    var loose = new ArrayList<ConfigChoice>();
    var groups = new LinkedHashMap<String, List<ConfigChoice>>();
    var byValue = new LinkedHashMap<String, String>();
    for (var choice : choices) {
      var name = named ? choice.group().code() : prefix(choice.value());
      if (name.isBlank()) {
        loose.add(choice);
      } else {
        groups.computeIfAbsent(name, key -> new ArrayList<>()).add(choice);
        byValue.put(choice.value(), name);
      }
    }
    return new Grouping(loose, groups, byValue);
  }

  /// What an option is called: the agent's name for it, or its id when it gave none.
  static String optionName(ConfigOption option) {
    return option.name().isBlank() ? AgentSaid.code(option.id()) : option.name().code();
  }

  /// What a chip says: the choice in force, or for an option that is on or off, its name and
  /// whether it is on.
  static String chipLabel(ConfigOption option) {
    if (option.isBoolean())
      return optionName(option) + ": " + (option.currentValue().equals("true") ? "On" : "Off");
    return choices(option).stream()
        .filter(choice -> choice.value().equals(option.currentValue()))
        .findFirst()
        .map(choice -> new Choice(choice, true, "", false).label())
        .orElseGet(() ->
            option.currentValue().isEmpty()
                ? optionName(option)
                : AgentSaid.code(option.currentValue()));
  }

  /// What a line in the conversation calls the choice in force: the chip's label, with the value
  /// after it when another choice the agent offers has the same name. A line that said a model
  /// changed from one name to the same name would tell the builder nothing.
  static String distinctLabel(ConfigOption option) {
    var label = chipLabel(option);
    if (option.isBoolean()) return label;
    boolean shared =
        choices(option).stream()
            .anyMatch(choice ->
                !choice.value().equals(option.currentValue())
                    && new Choice(choice, false, "", false).label().equals(label));
    return shared ? label + " (" + AgentSaid.code(option.currentValue()) + ")" : label;
  }

  private static int prefixes(List<ConfigChoice> choices) {
    var distinct = new HashSet<String>();
    for (var choice : choices) {
      var prefix = prefix(choice.value());
      if (!prefix.isEmpty()) distinct.add(prefix);
      if (distinct.size() > 1) break;
    }
    return distinct.size();
  }

  /// What comes before the first slash of a value, as text that is safe to show, or empty.
  private static String prefix(String value) {
    int slash = value.indexOf('/');
    return slash <= 0 ? "" : AgentSaid.code(value.substring(0, slash));
  }

  /// The rows to show.
  ///
  /// With a filter, the choices it matches in a flat list that says where each one is. Without one:
  /// the recent choices when the option is long, then the choices that are in no group, then each
  /// group, with its choices when it is in `open`.
  static List<Row> rows(
      ConfigOption option,
      Grouping grouping,
      List<String> recent,
      String filter,
      Set<String> open) {
    var rows = new ArrayList<Row>();
    if (!filter.isBlank()) {
      matches(option, grouping, filter.strip().toLowerCase(Locale.ROOT), rows);
      return distinct(rows, grouping);
    }
    var all = choices(option);
    var recents = all.size() > FILTER_AFTER ? recentChoices(all, recent) : List.<ConfigChoice>of();
    if (!recents.isEmpty()) {
      rows.add(new Heading("Recent"));
      for (var choice : recents) rows.add(choice(option, choice, "", false));
      rows.add(new Heading("All"));
    }
    for (var choice : grouping.loose()) rows.add(choice(option, choice, "", false));
    for (var group : grouping.groups().entrySet()) {
      boolean opened = open.contains(group.getKey());
      rows.add(new Group(group.getKey(), group.getValue().size(), opened));
      if (opened) for (var choice : group.getValue()) rows.add(choice(option, choice, "", true));
    }
    return distinct(rows, grouping);
  }

  /// Gives choices that would read alike their value beside them. An agent may offer the same name
  /// for several values, such as a model and a dated snapshot of it, and two rows that look the
  /// same cannot be told apart. In an open group the group's own prefix is left off the value,
  /// since the group already says it. Values are distinct, so the rows then are too.
  private static List<Row> distinct(List<Row> rows, Grouping grouping) {
    // The same choice may be listed twice, under Recent and in its open group, which is no clash.
    var values = new HashMap<String, Set<String>>();
    for (var row : rows)
      if (row instanceof Choice choice)
        values.computeIfAbsent(look(choice), key -> new HashSet<>()).add(choice.choice().value());
    var shown = new ArrayList<Row>(rows.size());
    for (var row : rows) {
      if (row instanceof Choice choice
          && Objects.requireNonNull(values.get(look(choice))).size() > 1) {
        var value = choice.choice().value();
        var group = grouping.groupOf(choice.choice());
        var id =
            choice.indented() && !group.isEmpty() && value.startsWith(group + "/")
                ? value.substring(group.length() + 1)
                : value;
        shown.add(
            new Choice(choice.choice(), choice.current(), AgentSaid.code(id), choice.indented()));
      } else {
        shown.add(row);
      }
    }
    return shown;
  }

  /// What a row reads as: its label and where it is.
  private static String look(Choice choice) {
    return choice.label() + "\n" + choice.place();
  }

  private static void matches(
      ConfigOption option, Grouping grouping, String filter, List<Row> rows) {
    for (var choice : choices(option)) {
      var row = choice(option, choice, grouping.groupOf(choice), false);
      if (row.label().toLowerCase(Locale.ROOT).contains(filter)
          || choice.value().toLowerCase(Locale.ROOT).contains(filter)
          || row.place().toLowerCase(Locale.ROOT).contains(filter)) rows.add(row);
    }
  }

  private static Choice choice(
      ConfigOption option, ConfigChoice choice, String place, boolean indented) {
    return new Choice(choice, choice.value().equals(option.currentValue()), place, indented);
  }

  private static List<ConfigChoice> recentChoices(List<ConfigChoice> all, List<String> recent) {
    var found = new ArrayList<ConfigChoice>();
    for (var value : recent) {
      if (found.size() == RECENT) break;
      all.stream().filter(choice -> choice.value().equals(value)).findFirst().ifPresent(found::add);
    }
    return found;
  }

  /// The group that holds the choice in force, so a menu that opens shows it.
  static String groupOfCurrent(ConfigOption option, Grouping grouping) {
    return grouping.byValue().getOrDefault(option.currentValue(), "");
  }
}
