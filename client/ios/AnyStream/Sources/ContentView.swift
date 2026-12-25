import AnyStreamCore
import SwiftUI

struct ComposeView: UIViewControllerRepresentable {
    @Binding var isStatusBarHidden: Bool

    func makeUIViewController(context: Context) -> UIViewController {
        return WrappedUIViewController { isStatusBarHidden = $0 }
    }
    
    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

class WrappedUIViewController : UIViewController, SystemBarController {
    private var _prefersHomeIndicatorAutoHidden: Bool = false
    // Only SwiftUI can hide the status bar.
    private let onStatusBarChange: (Bool) -> Void
    
    func setSystemBars(hidden: Bool) {
        _prefersHomeIndicatorAutoHidden = hidden
        setNeedsUpdateOfHomeIndicatorAutoHidden()
        onStatusBarChange(hidden)
    }
    
    override var prefersHomeIndicatorAutoHidden: Bool {
        get { _prefersHomeIndicatorAutoHidden }
    }
    
    override var overrideUserInterfaceStyle: UIUserInterfaceStyle {
        get { .dark }
        set { }
    }

    init(onStatusBarChange: @escaping (Bool) -> Void) {
        self.onStatusBarChange = onStatusBarChange
        super.init(nibName: nil, bundle: nil)
        // Same as the launch screen, until the app has drawn the same picture and animates it.
        let launchPicture = UIImageView(image: UIImage(named: "SplashPlay"))
        launchPicture.backgroundColor = UIColor(named: "dark1")
        launchPicture.contentMode = .center
        let controller = Main_iosKt.MainViewController(
            statusBarController: self,
            onFirstFrame: { launchPicture.removeFromSuperview() }
        )
        controller.view.backgroundColor = UIColor(named: "dark1")
        self.addChild(controller)
        
        view.addSubview(controller.view)
        launchPicture.frame = view.bounds
        launchPicture.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(launchPicture)

        controller.view.translatesAutoresizingMaskIntoConstraints = false
        NSLayoutConstraint.activate([
            controller.view.topAnchor.constraint(equalTo: view.topAnchor),
            controller.view.bottomAnchor.constraint(equalTo: view.bottomAnchor),
            controller.view.leadingAnchor.constraint(equalTo: view.leadingAnchor),
            controller.view.trailingAnchor.constraint(equalTo: view.trailingAnchor),
        ])

        controller.didMove(toParent: self)
    }
    
    
    required init?(coder aDecoder: NSCoder) {
        fatalError("init(coder:) not implemented")
    }
    
}
