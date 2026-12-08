import Foundation
import Observation

struct MusicPlaylist: Codable, Identifiable {
    let id: UUID
    var name: String
    var tracks: [UUID]
}

@MainActor @Observable
final class MusicCollections {
    private struct Contents: Codable {
        var favorites: [UUID] = []
        var playlists: [MusicPlaylist] = []
    }

    private var contents = Contents()
    private let defaults: UserDefaults
    private let key = "onum.collections.v1"
    private var readable = true
    var error: String?
    var favorites: [UUID] { contents.favorites }
    var playlists: [MusicPlaylist] { contents.playlists }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        if let data = defaults.data(forKey: key) {
            do { contents = try JSONDecoder().decode(Contents.self, from: data) }
            catch { readable = false; self.error = String(localized: "Saved playlists could not be read. Existing data has been kept.") }
        }
    }

    func isFavorite(_ id: UUID) -> Bool { favorites.contains(id) }

    func toggleFavorite(_ id: UUID) {
        update {
            if $0.favorites.contains(id) { $0.favorites.removeAll { $0 == id } }
            else { $0.favorites.insert(id, at: 0) }
        }
    }

    func savePlaylist(id: UUID?, name: String, tracks: [UUID]) {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        update {
            if let id {
                guard let index = $0.playlists.firstIndex(where: { $0.id == id }) else { return }
                $0.playlists[index] = MusicPlaylist(id: id, name: trimmed, tracks: tracks)
            } else {
                $0.playlists.append(MusicPlaylist(id: UUID(), name: trimmed, tracks: tracks))
            }
        }
    }

    func deletePlaylist(_ id: UUID) { update { $0.playlists.removeAll { $0.id == id } } }

    // 저장이 끝난 뒤 화면 상태를 바꾸고, 읽지 못한 기존 데이터는 보존한다.
    private func update(_ change: (inout Contents) -> Void) {
        guard readable else {
            error = String(localized: "Saved playlists could not be read. Existing data has been kept.")
            return
        }
        var next = contents
        change(&next)
        do {
            defaults.set(try JSONEncoder().encode(next), forKey: key)
            contents = next
        } catch {
            self.error = error.localizedDescription
        }
    }
}
