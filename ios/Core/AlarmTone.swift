import Foundation

/// The sound of the levels `loud` and `alarm`.
///
/// Apps cannot use the alarm sounds of iOS for notifications, and iOS plays at most 30 seconds. The
/// tone is computed, so the library contains no foreign material. The file in `ios/Resources` is the
/// result of `wav()`, for the app bundle.
enum AlarmTone {
  static let fileName = "persistent-alarm-1.wav"
  static let seconds = 29
  static let sampleRate = 22_050

  /// Three short beeps per second and a half, louder with every round until the tenth second.
  private static let beepStarts = [0.0, 0.18, 0.36]
  private static let beepSeconds = 0.12
  private static let roundSeconds = 1.5
  private static let frequencies = [880.0, 1318.5]

  /// A WAV file with one channel and 16 bits per sample.
  static func wav() -> Data {
    let samples = (0..<seconds * sampleRate).map { sample(at: Double($0) / Double(sampleRate)) }
    var data = Data()
    func append<T: FixedWidthInteger>(_ value: T) {
      withUnsafeBytes(of: value.littleEndian) { data.append(contentsOf: $0) }
    }
    let size = UInt32(samples.count * 2)
    data.append(contentsOf: Array("RIFF".utf8))
    append(36 + size)
    data.append(contentsOf: Array("WAVEfmt ".utf8))
    append(UInt32(16))
    append(UInt16(1))
    append(UInt16(1))
    append(UInt32(sampleRate))
    append(UInt32(sampleRate * 2))
    append(UInt16(2))
    append(UInt16(16))
    data.append(contentsOf: Array("data".utf8))
    append(size)
    samples.withUnsafeBytes { data.append(contentsOf: $0) }
    return data
  }

  private static func sample(at time: Double) -> Int16 {
    let inRound = time.truncatingRemainder(dividingBy: roundSeconds)
    guard let start = beepStarts.last(where: { $0 <= inRound }), inRound < start + beepSeconds
    else { return 0 }
    let position = inRound - start
    // Without a soft start and end every beep would begin and end with a click.
    let envelope = min(1, min(position, beepSeconds - position) / 0.008)
    let loudness = 0.35 + 0.55 * min(1, time / 10)
    let wave = frequencies.map { sin(2 * .pi * $0 * position) }.reduce(0, +) / 2
    return Int16((wave * envelope * loudness * Double(Int16.max)).rounded())
  }
}
