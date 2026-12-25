import SwiftUI
import ReChordKit
import Security
import UIKit
import UniformTypeIdentifiers
import CryptoKit

@main
struct iOSApp: App {
    init() {
        // Keychain items outlive an uninstall; UserDefaults don't. A fresh install (no flag yet)
        // therefore starts signed out and without addons instead of adopting a previous install's.
        let sourcesStore = SecureStore(service: "com.rechord.ios.sources")
        let accountStore = SecureStore(service: "com.rechord.ios.account")
        let fresh = !UserDefaults.standard.bool(forKey: "rechord.installed")
        if fresh {
            accountStore.deleteAll()
            sourcesStore.deleteAll()
            UserDefaults.standard.set(true, forKey: "rechord.installed")
        }
        SignIn.moveLegacyCookie(to: accountStore, keep: !fresh)
        IosAudioEngine.shared.install(sink: AudioOutput.shared)
        IosPlayback.shared.install(output: IosAudioEngine.shared)
        IosAccount.shared.install(signIn: SignIn.shared, store: accountStore)
        IosSources.shared.install(store: sourcesStore)
        IosDownloads.shared.install(backgroundTasks: BackgroundTasks())
        IosLocalMusic.shared.install(access: FolderAccess.shared)
        PlayerCardActions.shuffle = { IosLockScreen.shared.toggleShuffle() }
        PlayerCardActions.like = { IosLockScreen.shared.toggleLike(songId: $0) }
        IosLockScreen.shared.install(card: PlayerCard.shared)
    }

    var body: some Scene {
        WindowGroup {
            ComposeView().ignoresSafeArea(.all)
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController { IosAppKt.MainViewController() }
    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// Strings in the Keychain under one service, this device only, readable after the first unlock
/// (playback in the background needs them). The sources keep their addon addresses here.
final class SecureStore: NSObject, IosSecureStore {
    private let service: String

    init(service: String) { self.service = service }

    /// Every item under this service.
    func deleteAll() {
        SecItemDelete([kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service] as CFDictionary)
    }

    private func query(_ key: String) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword, kSecAttrService as String: service, kSecAttrAccount as String: key]
    }

    /// `ok` is false only while the Keychain is locked (before the first unlock), so a locked
    /// Keychain is never mistaken for an empty one; the caller reads again once it unlocks. Any
    /// other failure would never clear by waiting: it is logged and read as absent.
    func read(key: String) -> IosSecureRead {
        var q = query(key)
        q[kSecReturnData as String] = true
        q[kSecMatchLimit as String] = kSecMatchLimitOne
        var item: CFTypeRef?
        let status = SecItemCopyMatching(q as CFDictionary, &item)
        if status == errSecItemNotFound { return IosSecureRead(value: nil, ok: true) }
        if status == errSecInteractionNotAllowed { return IosSecureRead(value: nil, ok: false) }
        guard status == errSecSuccess, let data = item as? Data else {
            NSLog("ReChord: Keychain read of \(key) failed with status \(status); treated as absent")
            return IosSecureRead(value: nil, ok: true)
        }
        return IosSecureRead(value: String(data: data, encoding: .utf8), ok: true)
    }

    func write(key: String, value: String?) -> Bool {
        let q = query(key)
        guard let value, let data = value.data(using: .utf8) else {
            let status = SecItemDelete(q as CFDictionary)
            return status == errSecSuccess || status == errSecItemNotFound
        }
        // Updated in place when it exists, so a failed add never leaves the key deleted.
        let status = SecItemUpdate(q as CFDictionary, [kSecValueData as String: data] as CFDictionary)
        if status == errSecItemNotFound {
            var add = q
            add[kSecValueData as String] = data
            add[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            return SecItemAdd(add as CFDictionary, nil) == errSecSuccess
        }
        return status == errSecSuccess
    }
}

/// UIApplication's background tasks for the downloads: time to finish after the app leaves the screen.
final class BackgroundTasks: NSObject, IosBackgroundTasks {
    /// Tasks still running: each is ended once, by its expiry or by the download, whichever comes first.
    private var active = Set<Int>()

    func begin(name: String, onExpired: @escaping () -> Void) -> Int64 {
        var id = UIBackgroundTaskIdentifier.invalid
        id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
            // Out of time: the download is stopped (not a failed try) before iOS suspends the
            // app, and starts again when it is back in front.
            onExpired()
            self?.end(id: Int64(id.rawValue))
        }
        active.insert(id.rawValue)
        return Int64(id.rawValue)
    }

    func end(id: Int64) {
        guard active.remove(Int(id)) != nil else { return }
        UIApplication.shared.endBackgroundTask(UIBackgroundTaskIdentifier(rawValue: Int(id)))
    }
}

/// Music folders picked outside the app (Files, iCloud Drive, a USB drive), kept as
/// security-scoped bookmarks in UserDefaults. Access starts before a bookmark is made, is
/// started again for each folder at launch (a stale bookmark is made afresh), and stops when
/// the folder is removed. A folder is one entry however often it is picked, compared by its
/// resolved path (/private/var and /var are one place). A bookmark that doesn't resolve now (a
/// drive not mounted yet), or resolves but can't be opened, is kept, offered as
/// "unavailable:<hash of the bookmark>" (stable however the list changes), and tried again
/// next time; picking that folder afresh replaces it.
final class FolderAccess: NSObject, IosFolderAccess, UIDocumentPickerDelegate, UIAdaptivePresentationControllerDelegate {
    static let shared = FolderAccess()
    private let key = "rechord.folderBookmarks"
    private var opened: [String: URL] = [:]
    private var pending: ((String?) -> Void)?
    /// folders() runs off the main thread at launch; the picker and remove() run on it.
    private let state = NSLock()

    private static func normalized(_ url: URL) -> String { url.resolvingSymlinksInPath().standardizedFileURL.path }

    func pick(onResult: @escaping (String?) -> Void) {
        // One picker at a time: a second ask while one is up gets nothing, the first keeps its answer.
        guard pending == nil, let top = Self.topController() else { onResult(nil); return }
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.folder])
        picker.delegate = self
        pending = onResult
        top.present(picker, animated: true)
        // Dismissed by a swipe, which may skip the delegate: the pick still answers.
        picker.presentationController?.delegate = self
        // A presentation UIKit refused (the top controller was going away) answers at once.
        DispatchQueue.main.async { [weak self, weak picker] in
            if picker?.presentingViewController == nil { self?.finish(nil) }
        }
    }

    func presentationControllerDidDismiss(_ presentationController: UIPresentationController) { finish(nil) }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        // Off the main thread: [state] may be held by the launch's slow folders() read.
        DispatchQueue.global(qos: .userInitiated).async {
            self.state.lock()
            let path = self.picked(urls)
            self.state.unlock()
            DispatchQueue.main.async { self.finish(path) }
        }
    }

    /// The picked folder opened and bookmarked; its path, or nil. Under [state].
    private func picked(_ urls: [URL]) -> String? {
        guard let url = urls.first, url.startAccessingSecurityScopedResource() else { return nil }
        let path = Self.normalized(url)
        if opened[path] != nil {
            // Already open: the new access is balanced at once, nothing is added.
            url.stopAccessingSecurityScopedResource()
            return path
        }
        guard let data = try? url.bookmarkData() else {
            url.stopAccessingSecurityScopedResource()
            return nil
        }
        // A bookmark of this folder that couldn't be opened gives way to the fresh grant.
        save(bookmarks().filter { old in
            var stale = false
            guard let oldURL = try? URL(resolvingBookmarkData: old, bookmarkDataIsStale: &stale) else { return true }
            return Self.normalized(oldURL) != path
        } + [data])
        opened[path] = url
        return path
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) { finish(nil) }

    func folders() -> [String] {
        state.lock(); defer { state.unlock() }
        var kept: [Data] = []
        var paths: [String] = []
        for data in bookmarks() {
            var stale = false
            guard let url = try? URL(resolvingBookmarkData: data, bookmarkDataIsStale: &stale) else {
                kept.append(data) // not resolvable now; kept for later, removable by the user
                paths.append(Self.unavailableId(data))
                continue
            }
            let path = Self.normalized(url)
            if paths.contains(path) { continue } // a duplicate bookmark of one folder: dropped
            if opened[path] == nil {
                guard url.startAccessingSecurityScopedResource() else {
                    kept.append(data) // resolves, but access was refused: offered as unavailable too
                    paths.append(Self.unavailableId(data))
                    continue
                }
                opened[path] = url
            }
            kept.append(stale ? ((try? url.bookmarkData()) ?? data) : data)
            paths.append(path)
        }
        save(kept)
        return paths
    }

    func remove(path: String) {
        state.lock(); defer { state.unlock() }
        if path.hasPrefix("unavailable:") {
            save(bookmarks().filter { Self.unavailableId($0) != path })
            return
        }
        opened.removeValue(forKey: path)?.stopAccessingSecurityScopedResource()
        save(bookmarks().filter { data in
            var stale = false
            guard let url = try? URL(resolvingBookmarkData: data, bookmarkDataIsStale: &stale) else { return true }
            return Self.normalized(url) != path
        })
    }

    /// "unavailable:" and the first 16 hex digits of the bookmark's SHA-256: the same bookmark, the same id.
    private static func unavailableId(_ data: Data) -> String {
        "unavailable:" + SHA256.hash(data: data).prefix(8).map { String(format: "%02x", $0) }.joined()
    }

    private func bookmarks() -> [Data] { UserDefaults.standard.array(forKey: key) as? [Data] ?? [] }
    private func save(_ list: [Data]) { UserDefaults.standard.set(list, forKey: key) }

    private func finish(_ path: String?) {
        let done = pending
        pending = nil
        done?(path)
    }

    private static func topController() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        var top = scene?.windows.first { $0.isKeyWindow }?.rootViewController
        while let next = top?.presentedViewController { top = next }
        return top
    }
}
