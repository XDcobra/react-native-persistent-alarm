import Foundation

/// A moment in milliseconds since 1970, the unit of the JavaScript API.
///
/// `Date` counts in floating point seconds, so two ways to compute the same moment may differ.
struct Instant: Hashable, Comparable {
  let millis: Int64

  init(millis: Int64) {
    self.millis = millis
  }

  init(seconds: Int64) {
    millis = seconds * 1000
  }

  init(_ date: Date) {
    // Rounding to microseconds first hides the error of the floating point number.
    let micros = (date.timeIntervalSince1970 * 1_000_000).rounded()
    millis = Int64((micros / 1000).rounded(.down))
  }

  /// The start of the current second, also before 1970.
  var seconds: Int64 {
    Int64((Double(millis) / 1000).rounded(.down))
  }

  var date: Date {
    Date(timeIntervalSince1970: Double(millis) / 1000)
  }

  func adding(seconds: Int64) -> Instant {
    Instant(millis: millis + seconds * 1000)
  }

  func adding(minutes: Int) -> Instant {
    adding(seconds: Int64(minutes) * 60)
  }

  /// This moment, or the start of the next second. The triggers of iOS know only whole seconds.
  var roundedUpToSecond: Instant {
    let whole = Instant(seconds: seconds)
    return whole == self ? self : whole.adding(seconds: 1)
  }

  static func < (left: Instant, right: Instant) -> Bool {
    left.millis < right.millis
  }
}
