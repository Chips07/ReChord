import Security
import UIKit
import WebKit
import ReChordKit

/// Google sign-in for YouTube Music in a WKWebView, as the desktop's sign-in window does it:
/// a fresh, non-persistent cookie store, Google's own sign-in page, and the music.youtube.com
/// cookies taken once they carry a signing secret (SAPISID). Kotlin keeps the cookie in the
/// Keychain (IosAccount, through a SecureStore of its own service).
final class SignIn: NSObject, IosSignIn, WKNavigationDelegate {
    static let shared = SignIn()

    private static let startUrl = URL(string: "https://accounts.google.com/ServiceLogin?ltmpl=music&service=youtube&passive=true&continue=https%3A%2F%2Fmusic.youtube.com%2F")!
    private static let signingCookies: Set<String> = ["SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID"]
    private static let keychainAccount = "youtube-music-cookie"
    /// IosAccount's key in its store. Not [keychainAccount]: a query on that account name alone
    /// (the legacy item has no service) would match the new item too, and delete it.
    private static let storeKey = "cookie"

    private var controller: UIViewController?
    private var webView: WKWebView?
    private var finish: ((String?) -> Void)?

    // MARK: IosSignIn

    func start(onResult: @escaping (String?) -> Void) {
        guard controller == nil, let root = Self.topController() else { onResult(nil); return }
        finish = onResult
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        let web = WKWebView(frame: .zero, configuration: config)
        // Google turns away sign-ins from pages whose browser it can't tell (WKWebView's own agent
        // has no Safari token): it says this one is Safari, which is the engine it is.
        web.customUserAgent = Self.safariUserAgent()
        NSLog("ReChord sign-in: as %@", web.customUserAgent ?? "")
        web.navigationDelegate = self
        webView = web
        let page = UIViewController()
        page.view = web
        page.navigationItem.title = "Sign in to YouTube Music"
        page.navigationItem.leftBarButtonItem = UIBarButtonItem(systemItem: .cancel, primaryAction: UIAction { [weak self] _ in
            self?.complete(nil)
        })
        let nav = UINavigationController(rootViewController: page)
        // Only Cancel or a finished sign-in closes it: a swipe-down would skip complete() and leave sign-in stuck.
        nav.isModalInPresentation = true
        nav.overrideUserInterfaceStyle = .dark
        controller = nav
        root.present(nav, animated: true)
        web.load(URLRequest(url: Self.startUrl))
    }

    /// Where an earlier build kept the cookie (no service of its own): moved into [store] once,
    /// then deleted. A fresh install deletes it unread.
    static func moveLegacyCookie(to store: SecureStore, keep: Bool) {
        let legacy: [String: Any] = [kSecClass as String: kSecClassGenericPassword, kSecAttrAccount as String: keychainAccount]
        if keep {
            var q = legacy
            q[kSecReturnData as String] = true
            q[kSecMatchLimit as String] = kSecMatchLimitOne
            var item: CFTypeRef?
            let status = SecItemCopyMatching(q as CFDictionary, &item)
            // Locked (before the first unlock): moved once it unlocks, and the kept session read again.
            if status == errSecInteractionNotAllowed {
                var token: NSObjectProtocol?
                token = NotificationCenter.default.addObserver(
                    forName: UIApplication.protectedDataDidBecomeAvailableNotification, object: nil, queue: .main
                ) { _ in
                    if let t = token { NotificationCenter.default.removeObserver(t) }
                    token = nil
                    moveLegacyCookie(to: store, keep: true)
                    IosAccount.shared.reload()
                }
                return
            }
            if status == errSecSuccess, let data = item as? Data, let cookie = String(data: data, encoding: .utf8),
               store.read(key: storeKey).value == nil {
                guard store.write(key: storeKey, value: cookie) else { return }
            }
        }
        SecItemDelete(legacy as CFDictionary)
    }

    /// Mobile Safari's user agent for this device and iOS version, as Safari itself sends it.
    static func safariUserAgent() -> String {
        let parts = UIDevice.current.systemVersion.split(separator: ".").map(String.init)
        let major = parts.first ?? "17"
        let minor = parts.count > 1 ? parts[1] : "0"
        let os = ([major, minor] + parts.dropFirst(2)).joined(separator: "_")
        let platform = UIDevice.current.userInterfaceIdiom == .pad
            ? "iPad; CPU OS \(os) like Mac OS X"
            : "iPhone; CPU iPhone OS \(os) like Mac OS X"
        return "Mozilla/5.0 (\(platform)) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/\(major).\(minor) Mobile/15E148 Safari/604.1"
    }

    /// Google's page for a sign-in it refuses from this browser ("This browser or app may not be secure").
    static func isRejection(_ url: URL) -> Bool {
        url.path.contains("/signin/rejected") || url.absoluteString.contains("disallowed_useragent")
    }

    // MARK: WKNavigationDelegate

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
    ) {
        guard let url = navigationAction.request.url, navigationAction.targetFrame?.isMainFrame != false else {
            decisionHandler(.allow)
            return
        }
        // Where the sign-in goes, page by page (host and path: the queries carry tokens).
        NSLog("ReChord sign-in: %@%@", url.host ?? url.scheme ?? "?", url.path)
        if Self.isRejection(url) {
            decisionHandler(.cancel)
            blocked()
            return
        }
        decisionHandler(.allow)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        NSLog("ReChord sign-in: a page did not load (%@)", (error as NSError).localizedDescription)
    }

    /// Google refused this sign-in: said plainly, and the sheet closes with nothing kept (its
    /// cookie store was never the app's own).
    private func blocked() {
        guard let nav = controller else { return }
        let alert = UIAlertController(
            title: "Google blocked this sign-in",
            message: "Google didn't allow signing in from inside the app this time. Please try again later.",
            preferredStyle: .alert
        )
        alert.addAction(UIAlertAction(title: "OK", style: .default) { [weak self] _ in self?.complete(nil) })
        nav.present(alert, animated: true)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView.url?.host == "music.youtube.com" else { return }
        webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { [weak self] cookies in
            let music = cookies.filter { Self.sentTo(host: "music.youtube.com", domain: $0.domain) }
            guard music.contains(where: { Self.signingCookies.contains($0.name) && !$0.value.isEmpty }) else { return }
            let header = music.map { "\($0.name)=\($0.value)" }.joined(separator: "; ")
            DispatchQueue.main.async { self?.complete(header) }
        }
    }

    /// Whether a cookie for `domain` goes to `host`: the host itself, or a parent domain on a
    /// dot boundary (".youtube.com" and "youtube.com" do; "tube.com" does not).
    static func sentTo(host: String, domain: String) -> Bool {
        let d = domain.hasPrefix(".") ? String(domain.dropFirst()) : domain
        return host == d || host.hasSuffix("." + d)
    }

    private func complete(_ cookie: String?) {
        let done = finish
        finish = nil
        controller?.dismiss(animated: true)
        controller = nil
        webView = nil
        done?(cookie)
    }

    private static func topController() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        var top = scene?.windows.first { $0.isKeyWindow }?.rootViewController
        while let presented = top?.presentedViewController { top = presented }
        return top
    }
}
