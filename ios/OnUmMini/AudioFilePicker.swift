import SwiftUI
import UniformTypeIdentifiers
import UIKit

struct AudioFilePicker: UIViewControllerRepresentable {
    let completion: ([URL]) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(completion: completion) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let audio = [.audio] + ["flac", "wav", "m4a", "alac", "mp3"].compactMap { UTType(filenameExtension: $0) }
        // 시스템 제공자가 원격 파일을 로컬 복사본으로 준비한 다음 앱에 전달한다.
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: audio, asCopy: true)
        picker.allowsMultipleSelection = true
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ picker: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let completion: ([URL]) -> Void
        init(completion: @escaping ([URL]) -> Void) { self.completion = completion }
        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            completion(urls)
        }
        func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { completion([]) }
    }
}
