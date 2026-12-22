package org.assemblyengine.studio.view3d;

import java.util.List;

/// Shared plot coordinates keep ticks, data and the pointer on the same axes, even with normalized
/// heights.
///
/// @param low the normalized height at the bottom edge
/// @param high the normalized height at the top edge
/// @param heightUnit what a height is divided by to normalize it
/// @param sideOn whether one scale applies to both axes
record ProfilePlot(
    int left,
    int top,
    int width,
    int height,
    double longest,
    double low,
    double high,
    double heightUnit,
    double scaleY,
    boolean sideOn) {
  /// Fits what the sources draw into the box. `headroom` pixels stay free above the highest value,
  /// for the heads and labels of markers.
  static ProfilePlot fit(
      List<ProfileData> drawn, int left, int top, int width, int height, int headroom) {
    var extent = Extent.of(drawn);
    double longest = Math.max(extent.longest, 1);
    // Keep even distant outliers finite and leave room for padding without rounding it away.
    double heightUnit = Math.max(1, Math.max(Math.abs(extent.low), Math.abs(extent.high)) / 1e12);
    double low = extent.low / heightUnit;
    double high = extent.high / heightUnit;
    if (high - low < 1) {
      // A flat set of lines still needs a span.
      low -= 1;
      high += 1;
    }
    double pad = (high - low) * 0.05;
    low -= pad;
    high += pad;
    int room = Math.min(headroom, height / 2);
    boolean sideOn = heightUnit == 1 && drawn.stream().allMatch(ProfileData::sideOn);
    double scaleY = (height - room) / (high - low);
    double spare = 0;
    if (sideOn) {
      // Use one scale on both axes and give any spare room to the shorter span.
      scaleY = Math.min(width / longest, scaleY);
      longest = width / scaleY;
      spare = (height - room) / scaleY - (high - low);
    }
    low -= spare / 2;
    high += spare / 2 + room / scaleY;
    return new ProfilePlot(
        left, top, width, height, longest, low, high, heightUnit, scaleY, sideOn);
  }

  int right() {
    return left + width;
  }

  int bottom() {
    return top + height;
  }

  /// The pixel column of a distance.
  double x(double distance) {
    return left + distance / longest * width;
  }

  /// The pixel row of a height.
  double y(double height) {
    return bottom() - (height / heightUnit - low) * scaleY;
  }

  double distanceAt(double x) {
    return Math.clamp((x - left) / width * longest, 0, longest);
  }

  double heightAt(double y) {
    return (low + (bottom() - y) / scaleY) * heightUnit;
  }

  boolean contains(int x, int y) {
    return x >= left && x <= right() && y >= top && y <= bottom();
  }

  /// The distances and heights that the lines, bands and markers cover.
  private static final class Extent {
    private double longest;
    private double low = Double.MAX_VALUE;
    private double high = -Double.MAX_VALUE;

    static Extent of(List<ProfileData> drawn) {
      var extent = new Extent();
      for (var data : drawn) {
        for (var series : data.series())
          for (var line : series.runs())
            for (var point : line.points()) extent.add(point.distance(), point.height());
        for (var band : data.bands()) {
          for (var point : band.upper()) extent.add(point.distance(), point.height());
          for (var point : band.lower()) extent.add(point.distance(), point.height());
        }
        for (var marker : data.markers()) {
          extent.add(marker.distance(), marker.low());
          extent.add(marker.distance(), marker.high());
        }
      }
      return extent;
    }

    private void add(double distance, double height) {
      longest = Math.max(longest, distance);
      low = Math.min(low, height);
      high = Math.max(high, height);
    }
  }
}
