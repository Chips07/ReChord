// macOS Now Playing and media keys for the desktop player.
//
// The macOS counterpart of smtc_jni.cpp: the same three natives on
// DesktopWindowsMedia (start, stop, update) and the same callbacks back into it
// (onButton, onSeek), so one Kotlin object drives both platforms. Control
// Center, the menu bar's Now Playing item and the F7/F8/F9 keys all read
// MPNowPlayingInfoCenter and send their presses through MPRemoteCommandCenter.

#import <AppKit/AppKit.h>
#import <MediaPlayer/MediaPlayer.h>
#include <jni.h>

// Must match DesktopWindowsMedia's BUTTON_* constants.
enum { BUTTON_PLAY = 0, BUTTON_PAUSE = 1, BUTTON_NEXT = 2, BUTTON_PREVIOUS = 3, BUTTON_STOP = 4 };

static JavaVM *gVm;
static jclass gClass;
static jmethodID gOnButton;
static jmethodID gOnSeek;
static NSMutableArray *gTargets;
static NSString *gArtUrl;
static MPMediaItemArtwork *gArtwork;

// Remote commands arrive on AppKit's main thread, which the JVM did not start.
static JNIEnv *attachedEnv(void) {
    JNIEnv *env = NULL;
    if ((*gVm)->GetEnv(gVm, (void **)&env, JNI_VERSION_1_8) == JNI_OK) return env;
    if ((*gVm)->AttachCurrentThreadAsDaemon(gVm, (void **)&env, NULL) != JNI_OK) return NULL;
    return env;
}

static void callButton(jint button) {
    JNIEnv *env = attachedEnv();
    if (env == NULL || gClass == NULL) return;
    (*env)->CallStaticVoidMethod(env, gClass, gOnButton, button);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static void callSeek(jlong positionMs) {
    JNIEnv *env = attachedEnv();
    if (env == NULL || gClass == NULL) return;
    (*env)->CallStaticVoidMethod(env, gClass, gOnSeek, positionMs);
    if ((*env)->ExceptionCheck(env)) (*env)->ExceptionClear(env);
}

static NSString *toNSString(JNIEnv *env, jstring value) {
    if (value == NULL) return @"";
    const jchar *chars = (*env)->GetStringChars(env, value, NULL);
    if (chars == NULL) return @"";
    // UTF-16, not GetStringUTFChars: modified UTF-8 mangles emoji in titles.
    NSString *result = [NSString stringWithCharacters:chars length:(NSUInteger)(*env)->GetStringLength(env, value)];
    (*env)->ReleaseStringChars(env, value, chars);
    return result;
}

static void addTarget(MPRemoteCommand *command, MPRemoteCommandHandlerStatus (^handler)(MPRemoteCommandEvent *)) {
    command.enabled = YES;
    [gTargets addObject:@[ command, [command addTargetWithHandler:handler] ]];
}

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_desktop_DesktopWindowsMedia_nativeStart(JNIEnv *env, jobject self) {
    if ((*env)->GetJavaVM(env, &gVm) != JNI_OK) return JNI_FALSE;
    // Resolved here, on a Java thread: FindClass from AppKit's thread would only see the system loader.
    jclass cls = (*env)->FindClass(env, "com/music/bitchord/desktop/DesktopWindowsMedia");
    if (cls == NULL) return JNI_FALSE;
    gOnButton = (*env)->GetStaticMethodID(env, cls, "onButton", "(I)V");
    gOnSeek = (*env)->GetStaticMethodID(env, cls, "onSeek", "(J)V");
    if (gOnButton == NULL || gOnSeek == NULL) return JNI_FALSE;
    jclass global = (*env)->NewGlobalRef(env, cls);

    // Everything below runs on the serial main queue, so a stop queued just before is done first.
    dispatch_async(dispatch_get_main_queue(), ^{
        gClass = global;
        MPRemoteCommandCenter *center = [MPRemoteCommandCenter sharedCommandCenter];
        gTargets = [NSMutableArray array];
        addTarget(center.playCommand, ^(MPRemoteCommandEvent *e) { callButton(BUTTON_PLAY); return MPRemoteCommandHandlerStatusSuccess; });
        addTarget(center.pauseCommand, ^(MPRemoteCommandEvent *e) { callButton(BUTTON_PAUSE); return MPRemoteCommandHandlerStatusSuccess; });
        addTarget(center.togglePlayPauseCommand, ^(MPRemoteCommandEvent *e) {
            BOOL playing = [MPNowPlayingInfoCenter defaultCenter].playbackState == MPNowPlayingPlaybackStatePlaying;
            callButton(playing ? BUTTON_PAUSE : BUTTON_PLAY);
            return MPRemoteCommandHandlerStatusSuccess;
        });
        addTarget(center.nextTrackCommand, ^(MPRemoteCommandEvent *e) { callButton(BUTTON_NEXT); return MPRemoteCommandHandlerStatusSuccess; });
        addTarget(center.previousTrackCommand, ^(MPRemoteCommandEvent *e) { callButton(BUTTON_PREVIOUS); return MPRemoteCommandHandlerStatusSuccess; });
        addTarget(center.stopCommand, ^(MPRemoteCommandEvent *e) { callButton(BUTTON_STOP); return MPRemoteCommandHandlerStatusSuccess; });
        addTarget(center.changePlaybackPositionCommand, ^(MPRemoteCommandEvent *e) {
            NSTimeInterval seconds = ((MPChangePlaybackPositionCommandEvent *)e).positionTime;
            callSeek((jlong)(seconds * 1000.0));
            return MPRemoteCommandHandlerStatusSuccess;
        });
    });
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_desktop_DesktopWindowsMedia_nativeStop(JNIEnv *env, jobject self) {
    // On the main queue, where the handlers run, so none can see the class reference half-freed.
    dispatch_async(dispatch_get_main_queue(), ^{
        for (NSArray *pair in gTargets) [(MPRemoteCommand *)pair[0] removeTarget:pair[1]];
        gTargets = nil;
        JNIEnv *mainEnv = attachedEnv();
        if (mainEnv != NULL && gClass != NULL) (*mainEnv)->DeleteGlobalRef(mainEnv, gClass);
        gClass = NULL;
        gArtUrl = nil;
        gArtwork = nil;
        MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
        info.nowPlayingInfo = nil;
        info.playbackState = MPNowPlayingPlaybackStateStopped;
    });
}

static void publishInfo(NSString *title, NSString *artist, NSString *album,
                        BOOL playing, jlong positionMs, jlong durationMs) {
    NSMutableDictionary *dict = [NSMutableDictionary dictionary];
    dict[MPMediaItemPropertyTitle] = title;
    dict[MPMediaItemPropertyArtist] = artist;
    dict[MPMediaItemPropertyAlbumTitle] = album;
    dict[MPNowPlayingInfoPropertyElapsedPlaybackTime] = @(positionMs / 1000.0);
    dict[MPNowPlayingInfoPropertyPlaybackRate] = @(playing ? 1.0 : 0.0);
    if (durationMs > 0) dict[MPMediaItemPropertyPlaybackDuration] = @(durationMs / 1000.0);
    if (gArtwork != nil) dict[MPMediaItemPropertyArtwork] = gArtwork;
    MPNowPlayingInfoCenter *info = [MPNowPlayingInfoCenter defaultCenter];
    info.nowPlayingInfo = dict;
    // macOS routes the media keys by this state, not by nowPlayingInfo alone.
    info.playbackState = playing ? MPNowPlayingPlaybackStatePlaying : MPNowPlayingPlaybackStatePaused;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_desktop_DesktopWindowsMedia_nativeUpdate(
    JNIEnv *env, jobject self, jstring title, jstring artist, jstring album, jstring artUrl,
    jboolean isPlaying, jlong positionMs, jlong durationMs) {
    NSString *t = toNSString(env, title), *a = toNSString(env, artist), *al = toNSString(env, album);
    NSString *url = toNSString(env, artUrl);
    BOOL playing = isPlaying == JNI_TRUE;
    dispatch_async(dispatch_get_main_queue(), ^{
        if (![url isEqualToString:gArtUrl ?: @""]) {
            gArtUrl = url;
            gArtwork = nil;
            NSURL *target = url.length > 0 ? [NSURL URLWithString:url] : nil;
            if (target != nil) {
                [[[NSURLSession sharedSession] dataTaskWithURL:target
                    completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
                        NSImage *image = data != nil ? [[NSImage alloc] initWithData:data] : nil;
                        if (image == nil) return;
                        dispatch_async(dispatch_get_main_queue(), ^{
                            if (![url isEqualToString:gArtUrl]) return; // the track moved on meanwhile
                            gArtwork = [[MPMediaItemArtwork alloc] initWithBoundsSize:image.size
                                                                       requestHandler:^NSImage *(CGSize size) { return image; }];
                            NSMutableDictionary *dict = [[MPNowPlayingInfoCenter defaultCenter].nowPlayingInfo mutableCopy];
                            if (dict == nil) return;
                            dict[MPMediaItemPropertyArtwork] = gArtwork;
                            [MPNowPlayingInfoCenter defaultCenter].nowPlayingInfo = dict;
                        });
                    }] resume];
            }
        }
        publishInfo(t, a, al, playing, positionMs, durationMs);
    });
}

/*
 * The menu-bar panel: an undecorated, transparent AWT window turned into a glass card that opens over
 * whatever space is in front, a fullscreen app's included. Runs on AppKit's thread and waits, in AWT's
 * own run-loop mode as well, so the window is ready before Java orders it on screen.
 */
static id gPanelMonitor;
static jclass gPanelClass;
static jmethodID gOnPanelOutside;

/** A click in another app, or on its part of the menu bar: the panel closes, as a popover does. */
static void callPanelOutside(void) {
    JNIEnv *env = attachedEnv();
    if (env != NULL && gPanelClass != NULL) (*env)->CallStaticVoidMethod(env, gPanelClass, gOnPanelOutside);
}

@interface RCPanelStyler : NSObject
- (void)apply:(NSValue *)handle;
@end

@implementation RCPanelStyler
- (void)apply:(NSValue *)handle {
    id object = (__bridge id)handle.pointerValue;
    NSWindow *window = nil;
    if ([object isKindOfClass:[NSWindow class]]) window = object;
    else if ([object respondsToSelector:@selector(window)]) window = [object window];
    if (window == nil) return;

    window.level = NSPopUpMenuWindowLevel;
    window.collectionBehavior |= NSWindowCollectionBehaviorCanJoinAllSpaces
        | NSWindowCollectionBehaviorFullScreenAuxiliary
        | NSWindowCollectionBehaviorTransient
        | NSWindowCollectionBehaviorIgnoresCycle;
    window.opaque = NO;
    window.backgroundColor = [NSColor clearColor];
    window.hasShadow = YES;
    window.appearance = [NSAppearance appearanceNamed:NSAppearanceNameDarkAqua];

    if (window.isVisible) {
        // Called again once AWT has shown it, since showing resets what is set above: bring it up on
        // the space in front, above a fullscreen app.
        [window orderFrontRegardless];
        [window makeKeyWindow];
        if (gPanelMonitor == nil) {
            gPanelMonitor = [NSEvent addGlobalMonitorForEventsMatchingMask:(NSEventMaskLeftMouseDown | NSEventMaskRightMouseDown)
                                                                   handler:^(NSEvent *event) { callPanelOutside(); }];
        }
    }

    NSView *content = window.contentView;
    NSView *host = content.superview ?: content;
    for (NSView *view in host.subviews) {
        if ([view isKindOfClass:[NSVisualEffectView class]]) return; // the glass is in already
    }
    NSVisualEffectView *glass = [[NSVisualEffectView alloc] initWithFrame:host.bounds];
    glass.material = NSVisualEffectMaterialPopover;
    glass.blendingMode = NSVisualEffectBlendingModeBehindWindow;
    glass.state = NSVisualEffectStateActive;
    glass.autoresizingMask = NSViewWidthSizable | NSViewHeightSizable;
    glass.wantsLayer = YES;
    glass.layer.cornerRadius = 16.0;
    glass.layer.masksToBounds = YES;
    if (host != content) {
        [host addSubview:glass positioned:NSWindowBelow relativeTo:content];
    } else {
        [content addSubview:glass positioned:NSWindowBelow relativeTo:nil];
    }
    [window invalidateShadow];
}
@end

JNIEXPORT jboolean JNICALL
Java_com_music_bitchord_desktop_DesktopWindowsMedia_nativeStylePanel(JNIEnv *env, jobject self, jlong handle) {
    if (handle == 0) return JNI_FALSE;
    if (gPanelClass == NULL) {
        // Resolved on this Java thread: FindClass from AppKit's thread would only see the system loader.
        if (gVm == NULL && (*env)->GetJavaVM(env, &gVm) != JNI_OK) return JNI_FALSE;
        jclass cls = (*env)->FindClass(env, "com/music/bitchord/desktop/DesktopWindowsMedia");
        if (cls == NULL) return JNI_FALSE;
        gOnPanelOutside = (*env)->GetStaticMethodID(env, cls, "onPanelOutsideClick", "()V");
        if (gOnPanelOutside == NULL) return JNI_FALSE;
        gPanelClass = (*env)->NewGlobalRef(env, cls);
    }
    RCPanelStyler *styler = [RCPanelStyler new];
    [styler performSelectorOnMainThread:@selector(apply:)
                             withObject:[NSValue valueWithPointer:(void *)handle]
                          waitUntilDone:YES
                                  modes:@[ NSDefaultRunLoopMode, @"AWTRunLoopMode" ]];
    return JNI_TRUE;
}

JNIEXPORT void JNICALL
Java_com_music_bitchord_desktop_DesktopWindowsMedia_nativePanelClosed(JNIEnv *env, jobject self) {
    dispatch_async(dispatch_get_main_queue(), ^{
        if (gPanelMonitor != nil) {
            [NSEvent removeMonitor:gPanelMonitor];
            gPanelMonitor = nil;
        }
    });
}
