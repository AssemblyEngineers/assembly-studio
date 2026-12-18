package org.assemblyengine.studio.workspace;

import org.assemblyengine.studio.serve.JobClient;

/// A solver stop that an extension's job reported for an element, with whether the builder gave the
/// reason and whether it was reported against an earlier design.
record ReportedStop(JobClient.Stop value, boolean builderReason, boolean earlierDesign) {}
