package org.assemblyengine.studio.workspace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import org.assemblyengine.studio.api.Contributions;
import org.assemblyengine.studio.api.Contributions.Picture;
import org.assemblyengine.studio.api.Contributions.Picture.Point;
import org.assemblyengine.studio.api.Contributions.Picture.Stroke;
import org.assemblyengine.studio.api.Jobs;
import org.assemblyengine.studio.theme.Theme;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LiveProviderTest {
  @TempDir Path temporary;

  @Test
  void aPictureLookupBelongsToThePublicationThatPreparedIt() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    ExtensionUiFixture.edt(() -> {
      var context = ExtensionUiFixture.extra(opened, "fixture.pictures");
      var calls = new ArrayList<String>();
      try {
        var source = new Pictures("first", calls);
        var older = context.pictures(source);
        var oldLookup = context.pictures("member", "reference").orElseThrow();
        var current = context.pictures(source);
        older.close();
        assertTrue(oldLookup.apply("stone").isEmpty());
        var lookup = context.pictures("member", "reference").orElseThrow();
        assertTrue(lookup.apply("stone").isPresent());

        var replacement = new Pictures("second", calls);
        context.pictures(replacement);
        current.close();
        assertTrue(lookup.apply("stone").isEmpty());
        var lastLookup = context.pictures("member", "reference").orElseThrow();
        assertTrue(lastLookup.apply("stone").isPresent());
        context.close();
        assertTrue(lastLookup.apply("stone").isEmpty());
        assertTrue(context.pictures("member", "reference").isEmpty());
        assertEquals(List.of("first", "second"), calls);
        return null;
      } finally {
        context.close();
        opened.view().dispose();
      }
    });
  }

  @Test
  void aLevelQueryCannotReadOrCancelThroughItsReplacement() throws Exception {
    var opened = ExtensionUiFixture.open(temporary, Theme.DARK);
    ExtensionUiFixture.edt(() -> {
      var context = ExtensionUiFixture.extra(opened, "fixture.levels");
      var calls = new ArrayList<String>();
      var address = new Jobs.Subject("ground", "height", OptionalInt.empty(), Optional.empty());
      var answer = Optional.of(new Contributions.LevelRange(2, 4));
      var source = new Ranges(calls);
      try {
        var older = context.levelRanges(source);
        var oldQuery = context.levelRangeQuery(address).orElseThrow();
        assertEquals(answer, oldQuery.range(Optional.empty()));
        var current = context.levelRanges(source);
        older.close();
        assertTrue(oldQuery.range(Optional.empty()).isEmpty());
        oldQuery.cancel(Optional.empty());
        var query = context.levelRangeQuery(address).orElseThrow();
        assertEquals(answer, query.range(Optional.empty()));
        query.cancel(Optional.empty());

        context.levelRanges((asked, footprint) -> {
          context.levelRanges(source);
          return Optional.of(new Contributions.LevelRange(8, 9));
        });
        current.close();
        query.cancel(Optional.empty());
        var changing = context.levelRangeQuery(address).orElseThrow();
        assertTrue(changing.range(Optional.empty()).isEmpty());
        var lastQuery = context.levelRangeQuery(address).orElseThrow();
        assertEquals(answer, lastQuery.range(Optional.empty()));
        context.close();
        lastQuery.cancel(Optional.empty());
        assertTrue(lastQuery.range(Optional.empty()).isEmpty());
        assertTrue(context.levelRangeQuery(address).isEmpty());
        assertEquals(List.of("query", "query", "cancel", "query"), calls);
        return null;
      } finally {
        context.close();
        opened.view().dispose();
      }
    });
  }

  private record Pictures(String label, List<String> calls)
      implements Contributions.ElementPictures {
    @Override
    public boolean pictures(String kind, String member) {
      return true;
    }

    @Override
    public Optional<Picture> picture(String element) {
      calls.add(label);
      var stroke = new Stroke(List.of(new Point(0, 0), new Point(1, 1)));
      return Optional.of(new Picture(1, 1, List.of(stroke)));
    }
  }

  private record Ranges(List<String> calls) implements Contributions.LevelRanges {
    @Override
    public Optional<Contributions.ReachableLevels> levelRange(
        Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
      calls.add("query");
      return Optional.of(new Contributions.LevelRange(2, 4));
    }

    @Override
    public void cancelLevelRange(
        Jobs.Subject address, Optional<Contributions.Footprint> footprint) {
      calls.add("cancel");
    }
  }
}
