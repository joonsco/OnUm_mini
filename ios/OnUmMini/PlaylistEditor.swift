import SwiftUI

struct PlaylistEditor: View {
    let playlist: MusicPlaylist?
    let tracks: [Track]
    let save: (String, [UUID]) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var name: String
    @State private var selection: [UUID]

    init(playlist: MusicPlaylist?, tracks: [Track], save: @escaping (String, [UUID]) -> Void) {
        self.playlist = playlist
        self.tracks = tracks
        self.save = save
        _name = State(initialValue: playlist?.name ?? "")
        _selection = State(initialValue: playlist?.tracks ?? [])
    }

    var body: some View {
        NavigationStack {
            Form {
                Section("Name") { TextField("Playlist name", text: $name) }
                Section("Songs") {
                    if tracks.isEmpty { Text("Import music to add songs.").foregroundStyle(.secondary) }
                    ForEach(tracks) { track in
                        Button {
                            // 선택 순서를 목록에 저장하여 재생할 때 그대로 사용한다.
                            if selection.contains(track.id) { selection.removeAll { $0 == track.id } }
                            else { selection.append(track.id) }
                        } label: {
                            HStack {
                                Text(track.title).foregroundStyle(.primary)
                                Spacer()
                                if selection.contains(track.id) { Image(systemName: "checkmark") }
                            }
                        }.accessibilityAddTraits(selection.contains(track.id) ? .isSelected : [])
                    }
                }
            }
            .navigationTitle(Text(playlist == nil ? LocalizedStringKey("New Playlist") : LocalizedStringKey("Edit Playlist")))
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) {
                    Button("Save") { save(name, selection); dismiss() }
                        .disabled(name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            }
        }
    }
}
