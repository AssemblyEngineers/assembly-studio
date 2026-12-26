package org.assemblyengine.studio.workspace;

import static org.assemblyengine.studio.workspace.ExtensionUiFixture.edt;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.file.Path;
import java.util.OptionalLong;
import org.assemblyengine.studio.lsp.LanguageServer;
import org.assemblyengine.studio.theme.StudioTheme;
import org.assemblyengine.studio.theme.Theme;
import org.assemblyengine.studio.ui.StatusBar;
import org.assemblyengine.studio.workspace.inspector.ElementKits;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/// What the status bar says about a kit save, and when it says nothing: the engine counts what
/// needs a solve, and the notice names a kit only when elements that use it are newly among them.
class KitSaveNoticeTest {
  @TempDir Path temporary;
  private FakeDesignEngine engine;
  private StatusBar status;
  private KitSaveNotice notice;
  private boolean unsaved;
  private int solved;

  @BeforeEach
  void open() throws Exception {
    engine = FakeDesignEngine.at(temporary.resolve("site"), "wall", "floor");
    engine.element("north", "kits/wall.aekit", null);
    engine.element("south", "kits/wall.aekit", null);
    engine.element("yard", "kits/floor.aekit", null);
    status =
        edt(() -> {
          StudioTheme.install(Theme.DARK);
          return new StatusBar();
        });
    notice =
        edt(() ->
            new KitSaveNotice(
                engine.server(),
                new ElementKits(engine.server(), engine.root),
                status,
                () -> unsaved,
                () -> solved++));
    answer(1);
  }

  @Test
  void aSaveThatLeavesElementsToSolveNamesTheKitAndOffersToSolveThem() throws Exception {
    paintAndSave("wall", "north", "south");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
    assertEquals("Solve all", edt(() -> status.actionLabel("solve.out-of-date")));
    edt(() -> {
      status.runAction("solve.out-of-date");
      return null;
    });
    assertEquals(1, solved);
  }

  // Plant: any error of the design holds the notice back, one that stops only the plan included.
  @Test
  void anErrorThatStopsOnlyThePlanKeepsTheNoticeAndItsSolveAll() throws Exception {
    save("wall");

    edt(() -> {
      engine.failed(2, "panels.ae", "AE5004", "north", "south");
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
    assertEquals("Solve all", edt(() -> status.actionLabel("solve.out-of-date")));
  }

  @Test
  void anErrorThatRefusesASolveKeepsTheNoticeBack() throws Exception {
    save("wall");

    edt(() -> {
      engine.failed(2, "panels.ae", "AE1001", "north", "south");
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("", message());
  }

  @Test
  void oneElementIsSaidInTheSingular() throws Exception {
    paintAndSave("floor", "yard");

    assertEquals("Saved floor.aekit · 1 element to solve", message());
  }

  @Test
  void theNumberIsEveryElementThatNeedsASolve() throws Exception {
    answer(2, "yard");

    paintAndSave("wall", "yard", "north");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void aSaveThatLeavesTheCountAloneSaysNothing() throws Exception {
    answer(2, "north", "south");

    paintAndSave("wall", "north", "south");

    assertEquals("", message());
  }

  @Test
  void aCountThatRisesWithNoSaveSaysNothing() throws Exception {
    answer(2, "north", "south");

    assertEquals("", message());
  }

  @Test
  void elementsThatDoNotUseTheSavedKitAreNotBlamedOnIt() throws Exception {
    paintAndSave("floor", "north", "south");

    assertEquals("", message());
  }

  @Test
  void theMessageGoesWhenTheCountFalls() throws Exception {
    paintAndSave("wall", "north", "south");

    answer(4, "south");

    assertEquals("", message());
  }

  @Test
  void theSameSaveIsNotSaidTwice() throws Exception {
    paintAndSave("wall", "north", "south");
    edt(() -> {
      status.message("Copied 3 lines.");
      return null;
    });

    answer(4, "north", "south");

    assertEquals("Copied 3 lines.", message());
  }

  @Test
  void aLaterMessageIsLeftAloneWhenTheCountFalls() throws Exception {
    paintAndSave("wall", "north", "south");
    edt(() -> {
      status.message("Copied 3 lines.");
      return null;
    });

    answer(4);

    assertEquals("Copied 3 lines.", message());
  }

  @Test
  void anEngineThatIsDownAtTheSaveSaysNothing() throws Exception {
    engine.state = LanguageServer.State.STOPPED;
    save("wall");
    engine.state = LanguageServer.State.READY;

    answer(2, "north", "south");

    assertEquals("", message());
  }

  @Test
  void aNewConnectionForgetsTheSaveAndTakesTheMessageBack() throws Exception {
    paintAndSave("wall", "north");
    assertEquals("Saved wall.aekit · 1 element to solve", message());

    engine.connection = 2;
    answer(1, "north", "south");

    assertEquals("", message());
  }

  @Test
  void aSaveStillUnansweredWhenTheEngineRestartsSaysNothing() throws Exception {
    edt(() -> {
      unsaved = false;
      engine.answered = OptionalLong.empty();
      notice.saved(engine.kit("wall"));
      return null;
    });
    engine.connection = 2;

    answer(1, "north", "south");

    assertEquals("", message());
  }

  @Test
  void theLatestSaveWins() throws Exception {
    edt(() -> {
      engine.answered = OptionalLong.empty();
      notice.saved(engine.kit("wall"));
      notice.saved(engine.kit("floor"));
      return null;
    });

    answer(2, "north", "south");

    assertEquals("", message(), "the floor kit left none of these to solve");
  }

  @Test
  void aReplyThatComesAfterASecondSaveNamesNeither() throws Exception {
    edt(() -> {
      engine.hold();
      return null;
    });
    paintAndSave("wall", "north", "south");
    save("floor");

    edt(() -> {
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("", message());
  }

  @Test
  void aCountThatFellWhileTheKitWasAskedAboutSaysNothing() throws Exception {
    edt(() -> {
      engine.hold();
      return null;
    });
    paintAndSave("wall", "north", "south");
    answer(4);

    edt(() -> {
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("", message());
  }

  // The save can be told of before the compile that counts the saved text has answered.
  @Test
  void theAnswerAlreadyHeldAtTheSaveDoesNotSettleIt() throws Exception {
    save("wall");
    answer(1);
    assertEquals("", message());

    answer(2, "north", "south");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void aLaterRiseIsNotBlamedOnASaveAlreadyAnswered() throws Exception {
    save("wall");
    answer(2);

    answer(3, "north", "south");

    assertEquals("", message());
  }

  @Test
  void paintingBeforeTheSaveDoesNotBecomeTheCountToCompareWith() throws Exception {
    unsaved = true;
    answer(2, "north", "south");
    assertEquals("", message(), "nothing is said before the save");
    assertNull(edt(() -> status.actionLabel("solve.out-of-date")));

    unsaved = false;
    save("wall");
    answer(2, "north", "south");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void anotherKitsUnsavedTextDoesNotHoldBackTheAnswerToASave() throws Exception {
    unsaved = true;
    answer(2, "yard");

    save("wall");
    answer(3, "yard", "north");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void aLaterAnswerDoesNotSpeakForASaveSettledWhileAKitWasUnsaved() throws Exception {
    unsaved = true;
    save("wall");
    answer(2);

    answer(3, "north");

    assertEquals("", message());
  }

  // The floor kit stays painted and unsaved, so the answer to compare with stays the first one.
  @Test
  void aSecondSaveThatAddsNothingIsNotSaidAgainWhileAKitIsUnsaved() throws Exception {
    unsaved = true;
    answer(2, "yard");
    save("wall");
    answer(3, "yard", "north");
    clearBar();

    save("wall");
    answer(4, "yard", "north");

    assertEquals("", message());
  }

  @Test
  void theOtherKitsOwnSaveIsStillSaid() throws Exception {
    unsaved = true;
    answer(2, "yard");
    save("wall");
    answer(3, "yard", "north");
    clearBar();

    unsaved = false;
    save("floor");
    answer(4, "yard", "north");

    assertEquals("Saved floor.aekit · 2 elements to solve", message());
  }

  @Test
  void aSaveAfterARestartWithAKitUnsavedSaysNothing() throws Exception {
    unsaved = true;
    engine.connection = 2;
    answer(1, "yard");

    save("wall");
    answer(2, "yard", "north");

    assertEquals("", message());
  }

  @Test
  void anAnswerWithAnErrorIsNotTheOneToCompareWith() throws Exception {
    answer(2, "north", "south");
    broken(3, "panels.ae");

    save("wall");
    answer(4, "north", "south");

    assertEquals("", message());
  }

  @Test
  void aSaveThatOnlyAnAnswerWithAnErrorCoversIsDropped() throws Exception {
    save("wall");
    broken(2, "panels.ae");

    answer(3, "north");

    assertEquals("", message());
  }

  @Test
  void anAnswerWithAnErrorSettlesNothingThoughItCallsElementsStale() throws Exception {
    save("wall");

    edt(() -> {
      engine.broken(2, "panels.ae", "north");
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("", message());
  }

  @Test
  void theMessageStaysWhileTheCountDoes() throws Exception {
    paintAndSave("wall", "north", "south");

    answer(4, "north", "south");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void aReplyThatComesAfterARestartSaysNothing() throws Exception {
    edt(() -> {
      engine.hold();
      return null;
    });
    paintAndSave("wall", "north", "south");
    engine.connection = 2;
    answer(1, "north", "south");

    release();

    assertEquals("", message());
  }

  // A kit that no element names refuses nothing, and the engine counts as it does without it.
  @Test
  void anErrorInAKitNoElementNamesDoesNotSilenceTheNotice() throws Exception {
    save("wall");

    edt(() -> {
      engine.broken(2, "data/kits/spare.aekit", "north");
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();

    assertEquals("Saved wall.aekit · 1 element to solve", message());
  }

  @Test
  void anElementNeverSolvedIsNotSaidToBeMadeSoByTheKit() throws Exception {
    engine.neverSolved.add("north");

    paintAndSave("wall", "north");

    assertEquals("", message());
  }

  @Test
  void theNumberCountsTheNeverSolvedOnesToo() throws Exception {
    engine.neverSolved.add("north");

    paintAndSave("wall", "north", "south");

    assertEquals("Saved wall.aekit · 2 elements to solve", message());
  }

  @Test
  void theNumberIsTheOneThatHoldsWhenTheMessageAppears() throws Exception {
    edt(() -> {
      engine.hold();
      return null;
    });
    paintAndSave("wall", "north", "south");
    answer(4, "north", "south", "yard");

    release();

    assertEquals("Saved wall.aekit · 3 elements to solve", message());
  }

  @Test
  void anElementThatWaitedBeforeTheSaveDoesNotNameItsKit() throws Exception {
    answer(2, "north");

    save("wall");
    answer(3, "north", "yard");

    assertEquals("", message());
  }

  @Test
  void theMessageGoesWhenTheCountFallsThoughAKitIsUnsaved() throws Exception {
    paintAndSave("wall", "north", "south");

    unsaved = true;
    answer(4);

    assertEquals("", message());
  }

  @Test
  void aSaveDuringACheckIsSettledByTheNextAnswer() throws Exception {
    edt(() -> {
      engine.answered = OptionalLong.empty();
      notice.saved(engine.kit("wall"));
      return null;
    });
    answer(2);

    answer(3, "north");

    assertEquals("", message());
  }

  // A check that is stopped leaves the engine answering with the compile it had before the save.
  @Test
  void aSaveDuringACheckWaitsForACompileNewerThanTheLast() throws Exception {
    answer(2);
    edt(() -> {
      engine.answered = OptionalLong.empty();
      notice.saved(engine.kit("wall"));
      return null;
    });
    answer(2);

    answer(3, "north");

    assertEquals("Saved wall.aekit · 1 element to solve", message());
  }

  private void broken(long compile, String file) throws Exception {
    edt(() -> {
      engine.broken(compile, file);
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();
  }

  private void release() throws Exception {
    edt(() -> {
      engine.release();
      return null;
    });
    FakeDesignEngine.settle();
  }

  private void clearBar() throws Exception {
    edt(() -> {
      status.message(null);
      return null;
    });
  }

  private void paintAndSave(String kit, String... solves) throws Exception {
    unsaved = true;
    answer(2, solves);
    unsaved = false;
    save(kit);
    answer(3, solves);
  }

  private void save(String kit) throws Exception {
    edt(() -> {
      notice.saved(engine.kit(kit));
      return null;
    });
  }

  private void answer(long compile, String... solves) throws Exception {
    edt(() -> {
      engine.answer(compile, solves);
      notice.languageChanged();
      return null;
    });
    FakeDesignEngine.settle();
  }

  private String message() throws Exception {
    return edt(status::message);
  }
}
