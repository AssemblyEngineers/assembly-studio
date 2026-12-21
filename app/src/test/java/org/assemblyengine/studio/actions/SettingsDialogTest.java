package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.awt.Component;
import java.awt.Container;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

final class SettingsDialogTest {
  @BeforeEach
  void installTheme() throws Exception {
    SwingUtilities.invokeAndWait(() -> StudioTheme.install(Theme.DARK));
  }

  @Test
  void themeChoiceRunsTheRegisteredActionAndResyncsEveryChoice() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new TestContext();
      var panel = SettingsDialog.createPanel(context);
      assertNotNull(Actions.get("view.theme-light"));

      button(panel, "view.theme-light").doClick();

      assertEquals("view.theme-light", context.lastAction);
      assertEquals(Theme.LIGHT, StudioTheme.current());
      assertSelected(panel, Theme.LIGHT);
    });
  }

  @Test
  void unavailableThemeActionKeepsTheActualSelection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new TestContext();
      context.unavailable = "Theme changes are unavailable";
      var panel = SettingsDialog.createPanel(context);

      var refused = button(panel, "view.theme-light");
      assertFalse(refused.isEnabled());
      assertEquals(context.unavailable, refused.getToolTipText());
      refused.doClick();

      assertEquals(Theme.DARK, StudioTheme.current());
      assertSelected(panel, Theme.DARK);
    });
  }

  @Test
  void refusalAfterPanelCreationRestoresTheActualSelection() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new TestContext();
      var panel = SettingsDialog.createPanel(context);
      context.unavailable = "Theme changes are unavailable";
      button(panel, "view.theme-light").doClick();
      assertEquals(null, context.lastAction);
      assertSelected(panel, Theme.DARK);
    });
  }

  @Test
  void themeListenerTracksOnlyWhilePanelIsDisplayable() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = SettingsDialog.createPanel(new TestContext());
      panel.addNotify();
      try {
        StudioTheme.switchTo(Theme.LIGHT);
        assertSelected(panel, Theme.LIGHT);

        panel.removeNotify();
        StudioTheme.switchTo(Theme.HIGH_CONTRAST);
        assertSelected(panel, Theme.LIGHT);

        panel.addNotify();
        assertSelected(panel, Theme.HIGH_CONTRAST);
      } finally {
        panel.removeNotify();
      }
    });
  }

  @Test
  void visibleSettingsRefreshTheLiveAgentValue() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new TestContext();
      var agent = new AtomicReference<String>();
      var panel = SettingsDialog.createPanel(context, EngineChoice.none(), agent::get);
      var agentValue = label(panel, "agent.configure.value");
      assertEquals("No agent configured", agentValue.getText());
      panel.addNotify();
      try {
        agent.set("/tools/agent");
        context.availabilityChanged.run();
        assertEquals("/tools/agent", agentValue.getToolTipText());
      } finally {
        panel.removeNotify();
      }
      assertEquals(null, context.availabilityChanged);
    });
  }

  @Test
  void theWindowListsItsPagesAndShowsOneAtATime() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = SettingsDialog.createPanel(new TestContext());
      var pages = list(panel);
      assertEquals(
          java.util.List.of("General", "Appearance", "Engine", "Agent"),
          java.util.Arrays.stream(SettingsDialog.Page.values())
              .map(SettingsDialog.Page::label)
              .toList());
      assertEquals(4, pages.getModel().getSize());
      assertEquals(SettingsDialog.Page.APPEARANCE, pages.getSelectedValue());
      assertPageShowing(panel, "Appearance");

      pages.setSelectedValue(SettingsDialog.Page.ENGINE, false);
      assertPageShowing(panel, "Engine");
      pages.setSelectedValue(SettingsDialog.Page.GENERAL, false);
      assertPageShowing(panel, "General");
    });
  }

  @Test
  void theArrowKeysMoveBetweenPagesThroughTheListsOwnBinding() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = SettingsDialog.createPanel(new TestContext());
      var pages = list(panel);
      var down = pages.getActionMap().get("selectNextRow");
      down.actionPerformed(new java.awt.event.ActionEvent(pages, 0, "selectNextRow"));
      assertEquals(SettingsDialog.Page.ENGINE, pages.getSelectedValue());
      assertPageShowing(panel, "Engine");
      down.actionPerformed(new java.awt.event.ActionEvent(pages, 0, "selectNextRow"));
      assertPageShowing(panel, "Agent");
    });
  }

  @Test
  void engineSettingsOpensOnTheEnginePage() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel =
          SettingsDialog.createPanel(
              new TestContext(), EngineChoice.none(), () -> null, SettingsDialog.Page.ENGINE);
      assertEquals(SettingsDialog.Page.ENGINE, list(panel).getSelectedValue());
      assertPageShowing(panel, "Engine");
    });
  }

  @Test
  void appearanceAndAgentRowsRunTheirRegisteredActions() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var context = new TestContext();
      var panel = SettingsDialog.createPanel(context);
      findSettingsAction(panel, "help.keymap").doClick();
      assertEquals("help.keymap", context.lastAction);
      findSettingsAction(panel, "agent.configure").doClick();
      assertEquals("agent.configure", context.lastAction);
    });
  }

  /// The card has no title bar, so its heading names it and the sentence that said what it is for
  /// stays as quiet text under it.
  @Test
  void theHeadingNamesSettingsAndTheSentenceStaysUnderIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = SettingsDialog.createPanel(new TestContext());
      assertEquals("Settings", panel.headingText());
      assertEquals(
          StudioTheme.font("ui-heading"), find(panel, Component.class, "dialogHeading").getFont());
      assertEquals("Choose how Studio looks and which tools it runs.", panel.introText().getText());
      assertEquals(StudioTheme.color("text-secondary"), panel.introText().getForeground());
    });
  }

  /// Settings is drawn like the workspace: the window on the base surface, the page list and the
  /// page as region cards on it, and every setting inside a quiet group card on its page, with an
  /// unset engine refusal and save problem taking no room in the Engine page's group.
  @Test
  void settingsSitInGroupCardsOnRegionCardsOnTheBase() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var panel = SettingsDialog.createPanel(new TestContext());
      assertEquals(StudioTheme.color("surface-base"), panel.getBackground());
      var pages = list(panel);
      assertNotNull(
          SwingUtilities.getAncestorOfClass(org.assemblyengine.studio.ui.PaneCard.class, pages));
      for (var name :
          new String[] {
            "reopenSitesAtStartup",
            "showCommandsInConfirmations",
            "view.theme-dark",
            "reduceMotion",
            "help.keymap.value",
            "agent.configure.value",
            "engineSettingsPath"
          }) {
        var control = find(panel, Component.class, name);
        assertNotNull(control, name);
        var group =
            SwingUtilities.getAncestorOfClass(
                org.assemblyengine.studio.ui.InspectorGroup.class, control);
        assertNotNull(group, name + " is not in a group card");
        assertNotNull(
            SwingUtilities.getAncestorOfClass(org.assemblyengine.studio.ui.PaneCard.class, group),
            name + "'s group is not on the page's card");
      }
      assertFalse(find(panel, Component.class, "engineSettingsRefusal").isVisible());
      assertFalse(
          find(panel, Component.class, "engineSettingsSaveProblem").getParent().isVisible());
    });
  }

  private static javax.swing.JList<SettingsDialog.Page> list(Container panel) {
    return find(panel, javax.swing.JList.class, "settingsPages");
  }

  /// Only the named page is visible: the others are in the card layout but hidden.
  private static void assertPageShowing(Container panel, String shown) {
    for (var page : SettingsDialog.Page.values()) {
      var column = find(panel, javax.swing.JPanel.class, "settingsPage" + page.label());
      assertEquals(page.label().equals(shown), column.isVisible(), page.label());
    }
  }

  @SuppressWarnings("unchecked")
  private static <T extends Component> T find(Container root, Class<?> type, String name) {
    for (var child : root.getComponents()) {
      if (type.isInstance(child) && name.equals(child.getName())) return (T) child;
      if (child instanceof Container nested) {
        T found = find(nested, type, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JButton findSettingsAction(Container panel, String id) {
    for (var child : panel.getComponents()) {
      if (child instanceof JButton button
          && id.equals(button.getClientProperty("studio.actionId"))) {
        return button;
      }
      if (child instanceof Container nested) {
        var found = findSettingsAction(nested, id);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static JLabel label(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JLabel label && name.equals(label.getName())) return label;
      if (child instanceof Container nested) {
        var found = label(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static void assertSelected(Container panel, Theme expected) {
    for (var theme : Theme.values()) {
      assertEquals(theme == expected, button(panel, "view.theme-" + theme.id()).isSelected());
    }
  }

  private static JRadioButton button(Container root, String name) {
    if (root instanceof JRadioButton button && name.equals(button.getName())) return button;
    for (var child : root.getComponents()) {
      if (child instanceof Container container) {
        var found = findButton(container, name);
        if (found != null) return found;
      }
    }
    throw new AssertionError("Missing theme choice " + name);
  }

  private static JRadioButton findButton(Container root, String name) {
    if (root instanceof JRadioButton button && name.equals(button.getName())) return button;
    for (Component child : root.getComponents()) {
      if (child instanceof Container container) {
        var found = findButton(container, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static final class TestContext implements ActionContext {
    private String unavailable;
    private String lastAction;
    private Runnable availabilityChanged;
    private boolean demo;

    @Override
    public boolean demo() {
      return demo;
    }

    @Override
    public void run(String id) {
      lastAction = id;
      if (id.startsWith("view.theme-")) {
        StudioTheme.switchTo(Theme.byId(id.substring("view.theme-".length())));
      }
    }

    @Override
    public Runnable onAvailabilityChanged(Runnable listener) {
      availabilityChanged = listener;
      return () -> availabilityChanged = null;
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}

    @Override
    public String unavailableReason(String id) {
      return id.equals("view.theme-light") ? unavailable : null;
    }
  }
}
