import XCTest

@testable import PersistentAlarmCore

/// Checks the tone by its numbers. Nothing here plays it.
final class AlarmToneTests: XCTestCase {
  func testTheFileIsAWavThatIOSAccepts() {
    let data = AlarmTone.wav()
    XCTAssertEqual(String(decoding: data.prefix(4), as: UTF8.self), "RIFF")
    XCTAssertEqual(String(decoding: data[8..<16], as: UTF8.self), "WAVEfmt ")
    // iOS replaces a sound of 30 seconds or more with its default.
    XCTAssertEqual(data.count, 44 + 29 * 22_050 * 2)
  }

  func testTheToneGetsLouderAndIsNeverCutOff() {
    let samples = AlarmTone.wav().dropFirst(44).withUnsafeBytes {
      Array($0.bindMemory(to: Int16.self))
    }
    func peak(_ second: Int) -> Int {
      samples[second * AlarmTone.sampleRate..<(second + 1) * AlarmTone.sampleRate]
        .map { abs(Int($0)) }.max()!
    }
    XCTAssertGreaterThan(peak(0), 5_000)
    XCTAssertGreaterThan(peak(12), peak(0) * 2)
    XCTAssertLessThan(peak(12), 32_000)
  }
}
