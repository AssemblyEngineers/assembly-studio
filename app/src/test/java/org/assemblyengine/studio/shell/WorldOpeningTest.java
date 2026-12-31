package org.assemblyengine.studio.shell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import javax.swing.SwingUtilities;
import org.assemblyengine.studio.artifacts.WorldInspection.Assembly;
import org.assemblyengine.studio.artifacts.WorldInspection.Point;
import org.assemblyengine.studio.cli.WorldConversion.Layout;
import org.assemblyengine.studio.contracts.NewerWorld;
import org.assemblyengine.studio.settings.StudioPreferences;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.workspace.dock.LayoutStore;
import org.assemblyengine.studio.workspace.setup.NewWorld;
import org.assemblyengine.studio.workspace.site.SiteMemory;
import org.assemblyengine.studio.workspace.site.SiteScope;
import org.assemblyengine.studio.workspace.site.TrustDialog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorldOpeningTest {
  private static final String WORLD =
      """
      {"assemblies":[{"bounds":{"max":[15,15,15],"min":[0,0,0]},"dimension":"minecraft:overworld","name":"bay"}],\
      "engine":{"features":[],"read":[2],"write":[2]},"features":[],\
      "kind":"world","operation":null,"path":"world.ae","reason":null,"settlement":null,"world":"hall"}
      """;

  @TempDir Path temporary;

  private NewWorld request() throws IOException {
    return new NewWorld(
        temporary.toRealPath().resolve("First world"),
        "hall",
        new Assembly("bay", "minecraft:overworld", new Point(0, 0, 0), new Point(15, 15, 15)));
  }

  private Path fixture() throws IOException {
    var request = request();
    for (var file : request.files()) {
      Files.createDirectories(file.path().getParent());
      Files.writeString(file.path(), file.text());
    }
    return request.root();
  }

  private StudioPreferences engine(String reply) throws IOException {
    var executable = temporary.resolve("ae");
    Files.writeString(
        executable,
        "#!/bin/sh\nset -eu\n[ \"$*\" = 'world inspect --json' ]\n[ -f world.ae ]\n"
            + "printf '%s' '"
            + reply
            + "'\n");
    assertTrue(executable.toFile().setExecutable(true));
    var preferences = new StudioPreferences(temporary.resolve("preferences"));
    preferences.setEnginePath(executable);
    return preferences;
  }

  @Test
  void recentChoicesAreOnlyCandidatesAndBothSelectionsOpenTheInspectedScope() throws Exception {
    var root = fixture();
    var preferences = engine(WORLD);
    Files.writeString(root.resolve("bay/door.ae"), "");
    Files.writeString(root.resolve("bay/world.ae"), "# ordinary design");
    for (var path : List.of(root, root.resolve("bay"))) {
      assertTrue(FolderChecks.canSelect(path, WorldOpening.WORLDS));
      assertThrows(
          NewerWorld.Refused.class, () -> FolderChecks.canSelect(path, WorldOpening.LEGACY));
      var opened = WorldOpening.WORLDS.read(path, preferences);
      assertEquals(root, opened.root());
      var scope = new SiteScope(opened);
      assertEquals("Full fetch", scope.wholeSnapshotLabel());
      assertTrustLabel(scope, "Trust this world");
      assertEquals(request().assembly(), opened.world().orElseThrow().assembly());
      assertEquals(List.of(Path.of("bay/door.ae"), Path.of("bay/world.ae")), opened.designFiles());
    }
    var wrong = Files.createDirectory(root.resolve("other"));
    assertThrows(IOException.class, () -> WorldOpening.WORLDS.read(wrong, preferences));
    assertThrows(UncheckedIOException.class, () -> WorldOpening.LEGACY.read(root, preferences));
  }

  @Test
  void aSelectedAliasOpensTheCanonicalWorldButLinkedHeadersStillFail() throws IOException {
    var root = fixture();
    var preferences = engine(WORLD);
    var alias = Files.createSymbolicLink(temporary.resolve("alias"), root);
    var opened = WorldOpening.WORLDS.read(alias, preferences);
    assertEquals(root, opened.root());
    assertEquals(request().assembly(), opened.world().orElseThrow().assembly());
    var header = root.resolve("bay/assembly.ae");
    var other = Files.move(header, temporary.resolve("header"));
    Files.createSymbolicLink(header, other);
    assertThrows(IOException.class, () -> WorldOpening.WORLDS.read(alias, preferences));
  }

  @Test
  void rememberedPathsBelongToTheLayoutEvenAfterRestart() throws IOException {
    var root = fixture();
    var preferences = engine(WORLD);
    var legacy = SiteScope.legacy(root);
    var world = new SiteScope(WorldOpening.WORLDS.read(root, preferences));
    var states = preferences.siteStatesDirectory();
    var original = SiteMemory.prepare(states, legacy).store().file();
    var converted = SiteMemory.prepare(states, world).store().file();
    assertNotEquals(original, converted);
    assertEquals(original, SiteMemory.prepare(states, root).store().file());
    assertEquals(
        converted,
        SiteMemory.prepare(
                states, new SiteScope(WorldOpening.WORLDS.read(root.resolve("bay"), preferences)))
            .store()
            .file());
    assertNotEquals(
        LayoutStore.forSite(preferences, legacy, "hall"),
        LayoutStore.forSite(preferences, world, "hall"));
    assertEquals(
        LayoutStore.forSite(preferences, root, "hall"),
        LayoutStore.forSite(preferences, legacy, "hall"));
  }

  @Test
  void reopeningRequiresTheSameLegacyIdentityAfterAHeaderReplacement() throws IOException {
    var root = Files.createDirectory(temporary.toRealPath().resolve("old"));
    Files.writeString(root.resolve("site.ae"), "site hall {}");
    var executable =
        Files.writeString(
            temporary.resolve("ae"),
            """
            #!/bin/sh
            set -eu
            [ "$*" = 'world inspect --json' ]
            name=$(cut -d ' ' -f2 site.ae)
            printf '{"assemblies":[],"engine":{"features":[],"read":[2],"write":[2]},"features":[],"kind":"convertible","operation":null,"path":"site.ae","reason":"Convert first.","settlement":null,"world":"%s"}\n' "$name"
            """);
    assertTrue(executable.toFile().setExecutable(true));
    var preferences = new StudioPreferences(temporary.resolve("preferences"));
    preferences.setEnginePath(executable);
    var layout = new Layout(root, "hall", null);
    assertEquals(root, WorldOpening.WORLDS.reopen(layout, preferences).root());
    Files.writeString(root.resolve("replacement"), "site other {}");
    Files.move(
        root.resolve("replacement"), root.resolve("site.ae"), StandardCopyOption.REPLACE_EXISTING);
    assertThrows(IOException.class, () -> WorldOpening.WORLDS.reopen(layout, preferences));
    assertEquals("site other {}", Files.readString(root.resolve("site.ae")));
  }

  @Test
  void aLegacySiteOpensWithoutInspectingOrChangingIt() throws Exception {
    var root = Files.createDirectory(temporary.resolve("old"));
    Files.writeString(root.resolve("site.ae"), "site station {}");
    Files.writeString(root.resolve("world.ae"), "# design");
    var preferences = engine("unexpected");
    assertTrue(FolderChecks.canSelect(root, WorldOpening.WORLDS));
    var opened = WorldOpening.WORLDS.read(root, preferences);
    assertTrue(opened.world().isEmpty());
    var scope = new SiteScope(opened);
    assertEquals("Whole site", scope.wholeSnapshotLabel());
    assertTrustLabel(scope, "Trust this site");
    assertEquals("site station {}", Files.readString(root.resolve("site.ae")));
    assertFalse(Files.exists(root.resolve(".ae-world")));
  }

  private static void assertTrustLabel(SiteScope scope, String expected) throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      assertEquals(expected, TrustDialog.createScaffold(scope).primaryButton().getText());
    });
  }

  @Test
  void noFallbackAfterARefusalOrFailedInspection() throws IOException {
    var root = fixture();
    Files.writeString(root.resolve("site.ae"), "site station {}");
    var failure =
        assertThrows(
            IOException.class, () -> WorldOpening.WORLDS.read(root, engine("missing inspect")));
    assertTrue(failure.getMessage().contains("world format 2"));
    var invalid =
        """
        {"assemblies":[],"engine":{"features":[],"read":[2],"write":[2]},"features":[],\
        "kind":"invalid","operation":null,"path":"world.ae","reason":"Bad header","settlement":null,"world":null}
        """;
    var refused =
        assertThrows(IOException.class, () -> WorldOpening.WORLDS.read(root, engine(invalid)));
    assertTrue(refused.getMessage().contains(root.resolve("world.ae") + ": Bad header"));
    var interrupted =
        invalid
            .replace("invalid", "interrupted")
            .replace("Bad header", "Conversion stopped")
            .replace("\"settlement\":null", "\"settlement\":\"ae world recover\"");
    var stopped =
        assertThrows(IOException.class, () -> WorldOpening.WORLDS.read(root, engine(interrupted)));
    assertEquals(root, assertInstanceOf(WorldOpening.Interrupted.class, stopped).root());
    assertTrue(stopped.getMessage().contains("Conversion stopped"));
    assertTrue(stopped.getMessage().contains("ae world recover"));
    Files.writeString(
        root.resolve(".ae-world/format.json"), "{\"features\":[],\"format\":3,\"world\":\"hall\"}");
    var newer =
        assertThrows(IOException.class, () -> WorldOpening.WORLDS.read(root, engine(invalid)));
    assertInstanceOf(NewerWorld.Refused.class, newer.getCause());
    assertTrue(newer.getMessage().endsWith(".ae-world/format.json"));
  }

  @Test
  void eachAcceptedCornerBecomesTheLimitForTheNextEdit() throws Exception {
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = new NewWorldDialog(temporary);
      var max = form.bounds.maximum().axis(0);
      max.setDraftText("100");
      max.commit();
      var min = form.bounds.minimum().axis(0);
      min.setDraftText("50");
      min.commit();
      assertEquals(100, form.bounds.maximumValue().x());
      assertEquals(50, form.bounds.minimumValue().x());
      assertNull(min.invalidMessage());
      assertNull(max.invalidMessage());
    });
  }

  @Test
  void reviewListsOnlyTheFilesThatWillBePublished() throws Exception {
    var proposed = request();
    var review = NewWorldDialog.publication(proposed);
    for (var file : proposed.files()) assertTrue(review.contains(file.path() + "\n" + file.text()));
    assertFalse(Files.exists(proposed.root()));
    SwingUtilities.invokeAndWait(() -> {
      StudioTheme.install(Theme.DARK);
      var form = new NewWorldDialog(temporary);
      assertThrows(IllegalArgumentException.class, form::request);
    });
  }
}
