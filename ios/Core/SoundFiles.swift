import Foundation

/// The sound files that notifications and alarms of this app can use.
struct SoundFiles {
  /// The formats that iOS accepts for notifications.
  private static let extensions = ["caf", "wav", "aiff", "aif"]

  let bundle: Bundle
  /// `Library/Sounds` of the app. iOS looks there and then in the app bundle.
  let folder: URL

  init(
    bundle: Bundle = .main,
    folder: URL = FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0]
      .appendingPathComponent("Sounds")
  ) {
    self.bundle = bundle
    self.folder = folder
  }

  private var installedTone: URL { folder.appendingPathComponent(AlarmTone.fileName) }

  private var hasTone: Bool {
    FileManager.default.fileExists(atPath: installedTone.path)
      || bundle.url(forResource: AlarmTone.fileName, withExtension: nil) != nil
  }

  /// Puts the tone of the library where iOS finds it, unless it is there already.
  ///
  /// CocoaPods copies it into the app bundle. Swift packages and dynamic frameworks cannot do that,
  /// so the library writes the file itself. That fails on a Mac, where the folder belongs to the
  /// user and not to the app.
  func install() throws {
    if hasTone { return }
    try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
    // An alarm may ring after a restart, before the phone was unlocked for the first time.
    try AlarmTone.wav().write(to: installedTone, options: [.atomic, .noFileProtection])
  }

  /// The complete file name, or nil when there is no such file.
  func file(for sound: Sound) -> String? {
    guard case .custom(let name) = sound else { return hasTone ? AlarmTone.fileName : nil }
    let names = [name] + SoundFiles.extensions.map { "\(name).\($0)" }
    return names.first { candidate in
      SoundFiles.extensions.contains((candidate as NSString).pathExtension.lowercased())
        && bundle.url(forResource: candidate, withExtension: nil) != nil
    }
  }
}
