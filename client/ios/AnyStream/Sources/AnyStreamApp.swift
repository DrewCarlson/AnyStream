import SwiftUI
import AnyStreamCore

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        Main_iosKt.handleDownloadEvents(sessionId: identifier, onDone: completionHandler)
    }
}

@main
struct AnyStreamApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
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
