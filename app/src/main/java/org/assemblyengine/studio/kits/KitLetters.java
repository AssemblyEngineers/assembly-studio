package org.assemblyengine.studio.kits;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/// The legend letter of each paint of a `.aekit` kit, and for a paint with none the letter painting
/// gives it. Studio asks the engine to paint the grids and reads the legend back, so it keeps no
/// second copy of the rule that names a letter.
///
/// The letters still to come depend on the legend, the paints and the order in which cells first
/// use the paints that have none, so the engine is asked again only when one of these changes. A
/// paint that no cell uses is asked about on its own, as the letter it would get if it were painted
/// after the others.
///
/// Used on the event thread.
final class KitLetters {
  /// How a paint stands with the legend.
  enum Standing {
    /// It has a letter.
    LEGEND,
    /// A cell uses it and the text does not yet, so the stroke on its way gives it a letter.
    PAINTING,
    /// No cell uses it, and one that did would be given a letter.
    IF_PAINTED,
    /// The legend and the paints already in use leave no letter for it.
    NONE_LEFT,
    /// It has no letter, in a kit that takes no painting.
    ABSENT
  }

  private final @Nullable KitPainting painting;
  private final Runnable changed;
  private @Nullable String original;
  private KitDetails details;
  private @Nullable Kit kit;
  private List<String> used = List.of();
  private final Map<String, String> answers = new HashMap<>();
  // Counts the questions, so only the latest one's answers are kept.
  private int question;
  private boolean failed;
  private boolean stopped;

  /// @param painting null for a kit that takes no painting
  /// @param read what the engine says of the kit as it was opened
  /// @param changed told each time a letter or a standing may have changed
  KitLetters(@Nullable KitPainting painting, KitDetails read, Runnable changed) {
    this.painting = painting;
    this.details = read;
    this.changed = changed;
  }

  /// Follows the kit as it is now painted over `text`, which reads with `read`.
  void follow(String text, KitDetails read, Kit painted) {
    var now = read.unlettered(painted);
    boolean same =
        original != null
            && read.legend().equals(details.legend())
            && read.paints().equals(details.paints())
            && now.equals(used);
    original = text;
    details = read;
    kit = painted;
    used = now;
    if (!same) ask();
    changed.run();
  }

  /// Asks again if the engine did not answer the last time.
  void retry() {
    if (failed) ask();
  }

  /// Drops every answer still to come.
  void stop() {
    stopped = true;
    question++;
  }

  Standing standing(String paint) {
    if (details.letter(paint).isPresent()) return Standing.LEGEND;
    if (painting == null) return Standing.ABSENT;
    // A stroke can take the last letters while other paint goes in, so a paint in use may have
    // none.
    if (used.contains(paint))
      return used.size() > details.free() ? Standing.NONE_LEFT : Standing.PAINTING;
    return used.size() < details.free() ? Standing.IF_PAINTED : Standing.NONE_LEFT;
  }

  /// The letter to show for `paint`, or empty while there is none to show.
  Optional<String> letter(String paint) {
    return details.letter(paint).or(() -> Optional.ofNullable(answers.get(paint)));
  }

  private void ask() {
    answers.clear();
    failed = false;
    int asked = ++question;
    if (painting == null || stopped) return;
    // Only follow and retry ask, and a retry comes after a question, so follow has set both.
    var text = Objects.requireNonNull(original);
    var grids = new EngineKits.Grids(Objects.requireNonNull(kit), details);
    if (used.isEmpty()) askUnused(asked, text, grids, 0);
    else
      paint(
          asked,
          text,
          grids,
          painted -> {
            // Painting that isn't refused holds the text and its details.
            var read = Objects.requireNonNull(painted.details());
            for (var letter : read.added(grids.details()))
              answers.put(letter.paint(), letter.letter());
            changed.run();
            askUnused(
                asked,
                Objects.requireNonNull(painted.text()),
                new EngineKits.Grids(grids.kit(), read),
                0);
          });
  }

  /// Asks about the first paint from `from` that still has no letter in `text`, then the next.
  private void askUnused(int asked, String text, EngineKits.Grids grids, int from) {
    if (grids.details().free() == 0) return;
    var paints = grids.details().paints();
    for (int i = from; i < paints.size(); i++) {
      var name = paints.get(i).name();
      if (grids.details().letter(name).isPresent()) continue;
      int next = i + 1;
      paint(
          asked,
          text,
          new EngineKits.Grids(probe(grids.kit(), name), grids.details()),
          painted -> {
            Objects.requireNonNull(painted.details())
                .letter(name)
                .ifPresent(letter -> answers.put(name, letter));
            changed.run();
            askUnused(asked, text, grids, next);
          });
      return;
    }
  }

  private void paint(
      int asked, String text, EngineKits.Grids grids, Consumer<KitPainting.Painted> answered) {
    // ask stops short of here for a kit that takes no painting.
    Objects.requireNonNull(painting)
        .paint(text, grids)
        .thenAccept(painted -> {
          if (asked != question) return;
          if (painted.refusal() == null) answered.accept(painted);
          else {
            failed = true;
            changed.run();
          }
        });
  }

  /// `kit` with `paint` in its first cell. Which cell does not matter: every other paint it uses
  /// has its letter in the text the question is about.
  private static Kit probe(Kit kit, String paint) {
    var first = kit.sections().getFirst();
    var cells = new ArrayList<>(first.cells());
    cells.set(0, paint);
    var sections = new ArrayList<>(kit.sections());
    sections.set(
        0, new Kit.Section(first.name(), first.width(), first.height(), first.bay(), cells));
    return new Kit(kit.fills(), sections);
  }
}
