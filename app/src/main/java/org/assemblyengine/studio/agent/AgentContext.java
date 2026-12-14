package org.assemblyengine.studio.agent;

import java.util.LinkedHashMap;
import java.util.List;
import org.assemblyengine.studio.json.Json;

/// An EDT snapshot, encoded in a fixed field order independently of the user's message.
///
/// It says what the builder is looking at, and which world snapshot and block list the site uses
/// now, which a fetch can change while the session runs. Which engine the agent runs, and what it
/// may run, is said once, as the session starts, by [AgentPolicy#instructions()], so the agent is
/// never told two things. Nothing here names a servers file or a key.
///
/// @param snapshot the digest of the world snapshot the site uses, or an empty text when it has
///   none
/// @param registry the digest of the block list the site uses, or an empty text when it has none
public record AgentContext(
    String selection,
    String openFile,
    List<Double> camera,
    List<String> findings,
    String annotations,
    String snapshot,
    String registry) {
  public AgentContext {
    camera = List.copyOf(camera);
    findings = List.copyOf(findings);
    snapshot = snapshot == null ? "" : snapshot;
    registry = registry == null ? "" : registry;
  }

  /// A context for a site that uses no world snapshot or block list yet.
  public AgentContext(
      String selection,
      String openFile,
      List<Double> camera,
      List<String> findings,
      String annotations) {
    this(selection, openFile, camera, findings, annotations, "", "");
  }

  public String text() {
    var fields = new LinkedHashMap<String, Object>();
    fields.put("selection", selection);
    fields.put("openFile", openFile);
    fields.put("camera", camera);
    fields.put("findings", findings);
    fields.put("annotations", annotations);
    fields.put("snapshot", snapshot);
    fields.put("registry", registry);
    return "Site details (camera: x, y, z, yaw, pitch, distance; snapshot and registry: the world"
        + " snapshot and block list the site uses now)\n"
        + Json.encode(fields);
  }
}
