// swift-tools-version: 6.0
import PackageDescription

// Tests for the parts of ios/ that need no iPhone. They run on a Mac with `swift test`.
// This package is not published. The one for apps is Package.swift in the root of the repository.
let package = Package(
  name: "PersistentAlarmTests",
  platforms: [.macOS(.v13)],
  targets: [
    // Links to folders in ios/, because a package cannot use files outside of its own folder.
    .target(name: "PersistentAlarmCore"),
    .testTarget(
      name: "PersistentAlarmCoreTests",
      dependencies: ["PersistentAlarmCore"],
      resources: [.copy("Fixtures/version-1.sql")]
    ),
  ],
  swiftLanguageModes: [.v5]
)
