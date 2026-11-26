import SwiftUI
import AnyStreamCore

@main
struct AnyStreamApp: App {
    @State private var isStatusBarHidden = false

    var body: some Scene {
        WindowGroup {
            ComposeView(isStatusBarHidden: $isStatusBarHidden)
                .ignoresSafeArea()
                .background(Color("dark1"))
                .preferredColorScheme(.dark)
                .statusBar(hidden: isStatusBarHidden)
                .onOpenURL { Main_iosKt.openLink(url: $0.absoluteString) }
        }
    }
}
