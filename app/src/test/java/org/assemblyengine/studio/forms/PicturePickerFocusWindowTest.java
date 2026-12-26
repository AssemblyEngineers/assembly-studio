package org.assemblyengine.studio.forms;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.KeyboardFocusManager;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import javax.swing.JFrame;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.extensions.SpanTypesFixture;
import org.assemblyengine.studio.serve.Member;
import org.assemblyengine.studio.serve.MemberType;
import org.assemblyengine.studio.serve.MemberValue;
import org.assemblyengine.studio.shapes.ElementShapes;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// In a real window, focus in an empty element setting rests on the picker when tiles replace its
/// list, and real Return, Space, Tab and arrow keys do from there what the picker promises.
class PicturePickerFocusWindowTest {
  @TempDir Path temporary;

  private JFrame frame;
  private MemberForm form;
  private Registration following = () -> {};
  private final List<MemberValue> writes = new ArrayList<>();

  @AfterEach
  void close() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      if (form != null) form.dispose();
      if (frame != null) frame.dispose();
    });
  }

  @Test
  void focusRestsOnThePickerAndKeysGoOnFromThere() throws Exception {
    try (var fixture = SpanTypesFixture.start(temporary.resolve("site"))) {
      SwingUtilities.invokeAndWait(() -> open(fixture));
      await(() -> frame.isFocused(), "the window to take focus");
      SwingUtilities.invokeAndWait(
          () -> named(ReferenceList.class).focusTarget().requestFocusInWindow());
      await(() -> owner() == named(ReferenceList.class).focusTarget(), "focus in the empty list");

      SwingUtilities.invokeAndWait(() -> fixture.context.pictures(pictures()));
      await(() -> owner() instanceof PicturePicker, "focus on the picker");

      key(KeyEvent.VK_ENTER, 0);
      key(KeyEvent.VK_SPACE, 0);
      SwingUtilities.invokeAndWait(() -> assertTrue(writes.isEmpty(), "nothing was picked"));
      key(KeyEvent.VK_TAB, 0);
      await(() -> owner() == named(PicturePicker.class).tile(0), "Tab to reach the first tile");

      key(KeyEvent.VK_TAB, InputEvent.SHIFT_DOWN_MASK);
      await(() -> isNamed("before"), "Shift+Tab to pass the picker by");
      key(KeyEvent.VK_TAB, 0);
      await(() -> owner() == named(PicturePicker.class).tile(0), "Tab by hand to reach a tile");

      SwingUtilities.invokeAndWait(
          () -> named(PicturePicker.class).landing().requestFocusInWindow());
      await(() -> owner() instanceof PicturePicker, "focus back on the picker");
      key(KeyEvent.VK_RIGHT, 0);
      await(() -> owner() == named(PicturePicker.class).tile(0), "an arrow to reach the tiles");
      SwingUtilities.invokeAndWait(() -> assertTrue(writes.isEmpty(), "still nothing picked"));
      SwingUtilities.invokeAndWait(following::close);
    }
  }

  private void open(SpanTypesFixture fixture) {
    form = emptySetting(fixture);
    var before = new JTextField("before");
    before.setName("before");
    frame = new JFrame("Picture picker focus");
    frame.add(before, BorderLayout.NORTH);
    frame.add(form, BorderLayout.CENTER);
    frame.setSize(360, 600);
    frame.setLocationRelativeTo(null);
    frame.setVisible(true);
    frame.toFront();
  }

  /// A form on an element setting with no value, which shows its list until [#pictures] are
  /// published.
  private MemberForm emptySetting(SpanTypesFixture fixture) {
    StudioTheme.install(Theme.DARK);
    // The fixture's module pictures this setting from its start, which would open on tiles.
    fixture.context.pictures(noPictures());
    var setting =
        new Member(
            "type",
            MemberType.ELEMENT,
            true,
            List.of(),
            List.of(),
            Optional.of(EarthworkFixture.written(new MemberValue.TextValue(""))));
    MemberForm.SettingPictures pictures = member -> fixture.context.pictures("test_span", member);
    var built =
        MemberForm.elementSettings(
            List.of(setting),
            new MemberForm.References(List.of("flat_beam", "arch"), Map.of(), pictures, null),
            null,
            (member, value, current, done) -> writes.add(value.orElse(null)),
            action -> {},
            MemberPresentation::fallback,
            new ElementShapes(),
            null,
            null,
            new MemberForm.ElementControls(
                null, null, null, null, () -> null, null, null, MemberForm.EditAvailability.ALL),
            null);
    following = fixture.context.onPicturesChanged(built::refreshPictures);
    return built;
  }

  private static Contributions.ElementPictures noPictures() {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return false;
      }

      @Override
      public Optional<Contributions.Picture> picture(String element) {
        return Optional.empty();
      }
    };
  }

  private static Contributions.ElementPictures pictures() {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return true;
      }

      @Override
      public Optional<Contributions.Picture> picture(String element) {
        return Optional.empty();
      }
    };
  }

  private <T extends Component> T named(Class<T> type) {
    var found = find(form, type);
    assertNotNull(found, type.getSimpleName());
    return assertInstanceOf(type, found);
  }

  private static <T extends Component> T find(Component component, Class<T> type) {
    if ("field-type".equals(component.getName()) && type.isInstance(component))
      return type.cast(component);
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child, type);
        if (found != null) return found;
      }
    return null;
  }

  private static Component owner() {
    return KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner();
  }

  private static boolean isNamed(String name) {
    return owner() != null && name.equals(owner().getName());
  }

  private static void key(int code, int modifiers) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      var manager = KeyboardFocusManager.getCurrentKeyboardFocusManager();
      var owner = manager.getFocusOwner();
      assertNotNull(owner);
      for (int id : new int[] {KeyEvent.KEY_PRESSED, KeyEvent.KEY_RELEASED})
        manager.dispatchEvent(
            new KeyEvent(
                owner, id, System.currentTimeMillis(), modifiers, code, KeyEvent.CHAR_UNDEFINED));
    });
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
