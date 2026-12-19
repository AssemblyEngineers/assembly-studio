package org.assemblyengine.studio.agent;

import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.studio.json.Json;
import org.assemblyengine.studio.proposal.Annotation;

/// Keeps review notes and their places distinct from Studio's current selection and camera.
public final class AgentReviewMessage {
  private AgentReviewMessage() {}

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
}
