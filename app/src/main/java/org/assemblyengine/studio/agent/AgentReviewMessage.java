package org.assemblyengine.studio.agent;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Annotation;

/// Keeps review notes and their places distinct from Studio's current selection and camera.
public final class AgentReviewMessage {
  private AgentReviewMessage() {}

  /// What the agent is sent.
  public static String text(long checkpoint, List<Annotation> comments) {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("checkpoint", checkpoint);
    fields.put(
        "comments",
        comments.stream()
            .map(comment -> {
              var entry = new LinkedHashMap<String, Object>();
              entry.put("note", comment.note());
              entry.put("element", comment.element().orElse(null));
              entry.put("file", comment.file().orElse(null));
              entry.put("line", comment.line().orElse(null));
              entry.put("at", comment.at().map(at -> List.of(at.x(), at.y(), at.z())).orElse(null));
              comment
                  .box()
                  .ifPresent(box -> {
                    var bounds = new LinkedHashMap<String, Object>();
                    bounds.put("min", List.of(box.min().x(), box.min().y(), box.min().z()));
                    bounds.put("max", List.of(box.max().x(), box.max().y(), box.max().z()));
                    entry.put("box", bounds);
                  });
              return entry;
            })
            .toList());
    return "Review comments\n" + Json.encode(fields);
  }

  /// The same comments as the conversation shows them to the person who wrote them. The fields sent
  /// to the agent are for it to read, so here each comment is its place and then its words.
  public static String shown(List<Annotation> comments) {
    if (comments.size() == 1) {
      var comment = comments.getFirst();
      var place = place(comment);
      return "Review comment" + (place.isEmpty() ? "" : " on " + place) + "\n" + comment.note();
    }
    var shown = new StringBuilder("Review comments");
    for (var comment : comments) {
      var place = place(comment);
      shown.append("\n\n").append(place.isEmpty() ? "" : place + "\n").append(comment.note());
    }
    return shown.toString();
  }

  private static String place(Annotation comment) {
    var file = comment.file().map(name -> name + comment.line().map(line -> ":" + line).orElse(""));
    var cells =
        comment
            .at()
            .map(at -> at.x() + ", " + at.y() + ", " + at.z())
            .or(() -> comment.box().map(Annotation.Box::copyRange));
    return Stream.of(file.orElse(""), comment.addressLabel(), cells.orElse(""))
        .filter(part -> !part.isEmpty())
        .collect(Collectors.joining(" · "));
  }
}
