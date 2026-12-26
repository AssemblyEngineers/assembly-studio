package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import javax.swing.BoxLayout;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.extensions.SpanTypesFixture;
import org.assemblyengine.studio.extensions.SpanTypesModule;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StudioPanel;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/// The picture picker: an element setting a test extension says it pictures is picked from tiles,
/// by keyboard as well as by pointer. Every other element setting keeps its list.
class PicturePickerTest {
  private static final Path OUT =
      Path.of(System.getProperty("studio.screenshots", "build/screenshots"));
  private static final List<String> ELEMENTS =
      List.of("route3", "stacked_aqueduct", "flat_beam", "deep_haunch");

  @TempDir Path temporary;

  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsThePicturesATestExtensionSupplies(Theme theme) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var shot = new BufferedImage(360, 260, BufferedImage.TYPE_INT_RGB);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var form = form(new ArrayList<>());
        form.pictures(pictures(fixture, SpanTypesModule.SPAN));
        var picker = picker(form);
        assertEquals(
            ELEMENTS,
            picker.choices().stream().map(PicturePicker.Choice::name).toList(),
            "the tiles offer what the list would");
        assertEquals(Optional.empty(), picker.choices().getFirst().picture());
        for (var choice : picker.choices())
          assertEquals(
              fixture
                  .context
                  .pictures(SpanTypesModule.SPAN, SpanTypesModule.TYPE)
                  .orElseThrow()
                  .apply(choice.name()),
              choice.picture(),
              "each tile shows the extension's own picture");
        assertEquals("stacked_aqueduct", picker.value());
        var host = new StudioPanel(new BorderLayout());
        StudioTheme.bg(host, "surface-panel");
        host.add(form, BorderLayout.NORTH);
        host.setSize(shot.getWidth(), shot.getHeight());
        layout(host);
        var g = shot.createGraphics();
        try {
          host.paint(g);
        } finally {
          g.dispose();
        }
        assertTrue(picker.tile(0).getHeight() > 0, "the tiles are laid out");
        form.dispose();
      });
      Files.createDirectories(OUT);
      ImageIO.write(
          shot,
          "png",
          OUT.resolve("picture-picker-" + theme.name().toLowerCase(Locale.ROOT) + ".png").toFile());
    }
  }

  /// A written name the site has no element for, at full width, and the tiles wrapped in a narrow
  /// Inspector, each shot in every theme.
  @ParameterizedTest
  @EnumSource(Theme.class)
  void showsANotFoundTileAndTheNarrowLayout(Theme theme) throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      var missing = new BufferedImage(360, 300, BufferedImage.TYPE_INT_RGB);
      var narrow = new BufferedImage(240, 360, BufferedImage.TYPE_INT_RGB);
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(theme);
        var gone = form("type", "old_arch", new ArrayList<>());
        gone.pictures(pictures(fixture, SpanTypesModule.SPAN));
        assertTrue(picker(gone).choices().getLast().missing());
        shoot(gone, missing);
        gone.dispose();
        var tight = form(new ArrayList<>());
        tight.pictures(pictures(fixture, SpanTypesModule.SPAN));
        shoot(tight, narrow);
        var picker = picker(tight);
        assertTrue(picker.tile(0).getY() < picker.tile(2).getY(), "the tiles wrap");
        tight.dispose();
      });
      Files.createDirectories(OUT);
      String name = theme.name().toLowerCase(Locale.ROOT);
      ImageIO.write(
          missing, "png", OUT.resolve("picture-picker-missing-" + name + ".png").toFile());
      ImageIO.write(narrow, "png", OUT.resolve("picture-picker-narrow-" + name + ".png").toFile());
    }
  }

  private static void shoot(MemberForm form, BufferedImage shot) {
    var host = new StudioPanel(new BorderLayout());
    StudioTheme.bg(host, "surface-panel");
    // The Inspector's own inset, so the heading is not cut at the edge.
    int pad = StudioTheme.px("space-8");
    host.setBorder(org.assemblyengine.studio.ui.Ui.pad(pad, pad, pad, pad));
    host.add(form, BorderLayout.NORTH);
    host.setSize(shot.getWidth(), shot.getHeight());
    layout(host);
    var g = shot.createGraphics();
    try {
      host.paint(g);
    } finally {
      g.dispose();
    }
  }

  @Test
  void arrowKeysMoveAndSpaceOrReturnPicksWithoutAPointer() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var edits = new ArrayList<Optional<MemberValue>>();
        var form = form(edits);
        form.pictures(pictures(fixture, SpanTypesModule.SPAN));
        var picker = picker(form);
        var first = picker.focusTarget();
        assertEquals(picker.tile(1), first, "Tab enters at the picked tile");
        assertTrue(first.isFocusable());
        assertTrue(!picker.tile(2).isFocusable(), "the picker is one stop in the tab order");
        press(first, "RIGHT");
        assertTrue(picker.tile(2).isFocusable(), "the arrow moved to the next tile");
        assertTrue(edits.isEmpty(), "moving never writes the design");
        press(picker.tile(2), "ENTER");
        assertEquals(List.of(Optional.of(new MemberValue.TextValue("flat_beam"))), edits);
        assertEquals("flat_beam", picker.value());
        press(picker.tile(2), "END");
        press(picker.tile(3), "SPACE");
        assertEquals(Optional.of(new MemberValue.TextValue("deep_haunch")), edits.getLast());
        form.dispose();
      });
    }
  }

  @Test
  void aSettingTheExtensionDoesNotPictureKeepsItsReferenceList() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        // A road names an element too, and a pictured one at that, but it is no type setting.
        var road = form("road", "route3", new ArrayList<>());
        road.pictures(pictures(fixture, SpanTypesModule.SPAN));
        assertNull(named(road, "field-road", PicturePicker.class));
        assertNotNull(
            named(road, "field-road", org.assemblyengine.studio.ui.kit.ReferenceList.class));
        road.dispose();
        // The same setting name on another kind of element is not the one pictured either.
        var other = form(new ArrayList<>());
        other.pictures(pictures(fixture, "test_piece"));
        assertNull(named(other, "field-type", PicturePicker.class));
        other.dispose();
      });
    }
  }

  @Test
  void aWrittenTypeThatNamesNoElementStaysPickedAndIsMarkedMissing() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var form = form("type", "old_arch", new ArrayList<>());
        form.pictures(pictures(fixture, SpanTypesModule.SPAN));
        var picker = picker(form);
        assertEquals("old_arch", picker.value(), "the written value is never hidden");
        var written = picker.choices().getLast();
        assertEquals("old_arch", written.name());
        assertTrue(written.missing(), "a name the site doesn't have is marked missing");
        assertTrue(
            picker.choices().stream()
                .filter(choice -> !choice.name().equals("old_arch"))
                .noneMatch(PicturePicker.Choice::missing));
        assertEquals(
            "No element named old_arch in this site. Choose another.", picker.missingMessage());
        assertEquals(
            "Not found",
            picker
                .tile(picker.choices().size() - 1)
                .getAccessibleContext()
                .getAccessibleDescription());
        form.dispose();
      });
    }
  }

  @Test
  void aNarrowInspectorShowsFewerColumnsSoEveryNameFits() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var form = form(new ArrayList<>());
        form.pictures(pictures(fixture, SpanTypesModule.SPAN));
        var picker = picker(form);
        for (int width : new int[] {240, 360}) {
          form.setSize(width, 600);
          layout(form);
          for (int i = 0; i < picker.choices().size(); i++)
            assertTrue(
                picker.tile(i).getWidth() >= picker.tile(i).getPreferredSize().width,
                picker.choices().get(i).name() + " fits its tile at " + width);
          if (width == 240)
            assertTrue(picker.tile(0).getY() < picker.tile(2).getY(), "it wraps when narrow");
        }
        form.dispose();
      });
    }
  }

  @Test
  void anOptionalPicturedSettingIsClearedFromTheTilesAsTheListAllows() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> {
        StudioTheme.install(Theme.DARK);
        var actions = new ArrayList<String>();
        var member =
            new Member(
                "type",
                MemberType.ELEMENT,
                false,
                List.of(),
                List.of(),
                Optional.of(EarthworkFixture.written(new MemberValue.TextValue("flat_beam"))));
        var form =
            new MemberForm(
                List.of(member),
                ELEMENTS,
                null,
                (name, value, current, done) -> done.accept(MemberForm.Submission.APPLIED),
                actions::add);
        form.pictures(pictures(fixture, SpanTypesModule.SPAN));
        var picker = picker(form);
        assertEquals("flat_beam", picker.value());
        press(picker.focusTarget(), "DELETE");
        assertEquals(List.of("inspector.removeSetting"), actions, "Delete clears the setting");
        press(picker.focusTarget(), "BACK_SPACE");
        assertEquals(2, actions.size(), "so does Backspace");
        form.dispose();
      });
    }
  }

  @Test
  void withoutPicturesTheSettingKeepsItsReferenceList() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = form(new ArrayList<>());
      assertNull(named(form, "field-type", PicturePicker.class));
      assertNotNull(
          named(form, "field-type", org.assemblyengine.studio.ui.kit.ReferenceList.class));
      form.dispose();
    });
  }

  private static MemberForm.SettingPictures pictures(SpanTypesFixture fixture, String kind) {
    return member -> fixture.context.pictures(kind, member);
  }

  private static MemberForm form(List<Optional<MemberValue>> edits) {
    return form("type", "stacked_aqueduct", edits);
  }

  private static MemberForm form(String name, String value, List<Optional<MemberValue>> edits) {
    var member =
        new Member(
            name,
            MemberType.ELEMENT,
            true,
            List.of(),
            List.of(),
            Optional.of(EarthworkFixture.written(new MemberValue.TextValue(value))));
    return new MemberForm(
        List.of(member),
        ELEMENTS,
        null,
        (written, next, current, done) -> {
          assertEquals(name, written);
          edits.add(next);
          done.accept(MemberForm.Submission.APPLIED);
        },
        action -> {});
  }

  private static PicturePicker picker(MemberForm form) {
    return assertInstanceOf(PicturePicker.class, named(form, "field-type", PicturePicker.class));
  }

  private static void press(JComponent component, String key) {
    // Space on a focused button is the look and feel's press and release, which is a click.
    if (key.equals("SPACE")) {
      assertNotNull(component.getInputMap().get(KeyStroke.getKeyStroke("pressed SPACE")));
      ((javax.swing.AbstractButton) component).doClick();
      return;
    }
    var binding = component.getInputMap().get(KeyStroke.getKeyStroke(key));
    assertNotNull(binding, key);
    component.getActionMap().get(binding).actionPerformed(new ActionEvent(component, 0, key));
  }

  @Test
  void tilesMeasuredWithNoSizeKeepTheirColumns() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var picker = tiles();
      var wide = picker.getPreferredSize();

      layout(picker);

      assertEquals(wide, picker.getPreferredSize());
    });
  }

  @Test
  void tilesInANarrowPaneAskForTheHeightOfTheirColumns() throws Exception {
    var holder = new JPanel();
    var picker = new PicturePicker[1];
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      picker[0] = tiles();
      holder.setLayout(new BoxLayout(holder, BoxLayout.Y_AXIS));
      holder.add(picker[0]);
      // Wide enough for one of these tiles, not two.
      holder.setSize(picker[0].tile(0).getPreferredSize().width + 16, 600);
      // With no window, nothing validates the tree without being asked.
      new JPanel().add(holder);
      holder.addNotify();
      holder.validate();
    });
    SwingUtilities.invokeAndWait(holder::validate);
    SwingUtilities.invokeAndWait(() -> {
      assertEquals(ELEMENTS.size(), rows(picker[0]), "a tile to a row");
      assertEquals(picker[0].getPreferredSize().height, picker[0].getHeight());
    });
  }

  @Test
  void tabbingByHandFindsNoStopOnThePickerItself() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);

      assertFalse(tiles().isFocusable());
    });
  }

  @Test
  void aChangedPictureIsPaintedOnItsTile() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var changed = tiles(Optional.of(line(1)));
      var before = painted(changed);

      changed.setPictures(name -> Optional.of(line(4)));

      var after = painted(changed);
      assertFalse(Arrays.equals(before, after));
      assertArrayEquals(painted(tiles(Optional.of(line(4)))), after, "as if built with it");
    });
  }

  @Test
  void aMissingNameKeepsItsMarkWhenPicturesChange() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var picker =
          new PicturePicker(
              "Type",
              List.of(
                  new PicturePicker.Choice("arch", "arch", Optional.empty()),
                  new PicturePicker.Choice("gone", "gone", Optional.empty(), true)),
              "gone");

      picker.setPictures(name -> Optional.of(line(1)));

      var missing = picker.choices().get(1);
      assertTrue(missing.missing());
      assertEquals(Optional.empty(), missing.picture());
      assertEquals("Not found", picker.tile(1).getAccessibleContext().getAccessibleDescription());
      assertNotNull(picker.missingMessage());
    });
  }

  private static Contributions.Picture line(int width) {
    return new Contributions.Picture(
        width,
        1,
        List.of(
            new Contributions.Picture.Stroke(
                List.of(
                    new Contributions.Picture.Point(0, 0),
                    new Contributions.Picture.Point(width, 1)))));
  }

  /// The first tile's pixels at the size it asks for.
  private static int[] painted(PicturePicker picker) {
    picker.setSize(picker.getPreferredSize());
    layout(picker);
    var tile = picker.tile(0);
    var image = new BufferedImage(tile.getWidth(), tile.getHeight(), BufferedImage.TYPE_INT_RGB);
    var g = image.createGraphics();
    try {
      tile.paint(g);
    } finally {
      g.dispose();
    }
    return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
  }

  private static PicturePicker tiles() {
    return tiles(Optional.empty());
  }

  private static PicturePicker tiles(Optional<Contributions.Picture> picture) {
    return new PicturePicker(
        "Type",
        ELEMENTS.stream()
            .map(name -> new PicturePicker.Choice(name, "Stacked aqueduct", picture))
            .toList(),
        null);
  }

  private static long rows(PicturePicker picker) {
    return IntStream.range(0, ELEMENTS.size())
        .map(index -> picker.tile(index).getY())
        .distinct()
        .count();
  }

  private static <T extends Component> T named(Component component, String name, Class<T> type) {
    if (name.equals(component.getName()) && type.isInstance(component)) return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = named(child, name, type);
        if (found != null) return found;
      }
    return null;
  }

  private static void layout(Component component) {
    component.doLayout();
    if (component instanceof Container container)
      for (var child : container.getComponents()) layout(child);
  }
}
