import Foundation

struct Track: Identifiable, Codable, Equatable {
    let id: UUID
    let filename: String
    let title: String
    let artist: String
    let format: String
    var album: String? = nil
    var duration: Double? = nil

    // 제목, 아티스트, 앨범, 파일 형식으로 곡을 찾는다.
    func matches(_ query: String) -> Bool {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return term.isEmpty || [title, artist, album ?? "", format].contains {
            $0.localizedStandardContains(term)
        }
    }
}
