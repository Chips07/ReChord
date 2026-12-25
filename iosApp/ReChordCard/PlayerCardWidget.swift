import ActivityKit
import AppIntents
import SwiftUI
import WidgetKit

@main
struct ReChordCard: WidgetBundle {
    var body: some Widget { PlayerCardWidget() }
}

/// Shuffle and Like beside iOS's own music card, which has room for neither. The artist is here
/// too: that card shows the line being sung in its place.
struct PlayerCardWidget: Widget {
    var body: some WidgetConfiguration {
        ActivityConfiguration(for: PlayerCardAttributes.self) { context in
            Card(state: context.state)
                .padding(.horizontal, 16)
                .padding(.vertical, 12)
                .foregroundStyle(.white)
                .activityBackgroundTint(.black.opacity(0.55))
                .activitySystemActionForegroundColor(.white)
        } dynamicIsland: { context in
            DynamicIsland {
                DynamicIslandExpandedRegion(.bottom) { Card(state: context.state) }
            } compactLeading: {
                Image(systemName: "music.note")
            } compactTrailing: {
                EmptyView()
            } minimal: {
                Image(systemName: "music.note")
            }
        }
    }
}

private struct Card: View {
    let state: PlayerCardAttributes.ContentState

    var body: some View {
        HStack(spacing: 4) {
            VStack(alignment: .leading, spacing: 2) {
                Text(state.title).font(.headline)
                Text(state.artist).font(.subheadline).foregroundStyle(.white.opacity(0.7))
            }
            .lineLimit(1)
            Spacer(minLength: 8)
            CardButton(intent: ToggleShuffleIntent(), icon: "shuffle", label: "Shuffle", on: state.shuffle)
            if state.canLike {
                CardButton(intent: ToggleLikeIntent(songId: state.songId), icon: state.liked ? "heart.fill" : "heart", label: "Like", on: state.liked)
            }
        }
        .dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }
}

/// On is a filled circle, as the player's own toggles.
private struct CardButton<I: AppIntent>: View {
    let intent: I
    let icon: String
    let label: String
    let on: Bool

    var body: some View {
        Button(intent: intent) {
            Image(systemName: icon)
                .font(.system(size: 15, weight: .semibold))
                .foregroundStyle(on ? .black : .white)
                .frame(width: 34, height: 34)
                .background(Circle().fill(.white.opacity(on ? 1 : 0.16)))
                .frame(width: 44, height: 44)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .accessibilityValue(on ? "On" : "Off")
    }
}
