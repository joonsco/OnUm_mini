import AVFoundation
import ImageIO
import MediaPlayer
import Observation
import UIKit

@MainActor @Observable
final class Player {
    private(set) var tracks: [Track] = []
    private(set) var recent: [UUID] = []
    private(set) var current: Track?
    private(set) var duration = 0.0
    private(set) var artwork: UIImage?
    private(set) var waveform: [Double] = []
    var shuffle = false { didSet { savePreferences(); updateNowPlaying() } }
    var repeatTrack = false { didSet { savePreferences() } }
    var error: String?
    var importing = false

    @ObservationIgnored private let audio = AVPlayer()
    @ObservationIgnored private var completion: NSObjectProtocol?
    @ObservationIgnored private var itemStatus: NSKeyValueObservation?
    @ObservationIgnored private var rateObserver: NSKeyValueObservation?
    @ObservationIgnored private var positionObserver: Any?
    @ObservationIgnored private var systemObservers: [NSObjectProtocol] = []
    @ObservationIgnored private var remoteCommands: [(MPRemoteCommand, Any)] = []
    @ObservationIgnored private let thumbnails = NSCache<NSUUID, UIImage>()
    @ObservationIgnored private var missingThumbnails: Set<UUID> = []
    private var playRequested = false
    private var activated = false
    private var libraryAvailable = false
    private var pendingSeek: Double?
    private var seekGeneration = 0
    private var queueIDs: [UUID]?
    private var playbackQueue: [Track] { queueIDs.map(tracks(withIDs:)) ?? tracks }
    private let saved = UserDefaults.standard
    private let folder = URL.documentsDirectory.appending(path: "Music", directoryHint: .isDirectory)
    private var manifest: URL { folder.appending(path: "library.json") }
    var elapsed: Double {
        let time = pendingSeek ?? audio.currentTime().seconds
        return time.isFinite ? time : 0
    }
    var playing: Bool { audio.rate != 0 }

    init() {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: manifest.path) {
                tracks = try JSONDecoder().decode([Track].self, from: Data(contentsOf: manifest))
            }
            libraryAvailable = true
        } catch {
            self.error = error.localizedDescription
        }
        recent = (saved.stringArray(forKey: "onum.recent") ?? [])
            .compactMap { UUID(uuidString: $0) }.filter { id in tracks.contains { $0.id == id } }
        shuffle = saved.bool(forKey: "onum.shuffle")
        repeatTrack = saved.bool(forKey: "onum.repeat")
    }

    func activate() {
        guard !activated else { return }
        activated = true
        configureSystemControls()
        if let id = saved.string(forKey: "onum.track"),
           let last = tracks.first(where: { $0.id.uuidString == id }) {
            let ids = saved.stringArray(forKey: "onum.queue")?.compactMap(UUID.init(uuidString:))
            let queue = ids.map(tracks(withIDs:))
            select(last, autoplay: false, startAt: saved.double(forKey: "onum.position"),
                   queue: queue?.contains(where: { $0.id == last.id }) == true ? queue : nil)
        }
    }

    // 최근 재생 타일에는 원본 대신 다운샘플링한 실제 앨범 커버를 캐시한다.
    func thumbnail(for track: Track) async -> UIImage? {
        let key = track.id as NSUUID
        if let image = thumbnails.object(forKey: key) { return image }
        if missingThumbnails.contains(track.id) { return nil }
        thumbnails.countLimit = 32
        let asset = AVURLAsset(url: folder.appending(path: track.filename))
        guard let metadata = try? await asset.load(.commonMetadata) else { return nil }
        guard let artwork = AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).first else {
            missingThumbnails.insert(track.id)
            return nil
        }
        guard let data = try? await artwork.load(.dataValue), !Task.isCancelled else { return nil }
        let thumbnail = await Task.detached(priority: .utility) {
            guard let source = CGImageSourceCreateWithData(data as CFData, nil) else { return nil as UIImage? }
            let options = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 420
            ] as CFDictionary
            return CGImageSourceCreateThumbnailAtIndex(source, 0, options).map { UIImage(cgImage: $0) }
        }.value
        if let thumbnail { thumbnails.setObject(thumbnail, forKey: key) }
        else { missingThumbnails.insert(track.id) }
        return thumbnail
    }

    // 외부 파일은 앱 보관함으로 복사하고, 재생 가능한 음원만 목록에 등록한다.
    func add(_ sources: [URL]) async {
        guard !importing else { return }
        guard libraryAvailable else {
            error = String(localized: "Could not open the music library. Existing files have been kept.")
            return
        }
        importing = true
        defer { importing = false }
        var failures: [String] = []
        for source in sources {
            let access = source.startAccessingSecurityScopedResource()
            defer { if access { source.stopAccessingSecurityScopedResource() } }
            let id = UUID()
            let filename = id.uuidString + "." + source.pathExtension
            let destination = folder.appending(path: filename)
            do {
                try await Task.detached(priority: .userInitiated) {
                    try Self.copyCoordinated(from: source, to: destination)
                }.value
                let asset = AVURLAsset(url: destination)
                guard try await asset.load(.isPlayable),
                      try await !asset.loadTracks(withMediaType: .audio).isEmpty else {
                    throw ImportError.unsupportedAudio
                }
                let metadata = (try? await asset.load(.commonMetadata)) ?? []
                let title = try? await AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierTitle).first?.load(.stringValue)
                let artist = try? await AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtist).first?.load(.stringValue)
                let album = try? await AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierAlbumName).first?.load(.stringValue)
                let seconds = (try? await asset.load(.duration).seconds) ?? 0
                let track = Track(id: id, filename: filename,
                                  title: title ?? source.deletingPathExtension().lastPathComponent,
                                  artist: artist ?? "", format: source.pathExtension.uppercased(),
                                  album: album, duration: seconds.isFinite && seconds > 0 ? seconds : nil)
                let updated = tracks + [track]
                try JSONEncoder().encode(updated).write(to: manifest, options: .atomic)
                tracks = updated
            } catch {
                try? FileManager.default.removeItem(at: destination)
                failures.append("\(source.lastPathComponent): \(error.localizedDescription)")
            }
        }
        if !failures.isEmpty { error = String(localized: "Could not import:\n\(failures.joined(separator: "\n"))") }
    }

    private enum ImportError: LocalizedError {
        case unsupportedAudio
        var errorDescription: String? { String(localized: "This file has no supported audio track or is damaged.") }
    }

    // 파일 제공자가 원격 파일을 내려받는 동안 읽기 접근을 조정한다.
    nonisolated private static func copyCoordinated(from source: URL, to destination: URL) throws {
        let coordinator = NSFileCoordinator()
        var coordinationError: NSError?
        var copyError: Error?
        coordinator.coordinate(readingItemAt: source, options: [], error: &coordinationError) { readableURL in
            do { try FileManager.default.copyItem(at: readableURL, to: destination) }
            catch { copyError = error }
        }
        if let coordinationError { throw coordinationError }
        if let copyError { throw copyError }
    }

    // 재생 항목을 바꾸고, 커버와 파형은 해당 곡이 계속 선택된 경우에만 반영한다.
    func tracks(withIDs ids: [UUID]) -> [Track] {
        let index = Dictionary(tracks.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return ids.compactMap { index[$0] }
    }

    func select(_ track: Track, autoplay: Bool = true, startAt: Double = 0, queue: [Track]? = nil) {
        let url = folder.appending(path: track.filename)
        guard FileManager.default.isReadableFile(atPath: url.path) else {
            error = String(localized: "Could not find \(track.title). Import it again from Files.")
            return
        }
        // 재생목록에서 선택한 곡은 목록 순서로, 보관함에서 선택한 곡은 기존 순서로 재생한다.
        queueIDs = queue?.map(\.id)
        saved.set(queueIDs?.map(\.uuidString), forKey: "onum.queue")
        if let completion { NotificationCenter.default.removeObserver(completion) }
        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)
        playRequested = false
        seekGeneration += 1
        pendingSeek = nil
        audio.replaceCurrentItem(with: item)
        current = track
        duration = track.duration ?? 0
        artwork = nil
        waveform = []
        recent.removeAll { $0 == track.id }
        recent.insert(track.id, at: 0)
        if recent.count > 30 { recent.removeLast(recent.count - 30) }
        let position = startAt.isFinite ? max(0, startAt) : 0
        saved.set(track.id.uuidString, forKey: "onum.track")
        saved.set(position, forKey: "onum.position")
        savePreferences()
        if position > 0 { requestSeek(position) }
        updateNowPlaying()
        itemStatus = item.observe(\.status, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in
                guard let self, self.audio.currentItem === item, item.status == .failed else { return }
                self.playRequested = false
                self.error = item.error?.localizedDescription ?? String(localized: "Could not play \(track.title).")
                self.updateNowPlaying()
            }
        }
        completion = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.audio.currentItem === item else { return }
                if self.repeatTrack {
                    self.seek(0)
                    self.play()
                } else {
                    if self.canAdvance(1) { self.advance(1) }
                    else {
                        self.playRequested = false
                        self.savePlaybackState()
                        self.updateNowPlaying()
                    }
                }
            }
        }
        if autoplay { play() }
        Task {
            let seconds = (try? await asset.load(.duration).seconds) ?? track.duration ?? 0
            let metadata = (try? await asset.load(.commonMetadata)) ?? []
            let image = try? await AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).first?.load(.dataValue)
            guard audio.currentItem === item else { return }
            duration = seconds.isFinite ? max(0, seconds) : 0
            artwork = image.flatMap { UIImage(data: $0) }
            updateNowPlaying()
            let peaks = await Task.detached(priority: .utility) { Self.audioPeaks(at: url) }.value
            guard audio.currentItem === item else { return }
            waveform = peaks
        }
    }

    // 곡 전체에 고르게 배치한 구간에서 음량 피크를 샘플링한다.
    nonisolated private static func audioPeaks(at url: URL) -> [Double] {
        guard let file = try? AVAudioFile(forReading: url), file.length > 0,
              let buffer = AVAudioPCMBuffer(pcmFormat: file.processingFormat, frameCapacity: 1024) else { return [] }
        let points = Int(min(48, file.length))
        var peaks: [Double] = []
        for index in 0..<points {
            file.framePosition = file.length / Int64(points) * Int64(index)
            let frames = AVAudioFrameCount(min(1024, file.length - file.framePosition))
            do { try file.read(into: buffer, frameCount: frames) }
            catch { return [] }
            guard let channels = buffer.floatChannelData else { return [] }
            var peak: Float = 0
            for channel in 0..<Int(buffer.format.channelCount) {
                for frame in 0..<Int(buffer.frameLength) {
                    peak = max(peak, abs(channels[channel][frame]))
                }
            }
            peaks.append(Double(peak))
        }
        let scale = max(0.001, peaks.max() ?? 1)
        return peaks.map { min(1, $0 / scale) }
    }

    func toggle() {
        guard current != nil else { return }
        if playRequested {
            pause()
        } else {
            if duration > 0 && elapsed >= duration - 0.1 { seek(0) }
            play()
        }
    }

    private func play() {
        guard current != nil else { return }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback)
            try session.setActive(true)
            playRequested = true
            audio.play()
            updateNowPlaying()
        } catch {
            self.error = error.localizedDescription
        }
    }

    private func pause() {
        playRequested = false
        audio.pause()
        savePlaybackState()
        updateNowPlaying()
    }

    // 앱이 종료되어도 마지막 곡과 위치, 최근 목록을 복구할 수 있도록 저장한다.
    private func savePreferences() {
        saved.set(recent.map(\.uuidString), forKey: "onum.recent")
        saved.set(shuffle, forKey: "onum.shuffle")
        saved.set(repeatTrack, forKey: "onum.repeat")
    }

    func savePlaybackState() {
        guard let current else { return }
        saved.set(current.id.uuidString, forKey: "onum.track")
        saved.set(pendingSeek ?? elapsed, forKey: "onum.position")
        savePreferences()
    }

    // 잠금 화면과 이어폰 명령을 앱의 동일한 재생 제어에 연결한다.
    private func configureSystemControls() {
        let commands = MPRemoteCommandCenter.shared()
        addCommand(commands.playCommand) { $0.play() }
        addCommand(commands.pauseCommand) { $0.pause() }
        addCommand(commands.togglePlayPauseCommand) { $0.toggle() }
        addCommand(commands.nextTrackCommand) { $0.advance(1) }
        addCommand(commands.previousTrackCommand) { $0.advance(-1) }
        let seek = commands.changePlaybackPositionCommand
        let seekTarget = seek.addTarget { [weak self] event in
            guard let position = (event as? MPChangePlaybackPositionCommandEvent)?.positionTime else { return .commandFailed }
            Task { @MainActor in self?.seek(position) }
            return .success
        }
        remoteCommands.append((seek, seekTarget))
        rateObserver = audio.observe(\.rate, options: [.new]) { [weak self] _, _ in
            Task { @MainActor in self?.updateNowPlaying() }
        }
        positionObserver = audio.addPeriodicTimeObserver(
            forInterval: CMTime(seconds: 5, preferredTimescale: 600), queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                self?.savePlaybackState()
                self?.updateNowPlaying()
            }
        }
        let notifications = NotificationCenter.default
        systemObservers.append(notifications.addObserver(
            forName: AVAudioSession.interruptionNotification, object: nil, queue: .main
        ) { [weak self] event in
            let type = event.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
            let options = event.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt
            Task { @MainActor in
                guard let self else { return }
                if type == AVAudioSession.InterruptionType.began.rawValue {
                    self.savePlaybackState()
                    self.updateNowPlaying()
                } else if type == AVAudioSession.InterruptionType.ended.rawValue {
                    if self.playRequested, AVAudioSession.InterruptionOptions(rawValue: options ?? 0).contains(.shouldResume) {
                        self.play()
                    } else {
                        self.pause()
                    }
                }
            }
        })
        systemObservers.append(notifications.addObserver(
            forName: AVAudioSession.routeChangeNotification, object: nil, queue: .main
        ) { [weak self] event in
            let reason = event.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt
            if reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue {
                Task { @MainActor in self?.pause() }
            }
        })
        updateNowPlaying()
    }

    private func addCommand(_ command: MPRemoteCommand, action: @escaping @MainActor (Player) -> Void) {
        let target = command.addTarget { [weak self] _ in
            guard let self else { return .commandFailed }
            Task { @MainActor in action(self) }
            return .success
        }
        remoteCommands.append((command, target))
    }

    private func updateNowPlaying() {
        let commands = MPRemoteCommandCenter.shared()
        commands.playCommand.isEnabled = current != nil
        commands.pauseCommand.isEnabled = current != nil
        commands.togglePlayPauseCommand.isEnabled = current != nil
        commands.nextTrackCommand.isEnabled = canAdvance(1)
        commands.previousTrackCommand.isEnabled = canAdvance(-1)
        commands.changePlaybackPositionCommand.isEnabled = duration > 0
        guard let track = current else { return }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: track.title,
            MPMediaItemPropertyArtist: track.artist,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: pendingSeek ?? elapsed,
            MPNowPlayingInfoPropertyPlaybackRate: audio.rate
        ]
        if duration > 0 { info[MPMediaItemPropertyPlaybackDuration] = duration }
        if let album = track.album { info[MPMediaItemPropertyAlbumTitle] = album }
        if let artwork {
            info[MPMediaItemPropertyArtwork] = MPMediaItemArtwork(boundsSize: artwork.size) { _ in artwork }
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }

    func canAdvance(_ offset: Int) -> Bool {
        let queue = playbackQueue
        guard let index = queue.firstIndex(where: { $0.id == current?.id }) else { return false }
        if shuffle && offset > 0 { return queue.count > 1 }
        return queue.indices.contains(index + offset)
    }

    func advance(_ offset: Int) {
        let queue = playbackQueue
        guard let index = queue.firstIndex(where: { $0.id == current?.id }) else { return }
        let playlistQueue = queueIDs == nil ? nil : queue
        if shuffle && offset > 0 {
            if let next = queue.filter({ $0.id != current?.id }).randomElement() { select(next, queue: playlistQueue) }
        } else if queue.indices.contains(index + offset) {
            select(queue[index + offset], queue: playlistQueue)
        }
    }

    // 재생 위치를 음원의 시작과 끝 사이로 제한한다.
    func seek(_ seconds: Double) {
        guard duration > 0, seconds.isFinite else { return }
        requestSeek(min(max(0, seconds), duration))
    }

    private func requestSeek(_ position: Double) {
        seekGeneration += 1
        let generation = seekGeneration
        pendingSeek = position
        audio.seek(to: CMTime(seconds: position, preferredTimescale: 600)) { [weak self] _ in
            Task { @MainActor in
                guard let self, self.seekGeneration == generation else { return }
                self.pendingSeek = nil
                self.savePlaybackState()
                self.updateNowPlaying()
            }
        }
    }
}
