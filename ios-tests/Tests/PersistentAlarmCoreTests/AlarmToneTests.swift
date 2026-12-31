import XCTest

@testable import PersistentAlarmCore

/// Checks the tone by its numbers. Nothing here plays it.
final class AlarmToneTests: XCTestCase {
  private var folder: URL!

  override func setUpWithError() throws {
    folder = FileManager.default.temporaryDirectory
      .appendingPathComponent("persistent-alarm-\(UUID().uuidString)")
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
  }

  override func tearDown() {
    try? FileManager.default.removeItem(at: folder)
  }

  /// An app that has the tone in its bundle, or not.
  private func sounds(inBundle: Bool) throws -> SoundFiles {
    let app = folder.appendingPathComponent("\(UUID().uuidString).bundle")
    try FileManager.default.createDirectory(at: app, withIntermediateDirectories: true)
    let files = ["bells.caf"] + (inBundle ? [AlarmTone.fileName] : [])
    for file in files { try Data().write(to: app.appendingPathComponent(file)) }
    let bundle = try XCTUnwrap(Bundle(url: app))
    return SoundFiles(bundle: bundle, folder: folder.appendingPathComponent("Sounds"))
  }

  func testTheFileIsAWavThatIOSAccepts() {
    let data = AlarmTone.wav()
    XCTAssertEqual(String(decoding: data.prefix(4), as: UTF8.self), "RIFF")
    XCTAssertEqual(String(decoding: data[8..<16], as: UTF8.self), "WAVEfmt ")
    // iOS replaces a sound of 30 seconds or more with its default.
    XCTAssertEqual(data.count, 44 + 29 * 22_050 * 2)
  }

  /// CocoaPods copies this file into the app. It has to be the output of `AlarmTone.wav()`.
  func testTheFileForTheAppBundleIsTheSameTone() throws {
    let root = URL(fileURLWithPath: #filePath).deletingLastPathComponent()
      .deletingLastPathComponent().deletingLastPathComponent().deletingLastPathComponent()
    let resources = root.appendingPathComponent("ios/Resources")
    let shipped = try Data(contentsOf: resources.appendingPathComponent(AlarmTone.fileName))
    let computed = AlarmTone.wav()
    XCTAssertEqual(shipped.count, computed.count)
    XCTAssertEqual(shipped.prefix(44), computed.prefix(44))
    let samples = [shipped, computed].map { data in
      data.dropFirst(44).withUnsafeBytes { Array($0.bindMemory(to: Int16.self)) }
    }
    // Another version of macOS may round the last digit in another way.
    XCTAssertTrue(zip(samples[0], samples[1]).allSatisfy { abs(Int($0) - Int($1)) <= 1 })
  }

  func testAToneInTheAppBundleIsNotWrittenAgain() throws {
    let sounds = try sounds(inBundle: true)
    try sounds.install()
    XCTAssertFalse(FileManager.default.fileExists(atPath: sounds.folder.path))
    XCTAssertEqual(sounds.file(for: .standard), AlarmTone.fileName)
  }

  func testWithoutItInTheAppBundleTheToneIsWritten() throws {
    let sounds = try sounds(inBundle: false)
    XCTAssertNil(sounds.file(for: .standard))
    try sounds.install()
    XCTAssertEqual(sounds.file(for: .standard), AlarmTone.fileName)
    let file = sounds.folder.appendingPathComponent(AlarmTone.fileName)
    XCTAssertEqual(try Data(contentsOf: file), AlarmTone.wav())
    // The next start leaves it alone.
    try Data().write(to: file)
    try sounds.install()
    XCTAssertEqual(try Data(contentsOf: file), Data())
  }

  /// On a Mac the app may not write into the folder.
  func testAToneThatCannotBeWrittenIsNotPromised() throws {
    try Data().write(to: folder.appendingPathComponent("Sounds"))
    let sounds = try sounds(inBundle: false)
    XCTAssertThrowsError(try sounds.install())
    XCTAssertNil(sounds.file(for: .standard))
    XCTAssertEqual(sounds.file(for: .custom("bells")), "bells.caf")
    XCTAssertNil(sounds.file(for: .custom("gong")))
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
