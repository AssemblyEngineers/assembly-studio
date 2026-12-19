package org.assemblyengine.studio.view3d;

/// Where a walking eye stands, in blocks. Its height does not change which world tiles are built
/// with every quad, so only the columns it stands over are given.
public record WalkingEye(double x, double z) {}
