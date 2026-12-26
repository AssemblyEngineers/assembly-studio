package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.assemblyengine.studio.workspace.ExtensionUiFixture.named;
import static org.assemblyengine.studio.workspace.SwingTestSignals.awaitState;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.assemblyengine.studio.TestEngine;
import org.assemblyengine.studio.WorkspaceTestSupport;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Registration;
import org.assemblyengine.studio.lsp.LanguageServerSession;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.kit.PicturePicker;
import org.assemblyengine.studio.ui.kit.ReferenceList;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// The window's own Inspector, open on an element of a loaded extension, takes each change of that
/// extension's pictures: the first ones, changed ones and their withdrawal.
class RealInspectorNewPicturesTest {
  private static final Path AE = TestEngine.runtime().resolve("ae");
  private static final Path DESIGN = Path.of("piece.ae");

  @TempDir Path temporary;

  @Test
  void theOpenFormFollowsWhatTheExtensionPublishes() throws Exception {
    assumeTrue(Files.isExecutable(AE), "pinned runtime absent at " + AE);
    Path site = ExtensionUiFixture.copySite(temporary.resolve("site"));
    Files.writeString(
        site.resolve(DESIGN),
        Files.readString(site.resolve(DESIGN)) + "test_span bridge {\n  carries = sample\n}\n");
    ExtensionUiFixture.rememberConsent(site, temporary.resolve("state"));
    var preferences = new StudioPreferences(temporary.resolve("state/preferences.properties"));
    preferences.setEnginePath(AE);
    var open = ExtensionUiFixture.openSite(site, preferences, Theme.DARK, AE, new StandIns());
    var view = open.view();
    try {
      var session = (LanguageServerSession) open.site().lsp();
      var settings = Path.of("settings.ae");
      String text = Files.readString(open.site().root().resolve(settings));
      edt(() -> {
        session.openDocument(settings, text);
        return null;
      });
      awaitState(
          () -> session.elements().stream().anyMatch(e -> e.name().equals("bridge")),
          "the span",
          60);
      WorkspaceTestSupport.awaitLoaded(view);
      edt(() -> {
        view.reveal("bridge");
        return null;
      });
      awaitState(
          () -> control(view) instanceof ReferenceList, "the span's list of pieces to carry", 60);
      var form = edt(() -> named(view.elementInspector(), "memberForm"));

      var first = publish(view, 1);
      awaitState(() -> control(view) instanceof PicturePicker, "tiles for the first pictures", 10);
      var tiles = edt(() -> (PicturePicker) control(view));
      assertEquals(Optional.of(picture(1)), edt(() -> tiles.choices().getFirst().picture()));

      var second = publish(view, 2);
      awaitState(
          () -> tiles.choices().getFirst().picture().equals(Optional.of(picture(2))),
          "the changed picture",
          10);
      assertSame(tiles, edt(() -> control(view)), "the same tiles show it");

      edt(() -> {
        first.close();
        second.close();
        return null;
      });
      awaitState(() -> control(view) instanceof ReferenceList, "the list once more", 10);
      assertSame(form, edt(() -> named(view.elementInspector(), "memberForm")), "one form");
    } finally {
      edt(() -> {
        view.dispose();
        return null;
      });
    }
  }

  private static java.awt.Component control(WorkspaceView view) {
    return named(view.elementInspector(), "field-carries");
  }

  private static Registration publish(WorkspaceView view, int width) throws Exception {
    return edt(() ->
        view.extensionSession().loadedModules().getFirst().context().pictures(pictures(width)));
  }

  private static Picture picture(int width) {
    return new Picture(
        width,
        1,
        List.of(new Picture.Stroke(List.of(new Picture.Point(0, 0), new Picture.Point(width, 1)))));
  }

  private static Contributions.ElementPictures pictures(int width) {
    return new Contributions.ElementPictures() {
      @Override
      public boolean pictures(String kind, String member) {
        return kind.equals("test_span") && member.equals("carries");
      }

      @Override
      public Optional<Picture> picture(String element) {
        return Optional.of(RealInspectorNewPicturesTest.picture(width));
      }
    };
  }
}
