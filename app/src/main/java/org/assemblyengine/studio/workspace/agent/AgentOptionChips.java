package org.assemblyengine.studio.workspace.agent;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.swing.JButton;
import javax.swing.JCheckBoxMenuItem;
import javax.swing.JComponent;
import javax.swing.JMenu;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.SwingConstants;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.Buttons;
import org.assemblyengine.studio.ui.Icons;
import org.assemblyengine.studio.ui.Prose;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.WrapRow;
import org.jspecify.annotations.Nullable;

/// One chip for each option the agent advertises, in the agent's order, each saying what is chosen
/// and opening its menu. The line that says why a change was refused is the dock's to place, since
/// the chips sit in its footer row, which has no room under them.
///
/// When the pane is narrower than `agent-narrow-width` only the first model option keeps its chip,
/// and the rest sit behind one button, "Thinking and mode", that opens a menu of submenus. An agent
/// that advertises nothing shows nothing.
final class AgentOptionChips extends StudioPanel {
  private static final String FOLD = "Thinking and mode";

  private final AgentOptions options;
  private final Map<String, JButton> chips = new LinkedHashMap<>();
  // A chip that does not fit moves to the next line, whole. Cutting chips down to fit one line left
  // "De…" and "Cla…" at the pane's narrowest width, which named nothing. Only a chip wider than
  // the whole row is cut, and its tooltip still says all of it.
  private final WrapRow strip = new WrapRow(StudioTheme.px("space-4"));
  private final JButton fold = Buttons.quiet(Icons.get("settings"), FOLD, Buttons.Height.COMPACT);
  private final Prose problem = Prose.small("", "danger-text");
  private boolean narrow;
  private List<String> shown = List.of();

  AgentOptionChips(AgentOptions options) {
    super(new BorderLayout());
    this.options = options;
    setOpaque(false);
    setName("agentOptions.chips");
    fold.setName("agentOptionsFold");
    fold.setFocusable(true);
    fold.addActionListener(event -> showFolded());
    problem.setName("agentOptionProblem");
    problem.setVisible(false);
    add(strip, BorderLayout.CENTER);
    refresh();
  }

  /// Tells the chips how wide the pane is, in pixels at 100% scale.
  void paneWidth(int width) {
    boolean now = width < StudioTheme.px("agent-narrow-width");
    if (now == narrow) return;
    narrow = now;
    refresh();
  }

  /// Says why a change was refused, or clears the line when `line` is empty.
  void problem(String line) {
    problem.setText(line);
    problem.getAccessibleContext().setAccessibleName(line);
    problem.setVisible(!line.isBlank());
    problem.revalidate();
    problem.repaint();
  }

  /// Shows what the options say now.
  void refresh() {
    var all = options.all();
    // A narrow pane keeps the first model option, and folds the rest.
    var model = narrow ? options.first("model").map(ConfigOption::id).orElse("") : null;
    var kept = new ArrayList<ConfigOption>();
    var folded = new ArrayList<ConfigOption>();
    for (var option : all) {
      if (model == null || option.id().equals(model)) kept.add(option);
      else folded.add(option);
    }
    if (!kept.stream().map(ConfigOption::id).toList().equals(shown)) rebuild(kept);
    for (var option : kept) describe(Objects.requireNonNull(chips.get(option.id())), option);
    fold.setVisible(!folded.isEmpty());
    strip.setVisible(!kept.isEmpty() || !folded.isEmpty());
    setVisible(!all.isEmpty());
    revalidate();
    repaint();
  }

  private void rebuild(List<ConfigOption> kept) {
    strip.removeAll();
    chips.clear();
    for (var option : kept) {
      // The words are the agent's, so they are set once the chip is made, never as its first text.
      var chip = AgentThread.agentButton(Buttons.secondary("", Buttons.Height.COMPACT), "");
      chip.setName("agentOptionChip:" + option.id());
      chip.setIcon(Icons.get("chevron-down", StudioTheme.px("icon-sm"), "text-secondary"));
      chip.setHorizontalTextPosition(SwingConstants.LEADING);
      chip.setIconTextGap(StudioTheme.px("space-4"));
      chip.addActionListener(event -> open(option.id()));
      chips.put(option.id(), chip);
      strip.add(chip);
    }
    strip.add(fold);
    shown = kept.stream().map(ConfigOption::id).toList();
  }

  private static void describe(JButton chip, ConfigOption option) {
    var label = AgentOptionRows.chipLabel(option);
    var name = AgentOptionRows.optionName(option);
    chip.setText(label);
    chip.setToolTipText(AgentText.tip(name + ": " + label));
    chip.getAccessibleContext().setAccessibleName(name + ": " + label);
    chip.getAccessibleContext().setAccessibleDescription("Choose " + name);
  }

  /// Opens the menu of an option, at its chip, or at the folded button when it has none.
  void open(String id) {
    var option = options.find(id);
    if (option.isEmpty()) return;
    var chip = chips.get(id);
    var anchor = chip != null && chip.isShowing() ? chip : fold;
    new AgentOptionMenu(
            option.get(), options.recent(id), options.agent(), value -> options.choose(id, value))
        .showAt(anchor);
  }

  private void showFolded() {
    foldedMenu().show(fold, 0, fold.getHeight());
  }

  /// The menu behind the folded button: one submenu for each option that has no chip. An option
  /// with a long list opens its own menu, which can filter, in place of a submenu that could not.
  /// It is made apart from showing it so a test can read it.
  JPopupMenu foldedMenu() {
    var menu = new JPopupMenu();
    menu.getAccessibleContext().setAccessibleName(FOLD);
    for (var option : options.all()) {
      if (chips.containsKey(option.id())) continue;
      var choices = AgentOptionRows.choices(option);
      var name = AgentOptionRows.optionName(option);
      if (choices.size() > AgentOptionRows.FILTER_AFTER) {
        var item = AgentThread.agentButton(new JMenuItem(), name + "…");
        item.addActionListener(event -> open(option.id()));
        menu.add(item);
        continue;
      }
      var submenu =
          AgentThread.agentButton(new JMenu(), name + ": " + AgentOptionRows.chipLabel(option));
      for (var choice : choices) {
        var row =
            new AgentOptionRows.Choice(
                choice, choice.value().equals(option.currentValue()), "", false);
        var item = AgentThread.agentButton(new JCheckBoxMenuItem(), row.label());
        item.setSelected(row.current());
        item.addActionListener(event -> options.choose(option.id(), choice.value()));
        submenu.add(item);
      }
      menu.add(submenu);
    }
    return menu;
  }

  /// How much room the chips take at a width: one line when it is wide enough, else as many lines
  /// as they wrap to.
  Dimension preferredSizeAt(int width) {
    return strip.isVisible() ? strip.preferredSizeAt(width) : new Dimension();
  }

  /// The chip of an option, or null when it has none.
  @Nullable JButton chip(String id) {
    return chips.get(id);
  }

  JButton foldButton() {
    return fold;
  }

  JComponent problemLine() {
    return problem;
  }
}
