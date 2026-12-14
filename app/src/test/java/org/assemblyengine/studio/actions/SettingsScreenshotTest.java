package org.assemblyengine.studio.actions;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.cli.Engine;
import org.assemblyengine.studio.cli.EngineCheck;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.DialogScaffold;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The Settings window in every theme: each page, and the Engine page in each state it can be in.
/// Each shot is laid out at the window's own size, painted, and checked to hold every button whole.
class SettingsScreenshotTest {
  private static final Engine ENGINE =
      new Engine(Path.of("/opt/example/assembly/runtime-49eb097c0/ae"));
  private static final Engine FOUND =
      new Engine(Path.of("/opt/example/Assembly Studio/runtimes/runtime-05669b400/ae"));

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyPageAndEngineState(Theme theme) throws Exception {
    shoot(
        "r9-settings-general",
        theme,
        new Choice(null),
        SettingsDialog.Page.GENERAL,
        panel -> {
          var checkbox = checkbox(panel);
          assertTrue(checkbox.isSelected());
          checkbox.doClick(0);
          assertEquals(false, checkbox.isSelected());
          checkbox.doClick(0);
          assertTrue(checkbox.isSelected());
        });
    shoot("settings-appearance", theme, new Choice(null), SettingsDialog.Page.APPEARANCE);
    shoot("settings-agent", theme, new Choice(null), SettingsDialog.Page.AGENT);

    var ready = new Choice(ENGINE);
    ready.result =
        new EngineCheck.Result(true, "Build 49eb097c0, local integration build", null, null, null);
    shoot("settings-engine-ready", theme, ready, SettingsDialog.Page.ENGINE);

    // The path of the integration runtime is wider than the page: it wraps after a separator.
    var long_ =
        new Choice(
            new Engine(
                Path.of("/opt/example/assembly-studio/integration/runtimes/runtime-49eb097c0/ae")));
    long_.result = ready.result;
    shoot("settings-engine-long-path", theme, long_, SettingsDialog.Page.ENGINE);
    long_.override = true;
    long_.installed = Optional.of(FOUND);
    shoot(
        "r13-settings-engine-default",
        theme,
        long_,
        SettingsDialog.Page.ENGINE,
        panel -> {
          var reset = button(panel, "engineSettingsUseDefault");
          assertTrue(reset.isVisible());
          assertEquals("language.use-default-engine", reset.getClientProperty("studio.actionId"));
          assertEquals("Use default engine", reset.getText());
        });

    var found = new Choice(ENGINE);
    found.result = ready.result;
    found.installed = Optional.of(FOUND);
    shoot("settings-engine-found", theme, found, SettingsDialog.Page.ENGINE);

    var problem = new Choice(ENGINE);
    problem.result =
        new EngineCheck.Result(
            false,
            null,
            "The program stopped with an error when Studio asked it for help.",
            "Choose the ae program of an installed engine.",
            "Exit code 127\n/opt/example/assembly/runtime-49eb097c0/jdk/bin/java: No such file or directory");
    problem.installed = Optional.of(FOUND);
    shoot("settings-engine-problem", theme, problem, SettingsDialog.Page.ENGINE);

    var checking = new Choice(ENGINE);
    checking.hold = true;
    shoot("settings-engine-checking", theme, checking, SettingsDialog.Page.ENGINE);

    shoot("settings-engine-none", theme, new Choice(null), SettingsDialog.Page.ENGINE);

    var refused = new Choice(ENGINE);
    refused.result = ready.result;
    shoot(
        "settings-engine-refused",
        theme,
        refused,
        SettingsDialog.Page.ENGINE,
        page -> {
          refused.refusal = "There is no ae file in /home/example/Downloads.";
          page.engine().picker((owner, start) -> Optional.of(Path.of("/home/example/Downloads")));
          button(page, "engineSettingsChoose").doClick();
        });
  }

  private static void shoot(String name, Theme theme, Choice choice, SettingsDialog.Page page)
      throws Exception {
    shoot(name, theme, choice, page, panel -> {});
  }

  private static void shoot(
      String name,
      Theme theme,
      Choice choice,
      SettingsDialog.Page page,
      Consumer<SettingsDialog.SettingsPanel> after)
      throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var panel = SettingsDialog.createPanel(new Context(), choice, () -> null);
      panel.select(page);
      panel.addNotify();
      try {
        var size = panel.getPreferredSize();
        panel.setSize(size);
        layout(panel);
        after.accept(panel);
        panel.setSize(panel.getPreferredSize());
        layout(panel);
        layout(panel);
        assertEquals(DialogScaffold.Width.WIDE.pixels(), panel.getWidth());
        for (var button : buttons(panel)) {
          if (!visible(button, panel)) continue;
          var at = SwingUtilities.convertRectangle(button.getParent(), button.getBounds(), panel);
          assertTrue(
              new java.awt.Rectangle(panel.getSize()).contains(at),
              name + ": " + button.getText() + " is cut off at " + at);
          assertTrue(
              button.getWidth() >= button.getPreferredSize().width,
              name + ": " + button.getText() + " is narrower than it needs");
        }
        paint(panel, name + "-" + theme.id());
      } finally {
        panel.removeNotify();
      }
    });
  }

  private static JButton button(Container root, String name) {
    for (var child : root.getComponents()) {
      if (child instanceof JButton button && name.equals(button.getName())) return button;
      if (child instanceof Container nested) {
        var found = button(nested, name);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static javax.swing.JCheckBox checkbox(Container root) {
    for (var child : root.getComponents()) {
      if (child instanceof javax.swing.JCheckBox check
          && "reopenSitesAtStartup".equals(check.getName())) return check;
      if (child instanceof Container nested) {
        var found = checkbox(nested);
        if (found != null) return found;
      }
    }
    return null;
  }

  private static boolean visible(Component component, Component root) {
    for (var current = component;
        current != null && current != root.getParent();
        current = current.getParent()) {
      if (!current.isVisible()) return false;
    }
    return true;
  }

  private static java.util.List<JButton> buttons(Container root) {
    var found = new java.util.ArrayList<JButton>();
    for (var child : root.getComponents()) {
      if (child instanceof JButton button) found.add(button);
      if (child instanceof Container nested) found.addAll(buttons(nested));
    }
    return found;
  }

  private static void layout(Component component) {
    if (component instanceof Container container) {
      container.doLayout();
      for (var child : container.getComponents()) layout(child);
    }
  }

  private static void paint(DialogScaffold scaffold, String name) {
    try {
      var image =
          new BufferedImage(scaffold.getWidth(), scaffold.getHeight(), BufferedImage.TYPE_INT_ARGB);
      var graphics = image.createGraphics();
      scaffold.printAll(graphics);
      graphics.dispose();
      var output = Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
      Files.createDirectories(output);
      ImageIO.write(image, "png", output.resolve(name + ".png").toFile());
    } catch (IOException failure) {
      throw new AssertionError(failure);
    }
  }

  /// An engine choice with a fixed answer to its check, so the page shows a state without running a
  /// program.
  private static final class Choice implements EngineChoice {
    Engine current;
    boolean hold;
    boolean override;
    String refusal;
    EngineCheck.Result result;
    Optional<Engine> installed = Optional.empty();

    Choice(Engine current) {
      this.current = current;
    }

    @Override
    public Optional<Engine> current() {
      return Optional.ofNullable(current);
    }

    @Override
    public boolean searching() {
      return false;
    }

    @Override
    public boolean hasEngineOverride() {
      return override;
    }

    @Override
    public void findInstalled(Consumer<Optional<Engine>> done) {
      done.accept(installed);
    }

    @Override
    public void use(Engine engine) {
      current = engine;
    }

    @Override
    public void usePath(Path picked, Consumer<Optional<String>> done) {
      done.accept(Optional.ofNullable(refusal));
    }

    @Override
    public void check(Engine engine, Consumer<EngineCheck.Result> done) {
      if (!hold) done.accept(result);
    }

    @Override
    public Optional<String> saveProblem() {
      return Optional.empty();
    }

    @Override
    public boolean retrySave() {
      return false;
    }

    @Override
    public Runnable onChange(Runnable listener) {
      return () -> {};
    }
  }

  private static final class Context implements ActionContext {
    private boolean reopen = true;

    @Override
    public boolean isActionSelected(String id) {
      return id.equals("app.reopen-sites") && reopen;
    }

    @Override
    public void run(String id) {
      if (id.equals("app.reopen-sites")) reopen = !reopen;
    }

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
