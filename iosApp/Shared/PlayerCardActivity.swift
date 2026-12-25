import ActivityKit
import AppIntents

/// ReChord's card on the lock screen, as the app sends it and the ReChordCard extension draws it.
struct PlayerCardAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var songId: String
        var title: String
        var artist: String
        var shuffle: Bool
        var liked: Bool
        var canLike: Bool
    }
}

/// What the card's buttons do. iOS runs a LiveActivityIntent in the app's own process, where these
/// are set at launch; in the extension, which only draws the buttons, they stay empty.
enum PlayerCardActions {
    @MainActor static var shuffle: () -> Void = {}
    @MainActor static var like: (_ songId: String) -> Void = { _ in }
}

struct ToggleShuffleIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Shuffle"
    static let isDiscoverable = false

    @MainActor func perform() async throws -> some IntentResult {
        PlayerCardActions.shuffle()
        return .result()
    }
}

struct ToggleLikeIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Like"
    static let isDiscoverable = false

    /// The song the card showed when it was tapped: the music may already be on the next one.
    @Parameter(title: "Song") var songId: String

    init() {}
    init(songId: String) { self.songId = songId }

    @MainActor func perform() async throws -> some IntentResult {
        PlayerCardActions.like(songId)
        return .result()
    }
}
