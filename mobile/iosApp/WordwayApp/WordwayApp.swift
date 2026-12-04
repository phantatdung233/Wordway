import SwiftUI
import WordwayShared

@main
struct WordwayApp: App {
    private let coreInfo = WordwayCoreBootstrap.shared.defaultInfo()

    var body: some Scene {
        WindowGroup {
            Text("Wordway Core (\(coreInfo.nativeLanguage))")
                .padding()
        }
    }
}
