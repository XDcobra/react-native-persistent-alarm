require "json"

package = JSON.parse(File.read(File.join(__dir__, "package.json")))

Pod::Spec.new do |s|
  s.name         = "PersistentAlarm"
  s.version      = package["version"]
  s.summary      = package["description"]
  s.homepage     = package["homepage"]
  s.license      = package["license"]
  s.authors      = package["author"]

  s.platforms    = { :ios => min_ios_version_supported }
  s.source       = { :git => "https://github.com/XDcobra/react-native-persistent-alarm.git", :tag => "v#{s.version}" }

  s.source_files = "ios/**/*.{h,m,mm,swift,cpp}"
  s.public_header_files = "ios/Bridge/include/*.h"
  # iOS only finds sounds in the root of the app bundle, so this must not be a resource bundle.
  s.resources = "ios/Resources/persistent-alarm-1.wav"
  s.swift_version = "5.0"
  s.library = "sqlite3"
  # They only exist from iOS 26 on, and an app that supports older versions has to start there, too.
  s.weak_frameworks = "AlarmKit", "AppIntents"

  install_modules_dependencies(s)
end
