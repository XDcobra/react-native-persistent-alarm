Cases that Android and iOS have to agree on. Both test suites read these files: `SharedCasesTest.kt`
and `SharedCasesTests.swift`. Add a case here when a rule of the format or of time changes.

- `specs.json`: options as JSON, and what comes back or which error text is reported
- `occurrences.json`: the next occurrences of a schedule after a moment
- `chains.json`: the triggers of an occurrence, in minutes after its start
