package org.assemblyengine.studio.workspace.command;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import org.assemblyengine.studio.actions.Actions;
import org.assemblyengine.studio.lsp.LanguageServer.SavedInput;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class SavedInputFailureTest {
  @ParameterizedTest
  @CsvSource({
    "snapshot, SNAPSHOT, engine.change-snapshot, world snapshot",
    "registry, BLOCK_LIST, engine.change-block-list, block list"
  })
  void aSingleRefusedInputPointsBothSelectionPathsToItsChooser(
      String selector, SavedInput input, String action, String name) {
    var refusal = rejection(List.of(Map.of("input", selector, "reason", "missing")));
    var failure =
        SavedInputFailure.decode(new CompletionException(new UncheckedIOException(refusal)));

    assertEquals(input, failure.input());
    assertEquals("The engine couldn’t use the selected " + name + ".", failure.savedHeadline());
    assertEquals(failure.savedHeadline(), failure.description());
    assertEquals(refusal.details(), failure.details());
    assertEquals(action, failure.recoveryAction(SavedInputFailure.RETRY_SAVED));
    assertEquals(action, failure.recoveryAction(SavedInputFailure.RETRY_SELECTION));
    assertEquals(Actions.get(action).name(), failure.recoveryLabel());
  }

  @Test
  void anAmbiguousRefusalKeepsTheRetryForTheOriginOfTheSelection() {
    var refusal = rejection(List.of(Map.of("input", "snapshot"), Map.of("input", "registry")));
    var failure = SavedInputFailure.decode(refusal);

    assertNull(failure.input());
    assertEquals(
        "Studio couldn’t select the previous world snapshot or block list.",
        failure.savedHeadline());
    assertEquals(
        "The engine couldn’t use the selected world snapshot or block list.",
        failure.description());
    assertEquals(refusal.details(), failure.details());
    assertEquals(
        "language.retry-saved-files", failure.recoveryAction(SavedInputFailure.RETRY_SAVED));
    assertEquals(
        "language.retry-selection", failure.recoveryAction(SavedInputFailure.RETRY_SELECTION));
    assertEquals("Retry", failure.recoveryLabel());
  }

  @Test
  void aTimeoutRetainsItsDescriptionAndExactDetailsForANewSelection() {
    var timeout = new TimeoutException("ae/context");
    var failure = SavedInputFailure.decode(new CompletionException(timeout));

    assertNull(failure.input());
    assertEquals("The engine didn’t answer in time.", failure.description());
    assertEquals(timeout.toString(), failure.details());
  }

  private static ServeRefusal rejection(List<Map<String, String>> problems) {
    return new ServeRefusal(-32803, "Context rejected", Map.of("problems", problems));
  }
}
