package org.assemblyengine.studio.capture;

import java.awt.EventQueue;
import java.awt.Window;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import javax.swing.AbstractButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.actions.MenuBars;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;

/// Sam's check of the two commands that change a world: Apply and Roll back.
///
/// Each command is opened as a person opens it, through the window's registry. A command the site
/// refuses is then asked for anyway, as a stale Find action row would, to record what the status
/// bar says. With one plan or receipt and one server the form prepares the review itself and opens
/// on the confirmation. Otherwise, when it offers Review change, the walk presses it, because
/// preparing a review only reads the site, the servers file and the engine's file and starts no
/// process. The confirmation is captured in each theme and then cancelled by closing its window.
/// The walk never presses the button that runs the command, and it refuses outright if one of those
/// labels is the only way forward.
final class WorldCommandWalk {
  // The labels the confirming button takes (MutationPanel#submitLabel), used only to report
  // whether the confirmation is showing.
  private static final Set<String> CONFIRMING =
      Set.of("Apply", "Apply and check", "Roll back", "Roll back and read world");
  private static final String REVIEW = "Review change";
  private static final String PREPARING = "Preparing the review";

  private WorldCommandWalk() {}

  /// Writes a servers file with one sandbox server for `site` into the preferences folder, where
  /// Studio looks for a shared servers file when a site remembers none. The key is a placeholder
  /// and the port is the contract sample's. Nothing reads the key, because nothing is sent.
  static Path serversFile(Path preferencesFolder, Path site) throws Exception {
    var json =
        """
        {
          "sandbox-1": {
            "sites": ["%s"],
            "sandbox": true,
            "port": 25580,
            "key": "d2Fsa3Rocm91Z2gtcGxhY2Vob2xkZXI="
          }
        }
        """
            .formatted(site.toString().replace("\\", "\\\\"));
    return Files.writeString(preferencesFolder.resolve("servers.json"), json);
  }

  /// The recorded sample is expected to refuse commands. On the converted copy both reviews must
  /// reach the confirmation and close with the world files unchanged.
  static void check(Walk walk) throws Exception {
    check(walk, null);
  }

  static void check(Walk walk, LocalCopyRepair.Converted converted) throws Exception {
    var world = converted == null ? null : converted.world().format().root();
    var before = world == null ? null : files(world);

    for (var id : new String[] {"server.apply", "server.rollback"}) {
      var name = id.replace("server.", "world-");
      if (world != null)
        walk.stage().await(id + " to become available", () -> walk.refusal(id) == null);
      var opened = open(walk, id);
      // With one plan or receipt and one server, the form prepares the review itself and opens
      // on the confirmation, so the first image is named for what it shows.
      if (confirming(walk, opened) != null) {
        noteConfirmation(walk, id, opened);
        confirmationInThemes(walk, name + "-confirmation");
      } else {
        walk.step(name, () -> {});
        if (reviewable(walk, opened)) {
          walk.step(name + "-confirmation", () -> review(walk, id, opened));
          if (confirming(walk, opened) != null) confirmationInThemes(walk, name + "-confirmation");
        }
      }
      try {
        if (converted != null) {
          var artifact = id.equals("server.apply") ? converted.plan() : LocalCopyRepair.RECEIPT;
          verifyConfirmation(walk, opened, id, artifact);
        }
      } finally {
        walk.step(name + "-cancelled", walk::closeWindows);
      }
      if (converted != null) {
        if (CaptureStage.ask(opened::isShowing))
          throw new IllegalStateException(id + " did not close on cancellation.");
        if (!before.equals(files(world)))
          throw new IllegalStateException(id + " changed files in the world.");
        walk.note("  " + id + " cancelled with the world files unchanged.");
      }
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

  /// Leave Details collapsed for the screenshots. Only its exact facts show the full ID.
  private static void verifyConfirmation(Walk walk, Window window, String id, String artifact)
      throws Exception {
    if (confirming(walk, window) == null)
      throw new IllegalStateException(id + " did not reach its confirmation.");
    var details =
        CaptureStage.ask(() -> CaptureStage.named(window, AbstractButton.class, "mutationExact"));
    if (details == null) throw new IllegalStateException(id + " has no Details toggle.");
    if (!CaptureStage.ask(details::isSelected)) walk.click(details);
    walk.stage()
        .await(
            id + " confirmation for " + artifact,
            () -> {
              var facts = CaptureStage.named(window, JComponent.class, "mutationExactFacts");
              return facts != null && CaptureStage.mentions(facts, artifact);
            });
    walk.note("  " + id + " shows the full ID " + artifact + " in Details.");
  }

  private static Map<Path, String> files(Path root) throws IOException {
    var files = new TreeMap<Path, String>();
    try (var paths = Files.walk(root)) {
      for (var path : paths.filter(Files::isRegularFile).toList())
        files.put(path, LocalCopyRepair.sha256(Files.readAllBytes(path)));
    }
    return files;
  }

  /// Opens the command's form and returns its window, or null when the command opened nothing.
  private static Window open(Walk walk, String id) throws Exception {
    walk.note("  " + id + " key: " + walk.keyText(id));
    walk.note("  " + id + " command: " + walk.workspace().commandLine(id));
    var refusal = walk.refusal(id);
    if (refusal != null) {
      walk.note("  " + id + " unavailable: " + refusal);
      // A person can still choose it from the palette, which reports a refusal the way menus and
      // keys do, so the walk asks for it the same way and records what the window says.
      EventQueue.invokeLater(() -> MenuBars.dispatch(walk.workspace(), id));
      CaptureStage.settle();
      walk.note("  " + id + " when chosen anyway, the status bar says: " + statusText(walk));
      return null;
    }
    walk.action(id);
    // A refusal for the particular plan or receipt shows only briefly in the status bar, so it is
    // read before the image is taken rather than waited out.
    if (!opensWindow(walk)) {
      walk.note("  " + id + " opened nothing; the status bar says: " + statusText(walk));
      return null;
    }
    var window = walk.awaitWindow(id + " form");
    // The form reads the site, the servers file and the engine before it offers Review change.
    try {
      walk.stage()
          .await(
              "the " + id + " form to finish reading",
              () -> !walk.text(window).contains(PREPARING));
    } catch (IllegalStateException timedOut) {
      walk.note("  the form is still reading: " + timedOut.getMessage());
    }
    walk.note("  " + id + " asks: " + walk.text(window));
    var review = reviewButton(walk, window);
    walk.note(
        "  "
            + REVIEW
            + " is "
            + (review == null ? "not offered" : review.isEnabled() ? "enabled" : "disabled"));
    return window;
  }

  /// Presses Review change and waits for the confirmation, or for the form to say why it stopped.
  private static void review(Walk walk, String id, Window window) throws Exception {
    var review = reviewButton(walk, window);
    walk.click(review);
    try {
      walk.stage()
          .await(
              "the " + id + " confirmation",
              () -> confirming(walk, window) != null || !CaptureStage.ask(review::isShowing));
    } catch (IllegalStateException timedOut) {
      walk.note("  the review did not finish preparing: " + timedOut.getMessage());
    }
    noteConfirmation(walk, id, window);
  }

  private static void noteConfirmation(Walk walk, String id, Window window) throws Exception {
    var submit = confirming(walk, window);
    walk.note(
        "  confirmation: "
            + (submit == null
                ? "not shown"
                : "\"" + submit.getText() + "\" " + (submit.isEnabled() ? "enabled" : "disabled"))
            + "; the walk does not press it");
    walk.note("  " + id + " confirmation says: " + walk.text(window));
  }

  /// Captures the confirmation in each theme and returns to dark, the theme the walks start in. A
  /// dark image is taken first so the step numbers read in the order a person sees them.
  private static void confirmationInThemes(Walk walk, String name) {
    walk.step(name, () -> {});
    for (var theme : new Theme[] {Theme.LIGHT, Theme.HIGH_CONTRAST, Theme.DARK}) {
      Walk.Body change =
          () -> {
            EventQueue.invokeAndWait(() -> StudioTheme.switchTo(theme));
            CaptureStage.settle();
          };
      if (theme == Theme.DARK) {
        try {
          change.run();
        } catch (Exception failure) {
          walk.note("  could not return to the dark theme: " + failure);
        }
      } else walk.step(name + "-" + theme.id(), change);
    }
  }

  /// Whether the form offers an enabled Review change, the only way on to the confirmation.
  private static boolean reviewable(Walk walk, Window window) throws Exception {
    if (window == null) return false;
    var review = reviewButton(walk, window);
    return review != null && CaptureStage.ask(review::isEnabled);
  }

  private static AbstractButton reviewButton(Walk walk, Window window) throws Exception {
    return walk.first(
        AbstractButton.class,
        button ->
            REVIEW.equals(button.getText()) && SwingUtilities.getWindowAncestor(button) == window);
  }

  /// The showing button that would run the command, found only to report it.
  private static AbstractButton confirming(Walk walk, Window window) throws Exception {
    if (window == null) return null;
    return walk.first(
        AbstractButton.class,
        button ->
            "mutationSubmit".equals(button.getName())
                && CONFIRMING.contains(button.getText())
                && SwingUtilities.getWindowAncestor(button) == window);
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
}
