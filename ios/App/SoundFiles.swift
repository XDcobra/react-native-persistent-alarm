import Foundation

/// The sound files that notifications and alarms of this app can use.
struct SoundFiles {
  /// The formats that iOS accepts for notifications.
  private static let extensions = ["caf", "wav", "aiff", "aif"]

  let bundle: Bundle
  /// `Library/Sounds` of the app. iOS looks there and in the app bundle.
  let folder: URL

  init(
    bundle: Bundle = .main,
    folder: URL = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0]
      .appendingPathComponent("Sounds")
  ) {
    self.bundle = bundle
    self.folder = folder
  }

  /// Puts the tone of the library where iOS finds it.
  func install() throws {
    let file = folder.appendingPathComponent(AlarmTone.fileName)
    if FileManager.default.fileExists(atPath: file.path) { return }
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // An alarm may ring after a restart, before the phone was unlocked for the first time.
    try AlarmTone.wav().write(to: file, options: [.atomic, .noFileProtection])
  }

  /// The complete file name, or nil when there is no such file.
  func file(for sound: Sound) -> String? {
    guard case .custom(let name) = sound else { return AlarmTone.fileName }
    let names = [name] + SoundFiles.extensions.map { "\(name).\($0)" }
    return names.first { candidate in
      SoundFiles.extensions.contains((candidate as NSString).pathExtension.lowercased())
        && bundle.url(forResource: candidate, withExtension: nil) != nil
    }
  }
}
