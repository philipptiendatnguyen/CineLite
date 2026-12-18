import BackgroundTasks
import Shared
import SwiftUI

private let episodesTask = "de.cinelite.ios.episodes"

@main
struct CineLiteApp: App {
    @Environment(\.scenePhase) private var phase

    var body: some Scene {
        WindowGroup {
            ComposeRoot()
                .ignoresSafeArea()
                .preferredColorScheme(.dark)
                .onOpenURL { MainViewControllerKt.openLink(url: $0.absoluteString) }
        }
        .onChange(of: phase) { if $0 == .background { scheduleRefresh() } }
        .backgroundTask(.appRefresh(episodesTask)) {
            scheduleRefresh()
            await withCheckedContinuation { done in
                MainViewControllerKt.refreshEpisodes { done.resume() }
            }
        }
    }
}

/// iOS picks the actual moment; twelve hours is the earliest.
private func scheduleRefresh() {
    let request = BGAppRefreshTaskRequest(identifier: episodesTask)
    request.earliestBeginDate = Date(timeIntervalSinceNow: 12 * 3600)
    try? BGTaskScheduler.shared.submit(request)
}

/// Hosts the shared Compose Multiplatform UI (safe-area insets are handled inside Compose).
struct ComposeRoot: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
