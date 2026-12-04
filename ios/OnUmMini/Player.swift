import AVFoundation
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
    var shuffle = false
    var repeatTrack = false
    var error: String?
    var importing = false

    @ObservationIgnored private let audio = AVPlayer()
    @ObservationIgnored private var completion: NSObjectProtocol?
    private let folder = URL.documentsDirectory.appending(path: "Music", directoryHint: .isDirectory)
    private var manifest: URL { folder.appending(path: "library.json") }
    var elapsed: Double { audio.currentTime().seconds.isFinite ? audio.currentTime().seconds : 0 }
    var playing: Bool { audio.rate != 0 }

    init() {
        do {
            try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            if FileManager.default.fileExists(atPath: manifest.path) {
                tracks = try JSONDecoder().decode([Track].self, from: Data(contentsOf: manifest))
            }
        } catch {
            self.error = error.localizedDescription
        }
    }

    // 외부 파일은 앱 보관함으로 복사하고, 재생 가능한 음원만 목록에 등록한다.
    func add(_ sources: [URL]) async {
        guard !importing else { return }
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
                    throw CocoaError(.fileReadCorruptFile)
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
        if !failures.isEmpty { error = "Could not import:\n" + failures.joined(separator: "\n") }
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
    func select(_ track: Track) {
        if let completion { NotificationCenter.default.removeObserver(completion) }
        let url = folder.appending(path: track.filename)
        let asset = AVURLAsset(url: url)
        let item = AVPlayerItem(asset: asset)
        audio.replaceCurrentItem(with: item)
        current = track
        duration = track.duration ?? 0
        artwork = nil
        waveform = []
        recent.removeAll { $0 == track.id }
        recent.insert(track.id, at: 0)
        completion = NotificationCenter.default.addObserver(
            forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main
        ) { [weak self] _ in
            Task { @MainActor in
                guard self?.current?.id == track.id else { return }
                guard let self else { return }
                if self.repeatTrack {
                    self.seek(0)
                    self.play()
                } else {
                    self.advance(1)
                }
            }
        }
        play()
        Task {
            let seconds = (try? await asset.load(.duration).seconds) ?? track.duration ?? 0
            let metadata = (try? await asset.load(.commonMetadata)) ?? []
            let image = try? await AVMetadataItem.metadataItems(from: metadata, filteredByIdentifier: .commonIdentifierArtwork).first?.load(.dataValue)
            guard audio.currentItem === item else { return }
            duration = seconds.isFinite ? max(0, seconds) : 0
            artwork = image.flatMap { UIImage(data: $0) }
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
        if playing {
            audio.pause()
        } else {
            if duration > 0 && elapsed >= duration - 0.1 { seek(0) }
            play()
        }
    }

    private func play() {
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playback)
            try session.setActive(true)
            audio.play()
        } catch {
            self.error = error.localizedDescription
        }
    }

    func canAdvance(_ offset: Int) -> Bool {
        guard let index = tracks.firstIndex(where: { $0.id == current?.id }) else { return false }
        if shuffle && offset > 0 { return tracks.count > 1 }
        return tracks.indices.contains(index + offset)
    }

    func advance(_ offset: Int) {
        guard canAdvance(offset), let index = tracks.firstIndex(where: { $0.id == current?.id }) else { return }
        if shuffle && offset > 0 {
            if let next = tracks.filter({ $0.id != current?.id }).randomElement() { select(next) }
            return
        }
        select(tracks[index + offset])
    }

    // 재생 위치를 음원의 시작과 끝 사이로 제한한다.
    func seek(_ seconds: Double) {
        guard duration > 0, seconds.isFinite else { return }
        audio.seek(to: CMTime(seconds: min(max(0, seconds), duration), preferredTimescale: 600))
    }
}
