// swift-tools-version: 6.0

import PackageDescription

let package = Package(
  name: "PersistentAlarm",
  platforms: [.iOS("15.1")],
  products: [
    .library(name: "PersistentAlarm", targets: ["PersistentAlarm", "PersistentAlarmSwift"]),
  ],
  dependencies: [
    .package(name: "ReactNative", path: "../../../../xcframeworks"),
    .package(name: "React-GeneratedCode", path: "../../../ios"),
  ],
  targets: [
    .target(
      name: "PersistentAlarm",
      dependencies: [
        .product(name: "ReactHeaders", package: "ReactNative"),
        .product(name: "ReactNativeHeaders", package: "ReactNative"),
        .product(name: "ReactNativeDependenciesHeaders", package: "ReactNative"),
        .product(name: "ReactAppHeaders", package: "React-GeneratedCode"),
      ],
      path: "ios/Bridge",
      publicHeadersPath: "include",
      cxxSettings: [
        .define("DEBUG", .when(configuration: .debug)),
        .define("NDEBUG", .when(configuration: .release)),
      ]
    ),
    // A target cannot mix Swift and Objective-C++, so Swift has one of its own.
    .target(
      name: "PersistentAlarmSwift",
      dependencies: ["PersistentAlarm"],
      path: "ios",
      // A package has a bundle of its own, and iOS does not look for sounds there.
      exclude: ["Bridge", "Resources"],
      sources: ["Core", "Notifications", "App"],
      linkerSettings: [
        .linkedLibrary("sqlite3"),
      ]
    ),
  ],
  swiftLanguageModes: [.v5],
  cxxLanguageStandard: .cxx20
)
