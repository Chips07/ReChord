import ActivityKit
import ReChordKit
import UIKit

/// ReChord's lock screen card as a Live Activity. iOS lets an app start one only while it is in
/// front, so the card is kept through pauses. Main thread only.
final class PlayerCard: NSObject, IosPlayerCard {
    static let shared = PlayerCard()

    private var card: Activity<PlayerCardAttributes>?
    private var started = Date.distantPast
    /// What the card should show; kept while there is no card, to start one from.
    private var last: PlayerCardAttributes.ContentState?
    /// The newest state not sent yet. One task sends, so an old song never lands after a new one.
    private var pending: PlayerCardAttributes.ContentState?
    private var playing = false
    private var sending = false

    /// iOS ends a Live Activity after eight hours; one this old is replaced when the app is in front.
    private static let longestLife: TimeInterval = 7 * 3600

    private override init() {
        super.init()
        // Cards a killed ReChord left behind.
        for old in Activity<PlayerCardAttributes>.activities {
            Task { await old.end(nil, dismissalPolicy: .immediate) }
        }
        let center = NotificationCenter.default
        center.addObserver(self, selector: #selector(cameToFront), name: UIApplication.didBecomeActiveNotification, object: nil)
        center.addObserver(self, selector: #selector(willTerminate), name: UIApplication.willTerminateNotification, object: nil)
    }

    func show(state: IosPlayerCardState) {
        let next = PlayerCardAttributes.ContentState(
            songId: state.songId, title: state.title, artist: state.artist,
            shuffle: state.shuffle, liked: state.liked, canLike: state.canLike
        )
        playing = state.playing
        let changed = next != last
        last = next
        if card == nil {
            start()
        } else if changed {
            pending = next
            send()
        }
    }

    func end() {
        last = nil
        remove()
    }

    private func start() {
        guard let last, playing, ActivityAuthorizationInfo().areActivitiesEnabled, UIApplication.shared.applicationState == .active else { return }
        do {
            card = try Activity.request(attributes: PlayerCardAttributes(), content: ActivityContent(state: last, staleDate: nil))
            started = Date()
        } catch {
            NSLog("ReChord: the lock screen card could not start: \(error.localizedDescription)")
        }
    }

    private func send() {
        guard !sending else { return }
        sending = true
        Task { @MainActor in
            while let next = pending, let card {
                pending = nil
                await card.update(ActivityContent(state: next, staleDate: nil))
            }
            sending = false
        }
    }

    private func remove() {
        pending = nil
        guard let old = card else { return }
        card = nil
        Task { await old.end(nil, dismissalPolicy: .immediate) }
    }

    /// Back in front: a card swiped away, ended by iOS or near its eight hours is started afresh.
    @objc private func cameToFront() {
        if let card {
            if card.activityState == .active && Date().timeIntervalSince(started) < Self.longestLife { return }
            remove()
        }
        start()
    }

    /// The app is going away: its card goes with it, within the moment iOS leaves for this.
    @objc private func willTerminate() {
        guard let old = card else { return }
        let done = DispatchSemaphore(value: 0)
        Task.detached {
            await old.end(nil, dismissalPolicy: .immediate)
            done.signal()
        }
        _ = done.wait(timeout: .now() + 1)
    }
}
