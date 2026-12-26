package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.DefaultKeyboardFocusManager;
import java.awt.Dimension;
import java.awt.KeyboardFocusManager;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.event.ActionEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Function;
import javax.swing.Box;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.KeyStroke;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.text.JTextComponent;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.SpanTypesFixture;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.serve.Span;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.EditSaveProgress;
import org.assemblyengine.studio.ui.kit.FormRow;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// An open form takes a module's new pictures without the builder losing their place. The module
/// publishes through its real Studio context, so its failures meet the guard they meet in Studio.
class MemberFormNewPicturesTest {
  private static final List<String> ELEMENTS = List.of("flat_beam", "deep_haunch", "arch");

  private static final class Focus extends DefaultKeyboardFocusManager {
    void own(Component c) {
      setGlobalFocusOwner(c);
      setGlobalPermanentFocusOwner(c);
    }
  }

  /// A submitted value and the answer the writer has yet to give.
  private record Write(Optional<MemberValue> value, Consumer<MemberForm.Submission> done) {}

  @TempDir Path temporary;

  private final Focus focus = new Focus();
  private final List<Component> requested = new ArrayList<>();
  private final List<Write> writes = new ArrayList<>();
  private KeyboardFocusManager previousFocus;
  private SpanTypesFixture fixture;
  private MemberForm form;
  private Registration following = () -> {};
  private JRootPane root;
  private JScrollPane scroll;

  @BeforeEach
  void start() throws Exception {
    fixture = SpanTypesFixture.start(temporary.resolve("site"));
    edt(() -> {
      previousFocus = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(focus);
      StudioTheme.install(Theme.DARK);
      publish(none());
    });
  }

  @AfterEach
  void stop() throws Exception {
    edt(() -> {
      following.close();
      if (form != null) form.dispose();
      KeyboardFocusManager.setCurrentKeyboardFocusManager(previousFocus);
    });
    fixture.close();
  }

  @Test
  void aFormBuiltBeforeThePicturesArrivedTurnsToTilesAndBack() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      assertNotNull(list());

      publish(pictures(1));
      var tiles = tiles();
      assertEquals("flat_beam", tiles.value(), "the written value is the picked tile");
      assertEquals(Optional.of(picture(1)), tiles.choices().getFirst().picture());
      assertNull(find(form, "field-type", ReferenceList.class), "the list is gone");
      press(tiles.tile(1), "ENTER");
      assertEquals(Optional.of(new MemberValue.TextValue("deep_haunch")), writes.getLast().value());
      writes.getLast().done().accept(MemberForm.Submission.APPLIED);
    });
    flush();
    edt(() -> {
      publish(none());
      assertNull(find(form, "field-type", PicturePicker.class));
      assertEquals(
          List.of("deep_haunch"),
          referenceNames(list()),
          "the list shows what was saved while tiles stood there");
    });
  }

  @Test
  void newPicturesRepaintTheTilesThatAreThere() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      publish(pictures(1));
      var tiles = tiles();
      var first = tiles.tile(0);
      focus.own(tiles.focusTarget());

      publish(pictures(2));

      assertSame(tiles, tiles(), "the picker is not built again");
      assertSame(first, tiles.tile(0));
      assertEquals(Optional.of(picture(2)), tiles.choices().getFirst().picture());
      assertSame(tiles.focusTarget(), focus.getFocusOwner());
      assertTrue(requested.isEmpty(), "focus was never moved");
    });
  }

  @Test
  void equalPicturesChangeNothing() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      var list = list();
      publish(none());
      assertSame(list, list(), "a list that stays a list is left alone");

      publish(pictures(1));
      var tiles = tiles();
      var shown = tiles.choices();

      publish(pictures(1));

      assertSame(tiles, tiles());
      for (int i = 0; i < shown.size(); i++)
        assertSame(shown.get(i), tiles.choices().get(i), "the tile's choice was left alone");
    });
  }

  @Test
  void aTileWhosePictureGoesSaysSo() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      publish(pictures(1));
      var tiles = tiles();

      publish(source(element -> Optional.empty()));

      assertSame(tiles, tiles());
      assertEquals(Optional.empty(), tiles.choices().getFirst().picture());
      assertEquals(
          "No picture supplied", tiles.tile(0).getAccessibleContext().getAccessibleDescription());
    });
  }

  @Test
  void typedTextAndFocusInAnotherFieldStayAsTheyAre() throws Exception {
    edt(() -> {
      open(element("flat_beam"), text("name", "north"), text("note", "quiet"));
      var note = field("field-note");
      focus.own(note);
      note.setText("quiet but not yet sav");
      note.select(2, 7);

      publish(pictures(1));
      publish(pictures(2));
      publish(none());

      assertSame(note, field("field-note"), "the field was not built again");
      assertEquals("quiet but not yet sav", note.getText());
      assertEquals(2, note.getSelectionStart());
      assertEquals(7, note.getSelectionEnd());
      assertSame(note, focus.getFocusOwner());
      assertTrue(requested.isEmpty(), "focus was never moved");
      assertTrue(writes.isEmpty(), "nothing was written for the builder");
    });
  }

  @Test
  void theFocusedFieldStaysWhereItIsWhenTheRowsAboveItGrow() throws Exception {
    edt(() -> {
      open(tallForm());
      size(200);
      var note = field("field-note");
      focus.own(note);
      scrollTo(note, 150);
      int onScreen = yInViewport(note);
      int scrolled = position().y;
      assertTrue(rowsInView(), "part of the setting that changes is still in view");

      publish(pictures(1));
      assertEquals(onScreen, yInViewport(note), "the tiles took room above, not below");
      assertTrue(position().y > scrolled);

      publish(none());
      assertEquals(onScreen, yInViewport(note));
      assertEquals(scrolled, position().y);
    });
  }

  @Test
  void settingsScrolledPastDoNotPushTheViewWhenTheyGrow() throws Exception {
    edt(() -> {
      open(tallForm());
      size(100);
      var last = field("field-last");
      scrollTo(last, 0);
      int onScreen = yInViewport(last);

      publish(pictures(1));
      scroll.validate();

      assertEquals(onScreen, yInViewport(last));
    });
  }

  @Test
  void aViewAtTheTopStaysAtTheTop() throws Exception {
    edt(() -> {
      open(tallForm());
      size(200);

      publish(pictures(1));

      assertEquals(new Point(0, 0), position());
    });
  }

  @Test
  void focusOnTheListMovesToThePickedTileAndBack() throws Exception {
    edt(() -> {
      open(element("deep_haunch"));
      focus.own(list().focusTarget());

      publish(pictures(1));
      var picked = tiles().tile(1);
      assertEquals(List.of(picked), requested);
      assertSame(picked, focus.getFocusOwner());

      publish(none());
      assertSame(list().focusTarget(), focus.getFocusOwner());
    });
  }

  @Test
  void focusOnTheSettingsResetStaysOnItsReset() throws Exception {
    edt(() -> {
      open(optional("flat_beam"));
      var reset = find(form, "remove-type--1", JButton.class);
      focus.own(reset);

      publish(pictures(1));

      var next = find(form, "remove-type--1", JButton.class);
      assertNotSame(reset, next);
      assertEquals(List.of(next), requested);
    });
  }

  @Test
  void aSavesAnswerIsAwaitedBeforeTheListIsReplaced() throws Exception {
    edt(() -> {
      open(element("flat_beam"), text("name", "north"));
      var name = field("field-name");
      name.setText("south");
      name.postActionEvent();
      assertEquals(1, writes.size());

      publish(pictures(1));
      assertNotNull(list(), "a save is on its way");

      writes.getLast().done().accept(MemberForm.Submission.APPLIED);
    });
    flush();
    edt(() -> assertEquals("flat_beam", tiles().value()));
  }

  @Test
  void theListStaysWhileTheBuilderPicksFromTheView() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      var closed = new ArrayList<String>();
      form.onPickReference((picked, cancelled) -> () -> closed.add("pick"));
      var list = list();
      list.runAction("inspector.pickReference");

      publish(pictures(1));
      assertSame(list, list(), "a pick is under way");
      assertTrue(list.pickBanner().isVisible());
      assertTrue(closed.isEmpty());

      list.runAction("inspector.cancelPick");
    });
    flush();
    edt(() -> assertNotNull(tiles()));
  }

  @Test
  void aRefusalAndSaveFeedbackStayUnderTheSettingAcrossTheSwitch() throws Exception {
    edt(() -> {
      publish(pictures(1));
      open(element("flat_beam"), text("name", "north"));
      tiles().tile(1).doClick();
      writes.getLast().done().accept(new MemberForm.Submission(false, "No room for deep_haunch."));
      // The document can still be saving once the write has been answered.
      form.saveProgress("type", EditSaveProgress.WAITING);

      publish(none());

      var refusal = find(form, "refusal-type", JTextComponent.class);
      assertTrue(refusal.isVisible());
      assertEquals("No room for deep_haunch.", refusal.getText());
      var status = find(form, "inspectorSavingEdit", JTextComponent.class).getParent();
      var rows = refusal.getParent().getParent();
      assertSame(rows, status.getParent());
      assertEquals(
          rows.getComponentZOrder(refusal.getParent()) - 1,
          rows.getComponentZOrder(status),
          "the save feedback stands right above the refusal");
    });
  }

  @Test
  void aFormLaidOutAgainAsksOnceForEachTile() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      form.pictures(member -> fixture.context.pictures("test_span", member));
      var asked = new ArrayList<String>();

      publish(
          source(element -> {
            asked.add(element);
            return Optional.of(picture(1));
          }));

      assertNotNull(tiles());
      assertEquals(ELEMENTS, asked, "the rows of the earlier layout are forgotten");
    });
  }

  @Test
  void aReplacedListIsNoLongerWhereCommandsGo() throws Exception {
    edt(() -> {
      open(element("flat_beam"));
      form.onPickReference((picked, cancelled) -> () -> {});
      var list = list();
      list.dispatchEvent(
          new MouseEvent(list, MouseEvent.MOUSE_PRESSED, 0, 0, 1, 1, 1, false, MouseEvent.BUTTON1));
      assertTrue(form.canRunAction("inspector.pickReference"));

      publish(pictures(1));

      assertFalse(form.canRunAction("inspector.pickReference"), "the list is gone");
    });
  }

  @Test
  void theRowsThatReplaceOthersStandOnTheSameEdge() throws Exception {
    edt(() -> {
      open(element("flat_beam"), text("name", "north"));

      publish(pictures(1));

      for (var row : tiles().getParent().getComponents())
        if (row instanceof JComponent part && !(row instanceof Box.Filler))
          assertEquals(Component.LEFT_ALIGNMENT, part.getAlignmentX(), row.toString());
    });
  }

  @Test
  void aModuleThatFailsToAnswerLeavesTheFormWorking() throws Exception {
    edt(() -> {
      open(element("flat_beam"), text("name", "north"));
      publish(pictures(1));
      var tiles = tiles();

      publish(
          source(element -> {
            throw new IllegalStateException("no drawing");
          }));
      assertSame(tiles, tiles(), "a tile that can't be drawn is still a choice");
      assertEquals(Optional.empty(), tiles.choices().getFirst().picture());

      publish(
          new Contributions.ElementPictures() {
            @Override
            public boolean pictures(String kind, String member) {
              throw new NoClassDefFoundError("gone");
            }

            @Override
            public Optional<Picture> picture(String element) {
              return Optional.empty();
            }
          });
      assertNotNull(list(), "the setting keeps its list");
      assertNotNull(field("field-name"));

      publish(pictures(2));
      assertEquals(Optional.of(picture(2)), tiles().choices().getFirst().picture());
    });
  }

  @Test
  void anElementFieldOfARowTurnsToTilesBesideItsOtherFields() throws Exception {
    edt(() -> {
      open(
          records(
              List.of(new Member.Field("note", MemberType.RESOURCE_ID, false, List.of())),
              Map.of("note", new MemberValue.TextValue("test:old"))));
      var note = field("field-parts-0-note");
      focus.own(note);
      note.setText("new, not yet saved");

      publish(pictures(1));

      var tiles =
          assertInstanceOf(
              PicturePicker.class, find(form, "field-parts-0-type", PicturePicker.class));
      assertEquals("arch", tiles.value());
      assertSame(note, field("field-parts-0-note"));
      assertEquals("new, not yet saved", note.getText());
      assertSame(note, focus.getFocusOwner());
      var widths = rows(form).stream().map(r -> r.label().getPreferredSize().width).toList();
      assertEquals(2, widths.size());
      assertEquals(widths.getFirst(), widths.getLast(), "the new row lines up with the others");

      publish(none());
      assertNotNull(find(form, "field-parts-0-type", ReferenceList.class));
      assertSame(note, field("field-parts-0-note"));
    });
  }

  /// Every place a list and tiles can stand: a setting of its own, a field of a row and a field
  /// inside a shape's row, which insets its own fields.
  private static List<Member> placements() {
    var box =
        new MemberValue.BoxValue(
            new Span(
                new org.assemblyengine.studio.serve.Point(0, 0, 0),
                new org.assemblyengine.studio.serve.Point(3, 0, 3)));
    return List.of(
        element("flat_beam"),
        records(
            List.of(new Member.Field("note", MemberType.RESOURCE_ID, false, List.of())),
            Map.of("note", new MemberValue.TextValue("test:old"))),
        records(
            List.of(new Member.Field("area", MemberType.BOX, true, List.of())),
            Map.of("area", box)));
  }

  /// One row of a record setting that has a type beside `other`.
  private static Member records(List<Member.Field> other, Map<String, MemberValue> values) {
    var fields = new ArrayList<Member.Field>();
    fields.add(new Member.Field("type", MemberType.ELEMENT, true, List.of()));
    fields.addAll(other);
    var row = new java.util.LinkedHashMap<>(values);
    row.put("type", new MemberValue.TextValue("arch"));
    return new Member(
        "parts",
        MemberType.RECORDS,
        false,
        List.of(),
        fields,
        Optional.of(EarthworkFixture.written(new MemberValue.RecordsValue(List.of(row)))));
  }

  @Test
  void aSwitchedFormLooksAsOneBuiltThatWayWould() throws Exception {
    // At the narrower width the tiles fit in fewer columns.
    for (int width : new int[] {360, 240}) {
      for (var member : placements()) {
        for (boolean toTiles : new boolean[] {true, false}) {
          var from = toTiles ? none() : pictures(1);
          var to = toTiles ? pictures(1) : none();
          var switched = painted(member, width, from, to);
          var fresh = painted(member, width, to, null);
          assertSamePixels(fresh, switched, member.name() + " to tiles " + toTiles + " " + width);
        }
      }
    }
  }

  /// A form built with `first` and then, unless it is null, given `second`, once it has settled.
  private BufferedImage painted(
      Member member,
      int width,
      Contributions.ElementPictures first,
      Contributions.ElementPictures second)
      throws Exception {
    edt(() -> {
      publish(first);
      open(member, text("name", "test:north"));
      size(width, 900);
    });
    settle();
    if (second != null) {
      edt(() -> publish(second));
      settle();
    }
    var image = new BufferedImage[1];
    edt(() -> {
      image[0] = paint();
      close();
    });
    return image[0];
  }

  /// Lays out until nothing asks again. With no window, nothing validates a revalidated tree.
  private void settle() throws Exception {
    for (int pass = 0; pass < 3; pass++) edt(() -> root.validate());
  }

  private void close() {
    following.close();
    form.dispose();
  }

  private BufferedImage paint() {
    var image = new BufferedImage(form.getWidth(), form.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      form.paint(g);
    } finally {
      g.dispose();
    }
    return image;
  }

  private static void assertSamePixels(BufferedImage expected, BufferedImage actual, String what) {
    assertEquals(expected.getWidth(), actual.getWidth(), what);
    assertEquals(expected.getHeight(), actual.getHeight(), what);
    for (int x = 0; x < expected.getWidth(); x++)
      for (int y = 0; y < expected.getHeight(); y++)
        assertEquals(expected.getRGB(x, y), actual.getRGB(x, y), what + " at " + x + "," + y);
  }

  private void publish(Contributions.ElementPictures pictures) {
    fixture.context.pictures(pictures);
  }

  private void open(Member... members) {
    MemberForm.SettingPictures pictures = member -> fixture.context.pictures("test_span", member);
    form =
        MemberForm.elementSettings(
            List.of(members),
            new MemberForm.References(ELEMENTS, Map.of(), pictures, null),
            null,
            (member, value, current, done) -> writes.add(new Write(value, done)),
            action -> {},
            MemberPresentation::fallback,
            new ElementShapes(),
            null,
            target -> {
              requested.add(target);
              focus.own(target);
            },
            new MemberForm.ElementControls(
                null, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
            null);
    following = fixture.context.onPicturesChanged(form::refreshPictures);
  }

  private static Member[] tallForm() {
    var members = new ArrayList<Member>();
    members.add(element("flat_beam"));
    for (var name : List.of("a", "b", "c", "d")) members.add(text(name, name));
    members.add(text("note", "quiet"));
    for (var name : List.of("e", "f", "g", "h", "i", "j", "k")) members.add(text(name, name));
    members.add(text("last", "end"));
    return members.toArray(Member[]::new);
  }

  /// Lays the form out in a scroll pane as the Inspector does, `height` pixels tall.
  private void size(int height) {
    size(360, height);
  }

  private void size(int width, int height) {
    var page = new Page();
    page.add(form, BorderLayout.NORTH);
    scroll = new JScrollPane(page);
    scroll.setBorder(null);
    root = new JRootPane();
    root.getContentPane().add(scroll);
    // A lightweight peer makes validate lay the tree out, with no window. It needs a parent.
    new JPanel().add(root);
    root.addNotify();
    root.setSize(width, height);
    root.validate();
    scroll.validate();
  }

  /// A page as wide as its viewport, like the Inspector's.
  private static final class Page extends JPanel implements Scrollable {
    Page() {
      super(new BorderLayout());
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
      return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
      return 1;
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
      return 1;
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

  private Point position() {
    return scroll.getViewport().getViewPosition();
  }

  /// Scrolls so that `target` stands `below` pixels under the top of the view.
  private void scrollTo(Component target, int below) {
    var page = scroll.getViewport().getView();
    int y = SwingUtilities.convertPoint(target.getParent(), target.getLocation(), page).y;
    scroll.getViewport().setViewPosition(new Point(0, Math.max(0, y - below)));
    assertTrue(position().y > 0, "there is something to scroll past");
  }

  /// Whether any of the first setting's list is on screen.
  private boolean rowsInView() {
    var list = list();
    var bounds =
        SwingUtilities.convertRectangle(
            list.getParent(), list.getBounds(), scroll.getViewport().getView());
    return bounds.intersects(scroll.getViewport().getViewRect());
  }

  private int yInViewport(Component target) {
    return SwingUtilities.convertPoint(
            target.getParent(), target.getLocation(), scroll.getViewport())
        .y;
  }

  private PicturePicker tiles() {
    return assertInstanceOf(PicturePicker.class, find(form, "field-type", PicturePicker.class));
  }

  private ReferenceList list() {
    return assertInstanceOf(ReferenceList.class, find(form, "field-type", ReferenceList.class));
  }

  private JTextField field(String name) {
    return assertInstanceOf(JTextField.class, find(form, name, JTextField.class));
  }

  private static List<String> referenceNames(ReferenceList list) {
    var model = findType(list, JList.class).getModel();
    var found = new ArrayList<String>();
    for (int i = 0; i < model.getSize(); i++)
      found.add(((ReferenceList.Reference) model.getElementAt(i)).name());
    return found;
  }

  private static Member element(String value) {
    return member("type", MemberType.ELEMENT, true, new MemberValue.TextValue(value));
  }

  private static Member optional(String value) {
    return member("type", MemberType.ELEMENT, false, new MemberValue.TextValue(value));
  }

  private static Member text(String name, String value) {
    return member(name, MemberType.RESOURCE_ID, true, new MemberValue.TextValue(value));
  }

  private static Member member(String name, MemberType type, boolean required, MemberValue value) {
    return new Member(
        name, type, required, List.of(), List.of(), Optional.of(EarthworkFixture.written(value)));
  }

  private static Picture picture(int width) {
    return new Picture(
        width,
        1,
        List.of(new Picture.Stroke(List.of(new Picture.Point(0, 0), new Picture.Point(width, 1)))));
  }

  private static Contributions.ElementPictures pictures(int width) {
    return source(element -> Optional.of(picture(width)));
  }

  private static Contributions.ElementPictures source(Function<String, Optional<Picture>> draw) {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return member.equals("type") || member.equals("parts");
      }

      @Override
      public Optional<Picture> picture(String element) {
        return draw.apply(element);
      }
    };
  }

  private static Contributions.ElementPictures none() {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return false;
      }

      @Override
      public Optional<Picture> picture(String element) {
        return Optional.empty();
      }
    };
  }

  private static void press(JComponent component, String key) {
    var binding = component.getInputMap().get(KeyStroke.getKeyStroke(key));
    component.getActionMap().get(binding).actionPerformed(new ActionEvent(component, 0, key));
  }

  private static List<FormRow> rows(Container from) {
    var found = new ArrayList<FormRow>();
    for (var child : from.getComponents()) {
      if (child instanceof FormRow row) found.add(row);
      else if (child instanceof Container container) found.addAll(rows(container));
    }
    return found;
  }

  private static <T extends Component> T find(Component component, String name, Class<T> type) {
    if (name.equals(component.getName()) && type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, name, type);
        if (found != null) return found;
      }
    return null;
  }

  private static <T extends Component> T findType(Component component, Class<T> type) {
    if (type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = findType(child, type);
        if (found != null) return found;
      }
    return null;
  }

  private static void flush() throws Exception {
    for (int i = 0; i < 3; i++) SwingUtilities.invokeAndWait(() -> {});
  }

  private static void edt(Runnable work) throws Exception {
    SwingUtilities.invokeAndWait(work);
  }
}
