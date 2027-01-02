package org.assemblyengine.studio.ui;

import com.formdev.flatlaf.util.ColorFunctions;
import com.formdev.flatlaf.util.SystemInfo;
import com.formdev.flatlaf.util.UIScale;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dialog;
import java.awt.Dimension;
import java.awt.FocusTraversalPolicy;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GraphicsConfiguration;
import java.awt.GraphicsDevice;
import java.awt.GraphicsEnvironment;
import java.awt.KeyEventDispatcher;
import java.awt.KeyboardFocusManager;
import java.awt.LayoutManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.Toolkit;
import java.awt.Window;
import java.awt.event.ActionEvent;
import java.awt.event.ComponentAdapter;
import java.awt.event.ComponentEvent;
import java.awt.event.KeyEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.awt.geom.RoundRectangle2D;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;
import javax.swing.AbstractAction;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JFormattedTextField;
import javax.swing.JLabel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.LayoutFocusTraversalPolicy;
import javax.swing.MenuSelectionManager;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Tokens;
import org.jspecify.annotations.Nullable;

/// The one shape of a Studio dialog.
///
/// From the top: a heading, an optional intro paragraph, the body, an optional command block, one
/// right aligned button row, and an optional note about the buttons below it. The inset is
/// `space-16`, sections are `space-12` apart and the button row is `space-16` below the last
/// section. The width is one of two tokens, [Width#COMPACT] (480) or [Width#WIDE] (640); the height
/// fits the content, and a body taller than the screen allows, or for a sheet than its window
/// allows, scrolls inside the dialog rather than growing it. A sheet opens centred over its window
/// and stays inside it each time its content changes height. Dragging its heading, or the bare card
/// around its sections, moves it, and from then on it stays where it was put.
///
/// The note below the row says why a button is blocked, or what pressing one will do. It sits below
/// the row, not above it, so the buttons stay where they are when it appears, wraps or goes: the
/// person is about to press one of them, and in a dialog that reaches a world, a button that slides
/// into the pointer's path is a click on the wrong thing.
///
/// The button row always ends with the primary action, preceded by Close or Cancel, which is always
/// there: a dialog that only shows information has Close alone. Escape and the window's close box
/// do what Close does. A dialog that reaches a world or a server never submits on Return, and in
/// one that destroys work Return never takes a destructive choice.
///
/// A dialog is a scaffold, not a window: tests and the screenshot tests lay one out and paint it
/// without a display, and [#show] puts it in the window. This is the only code in Studio that
/// creates a window of its own, and the quality tests reject any other.
public class DialogScaffold extends StudioPanel {
  /// Floating panes retain their controls and dock back into the same site on close.
  public static JDialog floatingPane(Component parent, String title, Runnable dock) {
    var window =
        new JDialog(SwingUtilities.getWindowAncestor(parent), title, Dialog.ModalityType.MODELESS);
    window.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
    window.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent event) {
            dock.run();
          }
        });
    return window;
  }

  /// The two dialog widths, named by the size token each reads.
  public enum Width {
    COMPACT("dialog-width-compact"),
    WIDE("dialog-width-wide");

    private final String token;

    Width(String token) {
      this.token = token;
    }

    /// The width in pixels at 100% scale.
    public int pixels() {
      return StudioTheme.px(token);
    }
  }

  public enum Risk {
    ORDINARY,
    LOCAL_DESTRUCTIVE,
    WORLD_OR_SERVER
  }

  /// The key under which Escape is bound, so tests can find the action.
  public static final String DISMISS = "studio.dialog.dismiss";

  private final Width width;
  private final Risk risk;
  private final ButtonRow buttons = new ButtonRow();
  private final List<JButton> secondary = new ArrayList<>();
  private final JButton close = Buttons.secondary("Close");
  private @Nullable Prose heading;
  private @Nullable Prose intro;
  private @Nullable BodyHost host;
  private @Nullable Component fill;
  private int fillRows;
  private @Nullable Component command;
  private @Nullable JButton primary;
  private @Nullable JComponent acknowledgement;
  private @Nullable JComponent buttonNote;
  private @Nullable Component initialFocus;
  private boolean cancelByDefault;
  private boolean answersFromFields;
  private boolean safePrimary;
  private Runnable onDismiss = () -> {};
  private Runnable onClose = () -> {};
  private boolean dismissed;
  private @Nullable JDialog dialog;
  // Whether this scaffold paints its own rounded card in a see-through window: a sheet, or a window
  // of its own opened with [#showCard].
  private boolean card;
  // Moves a card, which has no title bar, from its heading or its bare surface. Null for a window
  // with a title bar.
  private @Nullable CardDrag drag;
  // Severity icon before the heading, or null.
  private @Nullable JLabel headingMark;
  private final RoundRectangle2D.Float cardClip = new RoundRectangle2D.Float();

  // The constructor calls Swing methods on the new panel only; a subclass sees a finished layout.
  @SuppressWarnings("this-escape")
  public DialogScaffold(Width width, Risk risk) {
    this.width = Objects.requireNonNull(width);
    this.risk = Objects.requireNonNull(risk);
    setLayout(new Stack());
    setOpaque(true);
    close.setName("dialogClose");
    close.addActionListener(event -> {
      onClose.run();
      dismiss();
    });
    add(buttons);
    rebuildButtons();
    getInputMap(WHEN_IN_FOCUSED_WINDOW).put(KeyStroke.getKeyStroke("ESCAPE"), DISMISS);
    getActionMap()
        .put(
            DISMISS,
            new AbstractAction() {
              @Override
              public void actionPerformed(ActionEvent event) {
                dismiss();
              }
            });
  }

  @Override
  public void updateUI() {
    super.updateUI();
    setBackground(StudioTheme.color("surface-raised"));
  }

  /// The heading describes this decision or result, not the command that opened it.
  public DialogScaffold heading(String text) {
    if (heading != null && heading.getText().equals(text)) return this;
    if (heading != null) remove(heading);
    heading = Prose.of(text, "text-primary");
    heading.setFont(StudioTheme.font("ui-heading"));
    heading.setName("dialogHeading");
    heading.setFocusable(false);
    if (drag != null) drag.handle(heading);
    add(heading);
    return this;
  }

  /// Shows how serious the news in the heading is with an icon before it, or no icon for null.
  public DialogScaffold headingKind(Banner.@Nullable Kind kind) {
    if (headingMark != null) remove(headingMark);
    headingMark = kind == null ? null : Banner.severityIcon(kind);
    if (headingMark != null) {
      headingMark.setName("dialogHeadingMark");
      add(headingMark);
    }
    revalidate();
    repaint();
    return this;
  }

  /// The room the severity icon takes from the heading's line.
  private int headingIndent() {
    return headingMark == null
        ? 0
        : headingMark.getPreferredSize().width + StudioTheme.px("space-8");
  }

  public String headingText() {
    return heading == null ? "" : heading.getText();
  }

  /// A paragraph above the body that says what the dialog is for. It is read only, shows no caret
  /// and can still be selected.
  public DialogScaffold intro(String text) {
    if (intro != null) {
      remove(intro);
    }
    intro = Prose.of(text, "text-secondary");
    intro.setName("dialogIntro");
    add(intro);
    return this;
  }

  /// The intro paragraph, or null.
  public @Nullable Prose introText() {
    return intro;
  }

  /// Sets the body: the form or content of the dialog. It scrolls when it is taller than the screen
  /// allows.
  public DialogScaffold body(JComponent body) {
    removeBody();
    host = new BodyHost(body);
    add(host);
    return this;
  }

  /// Sets a body that is a list or a table with a scroll pane of its own, a given number of rows
  /// tall, instead of one that takes its height from its content.
  public DialogScaffold fill(JComponent scroll, int rows) {
    removeBody();
    fill = scroll;
    fillRows = rows;
    add(scroll);
    return this;
  }

  /// Sets the command block under the body.
  public DialogScaffold command(CommandBlock block) {
    if (command != null) {
      remove(command);
    }
    command = block;
    add(block);
    return this;
  }

  /// Sets the primary action: the last button of the row.
  ///
  /// In a dialog that destroys work the action is taken to be the destructive choice, so it is
  /// drawn outlined, never filled with the accent, since the accent marks the action Return would
  /// take, and there Return cancels. A safe action beside destructive ones is [#safePrimary].
  ///
  /// @return the button, for wiring its listener
  /// @throws IllegalArgumentException for a filled button in a dialog that destroys work
  public JButton primary(JButton button) {
    if (button != null
        && risk == Risk.LOCAL_DESTRUCTIVE
        && Buttons.role(button) == Buttons.Role.PRIMARY) {
      throw new IllegalArgumentException(
          "A destructive choice is never filled; a safe one is a safePrimary.");
    }
    if (button != null && blocksReturn()) button.setDefaultCapable(false);
    safePrimary = false;
    primary = button;
    rebuildButtons();
    return button;
  }

  /// Sets the primary action as a new button with a label: filled, or outlined in a dialog that
  /// destroys work.
  public JButton primary(String text) {
    return primary(
        risk == Risk.LOCAL_DESTRUCTIVE ? Buttons.secondary(text) : Buttons.primary(text));
  }

  /// Takes the primary action away, for a dialog that has one only in some of its states.
  public void removePrimary() {
    safePrimary = false;
    primary = null;
    rebuildButtons();
  }

  /// Sets a primary action that loses nothing, in a dialog whose other choices destroy work (Save
  /// beside Discard changes): filled and the default, so Return takes it, as macOS does. The
  /// destructive choices stay outlined secondaries.
  ///
  /// @return the button, for wiring its listener
  public JButton safePrimary(String text) {
    if (risk != Risk.LOCAL_DESTRUCTIVE) return primary(text);
    var button = Buttons.primary(text);
    primary = button;
    safePrimary = true;
    rebuildButtons();
    return button;
  }

  /// Adds actions beside the primary one, left of Close.
  public DialogScaffold secondary(JButton... more) {
    if (blocksReturn()) {
      for (var button : more) button.setDefaultCapable(false);
    }
    secondary.addAll(List.of(more));
    rebuildButtons();
    return this;
  }

  /// Names the always present button Close or Cancel. A dialog that asks for a decision says
  /// Cancel; one that reports or edits says Close.
  public DialogScaffold closeLabel(String label) {
    close.setText(label);
    return this;
  }

  /// Runs when the Close or Cancel button is pressed, before the dialog is dismissed. Escape and a
  /// window that closes dismiss without it, for a question whose refusal is remembered.
  public DialogScaffold onCloseButton(Runnable action) {
    onClose = action;
    return this;
  }

  /// The Close or Cancel button.
  public JButton closeButton() {
    return close;
  }

  /// The primary button, or null.
  public @Nullable JButton primaryButton() {
    return primary;
  }

  /** The acknowledgement follows the exact command it refers to. */
  protected void acknowledgement(JComponent control) {
    acknowledgement = control;
    add(control);
  }

  /// Sets the note below the button row: why a button is blocked, why a submission was refused, or
  /// a notice about what a button does. Show and hide it, or change its text, as often as needed;
  /// the buttons above it never move. A form built on a scaffold rather than a subclass of one puts
  /// its refusal here too.
  public DialogScaffold buttonNote(JComponent note) {
    if (buttonNote != null) remove(buttonNote);
    buttonNote = note;
    add(note);
    return this;
  }

  /// Lets an ordinary decision put Cancel on Return rather than its primary action. A dialog that
  /// destroys work always does, unless its action is a [#safePrimary].
  public DialogScaffold cancelByDefault() {
    cancelByDefault = true;
    return this;
  }

  /// Lets Enter and Escape answer the dialog from inside a text field, which may otherwise keep
  /// them: a number field keeps Escape to restore its value, and any field with a commit keeps
  /// Enter. Enter lets the field take its text first and then presses the default button, and
  /// Escape does what Close does. A form whose fields come from outside Studio asks for this.
  public DialogScaffold answerFromFields() {
    answersFromFields = true;
    return this;
  }

  /// Starts keyboard focus at the control used first, without changing what Return does.
  public DialogScaffold initialFocus(Component control) {
    initialFocus = control;
    return this;
  }

  /// Runs once when the dialog is dismissed by Close, Escape or the window's close box, before the
  /// window goes away.
  public DialogScaffold onDismiss(Runnable action) {
    onDismiss = action;
    return this;
  }

  /// A prompt can keep its window open while a confirmed edit is being written.
  protected boolean canDismiss() {
    return true;
  }

  /// Dismisses the dialog as Close does.
  public void dismiss() {
    if (!canDismiss()) return;
    if (!dismissed) {
      dismissed = true;
      onDismiss.run();
    }
    var window = dialog != null ? dialog : SwingUtilities.getWindowAncestor(this);
    if (window instanceof JDialog open && open.getContentPane() == this) {
      open.dispose();
    }
  }

  /// Whether the dialog has been dismissed since it was last shown.
  public boolean dismissed() {
    return dismissed;
  }

  /// The button that Enter presses, or null when there is none to press.
  ///
  /// The destructive choice is never the default. In a dialog that destroys work the default is its
  /// [#safePrimary] when it has one (Save), and otherwise Cancel, as in a macOS destructive alert,
  /// so Return never loses work. A dialog that reaches a world or a server has none: Return there
  /// must not dismiss what the builder typed.
  public @Nullable JButton defaultButton() {
    return switch (risk) {
      case ORDINARY -> cancelByDefault || primary == null ? close : primary;
      case LOCAL_DESTRUCTIVE -> safePrimary && primary != null ? primary : close;
      case WORLD_OR_SERVER -> null;
    };
  }

  public boolean blocksReturn() {
    return risk != Risk.ORDINARY;
  }

  /// The width of the content column in pixels: the dialog width less its two insets.
  public int contentWidth() {
    int outer = getWidth() > 0 ? getWidth() : width.pixels();
    return outer - 2 * inset();
  }

  /// The inset of the content from the dialog's edge.
  public static int inset() {
    return StudioTheme.px("space-16");
  }

  /// The gap between two sections.
  public static int gap() {
    return StudioTheme.px("space-12");
  }

  /// The window that holds the scaffold, or null before [#show].
  public @Nullable JDialog dialog() {
    return dialog;
  }

  /// Queues a sheet and returns its prepared window so the caller can track ongoing work.
  public JDialog show(@Nullable Component parent, String title) {
    var window = prepareWindow(parent, title);
    SwingUtilities.invokeLater(() -> showPrepared(window));
    return window;
  }

  /// Opens a titled window of its own, which does not block the window that opened it.
  public JDialog showWindow(@Nullable Component parent, String title) {
    var window = prepareWindow(parent, title, Kind.WINDOW);
    SwingUtilities.invokeLater(() -> showPrepared(window));
    return window;
  }

  /// Opens a window of its own, like [#showWindow], drawn as the rounded card a sheet is and
  /// centred over the window that opened it. Settings uses it: a sheet would block its window and
  /// stay out of the window list. The card has no title bar, so its heading names it and the
  /// heading may repeat the title, and dragging the heading moves it. Where the screen cannot show
  /// a see-through window it is an ordinary titled window, as [#showWindow] opens.
  public JDialog showCard(@Nullable Component parent, String title) {
    var window = prepareWindow(parent, title, Kind.CARD_WINDOW);
    SwingUtilities.invokeLater(() -> showPrepared(window));
    return window;
  }

  /// Whether this scaffold draws its own rounded card, edge and shadow in the window that holds it.
  public boolean drawsCard() {
    return card;
  }

  /// Opens a sheet and returns when it closes. Only an unowned app-wide prompt blocks the app.
  public JDialog showModal(@Nullable Component parent, String title) {
    var window = prepareWindow(parent, title);
    showPrepared(window);
    return window;
  }

  /// Asks the window to fit the content again after it changed height. Does nothing for a scaffold
  /// that is not in a window.
  public void fit() {
    revalidate();
    if (dialog == null || !dialog.isDisplayable() || getWidth() <= 0) {
      return;
    }
    if (getPreferredSize().height != getHeight()) {
      // A sheet is placed at its new size in one step rather than packed first, which would
      // flash it at its full height before cutting it to the window.
      if (!isSheet(dialog)) dialog.pack();
      place(dialog, false);
    }
  }

  /// Asks the scaffold that holds a component, if there is one, to fit its content again.
  public static void refit(Component component) {
    for (Component parent = component; parent != null; parent = parent.getParent()) {
      if (parent instanceof DialogScaffold scaffold) {
        scaffold.fit();
        return;
      }
    }
    if (component instanceof JComponent j) {
      j.revalidate();
    }
  }

  /// The scaffold that is the content of a dialog.
  ///
  /// @throws IllegalArgumentException when the dialog's content is not a scaffold
  public static DialogScaffold contentOf(JDialog dialog) {
    if (dialog.getContentPane() instanceof DialogScaffold scaffold) {
      return scaffold;
    }
    throw new IllegalArgumentException("The dialog’s content is not a scaffold.");
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(width.pixels(), preferredHeight());
  }

  @Override
  public Dimension getMinimumSize() {
    return new Dimension(width.pixels(), Math.min(preferredHeight(), 240));
  }

  /// How [#prepareWindow] frames the scaffold: as a sheet over its window, as an ordinary titled
  /// window, or as a window of its own drawn as a sheet's card.
  private enum Kind {
    SHEET,
    WINDOW,
    CARD_WINDOW
  }

  private JDialog prepareWindow(@Nullable Component parent, String title) {
    return prepareWindow(parent, title, Kind.SHEET);
  }

  private JDialog prepareWindow(@Nullable Component parent, String title, Kind kind) {
    title = checkedTitle(title, kind);
    boolean sheet = kind == Kind.SHEET;
    var owner =
        parent instanceof Window window
            ? window
            : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
    var focus = DialogFocus.capture(owner, parent);
    var modality =
        !sheet
            ? Dialog.ModalityType.MODELESS
            : owner == null
                ? Dialog.ModalityType.APPLICATION_MODAL
                : Dialog.ModalityType.DOCUMENT_MODAL;
    StudioTheme.refreshTree(this);
    var window = new SeeThroughDialog(owner, title, modality);
    frameCard(window, kind == Kind.CARD_WINDOW || sheet && owner != null, sheet && owner != null);
    restoreSheetTitle(window, title, sheet, owner);
    dialog = window;
    dismissed = false;
    window.setDefaultCloseOperation(JDialog.DO_NOTHING_ON_CLOSE);
    window.setContentPane(this);
    window.getRootPane().setDefaultButton(defaultButton());
    applyDialogOutline(window);
    var stopTrackingTheme = StudioTheme.onSwitch(() -> reframe(window));
    // A sheet follows its window when the window moves or resizes, so it never hangs outside it,
    // unless the person has put it somewhere themselves. On macOS the system moves it along too.
    var followOwner =
        new ComponentAdapter() {
          @Override
          public void componentMoved(ComponentEvent event) {
            if (window.isShowing()) place(window, !moved());
          }

          @Override
          public void componentResized(ComponentEvent event) {
            if (window.isShowing()) place(window, !moved());
          }
        };
    if (sheet && owner != null) {
      owner.addComponentListener(followOwner);
      MacSheetOrder.keepInFront(owner, window, this::moved);
    }
    // Decorated windows keep their system title bar and native drop shadow.
    window.setFocusTraversalPolicy(
        new LayoutFocusTraversalPolicy() {
          @Override
          public @Nullable Component getInitialComponent(Window root) {
            return initialControl(root, this);
          }
        });
    window.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosing(WindowEvent event) {
            dismiss();
          }

          @Override
          public void windowClosed(WindowEvent event) {
            stopTrackingTheme.run();
            if (owner != null) owner.removeComponentListener(followOwner);
            if (!dismissed) {
              dismissed = true;
              onDismiss.run();
            }
            DialogFocus.restore(owner, focus);
          }
        });
    if (answersFromFields) answerFieldsIn(window);
    window.pack();
    if (isSheet(window)) {
      place(window, true);
    } else {
      capToScreen(window);
      // Over the window that owns it, not over whichever pane opened it.
      window.setLocationRelativeTo(owner);
    }
    return window;
  }

  /// The window title with a trailing ellipsis removed.
  ///
  /// @throws IllegalArgumentException when the title or the heading is blank, or, in a window with
  ///   a title bar, when the heading only repeats the title
  private String checkedTitle(String title, Kind kind) {
    title = title.strip();
    if (title.endsWith("…")) title = title.substring(0, title.length() - 1).stripTrailing();
    boolean repeats = title.equalsIgnoreCase(headingText().strip());
    if (title.isEmpty() || headingText().isBlank() || repeats && kind != Kind.CARD_WINDOW) {
      throw new IllegalArgumentException("A dialog needs a command title and a distinct heading.");
    }
    return title;
  }

  /// Makes a sheet, or a window opened with [#showCard], a rounded card that floats over its
  /// window, like the pane cards and popovers. The native sheet style is square with a faint edge,
  /// and nothing Studio draws could round a decorated window's corners, so where the screen can
  /// show a see-through window the card is undecorated and draws its own surface, edge and shadow.
  /// Other windows keep their title bar.
  ///
  /// @param wanted whether the window should be a card where the screen allows it
  /// @param sheet whether the window is a sheet over its owner, which keeps the native sheet style
  ///   where it cannot be a card
  private void frameCard(JDialog window, boolean wanted, boolean sheet) {
    card = wanted && translucencySupported(window);
    setOpaque(!card);
    Runnable firstMove = sheet ? () -> MacSheetOrder.letGo(window) : () -> {};
    drag = card ? new CardDrag(this::draggable, firstMove) : null;
    if (drag != null) {
      drag.handle(this);
      if (heading != null) drag.handle(heading);
    }
    if (card) {
      window.setUndecorated(true);
      // Fading the surface's own color keeps its hue, so nothing tinted can show at the corners.
      window.setBackground(ColorFunctions.fade(StudioTheme.color("surface-raised"), 0f));
      window.getRootPane().setOpaque(false);
      // Studio paints the shadow inside the window. The native one would outline the see-through
      // margin as a second, square frame.
      window.getRootPane().putClientProperty("Window.shadow", Boolean.FALSE);
    } else if (sheet) {
      window.getRootPane().putClientProperty("apple.awt.documentModalSheet", Boolean.TRUE);
    }
  }

  /// Whether a press may drag the card: on its heading, or on the card itself where no section is.
  private boolean draggable(Component source, Point point) {
    return source == heading || source == this;
  }

  /// Applies the edge or shadow of the new theme. A card window is packed again, since the room its
  /// shadow needs changes with the theme; a sheet is placed when it next fits.
  private void reframe(JDialog window) {
    applyDialogOutline(window);
    if (card && !isSheet(window) && window.isDisplayable()) window.pack();
  }

  private static boolean translucencySupported(JDialog window) {
    var screen = window.getGraphicsConfiguration();
    return screen != null
        && screen
            .getDevice()
            .isWindowTranslucencySupported(GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT);
  }

  @Override
  protected void paintComponent(Graphics graphics) {
    if (!card) {
      super.paintComponent(graphics);
      return;
    }
    var shadow = Elevation.of("shadow-dialog");
    int arc = UIScale.scale(StudioTheme.px("radius-pane")) * 2;
    int edge = cardEdge(shadow);
    var g = (Graphics2D) graphics.create();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setColor(cardEdgeColor(shadow));
      g.fillRoundRect(0, 0, getWidth(), getHeight(), arc, arc);
      g.setColor(getBackground());
      g.fillRoundRect(
          edge,
          edge,
          getWidth() - 2 * edge,
          getHeight() - 2 * edge,
          arc - 2 * edge,
          arc - 2 * edge);
    } finally {
      g.dispose();
    }
  }

  @Override
  protected void paintChildren(Graphics graphics) {
    if (!card) {
      super.paintChildren(graphics);
      return;
    }
    // Opaque sections may fill the card, but not its edge or its rounded corners.
    int edge = cardEdge(Elevation.of("shadow-dialog"));
    int arc = UIScale.scale(StudioTheme.px("radius-pane")) * 2 - 2 * edge;
    cardClip.setRoundRect(edge, edge, getWidth() - 2 * edge, getHeight() - 2 * edge, arc, arc);
    var g = (Graphics2D) graphics.create();
    try {
      g.clip(cardClip);
      super.paintChildren(g);
    } finally {
      g.dispose();
    }
  }

  /// The color of the card's edge: the shadow's outline where the theme draws one, otherwise
  /// `border-card`. That token, not `border-subtle`, because on Dark `border-subtle` is nearly the
  /// card's own fill and the shadow hardly shows on a dark window, so the card lost its edge.
  static Color cardEdgeColor(Tokens.Shadow shadow) {
    return Elevation.outlined(shadow) ? shadow.color() : StudioTheme.color("border-card");
  }

  private static int cardEdge(Tokens.Shadow shadow) {
    return UIScale.scale(
        Elevation.outlined(shadow) ? shadow.spread() : StudioTheme.px("stroke-hairline"));
  }

  private static void restoreSheetTitle(
      JDialog window, String title, boolean sheet, @Nullable Window owner) {
    if (sheet && owner != null && SystemInfo.isMacOS) {
      // macOS sheets can lose their title; clearing it first forces the native title to refresh.
      String named = title;
      window.addWindowListener(
          new WindowAdapter() {
            @Override
            public void windowOpened(WindowEvent event) {
              window.setTitle("");
              window.setTitle(named);
            }
          });
    }
  }

  private void showPrepared(JDialog window) {
    if (!window.isDisplayable() || dismissed) return;
    if (!blocksReturn()) {
      window.setVisible(true);
      return;
    }
    // Swing dispatches Return to the focused field or button before the root's default binding.
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    KeyEventDispatcher guard =
        event -> keyboard.getFocusedWindow() == window && answerReturn(event);
    keyboard.addKeyEventDispatcher(guard);
    try {
      window.setVisible(true);
    } finally {
      keyboard.removeKeyEventDispatcher(guard);
    }
  }

  /// Takes Return from whichever control has focus, so only the default button answers it: the safe
  /// action or Cancel in a dialog that destroys work, nothing in one that reaches a world or a
  /// server. The window of such a dialog runs every key through it first.
  ///
  /// @return whether the event was Return, and so is used up
  public boolean answerReturn(KeyEvent event) {
    if (event.getKeyCode() != KeyEvent.VK_ENTER && event.getKeyChar() != '\n') return false;
    var answer = defaultButton();
    if (answer != null && event.getID() == KeyEvent.KEY_PRESSED && answer.isEnabled())
      answer.doClick(0);
    return true;
  }

  /// Answers Enter or Escape pressed in a text field of this dialog, if [#answerFromFields] asked
  /// for that. Keys with a modifier, keys for an open menu and a field with its own meaning for
  /// Enter are left alone. The window runs every key through this before the field sees it.
  ///
  /// @return whether the event is used up
  public boolean answerField(KeyEvent event) {
    if (!pressedInOwnField(event)) return false;
    var field = (JTextField) event.getComponent();
    if (event.getKeyCode() == KeyEvent.VK_ESCAPE || event.getKeyChar() == KeyEvent.VK_ESCAPE) {
      if (event.getID() == KeyEvent.KEY_PRESSED) dismiss();
      return true;
    }
    if (event.getKeyCode() != KeyEvent.VK_ENTER && event.getKeyChar() != '\n') return false;
    var binding = field.getInputMap().get(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
    if (!JTextField.notifyAction.equals(binding)) return false;
    if (event.getID() == KeyEvent.KEY_PRESSED && commitText(field)) {
      var answer = defaultButton();
      if (answer != null && Buttons.acts(answer)) answer.doClick(0);
    }
    return true;
  }

  // A key without a modifier in a field of a dialog that asked for this, with no menu open.
  private boolean pressedInOwnField(KeyEvent event) {
    return answersFromFields
        && event.getComponent() instanceof JTextField field
        && SwingUtilities.isDescendingFrom(field, this)
        && event.getModifiersEx() == 0
        && MenuSelectionManager.defaultManager().getSelectedPath().length == 0;
  }

  // What Enter does in the field, done here so the default button is pressed after it.
  private static boolean commitText(JTextField field) {
    if (field instanceof JFormattedTextField formatted) {
      try {
        formatted.commitEdit();
      } catch (ParseException refused) {
        return false;
      }
    }
    field.postActionEvent();
    return true;
  }

  private void answerFieldsIn(JDialog window) {
    var keyboard = KeyboardFocusManager.getCurrentKeyboardFocusManager();
    KeyEventDispatcher answer =
        event -> keyboard.getFocusedWindow() == window && answerField(event);
    window.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowOpened(WindowEvent event) {
            keyboard.addKeyEventDispatcher(answer);
          }

          @Override
          public void windowClosed(WindowEvent event) {
            keyboard.removeKeyEventDispatcher(answer);
          }
        });
  }

  /// Opens content as an undecorated popup near the top of the window that holds `parent`.
  ///
  /// The popup has no title bar and closes when the window loses focus, so a click elsewhere
  /// dismisses it. Whoever shows it closes it by disposing the returned window.
  static JDialog popup(
      @Nullable Component parent,
      JComponent content,
      String title,
      Predicate<JDialog> returnToAnchor) {
    var owner =
        parent instanceof Window window
            ? window
            : parent == null ? null : SwingUtilities.getWindowAncestor(parent);
    var focus = DialogFocus.capture(owner, parent);
    var window = popupWindow(owner, new Popover(content));
    window.setTitle(title);
    window.setBackground(ColorFunctions.fade(StudioTheme.color("surface-raised"), 0f));
    window.pack();
    if (owner != null) {
      int x = owner.getX() + (owner.getWidth() - window.getWidth()) / 2;
      int y = owner.getY() + owner.getHeight() / 8;
      window.setLocation(x, y);
    } else {
      window.setLocationRelativeTo(null);
    }
    window.addWindowListener(
        new WindowAdapter() {
          @Override
          public void windowClosed(WindowEvent event) {
            if (returnToAnchor.test(window))
              DialogFocus.restoreAfterChoice(owner, window, focus, parent);
            else DialogFocus.restore(owner, focus);
          }
        });
    closePopupOnFocusLoss(window);
    window.setVisible(true);
    return window;
  }

  static JDialog popupWindow(@Nullable Window owner, JComponent content) {
    return popupWindow(owner, "", owner == null ? null : owner.getGraphicsConfiguration(), content);
  }

  /// Builds an undecorated, modeless popup with themed content. The caller sizes and shows it. Use
  /// the anchor's screen configuration when the owner spans displays. A null configuration uses the
  /// default screen.
  public static JDialog popupWindow(
      @Nullable Window owner,
      String title,
      @Nullable GraphicsConfiguration configuration,
      JComponent content) {
    StudioTheme.refreshTree(content);
    var window = new PopupWindow(owner, title, configuration);
    window.setUndecorated(true);
    // The content paints its own shadow inside a see-through window. The macOS window shadow
    // would outline those transparent bounds as a second frame around the surface.
    window.getRootPane().putClientProperty("Window.shadow", Boolean.FALSE);
    window.setContentPane(content);
    return window;
  }

  private static final class PopupWindow extends SeeThroughDialog {
    private PopupWindow(
        @Nullable Window owner, String title, @Nullable GraphicsConfiguration configuration) {
      super(owner, title, Dialog.ModalityType.MODELESS, configuration);
    }

    @Override
    public void dispose() {
      // Drain queued Java2D drawing while the translucent popup still owns its native layer.
      // On macOS sync also waits for AppKit. A hierarchy callback can already hold the tree lock,
      // so only add the barrier on the EDT outside that lock.
      if (SystemInfo.isMacOS
          && SwingUtilities.isEventDispatchThread()
          && !Thread.holdsLock(getTreeLock())
          && isDisplayable()
          && !isOpaque()) {
        getToolkit().sync();
      }
      super.dispose();
    }
  }

  static void closePopupOnFocusLoss(JDialog window) {
    window.addWindowFocusListener(
        new WindowAdapter() {
          @Override
          public void windowLostFocus(WindowEvent event) {
            window.dispose();
          }
        });
  }

  @Nullable Component initialControl(Container root, FocusTraversalPolicy policy) {
    if (isFocusCandidate(initialFocus)) return initialFocus;
    var button = defaultButton();
    // Focus starts on the button Return presses, so Space and Return agree; Cancel when none.
    if (blocksReturn() || cancelByDefault) {
      if (isFocusCandidate(button)) return button;
      if (isFocusCandidate(close)) return close;
    }
    var first = policy.getFirstComponent(root);
    for (var next = first; next != null; ) {
      if (next != root
          && !(next instanceof Prose)
          && !(next instanceof JButton)
          && !(next instanceof JScrollPane)
          && isFocusCandidate(next)) {
        return next;
      }
      next = policy.getComponentAfter(root, next);
      if (next == first) break;
    }
    return isFocusCandidate(button) ? button : close;
  }

  private static void applyDialogOutline(JDialog window) {
    if (window.getContentPane() instanceof DialogScaffold scaffold && scaffold.card) {
      // The card draws its own edge. The root pane keeps the room its shadow needs.
      window.getRootPane().setBorder(Elevation.frame("shadow-dialog", "radius-pane"));
      return;
    }
    var elevation = Tokens.get().shadow("shadow-dialog", StudioTheme.current());
    window
        .getRootPane()
        .setBorder(
            elevation.blur() == 0
                ? BorderFactory.createLineBorder(elevation.color(), elevation.spread())
                : null);
  }

  private static boolean isFocusCandidate(@Nullable Component control) {
    return control != null && control.isFocusable() && control.isEnabled() && control.isShowing();
  }

  /// Whether the person has dragged this card since it opened.
  private boolean moved() {
    return drag != null && drag.moved();
  }

  /// Whether a window is a sheet: document modal over the window that owns it. On this JDK the
  /// `apple.awt.documentModalSheet` property only sets the sheet style of the native window; it is
  /// not attached to its owner as a native sheet, so Studio places it and [MacSheetOrder] keeps it
  /// in front.
  private static boolean isSheet(JDialog window) {
    return window.getOwner() != null
        && window.getModalityType() == Dialog.ModalityType.DOCUMENT_MODAL;
  }

  /// Fits a window after it was packed: a sheet inside its owner, anything else on the screen.
  ///
  /// @param centre whether a sheet is centred over its owner, as when it opens or its owner moves
  ///   or resizes, rather than kept where it is, as when only its content changed height: then a
  ///   sheet the builder moved stays where they put it, moving only as far as it must to fit
  private void place(JDialog window, boolean centre) {
    if (!isSheet(window)) {
      capToScreen(window);
      return;
    }
    if (GraphicsEnvironment.isHeadless()) {
      return;
    }
    var owner = window.getOwner();
    // A sheet the person dragged may be on another display than its window.
    var screen = (moved() ? window : owner).getGraphicsConfiguration();
    if (screen == null) {
      capToScreen(window);
      return;
    }
    var frame = owner.getBounds();
    var border = owner.getInsets();
    // Below the owner's title bar, where its content starts.
    var content =
        new Rectangle(
            frame.x + border.left,
            frame.y + border.top,
            frame.width - border.left - border.right,
            frame.height - border.top - border.bottom);
    var bounds =
        sheetBounds(
            moved() ? usableBounds(screen) : content,
            usableBounds(screen),
            window.getPreferredSize(),
            window.getMinimumSize().height,
            centre ? null : window.getLocation());
    if (!bounds.equals(window.getBounds())) {
      window.setBounds(bounds);
      window.validate();
    }
  }

  /// The part of a screen a window may use: its bounds less the menu bar and the Dock.
  static Rectangle usableBounds(GraphicsConfiguration screen) {
    var bounds = screen.getBounds();
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
    return new Rectangle(
        bounds.x + insets.left,
        bounds.y + insets.top,
        bounds.width - insets.left - insets.right,
        bounds.height - insets.top - insets.bottom);
  }

  /// Where a sheet of `size` sits over the content of its owner: inside it and inside the usable
  /// part of the screen. A sheet taller than the space keeps its width and is cut to the space, so
  /// its body scrolls; only an owner shorter than the sheet's least height lets it overhang, and a
  /// sheet wider than its owner overhangs both sides evenly. Both still stay on the screen.
  ///
  /// @param at where the sheet is now, to keep it there as far as it fits, or null to centre it
  static Rectangle sheetBounds(
      Rectangle owner, Rectangle screen, Dimension size, int minimum, @Nullable Point at) {
    var area = owner.intersection(screen);
    if (area.isEmpty()) area = new Rectangle(screen);
    int width = Math.min(size.width, screen.width);
    int height = Math.min(size.height, Math.max(area.height, minimum));
    height = Math.min(height, screen.height);
    int x =
        width > area.width
            ? area.x + (area.width - width) / 2
            : Math.clamp(
                at == null ? area.x + (area.width - width) / 2 : at.x,
                area.x,
                area.x + area.width - width);
    int y =
        height > area.height
            ? area.y
            : Math.clamp(
                at == null ? area.y + (area.height - height) / 2 : at.y,
                area.y,
                area.y + area.height - height);
    x = Math.clamp(x, screen.x, screen.x + screen.width - width);
    y = Math.clamp(y, screen.y, screen.y + screen.height - height);
    return new Rectangle(x, y, width, height);
  }

  private static void capToScreen(JDialog window) {
    if (GraphicsEnvironment.isHeadless()) {
      return;
    }
    var screen = window.getGraphicsConfiguration();
    if (screen == null) {
      return;
    }
    var insets = Toolkit.getDefaultToolkit().getScreenInsets(screen);
    int usable =
        screen.getBounds().height - insets.top - insets.bottom - StudioTheme.px("space-32");
    if (window.getHeight() > usable) {
      window.setSize(window.getWidth(), usable);
    }
  }

  /// The most height a scrolling body is given: what is left of the screen after the dialog's own
  /// chrome. Without a display it is a fixed height, so headless tests lay out the same way.
  private static int maxBodyHeight() {
    if (GraphicsEnvironment.isHeadless()) {
      return 520;
    }
    var bounds = GraphicsEnvironment.getLocalGraphicsEnvironment().getMaximumWindowBounds();
    return Math.max(240, bounds.height - 280);
  }

  private void removeBody() {
    if (host != null) {
      remove(host);
      host = null;
    }
    if (fill != null) {
      remove(fill);
      fill = null;
    }
  }

  private void rebuildButtons() {
    buttons.removeAll();
    for (var button : secondary) {
      buttons.add(button);
    }
    buttons.add(close);
    if (primary != null) {
      buttons.add(primary);
    }
    buttons.revalidate();
  }

  private @Nullable Component middle() {
    return host != null ? host : fill;
  }

  private int visibleHeight(Component component) {
    int height = component.getPreferredSize().height;
    if (component == middle() && component == fill) {
      height = fillHeight();
    }
    return height - 2 * sectionBleed(component);
  }

  private int fillHeight() {
    int rows = fillRows * StudioTheme.px("row-height");
    if (fill instanceof JScrollPane pane && pane.getColumnHeader() != null) {
      rows += StudioTheme.px("header-height");
    }
    return rows;
  }

  private int sectionBleed(Component component) {
    if (component == host) {
      return Focus.width();
    }
    return component == buttons ? buttons.bleed() : 0;
  }

  private List<Component> sections() {
    var sections = new ArrayList<Component>();
    for (var section :
        new Component[] {heading, intro, middle(), command, acknowledgement, buttons, buttonNote}) {
      if (section != null && section.isVisible()) {
        sections.add(section);
      }
    }
    return sections;
  }

  private int gapBefore(Component section) {
    if (section == buttons) return inset();
    // Close under the row, so the note reads as being about the buttons.
    return section == buttonNote ? StudioTheme.px("space-8") : gap();
  }

  private int preferredHeight() {
    var sections = sections();
    int height = 2 * inset();
    for (int index = 0; index < sections.size(); index++) {
      var section = sections.get(index);
      if (section instanceof WidthAware aware) {
        int indent = section == heading ? headingIndent() : 0;
        aware.setWidthHint(width.pixels() - 2 * inset() - indent);
      }
      height += visibleHeight(section) + (index > 0 ? gapBefore(section) : 0);
    }
    return height;
  }

  /// The layout of the scaffold: sections stacked at the inset, each placed so its outline, not its
  /// bounds, sits on the content column.
  private final class Stack implements LayoutManager {
    @Override
    public void addLayoutComponent(String name, Component component) {}

    @Override
    public void removeLayoutComponent(Component component) {}

    @Override
    public Dimension preferredLayoutSize(Container parent) {
      return getPreferredSize();
    }

    @Override
    public Dimension minimumLayoutSize(Container parent) {
      return getMinimumSize();
    }

    @Override
    public void layoutContainer(Container parent) {
      int inset = inset();
      int column = Math.max(1, parent.getWidth() - 2 * inset);
      var sections = sections();
      int natural = preferredHeight();
      int extra = parent.getHeight() - natural;
      int y = inset;
      for (int index = 0; index < sections.size(); index++) {
        var section = sections.get(index);
        int bleed = sectionBleed(section);
        if (index > 0) {
          y += gapBefore(section);
        }
        int indent = section == heading ? headingIndent() : 0;
        if (section instanceof Prose prose) {
          prose.setWidthHint(column - indent);
        }
        if (section instanceof CommandBlock block) {
          block.setWidthHint(column);
        }
        int visible = visibleHeight(section);
        if (section == middle() && extra != 0) {
          visible = Math.max(visible + extra, StudioTheme.px("row-height") * 2);
        }
        section.setBounds(
            inset + indent - bleed, y - bleed, column - indent + 2 * bleed, visible + 2 * bleed);
        if (section == heading && headingMark != null) {
          var mark = headingMark.getPreferredSize();
          int line = heading.getFontMetrics(heading.getFont()).getHeight();
          headingMark.setBounds(inset, y + (line - mark.height) / 2, mark.width, mark.height);
        }
        y += visible;
      }
    }
  }

  /// The scrolling host of a body. It is placed expanded by the focus ring width, and the body
  /// inside it keeps that much clear on every side, so a focus ring never meets a clip.
  static final class BodyHost extends JScrollPane implements Focus.Bleeding {
    private final Track track;

    BodyHost(JComponent body) {
      super(new Track());
      track = (Track) getViewport().getView();
      setBorder(null);
      setHorizontalScrollBarPolicy(HORIZONTAL_SCROLLBAR_NEVER);
      setOpaque(false);
      getViewport().setOpaque(false);
      getVerticalScrollBar().setUnitIncrement(StudioTheme.px("row-height"));
      if (body instanceof Focus.Bleeding bleeding && bleeding.bleed() == Focus.width()) {
        track.add(body);
      } else {
        int pad = Focus.width();
        var holder = new StudioPanel(new BorderLayout());
        holder.setOpaque(false);
        holder.setBorder(Ui.pad(pad, pad, pad, pad));
        holder.add(body);
        track.add(holder);
      }
    }

    @Override
    public int bleed() {
      return Focus.width();
    }

    @Override
    public Dimension getPreferredSize() {
      int content = track.getPreferredSize().height;
      return new Dimension(track.getPreferredSize().width, Math.min(content, maxBodyHeight()));
    }
  }

  /// The view of a body host: as wide as the viewport, as tall as its content.
  private static final class Track extends StudioPanel implements Scrollable {
    Track() {
      super(new BorderLayout());
      setOpaque(false);
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return StudioTheme.px("row-height");
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return orientation == SwingConstants.VERTICAL ? visible.height : visible.width;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
      return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
      return false;
    }
  }

  /// The right aligned row of buttons: wraps to another line, primary last, rather than cutting a
  /// button off.
  static final class ButtonRow extends StudioPanel implements Focus.Bleeding {
    ButtonRow() {
      setOpaque(false);
      setLayout(new Flow());
    }

    @Override
    public int bleed() {
      return Focus.width();
    }

    private List<Component> visible() {
      var shown = new ArrayList<Component>();
      for (var component : getComponents()) {
        if (component.isVisible()) {
          shown.add(component);
        }
      }
      return shown;
    }

    private int gap() {
      return Math.max(0, StudioTheme.px("space-8") - 2 * Focus.width());
    }

    /// Splits the buttons into lines no wider than the row. The last line holds the primary.
    private List<List<Component>> lines(int available) {
      var lines = new ArrayList<List<Component>>();
      var line = new ArrayList<Component>();
      int used = 0;
      for (var button : visible()) {
        int w = button.getPreferredSize().width;
        if (!line.isEmpty() && used + gap() + w > available) {
          lines.add(line);
          line = new ArrayList<>();
          used = 0;
        }
        used += (line.isEmpty() ? 0 : gap()) + w;
        line.add(button);
      }
      if (!line.isEmpty()) {
        lines.add(line);
      }
      return lines;
    }

    private int available() {
      if (getWidth() > 0) {
        return getWidth();
      }
      // The row is placed wider than the content column by the ring on each side.
      int width = Focus.available(this, 0);
      return width > 0 ? width + 2 * bleed() : Integer.MAX_VALUE;
    }

    private final class Flow implements LayoutManager {
      @Override
      public void addLayoutComponent(String name, Component component) {}

      @Override
      public void removeLayoutComponent(Component component) {}

      @Override
      public Dimension preferredLayoutSize(Container parent) {
        int available = available();
        var lines = lines(available);
        int height = 0;
        int width = 0;
        for (var line : lines) {
          int lineHeight = 0;
          int lineWidth = 0;
          for (var button : line) {
            lineHeight = Math.max(lineHeight, button.getPreferredSize().height);
            lineWidth += button.getPreferredSize().width + (lineWidth > 0 ? gap() : 0);
          }
          height += lineHeight + (height > 0 ? gap() : 0);
          width = Math.max(width, lineWidth);
        }
        return new Dimension(width, Math.max(height, StudioTheme.px("control-height")));
      }

      @Override
      public Dimension minimumLayoutSize(Container parent) {
        return preferredLayoutSize(parent);
      }

      @Override
      public void layoutContainer(Container parent) {
        var lines = lines(parent.getWidth());
        int y = 0;
        for (var line : lines) {
          int lineHeight = 0;
          for (var button : line) {
            lineHeight = Math.max(lineHeight, button.getPreferredSize().height);
          }
          int x = parent.getWidth();
          for (int index = line.size() - 1; index >= 0; index--) {
            var button = line.get(index);
            var size = button.getPreferredSize();
            x -= size.width;
            button.setBounds(x, y + (lineHeight - size.height) / 2, size.width, size.height);
            x -= gap();
          }
          y += lineHeight + gap();
        }
      }
    }
  }
}
