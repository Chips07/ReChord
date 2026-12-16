package com.music.bitchord.ios

import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.Innertube
import com.music.bitchord.data.innertube.InnerTubeXResolver
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import com.music.bitchord.data.LikeState
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationProtectedDataDidBecomeAvailable
import platform.darwin.NSObjectProtocol

/** The Swift side of sign-in: Google's page in a WKWebView. Main thread only. */
interface IosSignIn {
    /** Shows the sign-in page; [onResult] gets the music.youtube.com Cookie header, or null if cancelled. */
    fun start(onResult: (String?) -> Unit)
}

/** The signed-in YouTube Music account, and what the Library tab shows of it. */
object IosAccount {
    data class State(
        val signedIn: Boolean = false,
        val name: String? = null,
        val busy: Boolean = false,
        val liked: List<Song> = emptyList(),
        val playlists: List<ShelfItem> = emptyList(),
        val error: String? = null,
    )

    private const val TAG = "IosAccount"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var signIn: IosSignIn? = null
    /** The Keychain, under the account's own service: the cookie is kept there. */
    private var store: IosSecureStore? = null
    private var waitingForUnlock: NSObjectProtocol? = null
    /** Not the legacy item's account name: a query on that name alone would match this one too. */
    private const val COOKIE_KEY = "cookie"
    /** Bumped at every sign-in and sign-out: results for an older session are dropped. */
    private var session = 0

    /** Swift calls this once at launch; a session kept in the Keychain is used again. */
    fun install(signIn: IosSignIn, store: IosSecureStore) {
        this.signIn = signIn
        this.store = store
        restore(store)
    }

    /** The kept session read again (Swift moved an earlier build's item into the store). */
    fun reload() {
        store?.let(::restore)
    }

    /**
     * The kept session. Before the first unlock after a restart the Keychain can't be read: that
     * is not "signed out", so it is read again once it can be (unless a sign-in came first).
     */
    private fun restore(store: IosSecureStore) {
        val read = store.read(COOKIE_KEY)
        if (read.ok) {
            read.value?.let { if (!_state.value.signedIn) adopt(it) }
            return
        }
        if (waitingForUnlock != null) return
        waitingForUnlock = NSNotificationCenter.defaultCenter.addObserverForName(
            UIApplicationProtectedDataDidBecomeAvailable, null, NSOperationQueue.mainQueue,
        ) { _ ->
            waitingForUnlock?.let(NSNotificationCenter.defaultCenter::removeObserver)
            waitingForUnlock = null
            restore(store)
        }
    }

    fun signIn() {
        val host = signIn ?: return
        host.start { cookie ->
            if (cookie != null) {
                // Signed in either way; a Keychain that refused it only means signing in again next launch.
                if (store?.write(COOKIE_KEY, cookie) != true) TrackLog.w(TAG, "the sign-in could not be kept in the Keychain")
                adopt(cookie)
            }
        }
    }

    fun signOut() {
        session++
        if (store?.write(COOKIE_KEY, null) == false) TrackLog.w(TAG, "the kept sign-in could not be deleted from the Keychain")
        // Like and dislike marks belong to the account signed out of, as on the phone.
        LikeState.clear()
        Innertube.cookie = null
        InnerTubeXResolver.onSessionChanged()
        _state.value = State()
        onSessionChanged?.invoke()
    }

    /** The shell reloads what depends on the account (Home's personal shelves). */
    var onSessionChanged: (() -> Unit)? = null

    private fun adopt(cookie: String) {
        val mine = ++session
        Innertube.cookie = cookie
        InnerTubeXResolver.onSessionChanged()
        _state.update { it.copy(signedIn = true, busy = true, error = null) }
        onSessionChanged?.invoke()
        scope.launch {
            // ponytail: a failed account read keeps the session (it may only be offline) and says so;
            // an expired cookie is signed out by hand until the error tells the two apart.
            YtMusicRepository.account()
                .onSuccess { account -> if (mine == session) _state.update { it.copy(name = account.name) } }
                .onFailure {
                    TrackLog.w(TAG, "account: ${it.message}")
                    if (mine == session) _state.update { s -> s.copy(error = "Could not reach your account") }
                }
            refreshLibrary()
        }
    }

    fun refreshLibrary() {
        if (!_state.value.signedIn) return
        val mine = session
        scope.launch {
            _state.update { it.copy(busy = true) }
            val library = YtMusicRepository.library()
            val playlists = YtMusicRepository.libraryPlaylists()
            if (mine != session) return@launch // signed out or into another account meanwhile
            _state.update {
                it.copy(
                    busy = false,
                    liked = library.getOrNull()?.likedSongs ?: it.liked,
                    playlists = playlists.getOrNull() ?: it.playlists,
                    // A library error replaces the account's; a good read leaves an account error standing.
                    error = (library.exceptionOrNull() ?: playlists.exceptionOrNull())?.message ?: it.error,
                )
            }
            // The rest of Liked Music, page by page, so every heart knows (the first page alone is
            // only the latest likes). Stops at a sign-out or another account, as the phone's does.
            library.getOrNull()?.likedContinuation?.let { token ->
                YtMusicRepository.syncLikedMusic(token) { next ->
                    // Checked again once the page is back: a sign-out while it loaded keeps it out.
                    if (mine != session) null else YtMusicRepository.moreSongs(next).getOrNull()?.takeIf { mine == session }
                }
            }
        }
    }
}
