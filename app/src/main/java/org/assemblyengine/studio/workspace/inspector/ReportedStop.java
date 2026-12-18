package org.assemblyengine.studio.workspace.inspector;

import org.assemblyengine.studio.serve.JobClient;

/// A solver stop that an extension's job reported for an element, with whether the builder gave the
/// reason and whether it was reported against an earlier design.
public record ReportedStop(JobClient.Stop value, boolean builderReason, boolean earlierDesign) {}
