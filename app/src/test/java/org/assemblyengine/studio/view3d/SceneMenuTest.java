package org.assemblyengine.studio.view3d;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JComponent;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTextArea;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import javax.swing.event.PopupMenuEvent;
import org.assemblyengine.studio.actions.ActionContext;
import org.assemblyengine.studio.actions.ContextMenus;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The 3D canvas's right-click menu names what is under the pointer. On an element it leads with
/// the element's name and its commands, in the site tree's wording and group order, and then the
/// scene's commands. On empty space it offers the scene's commands alone.
class SceneMenuTest {
  // Looks down at the declared platform, cells 4 to 10 on x and z, so the center ray crosses it.
  private static final Camera CAMERA = new Camera(7.5, -59, 7.5, 0.4, 0.9, 30);

  private static final List<String> SCENE =
      List.of(
          "scene.mode-3d",
          "scene.mode-plan",
          "scene.mode-elevation",
          "scene.mode-render",
          "scene.mode-profile",
          "-",
          "view.zoom-reset",
          "camera.reset",
          "-",
          "annotations.add-by-click",
          "-",
          "Show:");

  @TempDir Path temp;

  @Test
  void aRightClickOnAnElementSelectsItAndNamesItFirst() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    try {
      SwingUtilities.invokeAndWait(() -> listen(view, shown));
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        view.menu(view.getWidth() / 2, view.getHeight() / 2);
        assertEquals(1, shown.size());
        var menu = shown.getFirst();
        assertEquals("platform", ContextMenus.header(menu), "the element under the pointer");
        assertEquals("Actions for platform", menu.getAccessibleContext().getAccessibleName());
        var expected = new ArrayList<String>();
        // The site tree's element groups: source, other places to see it, then copies.
        expected.addAll(
            List.of(
                "element.open-in-editor",
                "-",
                "view.show-selection",
                "view.inspector",
                "-",
                "element.copy-name",
                "view.copy-position",
                "-"));
        expected.addAll(SCENE);
        assertEquals(expected, ContextMenus.ids(menu));
        assertNoWorldChange(view, menu);
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  /// The menu opens at the pointer and can reach down over the camera hint at the canvas floor. The
  /// hint is not drawn while a menu is open, still reads to a screen reader, and returns when the
  /// last open menu closes.
  @Test
  void anOpenMenuLeavesTheCameraHintUndrawnUntilItCloses() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        listen(view, shown);
        view.cameraHint(() -> true, () -> {});
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        View3dPaneTest.layoutAfresh(view);
        var hint = cameraHint(view);
        assertTrue(hint.isVisible(), "the camera hint shows before the menu");
        assertTrue(drawsInk(hint), "and is drawn");
        view.menu(4, view.editBounds().y + 4);
        var first = shown.getFirst();
        popup(first, true);
        assertTrue(view.cameraHintCoveredForTest());
        assertFalse(drawsInk(hint), "the hint is not drawn under the open menu");
        assertTrue(hint.isVisible(), "the hint stays in the accessible tree");
        var text = hint.getAccessibleContext().getAccessibleText();
        assertFalse(hint.getText().isBlank());
        assertEquals(hint.getText().length(), text.getCharCount(), "a screen reader reads it all");
        // A second menu is shown before the first is hidden.
        view.menu(4, view.editBounds().y + 4);
        popup(shown.getLast(), true);
        popup(first, false);
        assertTrue(view.cameraHintCoveredForTest(), "the second menu is still open");
        popup(shown.getLast(), false);
        assertFalse(view.cameraHintCoveredForTest());
        assertTrue(drawsInk(hint), "the hint is drawn again once the menus close");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  private static void popup(JPopupMenu menu, boolean visible) {
    var event = new PopupMenuEvent(menu);
    for (var listener : menu.getPopupMenuListeners()) {
      if (visible) listener.popupMenuWillBecomeVisible(event);
      else listener.popupMenuWillBecomeInvisible(event);
    }
  }

  private static JTextArea cameraHint(Component component) {
    var found = find(component);
    assertNotNull(found, "the camera hint");
    return found;
  }

  private static JTextArea find(Component component) {
    if (component instanceof JTextArea area && "previewCameraHint".equals(area.getName()))
      return area;
    if (component instanceof Container container)
      for (var child : container.getComponents()) {
        var found = find(child);
        if (found != null) return found;
      }
    return null;
  }

  private static boolean drawsInk(JComponent hint) {
    assertFalse(hint.getBounds().isEmpty(), "the hint has a place");
    var image = new BufferedImage(hint.getWidth(), hint.getHeight(), BufferedImage.TYPE_INT_ARGB);
    var g = image.createGraphics();
    hint.paint(g);
    g.dispose();
    for (int y = 0; y < image.getHeight(); y++)
      for (int x = 0; x < image.getWidth(); x++) if ((image.getRGB(x, y) >>> 24) != 0) return true;
    return false;
  }

  @Test
  void aRightClickOnEmptySpaceOffersOnlyTheScene() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    try {
      SwingUtilities.invokeAndWait(() -> listen(view, shown));
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        // The top left corner looks past the platform at the sky.
        view.menu(4, view.editBounds().y + 4);
        assertEquals(1, shown.size());
        assertNull(ContextMenus.header(shown.getFirst()));
        assertEquals(SCENE, ContextMenus.ids(shown.getFirst()));
        assertNoWorldChange(view, shown.getFirst());
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void theMenuKeyActsOnTheSelectionWithoutPicking() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    var picks = new ArrayList<String>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        listen(view, shown);
        view.onDeclarationPick(pick -> picks.add(pick.name()));
      });
      View3dPaneTest.awaitCurrentSceneFrame(view);
      SwingUtilities.invokeAndWait(() -> {
        openWithKeys(view);
        assertNull(ContextMenus.header(shown.getLast()), "nothing is selected");

        view.selectElement("platform", Path.of("design.ae"), null);
        openWithKeys(view);
        assertEquals("platform", ContextMenus.header(shown.getLast()));
        assertEquals("element.open-in-editor", ContextMenus.ids(shown.getLast()).getFirst());
        assertEquals(List.of(), picks, "the keys pick nothing at the middle of the view");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  /// Render and Profile have menus of their own. Render offers Render…, its camera reset and the
  /// other views, and Profile the other views. A right click on the render image and the menu key
  /// on its viewport both open Render's menu.
  @Test
  void renderAndProfileOfferTheirOwnCommandsAndTheOtherViews() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        listen(view, shown);
        var modes = SCENE.subList(0, 5);
        var render = new ArrayList<String>(List.of("plan.render", "-", "render.reset-camera", "-"));
        render.addAll(modes);
        assertEquals(render, ContextMenus.ids(view.renderMenu()));
        assertEquals(
            "Render actions", view.renderMenu().getAccessibleContext().getAccessibleName());
        assertEquals(modes, ContextMenus.ids(view.profileMenu()));
        assertNoWorldChange(view, view.renderMenu());
        assertNoWorldChange(view, view.profileMenu());

        var viewport = (JScrollPane) view.renders().cameraKeyTarget();
        var image = viewport.getViewport().getView();
        image.dispatchEvent(
            new MouseEvent(
                image, MouseEvent.MOUSE_PRESSED, 0, 0, 3, 3, 1, true, MouseEvent.BUTTON3));
        assertEquals(1, shown.size(), "a right click on the image opens the menu");
        assertEquals(render, ContextMenus.ids(shown.getLast()));

        var key =
            viewport
                .getInputMap(JComponent.WHEN_FOCUSED)
                .get(KeyStroke.getKeyStroke(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK));
        assertNotNull(key, "Shift+F10 opens the render menu");
        viewport
            .getActionMap()
            .get(key)
            .actionPerformed(new ActionEvent(viewport, ActionEvent.ACTION_PERFORMED, "menu"));
        assertEquals(2, shown.size());
        assertEquals(render, ContextMenus.ids(shown.getLast()));
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  @Test
  void theProfileTakesTheFocusAndOpensItsMenuFromTheKeyboard() throws Exception {
    var view = open();
    var shown = new ArrayList<JPopupMenu>();
    try {
      SwingUtilities.invokeAndWait(() -> {
        listen(view, shown);
        var profile = view.profileView();
        assertTrue(profile.isFocusable(), "the profile is in the focus traversal");
        for (var stroke :
            List.of(
                KeyStroke.getKeyStroke(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK),
                KeyStroke.getKeyStroke(KeyEvent.VK_CONTEXT_MENU, 0))) {
          var key = profile.getInputMap(JComponent.WHEN_FOCUSED).get(stroke);
          assertNotNull(key, stroke + " opens the profile menu");
          profile
              .getActionMap()
              .get(key)
              .actionPerformed(new ActionEvent(profile, ActionEvent.ACTION_PERFORMED, "menu"));
          assertEquals(ContextMenus.ids(view.profileMenu()), ContextMenus.ids(shown.getLast()));
        }
        assertEquals(2, shown.size());

        var image = new BufferedImage(40, 30, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        try {
          ProfileView.paintFocusRing(g, 40, 30);
        } finally {
          g.dispose();
        }
        int ring = StudioTheme.color("focus-ring").getRGB();
        for (var at : List.of(new int[] {0, 15}, new int[] {39, 15}, new int[] {20, 0}))
          assertEquals(ring, image.getRGB(at[0], at[1]), "ring at " + at[0] + "," + at[1]);
        assertEquals(0xff000000, image.getRGB(20, 15), "the ring leaves the chart alone");
      });
    } finally {
      SwingUtilities.invokeAndWait(view::close);
    }
  }

  private static void openWithKeys(View3dPane view) {
    var key =
        view.getInputMap(JComponent.WHEN_FOCUSED)
            .get(KeyStroke.getKeyStroke(KeyEvent.VK_F10, KeyEvent.SHIFT_DOWN_MASK));
    assertNotNull(key, "Shift+F10 opens the menu");
    view.getActionMap()
        .get(key)
        .actionPerformed(new ActionEvent(view, ActionEvent.ACTION_PERFORMED, "menu"));
  }

  private static void assertNoWorldChange(View3dPane view, JPopupMenu menu) {
    var context = new Recording();
    for (var id : ContextMenus.allIds(menu))
      assertFalse(ContextMenus.changesWorld(context, id), id + " changes a world");
  }

  // The workspace answers a pick by selecting the element in every view, the preview included.
  private static void listen(View3dPane view, List<JPopupMenu> shown) {
    view.attachActions(new Recording());
    view.menuDisplayForTest((menu, x, y) -> shown.add(menu));
    view.onDeclarationPick(pick -> view.selectElement(pick.name(), pick.file(), null));
    view.onScenePick((ray, keep) -> {
      if (!keep) view.selectElement(null);
    });
  }

  private View3dPane open() throws Exception {
    var members = new CompletableFuture<Object>();
    var pane = new AtomicReference<View3dPane>();
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var view = new View3dPane(new TestScene(), ignored -> {}, CAMERA);
      view.setSize(520, 460);
      View3dPaneTest.layoutAfresh(view);
      view.refreshDesign(View3dPaneTest.declaring(members), temp, List.of(Path.of("design.ae")));
      pane.set(view);
    });
    members.complete(View3dPaneTest.membersReply());
    SwingUtilities.invokeAndWait(() -> {});
    SwingUtilities.invokeAndWait(() -> assertNotNull(pane.get().outlinesExtent()));
    return pane.get();
  }

  private static final class Recording implements ActionContext {
    @Override
    public void run(String id) {}

    @Override
    public String commandLine(String id) {
      return null;
    }

    @Override
    public void status(String text) {}
  }
}
