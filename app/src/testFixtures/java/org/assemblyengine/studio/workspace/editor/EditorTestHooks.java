package org.assemblyengine.studio.workspace.editor;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import org.assemblyengine.studio.editor.AeEditor;
import org.assemblyengine.studio.lsp.LanguageServer;

/// The editor's test seams, for tests of the whole window in other packages. The seams stay
/// package-private on [EditorPanel], so main code outside the editor cannot reach them.
public final class EditorTestHooks {
  private EditorTestHooks() {}

  /// Pauses the next admitted decision on the file worker without holding up the event thread.
  public static void afterReviewAdmission(EditorPanel editor, Runnable task) {
    editor.afterReviewAdmissionForTest(task);
  }

  /// Hands each finished save to `delivery` instead of running it at once.
  public static void saveDelivery(EditorPanel editor, Consumer<Runnable> delivery) {
    editor.saveDeliveryForTest(delivery);
  }

  /// Replaces the write a save makes on the worker, or restores the disk write for null.
  public static void saveWrite(EditorPanel editor, EditorFileOperations.SaveWrite write) {
    editor.saveWriteForTest(write);
  }

  /// Hands each diagnostics update to `delivery` instead of publishing it at once.
  public static void diagnosticDelivery(EditorPanel editor, Consumer<Runnable> delivery) {
    editor.diagnosticDeliveryForTest(delivery);
  }

  /// Hands each finished reload to `delivery` instead of running it at once.
  public static void reloadDelivery(EditorPanel editor, Consumer<Runnable> delivery) {
    editor.reloadDeliveryForTest(delivery);
  }

  /// Answers the choice between several language locations in place of the picker.
  public static void languageLocationChoice(
      EditorPanel editor, Function<List<LanguageLocation>, LanguageLocation> choice) {
    editor.languageLocationChoiceForTest(choice);
  }

  /// Receives completions in place of the popup that shows them.
  public static void completionDisplay(
      EditorPanel editor, BiConsumer<AeEditor, LanguageServer.Completions> display) {
    editor.completionDisplayForTest(display);
  }
}
