package org.assemblyengine.studio.documents;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class DesignTextTest {
  @Test
  void changesOnlyTheCoordinateWithinItsRow() {
    String original =
        "grade site {\r\n\tpad = [{level   = -60 box = {max = [7, -56, 7] min = [6,-64,6]}}]\r\n"
            + "\trate = 2/6 # author spelling\r\n}";
    String printed =
        """
        grade site {
          pad = [
            {
              box = {
                min = [6, -64, 6]
                max = [8, -56, 7]
              }
              level = -60
            }
          ]
          rate = 1/3 # author spelling
        }\
        """;
    assertEquals(original.replace("[7, -56", "[8, -56"), DesignText.rewrite(original, printed));
  }

  @Test
  void appendsAnInlineRecordWithoutReformattingExistingRows() {
    String original = "[{level = -60 box = {min = [2,2,2] max = [3,3,3]}}]";
    String printed =
        """
        [
          { box = { min = [2, 2, 2] max = [3, 3, 3] } level = -60 },
          { box = { min = [4, 4, 4] max = [5, 5, 5] } level = -61 }
        ]\
        """;
    assertEquals(
        "[{level = -60 box = {min = [2,2,2] max = [3,3,3]}}, "
            + "{ box = { min = [4, 4, 4] max = [5, 5, 5] } level = -61 }]",
        DesignText.rewrite(original, printed));
  }

  @Test
  void changesAQuotedValueWithoutTouchingItsEscapesOrCommentLikeText() {
    String original = "site name { file = \"# \\\" # \"  tag = \"before\" }";
    assertEquals(
        original.replace("before", "after"),
        DesignText.rewrite(original, "site name {\n  file = \"# \\\" # \"\n  tag = \"after\"\n}"));
  }

  @Test
  void appendsAListItemWithoutTakingThePreviousItemsComment() {
    assertEquals(
        "[\n  1, # first item\n  2\n]", DesignText.rewrite("[\n  1 # first item\n]", "[1, 2]"));
  }

  @Test
  void insertsASettingBeforeTheClosingLineWithoutMovingTheTrailingComment() {
    String original = "site name {\r\n\tfirst  = 2\r\n\t# last word\r\n}";
    String printed = "site name {\n  first = 2\n  # last word\n  second = 3\n}";
    assertEquals(
        "site name {\r\n\tfirst  = 2\r\n\t# last word\r\n\tsecond = 3\r\n}",
        DesignText.rewrite(original, printed));
  }

  @Test
  void removesTheMiddleItemAndItsCommaWithoutRemovingComments() {
    assertEquals(
        "[1, # do not remove this\n3]",
        DesignText.rewrite("[1, 2, # do not remove this\n3]", "[1, 3]"));
  }

  @Test
  void removingASettingAloneOnItsLineTakesTheWholeLine() {
    String original = "earthwork grade {\r\n  fits = [\"berm\"]\r\n  cut_slope = 1/2  \r\n}\r\n";
    String printed = "earthwork grade {\n  fits = [\"berm\"]\n}";
    assertEquals(
        "earthwork grade {\r\n  fits = [\"berm\"]\r\n}\r\n", DesignText.rewrite(original, printed));
  }

  @Test
  void removingASettingThatSharesItsLineKeepsTheRestOfTheLine() {
    assertEquals(
        "earthwork grade {\n  fits = [\"berm\"]\n  rate = 2 \n}",
        DesignText.rewrite(
            "earthwork grade {\n  fits = [\"berm\"]\n  rate = 2 cut_slope = 1/2\n}",
            "earthwork grade {\n  fits = [\"berm\"]\n  rate = 2\n}"));
    assertEquals(
        "earthwork grade {\n  fits = [\"berm\"]\n   # why\n}",
        DesignText.rewrite(
            "earthwork grade {\n  fits = [\"berm\"]\n  cut_slope = 1/2 # why\n}",
            "earthwork grade {\n  fits = [\"berm\"]\n}"));
  }
}
