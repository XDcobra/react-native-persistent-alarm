import Foundation

/// Input that does not describe a valid item. `path` names the field, `reason` says what is wrong.
struct SpecError: Error, Equatable {
  let path: String
  let reason: String

  var message: String { path.isEmpty ? reason : "\(path): \(reason)" }
}

/// Limits of the format. The TypeScript wrapper and Android check the same numbers.
enum SpecLimits {
  static let maxIdLength = 128
  static let maxTitleLength = 200
  static let maxBodyLength = 2000
  static let maxSoundLength = 1000
  static let maxStages = 50
  static let maxActions = 3
  static let maxDates = 1000
  static let maxAfterMinutes = 30 * 24 * 60
  static let maxRepeatEveryMinutes = 24 * 60
  static let maxRepeatCount = 500
  static let maxChainTriggers = 1000
  static let maxSnoozeMinutes = 24 * 60
  static let maxTestSeconds = 3600

  /// Ids with this prefix belong to the library, for example the test run.
  static let reservedIdPrefix = "__"
}

private let followDevice = "follow-device"

private let weekdays: [(name: String, day: Weekday)] = [
  ("mon", .monday), ("tue", .tuesday), ("wed", .wednesday), ("thu", .thursday),
  ("fri", .friday), ("sat", .saturday), ("sun", .sunday),
]

private let presentationKeys: Set<String> = [
  "sound", "vibrate", "lockScreen", "theme", "buttonTexts", "ringScreen",
]
private let commonKeys = presentationKeys.union([
  "id", "schedule", "timeZone", "actions", "snoozeMinutes",
])

/// The texts of the test run for an app that does not bring its own.
struct TestTexts {
  var title = "Test"
  var body = "This is how it looks and sounds."
  var action = "Done"
}

/// Reads items from JSON.
///
/// Input from the app is read with `rejectUnknownKeys`, so a typo is reported instead of ignored.
/// Items read back from storage are read without it, so an app downgrade never loses an item.
struct SpecParser {
  var rejectUnknownKeys = true

  func parse(_ kind: ItemKind, _ json: String) throws -> ItemSpec {
    let root = try root(json)
    try root.allowOnly(commonKeys.union(kind == .alarm ? ["title", "body"] : ["stages"]))
    return ItemSpec(
      id: try root.id(),
      kind: kind,
      schedule: try schedule(root.child("schedule")),
      timeZone: try timeZone(root),
      stages: try kind == .alarm ? [alarmStage(root)] : reminderStages(root),
      // A reminder without a way to complete it would be a mistake, so the list is required there.
      actions: try kind == .reminder || root.has("actions") ? actions(root) : [],
      sound: try sound(root),
      vibrate: try root.optionalBool("vibrate") ?? true,
      snoozeMinutes: try root.optionalInt("snoozeMinutes", 1...SpecLimits.maxSnoozeMinutes),
      lockScreen: try lockScreen(root),
      theme: try theme(root),
      buttonTexts: try buttonTexts(root),
      ringScreen: try ringScreen(root)
    )
  }

  /// Reads the options of the test run, `texts` fills in what the app leaves out. The test uses
  /// UTC, so it also works in an hour that happens twice.
  func parseTest(_ json: String, _ texts: TestTexts, now: Instant) throws -> ItemSpec {
    let root = try root(json)
    try root.allowOnly(
      presentationKeys.union(["inSeconds", "level", "title", "body", "doneText"])
    )
    let seconds = try root.int("inSeconds", 1...SpecLimits.maxTestSeconds)
    let at = Instant(seconds: now.seconds).adding(seconds: Int64(seconds) + 1)
    let utc = TimeZone(secondsFromGMT: 0)!
    let stage = Stage(
      afterMinutes: 0,
      title: try root.optionalText("title", SpecLimits.maxTitleLength) ?? texts.title,
      body: try root.optionalText("body", SpecLimits.maxBodyLength) ?? texts.body,
      level: try level(root)
    )
    let done = try root.optionalText("doneText", SpecLimits.maxTitleLength) ?? texts.action
    return ItemSpec(
      id: SpecLimits.reservedIdPrefix + "test",
      kind: .reminder,
      schedule: .once(OccurrenceCalculator.local(at, utc)),
      timeZone: .fixed(name: "UTC", zone: utc),
      stages: [stage],
      actions: [Action(id: "done", title: done, completes: true)],
      sound: try sound(root),
      vibrate: try root.optionalBool("vibrate") ?? true,
      lockScreen: try lockScreen(root),
      theme: try theme(root),
      buttonTexts: try buttonTexts(root),
      ringScreen: try ringScreen(root)
    )
  }

  private func root(_ json: String) throws -> Node {
    let value: Any
    do {
      value = try JSONSerialization.jsonObject(with: Data(json.utf8), options: .fragmentsAllowed)
    } catch {
      throw SpecError(path: "", reason: "must be a JSON object (it cannot be read)")
    }
    guard let object = value as? [String: Any] else {
      throw SpecError(path: "", reason: "must be a JSON object")
    }
    return Node(object, path: "", strict: rejectUnknownKeys)
  }

  private func schedule(_ node: Node) throws -> Schedule {
    let type = try node.text("type", 20)
    switch type {
    case "once":
      try node.allowOnly(["type", "at"])
      guard let at = LocalTimes.parseKey(try node.text("at", 40)) else {
        throw node.error(
          "at",
          "must be a local date and time without a time zone, like 2026-12-22T08:00"
        )
      }
      return .once(at)
    case "weekly":
      try node.allowOnly(["type", "time", "days"])
      let days = try node.strings("days", 1...7).enumerated().map { index, name -> Weekday in
        guard let known = weekdays.first(where: { $0.name == name }) else {
          let names = weekdays.map(\.name).joined(separator: ", ")
          throw node.error("days[\(index)]", "must be one of \(names)")
        }
        return known.day
      }
      if Set(days).count != days.count {
        throw node.error("days", "must not contain a day twice")
      }
      return .weekly(time: try time(node), days: Set(days))
    case "dates":
      try node.allowOnly(["type", "time", "dates"])
      let dates = try node.strings("dates", 1...SpecLimits.maxDates).enumerated().map {
        index, text -> LocalDate in
        guard let date = LocalTimes.parseDate(text) else {
          throw node.error("dates[\(index)]", "must be an existing date like 2026-12-22")
        }
        return date
      }
      return .dates(time: try time(node), dates: Set(dates).sorted())
    default:
      throw node.error("type", "must be one of once, weekly, dates, but is \"\(type)\"")
    }
  }

  private func time(_ node: Node) throws -> LocalTime {
    guard let time = LocalTimes.parseTime(try node.text("time", 20)) else {
      throw node.error("time", "must be a time between 00:00 and 23:59, like 08:00")
    }
    return time
  }

  private func timeZone(_ root: Node) throws -> TimeZonePolicy {
    guard let value = root.raw("timeZone"), value as? String != followDevice else {
      return .followDevice
    }
    guard let object = value as? [String: Any] else {
      throw root.error("timeZone", "must be \"\(followDevice)\" or { fixed: \"Area/City\" }")
    }
    let node = Node(object, path: "timeZone", strict: rejectUnknownKeys)
    try node.allowOnly(["fixed"])
    let name = try node.text("fixed", 100)
    guard let zone = ianaZone(name) else {
      throw node.error("fixed", "is not a known IANA time zone: \"\(name)\"")
    }
    return .fixed(name: name, zone: zone)
  }

  /// Foundation also knows abbreviations such as `PST`, which mean different zones in different
  /// countries. Only those that are IANA names as well are accepted.
  private func ianaZone(_ name: String) -> TimeZone? {
    let ianaAbbreviations: Set<String> = [
      "UTC", "GMT", "CET", "EET", "WET", "MET", "EST", "MST", "HST",
    ]
    if TimeZone.abbreviationDictionary[name] != nil && !ianaAbbreviations.contains(name) {
      return nil
    }
    return TimeZone(identifier: name)
  }

  private func alarmStage(_ root: Node) throws -> Stage {
    Stage(
      afterMinutes: 0,
      title: try root.text("title", SpecLimits.maxTitleLength),
      body: try root.optionalText("body", SpecLimits.maxBodyLength),
      level: .alarm
    )
  }

  private func reminderStages(_ root: Node) throws -> [Stage] {
    let stages = try root.children("stages", 1...SpecLimits.maxStages).map(stage)
    let triggers = stages.reduce(0) { $0 + 1 + ($1.repeatCount ?? 0) }
    if triggers > SpecLimits.maxChainTriggers {
      throw root.error(
        "stages",
        "must not add up to more than \(SpecLimits.maxChainTriggers) notifications per occurrence"
      )
    }
    return stages
  }

  private func stage(_ node: Node) throws -> Stage {
    try node.allowOnly([
      "afterMinutes", "title", "body", "level", "repeatEveryMinutes", "repeatCount",
    ])
    let level = try level(node)
    let every = try node.optionalInt("repeatEveryMinutes", 1...SpecLimits.maxRepeatEveryMinutes)
    let count = try node.optionalInt("repeatCount", 1...SpecLimits.maxRepeatCount)
    if every == nil && count != nil {
      throw node.error("repeatEveryMinutes", "is required when repeatCount is set")
    }
    if every != nil && count == nil {
      throw node.error("repeatCount", "is required when repeatEveryMinutes is set")
    }
    let after = try node.int("afterMinutes", 0...SpecLimits.maxAfterMinutes)
    let title = try node.text("title", SpecLimits.maxTitleLength)
    let body = try node.optionalText("body", SpecLimits.maxBodyLength)
    return Stage(
      afterMinutes: after,
      title: title,
      body: body,
      level: level,
      repeatEveryMinutes: every,
      repeatCount: count
    )
  }

  private func level(_ node: Node) throws -> Level {
    guard let level = Level(rawValue: try node.text("level", 20)) else {
      throw node.error("level", "must be one of \(names(Level.self))")
    }
    return level
  }

  private func actions(_ root: Node) throws -> [Action] {
    let actions = try root.children("actions", 0...SpecLimits.maxActions).map { node -> Action in
      try node.allowOnly(["id", "title", "completes", "opensApp"])
      return Action(
        id: try node.text("id", SpecLimits.maxIdLength),
        title: try node.text("title", SpecLimits.maxTitleLength),
        completes: try node.optionalBool("completes") ?? false,
        opensApp: try node.optionalBool("opensApp") ?? false
      )
    }
    let ids = actions.map(\.id)
    if let twice = ids.first(where: { id in ids.filter { $0 == id }.count > 1 }) {
      throw root.error("actions", "must have unique ids, but \"\(twice)\" repeats")
    }
    return actions
  }

  private func sound(_ root: Node) throws -> Sound {
    switch try root.optionalText("sound", SpecLimits.maxSoundLength) {
    case nil, "default": return .standard
    case "silent": return .silent
    case .some(let name): return .custom(name)
    }
  }

  private func lockScreen(_ root: Node) throws -> LockScreen {
    guard let text = try root.optionalText("lockScreen", 20) else { return .full }
    guard let value = LockScreen(rawValue: text) else {
      throw root.error("lockScreen", "must be one of \(names(LockScreen.self))")
    }
    return value
  }

  private func theme(_ root: Node) throws -> Theme? {
    guard root.has("theme") else { return nil }
    let node = try root.child("theme")
    try node.allowOnly(["background", "text", "accent"])
    return Theme(
      background: try node.color("background"),
      text: try node.color("text"),
      accent: try node.color("accent")
    )
  }

  private func buttonTexts(_ root: Node) throws -> ButtonTexts {
    guard root.has("buttonTexts") else { return ButtonTexts() }
    let node = try root.child("buttonTexts")
    try node.allowOnly(["stop", "snooze", "later"])
    return ButtonTexts(
      stop: try node.optionalText("stop", SpecLimits.maxTitleLength),
      snooze: try node.optionalText("snooze", SpecLimits.maxTitleLength),
      later: try node.optionalText("later", SpecLimits.maxTitleLength)
    )
  }

  private func ringScreen(_ root: Node) throws -> RingScreen {
    guard root.has("ringScreen") else { return RingScreen() }
    let node = try root.child("ringScreen")
    try node.allowOnly(["slideToStop", "actionsAfterStop", "stoppedText"])
    return RingScreen(
      slideToStop: try node.optionalBool("slideToStop") ?? false,
      actionsAfterStop: try node.optionalBool("actionsAfterStop") ?? false,
      stoppedText: try node.optionalText("stoppedText", SpecLimits.maxTitleLength)
    )
  }

  private func names<T: CaseIterable & RawRepresentable>(_: T.Type) -> String
  where T.RawValue == String {
    T.allCases.map(\.rawValue).joined(separator: ", ")
  }
}

/// A JSON object together with its position in the input, for error messages.
private struct Node {
  private let json: [String: Any]
  private let path: String
  private let strict: Bool

  init(_ json: [String: Any], path: String, strict: Bool) {
    self.json = json
    self.path = path
    self.strict = strict
  }

  func raw(_ name: String) -> Any? {
    guard let value = json[name], !(value is NSNull) else { return nil }
    return value
  }

  func has(_ name: String) -> Bool { raw(name) != nil }

  func error(_ name: String, _ reason: String) -> SpecError {
    SpecError(path: join(name), reason: reason)
  }

  func allowOnly(_ names: Set<String>) throws {
    guard strict, let unknown = json.keys.sorted().first(where: { !names.contains($0) }) else {
      return
    }
    throw error(unknown, "is not a known option")
  }

  func id() throws -> String {
    let id = try text("id", SpecLimits.maxIdLength)
    if id.unicodeScalars.contains(where: { $0.value < 0x20 || 0x7F...0x9F ~= $0.value }) {
      throw error("id", "must not contain control characters")
    }
    if strict && id.hasPrefix(SpecLimits.reservedIdPrefix) {
      throw error("id", "must not start with \(SpecLimits.reservedIdPrefix)")
    }
    return id
  }

  func text(_ name: String, _ maxLength: Int) throws -> String {
    guard let value = try optionalText(name, maxLength) else { throw error(name, "is required") }
    return value
  }

  func optionalText(_ name: String, _ maxLength: Int) throws -> String? {
    guard let value = raw(name) else { return nil }
    guard let text = value as? String else { throw error(name, "must be a string") }
    if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      throw error(name, "must not be empty")
    }
    // JavaScript and Kotlin count UTF-16 units, Swift would count characters.
    if text.utf16.count > maxLength {
      throw error(name, "must not be longer than \(maxLength) characters")
    }
    return text
  }

  func int(_ name: String, _ range: ClosedRange<Int>) throws -> Int {
    guard let value = try optionalInt(name, range) else { throw error(name, "is required") }
    return value
  }

  func optionalInt(_ name: String, _ range: ClosedRange<Int>) throws -> Int? {
    guard let value = raw(name) else { return nil }
    guard
      let number = value as? NSNumber, !isBool(number),
      let whole = Int(exactly: number.doubleValue), range.contains(whole)
    else {
      throw error(
        name,
        "must be a whole number between \(range.lowerBound) and \(range.upperBound)"
      )
    }
    return whole
  }

  func optionalBool(_ name: String) throws -> Bool? {
    guard let value = raw(name) else { return nil }
    guard let number = value as? NSNumber, isBool(number) else {
      throw error(name, "must be true or false")
    }
    return number.boolValue
  }

  func child(_ name: String) throws -> Node {
    guard let value = raw(name) else { throw error(name, "is required") }
    return try node(value, name)
  }

  func children(_ name: String, _ size: ClosedRange<Int>) throws -> [Node] {
    try list(name, size).enumerated().map { try node($1, "\(name)[\($0)]") }
  }

  func strings(_ name: String, _ size: ClosedRange<Int>) throws -> [String] {
    try list(name, size).enumerated().map { index, value in
      guard let text = value as? String else {
        throw error("\(name)[\(index)]", "must be a string")
      }
      return text
    }
  }

  func color(_ name: String) throws -> Int {
    let text = try text(name, 20)
    let digits = text.dropFirst()
    guard text.hasPrefix("#"), digits.count == 6, digits.allSatisfy(\.isHexDigit),
      let value = Int(digits, radix: 16)
    else { throw error(name, "must be a color like #1A2B3C") }
    return value
  }

  private func node(_ value: Any, _ name: String) throws -> Node {
    guard let object = value as? [String: Any] else { throw error(name, "must be an object") }
    return Node(object, path: join(name), strict: strict)
  }

  private func list(_ name: String, _ size: ClosedRange<Int>) throws -> [Any] {
    guard let value = raw(name) else { throw error(name, "is required") }
    guard let list = value as? [Any] else { throw error(name, "must be a list") }
    guard size.contains(list.count) else {
      throw error(
        name,
        "must have between \(size.lowerBound) and \(size.upperBound) entries, but has \(list.count)"
      )
    }
    return list
  }

  /// Foundation reads `true` as a number too.
  private func isBool(_ number: NSNumber) -> Bool {
    CFGetTypeID(number) == CFBooleanGetTypeID()
  }

  private func join(_ name: String) -> String { path.isEmpty ? name : "\(path).\(name)" }
}

/// Writes items in the form that `SpecParser` reads, with all defaults filled in.
enum SpecWriter {
  static func write(_ spec: ItemSpec) -> [String: Any] {
    var json: [String: Any] = [
      "id": spec.id,
      "schedule": write(spec.schedule),
      "actions": spec.actions.map(write),
      "vibrate": spec.vibrate,
      "lockScreen": spec.lockScreen.rawValue,
    ]
    switch spec.timeZone {
    case .followDevice: json["timeZone"] = followDevice
    case .fixed(let name, _): json["timeZone"] = ["fixed": name]
    }
    switch spec.kind {
    case .alarm:
      json["title"] = spec.stages[0].title
      json["body"] = spec.stages[0].body
    case .reminder:
      json["stages"] = spec.stages.map(write)
    }
    switch spec.sound {
    case .standard: json["sound"] = "default"
    case .silent: json["sound"] = "silent"
    case .custom(let name): json["sound"] = name
    }
    json["snoozeMinutes"] = spec.snoozeMinutes
    if let theme = spec.theme {
      json["theme"] = [
        "background": color(theme.background),
        "text": color(theme.text),
        "accent": color(theme.accent),
      ]
    }
    if spec.buttonTexts != ButtonTexts() {
      var texts: [String: String] = [:]
      texts["stop"] = spec.buttonTexts.stop
      texts["snooze"] = spec.buttonTexts.snooze
      texts["later"] = spec.buttonTexts.later
      json["buttonTexts"] = texts
    }
    if spec.ringScreen != RingScreen() {
      var screen: [String: Any] = [
        "slideToStop": spec.ringScreen.slideToStop,
        "actionsAfterStop": spec.ringScreen.actionsAfterStop,
      ]
      screen["stoppedText"] = spec.ringScreen.stoppedText
      json["ringScreen"] = screen
    }
    return json
  }

  private static func write(_ schedule: Schedule) -> [String: Any] {
    switch schedule {
    case .once(let at):
      return ["type": "once", "at": LocalTimes.formatKey(at)]
    case .weekly(let time, let days):
      return [
        "type": "weekly",
        "time": LocalTimes.format(time),
        "days": weekdays.filter { days.contains($0.day) }.map(\.name),
      ]
    case .dates(let time, let dates):
      return [
        "type": "dates",
        "time": LocalTimes.format(time),
        "dates": dates.map { LocalTimes.format($0) },
      ]
    }
  }

  private static func write(_ stage: Stage) -> [String: Any] {
    var json: [String: Any] = [
      "afterMinutes": stage.afterMinutes,
      "title": stage.title,
      "level": stage.level.rawValue,
    ]
    json["body"] = stage.body
    json["repeatEveryMinutes"] = stage.repeatEveryMinutes
    json["repeatCount"] = stage.repeatCount
    return json
  }

  private static func write(_ action: Action) -> [String: Any] {
    [
      "id": action.id,
      "title": action.title,
      "completes": action.completes,
      "opensApp": action.opensApp,
    ]
  }

  private static func color(_ value: Int) -> String {
    let digits = String(value, radix: 16, uppercase: true)
    return "#" + String(repeating: "0", count: 6 - digits.count) + digits
  }
}

enum Json {
  /// The values come from this library, so they always have a JSON form.
  static func text(_ value: Any) -> String {
    let options: JSONSerialization.WritingOptions = [.sortedKeys, .withoutEscapingSlashes]
    guard
      JSONSerialization.isValidJSONObject(value),
      let data = try? JSONSerialization.data(withJSONObject: value, options: options)
    else { return "null" }
    return String(decoding: data, as: UTF8.self)
  }
}
