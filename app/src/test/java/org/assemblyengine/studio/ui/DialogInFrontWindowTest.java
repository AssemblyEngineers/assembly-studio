package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Frame;
import java.awt.GraphicsEnvironment;
import java.awt.Point;
import java.awt.Robot;
import java.awt.Window;
import java.awt.event.InputEvent;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.swing.JDialog;
import javax.swing.JFrame;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// A dialog stays in front of the window it belongs to when someone clicks that window. Behind it,
/// the dialog can't be seen and still takes the keys.
///
/// The fault this guards against shows only at the first click an app gets after it starts, which
/// is where Studio asks whether to trust a world. So each dialog opens in an app of its own, and no
/// click comes before the one on the window. The clicks are real ones, because macOS orders windows
/// before Java hears of a click.
class DialogInFrontWindowTest {
  private static final String IN_FRONT = "in front";

  enum Shown {
    SHEET {
      @Override
      Window open(App app) throws Exception {
        return app.open(scaffold -> scaffold.show(app.owner, "Sheet"));
      }
    },
    SHEET_ITS_CALLER_WAITS_FOR {
      @Override
      Window open(App app) throws Exception {
        SwingUtilities.invokeLater(() -> named().showModal(app.owner, "Waiting"));
        App.await(() -> app.owner.getOwnedWindows().length == 1, "the sheet to open");
        var sheet = app.owner.getOwnedWindows()[0];
        App.await(sheet::isFocused, "the sheet to take focus");
        return sheet;
      }
    },
    SHEET_OVER_A_SHEET {
      @Override
      Window open(App app) throws Exception {
        var first = app.open(scaffold -> scaffold.show(app.owner, "First"));
        return app.open(scaffold -> scaffold.show(first, "Second"));
      }
    },
    SHEET_OVER_A_CARD_WINDOW {
      @Override
      Window open(App app) throws Exception {
        app.open(scaffold -> scaffold.showCard(app.owner, "Card"));
        return app.open(scaffold -> scaffold.show(app.owner, "Sheet"));
      }
    },
    SHEET_WHOSE_WINDOW_WAS_MINIMIZED {
      @Override
      Window open(App app) throws Exception {
        var sheet = SHEET.open(app);
        app.minimizeAndRestore();
        return sheet;
      }
    },
    SHEET_THE_PERSON_DRAGGED {
      @Override
      Window open(App app) throws Exception {
        var sheet = SHEET.open(app);
        app.drag(sheet);
        return sheet;
      }
    },
    SHEET_BEFORE_A_VISIT_TO_ANOTHER_APP {
      @Override
      Window open(App app) throws Exception {
        var sheet = SHEET.open(app);
        app.visitAnotherApp(sheet);
        return sheet;
      }
    },
    SHEET_DRAGGED_BEFORE_A_VISIT_TO_ANOTHER_APP {
      @Override
      Window open(App app) throws Exception {
        var sheet = SHEET_THE_PERSON_DRAGGED.open(app);
        app.visitAnotherApp(sheet);
        return sheet;
      }
    },
    SHEET_DRAGGED_BEFORE_ITS_WINDOW_WAS_MINIMIZED {
      @Override
      Window open(App app) throws Exception {
        var sheet = SHEET_THE_PERSON_DRAGGED.open(app);
        app.minimizeAndRestore();
        var put = app.moveOwner(sheet);
        if (!sheet.getLocation().equals(put)) throw new AssertionError("moved with its window");
        return sheet;
      }
    },
    CARD_WINDOW {
      @Override
      Window open(App app) throws Exception {
        return app.open(scaffold -> scaffold.showCard(app.owner, "Card"));
      }
    },
    TITLED_WINDOW {
      @Override
      Window open(App app) throws Exception {
        return app.open(scaffold -> scaffold.showWindow(app.owner, "Window"));
      }
    };

    abstract Window open(App app) throws Exception;
  }

  @ParameterizedTest
  @EnumSource(Shown.class)
  void staysInFrontAtTheFirstClickOnItsWindow(Shown shown) throws Exception {
    assumeFalse(GraphicsEnvironment.isHeadless(), "needs a display");
    var command = new ArrayList<String>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
        .filter(option -> option.startsWith("--add-"))
        .forEach(command::add);
    command.add("-cp");
    command.add(System.getProperty("java.class.path"));
    command.add(App.class.getName());
    command.add(shown.name());
    var app = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.INHERIT).start();
    try {
      // The app ends by itself, at the latest when one of its own waits runs out.
      var said = new String(app.getInputStream().readAllBytes()).strip();
      assertEquals(IN_FRONT, said);
    } finally {
      app.destroyForcibly().waitFor();
    }
  }

  private static DialogScaffold named() {
    var scaffold = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
    scaffold.heading("Dialog");
    scaffold.intro("This dialog waits for an answer.");
    return scaffold;
  }

  /// The app under test. It prints what became of the dialog and ends.
  static final class App {
    private final JFrame owner;
    private final Robot robot;

    private App() throws Exception {
      robot = new Robot();
      var opened = new JFrame[1];
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        opened[0] = new JFrame("Window");
        opened[0].setBounds(160, 120, 1100, 760);
        opened[0].setVisible(true);
      });
      owner = opened[0];
      await(owner::isFocused, "the window to take focus");
    }

    public static void main(String[] arguments) {
      String outcome;
      try {
        var app = new App();
        outcome = app.afterClicks(Shown.valueOf(arguments[0]).open(app));
      } catch (Exception | AssertionError failure) {
        outcome = failure.toString();
      }
      System.out.println(outcome);
      // The dialog is still open and would keep the app running.
      Runtime.getRuntime().halt(0);
    }

    private String afterClicks(Window dialog) throws Exception {
      robot.delay(500);
      for (int click = 1; click <= 2; click++) {
        moveTo(owner, new Point(40, 400));
        robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
        robot.delay(40);
        robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
        robot.delay(400);
        // Only looks. A click here would bring a hidden dialog back.
        moveTo(dialog, new Point(dialog.getWidth() / 2, dialog.getHeight() / 2));
        var underPointer = new boolean[1];
        SwingUtilities.invokeAndWait(() -> underPointer[0] = dialog.getMousePosition(true) != null);
        if (!underPointer[0]) return "behind its window after click " + click;
        if (dialog instanceof Dialog waiting && waiting.isModal())
          await(dialog::isFocused, "the dialog to keep the focus");
      }
      return IN_FRONT;
    }

    private JDialog open(Function<DialogScaffold, JDialog> show) throws Exception {
      var opened = new JDialog[1];
      SwingUtilities.invokeAndWait(() -> opened[0] = show.apply(named()));
      await(opened[0]::isFocused, "the dialog to take focus");
      return opened[0];
    }

    private void drag(Window sheet) throws Exception {
      var before = new Point[1];
      var grip = new Point();
      SwingUtilities.invokeAndWait(() -> {
        before[0] = sheet.getLocation();
        var heading = heading(sheet);
        grip.setLocation(SwingUtilities.convertPoint(heading, 8, heading.getHeight() / 2, sheet));
      });
      moveTo(sheet, grip);
      robot.mousePress(InputEvent.BUTTON1_DOWN_MASK);
      robot.delay(100);
      for (int step = 1; step <= 5; step++) {
        robot.mouseMove(before[0].x + grip.x + 12 * step, before[0].y + grip.y + 8 * step);
        robot.delay(40);
      }
      robot.mouseRelease(InputEvent.BUTTON1_DOWN_MASK);
      await(() -> !sheet.getLocation().equals(before[0]), "the sheet to follow the drag");
      robot.delay(300);
    }

    private static Component heading(Container within) {
      for (var child : within.getComponents()) {
        if ("dialogHeading".equals(child.getName())) return child;
        if (child instanceof Container inner && heading(inner) instanceof Component found)
          return found;
      }
      return null;
    }

    /// Leaves another app active, so the next click on a window of this app brings the app back.
    private void visitAnotherApp(Window sheet) throws Exception {
      new ProcessBuilder("/usr/bin/open", "-a", "Finder").start().waitFor();
      await(() -> !sheet.isFocused() && !owner.isFocused(), "another app to take focus");
      robot.delay(500);
    }

    /// Moves the window under `sheet` and returns where the sheet was before.
    private Point moveOwner(Window sheet) throws Exception {
      var put = new Point[1];
      SwingUtilities.invokeAndWait(() -> {
        put[0] = sheet.getLocation();
        owner.setLocation(owner.getX() + 30, owner.getY() + 10);
      });
      // macOS moves the windows later, and Java hears of it later still.
      robot.delay(500);
      return put[0];
    }

    private void minimizeAndRestore() throws Exception {
      SwingUtilities.invokeAndWait(() -> owner.setExtendedState(Frame.ICONIFIED));
      await(() -> owner.getExtendedState() == Frame.ICONIFIED, "the window to minimize");
      robot.delay(1_500);
      SwingUtilities.invokeAndWait(() -> owner.setExtendedState(Frame.NORMAL));
      await(() -> owner.getExtendedState() == Frame.NORMAL, "the window to return");
      robot.delay(1_500);
    }

    private void moveTo(Window window, Point at) throws Exception {
      var origin = new Point[1];
      SwingUtilities.invokeAndWait(() -> origin[0] = window.getLocationOnScreen());
      robot.mouseMove(origin[0].x + at.x, origin[0].y + at.y);
      robot.delay(60);
    }

    private static void await(BooleanSupplier condition, String what) throws Exception {
      long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (true) {
        var holds = new boolean[1];
        SwingUtilities.invokeAndWait(() -> holds[0] = condition.getAsBoolean());
        if (holds[0]) return;
        if (System.nanoTime() > deadline) throw new AssertionError("Timed out waiting for " + what);
        Thread.onSpinWait();
      }
    }
  }
}
