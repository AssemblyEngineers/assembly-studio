package org.assemblyengine.studio.workspace.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.agent.AgentProtocol;
import org.assemblyengine.studio.agent.AgentProtocol.ConfigOption;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Choice;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Group;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Heading;
import org.assemblyengine.studio.workspace.agent.AgentOptionRows.Row;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AgentOptionMenuTest {
  private static List<ConfigOption> omp() throws Exception {
    try (var input =
        AgentOptionMenuTest.class.getResourceAsStream(
            "/org/assemblyengine/studio/agent/omp-config-options.json")) {
      return AgentProtocol.configOptions(
          Json.parse(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
    }
  }

  private static ConfigOption select(String id, String category, String current, Object... values) {
    var options = new ArrayList<Object>();
    for (var value : values) {
      if (value instanceof Map<?, ?>) options.add(value);
      else options.add(Map.of("value", value.toString(), "name", value.toString().toUpperCase()));
    }
    return AgentProtocol.configOptions(
            List.of(
                Map.of(
                    "id",
                    id,
                    "name",
                    id,
                    "category",
                    category,
                    "type",
                    "select",
                    "currentValue",
                    current,
                    "options",
                    options)))
        .getFirst();
  }

  private static List<String> labels(List<Row> rows) {
    return rows.stream()
        .map(row ->
            switch (row) {
              case Heading heading -> "# " + heading.text();
              case Group group -> (group.open() ? "v " : "> ") + group.name() + " " + group.count();
              case Choice choice -> (choice.indented() ? "  " : "") + choice.label();
            })
        .toList();
  }

  private static AgentOptionMenu menu(ConfigOption option, List<String> recent, List<String> chosen)
      throws Exception {
    var made = new AgentOptionMenu[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      made[0] = new AgentOptionMenu(option, recent, "omp", chosen::add);
    });
    return made[0];
  }

  @Test
  void aLongListGroupsByProviderAndOpensOnlyTheGroupOfTheChoiceInForce() throws Exception {
    var model = omp().get(1);
    var grouping = AgentOptionRows.group(model.choices());
    assertEquals(
        List.of("anthropic", "google", "openrouter", "zai"),
        List.copyOf(grouping.groups().keySet()));
    assertEquals(List.of(), grouping.loose());
    var menu = menu(model, List.of(), new ArrayList<>());
    var rows = labels(menu.rows());
    assertEquals(
        List.of("v anthropic 7", "> google 7", "> openrouter 8", "> zai 4"),
        rows.stream().filter(row -> row.startsWith("v ") || row.startsWith("> ")).toList(),
        "the groups are closed, with their counts, but the one the current choice is in");
    assertEquals(7 + 4, rows.size());
    var selected = (Choice) menu.list().getSelectedValue();
    assertTrue(selected.current());
    assertEquals("Claude Opus 5.5", selected.label());
  }

  @Test
  void theGroupingRuleIsTheAgentsNamesThenSlashPrefixesThenAFlatList() {
    var named =
        select(
            "m",
            "model",
            "a/1",
            Map.of("group", "One", "options", List.of(Map.of("value", "a/1", "name", "A1"))),
            Map.of("group", "Two", "options", List.of(Map.of("value", "a/2", "name", "A2"))),
            Map.of("value", "free", "name", "Free"));
    var byName = AgentOptionRows.group(named.choices());
    assertEquals(
        List.of("One", "Two"), List.copyOf(byName.groups().keySet()), "names win over prefixes");
    assertEquals(1, byName.loose().size(), "a choice in no group stays outside them");

    var onePrefix = select("m", "model", "a/1", "a/1", "a/2", "a/3");
    assertEquals(
        Map.of(),
        AgentOptionRows.group(onePrefix.choices()).groups(),
        "one prefix is no reason to group");
    var noSlash = select("m", "model", "x", "x", "y", "z");
    assertEquals(3, AgentOptionRows.group(noSlash.choices()).loose().size());
    var two = select("m", "model", "a/1", "a/1", "b/1", "plain");
    var grouping = AgentOptionRows.group(two.choices());
    assertEquals(List.of("a", "b"), List.copyOf(grouping.groups().keySet()));
    assertEquals(List.of("plain"), grouping.loose().stream().map(c -> c.value()).toList());
  }

  /// omp offers a model and its dated snapshot under one name in one provider, which read alike.
  @Test
  void choicesThatShareANameShowTheirValueSoTheyCanBeToldApart() {
    var option =
        select(
            "model",
            "model",
            "anthropic/claude-haiku-4-5",
            Map.of("value", "anthropic/claude-haiku-4-5", "name", "Claude Haiku 4.5"),
            Map.of("value", "anthropic/claude-haiku-4-5-20251001", "name", "Claude Haiku 4.5"),
            Map.of("value", "anthropic/claude-opus-5-5", "name", "Claude Opus 5.5"),
            Map.of("value", "openrouter/anthropic/claude-haiku-4.5", "name", "Claude Haiku 4.5"));
    var grouping = AgentOptionRows.group(option.choices());
    var open = AgentOptionRows.rows(option, grouping, List.of(), "", java.util.Set.of("anthropic"));
    assertEquals(
        List.of("Claude Haiku 4.5", "claude-haiku-4-5"), shown(open.get(1)), "in its group");
    assertEquals(List.of("Claude Haiku 4.5", "claude-haiku-4-5-20251001"), shown(open.get(2)));
    assertEquals(List.of("Claude Opus 5.5", ""), shown(open.get(3)), "a name of its own is enough");
    // A filter says each choice's provider, which tells the third Haiku apart without its value.
    var found = AgentOptionRows.rows(option, grouping, List.of(), "haiku", java.util.Set.of());
    assertEquals(
        List.of(
            List.of("Claude Haiku 4.5", "anthropic/claude-haiku-4-5"),
            List.of("Claude Haiku 4.5", "anthropic/claude-haiku-4-5-20251001"),
            List.of("Claude Haiku 4.5", "openrouter")),
        found.stream().map(AgentOptionMenuTest::shown).toList());
  }

  private static List<String> shown(Row row) {
    var choice = (Choice) row;
    return List.of(choice.label(), choice.place());
  }

  @Test
  void aListOfTwelveOrFewerHasNoFilterAndLongerHasOneWithTheRealCount() throws Exception {
    var thinking = menu(omp().get(2), List.of(), new ArrayList<>());
    assertNull(thinking.filter());
    var model = menu(omp().get(1), List.of(), new ArrayList<>());
    var filter = model.filter();
    assertEquals("Filter 26 models…", filter.getClientProperty("JTextField.placeholderText"));
    var other =
        select(
            "o",
            "",
            "v0",
            java.util.stream.IntStream.range(0, 13).mapToObj(i -> "v" + i).toArray());
    assertEquals(
        "Filter 13 choices…",
        menu(other, List.of(), new ArrayList<>())
            .filter()
            .getClientProperty("JTextField.placeholderText"));
  }

  @Test
  void typingFiltersAFlatListThatSaysWhereEachChoiceIs() throws Exception {
    var menu = menu(omp().get(1), List.of(), new ArrayList<>());
    SwingUtilities.invokeAndWait(() -> menu.filter().setText("gemini-2.5"));
    var rows = menu.rows();
    assertEquals(
        List.of("Gemini 2.5 Pro", "Gemini 2.5 Flash", "Gemini 2.5 Flash Lite"), labels(rows));
    assertEquals("google", ((Choice) rows.getFirst()).place());
    SwingUtilities.invokeAndWait(() -> menu.filter().setText("openrouter"));
    assertEquals(8, menu.rows().size(), "a provider name finds its models");
    SwingUtilities.invokeAndWait(() -> menu.filter().setText("no such model"));
    assertEquals(List.of(), menu.rows());
    SwingUtilities.invokeAndWait(() -> menu.filter().setText(""));
    assertEquals(11, menu.rows().size(), "clearing it brings the groups back");
  }

  @Test
  void recentChoicesLeadForALongListUpToThreeAndOnlyIfStillOffered() throws Exception {
    var recent =
        List.of(
            "zai/glm-5",
            "gone/model",
            "google/gemini-3-pro",
            "anthropic/claude-haiku-4-5",
            "zai/glm-4.6");
    var menu = menu(omp().get(1), recent, new ArrayList<>());
    var rows = labels(menu.rows());
    assertEquals(
        List.of("# Recent", "GLM 5", "Gemini 3 Pro", "Claude Haiku 4.5", "# All"),
        rows.subList(0, 5));
    var short_ = menu(omp().get(2), List.of("high"), new ArrayList<>());
    assertTrue(labels(short_.rows()).stream().noneMatch(row -> row.startsWith("# ")));
  }

  @Test
  void aListOfHundredsFiltersAndGroupsQuicklyAndScrolls() throws Exception {
    var values = new ArrayList<Object>();
    for (int at = 0; at < 2_000; at++) values.add("p" + (at % 10) + "/m" + at);
    var big = select("m", "model", "p0/m0", values.toArray());
    var menu = menu(big, List.of(), new ArrayList<>());
    long start = System.nanoTime();
    for (var text : List.of("m1", "m19", "p3/m", "zzz", ""))
      SwingUtilities.invokeAndWait(() -> menu.filter().setText(text));
    assertTrue(
        (System.nanoTime() - start) / 1_000_000 < 2_000, "five keystrokes over 2,000 choices");
    assertEquals(10 + 200, menu.rows().size(), "ten providers, and the first one open");
    assertTrue(menu.content().getPreferredSize().height < 20 * StudioTheme.px("row-height"));
  }

  @Test
  void arrowsSkipHeadingsReturnChoosesAndAGroupOpensInPlace() throws Exception {
    var chosen = new ArrayList<String>();
    var recent = List.of("zai/glm-5", "google/gemini-3-pro");
    var menu = menu(omp().get(1), recent, chosen);
    var keys = menu.filter();
    SwingUtilities.invokeAndWait(() -> {
      // Opens on the choice in force, below the Recent section.
      assertEquals("Claude Opus 5.5", ((Choice) menu.list().getSelectedValue()).label());
      press(keys, "UP");
      press(keys, "UP");
      press(keys, "UP");
      assertEquals(
          "GLM 5", ((Choice) menu.list().getSelectedValue()).label(), "no heading is selected");
      press(keys, "UP");
      assertEquals("GLM 5", ((Choice) menu.list().getSelectedValue()).label(), "the top stops");
      press(keys, "DOWN");
      assertEquals("Gemini 3 Pro", ((Choice) menu.list().getSelectedValue()).label());
      press(keys, "ENTER");
    });
    assertEquals(List.of("google/gemini-3-pro"), chosen);
    SwingUtilities.invokeAndWait(() -> {
      var rows = menu.rows();
      int google =
          rows.indexOf(
              rows.stream()
                  .filter(r -> r instanceof Group g && g.name().equals("google"))
                  .findFirst()
                  .orElseThrow());
      menu.list().setSelectedIndex(google);
      press(keys, "ENTER");
      assertTrue(((Group) menu.rows().get(google)).open());
      assertEquals(google, menu.list().getSelectedIndex(), "the group stays under the cursor");
      assertEquals(chosen.size(), 1, "opening a group chooses nothing");
      press(keys, "ENTER");
      assertTrue(!((Group) menu.rows().get(google)).open());
    });
  }

  @Test
  void aShortListTakesTheKeysInItsList() throws Exception {
    var chosen = new ArrayList<String>();
    var menu = menu(omp().get(2), List.of(), chosen);
    assertEquals("Medium", ((Choice) menu.list().getSelectedValue()).label());
    SwingUtilities.invokeAndWait(() -> {
      press(menu.list(), "DOWN");
      press(menu.list(), "ENTER");
    });
    assertEquals(List.of("high"), chosen);
    assertTrue(menu.list().isFocusable());
  }

  @Test
  void anOnOffOptionOffersOnAndOff() throws Exception {
    var toggle =
        AgentProtocol.configOptions(
                List.of(
                    Map.of(
                        "id",
                        "extended",
                        "name",
                        "Extended",
                        "type",
                        "boolean",
                        "currentValue",
                        true)))
            .getFirst();
    var menu = menu(toggle, List.of(), new ArrayList<>());
    assertEquals(List.of("On", "Off"), labels(menu.rows()));
    assertEquals("Extended: On", AgentOptionRows.chipLabel(toggle));
    assertEquals("On", ((Choice) menu.list().getSelectedValue()).label());
  }

  @Test
  void theFootnoteNamesTheAgentThroughTheSafeMode() throws Exception {
    var menu = menu(omp().get(2), List.of(), new ArrayList<>());
    var footer = (JLabel) find(menu.content(), "agentOptionFooter");
    assertEquals("Offered by omp. Applies from the next message.", footer.getText());
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void paintsTheMenuInEveryTheme(Theme theme) throws Exception {
    var menu = new AgentOptionMenu[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      try {
        menu[0] =
            new AgentOptionMenu(
                omp().get(1), List.of("zai/glm-5", "google/gemini-3-pro"), "omp", value -> {});
      } catch (Exception failure) {
        throw new AssertionError(failure);
      }
      var content = menu[0].content();
      content.setSize(StudioTheme.px("agent-option-menu-width"), content.getPreferredSize().height);
      layout(content);
      var image =
          new BufferedImage(content.getWidth(), content.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var g = image.createGraphics();
      g.setColor(StudioTheme.color("surface-raised"));
      g.fillRect(0, 0, image.getWidth(), image.getHeight());
      content.printAll(g);
      g.dispose();
      try {
        var out = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
        Files.createDirectories(out);
        ImageIO.write(
            image, "png", out.resolve("agent-option-menu-" + theme.id() + ".png").toFile());
      } catch (IOException failure) {
        throw new AssertionError(failure);
      }
      assertTrue(image.getRGB(10, 10) != Color.TRANSLUCENT);
    });
  }

  private static void layout(java.awt.Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void press(JComponent target, String key) {
    var name =
        target.getInputMap(JComponent.WHEN_FOCUSED).get(javax.swing.KeyStroke.getKeyStroke(key));
    assertTrue(name != null, key + " is bound");
    target.getActionMap().get(name).actionPerformed(new ActionEvent(target, 0, ""));
  }

  private static JComponent find(Container root, String name) {
    for (var child : root.getComponents()) {
      if (name.equals(child.getName())) return (JComponent) child;
      if (child instanceof Container nested && find(nested, name) instanceof JComponent found)
        return found;
    }
    return null;
  }

  @Test
  void theFilterIsATextFieldTheKeysCanReach() throws Exception {
    var menu = menu(omp().get(1), List.of(), new ArrayList<>());
    assertInstanceOf(JTextField.class, menu.filter());
    assertTrue(!menu.list().isFocusable(), "the filter holds the keys, so Tab has one stop");
  }
}
