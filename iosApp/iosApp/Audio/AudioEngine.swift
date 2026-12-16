import AVFoundation
import MediaPlayer
import UIKit
import ReChordKit

/// ReChord's iOS output: one AVAudioPlayerNode into the main mixer, then an AVAudioUnitEQ, then the
/// speaker. Kotlin (IosAudioEngine) decodes and mixes on its own audio thread and writes stereo
/// float here, about 0.4 s ahead; this queues it and says how much has been heard.
///
/// The node plays at the rate it was last configured for (the track's own); iOS's mixer converts
/// to the hardware rate when the two differ.
final class AudioOutput: NSObject, IosPcmSink {
    static let shared = AudioOutput()

    // Made afresh when iOS resets its media services (every AVAudio object is dead after that):
    // replaced only under both [graph] and [lock]; a reader without [graph] takes them under [lock].
    private var engine = AVAudioEngine()
    private var node = AVAudioPlayerNode()
    private var eq = AVAudioUnitEQ(numberOfBands: 15)
    /// The last equaliser settings, applied again to a rebuilt EQ.
    private var equalizer: (() -> Void)?
    private var format = AVAudioFormat(standardFormatWithSampleRate: 44_100, channels: 2)!

    /// Serialises changes to the engine and node (main thread and the audio thread both make them).
    private let graph = NSLock()
    /// Guards the counters below. Completions take only this one, so stopping the node under
    /// [graph] cannot wait on a completion that waits on a lock held by the stop.
    private let lock = NSLock()
    /// Bumped by every flush, so completions of buffers it dropped are not counted (Kotlin's epoch()).
    private var flushEpoch: Int64 = 0
    private var written: Int64 = 0
    private var completed: Int64 = 0
    /// The node's sample time when the oldest unfinished buffer began, or nil while nothing plays.
    private var anchor: AVAudioFramePosition?
    /// Frames of each queued buffer, oldest first.
    private var pending: [Int64] = []
    /// The node's last sample time, for while it reports none (paused).
    private var lastSample: AVAudioFramePosition = 0
    /// Play was asked for and not taken back: a reconfigure starts the node again.
    private var wantsPlay = false

    private var artworkUrl: String?
    private var artwork: MPMediaItemArtwork?

    private override init() {
        super.init()
        buildGraph()
        let center = NotificationCenter.default
        let session = AVAudioSession.sharedInstance()
        center.addObserver(self, selector: #selector(interrupted(_:)), name: AVAudioSession.interruptionNotification, object: session)
        center.addObserver(self, selector: #selector(routeChanged(_:)), name: AVAudioSession.routeChangeNotification, object: session)
        center.addObserver(self, selector: #selector(mediaServicesReset(_:)), name: AVAudioSession.mediaServicesWereResetNotification, object: session)
        remoteCommands()
    }

    /// The node into the main mixer, the mixer through the EQ to the speaker, and the session's
    /// category: at launch, and again after iOS reset its media services.
    private func buildGraph() {
        engine.attach(node)
        engine.attach(eq)
        eq.bypass = true
        engine.disconnectNodeOutput(engine.mainMixerNode)
        engine.connect(engine.mainMixerNode, to: eq, format: nil)
        engine.connect(eq, to: engine.outputNode, format: nil)
        engine.connect(node, to: engine.mainMixerNode, format: format)
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .default)
        NotificationCenter.default.addObserver(self, selector: #selector(configurationChanged(_:)), name: .AVAudioEngineConfigurationChange, object: engine)
        equalizer?()
    }

    // MARK: IosPcmSink

    func configure(sampleRate: Int32) {
        let rate = Double(sampleRate)
        guard rate > 0, let f = AVAudioFormat(standardFormatWithSampleRate: rate, channels: 2) else { return }
        graph.lock(); defer { graph.unlock() }
        // A rate change on a running engine drops what is scheduled: rewire it stopped.
        engine.stop()
        reset()
        format = f
        engine.disconnectNodeOutput(node)
        engine.connect(node, to: engine.mainMixerNode, format: f)
        // iOS may or may not grant it: USB DACs usually follow, the speaker stays at 48 kHz.
        try? AVAudioSession.sharedInstance().setPreferredSampleRate(rate)
        if wanted { _ = startGraph() }
    }

    /// [samples] is Kotlin's pinned FloatArray (exported as a raw pointer).
    func write(samples: UnsafeMutableRawPointer, frames: Int32) {
        graph.lock(); defer { graph.unlock() }
        let count = AVAudioFrameCount(frames)
        guard count > 0, let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: count),
              let channels = buffer.floatChannelData else { return }
        buffer.frameLength = count
        let samples = samples.assumingMemoryBound(to: Float.self)
        let left = channels[0], right = channels[1]
        for i in 0..<Int(count) {
            left[i] = samples[2 * i]
            right[i] = samples[2 * i + 1]
        }
        lock.lock()
        let e = flushEpoch
        if pending.isEmpty { anchor = nil } // starts when it actually plays, not before
        pending.append(Int64(count))
        written += Int64(count)
        lock.unlock()
        node.scheduleBuffer(buffer, at: nil, options: [], completionCallbackType: .dataPlayedBack) { [weak self] _ in
            self?.finished(epoch: e)
        }
    }

    /// Only counts: the node is not asked anything from its own completion.
    private func finished(epoch e: Int64) {
        lock.lock(); defer { lock.unlock() }
        guard e == flushEpoch, !pending.isEmpty else { return }
        completed += pending.removeFirst()
        anchor = nil // the next buffer's start, taken at the next reading
    }

    func queuedFrames() -> Int64 {
        lock.lock(); defer { lock.unlock() }
        return written - completed
    }

    func playedFrames() -> Int64 {
        // The node is read before the lock: its own calls may wait on a stop holding [graph]. The
        // objects themselves are taken under [lock], so a rebuild cannot swap them mid-read.
        lock.lock()
        let (engine, node) = (self.engine, self.node)
        lock.unlock()
        let sample = nodeSampleTime(node)
        let running = engine.isRunning && node.isPlaying
        lock.lock(); defer { lock.unlock() }
        if let sample { lastSample = sample }
        guard let oldest = pending.first else { return completed }
        if anchor == nil, running { anchor = lastSample } // a buffer started since the last reading
        guard let a = anchor else { return completed }
        return completed + min(max(0, Int64(lastSample - a)), oldest)
    }

    func epoch() -> Int64 {
        lock.lock(); defer { lock.unlock() }
        return flushEpoch
    }

    func start() -> Bool {
        graph.lock(); defer { graph.unlock() }
        setWanted(true)
        // A start iOS refused is not wanted: a reset or flush must not start the node into silence.
        if !startGraph() { setWanted(false); return false }
        return true
    }

    func pause() {
        graph.lock(); defer { graph.unlock() }
        setWanted(false)
        let sample = nodeSampleTime(node)
        lock.lock()
        if let sample { lastSample = sample }
        lock.unlock()
        node.pause()
    }

    func flush() {
        graph.lock(); defer { graph.unlock() }
        reset()
        if wanted, engine.isRunning { node.play() }
    }

    /// The queue ended: the engine stops and other apps may play again.
    func endSession() {
        graph.lock()
        setWanted(false)
        engine.stop()
        reset()
        graph.unlock()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    func setEqualizer(enabled: Bool, kinds: [KotlinInt], frequenciesHz: [KotlinFloat], gainsDb: [KotlinFloat], qs: [KotlinFloat], preampDb: Float) {
        equalizer = { [weak self] in
            self?.applyEqualizer(enabled: enabled, kinds: kinds, frequenciesHz: frequenciesHz, gainsDb: gainsDb, qs: qs, preampDb: preampDb)
        }
        equalizer?()
    }

    private func applyEqualizer(enabled: Bool, kinds: [KotlinInt], frequenciesHz: [KotlinFloat], gainsDb: [KotlinFloat], qs: [KotlinFloat], preampDb: Float) {
        for (i, band) in eq.bands.enumerated() {
            guard i < kinds.count, i < frequenciesHz.count, i < gainsDb.count, i < qs.count else { band.bypass = true; continue }
            switch kinds[i].intValue {
            case 1: band.filterType = .lowShelf
            case 2: band.filterType = .highShelf
            default: band.filterType = .parametric
            }
            band.frequency = frequenciesHz[i].floatValue
            band.gain = gainsDb[i].floatValue
            band.bandwidth = Self.octaves(q: qs[i].floatValue)
            band.bypass = false
        }
        eq.globalGain = preampDb
        eq.bypass = !enabled
    }

    /// AVAudioUnitEQ takes a bell's width in octaves; the shared curve speaks Q.
    private static func octaves(q: Float) -> Float {
        let q = max(q, 0.05)
        return Float(2 / log(2.0) * asinh(1 / (2 * Double(q))))
    }

    func route() -> IosOutputRoute {
        let session = AVAudioSession.sharedInstance()
        let port = session.currentRoute.outputs.first
        let wireless: Set<AVAudioSession.Port> = [.bluetoothA2DP, .bluetoothLE, .bluetoothHFP, .airPlay]
        let builtIn: Set<AVAudioSession.Port> = [.builtInSpeaker, .builtInReceiver]
        return IosOutputRoute(
            portName: port?.portName ?? "",
            wireless: port.map { wireless.contains($0.portType) } ?? false,
            builtIn: port.map { builtIn.contains($0.portType) } ?? false,
            spatial: port?.isSpatialAudioEnabled ?? false,
            sourceBits: 0,
            outputRateHz: Int32(session.sampleRate.rounded()),
            outputChannels: Int32(session.outputNumberOfChannels),
            sourceCodec: "",
            sourceRateHz: 0,
            sourceChannels: 0,
            ioBufferMs: session.ioBufferDuration * 1000,
            fading: false
        )
    }

    /// `playing`: sound is coming. iOS shows the lock screen's glyph and runs its clock from the
    /// rate (playbackState below only matters on macOS).
    func nowPlaying(title: String, artist: String, artworkUrl: String?, durationSeconds: Double, elapsedSeconds: Double, playing: Bool) {
        guard !title.isEmpty else {
            MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPMediaItemPropertyArtist: artist,
            MPMediaItemPropertyPlaybackDuration: durationSeconds,
            MPNowPlayingInfoPropertyPlaybackRate: playing ? 1.0 : 0.0,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: elapsedSeconds,
        ]
        if artworkUrl != self.artworkUrl {
            self.artworkUrl = artworkUrl
            artwork = nil
            loadArtwork(artworkUrl)
        }
        if let art = artwork { info[MPMediaItemPropertyArtwork] = art }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
        MPNowPlayingInfoCenter.default().playbackState = playing ? .playing : .paused
    }

    // MARK: Internals

    private var wanted: Bool {
        lock.lock(); defer { lock.unlock() }
        return wantsPlay
    }

    private func setWanted(_ value: Bool) {
        lock.lock(); wantsPlay = value; lock.unlock()
    }

    /// The node's player time, or nil while it reports none (paused, stopped). [lock] not held.
    private func nodeSampleTime(_ node: AVAudioPlayerNode) -> AVAudioFramePosition? {
        guard let t = node.lastRenderTime, let p = node.playerTime(forNodeTime: t) else { return nil }
        return p.sampleTime
    }

    /// [graph] held.
    private func startGraph() -> Bool {
        try? AVAudioSession.sharedInstance().setActive(true)
        if !engine.isRunning {
            do { try engine.start() } catch {
                NSLog("ReChord: engine did not start: \(error)")
                return false
            }
        }
        node.play()
        return true
    }

    /// Drops the schedule; the counters start again (a stopped node's time restarts at 0).
    /// [graph] held, [lock] not: the stop may call completions, which take [lock].
    private func reset() {
        lock.lock()
        flushEpoch += 1
        written = 0
        completed = 0
        pending.removeAll()
        anchor = nil
        lastSample = 0
        lock.unlock()
        node.stop()
    }

    private func loadArtwork(_ url: String?) {
        guard let s = url, let u = URL(string: s) else { return }
        URLSession.shared.dataTask(with: u) { [weak self] data, _, _ in
            guard let data, let image = UIImage(data: data) else { return }
            DispatchQueue.main.async {
                guard let self, self.artworkUrl == s else { return }
                self.artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
                if var info = MPNowPlayingInfoCenter.default().nowPlayingInfo {
                    info[MPMediaItemPropertyArtwork] = self.artwork
                    MPNowPlayingInfoCenter.default().nowPlayingInfo = info
                }
            }
        }.resume()
    }

    private func remoteCommands() {
        let c = MPRemoteCommandCenter.shared()
        c.playCommand.addTarget { _ in IosPlayback.shared.resume() ? .success : .noActionableNowPlayingItem }
        c.pauseCommand.addTarget { _ in IosPlayback.shared.pause(); return .success }
        c.togglePlayPauseCommand.addTarget { _ in IosPlayback.shared.toggle(); return .success }
        c.nextTrackCommand.addTarget { _ in IosPlayback.shared.next(mix: true) ? .success : .noActionableNowPlayingItem }
        c.previousTrackCommand.addTarget { _ in IosPlayback.shared.previous(); return .success }
        c.changePlaybackPositionCommand.addTarget { event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            IosPlayback.shared.seekTo(ms: Int64(e.positionTime * 1000))
            return .success
        }
        // Said outright rather than left to their defaults: these are the lock screen's buttons.
        // Next and Previous then follow the queue (transport).
        for command in [c.playCommand, c.pauseCommand, c.togglePlayPauseCommand, c.nextTrackCommand,
                        c.previousTrackCommand, c.changePlaybackPositionCommand] {
            command.isEnabled = true
        }
    }

    func transport(hasNext: Bool, hasPrevious: Bool) {
        let c = MPRemoteCommandCenter.shared()
        c.nextTrackCommand.isEnabled = hasNext
        c.previousTrackCommand.isEnabled = hasPrevious
    }

    // MARK: Session events

    /// iOS stopped the engine and its schedule: Kotlin writes again from what was heard.
    private func dropAndReport() {
        // Read and reset under [graph], so no flush of Kotlin's falls between the two; Kotlin
        // ignores the report if it has started another stream (epoch) since.
        graph.lock()
        let played = playedFrames()
        let stream = epoch()
        reset()
        graph.unlock()
        IosAudioEngine.shared.outputReset(played: played, epoch: stream)
    }

    /// [graph] held. Starts the graph again if play was wanted; a start iOS refuses takes the wish
    /// back (as start() does). True when it was wanted and would not start.
    private func restartIfWanted() -> Bool {
        guard wanted else { return false }
        if startGraph() { return false }
        setWanted(false)
        return true
    }

    @objc private func interrupted(_ note: Notification) {
        guard let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        DispatchQueue.main.async {
            switch type {
            case .began:
                // Kotlin keeps whether sound comes back: the listener's wish, not the engine's state.
                self.dropAndReport()
                IosPlayback.shared.interruptionBegan()
            case .ended:
                let opts = (note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt).map(AVAudioSession.InterruptionOptions.init) ?? []
                IosPlayback.shared.interruptionEnded(shouldResume: opts.contains(.shouldResume))
            @unknown default: break
            }
        }
    }

    @objc private func routeChanged(_ note: Notification) {
        guard let raw = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
              AVAudioSession.RouteChangeReason(rawValue: raw) == .oldDeviceUnavailable else { return }
        // A Bluetooth headset's call link (HFP) closing at the end of a call, with the headset still
        // there for music: not headphones out, and the resume after the call must stand.
        // The same headset, by name: its call link and its music link have different port ids. A
        // different Bluetooth device (headset off, car still on) is headphones out: pause.
        let previous = note.userInfo?[AVAudioSessionRouteChangePreviousRouteKey] as? AVAudioSessionRouteDescription
        let callLinks = Set(previous?.outputs.filter { $0.portType == .bluetoothHFP }.map(\.portName) ?? [])
        let bluetooth: Set<AVAudioSession.Port> = [.bluetoothA2DP, .bluetoothLE, .bluetoothHFP]
        let sameHeadset = AVAudioSession.sharedInstance().currentRoute.outputs.contains {
            bluetooth.contains($0.portType) && callLinks.contains($0.portName)
        }
        if sameHeadset { return }
        // Headphones out: pause, as every iOS player does.
        DispatchQueue.main.async { IosPlayback.shared.pause() }
    }

    /// iOS reset its media services (rare: the media server crashed or restarted): every AVAudio
    /// object is gone. The graph is built anew, as at launch, and Kotlin writes again from what
    /// was heard.
    @objc private func mediaServicesReset(_ note: Notification) {
        DispatchQueue.main.async {
            // One section under [graph]: the graph is rebuilt before anything is reported, so no
            // write of Kotlin's lands on the dead node between the report and the rebuild.
            self.graph.lock()
            NotificationCenter.default.removeObserver(self, name: .AVAudioEngineConfigurationChange, object: self.engine)
            // What was heard, from the counters (the dead node's clock is not asked).
            self.lock.lock()
            let played = self.completed
            let stream = self.flushEpoch
            self.engine = AVAudioEngine()
            self.node = AVAudioPlayerNode()
            self.eq = AVAudioUnitEQ(numberOfBands: 15)
            self.lock.unlock()
            self.buildGraph()
            self.reset()
            let failed = self.restartIfWanted()
            self.graph.unlock()
            // Whatever call was on is over for this audio: a reset ends it without an .ended.
            IosPlayback.shared.interruptionEnded(shouldResume: false)
            if failed { IosPlayback.shared.outputCouldNotRestart() }
            IosAudioEngine.shared.outputReset(played: played, epoch: stream)
        }
    }

    /// The engine stopped itself (rate or route change) and dropped what was scheduled.
    @objc private func configurationChanged(_ note: Notification) {
        DispatchQueue.main.async {
            self.dropAndReport()
            self.graph.lock()
            self.engine.disconnectNodeOutput(self.node)
            self.engine.connect(self.node, to: self.engine.mainMixerNode, format: self.format)
            let failed = self.restartIfWanted()
            self.graph.unlock()
            if failed { IosPlayback.shared.outputCouldNotRestart() }
        }
    }
}
