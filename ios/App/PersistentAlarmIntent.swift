#if canImport(AlarmKit)
  import AppIntents

  /// Runs when the user touches an alarm of AlarmKit. iOS starts the app in the background for it.
  ///
  /// iOS finds it through the metadata that Xcode collects from the library while it builds the app.
  @available(iOS 26.0, *)
  public struct PersistentAlarmIntent: LiveActivityIntent {
    public static let title: LocalizedStringResource = "React to an alarm"
    /// It only makes sense on the alarm itself, not in the Shortcuts app.
    public static let isDiscoverable = false

    @Parameter(title: "Alarm") var alarmId: String
    @Parameter(title: "Occurrence") var occurrence: String?
    @Parameter(title: "Reaction") var reaction: String

    public init() {}

    init(_ content: AlertContent, _ reaction: AlarmReaction) {
      alarmId = content.id
      occurrence = content.occurrence
      self.reaction = reaction.text
    }

    public func perform() async throws -> some IntentResult {
      if let reaction = AlarmReaction(text: reaction) {
        await AlarmRuntime.shared.handle(reaction, id: alarmId, occurrence: occurrence)
      }
      return .result()
    }
  }

  /// Tells Xcode that this library contains intents.
  @available(iOS 26.0, *)
  public struct PersistentAlarmIntents: AppIntentsPackage {}
#endif
