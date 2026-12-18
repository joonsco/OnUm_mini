import SwiftUI

private let accent = Color(red: 1, green: 0.56, blue: 0.22)
private let appBackground = Color(red: 0.105, green: 0.109, blue: 0.119)
private let surface = Color(red: 0.155, green: 0.159, blue: 0.175)
private let dockColor = Color(red: 0.184, green: 0.184, blue: 0.2)

@main struct OnUmMiniApp: App {
    var body: some Scene {
        WindowGroup { LibraryView().preferredColorScheme(.dark).tint(accent) }
    }
}

private enum MusicTab: String, CaseIterable {
    case home = "Home", library = "Library", lists = "Lists", eq = "EQ"

    // 화면 제목만 번역하고 탐색 상태는 열거형 값으로 유지한다.
    var title: LocalizedStringKey { LocalizedStringKey(rawValue) }

    var icon: String {
        switch self {
        case .home: "house"
        case .library: "books.vertical"
        case .lists: "music.note.list"
        case .eq: "slider.horizontal.3"
        }
    }
}

private enum LibrarySection: String, CaseIterable {
    case songs = "Songs", albums = "Albums", artists = "Artists", playlists = "Playlists"

    // 화면 제목만 번역하고 탐색 상태는 열거형 값으로 유지한다.
    var title: LocalizedStringKey { LocalizedStringKey(rawValue) }

    var icon: String {
        switch self {
        case .songs: "music.note"
        case .albums: "opticaldisc"
        case .artists: "person.2"
        case .playlists: "music.note.list"
        }
    }
}

private enum CoverGrid: Int, CaseIterable {
    case two = 2, three = 3, four = 4

    var title: String { "\(rawValue) × \(rawValue)" }
    var capacity: Int { rawValue * rawValue }
    var columns: [GridItem] {
        Array(repeating: GridItem(.flexible(minimum: 0), spacing: 8), count: rawValue)
    }
}

private struct LibraryView: View {
    @Environment(\.scenePhase) private var scenePhase
    @AppStorage("onum.coverGrid") private var coverGrid: CoverGrid = .three
    @State private var player = Player()
    @State private var collections = MusicCollections()
    @State private var query = ""
    @State private var importing = false
    @State private var showingPlayer = false
    @State private var tab: MusicTab = .home
    @State private var section: LibrarySection = .songs

    @State private var editor: PlaylistSheet?
    @State private var pendingDeletion: MusicPlaylist?

    private struct PlaylistSheet: Identifiable {
        var playlist: MusicPlaylist?
        var id: String { playlist?.id.uuidString ?? "new" }
    }

    private var searchActive: Bool {
        !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 15) {
                header
                if tab == .home || tab == .library { searchField }
                if searchActive && (tab == .home || tab == .library) {
                    trackRows(player.tracks.filter { $0.matches(query) })
                } else {
                    switch tab {
                    case .home: homeContents
                    case .library: libraryContents
                    case .lists: playlistsContents
                    case .eq:
                        ContentUnavailableView("Equalizer", systemImage: "slider.horizontal.3",
                                               description: Text("Audio equalization is not available in this build."))
                    }
                }
            }.padding(.horizontal, 14).padding(.bottom, 14)
        }
        .scrollDismissesKeyboard(.interactively)
        .background(appBackground.ignoresSafeArea())
        .safeAreaInset(edge: .bottom, spacing: 0) { bottomDock }
        .overlay(alignment: .top) {
            if player.importing { ProgressView("Importing audio…").padding().background(.regularMaterial, in: Capsule()) }
        }
        .sheet(isPresented: $importing) {
            AudioFilePicker { urls in
                importing = false
                if !urls.isEmpty { Task { await player.add(urls) } }
            }.ignoresSafeArea()
        }
        .sheet(item: $editor) { request in
            PlaylistEditor(playlist: request.playlist, tracks: player.tracks) { name, tracks in
                collections.savePlaylist(id: request.playlist?.id, name: name, tracks: tracks)
            }
        }
        .fullScreenCover(isPresented: $showingPlayer) {
            NowPlayingView(player: player, collections: collections)
        }
        .confirmationDialog("Delete this playlist?", isPresented: Binding(
            get: { pendingDeletion != nil }, set: { if !$0 { pendingDeletion = nil } }
        ), titleVisibility: .visible, presenting: pendingDeletion) { list in
            Button("Delete Playlist", role: .destructive) { collections.deletePlaylist(list.id) }
        } message: { _ in
            Text("Songs stay in your library.")
        }
        .task { player.activate() }
        .onChange(of: scenePhase) { _, phase in
            if phase != .active { player.savePlaybackState() }
        }
        .alert("OnUm mini", isPresented: Binding(get: { player.error != nil || collections.error != nil }, set: { if !$0 { player.error = nil; collections.error = nil } })) {
            Button("OK") { player.error = nil; collections.error = nil }
        } message: {
            Text(player.error ?? collections.error ?? "")
        }
    }

    private var header: some View {
        HStack(alignment: .center) {
            if tab == .home {
                HStack(alignment: .firstTextBaseline, spacing: 5) {
                    Text("OnUm").font(.system(size: 32, weight: .semibold)).foregroundStyle(accent)
                    Text("mini").font(.subheadline.weight(.semibold)).foregroundStyle(.secondary)
                }.accessibilityElement(children: .combine)
            } else {
                Text(tab.title).font(.title.bold())
            }
            Spacer()
            Menu {
                Button("Add music from Files or Cloud", systemImage: "folder") { importing = true }
                #if targetEnvironment(simulator)
                if let sample = Bundle.main.url(forResource: "OnUm-Test-Tone", withExtension: "wav") {
                    Button("Add test audio", systemImage: "waveform") { Task { await player.add([sample]) } }
                }
                #endif
            } label: {
                Image(systemName: "gearshape").font(.system(size: 19, weight: .medium))
                    .foregroundStyle(.white).frame(width: 44, height: 44)
            }.accessibilityLabel("Music options").disabled(player.importing)
        }
    }

    private var searchField: some View {
        HStack(spacing: 10) {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary).accessibilityHidden(true)
            TextField("Search music", text: $query).submitLabel(.search)
            if !query.isEmpty {
                Button("Clear search", systemImage: "xmark.circle.fill") { query = "" }
                    .labelStyle(.iconOnly).foregroundStyle(.secondary)
            }
        }.padding(.horizontal, 12).frame(minHeight: 46)
            .background(surface, in: RoundedRectangle(cornerRadius: 10))
    }

    // 선택한 열 수를 저장하고 최근 재생을 같은 수의 행까지 보여준다.
    private var homeContents: some View {
        let recent = player.recent.prefix(coverGrid.capacity).compactMap { id in player.tracks.first { $0.id == id } }
        return VStack(alignment: .leading, spacing: 13) {
            HStack {
                Text("Recently Played").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 8)
                Menu {
                    Picker("Cover grid", selection: $coverGrid) {
                        ForEach(CoverGrid.allCases, id: \.self) { grid in
                            Text(grid.title).tag(grid)
                        }
                    }
                } label: {
                    Label(coverGrid.title, systemImage: "square.grid.2x2")
                        .font(.subheadline.monospacedDigit()).lineLimit(1)
                        .padding(.horizontal, 9).frame(minHeight: 44)
                }.accessibilityLabel("Cover grid").accessibilityValue(coverGrid.title)
            }
            if !recent.isEmpty { homeGrid(recent) }
            Text("Favorites").font(.title2.bold()).accessibilityAddTraits(.isHeader)
            let favorites = player.tracks(withIDs: collections.favorites)
            if favorites.isEmpty {
                Text("Use the heart in Now Playing to save a favorite.").font(.subheadline).foregroundStyle(.secondary)
            } else {
                homeGrid(favorites)
            }
            Text("Library").font(.title2.bold()).accessibilityAddTraits(.isHeader)
            VStack(spacing: 0) {
                ForEach(LibrarySection.allCases, id: \.self) { item in
                    Button {
                        section = item
                        tab = item == .playlists ? .lists : .library
                    } label: {
                        HStack(spacing: 12) {
                            Image(systemName: item.icon).foregroundStyle(accent).frame(width: 20)
                            Text(item.title)
                            Spacer()
                            Image(systemName: "chevron.right").font(.caption).foregroundStyle(.secondary)
                        }.frame(minHeight: 40).contentShape(Rectangle())
                    }.buttonStyle(.plain)
                }
            }
            if player.tracks.isEmpty || recent.isEmpty {
                Button("Add music", systemImage: "plus.circle") { importing = true }
                    .buttonStyle(.bordered).disabled(player.importing)
            }
        }
    }

    // 최근 곡과 즐겨찾기에 동일한 커버 스타일과 즐겨찾기 동작을 제공한다.
    private func homeGrid(_ tracks: [Track]) -> some View {
        LazyVGrid(columns: coverGrid.columns, alignment: .leading, spacing: 10) {
            ForEach(tracks) { track in
                Button { player.select(track) } label: {
                    RecentCover(track: track, player: player)
                }.buttonStyle(.plain)
                    .contextMenu {
                        Button(collections.isFavorite(track.id) ? LocalizedStringKey("Remove from Favorites") : LocalizedStringKey("Add to Favorites"),
                               systemImage: collections.isFavorite(track.id) ? "heart.slash" : "heart") {
                            collections.toggleFavorite(track.id)
                        }
                    }
            }
        }
    }

    private var playlistsContents: some View {
        VStack(alignment: .leading, spacing: 12) {
            Button("New Playlist", systemImage: "plus") { editor = PlaylistSheet() }.buttonStyle(.bordered)
            ForEach(collections.playlists) { playlist in
                let songs = player.tracks(withIDs: playlist.tracks)
                HStack(alignment: .top) {
                    // 제목은 수록곡을 펼치고, 곡을 선택하면 해당 목록 순서로 재생한다.
                    DisclosureGroup {
                        if songs.isEmpty {
                            Text("This playlist is empty.").font(.subheadline).foregroundStyle(.secondary)
                        }
                        ForEach(songs) { track in
                            Button {
                                player.select(track, queue: songs)
                            } label: {
                                Label(track.title, systemImage: "music.note")
                                    .lineLimit(1).frame(maxWidth: .infinity, alignment: .leading)
                                    .frame(minHeight: 44).contentShape(Rectangle())
                            }.buttonStyle(.plain)
                        }
                    } label: {
                        VStack(alignment: .leading) {
                            Text(playlist.name).font(.headline)
                            Text("Songs: \(songs.count)").font(.caption).foregroundStyle(.secondary)
                        }.frame(minHeight: 44, alignment: .leading)
                    }
                    Menu {
                        Button("Edit Playlist", systemImage: "pencil") { editor = PlaylistSheet(playlist: playlist) }
                        Button("Delete Playlist", systemImage: "trash", role: .destructive) { pendingDeletion = playlist }
                    } label: {
                        Image(systemName: "ellipsis").frame(width: 44, height: 44)
                    }.accessibilityLabel("Options for \(playlist.name)")
                }
                Divider()
            }
        }
    }

    private var libraryContents: some View {
        VStack(alignment: .leading, spacing: 12) {
            Picker("Library", selection: $section) {
                ForEach([LibrarySection.songs, .albums, .artists], id: \.self) { item in
                    Text(item.title).tag(item)
                }
            }.pickerStyle(.segmented)
            if section == .songs {
                trackRows(player.tracks)
            } else {
                let groups = Dictionary(grouping: player.tracks) { track in
                    let name = section == .albums ? (track.album ?? "") : track.artist
                    if !name.isEmpty { return name }
                    return section == .albums ? String(localized: "Unknown album") : String(localized: "Unknown artist")
                }
                ForEach(groups.keys.sorted(), id: \.self) { title in
                    DisclosureGroup(title) { trackRows(groups[title] ?? []) }.tint(accent)
                }
            }
            if player.tracks.isEmpty {
                Button("Add music from Files", systemImage: "folder") { importing = true }
                    .buttonStyle(.bordered)
            }
        }
    }

    private func trackRows(_ tracks: [Track]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            if tracks.isEmpty && searchActive { ContentUnavailableView.search(text: query) }
            ForEach(tracks) { track in
                Button { player.select(track) } label: {
                    HStack(spacing: 10) {
                        Image(systemName: track.id == player.current?.id ? "speaker.wave.2.fill" : "music.note")
                            .foregroundStyle(accent).frame(width: 23)
                        VStack(alignment: .leading, spacing: 3) {
                            Text(track.title).lineLimit(1)
                            Text(track.artist.isEmpty ? track.format : track.artist).font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                    }.frame(minHeight: 46).contentShape(Rectangle())
                }.buttonStyle(.plain)
                Divider()
            }
        }
    }

    // 미니 플레이어는 하단 탭 위에 고정하고 전체 재생 화면으로 연결한다.
    private var bottomDock: some View {
        VStack(spacing: 5) {
            if let track = player.current {
                TimelineView(.periodic(from: .now, by: 0.3)) { _ in
                    HStack(spacing: 2) {
                        Button { showingPlayer = true } label: {
                            HStack(spacing: 9) {
                                Cover(image: player.artwork, trackID: track.id, rotates: true, playing: player.playing)
                                    .id(track.id).frame(width: 36)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(track.title).lineLimit(1).font(.subheadline)
                                    Text(track.format).font(.caption).foregroundStyle(.secondary)
                                }
                                Spacer(minLength: 0)
                            }.contentShape(Rectangle())
                        }.buttonStyle(.plain)
                        IconButton(name: player.playing ? "pause.circle" : "play.circle",
                                   label: player.playing ? "Pause" : "Play", action: player.toggle)
                        IconButton(name: "forward.end", label: "Next track") { player.advance(1) }
                            .disabled(!player.canAdvance(1))
                    }.padding(.horizontal, 9).padding(.vertical, 4)
                        .background(dockColor, in: RoundedRectangle(cornerRadius: 10))
                        .padding(.horizontal, 14)
                }
            }
            HStack(spacing: 0) {
                ForEach(MusicTab.allCases, id: \.self) { item in
                    Button {
                        query = ""
                        if item == .library { section = .songs }
                        tab = item
                    } label: {
                        VStack(spacing: 4) {
                            Image(systemName: item.icon).font(.system(size: 17))
                            Text(item.title).font(.caption2)
                        }.frame(maxWidth: .infinity, minHeight: 44).contentShape(Rectangle())
                            .foregroundStyle(tab == item ? accent : .secondary)
                    }.buttonStyle(.plain).accessibilityAddTraits(tab == item ? .isSelected : [])
                }
            }.padding(.horizontal, 5)
        }.padding(.top, 5).background(appBackground)
    }
}

private struct NowPlayingView: View {
    let player: Player
    let collections: MusicCollections
    @Environment(\.dismiss) private var dismiss
    @State private var scrubbing = false
    @State private var position = 0.0

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                ZStack {
                    Text("Now Playing").font(.subheadline.weight(.medium)).foregroundStyle(.secondary)
                    HStack {
                        IconButton(name: "chevron.down", label: "Close") { dismiss() }
                        Spacer()
                        Menu {
                            if let track = player.current {
                                ShareLink(item: track.title)
                            }
                        } label: {
                            Image(systemName: "ellipsis").frame(width: 44, height: 44)
                        }.accessibilityLabel("Track options")
                    }
                }
                if let track = player.current {
                    Cover(image: player.artwork, trackID: track.id, title: track.title, rotates: true, playing: player.playing)
                        .id(track.id)
                    HStack {
                        Text(track.title).font(.title.bold())
                        Spacer()
                        IconButton(name: collections.isFavorite(track.id) ? "heart.fill" : "heart",
                                   label: collections.isFavorite(track.id) ? "Remove from Favorites" : "Add to Favorites") {
                            collections.toggleFavorite(track.id)
                        }.foregroundStyle(accent)
                    }
                    let credits = [track.artist, track.album ?? ""].filter { !$0.isEmpty }
                    if !credits.isEmpty { Text(credits.joined(separator: " · ")).foregroundStyle(.secondary) }
                    Text(track.format).foregroundStyle(accent)
                    TimelineView(.periodic(from: .now, by: 0.25)) { _ in
                        let elapsed = min(max(0, player.elapsed), player.duration)
                        VStack(spacing: 7) {
                            if !player.waveform.isEmpty {
                                waveform(progress: player.duration > 0 ? elapsed / player.duration : 0)
                            }
                            Slider(value: Binding(
                                get: { scrubbing ? position : elapsed },
                                set: { position = $0 }
                            ), in: 0...max(1, player.duration), onEditingChanged: { editing in
                                if editing { position = elapsed } else { player.seek(position) }
                                scrubbing = editing
                            })
                            .disabled(player.duration <= 0)
                            .accessibilityLabel("Playback position")
                            HStack {
                                Text(time(scrubbing ? position : elapsed))
                                Spacer()
                                Text(time(player.duration))
                            }.font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                            HStack {
                                IconButton(name: "shuffle", label: player.shuffle ? "Turn shuffle off" : "Turn shuffle on") {
                                    player.shuffle.toggle()
                                }.foregroundStyle(player.shuffle ? accent : .secondary)
                                IconButton(name: "backward.end.fill", label: "Previous track") { player.advance(-1) }
                                    .disabled(!player.canAdvance(-1))
                                Spacer()
                                Button(action: player.toggle) {
                                    Image(systemName: player.playing ? "pause.fill" : "play.fill")
                                        .font(.title2).frame(width: 66, height: 66)
                                        .foregroundStyle(.black).background(accent, in: Circle())
                                }.buttonStyle(.plain).accessibilityLabel(Text(player.playing ? LocalizedStringKey("Pause") : LocalizedStringKey("Play")))
                                Spacer()
                                IconButton(name: "forward.end.fill", label: "Next track") { player.advance(1) }
                                    .disabled(!player.canAdvance(1))
                                IconButton(name: "repeat.1", label: player.repeatTrack ? "Turn repeat off" : "Repeat track") {
                                    player.repeatTrack.toggle()
                                }.foregroundStyle(player.repeatTrack ? accent : .secondary)
                            }.padding(.top, 12)
                        }
                    }
                }
            }.padding(.horizontal, 14).padding(.bottom, 16).frame(maxWidth: 520)
                .frame(maxWidth: .infinity)
        }.background(appBackground.ignoresSafeArea())
    }

    // 실제 음원 피크를 막대로 표시하고 재생된 구간에 포인트 색을 적용한다.
    private func waveform(progress: Double) -> some View {
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(Array(player.waveform.enumerated()), id: \.offset) { index, peak in
                Capsule()
                    .fill(Double(index + 1) / Double(player.waveform.count) <= progress ? accent : Color(white: 0.27))
                    .frame(height: max(4, peak * 45))
                    .frame(maxWidth: .infinity)
            }
        }.frame(height: 47, alignment: .bottom).accessibilityHidden(true)
    }

    private func time(_ seconds: Double) -> String {
        let value = Int(seconds)
        return String(format: "%d:%02d", value / 60, value % 60)
    }
}

private struct IconButton: View {
    let name: String
    let label: LocalizedStringKey
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            Image(systemName: name).frame(width: 44, height: 44).contentShape(Rectangle())
        }.accessibilityLabel(label)
    }
}

private struct RecentCover: View {
    let track: Track
    let player: Player
    @State private var thumbnail: UIImage?

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Cover(image: thumbnail ?? (player.current?.id == track.id ? player.artwork : nil), trackID: track.id)
            Text(track.title).font(.caption).lineLimit(1)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .task(id: track.id) {
            let image = await player.thumbnail(for: track)
            if !Task.isCancelled { thumbnail = image }
        }
    }
}

private struct Cover: View {
    let image: UIImage?
    let trackID: UUID
    var title: String? = nil
    var rotates = false
    var playing = false
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var spinStart: Date?
    @State private var spinElapsed: TimeInterval = 0

    private var spinning: Bool { rotates && playing && !reduceMotion && scenePhase == .active }

    // 재생이 멈추면 마지막 각도를 유지하고 다시 재생할 때 이어서 돌린다.
    private func updateSpin(_ spinning: Bool) {
        if spinning {
            spinStart = .now
        } else if let spinStart {
            spinElapsed += Date.now.timeIntervalSince(spinStart)
            self.spinStart = nil
        }
    }

    // 곡 ID로 색을 정해 홈·미니 플레이어·전체 재생에서 같은 바이닐을 유지한다.
    private var coverColor: Color {
        let colors = [
            Color(red: 0.62, green: 0.41, blue: 0.26),
            Color(red: 0.23, green: 0.32, blue: 0.38),
            Color(red: 0.32, green: 0.31, blue: 0.29),
            Color(red: 0.47, green: 0.26, blue: 0.20),
            Color(red: 0.22, green: 0.41, blue: 0.35),
            Color(red: 0.42, green: 0.32, blue: 0.51),
            Color(red: 0.46, green: 0.41, blue: 0.23),
            Color(red: 0.52, green: 0.28, blue: 0.36),
            Color(red: 0.27, green: 0.37, blue: 0.49),
            Color(red: 0.34, green: 0.40, blue: 0.23),
            Color(red: 0.28, green: 0.43, blue: 0.47),
            Color(red: 0.52, green: 0.35, blue: 0.28)
        ]
        return colors[(Int(trackID.uuid.0) * 31 + Int(trackID.uuid.15)) % colors.count]
    }

    var body: some View {
        TimelineView(.animation(paused: !spinning)) { time in
            let elapsed = spinElapsed + (spinStart.map { max(0, time.date.timeIntervalSince($0)) } ?? 0)
            let angle = Angle.degrees(rotates && !reduceMotion ? elapsed.truncatingRemainder(dividingBy: 3) * 120 : 0)
            artwork(angle: angle)
        }
        .onChange(of: spinning, initial: true) { _, active in updateSpin(active) }
        .aspectRatio(1, contentMode: .fit)
        .clipShape(RoundedRectangle(cornerRadius: title == nil ? 10 : 0))
        .accessibilityHidden(true)
    }

    private func artwork(angle: Angle) -> some View {
        ZStack {
            if title == nil {
                coverColor
            } else {
                LinearGradient(colors: [coverColor, Color(white: 0.11)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
            }
            if let image {
                Color.clear.overlay {
                    Image(uiImage: image).resizable().scaledToFill()
                }.clipped().rotationEffect(angle)
                if rotates { rimMarkers(radiusRatio: 0.42).rotationEffect(angle) }
            } else {
                GeometryReader { geometry in
                    let size = geometry.size.width
                    ZStack {
                        Circle().fill(Color(white: 0.07)).frame(width: size * 0.72)
                        ForEach(1...8, id: \.self) { ring in
                            let diameter = size * (0.20 + Double(ring) * 0.06)
                            Circle().strokeBorder(.white.opacity(0.16), lineWidth: max(0.5, size * 0.003))
                                .frame(width: diameter, height: diameter)
                        }
                        Circle().fill(coverColor).overlay {
                            if title != nil { Circle().fill(.white.opacity(0.28)) }
                        }.frame(width: size * 0.22)
                        Circle().fill(.black).frame(width: size * 0.033)
                        if rotates { rimMarkers(radiusRatio: 0.32) }
                    }.rotationEffect(angle).frame(maxWidth: .infinity, maxHeight: .infinity)
                        .offset(y: title == nil ? 0 : -size * 0.05)
                    if let title {
                        Text(title.uppercased()).font(.system(size: size * 0.048, weight: .semibold))
                            .tracking(size * 0.010).lineLimit(1).minimumScaleFactor(0.6)
                            .foregroundStyle(Color(white: 0.9))
                            .padding(.horizontal, 12).frame(width: size)
                            .position(x: size / 2, y: size * 0.89)
                    }
                }
            }
        }
    }
    // 바이닐과 앨범 이미지의 가장자리에 같은 비대칭 마커를 표시한다.
    private func rimMarkers(radiusRatio: CGFloat) -> some View {
        Canvas { context, size in
            let side = min(size.width, size.height)
            let center = CGPoint(x: size.width / 2, y: size.height / 2)
            let width = side * 0.052
            let segments: [(start: Double, end: Double, color: Color)] = [
                (-80, -10, Color(red: 1, green: 0.67, blue: 0.38)),
                (126, 141, Color(red: 1, green: 0.93, blue: 0.77))
            ]
            for segment in segments {
                var arc = Path()
                arc.addArc(center: center, radius: side * radiusRatio, startAngle: .degrees(segment.start),
                           endAngle: .degrees(segment.end), clockwise: false)
                context.stroke(arc, with: .color(Color(white: 0.09)),
                               style: StrokeStyle(lineWidth: width * 1.5, lineCap: .round))
                context.stroke(arc, with: .color(segment.color),
                               style: StrokeStyle(lineWidth: width, lineCap: .round))
            }
        }
        .allowsHitTesting(false)
    }

}
