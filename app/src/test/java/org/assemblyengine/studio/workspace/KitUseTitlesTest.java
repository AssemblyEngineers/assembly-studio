package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.assemblyengine.studio.workspace.inspector.ElementKits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// How many elements a kit pane's title says use the kit.
class KitUseTitlesTest {
  @TempDir Path temporary;
  private FakeDesignEngine engine;
  private ElementKits kits;
  private KitUseTitles titles;
  private int retitled;

  @BeforeEach
  void open() throws Exception {
    engine = FakeDesignEngine.at(temporary.resolve("site"), "wall", "floor", "spare");
    kits = edt(() -> new ElementKits(engine.server(), engine.root));
    titles = edt(() -> new KitUseTitles(engine.server(), kits, () -> retitled++));
  }

  @Test
  void elementsAreCountedWhetherTheyNameTheKitOrTakeItByDefault() throws Exception {
    engine.element("north", "kits/wall.aekit", "parts:kits/plain.aekit");
    engine.element("south", "parts:kits/plain.aekit", null);
    engine.element("yard", null, "parts:kits/plain.aekit");

    refresh();

    assertEquals(" · 1 element", suffix("wall"), "a written kit, not the default");
    assertEquals(" · 2 elements", edt(() -> titles.suffix(engine.libraryKit())));
    assertEquals("", suffix("spare"), "an unused kit says nothing");
  }

  @Test
  void anElementCountsOnceForAKitSeveralOfItsRowsName() throws Exception {
    engine.layered(
        "tower",
        List.of(
            Map.of("kit", "kits/floor.aekit"),
            Map.of("kit", "kits/floor.aekit"),
            Map.of("kit", "kits/wall.aekit"),
            Map.of()));

    refresh();

    assertEquals(" · 1 element", suffix("floor"));
    assertEquals(" · 1 element", suffix("wall"));
  }

  @Test
  void anAnswerForOnlySomeElementsCountsNone() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    refresh();
    engine.element("south", "kits/wall.aekit", null);
    engine.refusing = true;

    refresh();

    assertEquals("", suffix("wall"));
  }

  @Test
  void paintingAKitAsksTheEngineNothingAndAnEditToTheDesignAsksAgain() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    engine.element("south", "kits/wall.aekit", null);
    refresh();
    assertEquals(2, engine.asked);

    Files.writeString(engine.kit("wall"), "kit wall painted\n");
    engine.sent.put(Path.of("data/kits/wall.aekit"), "kit wall painted\n");
    refresh();
    assertEquals(2, engine.asked, "no design file changed");

    engine.sent.put(Path.of("panels.ae"), "panel north {}\n");
    refresh();
    assertEquals(4, engine.asked);
  }

  @Test
  void aChangedLockOrANewConnectionAsksAgain() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    refresh();

    Files.writeString(engine.root.resolve("ae.lock"), "{\"libraries\":{}}");
    refresh();
    assertEquals(2, engine.asked);

    engine.connection = 2;
    refresh();
    assertEquals(3, engine.asked);
  }

  @Test
  void aReplyForTextTypedOverIsNotKeptForTheTextBeforeIt() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    var design = Path.of("panels.ae");
    engine.sent.put(design, "first");
    edt(() -> {
      engine.hold();
      titles.refresh();
      return null;
    });
    FakeDesignEngine.settle();
    edt(() -> {
      engine.sent.put(design, "second");
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();

    engine.sent.put(design, "first");
    refresh();

    assertEquals(2, engine.asked);
  }

  @Test
  void theCountsStayUntilTheEngineHasAnsweredForTheTextNowOpen() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    refresh();
    engine.element("south", "kits/wall.aekit", null);
    engine.answered = OptionalLong.empty();

    refresh();
    assertEquals(" · 1 element", suffix("wall"));

    engine.answered = OptionalLong.of(2);
    refresh();
    assertEquals(" · 2 elements", suffix("wall"));
    assertEquals(2, retitled);
  }

  @Test
  void aChangeWhileCountingIsCountedAfterwards() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    edt(() -> {
      engine.hold();
      titles.refresh();
      return null;
    });
    FakeDesignEngine.settle();
    edt(() -> {
      engine.element("south", "kits/wall.aekit", null);
      titles.refresh();
      return null;
    });

    edt(() -> {
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals(" · 2 elements", suffix("wall"));
  }

  // The file goes between the two replies, which only a second look at the disk would notice.
  @Test
  void aKitValueIsResolvedOnceForAllTheElementsOfACount() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    engine.element("south", "kits/wall.aekit", null);
    var wall = engine.kit("wall").toRealPath();
    var counted =
        edt(() -> {
          engine.holdAfter(1);
          return kits.of(engine.server().elements());
        });
    FakeDesignEngine.settle();
    Files.delete(wall);

    edt(() -> {
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals(List.of(Set.of(wall), Set.of(wall)), counted.get(5, TimeUnit.SECONDS));
  }

  @Test
  void theSameValueReadFromALibrarysDesignFileIsTheLibrarysKit() throws Exception {
    var library = engine.libraryKit().getParent().getParent().getParent();
    engine.element("north", "kits/wall.aekit", null);
    Files.writeString(engine.libraryKit().resolveSibling("wall.aekit"), "kit wall\n");
    engine.elementIn(
        engine.root.relativize(library.resolve("parts.ae")).toString(), "part", "kits/wall.aekit");

    refresh();

    assertEquals(" · 1 element", suffix("wall"));
  }

  @Test
  void anEditToOneDesignFileAsksAgainForItsElementsAlone() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    engine.elementIn("yard.ae", "yard", "kits/wall.aekit");
    engine.sent.put(Path.of("panels.ae"), "panel north {}\n");
    engine.sent.put(Path.of("yard.ae"), "panel yard {}\n");
    refresh();

    engine.sent.put(Path.of("yard.ae"), "panel yard {\n}\n");
    refresh();
    refresh();

    assertEquals(3, engine.asked);
  }

  @Test
  void whatAnElementNamedIsForgottenOnceTheDesignNoLongerHasIt() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    engine.element("south", "kits/wall.aekit", null);
    refresh();

    var south = engine.elements.remove(1);
    refresh();
    engine.elements.add(south);
    refresh();

    assertEquals(3, engine.asked);
  }

  @Test
  void askingAboutSomeElementsForgetsNothingOfTheOthers() throws Exception {
    engine.element("north", "kits/wall.aekit", null);
    engine.element("south", "kits/wall.aekit", null);
    refresh();

    edt(() -> kits.of(engine.server().elements().subList(0, 1)));
    FakeDesignEngine.settle();
    refresh();

    assertEquals(2, engine.asked);
  }

  private void refresh() throws Exception {
    edt(() -> {
      titles.refresh();
      return null;
    });
    FakeDesignEngine.settle();
  }

  private String suffix(String kit) throws Exception {
    return edt(() -> titles.suffix(engine.kit(kit)));
  }
}
