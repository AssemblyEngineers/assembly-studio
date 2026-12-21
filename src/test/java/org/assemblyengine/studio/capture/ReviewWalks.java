package org.assemblyengine.studio.capture;

import java.awt.Component;
import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.demo.DemoSite;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.WorkspaceFrame;

/// Priya's terrain walk and Sam's review walk.
final class ReviewWalks {
  private static final Pattern EARTHWORKS_DIGEST =
      Pattern.compile("\"earthworks\"\\s*:\\s*\"sha256:([0-9a-f]{64})\"");

  private ReviewWalks() {}

  /// Priya grades terrain with the Earthworks tools. The walk uses a copy of the generated
  /// Earthworks fixture and the pinned Engine runtime named by the environment, read only. Without
  /// them it records that it could not run rather than walking a stand-in.
  static void priya(Walkthroughs walks, WalkFocus focus) throws Exception {
    var fixture = System.getenv("AE_EARTHWORKS_FIXTURE");
    var runtime = System.getenv("AE_TEST_RUNTIME");
    var folder = walks.output("walkthrough", "priya");
    if (fixture == null || runtime == null) {
      Files.createDirectories(folder);
      Files.writeString(
          folder.resolve("steps.txt"),
          "Skipped: AE_EARTHWORKS_FIXTURE and AE_TEST_RUNTIME are not set.\n");
      return;
    }
    var preferences = walks.preferences();
    var site = walks.copy(Path.of(fixture), "earthworks");
    preferences.setEnginePath(Path.of(runtime, "ae").toAbsolutePath());
    preferences.setSiteTrust(site, true);
    allowEarthworks(site, preferences);
    JFrame frame =
        CaptureStage.ask(() ->
            new WorkspaceFrame(
                DemoSite.openLocal(site),
                path -> {},
                StudioTheme::switchTo,
                null,
                null,
                preferences));
    var stage = walks.workspace(frame);
    var walk = new Walk(folder, focus, stage);
    try {
      walk.step(
          "workspace",
          () -> stage.await("the Earthworks tools", () -> toolButton(walk, "Area") != null));
      priyaDraws(walk);
    } finally {
      Walkthroughs.close(frame);
    }
  }

  private static void priyaDraws(Walk walk) throws Exception {
    walk.step(
        "tool-palette",
        () -> {
          var select = walk.first(AbstractButton.class, b -> "Select".equals(b.getText()));
          if (select == null) throw new IllegalStateException("No Select tool is showing.");
          var palette = CaptureStage.ask(select::getParent);
          for (var tool : walk.all(AbstractButton.class, b -> b.getParent() == palette))
            walk.note(
                "  "
                    + where(tool)
                    + ": "
                    + tool.getName()
                    + " \""
                    + label(tool)
                    + "\" "
                    + (tool.isEnabled() ? "enabled" : "disabled")
                    + " tip="
                    + tool.getToolTipText());
        });
    walk.step(
        "pick-area",
        () -> {
          var area = toolButton(walk, "Area");
          walk.note("  picked from " + where(area));
          walk.click(area);
          walk.stage().await("the drawing guide", () -> guide(walk) != null);
          walk.note("  guide: " + guide(walk).getText().replace('\n', ' '));
        });
    walk.step(
        "canvas-click",
        () -> {
          var target =
              walk.first(JComponent.class, c -> c.getClass().getSimpleName().equals("View3dPane"));
          if (target == null) throw new IllegalStateException("No preview is showing.");
          var size = Walk.centre(target);
          walk.click(target, new Point(size.x - 60, size.y - 40));
          var guide = guide(walk);
          walk.note("  guide: " + (guide == null ? "gone" : guide.getText().replace('\n', ' ')));
        });
    walk.step("coordinate-entry", () -> walk.shortcutOrAction("tools.draw"));
    walk.step("cancel", () -> walk.key("ESCAPE"));
    walk.step(
        "cancel-checked",
        () -> {
          var guide = guide(walk);
          walk.note("  after Escape the guide is " + (guide == null ? "gone" : "still open"));
          if (guide != null) walk.action("tools.cancel");
        });
    walk.step("select", () -> walk.shortcutOrAction("tools.select"));
  }

  /// A tool's button in the floating palette over the preview, found by its label, since the
  /// palette names its buttons differently from the Explore rows.
  private static AbstractButton toolButton(Walk walk, String label) throws Exception {
    return walk.first(
        AbstractButton.class,
        button ->
            label.equals(button.getText())
                && button.isEnabled()
                && !"explore".equals(button.getName()));
  }

  /// Whether a window opens within two seconds of a command, which a dialog does on its next turn.
  private static boolean opensWindow(Walk walk) throws Exception {
    for (int tries = 0; tries < 20; tries++) {
      if (walk.newestWindow() != null) return true;
      Thread.sleep(100);
    }
    return false;
  }

  /// The text the status bar shows now, which holds a command's refusal for a few seconds.
  private static String statusText(Walk walk) throws Exception {
    var lines = new ArrayList<String>();
    for (var label :
        walk.all(
            JLabel.class,
            label -> SwingUtilities.getAncestorOfClass(StatusBar.class, label) != null))
      if (label.getText() != null && !label.getText().isBlank()) lines.add(label.getText());
    return lines.isEmpty() ? "nothing" : String.join(" | ", lines);
  }

  private static JTextArea guide(Walk walk) throws Exception {
    return walk.first(JTextArea.class, text -> "drawingGuide".equals(text.getName()));
  }

  /// The surface a button lives on, named by its nearest named ancestor.
  private static String where(Component button) throws Exception {
    return CaptureStage.ask(() -> {
      for (var parent = button.getParent(); parent != null; parent = parent.getParent())
        if (parent.getName() != null) return parent.getName();
      return "unnamed";
    });
  }

  private static String label(AbstractButton button) {
    var text = button.getText();
    return text == null || text.isBlank() ? String.valueOf(button.getToolTipText()) : text;
  }

  private static void allowEarthworks(Path site, StudioPreferences preferences) throws Exception {
    var lock = Files.readString(site.resolve("ae.lock"));
    var digest = EARTHWORKS_DIGEST.matcher(lock);
    if (!digest.find()) throw new IllegalStateException("ae.lock names no Earthworks digest.");
    var consent = Files.createDirectories(preferences.directory().resolve("extension-consent"));
    Files.writeString(consent.resolve(digest.group(1) + ".decision"), "allowed\n");
  }

  /// Sam reviews a plan and its receipts on the railway sample, then checks that the commands that
  /// change a world say what they will do and wait for a yes. The walk never says yes.
  static void sam(Walkthroughs walks, WalkFocus focus) throws Exception {
    var preferences = walks.preferences();
    var site = walks.checkout().resolve("demo/sites/neotrains-east");
    JFrame frame =
        CaptureStage.ask(() ->
            new WorkspaceFrame(
                DemoSite.open(site), path -> {}, StudioTheme::switchTo, null, null, preferences));
    var walk = new Walk(walks.output("walkthrough", "sam"), focus, walks.workspace(frame));
    try {
      walk.step("workspace", () -> walk.focusOn(walk.frame().getRootPane()));
      samReads(walk);
      samChecksWorldCommands(walk);
    } finally {
      Walkthroughs.close(frame);
    }
    samOpensLocalCopy(walks, focus);
  }

  /// Sam opens a copy of the railway sample as a local site, because the sample refuses world
  /// commands, and goes as far toward Apply and Roll back as the window allows. The copy lives in
  /// the walk's home and the engine is the pinned runtime named by `AE_TEST_RUNTIME`, when set, so
  /// the walk records what a review shows before anything runs. It presses no Apply, Roll back or
  /// Dry run button, so no command reaches a server.
  private static void samOpensLocalCopy(Walkthroughs walks, WalkFocus focus) throws Exception {
    var preferences = walks.preferences();
    var site = walks.copy(walks.checkout().resolve("demo/sites/neotrains-east"), "neotrains-east");
    var runtime = System.getenv("AE_TEST_RUNTIME");
    if (runtime != null) preferences.setEnginePath(Path.of(runtime, "ae").toAbsolutePath());
    preferences.setSiteTrust(site, true);
    JFrame frame =
        CaptureStage.ask(() ->
            new WorkspaceFrame(
                DemoSite.openLocal(site),
                path -> {},
                StudioTheme::switchTo,
                null,
                null,
                preferences));
    var walk = new Walk(walks.output("walkthrough", "sam-local"), focus, walks.workspace(frame));
    try {
      walk.note(
          "  engine: " + (runtime == null ? "none chosen (AE_TEST_RUNTIME unset)" : "pinned"));
      walk.step("local-workspace", () -> walk.focusOn(walk.frame().getRootPane()));
      walk.step("local-plan", () -> walk.shortcut("view.plan"));
      samChecksWorldCommands(walk);
    } finally {
      Walkthroughs.close(frame);
    }
  }

  private static void samReads(Walk walk) throws Exception {
    walk.step("plan", () -> walk.shortcut("view.plan"));
    walk.step("plan-current", () -> walk.action("studio.plan-current"));
    walk.step("plan-history", () -> walk.action("studio.plan-history"));
    walk.step("newest-receipt", () -> walk.action("go.newest-receipt"));
    walk.step("runs", () -> walk.shortcut("view.runs"));
    walk.step(
        "finished-run",
        () -> {
          var runs = walk.first(JList.class, list -> "runList".equals(list.getName()));
          if (runs == null) throw new IllegalStateException("The Run pane shows no run list.");
          int count = CaptureStage.ask(() -> runs.getModel().getSize());
          walk.note("  runs listed: " + count);
          if (count == 0) return;
          var row = CaptureStage.ask(() -> runs.getCellBounds(0, 0));
          walk.click(runs, new Point(row.x + 20, row.y + row.height / 2));
        });
    walk.step(
        "run-menu",
        () -> {
          // The menu is shown but Copy command is not chosen, so the walk leaves the system
          // clipboard alone.
          var runs = walk.first(JList.class, list -> "runList".equals(list.getName()));
          var row = CaptureStage.ask(() -> runs.getCellBounds(0, 0));
          walk.secondaryClick(runs, new Point(row.x + 20, row.y + row.height / 2));
        });
    walk.step(
        "review",
        () -> {
          walk.closeMenus();
          walk.shortcut("view.review");
        });
  }

  /// Opens each command that changes a world, or records why it is unavailable, and cancels.
  private static void samChecksWorldCommands(Walk walk) throws Exception {
    for (var id : new String[] {"server.apply", "server.rollback"}) {
      walk.step(
          id.replace("server.", "world-"),
          () -> {
            walk.note("  " + id + " key: " + walk.keyText(id));
            walk.note("  " + id + " command: " + walk.workspace().commandLine(id));
            var refusal = walk.refusal(id);
            if (refusal != null) {
              walk.note("  " + id + " unavailable: " + refusal);
              return;
            }
            walk.action(id);
            // A refusal for the particular plan or receipt shows only briefly in the status bar,
            // so it is read before the image is taken rather than waited out.
            if (!opensWindow(walk)) {
              walk.note("  " + id + " opened nothing; the status bar says: " + statusText(walk));
              return;
            }
            var window = walk.awaitWindow(id + " confirmation");
            walk.note("  " + id + " asks: " + walk.text(window));
          });
      walk.step(id.replace("server.", "world-") + "-cancelled", walk::closeWindows);
    }
    walk.step(
        "world-commands-in-palette",
        () -> {
          walk.focusOn(walk.frame().getRootPane());
          walk.shortcut("app.palette");
          Personas.typeInPalette(walk, "apply");
        });
    walk.step("palette-closed", walk::closeWindows);
  }
}
