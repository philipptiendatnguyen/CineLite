import SwiftUI
import Shared

@main
struct CineLiteApp: App {
    var body: some Scene {
        WindowGroup {
            ComposeRoot()
                .ignoresSafeArea()
                .preferredColorScheme(.dark)
        }
    }
}

/// Hosts the shared Compose Multiplatform UI (safe-area insets are handled inside Compose).
struct ComposeRoot: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        MainViewControllerKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
