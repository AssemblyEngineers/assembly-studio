package org.assemblyengine.studio.testkit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import fixture.test.studio.Studio;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.assemblyengine.studio.api.StudioContext;
import org.assemblyengine.studio.api.StudioModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FixtureModuleTest {
  @Test
  void fixtureClosesCleanly() {
    StudioModuleChecks.assertClosesCleanly(new Studio());
  }

  @Test
  void leakedListenerFailsBeforeHostCleanup() {
    var error =
        assertThrows(
            AssertionError.class,
            () ->
                StudioModuleChecks.assertClosesCleanly(
                    new StudioModule() {
                      @Override
                      public void start(StudioContext context) {
                        context.selection().listen(ignored -> {});
                      }

                      @Override
                      public void close() {}
                    }));
    assertTrue(error.getMessage().contains("selection listener"));
  }

  @Test
  void fixtureSourceUsesTokens() throws Exception {
    TokenLint.assertUsesTokens(
        Path.of(System.getProperty("studio.root"), "fixtures/test-extension/studio"));
  }

  @Test
  void lintReportsLiteralColorsSizesAndUnknownNames(@TempDir Path dir) throws Exception {
    Files.writeString(
        dir.resolve("Example.java"),
        """
        import java.awt.Color;
        import org.assemblyengine.studio.api.Tokens;
        class Example {
          Tokens tokens;
          Object color = new Color(0xffaabb);
          Object size = StudioTheme.ui(0, 12f);
          Object missing = tokens.color("missing");
          Object badSize = tokens.size(12);
          Object known = tokens.type("ui-body");
        }
        """);
    var errors = TokenLint.scan(dir);
    assertEquals(4, errors.size(), errors.toString());
    assertTrue(errors.get(0).contains("literal color"));
    assertTrue(errors.get(1).contains("literal font size"));
    assertTrue(errors.get(2).contains("unknown color token"));
    assertTrue(errors.get(3).contains("literal pixel size"));
    assertThrows(AssertionError.class, () -> TokenLint.assertUsesTokens(dir));
  }

  @Test
  void lintRejectsMissingEmptyAndBrokenSources(@TempDir Path dir) throws Exception {
    assertThrows(AssertionError.class, () -> TokenLint.scan(dir.resolve("missing")));
    assertThrows(AssertionError.class, () -> TokenLint.scan(dir));
    assertThrows(AssertionError.class, TokenLint::scan);
    assertFalse(TokenLint.inspect("Broken.java", "class {").isEmpty());
    assertTrue(
        TokenLint.inspect(
                "Valid.java",
                """
                import java.awt.Color;
                class Valid {
                  void paint() {
                    var tokens = context.tokens();
                    Object a = new Color(red, green, blue, alpha);
                    Object b = tokens.color("text-primary");
                    Object c = context.tokens().size("space-8");
                  }
                }
                """)
            .isEmpty());
  }

  @Test
  void paintsThreeThemesAtRequestedSize() throws Exception {
    var dir = Path.of(System.getProperty("studio.root"), "studio-testkit/build/screenshots");
    var paths = PaneScreenshots.paint(new Studio(), "status", dir, 320, 180);
    assertEquals(
        List.of("status-dark.png", "status-light.png", "status-hc.png"),
        paths.stream().map(p -> p.getFileName().toString()).toList());
    var backgrounds = new java.util.ArrayList<Integer>();
    for (var path : paths) {
      assertTrue(Files.size(path) > 0);
      var image = ImageIO.read(path.toFile());
      assertEquals(320, image.getWidth());
      assertEquals(180, image.getHeight());
      backgrounds.add(image.getRGB(0, 0));
    }
    assertNotEquals(backgrounds.get(0), backgrounds.get(1));
    assertNotEquals(backgrounds.get(1), backgrounds.get(2));
  }

  @Test
  void painterClosesAfterFactoryFailure(@TempDir Path dir) {
    var closed = new java.util.concurrent.atomic.AtomicBoolean();
    assertThrows(
        IllegalStateException.class,
        () ->
            PaneScreenshots.paint(
                new StudioModule() {
                  @Override
                  public void start(StudioContext context) {
                    context.pane(
                        new org.assemblyengine.studio.api.Contributions.Pane(
                            "broken",
                            "Broken",
                            "right",
                            () -> {
                              throw new IllegalStateException("broken content");
                            }));
                  }

                  @Override
                  public void close() {
                    closed.set(true);
                  }
                },
                "broken",
                dir));
    assertTrue(closed.get());
  }
}
