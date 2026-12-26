package org.assemblyengine.studio.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.ContainerOrderFocusTraversalPolicy;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DialogScaffoldTest {
  private static DialogScaffold sample(DialogScaffold.Width width) {
    var scaffold = new DialogScaffold(width, DialogScaffold.Risk.ORDINARY);
    scaffold.intro(
        "Fetch a world snapshot and block list from the selected server. This saves local files without changing the world.");
    scaffold.body(
        FormLayout.form()
            .field(
                "Servers file",
                FormLayout.inline(new JTextField("servers.json"), Buttons.secondary("Choose…")))
            .field("Server", new JTextField("sandbox"))
            .pair("Chunk x", new JTextField("0"), "Chunk z", new JTextField("0")));
    var block = new CommandBlock("sample");
    block.show("/tools/ae --json fetch snapshot --server sandbox");
    scaffold.command(block);
    scaffold.secondary(Buttons.secondary("Set up server"));
    scaffold.primary("Fetch world");
    return scaffold;
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void everyDialogOpensAtOneOfTwoWidthsAndShowsEveryButton(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      for (var width : DialogScaffold.Width.values()) {
        var scaffold = sample(width);
        var size = scaffold.getPreferredSize();
        assertEquals(width.pixels(), size.width);
        assertTrue(width == DialogScaffold.Width.COMPACT ? size.width == 480 : size.width == 640);
        Layouts.settle(scaffold);
        assertEquals(size.height, scaffold.getHeight(), "the height fits the content");
        var bounds = new ArrayList<Rectangle>();
        for (var button : buttons(scaffold)) {
          if (!button.isShowing() && !button.isVisible()) continue;
          var at = Layouts.in(scaffold, button);
          assertTrue(
              at.x >= 0
                  && at.y >= 0
                  && at.x + at.width <= scaffold.getWidth()
                  && at.y + at.height <= scaffold.getHeight(),
              button.getText() + " lies inside the dialog: " + at);
          for (var other : bounds) assertFalse(other.intersects(at), button.getText());
          bounds.add(at);
        }
        Layouts.paint(scaffold, "scaffold-" + width.name().toLowerCase() + "-" + theme.id());
      }
    });
  }

  @Test
  void riskMustBeDeclaredAndAServerActionCannotBeADefaultButton() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      assertThrows(
          NullPointerException.class, () -> new DialogScaffold(DialogScaffold.Width.COMPACT, null));
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.WORLD_OR_SERVER)
              .heading("Apply the selected plan to sandbox.")
              .closeLabel("Cancel");
      var apply = scaffold.primary("Apply plan");
      assertFalse(apply.isDefaultCapable());
      assertNull(scaffold.defaultButton());
      Layouts.settle(scaffold);
      assertTrue(scaffold.closeButton().getX() < apply.getX());
      assertThrows(
          IllegalArgumentException.class,
          () -> scaffold.showModal(null, "Apply the selected plan to sandbox."));
    });
  }

  /// The standard for a choice that destroys work, built into the scaffold: the destructive choice
  /// is never the default or filled. With no safe choice, Cancel is the default and Return,
  /// wherever focus is, only cancels; a safe choice beside the destructive one (Save) stays filled
  /// and the default, so Return takes it. A server action still takes Return away without
  /// dismissing what the builder typed.
  @Test
  void theDestructiveChoiceIsNeverTheDefaultOrFilled() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var chosen = new AtomicInteger(-1);
      var choice =
          Messages.choicePanel(
              "grade.ae changed on disk. Your edits are still open.",
              List.of("Overwrite disk file", "Reload from disk"),
              DialogScaffold.Risk.LOCAL_DESTRUCTIVE,
              chosen::set);
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(choice.primaryButton()));
      assertSame(choice.closeButton(), choice.defaultButton());
      assertThrows(
          IllegalArgumentException.class, () -> choice.primary(Buttons.primary("Discard")));
      var other = new KeyEvent(choice.primaryButton(), KeyEvent.KEY_PRESSED, 0, 0, 'A', 'a');
      assertFalse(choice.answerReturn(other), "Other keys pass through");
      assertTrue(choice.answerReturn(enter(choice.primaryButton())));
      assertTrue(choice.dismissed(), "Return cancels");
      assertEquals(-1, chosen.get(), "Return chose no answer");

      var saved = new AtomicInteger(-1);
      var unsaved =
          Messages.safeChoicePanel(
              "Save changes to grade.ae?", List.of("Discard changes"), "Save", saved::set);
      var save = unsaved.primaryButton();
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(save));
      assertSame(save, unsaved.defaultButton(), "Save is the default");
      var discard =
          buttons(unsaved).stream()
              .filter(b -> "Discard changes".equals(b.getText()))
              .findFirst()
              .orElseThrow();
      assertEquals(Buttons.Role.SECONDARY, Buttons.role(discard));
      assertFalse(discard.isDefaultCapable(), "Discard changes is never the default");
      assertTrue(unsaved.answerReturn(enter(discard)));
      assertEquals(1, saved.get(), "Return saves, even with focus on Discard changes");

      var server =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.WORLD_OR_SERVER)
              .heading("Apply the selected plan to sandbox.")
              .closeLabel("Cancel");
      var apply = server.primary("Apply plan");
      assertEquals(Buttons.Role.PRIMARY, Buttons.role(apply));
      assertTrue(server.answerReturn(enter(apply)), "Return is used up");
      assertFalse(server.dismissed(), "and dismisses nothing");
    });
  }

  @Test
  void enterAndEscapeAnswerFromATextFieldAfterItTakesItsText() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var order = new ArrayList<String>();
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .heading("Name the structure.")
              .closeLabel("Cancel")
              .answerFromFields()
              .onDismiss(() -> order.add("dismissed"));
      var field = new JTextField();
      field.addActionListener(event -> order.add("field"));
      var body = new JPanel();
      body.add(field);
      scaffold.body(body);
      var confirm = scaffold.primary("Copy style");
      confirm.addActionListener(event -> order.add("confirm"));

      assertTrue(scaffold.answerField(enter(field)));
      assertEquals(List.of("field", "confirm"), order, "the field takes its text first");
      order.clear();
      var released = new KeyEvent(field, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_ENTER, '\n');
      assertTrue(scaffold.answerField(released));
      var typed = new KeyEvent(field, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, '\n');
      assertTrue(scaffold.answerField(typed));
      assertEquals(List.of(), order, "one press answers once");

      var shifted =
          new KeyEvent(
              field, KeyEvent.KEY_PRESSED, 0, InputEvent.SHIFT_DOWN_MASK, KeyEvent.VK_ENTER, '\n');
      assertFalse(scaffold.answerField(shifted), "a chord is the field's");
      var letter = new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_A, 'a');
      assertFalse(scaffold.answerField(letter));
      assertFalse(scaffold.answerField(enter(confirm)), "a button answers for itself");
      assertFalse(scaffold.answerField(enter(new JTextField())), "not a field of this dialog");

      Buttons.block(confirm, "Enter a name.");
      assertTrue(scaffold.answerField(enter(field)));
      assertEquals(List.of("field"), order, "a blocked button is not pressed");
      order.clear();

      var own = new JTextField();
      own.getInputMap().put(KeyStroke.getKeyStroke("ENTER"), "pick");
      body.add(own);
      assertFalse(scaffold.answerField(enter(own)), "a field with its own Enter keeps it");

      var escape = new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
      assertTrue(scaffold.answerField(escape));
      assertEquals(List.of("dismissed"), order);
      assertTrue(scaffold.dismissed());
    });
  }

  // A field of Studio's own dialogs keeps its keys, as it did before a form could ask otherwise.
  @Test
  void aDialogThatDoesNotAskForItIsNotAnsweredFromItsFields() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var order = new ArrayList<String>();
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .heading("Name the structure.")
              .closeLabel("Cancel");
      var field = new JTextField();
      var body = new JPanel();
      body.add(field);
      scaffold.body(body);
      scaffold.primary("Copy style").addActionListener(event -> order.add("confirm"));

      assertFalse(scaffold.answerField(enter(field)));
      var escape = new KeyEvent(field, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ESCAPE, (char) 27);
      assertFalse(scaffold.answerField(escape));
      assertEquals(List.of(), order);
      assertFalse(scaffold.dismissed());
    });
  }

  private static KeyEvent enter(Component focused) {
    return new KeyEvent(focused, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_ENTER, '\n');
  }

  @Test
  void theButtonRowIsRightAlignedWithThePrimaryLastAndCloseBeforeIt() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scaffold = sample(DialogScaffold.Width.COMPACT);
      Layouts.settle(scaffold);
      var secondary =
          Layouts.in(
              scaffold,
              buttons(scaffold).stream()
                  .filter(b -> "Set up server".equals(b.getText()))
                  .findFirst()
                  .orElseThrow());
      var close = Layouts.in(scaffold, scaffold.closeButton());
      var primary = Layouts.in(scaffold, scaffold.primaryButton());
      assertTrue(secondary.x + secondary.width <= close.x);
      assertTrue(close.x + close.width <= primary.x);
      assertEquals("Close", scaffold.closeButton().getText());
      assertEquals(
          scaffold.getWidth() - DialogScaffold.inset(),
          primary.x + primary.width - Focus.bleed(scaffold.primaryButton()));
      assertEquals(primary.y, close.y);
      assertSame(scaffold.primaryButton(), scaffold.defaultButton());
      scaffold.cancelByDefault();
      assertSame(scaffold.closeButton(), scaffold.defaultButton());
    });
  }

  @Test
  void aDialogWithNothingToDecideHasCloseAlone() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .intro("Done.");
      Layouts.settle(scaffold);
      assertEquals(1, buttons(scaffold).size());
      assertSame(scaffold.closeButton(), scaffold.defaultButton());
    });
  }

  @Test
  void escapeAndCloseDismissOnceAndRunTheCleanup() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dismissed = new AtomicInteger();
      var scaffold = sample(DialogScaffold.Width.COMPACT).onDismiss(dismissed::incrementAndGet);
      var escape =
          scaffold
              .getInputMap(JComponent.WHEN_IN_FOCUSED_WINDOW)
              .get(KeyStroke.getKeyStroke("ESCAPE"));
      assertEquals(DialogScaffold.DISMISS, escape);
      scaffold.getActionMap().get(escape).actionPerformed(new ActionEvent(scaffold, 0, ""));
      scaffold.closeButton().doClick();
      assertEquals(1, dismissed.get());
    });
  }

  @Test
  void theIntroShowsNoCaretAndTheBodyScrollsInsteadOfGrowingPastTheScreen() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scaffold = sample(DialogScaffold.Width.COMPACT);
      var intro = scaffold.introText();
      intro.getCaret().setVisible(true);
      assertFalse(intro.getCaret().isVisible());
      assertTrue(intro.isFocusable());
      var tall = new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY);
      var form = FormLayout.form();
      for (int row = 0; row < 40; row++) form.field("Field " + row, new JTextField());
      tall.body(form);
      assertTrue(
          tall.getPreferredSize().height < 900, "a long form scrolls: " + tall.getPreferredSize());
    });
  }

  @Test
  void gapsBetweenSectionsAreOneValueAndNoSectionHasASpareStrip() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var scaffold = sample(DialogScaffold.Width.COMPACT);
      Layouts.settle(scaffold);
      var intro = Layouts.in(scaffold, scaffold.introText());
      assertEquals(DialogScaffold.inset(), intro.y, "the inset above the first section");
      var form = FormLayout.form();
      var host = (Container) scaffold.getComponent(indexOfBody(scaffold));
      var body = Layouts.in(scaffold, host);
      int visibleTop = body.y + Focus.width();
      assertEquals(DialogScaffold.gap(), visibleTop - (intro.y + intro.height), "intro to body");
      assertTrue(form != null);
    });
  }

  @Test
  void disabledDefaultTraversesTheRealFocusRootAndSkipsProse() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var scaffold =
          new DialogScaffold(DialogScaffold.Width.COMPACT, DialogScaffold.Risk.ORDINARY)
              .intro("Choose a value.");
      var field = new JTextField();
      scaffold.body(FormLayout.form().field("Value", field));
      var next = scaffold.primary("Continue");
      next.setEnabled(false);
      var root = new JPanel(new BorderLayout());
      root.setFocusCycleRoot(true);
      root.add(scaffold);
      root.addNotify();
      try {
        Layouts.settle(root);
        var intro = scaffold.introText();
        var policy =
            new ContainerOrderFocusTraversalPolicy() {
              @Override
              protected boolean accept(Component candidate) {
                return candidate.isEnabled()
                    && (candidate == intro || candidate == field || candidate instanceof JButton);
              }
            };
        assertSame(intro, policy.getComponentAfter(root, scaffold.closeButton()));
        assertSame(field, scaffold.initialControl(root, policy));
        scaffold.cancelByDefault();
        assertSame(scaffold.closeButton(), scaffold.initialControl(root, policy));
        scaffold.initialFocus(field);
        assertSame(field, scaffold.initialControl(root, policy));
        assertSame(scaffold.closeButton(), scaffold.defaultButton());
      } finally {
        root.removeNotify();
      }
    });
  }

  @ParameterizedTest
  @EnumSource(Theme.class)
  void invalidSubmissionStaysOpenWithItsInputAndAcceptsACorrection(Theme theme) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(theme);
      var accepted = new ArrayList<String>();
      var prompt =
          Messages.createPrompt(
              "Height",
              "64",
              "For example: 64.",
              "Cut",
              text -> {
                if (!text.matches("-?\\d+")) return "Enter a whole number of blocks.";
                accepted.add(text);
                return null;
              });
      var host = (Container) prompt.getComponent(indexOfBody(prompt));
      var form = formInside(host);
      var field = (JTextField) form.fieldAt(0, 0);
      assertSame(field, form.labelAt(0, 0).getLabelFor());
      assertEquals("64", field.getText());
      field.setText("6a");
      prompt.primaryButton().doClick();
      assertFalse(prompt.dismissed());
      assertTrue(accepted.isEmpty());
      assertEquals("6a", field.getText());
      assertEquals(
          form.hintAt(0, 0).getText(), field.getAccessibleContext().getAccessibleDescription());
      Layouts.settle(prompt);
      Layouts.paint(prompt, "prompt-invalid-" + theme.id());
      field.setText("65");
      prompt.primaryButton().doClick();
      assertTrue(prompt.dismissed());
      assertEquals(List.of("65"), accepted);
    });
  }

  @Test
  void anAsyncRefusalKeepsTheTypedNameAndLetsTheBuilderTryAgain() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var reply = new AtomicReference<Consumer<String>>();
      var prompt =
          Messages.createAsyncPrompt(
              "New name", "old", "Choose a name.", "Rename", (name, done) -> reply.set(done));
      var form = formInside((Container) prompt.getComponent(indexOfBody(prompt)));
      var field = (JTextField) form.fieldAt(0, 0);
      field.setText("new_road");
      prompt.primaryButton().doClick();
      prompt.dismiss();
      assertFalse(prompt.dismissed());
      assertFalse(prompt.closeButton().isEnabled());
      reply.get().accept("The solve file already exists.");

      assertFalse(prompt.dismissed());
      assertEquals("new_road", field.getText());
      assertEquals("The solve file already exists.", form.hintAt(0, 0).getText());
      assertTrue(field.isEditable());
      assertTrue(prompt.closeButton().isEnabled());

      field.setText("clear_road");
      prompt.primaryButton().doClick();
      reply.get().accept(null);
      assertTrue(prompt.dismissed());
    });
  }

  private static FormLayout.Form formInside(Container root) {
    if (root instanceof FormLayout.Form form) return form;
    for (var child : root.getComponents()) {
      if (child instanceof Container nested) {
        var form = formInside(nested);
        if (form != null) return form;
      }
    }
    return null;
  }

  private static int indexOfBody(DialogScaffold scaffold) {
    for (int index = 0; index < scaffold.getComponentCount(); index++) {
      if (scaffold.getComponent(index) instanceof DialogScaffold.BodyHost) return index;
    }
    throw new AssertionError("no body");
  }

  static List<JButton> buttons(Container root) {
    var found = new ArrayList<JButton>();
    for (Component child : root.getComponents()) {
      if (child instanceof JButton button) found.add(button);
      if (child instanceof Container nested) found.addAll(buttons(nested));
    }
    return found;
  }

  /// A dialog that shows why its primary action is blocked, as Apply and Roll back do.
  private static final class Blockable extends DialogScaffold {
    final Prose reason = Prose.small("", "text-secondary");

    Blockable(Width width) {
      super(width, Risk.WORLD_OR_SERVER);
      heading("Apply the plan to the server");
      body(FormLayout.form().field("Server", new JTextField("sandbox")));
      secondary(Buttons.secondary("Edit inputs"), Buttons.secondary("Apply dry run"));
      closeLabel("Cancel");
      primary("Apply");
      buttonNote(reason);
    }
  }

  /// A form dialog, such as New design file or Move block, is a scaffold it fills, not a subclass.
  @ParameterizedTest
  @EnumSource(DialogScaffold.Width.class)
  void aFormsRefusalBelowTheButtonsNeverMovesThem(DialogScaffold.Width width) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = new DialogScaffold(width, DialogScaffold.Risk.ORDINARY).heading("Name the file");
      form.body(FormLayout.form().field("Name", new JTextField("plots/post.ae")));
      var create = form.primary("Create");
      var refusal = Prose.small("", "danger-text");
      refusal.setVisible(false);
      form.buttonNote(refusal);
      Layouts.settle(form);
      var clear = Layouts.in(form, create);
      refusal.setText(
          "A design file named plots/post.ae is already in this site. Choose another name, or"
              + " open that file from the Files pane and change it there instead of making a"
              + " new one beside it.");
      refusal.setVisible(true);
      Layouts.settle(form);
      assertTrue(refusal.getHeight() > 0, "the refusal shows");
      assertEquals(clear, Layouts.in(form, create), "Create stays put");
    });
  }

  @ParameterizedTest
  @EnumSource(DialogScaffold.Width.class)
  void aReasonThatComesOrGoesNeverMovesTheButtons(DialogScaffold.Width width) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dialog = new Blockable(width);
      dialog.reason.setVisible(false);
      Layouts.settle(dialog);
      var clear = Layouts.in(dialog, dialog.primaryButton());
      var cancel = Layouts.in(dialog, dialog.closeButton());
      dialog.reason.setText(
          "Studio can’t apply this plan while the server “a-very-long-server-name-for-the-north-"
              + "survey-site” is still reading the world. Wait for the read to finish, or stop it"
              + " in Tasks, then review the command again. The plan and the server stay as you chose"
              + " them, and nothing has been sent to the world yet.");
      dialog.reason.setVisible(true);
      Layouts.settle(dialog);
      assertTrue(
          dialog.reason.getHeight()
              > 2 * dialog.reason.getFontMetrics(dialog.reason.getFont()).getHeight(),
          "the reason wraps: " + dialog.reason.getBounds());
      assertEquals(clear, Layouts.in(dialog, dialog.primaryButton()), "Apply stays put");
      assertEquals(cancel, Layouts.in(dialog, dialog.closeButton()), "Cancel stays put");
      dialog.reason.setVisible(false);
      Layouts.settle(dialog);
      assertEquals(clear, Layouts.in(dialog, dialog.primaryButton()), "Apply stays put");
    });
  }

  @Test
  void aDialogCardHasAVisibleEdgeOnDarkWithoutHeavierLightOrHighContrast() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var dark = DialogScaffold.cardEdgeColor(Elevation.of("shadow-dialog"));
      assertEquals(StudioTheme.color("border-card"), dark);
      // The edge must stand off both the card's fill and the window behind it, which on Dark is
      // where the shadow alone did not show.
      assertTrue(contrast(dark, StudioTheme.color("surface-raised")) >= 1.4, "edge on card");
      assertTrue(contrast(dark, StudioTheme.color("surface-base")) >= 1.4, "edge on window");
      int darkShadow = Elevation.of("shadow-dialog").color().getAlpha();

      StudioTheme.install(Theme.LIGHT);
      assertEquals(
          StudioTheme.color("border-subtle"),
          DialogScaffold.cardEdgeColor(Elevation.of("shadow-dialog")),
          "Light keeps its hairline");
      assertTrue(darkShadow > Elevation.of("shadow-dialog").color().getAlpha());

      StudioTheme.install(Theme.HIGH_CONTRAST);
      var outline = Elevation.of("shadow-dialog");
      assertTrue(Elevation.outlined(outline));
      assertEquals(outline.color(), DialogScaffold.cardEdgeColor(outline), "the outline stays");
      StudioTheme.install(Theme.DARK);
    });
  }

  private static double contrast(Color a, Color b) {
    double one = luminance(a);
    double two = luminance(b);
    return (Math.max(one, two) + 0.05) / (Math.min(one, two) + 0.05);
  }

  private static double luminance(Color color) {
    return 0.2126 * linear(color.getRed())
        + 0.7152 * linear(color.getGreen())
        + 0.0722 * linear(color.getBlue());
  }

  private static double linear(int channel) {
    double value = channel / 255.0;
    return value <= 0.04045 ? value / 12.92 : Math.pow((value + 0.055) / 1.055, 2.4);
  }
}
